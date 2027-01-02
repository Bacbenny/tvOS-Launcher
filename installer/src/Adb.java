package com.techgenius.tvinstaller;

import java.io.*;
import java.math.BigInteger;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.*;
import java.util.Base64;

/** ADB qua Wi-Fi, tối thiểu: xác thực RSA, chạy lệnh và cài APK. */
final class Adb implements Closeable {
    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f,
            OKAY = 0x59414b4f, CLSE = 0x45534c43, WRTE = 0x45545257;

    private static final class Msg { int cmd, arg0, arg1; byte[] data; }

    private final Socket socket = new Socket();
    private final DataInputStream in;
    private final OutputStream out;
    private int nextId = 1;

    Adb(String host, File dir, int authTimeoutMs) throws Exception {
        KeyPair key = loadKey(dir);
        socket.connect(new InetSocketAddress(host, 5555), 6000);
        socket.setSoTimeout(authTimeoutMs);
        in = new DataInputStream(socket.getInputStream());
        out = socket.getOutputStream();
        send(CNXN, 0x01000000, 4096, "host::\0".getBytes(StandardCharsets.UTF_8));
        boolean signed = false;
        while (true) {
            Msg m = read();
            if (m.cmd == CNXN) { socket.setSoTimeout(90_000); return; }
            if (m.cmd != AUTH) continue;
            if (!signed) {
                Signature s = Signature.getInstance("NONEwithRSA");
                s.initSign(key.getPrivate());
                s.update(new byte[]{0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a,
                        0x05, 0x00, 0x04, 0x14});
                s.update(m.data);
                send(AUTH, 2, 0, s.sign());
                signed = true;
            } else {
                // TV chưa biết khóa này: gửi khóa công khai và chờ người dùng bấm "Cho phép".
                send(AUTH, 3, 0, publicKey((RSAPublicKey) key.getPublic()));
            }
        }
    }

    String shell(String command) throws IOException {
        int local = nextId++;
        send(OPEN, local, 0, ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8));
        return drain(local);
    }

    String install(InputStream apk, long size) throws IOException {
        int local = nextId++;
        send(OPEN, local, 0, ("exec:cmd package install -r -S " + size + "\0").getBytes(StandardCharsets.UTF_8));
        int remote = waitOkay(local);
        byte[] buf = new byte[4096];
        for (int n; (n = apk.read(buf)) > 0; ) {
            byte[] chunk = new byte[n];
            System.arraycopy(buf, 0, chunk, 0, n);
            send(WRTE, local, remote, chunk);
            waitOkay(local);
        }
        return drain(local);
    }

    private int waitOkay(int local) throws IOException {
        while (true) {
            Msg m = read();
            if (m.arg1 != local) continue;
            if (m.cmd == OKAY) return m.arg0;
            if (m.cmd == CLSE) throw new IOException("TV đóng kết nối khi đang cài");
        }
    }

    private String drain(int local) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        while (true) {
            Msg m = read();
            if (m.arg1 != local) continue;
            if (m.cmd == WRTE) {
                result.write(m.data);
                send(OKAY, local, m.arg0, new byte[0]);
            } else if (m.cmd == CLSE) {
                send(CLSE, local, m.arg0, new byte[0]);
                return new String(result.toByteArray(), StandardCharsets.UTF_8).trim();
            }
        }
    }

    private void send(int cmd, int arg0, int arg1, byte[] data) throws IOException {
        int sum = 0;
        for (byte b : data) sum += b & 0xff;
        ByteBuffer p = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        p.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.length).putInt(sum).putInt(~cmd).put(data);
        out.write(p.array());
        out.flush();
    }

    private Msg read() throws IOException {
        byte[] head = new byte[24];
        in.readFully(head);
        ByteBuffer h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg();
        m.cmd = h.getInt();
        m.arg0 = h.getInt();
        m.arg1 = h.getInt();
        int len = h.getInt();
        if (len < 0 || len > 1 << 20) throw new IOException("Gói ADB không hợp lệ");
        m.data = new byte[len];
        in.readFully(m.data);
        return m;
    }

    private static KeyPair loadKey(File dir) throws Exception {
        File priv = new File(dir, "adbkey"), pub = new File(dir, "adbkey.pub");
        KeyFactory f = KeyFactory.getInstance("RSA");
        if (priv.exists() && pub.exists()) {
            return new KeyPair(f.generatePublic(new X509EncodedKeySpec(Files.readAllBytes(pub.toPath()))),
                    f.generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(priv.toPath()))));
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair k = g.generateKeyPair();
        Files.write(priv.toPath(), k.getPrivate().getEncoded());
        Files.write(pub.toPath(), k.getPublic().getEncoded());
        return k;
    }

    /** Định dạng khóa công khai riêng của adbd. */
    private static byte[] publicKey(RSAPublicKey key) {
        BigInteger n = key.getModulus(), r32 = BigInteger.ONE.shiftLeft(32);
        ByteBuffer b = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64).putInt(r32.subtract(n.mod(r32).modInverse(r32)).intValue());
        putNumber(b, n);
        putNumber(b, BigInteger.ONE.shiftLeft(4096).mod(n));
        b.putInt(key.getPublicExponent().intValue());
        return (Base64.getEncoder().encodeToString(b.array()) + " tvinstaller@phone\0")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static void putNumber(ByteBuffer b, BigInteger v) {
        for (int i = 0; i < 64; i++) b.putInt(v.shiftRight(32 * i).intValue());
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
