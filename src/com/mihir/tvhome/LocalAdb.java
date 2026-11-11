package com.mihir.tvhome;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

import javax.crypto.Cipher;

/**
 * Minimal ADB client that talks to this TV's own adbd on 127.0.0.1:5555, so the launcher can run the few shell
 * commands an app is not allowed to run (see {@link ArcRescue}). The first connection makes the TV show the usual
 * "Allow USB debugging?" prompt; choose "Always allow" once and it never asks again.
 */
final class LocalAdb {
    private static final int A_CNXN = 0x4e584e43, A_AUTH = 0x48545541, A_OPEN = 0x4e45504f,
            A_OKAY = 0x59414b4f, A_CLSE = 0x45534c43, A_WRTE = 0x45545257;
    private static final int AUTH_TOKEN = 1, AUTH_SIGNATURE = 2, AUTH_RSAPUBLICKEY = 3;
    private static final int VERSION = 0x01000000, MAX_DATA = 4096;
    private static final byte[] SHA1_PREFIX = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};

    private LocalAdb() { }

    /**
     * Runs a shell command and returns its output.
     * @param authWaitMs how long to wait for the user to accept the prompt the first time
     */
    static String shell(Context ctx, String cmd, int authWaitMs) throws Exception {
        KeyPair kp = loadOrCreateKey(ctx);
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", 5555), 5000);
            s.setSoTimeout(5000);
            DataInputStream in = new DataInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();

            send(out, A_CNXN, VERSION, MAX_DATA, "host::\0".getBytes("UTF-8"));
            boolean sentKey = false;
            while (true) {
                Msg m = read(in);
                if (m.cmd == A_CNXN) break;
                if (m.cmd != A_AUTH) throw new IOException("unexpected reply " + Integer.toHexString(m.cmd));
                if (!sentKey && m.arg0 == AUTH_TOKEN) {
                    send(out, A_AUTH, AUTH_SIGNATURE, 0, sign(kp.getPrivate(), m.data));
                    // If the key is already trusted the next reply is CNXN; otherwise adbd asks again and we offer it.
                    sentKey = true;
                    continue;
                }
                // adbd did not know the signature: offer the public key. The TV now shows the prompt; wait for the answer.
                send(out, A_AUTH, AUTH_RSAPUBLICKEY, 0, publicKeyBlob((RSAPublicKey) kp.getPublic()));
                s.setSoTimeout(authWaitMs);
            }
            s.setSoTimeout(10000);

            send(out, A_OPEN, 1, 0, ("shell:" + cmd + "\0").getBytes("UTF-8"));
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            int remoteId = 0;
            while (true) {
                Msg m = read(in);
                if (m.cmd == A_OKAY) { remoteId = m.arg0; continue; }
                if (m.cmd == A_WRTE) {
                    result.write(m.data);
                    send(out, A_OKAY, 1, m.arg0, new byte[0]);
                    continue;
                }
                if (m.cmd == A_CLSE) break;
            }
            return result.toString("UTF-8");
        }
    }

    // ---------------------------------------------------------------- wire format

    private static final class Msg { int cmd, arg0, arg1; byte[] data; }

    private static void send(OutputStream out, int cmd, int arg0, int arg1, byte[] data) throws IOException {
        int sum = 0;
        for (byte b : data) sum += b & 0xff;
        ByteBuffer h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        h.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.length).putInt(sum).putInt(cmd ^ 0xffffffff);
        out.write(h.array());
        out.write(data);
        out.flush();
    }

    private static Msg read(DataInputStream in) throws IOException {
        byte[] hb = new byte[24];
        in.readFully(hb);
        ByteBuffer h = ByteBuffer.wrap(hb).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg();
        m.cmd = h.getInt();
        m.arg0 = h.getInt();
        m.arg1 = h.getInt();
        int len = h.getInt();
        if (len < 0 || len > (1 << 20)) throw new IOException("bad length " + len);
        m.data = new byte[len];
        in.readFully(m.data);
        return m;
    }

    // ---------------------------------------------------------------- keys

    private static KeyPair loadOrCreateKey(Context ctx) throws Exception {
        File priv = new File(ctx.getFilesDir(), "adbkey.pk8"), pub = new File(ctx.getFilesDir(), "adbkey.x509");
        KeyFactory kf = KeyFactory.getInstance("RSA");
        if (priv.exists() && pub.exists()) {
            try {
                return new KeyPair(kf.generatePublic(new X509EncodedKeySpec(readAll(pub))),
                        kf.generatePrivate(new PKCS8EncodedKeySpec(readAll(priv))));
            } catch (Exception ignored) { /* corrupt: make a new one */ }
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        write(priv, kp.getPrivate().getEncoded());
        write(pub, kp.getPublic().getEncoded());
        return kp;
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    private static void write(File f, byte[] d) throws IOException {
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(d); }
    }

    /** adbd signs-checks the raw 20-byte token as if it were a SHA-1 digest: PKCS#1 v1.5 padding + SHA-1 DigestInfo. */
    private static byte[] sign(PrivateKey key, byte[] token) throws Exception {
        byte[] block = new byte[256];
        int tail = SHA1_PREFIX.length + token.length;
        block[1] = 1;
        for (int i = 2; i < block.length - tail - 1; i++) block[i] = (byte) 0xff;
        System.arraycopy(SHA1_PREFIX, 0, block, block.length - tail, SHA1_PREFIX.length);
        System.arraycopy(token, 0, block, block.length - token.length, token.length);
        Cipher c = Cipher.getInstance("RSA/ECB/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key);
        return c.doFinal(block);
    }

    /** The key in the Android "RSAPublicKey" struct layout adbd expects, base64 with a trailing comment. */
    private static byte[] publicKeyBlob(RSAPublicKey key) throws Exception {
        BigInteger n = key.getModulus();
        BigInteger r32 = BigInteger.ZERO.setBit(32);
        int n0inv = n.remainder(r32).modInverse(r32).negate().intValue();
        BigInteger rr = BigInteger.ZERO.setBit(2048).pow(2).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64).putInt(n0inv);
        putWords(b, n);
        putWords(b, rr);
        b.putInt(key.getPublicExponent().intValue());
        String s = Base64.encodeToString(b.array(), Base64.NO_WRAP) + " tvhome@tv\0";
        return s.getBytes("UTF-8");
    }

    private static void putWords(ByteBuffer b, BigInteger v) {
        BigInteger mask = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);
        for (int i = 0; i < 64; i++) {
            b.putInt(v.and(mask).intValue());
            v = v.shiftRight(32);
        }
    }
}
