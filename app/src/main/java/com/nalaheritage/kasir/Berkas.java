package com.nalaheritage.kasir;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * Simpan dan bagikan berkas laporan, serta buka WhatsApp Business.
 *
 * WebView tidak bisa mengunduh berkas yang dibuat halaman (blob:), jadi halaman
 * mengirim isi berkasnya lewat NalaBridge.saveFile / shareFile.
 */
final class Berkas {

    static final String WA_BIZ = "com.whatsapp.w4b";
    static final String WA = "com.whatsapp";
    static final String FOLDER = "Nala Heritage";

    private Berkas() {
    }

    /** Nama berkas aman: tanpa garis miring dan karakter aneh. */
    static String safeName(String name) {
        String n = name == null ? "" : name.trim();
        n = n.replaceAll("[\\\\/:*?\"<>|\\r\\n]+", "-");
        if (n.isEmpty()) {
            n = "laporan";
        }
        if (n.length() > 120) {
            n = n.substring(n.length() - 120);
        }
        return n;
    }

    /**
     * Simpan ke folder Download/Nala Heritage. Mengembalikan keterangan lokasi
     * yang bisa ditampilkan ke kasir.
     */
    static String save(Context c, String name, String mime, byte[] data) throws Exception {
        String n = safeName(name);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = c.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, n);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime == null || mime.isEmpty() ? "application/octet-stream" : mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u == null) {
                throw new Exception("Tidak bisa membuat berkas di folder Download.");
            }
            try (OutputStream os = cr.openOutputStream(u)) {
                if (os == null) {
                    throw new Exception("Tidak bisa menulis berkas.");
                }
                os.write(data);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(u, done, null, null);
            return "Download/" + FOLDER + "/" + n;
        }
        // Android 9 ke bawah: folder milik aplikasi, tidak butuh izin penyimpanan
        File d = new File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), FOLDER);
        if (!d.exists() && !d.mkdirs()) {
            throw new Exception("Tidak bisa membuat folder unduhan.");
        }
        File f = new File(d, n);
        try (FileOutputStream os = new FileOutputStream(f)) {
            os.write(data);
        }
        return f.getAbsolutePath();
    }

    /** Tulis salinan ke cache/share untuk dibagikan, kembalikan alamat content://. */
    static Uri forShare(Context c, String name, byte[] data) throws Exception {
        File d = ShareProvider.dir(c);
        File[] old = d.listFiles();
        if (old != null) {
            long batas = System.currentTimeMillis() - 24L * 3600 * 1000;
            for (File o : old) {
                if (o.lastModified() < batas) {
                    o.delete();
                }
            }
        }
        File f = new File(d, safeName(name));
        try (FileOutputStream os = new FileOutputStream(f)) {
            os.write(data);
        }
        return ShareProvider.uriFor(f);
    }

    static boolean installed(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Kirim berkas. target "wabiz" = WhatsApp Business (kalau terpasang),
     * selain itu memakai pilihan aplikasi Android.
     * Mengembalikan "wabiz", "pilih" (lembar pilihan aplikasi).
     */
    static String share(Activity a, Uri uri, String mime, String text, String target) {
        Intent s = new Intent(Intent.ACTION_SEND);
        s.setType(mime == null || mime.isEmpty() ? "application/octet-stream" : mime);
        s.putExtra(Intent.EXTRA_STREAM, uri);
        if (text != null && !text.isEmpty()) {
            s.putExtra(Intent.EXTRA_TEXT, text);
        }
        s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if ("wabiz".equals(target) && installed(a, WA_BIZ)) {
            Intent w = new Intent(s);
            w.setPackage(WA_BIZ);
            try {
                a.startActivity(w);
                return "wabiz";
            } catch (ActivityNotFoundException ignore) {
                // jatuh ke lembar pilihan aplikasi
            }
        }
        Intent ch = Intent.createChooser(s, "Kirim laporan lewat");
        ch.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        a.startActivity(ch);
        return "pilih";
    }

    /** Apakah alamat ini link WhatsApp (chat, kirim pesan, atau undangan grup). */
    static boolean isWaLink(Uri u) {
        if (u == null) {
            return false;
        }
        String s = u.getScheme() == null ? "" : u.getScheme().toLowerCase(java.util.Locale.US);
        if ("whatsapp".equals(s)) {
            return true;
        }
        String h = u.getHost() == null ? "" : u.getHost().toLowerCase(java.util.Locale.US);
        return h.equals("wa.me") || h.equals("api.whatsapp.com") || h.equals("chat.whatsapp.com")
                || h.equals("web.whatsapp.com") || h.equals("whatsapp.com") || h.equals("www.whatsapp.com");
    }

    /**
     * Buka link WhatsApp, utamakan WhatsApp Business.
     * Mengembalikan "wabiz", "wa" (WhatsApp biasa karena Business tidak ada), atau "" kalau gagal.
     */
    static String openWa(Activity a, Uri u) {
        Uri target = u;
        // web.whatsapp.com tidak dikenali aplikasi; ubah ke api.whatsapp.com dengan isi yang sama
        if (u.getHost() != null && u.getHost().equalsIgnoreCase("web.whatsapp.com")) {
            target = u.buildUpon().authority("api.whatsapp.com").build();
        }
        Intent in = new Intent(Intent.ACTION_VIEW, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (installed(a, WA_BIZ)) {
            in.setPackage(WA_BIZ);
            try {
                a.startActivity(in);
                return "wabiz";
            } catch (ActivityNotFoundException ignore) {
                in.setPackage(null);
            }
        }
        try {
            a.startActivity(in);
            return "wa";
        } catch (Exception e) {
            return "";
        }
    }
}
