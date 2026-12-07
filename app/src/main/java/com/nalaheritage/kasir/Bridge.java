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

    static final String APP_VERSION = "1.1.1";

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
