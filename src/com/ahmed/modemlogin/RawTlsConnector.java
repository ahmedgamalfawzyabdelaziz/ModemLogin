package com.ahmed.modemlogin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.Socket;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.asn1.x509.Certificate;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;

/**
 * A hand-written TLS 1.0 client for exactly the handshake the modem accepts: our own ClientHello
 * (32 suites, no extensions at all, TLSv1 record), RSA key exchange, AES-256-CBC with HMAC-SHA1,
 * RFC 2246 PRF and record layer. It exists because the modem answers handshake_failure(40) to
 * BouncyCastle's ClientHello but a ServerHello to this one, and the difference is in the hello bytes.
 *
 * Only the suites the modem can name are supported (0x0035, 0x002f, 0x000a). The certificate is parsed
 * for its RSA public key but not validated, same posture as the rest of the app: it is the LAN modem.
 */
public final class RawTlsConnector implements TlsConnector {
    private static final int TLS10 = 0x0301;
    private static final int SUITE_AES256_SHA = 0x0035;
    private static final int SUITE_AES128_SHA = 0x002F;
    private static final int SUITE_3DES_SHA = 0x000A;

    /** The session id the last handshake was offered, or null. Diagnostics only, never sent anywhere. */
    static volatile byte[] lastSessionId;

    public String name() { return "RAW"; }

    public String[] supportedSuites() {
        return new String[] { "TLS_RSA_WITH_AES_256_CBC_SHA", "TLS_RSA_WITH_AES_128_CBC_SHA", "TLS_RSA_WITH_3DES_EDE_CBC_SHA" };
    }

    public TlsSession connect(Socket raw, String host, int port, String protocol, String[] suites, boolean bare)
            throws IOException {
        if (!"TLSv1".equals(protocol))
            throw new IOException("RAW speaks TLSv1 only, not " + protocol);
        return handshake(raw, host);
    }

    // ------------------------------------------------------------------ handshake

    private TlsSession handshake(Socket raw, String host) throws IOException {
        SecureRandom rnd = new SecureRandom();
        InputStream in = raw.getInputStream();
        OutputStream out = raw.getOutputStream();

        byte[] hello = RawProbe.buildHello(host, TLS10, TLS10, false);
        // the hello carries its own 32-byte random; key derivation must use exactly that one
        byte[] clientRandom = new byte[32];
        System.arraycopy(hello, 11, clientRandom, 0, 32);
        byte[] helloHandshake = new byte[hello.length - 5];
        System.arraycopy(hello, 5, helloHandshake, 0, helloHandshake.length);
        out.write(hello);
        out.flush();

        MessageDigest md5 = md5(), sha1 = sha1();
        md5.update(helloHandshake);
        sha1.update(helloHandshake);

        byte[] serverRandom = null;
        int suite = -1;
        byte[] certDer = null;
        boolean done = false;
        while (!done) {
            Record r = readRecord(in, null);
            if (r.type == 21) throw new IOException("alert from server: " + alert(r.data));
            if (r.type != 22) continue;
            int p = 0;
            while (p + 4 <= r.data.length) {
                int type = r.data[p] & 0xff;
                int len = ((r.data[p + 1] & 0xff) << 16) | ((r.data[p + 2] & 0xff) << 8) | (r.data[p + 3] & 0xff);
                if (p + 4 + len > r.data.length) break;
                byte[] msg = new byte[4 + len];
                System.arraycopy(r.data, p, msg, 0, 4 + len);
                p += 4 + len;
                if (type == 2) {                       // ServerHello
                    md5.update(msg); sha1.update(msg);
                    int q = 4;
                    int ver = ((r.data[q] & 0xff) << 8) | (r.data[q + 1] & 0xff);
                    if (ver != TLS10) throw new IOException("server chose version 0x" + Integer.toHexString(ver));
                    q += 2;
                    serverRandom = new byte[32];
                    System.arraycopy(r.data, q, serverRandom, 0, 32);
                    q += 32;
                    int sidLen = r.data[q] & 0xff;
                    // Kept only so the diagnostics screen can ask whether the modem would resume it.
                    if (sidLen > 0 && q + 1 + sidLen <= r.data.length) {
                        byte[] sid = new byte[sidLen];
                        System.arraycopy(r.data, q + 1, sid, 0, sidLen);
                        lastSessionId = sid;
                    } else {
                        lastSessionId = null;
                    }
                    q += 1 + sidLen;
                    suite = ((r.data[q] & 0xff) << 8) | (r.data[q + 1] & 0xff);
                    if (suite != SUITE_AES256_SHA && suite != SUITE_AES128_SHA && suite != SUITE_3DES_SHA)
                        throw new IOException("server chose unsupported suite 0x" + Integer.toHexString(suite));
                } else if (type == 11) {               // Certificate
                    md5.update(msg); sha1.update(msg);
                    int q = 4;
                    int listLen = ((r.data[q] & 0xff) << 16) | ((r.data[q + 1] & 0xff) << 8) | (r.data[q + 2] & 0xff);
                    q += 3;
                    int certLen = ((r.data[q] & 0xff) << 16) | ((r.data[q + 1] & 0xff) << 8) | (r.data[q + 2] & 0xff);
                    q += 3;
                    if (certLen <= 0 || certLen > listLen) throw new IOException("bad certificate list");
                    certDer = new byte[certLen];
                    System.arraycopy(r.data, q, certDer, 0, certLen);
                } else if (type == 14) {               // ServerHelloDone
                    md5.update(msg); sha1.update(msg);
                    done = true;
                } else if (type == 12 || type == 13) {
                    throw new IOException("server sent ServerKeyExchange/CertificateRequest; not supported by RAW");
                }
            }
        }
        if (serverRandom == null || certDer == null) throw new IOException("incomplete handshake from server");

        // ClientKeyExchange: RSA-encrypt the premaster secret with the server's public key.
        byte[] premaster = new byte[48];
        premaster[0] = (byte) 0x03;
        premaster[1] = (byte) 0x01;
        byte[] tail = new byte[46];
        rnd.nextBytes(tail);
        System.arraycopy(tail, 0, premaster, 2, 46);
        byte[] encrypted = rsaEncrypt(certDer, premaster);
        byte[] ckeBody = new byte[2 + encrypted.length];
        ckeBody[0] = (byte) ((encrypted.length >> 8) & 0xff);
        ckeBody[1] = (byte) (encrypted.length & 0xff);
        System.arraycopy(encrypted, 0, ckeBody, 2, encrypted.length);
        byte[] cke = handshakeMessage(16, ckeBody);
        md5.update(cke); sha1.update(cke);
        out.write(record(22, cke, null, 0));
        out.flush();

        // Keys.
        // RFC 2246: master_secret = PRF(pre_master, "master secret", client_random + server_random)
        byte[] master = prf(premaster, "master secret", concat(clientRandom, serverRandom), 48);
        int macLen = 20, keyLen = suite == SUITE_AES256_SHA ? 32 : (suite == SUITE_AES128_SHA ? 16 : 24);
        int ivLen = suite == SUITE_3DES_SHA ? 8 : 16;
        byte[] block = prf(master, "key expansion", concat(serverRandom, clientRandom), 2 * (macLen + keyLen + ivLen));
        Keys keys = new Keys(block, macLen, keyLen, ivLen);

        // ChangeCipherSpec, then the encrypted Finished.
        out.write(new byte[] { 20, 0x03, 0x01, 0x00, 0x01, 0x01 });
        out.flush();
        byte[] clientVerify = prf(master, "client finished", transcriptHash(md5, sha1), 12);
        byte[] fin = handshakeMessage(20, clientVerify);
        md5.update(fin); sha1.update(fin);
        RecordState writeState = new RecordState(keys.clientMac, keys.clientKey, keys.clientIv, suite);
        out.write(record(22, fin, writeState, 0));
        out.flush();

        // Server ChangeCipherSpec + Finished.
        Record ccs = readRecord(in, null);
        if (ccs.type != 20) throw new IOException("expected ChangeCipherSpec, got record type " + ccs.type);
        RecordState readState = new RecordState(keys.serverMac, keys.serverKey, keys.serverIv, suite);
        Record sfin = readRecord(in, readState);
        if (sfin.type == 21) throw new IOException("alert after our Finished: " + alert(sfin.data));
        if (sfin.type != 22 || sfin.data.length < 16) throw new IOException("expected server Finished");
        byte[] expect = prf(master, "server finished", transcriptHash(md5, sha1), 12);
        boolean ok = true;
        for (int i = 0; i < 12; i++) if (sfin.data[4 + i] != expect[i]) ok = false;
        if (!ok) throw new IOException("server Finished did not verify");

        return new RawSession(in, out, readState, writeState);
    }

    // ------------------------------------------------------------------ session

    private static final class RawSession implements TlsSession {
        private final InputStream in;
        private final OutputStream out;
        private final RecordState readState;
        private final RecordState writeState;
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        private byte[] buf = new byte[0];
        private int pos;
        private final InputStream plain = new InputStream() {
            public int read() throws IOException {
                byte[] one = new byte[1];
                int n = read(one, 0, 1);
                return n <= 0 ? -1 : (one[0] & 0xff);
            }
            public int read(byte[] b, int off, int len) throws IOException {
                if (pos >= buf.length) {
                    Record r = readRecord(in, readState);
                    if (r.type == 21) return -1;                 // close_notify or alert
                    buf = r.data; pos = 0;
                    if (buf.length == 0) return -1;
                }
                int n = Math.min(len, buf.length - pos);
                System.arraycopy(buf, pos, b, off, n);
                pos += n;
                return n;
            }
        };
        private final OutputStream plainOut = new OutputStream() {
            public void write(int b) throws IOException { write(new byte[] { (byte) b }, 0, 1); }
            public void write(byte[] b, int off, int len) throws IOException {
                out.write(record(23, java.util.Arrays.copyOfRange(b, off, off + len), writeState, 0));
                out.flush();
            }
        };

        RawSession(InputStream in, OutputStream out, RecordState r, RecordState w) {
            this.in = in; this.out = out; this.readState = r; this.writeState = w;
        }

        public InputStream getInputStream() { return plain; }
        public OutputStream getOutputStream() { return plainOut; }
        public String getProtocol() { return "TLSv1"; }
        public String getCipherSuite() {
            return writeState.suite == SUITE_AES256_SHA ? "TLS_RSA_WITH_AES_256_CBC_SHA"
                    : writeState.suite == SUITE_AES128_SHA ? "TLS_RSA_WITH_AES_128_CBC_SHA"
                    : "TLS_RSA_WITH_3DES_EDE_CBC_SHA";
        }
        public void close() throws IOException {
            try {
                out.write(new byte[] { 21, 0x03, 0x01, 0x00, 0x02, 0x01, 0x00 });
                out.flush();
            } catch (IOException ignored) { }
            in.close();
            out.close();
        }
    }

    // ------------------------------------------------------------------ record layer

    private static final class Keys {
        final byte[] clientMac, serverMac, clientKey, serverKey, clientIv, serverIv;
        Keys(byte[] b, int macLen, int keyLen, int ivLen) {
            int p = 0;
            clientMac = slice(b, p, macLen); p += macLen;
            serverMac = slice(b, p, macLen); p += macLen;
            clientKey = slice(b, p, keyLen); p += keyLen;
            serverKey = slice(b, p, keyLen); p += keyLen;
            clientIv = slice(b, p, ivLen); p += ivLen;
            serverIv = slice(b, p, ivLen);
        }
    }

    private static final class RecordState {
        final byte[] macKey, key;
        byte[] iv;
        final int suite;
        long seq;
        RecordState(byte[] macKey, byte[] key, byte[] iv, int suite) {
            this.macKey = macKey; this.key = key; this.iv = iv.clone(); this.suite = suite;
        }
        int blockSize() { return suite == SUITE_3DES_SHA ? 8 : 16; }
    }

    private static final class Record {
        final int type;
        final byte[] data;
        Record(int t, byte[] d) { type = t; data = d; }
    }

    private static Record readRecord(InputStream in, RecordState st) throws IOException {
        byte[] hdr = readN(in, 5);
        if (hdr == null) throw new IOException("connection closed by server");
        int type = hdr[0] & 0xff;
        int len = ((hdr[3] & 0xff) << 8) | (hdr[4] & 0xff);
        byte[] payload = readN(in, len);
        if (payload == null) throw new IOException("truncated record");
        if (st == null) return new Record(type, payload);
        // decrypt
        int bs = st.blockSize();
        if (payload.length == 0 || payload.length % bs != 0) throw new IOException("bad encrypted record length");
        Cipher c = aes(st.key, st.iv, false);
        byte[] plain;
        try { plain = c.doFinal(payload); } catch (Exception e) { throw new IOException("decrypt failed: " + e); }
        st.iv = slice(payload, payload.length - bs, bs);
        int padLen = plain[plain.length - 1] & 0xff;
        int contentLen = plain.length - padLen - 1 - 20;
        if (contentLen < 0) throw new IOException("bad padding");
        byte[] content = slice(plain, 0, contentLen);
        byte[] mac = hmac(st.macKey, st.seq++, type, content);
        boolean macOk = true;
        for (int i = 0; i < 20; i++) if (plain[contentLen + i] != mac[i]) macOk = false;
        if (!macOk) throw new IOException("record MAC mismatch");
        return new Record(type, content);
    }

    private static byte[] record(int type, byte[] data, RecordState st, int unused) throws IOException {
        if (st == null) {
            byte[] out = new byte[5 + data.length];
            out[0] = (byte) type; out[1] = 0x03; out[2] = 0x01;
            out[3] = (byte) ((data.length >> 8) & 0xff); out[4] = (byte) (data.length & 0xff);
            System.arraycopy(data, 0, out, 5, data.length);
            return out;
        }
        byte[] mac = hmac(st.macKey, st.seq++, type, data);
        int bs = st.blockSize();
        int base = data.length + mac.length + 1;
        int padLen = (bs - (base % bs)) % bs;
        int total = base + padLen;
        byte[] plain = new byte[total];
        System.arraycopy(data, 0, plain, 0, data.length);
        System.arraycopy(mac, 0, plain, data.length, mac.length);
        for (int i = 0; i < padLen; i++) plain[data.length + mac.length + i] = (byte) padLen;
        plain[total - 1] = (byte) padLen;
        Cipher c = aes(st.key, st.iv, true);
        byte[] enc;
        try { enc = c.doFinal(plain); } catch (Exception e) { throw new IOException("encrypt failed: " + e); }
        st.iv = slice(enc, enc.length - bs, bs);
        byte[] out = new byte[5 + enc.length];
        out[0] = (byte) type; out[1] = 0x03; out[2] = 0x01;
        out[3] = (byte) ((enc.length >> 8) & 0xff); out[4] = (byte) (enc.length & 0xff);
        System.arraycopy(enc, 0, out, 5, enc.length);
        return out;
    }

    private static Cipher aes(byte[] key, byte[] iv, boolean enc) throws IOException {
        try {
            String alg = key.length == 24 ? "DESede/CBC/NoPadding" : "AES/CBC/NoPadding";
            Cipher c = Cipher.getInstance(alg);
            c.init(enc ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, key.length == 24 ? "DESede" : "AES"),
                    new javax.crypto.spec.IvParameterSpec(iv));
            return c;
        } catch (Exception e) {
            throw new IOException("cipher init failed: " + e);
        }
    }

    private static byte[] hmac(byte[] key, long seq, int type, byte[] data) throws IOException {
        try {
            Mac m = Mac.getInstance("HmacSHA1");
            m.init(new SecretKeySpec(key, "HmacSHA1"));
            int len = data.length;
            byte[] h = new byte[13];
            for (int i = 0; i < 8; i++) h[i] = (byte) ((seq >> (56 - 8 * i)) & 0xff);
            h[8] = (byte) type;
            h[9] = 0x03; h[10] = 0x01;
            h[11] = (byte) ((len >> 8) & 0xff); h[12] = (byte) (len & 0xff);
            m.update(h);
            m.update(data);
            return m.doFinal();
        } catch (Exception e) {
            throw new IOException("hmac failed: " + e);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static byte[] rsaEncrypt(byte[] certDer, byte[] premaster) throws IOException {
        try {
            Certificate cert = Certificate.getInstance(certDer);
            SubjectPublicKeyInfo spki = cert.getSubjectPublicKeyInfo();
            org.bouncycastle.asn1.pkcs.RSAPublicKey rsa =
                    org.bouncycastle.asn1.pkcs.RSAPublicKey.getInstance(spki.parsePublicKey());
            BigInteger n = rsa.getModulus(), e = rsa.getPublicExponent();
            KeyFactory kf = KeyFactory.getInstance("RSA");
            Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            c.init(Cipher.ENCRYPT_MODE, kf.generatePublic(new RSAPublicKeySpec(n, e)));
            return c.doFinal(premaster);
        } catch (Exception e) {
            throw new IOException("RSA key exchange failed: " + e);
        }
    }

    private static byte[] handshakeMessage(int type, byte[] body) {
        byte[] out = new byte[4 + body.length];
        out[0] = (byte) type;
        out[1] = (byte) ((body.length >> 16) & 0xff);
        out[2] = (byte) ((body.length >> 8) & 0xff);
        out[3] = (byte) (body.length & 0xff);
        System.arraycopy(body, 0, out, 4, body.length);
        return out;
    }

    /** MD5 + SHA-1 of the handshake so far, without resetting the running digests. */
    private static byte[] transcriptHash(MessageDigest md5, MessageDigest sha1) throws IOException {
        try {
            return concat(((MessageDigest) md5.clone()).digest(), ((MessageDigest) sha1.clone()).digest());
        } catch (CloneNotSupportedException e) {
            throw new IOException("digest clone failed");
        }
    }

    private static byte[] prf(byte[] secret, String label, byte[] seed, int len) throws IOException {
        byte[] labelSeed = concat(label.getBytes(java.nio.charset.StandardCharsets.US_ASCII), seed);
        // RFC 2246: the secret is split in two halves, S1 for MD5 and S2 for SHA-1 (odd length shares the middle byte)
        int half = (secret.length + 1) / 2;
        byte[] s1 = new byte[half];
        System.arraycopy(secret, 0, s1, 0, half);
        byte[] s2 = new byte[half];
        System.arraycopy(secret, secret.length - half, s2, 0, half);
        byte[] a = pHash("MD5", s1, labelSeed, len);
        byte[] b = pHash("SHA-1", s2, labelSeed, len);
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) out[i] = (byte) (a[i] ^ b[i]);
        return out;
    }

    private static byte[] pHash(String alg, byte[] secret, byte[] seed, int len) throws IOException {
        try {
            String macAlg = "SHA-1".equals(alg) ? "HmacSHA1" : "Hmac" + alg;
            Mac m = Mac.getInstance(macAlg);
            m.init(new SecretKeySpec(secret, macAlg));
            byte[] out = new byte[len];
            int off = 0;
            byte[] a = seed;
            while (off < len) {
                a = m.doFinal(a);
                m.update(a);
                m.update(seed);
                byte[] block = m.doFinal();
                for (int i = 0; i < block.length && off < len; i++) out[off++] = block[i];
            }
            return out;
        } catch (Exception e) {
            throw new IOException("prf failed: " + e);
        }
    }

    private static MessageDigest md5() throws IOException {
        try { return MessageDigest.getInstance("MD5"); } catch (Exception e) { throw new IOException(e); }
    }

    private static MessageDigest sha1() throws IOException {
        try { return MessageDigest.getInstance("SHA-1"); } catch (Exception e) { throw new IOException(e); }
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) return off == 0 ? null : null;
            off += r;
        }
        return b;
    }

    private static byte[] slice(byte[] b, int off, int len) {
        byte[] out = new byte[len];
        System.arraycopy(b, off, out, 0, len);
        return out;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static String alert(byte[] data) {
        if (data.length < 2) return "malformed alert";
        int desc = data[1] & 0xff;
        String name;
        switch (desc) {
            case 40: name = "handshake_failure"; break;
            case 70: name = "protocol_version"; break;
            case 20: name = "bad_record_mac"; break;
            case 47: name = "illegal_parameter"; break;
            case 50: name = "decode_error"; break;
            case 51: name = "decrypt_error"; break;
            default: name = "alert"; break;
        }
        return name + "(" + desc + ")";
    }
}
