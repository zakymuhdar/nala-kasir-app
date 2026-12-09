package com.nalaheritage.kasir;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Pembungkus halaman kasir Nala Heritage.
 *
 * Aplikasi ini sengaja tipis. Semua tampilan dan logika kasir tetap di halaman web
 * yang dimuat dari Cloudflare, jadi pembaruan cukup lewat deploy zip seperti biasa.
 * Yang dikerjakan aplikasi hanya tiga hal:
 *   1. memuat halaman kasir,
 *   2. mengirim byte ESC/POS langsung ke printer jaringan (port 9100),
 *   3. meneruskan intent: ke RawBT / Open ESC/POS dan link luar ke aplikasinya.
 */
public class MainActivity extends Activity {

    private static final String PREFS = "kasir-nala";
    private static final String KEY_URL = "url";
    private static final int LOG_MAX = 60;

    private WebView web;
    private FrameLayout root;
    private View errorBox;
    private SharedPreferences prefs;
    private String siteHost = "";
    private final List<String> logs = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);

        // layar kasir tidak boleh mati sendiri saat sedang dipakai
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        setupWeb();

        String url = currentUrl();
        if (url.isEmpty()) {
            askUrl(true);
        } else {
            open(url);
        }
    }

    /* ---------------- WebView ---------------- */

    private void setupWeb() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setTextZoom(100);
        s.setBuiltInZoomControls(false);
        CookieManager.getInstance().setAcceptCookie(true);
        // supaya bisa diperiksa lewat chrome://inspect dari laptop kalau ada masalah
        WebView.setWebContentsDebuggingEnabled(true);

        web.addJavascriptInterface(new Bridge(this), "NalaBridge");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                return route(req.getUrl() == null ? "" : req.getUrl().toString());
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return route(url);
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (req != null && req.isForMainFrame()) {
                    String d = (err == null || err.getDescription() == null) ? "" : err.getDescription().toString();
                    addLog("gagal muat halaman: " + d);
                    showError(d);
                }
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                hideError();
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR
                        || m.messageLevel() == ConsoleMessage.MessageLevel.WARNING) {
                    addLog("console: " + m.message());
                }
                return true;
            }
        });

        web.setDownloadListener((url, agent, disp, mime, size) -> {
            if (url != null && url.startsWith("blob:")) {
                // berkas buatan halaman: halaman sendiri yang menyimpan lewat NalaBridge.saveFile
                toast("Perbarui halaman kasir (muat ulang) supaya unduhan laporan berjalan.");
                return;
            }
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) {
                toast("Tidak ada aplikasi untuk membuka berkas ini.");
            }
        });
    }

    /**
     * Keputusan untuk setiap alamat yang mau dibuka.
     * true  = ditangani aplikasi lain, WebView tidak pindah halaman.
     * false = dimuat di dalam aplikasi kasir.
     */
    private boolean route(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        // RawBT dan Open ESC/POS dipanggil lewat intent:
        if (url.startsWith("intent:") || url.startsWith("intent://")) {
            try {
                Intent in = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(in);
            } catch (Exception e) {
                addLog("intent gagal: " + e);
                toast("Aplikasi printer tidak ditemukan. Pastikan RawBT terpasang.");
            }
            return true;
        }
        // Link WhatsApp (wa.me, api.whatsapp.com, whatsapp:) dibuka di WhatsApp Business kalau ada
        Uri parsed = Uri.parse(url);
        if (Berkas.isWaLink(parsed)) {
            String via = Berkas.openWa(this, parsed);
            if (via.isEmpty()) {
                toast("WhatsApp tidak ditemukan di perangkat ini.");
            } else if ("wa".equals(via)) {
                toast("WhatsApp Business tidak terpasang, dibuka di WhatsApp biasa.");
            }
            return true;
        }
        boolean http = url.startsWith("http://") || url.startsWith("https://");
        if (!http) {
            // tel:, mailto:, sms:, whatsapp:, geo:, market: dan sejenisnya
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) {
                toast("Tidak ada aplikasi yang bisa membuka alamat ini.");
            }
            return true;
        }
        String host = hostOf(url);
        if (!siteHost.isEmpty() && host.equalsIgnoreCase(siteHost)) {
            return false; // halaman kasir sendiri: tetap di dalam aplikasi
        }
        // wa.me, link bank, dan lainnya: buka di aplikasi luar
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            toast("Tidak ada aplikasi untuk membuka link ini.");
        }
        return true;
    }

    private static String hostOf(String url) {
        try {
            String h = Uri.parse(url).getHost();
            return h == null ? "" : h;
        } catch (Exception e) {
            return "";
        }
    }

    private void open(String url) {
        siteHost = hostOf(url);
        addLog("muat " + url);
        hideError();
        web.loadUrl(url);
    }

    /* ---------------- alamat kasir ---------------- */

    private String currentUrl() {
        String saved = prefs.getString(KEY_URL, "");
        if (saved != null && !saved.isEmpty()) {
            return saved;
        }
        String baked = getString(R.string.default_url);
        return baked == null ? "" : baked.trim();
    }

    private void askUrl(final boolean first) {
        final EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        in.setSingleLine(true);
        String now = currentUrl();
        in.setText(now.isEmpty() ? "https://" : now);
        in.setSelection(in.getText().length());

        new AlertDialog.Builder(this)
                .setTitle("Alamat halaman kasir")
                .setMessage("Isi alamat kasir di Cloudflare, lengkap dengan https://\nContoh: https://nalaheritage.pages.dev/masuk/")
                .setView(in)
                .setCancelable(!first)
                .setPositiveButton("Simpan", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String url = in.getText().toString().trim();
                        if (url.isEmpty() || url.equals("https://")) {
                            toast("Alamat belum diisi.");
                            askUrl(first);
                            return;
                        }
                        if (!url.startsWith("http://") && !url.startsWith("https://")) {
                            url = "https://" + url;
                        }
                        prefs.edit().putString(KEY_URL, url).apply();
                        open(url);
                    }
                })
                .setNegativeButton(first ? "Keluar" : "Batal", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        if (first) {
                            finish();
                        }
                    }
                })
                .show();
    }

    /* ---------------- menu aplikasi ---------------- */

    void showMenu() {
        final String[] items = {
                "Muat ulang",
                "Muat ulang paksa (hapus cache)",
                "Ubah alamat kasir",
                "Salin catatan teknis",
                "Setelan baterai",
                "Tentang aplikasi",
                "Keluar"
        };
        new AlertDialog.Builder(this)
                .setTitle("Kasir Nala")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        switch (which) {
                            case 0: softReload(); break;
                            case 1: hardReload(); break;
                            case 2: askUrl(false); break;
                            case 3: copyLog(); break;
                            case 4: batterySettings(); break;
                            case 5: about(); break;
                            case 6: finish(); break;
                            default: break;
                        }
                    }
                })
                .show();
    }

    void softReload() {
        web.reload();
        toast("Memuat ulang.");
    }

    /** Hapus cache WebView dan service worker, lalu muat halaman dari awal. */
    void hardReload() {
        web.clearCache(true);
        web.clearHistory();
        final String url = currentUrl();
        web.evaluateJavascript(
                "(function(){try{if(navigator.serviceWorker&&navigator.serviceWorker.getRegistrations)"
                        + "{return navigator.serviceWorker.getRegistrations().then(function(rs){"
                        + "return Promise.all(rs.map(function(r){return r.unregister();}));}).then(function(){return 1;});}}"
                        + "catch(e){}return 0;})()",
                value -> web.postDelayed(() -> open(url), 400));
        toast("Cache dibersihkan. Memuat versi terbaru.");
        addLog("muat ulang paksa");
    }

    private void about() {
        String msg = "Kasir Nala " + Bridge.APP_VERSION
                + "\n\nAlamat: " + currentUrl()
                + "\nCetak langsung ke IP: aktif"
                + "\nRawBT / Open ESC/POS: diteruskan"
                + "\nAndroid " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
                + "\nTablet: " + Build.MANUFACTURER + " " + Build.MODEL;
        new AlertDialog.Builder(this)
                .setTitle("Tentang aplikasi")
                .setMessage(msg)
                .setPositiveButton("Tutup", null)
                .show();
    }

    private void batterySettings() {
        try {
            String pkg = getPackageName();
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            Intent i = new Intent();
            if (pm != null && !pm.isIgnoringBatteryOptimizations(pkg)) {
                i.setAction(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + pkg));
            } else {
                i.setAction(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            }
            startActivity(i);
        } catch (Exception e) {
            toast("Buka Setelan Android lalu cari Baterai, matikan penghemat baterai untuk Kasir Nala.");
        }
    }

    /* ---------------- catatan teknis ---------------- */

    void addLog(String line) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (logs) {
            logs.add(t + "  " + line);
            while (logs.size() > LOG_MAX) {
                logs.remove(0);
            }
        }
    }

    private void copyLog() {
        StringBuilder sb = new StringBuilder();
        sb.append("Kasir Nala ").append(Bridge.APP_VERSION).append('\n');
        sb.append("Android ").append(Build.VERSION.RELEASE).append(" API ").append(Build.VERSION.SDK_INT).append('\n');
        sb.append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append("Alamat ").append(currentUrl()).append("\n\n");
        synchronized (logs) {
            for (String l : logs) {
                sb.append(l).append('\n');
            }
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Kasir Nala", sb.toString()));
            }
            toast("Catatan teknis disalin. Tempel di WhatsApp.");
        } catch (Exception e) {
            toast("Gagal menyalin catatan.");
        }
    }

    /* ---------------- hasil cetak ke JavaScript ---------------- */

    /** Dipanggil dari Bridge setelah socket selesai, dari thread lain. */
    void bridgeDone(final String reqId, final boolean ok, final String msg) {
        addLog("cetak " + (ok ? "berhasil" : "GAGAL") + ": " + msg);
        final String payload;
        try {
            JSONObject o = new JSONObject();
            o.put("id", reqId == null ? "" : reqId);
            o.put("ok", ok);
            o.put("msg", msg == null ? "" : msg);
            payload = o.toString();
        } catch (Exception e) {
            return;
        }
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (web == null) {
                    return; // halaman sudah ditutup
                }
                web.evaluateJavascript(
                        "if(window.__nalaBridgeDone)window.__nalaBridgeDone(" + payload + ");", null);
            }
        });
    }

    /* ---------------- layar gagal muat ---------------- */

    private void showError(String detail) {
        if (errorBox != null) {
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.WHITE);
        int pad = dp(24);
        box.setPadding(pad, pad, pad, pad);

        TextView t = new TextView(this);
        t.setText("Halaman kasir tidak bisa dimuat.\n\nPeriksa tablet tersambung ke Wi-Fi LUNAPOS dan ada internet, lalu coba lagi.");
        t.setTextColor(Color.parseColor("#1D1D1F"));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        t.setGravity(Gravity.CENTER);
        box.addView(t);

        TextView d = new TextView(this);
        d.setText(detail == null ? "" : detail);
        d.setTextColor(Color.parseColor("#8E8E93"));
        d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        d.setGravity(Gravity.CENTER);
        d.setPadding(0, dp(10), 0, dp(20));
        box.addView(d);

        Button retry = new Button(this);
        retry.setText("Coba lagi");
        retry.setOnClickListener(v -> {
            hideError();
            open(currentUrl());
        });
        box.addView(retry);

        Button menu = new Button(this);
        menu.setText("Menu aplikasi");
        menu.setOnClickListener(v -> showMenu());
        box.addView(menu);

        errorBox = box;
        root.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void hideError() {
        if (errorBox != null) {
            root.removeView(errorBox);
            errorBox = null;
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /* ---------------- tombol kembali ---------------- */

    // Dipakai tombol kembali maupun gerakan geser-kembali.
    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            // tidak langsung keluar: kasir tidak boleh tertutup karena salah tekan
            showMenu();
        }
    }

    private void toast(String m) {
        Toast.makeText(this, m, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
