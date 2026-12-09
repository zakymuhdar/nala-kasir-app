package com.nalaheritage.kasir;

import android.util.Base64;
import android.webkit.JavascriptInterface;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Jembatan antara halaman kasir (JavaScript) dan Android.
 * Dipanggil dari lib/nala-print.js sebagai window.NalaBridge.
 *
 * Sengaja dibuat umum: kalau nanti iWare mau dipindah ke Bluetooth native,
 * cukup tambah via "bt" di sini tanpa mengubah halaman kasir lagi.
 */
public class Bridge {

    static final String APP_VERSION = "1.2.0";

    private final MainActivity act;

    Bridge(MainActivity act) {
        this.act = act;
    }

    /** Dipakai halaman kasir untuk tahu aplikasi native ada dan apa yang didukung. */
    @JavascriptInterface
    public String info() {
        JSONObject o = new JSONObject();
        try {
            o.put("app", "kasir-nala");
            o.put("version", APP_VERSION);
            o.put("net", true);     // cetak langsung ke IP:port
            o.put("intent", true);  // RawBT / Open ESC/POS tetap bisa dipanggil
            o.put("bt", false);     // Bluetooth native: belum
            o.put("query", true);   // baca status printer (DLE EOT) lewat query()
            o.put("save", true);    // simpan berkas laporan ke Download lewat saveFile()
            o.put("share", true);   // kirim berkas lewat shareFile()
            o.put("wa", true);      // buka link WhatsApp lewat openWa(), utamakan WA Business
            o.put("waBiz", Berkas.installed(act, Berkas.WA_BIZ));
        } catch (Exception ignore) {
            return "{\"app\":\"kasir-nala\",\"net\":true,\"intent\":true,\"query\":true}";
        }
        return o.toString();
    }

    /**
     * Cetak byte mentah. Tidak memblokir halaman: hasil dikirim balik lewat
     * window.__nalaBridgeDone({id, ok, msg}).
     *
     * json: {"via":"net","ip":"192.168.23.10","port":9100,"data":"<base64>","timeout":8000}
     */
    @JavascriptInterface
    public void print(final String json, final String reqId) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                String msg = "";
                try {
                    JSONObject o = new JSONObject(json == null ? "{}" : json);
                    String via = o.optString("via", "net");
                    if (!"net".equals(via)) {
                        throw new Exception("Mode cetak \"" + via + "\" belum didukung aplikasi.");
                    }
                    byte[] data = Base64.decode(o.optString("data", ""), Base64.DEFAULT);
                    NetPrinter.send(
                            o.optString("ip", ""),
                            o.optInt("port", 9100),
                            data,
                            o.optInt("timeout", 8000));
                    ok = true;
                    msg = data.length + " byte terkirim";
                } catch (IllegalArgumentException e) {
                    msg = "Data cetak rusak (base64 tidak valid).";
                } catch (Throwable t) {
                    msg = t.getMessage() == null ? "Gagal cetak." : t.getMessage();
                }
                act.bridgeDone(reqId, ok, msg);
            }
        }, "nala-print").start();
    }

    /**
     * Baca status printer jaringan dengan perintah real-time DLE EOT n (0x10 0x04 n).
     * Tidak memblokir halaman: hasil dikirim lewat window.__nalaBridgeDone({id, ok, msg}),
     * msg = string JSON berisi satu angka 0-255 per perintah, mis. "[22,18,18,18]".
     * Perintah yang tidak dijawab printer bernilai 0.
     *
     * json: {"ip":"192.168.23.10","port":9100,"cmds":[1,2,3,4],"timeout":3000}
     */
    @JavascriptInterface
    public void query(final String json, final String reqId) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                String msg = "";
                String host = "";
                int port = 9100;
                try {
                    JSONObject o = new JSONObject(json == null ? "{}" : json);
                    host = o.optString("ip", "").trim();
                    port = o.optInt("port", 9100);
                    JSONArray a = o.optJSONArray("cmds");
                    int[] cmds;
                    if (a == null || a.length() == 0) {
                        cmds = new int[]{1, 2, 3, 4};
                    } else {
                        cmds = new int[Math.min(a.length(), 8)];
                        for (int i = 0; i < cmds.length; i++) {
                            cmds[i] = a.optInt(i, 1);
                        }
                    }
                    int[] r = NetPrinter.query(host, port, cmds, o.optInt("timeout", 3000));
                    JSONArray out = new JSONArray();
                    for (int v : r) {
                        out.put(v);
                    }
                    ok = true;
                    msg = out.toString();
                } catch (Throwable t) {
                    msg = t.getMessage() == null ? ("Tidak bisa menyambung ke " + host + ":" + port) : t.getMessage();
                }
                act.bridgeDone(reqId, ok, msg);
            }
        }, "nala-query").start();
    }

        /* ---------------- berkas laporan dan WhatsApp Business ---------------- */

    private static String res(boolean ok, String key, String val) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", ok);
            o.put(key, val == null ? "" : val);
            return o.toString();
        } catch (Exception e) {
            return ok ? "{\"ok\":true}" : "{\"ok\":false}";
        }
    }

    /**
     * Simpan berkas (isi base64) ke Download/Nala Heritage.
     * Hasil: {"ok":true,"path":"Download/Nala Heritage/x.xlsx"} atau {"ok":false,"msg":"..."}
     */
    @JavascriptInterface
    public String saveFile(String name, String mime, String b64) {
        try {
            byte[] data = Base64.decode(b64 == null ? "" : b64, Base64.DEFAULT);
            String where = Berkas.save(act, name, mime, data);
            act.addLog("simpan berkas: " + where + " (" + data.length + " byte)");
            return res(true, "path", where);
        } catch (Throwable t) {
            act.addLog("simpan berkas GAGAL: " + t);
            return res(false, "msg", t.getMessage() == null ? "Gagal menyimpan berkas." : t.getMessage());
        }
    }

    /**
     * Kirim berkas ke aplikasi lain. target "wabiz" = WhatsApp Business.
     * Hasil: {"ok":true,"via":"wabiz"|"pilih"} atau {"ok":false,"msg":"..."}
     */
    @JavascriptInterface
    public String shareFile(String name, String mime, String b64, final String text, final String target) {
        try {
            byte[] data = Base64.decode(b64 == null ? "" : b64, Base64.DEFAULT);
            final android.net.Uri uri = Berkas.forShare(act, name, data);
            final String m = mime;
            final boolean biz = "wabiz".equals(target) && Berkas.installed(act, Berkas.WA_BIZ);
            act.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Berkas.share(act, uri, m, text, target);
                    } catch (Throwable t) {
                        act.addLog("kirim berkas GAGAL: " + t);
                    }
                }
            });
            act.addLog("kirim berkas " + name + " lewat " + (biz ? "WA Business" : "pilihan aplikasi"));
            return res(true, "via", biz ? "wabiz" : "pilih");
        } catch (Throwable t) {
            act.addLog("kirim berkas GAGAL: " + t);
            return res(false, "msg", t.getMessage() == null ? "Gagal menyiapkan berkas." : t.getMessage());
        }
    }

    /**
     * Buka link WhatsApp (https://wa.me/62..?text=..), utamakan WhatsApp Business.
     * Hasil: {"ok":true,"via":"wabiz"|"wa"}
     */
    @JavascriptInterface
    public String openWa(final String url) {
        final android.net.Uri u = android.net.Uri.parse(url == null ? "" : url);
        final boolean biz = Berkas.installed(act, Berkas.WA_BIZ);
        act.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (Berkas.openWa(act, u).isEmpty()) {
                    act.addLog("buka WhatsApp GAGAL: " + url);
                }
            }
        });
        return res(true, "via", biz ? "wabiz" : "wa");
    }

    /** Buka menu aplikasi (muat ulang, ubah alamat, catatan teknis). */
    @JavascriptInterface
    public void openMenu() {
        act.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                act.showMenu();
            }
        });
    }

    /** reload(true) = muat ulang paksa: hapus cache dan service worker lalu muat lagi. */
    @JavascriptInterface
    public void reload(final boolean hard) {
        act.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (hard) {
                    act.hardReload();
                } else {
                    act.softReload();
                }
            }
        });
    }

    /** Catatan dari halaman kasir supaya ikut terbawa saat menyalin catatan teknis. */
    @JavascriptInterface
    public void log(String line) {
        act.addLog("web: " + line);
    }
}
