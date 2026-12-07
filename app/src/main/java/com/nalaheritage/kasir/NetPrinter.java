package com.nalaheritage.kasir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;

/**
 * Kirim byte ESC/POS mentah ke printer jaringan (Epson dapur: 192.168.23.10 port 9100).
 * Sama seperti perintah "nc 192.168.23.10 9100" yang sudah terbukti berhasil dari Mac.
 * Tidak ada HTTP, tidak ada ePOS, tidak ada RawBT.
 */
final class NetPrinter {

    private NetPrinter() {
    }

    /** Lempar Exception dengan pesan Bahasa Indonesia kalau gagal. */
    static void send(String host, int port, byte[] data, int timeoutMs) throws Exception {
        if (data == null || data.length == 0) {
            throw new Exception("Tidak ada data untuk dicetak.");
        }
        if (host == null || host.trim().isEmpty()) {
            throw new Exception("Alamat IP printer belum diisi di layar Printer.");
        }
        host = host.trim();
        if (!isLocalIp(host)) {
            throw new Exception("Alamat \"" + host + "\" bukan IP jaringan lokal. Contoh yang benar: 192.168.23.10");
        }
        if (port < 1 || port > 65535) {
            throw new Exception("Port printer tidak valid: " + port);
        }
        if (timeoutMs < 1000) {
            timeoutMs = 1000;
        }
        if (timeoutMs > 20000) {
            timeoutMs = 20000;
        }

        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(timeoutMs);
            OutputStream out = socket.getOutputStream();
            out.write(data);
            out.flush();
            // beri waktu printer menarik data sebelum socket ditutup
            try {
                Thread.sleep(150);
            } catch (InterruptedException ignore) {
                Thread.currentThread().interrupt();
            }
        } catch (SocketTimeoutException e) {
            throw new Exception("Printer " + host + ":" + port + " tidak menjawab. Periksa printer menyala dan tablet ada di Wi-Fi LUNAPOS.");
        } catch (ConnectException e) {
            throw new Exception("Tidak bisa menyambung ke " + host + ":" + port + ". Periksa IP printer dan Wi-Fi LUNAPOS.");
        } catch (NoRouteToHostException e) {
            throw new Exception("Tidak ada jalur ke " + host + ". Tablet mungkin tersambung ke Wi-Fi lain.");
        } catch (IOException e) {
            String m = e.getMessage() == null ? "" : (" (" + e.getMessage() + ")");
            throw new Exception("Gagal mengirim ke printer " + host + ":" + port + m);
        } finally {
            try {
                socket.close();
            } catch (IOException ignore) {
                // tidak apa-apa
            }
        }
    }

    /**
     * Status real-time printer: untuk tiap n kirim DLE EOT n (0x10 0x04 n), tunggu satu byte balasan.
     * Satu perintah dikirim, balasannya dibaca, baru perintah berikutnya.
     * Tidak ada balasan dalam batas waktu = 0. Seluruh pengecekan dibatasi ±5 detik supaya
     * halaman kasir (yang menunggu 6 detik) selalu mendapat jawaban.
     * Lempar Exception "Tidak bisa menyambung ke IP:port" kalau socket tidak bisa dibuka.
     */
    static int[] query(String host, int port, int[] cmds, int timeoutMs) throws Exception {
        if (host == null || host.trim().isEmpty()) {
            throw new Exception("Alamat IP printer belum diisi di layar Printer.");
        }
        host = host.trim();
        if (!isLocalIp(host)) {
            throw new Exception("Alamat \"" + host + "\" bukan IP jaringan lokal. Contoh yang benar: 192.168.23.10");
        }
        if (port < 1 || port > 65535) {
            throw new Exception("Port printer tidak valid: " + port);
        }
        if (timeoutMs < 300) {
            timeoutMs = 300;
        }
        if (timeoutMs > 5000) {
            timeoutMs = 5000;
        }
        int[] res = new int[cmds.length];
        long deadline = System.currentTimeMillis() + 5000;
        Socket socket = new Socket();
        try {
            try {
                socket.connect(new InetSocketAddress(host, port), timeoutMs);
            } catch (IOException e) {
                throw new Exception("Tidak bisa menyambung ke " + host + ":" + port);
            }
            socket.setTcpNoDelay(true);
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            // beri sebentar waktu untuk byte yang dikirim printer begitu tersambung, supaya ikut dibuang
            try {
                Thread.sleep(60);
            } catch (InterruptedException ignore) {
                Thread.currentThread().interrupt();
            }
            for (int i = 0; i < cmds.length; i++) {
                long left = deadline - System.currentTimeMillis();
                if (left < 100) {
                    res[i] = 0; // waktu habis: sisanya dianggap tidak dijawab
                    continue;
                }
                int n = cmds[i] < 1 || cmds[i] > 4 ? 1 : cmds[i];
                try {
                    // buang byte lama yang mungkin tertinggal (mis. status otomatis printer)
                    while (in.available() > 0) {
                        if (in.read() < 0) {
                            break;
                        }
                    }
                    out.write(new byte[]{0x10, 0x04, (byte) n});
                    out.flush();
                    // Jawaban DLE EOT Epson selalu berpola tetap: bit 1 dan 4 = 1, bit 0 dan 7 = 0.
                    // Byte lain (status otomatis yang datang terlambat, sisa data) dilewati.
                    long until = System.currentTimeMillis() + Math.min(timeoutMs, left);
                    int got = 0;
                    while (true) {
                        long wait = until - System.currentTimeMillis();
                        if (wait <= 0) {
                            break;
                        }
                        socket.setSoTimeout((int) Math.max(1, wait));
                        int b = in.read();
                        if (b < 0) {
                            break;
                        }
                        if ((b & 0x93) == 0x12) {
                            got = b & 0xFF;
                            break;
                        }
                    }
                    res[i] = got;
                } catch (SocketTimeoutException e) {
                    res[i] = 0;
                } catch (IOException e) {
                    res[i] = 0; // sambungan putus di tengah: sisanya 0
                }
            }
        } finally {
            try {
                socket.close();
            } catch (IOException ignore) {
                // tidak apa-apa
            }
        }
        return res;
    }

    /**
     * Hanya izinkan IP jaringan lokal: 10.x, 172.16-31.x, 192.168.x, dan localhost.
     * Pengaman supaya salah ketik tidak mengirim isi struk ke alamat internet.
     */
    static boolean isLocalIp(String host) {
        if ("localhost".equalsIgnoreCase(host)) {
            return true;
        }
        String[] p = host.split("\\.");
        if (p.length != 4) {
            return false;
        }
        int[] n = new int[4];
        for (int i = 0; i < 4; i++) {
            try {
                n[i] = Integer.parseInt(p[i]);
            } catch (NumberFormatException e) {
                return false;
            }
            if (n[i] < 0 || n[i] > 255) {
                return false;
            }
        }
        if (n[0] == 10) {
            return true;
        }
        if (n[0] == 127) {
            return true;
        }
        if (n[0] == 192 && n[1] == 168) {
            return true;
        }
        return n[0] == 172 && n[1] >= 16 && n[1] <= 31;
    }
}
