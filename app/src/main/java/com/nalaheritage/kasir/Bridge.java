package com.nalaheritage.kasir;

import android.util.Base64;
import android.webkit.JavascriptInterface;

import org.json.JSONObject;

/**
 * Jembatan antara halaman kasir (JavaScript) dan Android.
 * Dipanggil dari lib/nala-print.js sebagai window.NalaBridge.
 *
 * Sengaja dibuat umum: kalau nanti iWare mau dipindah ke Bluetooth native,
 * cukup tambah via "bt" di sini tanpa mengubah halaman kasir lagi.
 */
public class Bridge {

    static final String APP_VERSION = "1.0.0";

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
        } catch (Exception ignore) {
            return "{\"app\":\"kasir-nala\",\"net\":true,\"intent\":true}";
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
