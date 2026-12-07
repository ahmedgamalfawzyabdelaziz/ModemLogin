package com.ahmed.modemlogin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;

/**
 * Sends a hand-built ClientHello and reads the modem's answer. No TLS library is involved, so this
 * sees what the server actually selects even for suites BouncyCastle cannot implement (RC4, DES,
 * export, NULL). Diagnostic only: it never completes a handshake.
 */
public final class RawProbe {

    /** Deliberately broad, weak suites first: RC4, DES, export, NULL, then the CBC suites. */
    public static final int[] SUITES = {
        0x0004, 0x0005, 0x0009, 0x000A, 0x002F, 0x0035, 0x0003, 0x0008, 0x0001, 0x0002,
        0x0016, 0x0017, 0x0033, 0x0039, 0x0012, 0x0013, 0x0015, 0x0018,
        0x003C, 0x003D, 0x0067, 0x006B,
        0xC013, 0xC014, 0xC009, 0xC00A, 0xC012, 0xC008, 0xC02F, 0xC02B, 0xC030, 0xC02C
    };

    private RawProbe() { }

    public static String probe(String host, int port) {
        StringBuilder sb = new StringBuilder();
        sb.append("عرض ").append(SUITES.length).append(" suite بما فيها RC4/DES/EXPORT/NULL\n");
        sb.append(one(host, port, "TLSv1  record TLSv1  بلا إضافات", 0x0301, 0x0301, false)).append('\n');
        sb.append(one(host, port, "TLSv1  record TLSv1  مع إضافات", 0x0301, 0x0301, true)).append('\n');
        sb.append(one(host, port, "TLSv1  record SSLv3  بلا إضافات", 0x0300, 0x0301, false)).append('\n');
        sb.append(one(host, port, "SSLv3  record SSLv3  بلا إضافات", 0x0300, 0x0300, false)).append('\n');
        sb.append(one(host, port, "TLSv1.2 record TLSv1.2 بلا إضافات", 0x0303, 0x0303, false));
        return sb.toString();
    }

    private static String one(String host, int port, String label, int recordVersion, int handshakeVersion, boolean ext) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), 4000);
            s.setSoTimeout(4000);
            OutputStream out = s.getOutputStream();
            out.write(clientHello(host, recordVersion, handshakeVersion, ext));
            out.flush();
            InputStream in = s.getInputStream();
            byte[] hdr = readFully(in, 5);
            if (hdr == null) return label + " → لا رد (أغلق المودم الاتصال)";
            int type = hdr[0] & 0xff;
            int len = ((hdr[3] & 0xff) << 8) | (hdr[4] & 0xff);
            if (len <= 0 || len > 16384) return label + " → رد غير مفهوم type=" + type + " len=" + len;
            byte[] body = readFully(in, len);
            if (body == null) return label + " → رد مقطوع";
            if (type == 21 && body.length >= 2) {
                int level = body[0] & 0xff;
                int desc = body[1] & 0xff;
                return label + " → alert " + alertName(desc) + " (" + desc + ", level " + level + ")";
            }
            if (type == 22 && body.length > 42 && body[0] == 2) {
                int v = ((body[4] & 0xff) << 8) | (body[5] & 0xff);
                int sidLen = body[38] & 0xff;
                int p = 39 + sidLen;
                if (p + 1 < body.length) {
                    int suite = ((body[p] & 0xff) << 8) | (body[p + 1] & 0xff);
                    return label + " → ServerHello " + versionName(v) + " suite 0x" + hex4(suite) + " "
                            + suiteName(suite) + " sid=" + sidLen;
                }
            }
            return label + " → record type " + type + " handshake " + (body.length > 0 ? (body[0] & 0xff) : -1);
        } catch (java.net.SocketTimeoutException e) {
            return label + " → لا رد خلال 4 ثوان";
        } catch (IOException e) {
            return label + " → " + e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    /**
     * Whether the modem hands out a session id and would accept a resumed handshake, and what each
     * costs. A session only exists once a handshake has completed, so this completes one with the
     * real client, keeps the id the modem handed out, and offers that id back on a fresh connection.
     * Read-only: no HTTP request is sent, nothing on the modem is changed.
     */
    public static String resume(String host, int port) {
        StringBuilder sb = new StringBuilder();
        byte[] sid = null;
        long full = -1;
        String suite = "";
        Socket s = new Socket();
        try {
            long t0 = System.currentTimeMillis();
            s.connect(new InetSocketAddress(host, port), 4000);
            s.setSoTimeout(4000);
            RawTlsConnector.lastSessionId = null;
            TlsSession t = new RawTlsConnector().connect(s, host, port, "TLSv1", null, false);
            full = System.currentTimeMillis() - t0;
            suite = t.getCipherSuite();
            sid = RawTlsConnector.lastSessionId;
            t.close();
        } catch (Exception e) {
            return "استئناف الجلسة: تعذّر الفحص (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")\n";
        } finally {
            try { s.close(); } catch (IOException ignored) { }
        }
        sb.append("مصافحة كاملة مكتملة: ").append(full).append(" ms (").append(suite)
          .append(")، المودم يدّي session id: ")
          .append(sid == null ? "لا (صفر بايت)" : sid.length + " بايت").append('\n');
        if (sid == null) {
            sb.append("من غير session id مفيش استئناف ممكن: كل طلب بيدفع مصافحة كاملة.\n");
            return sb.toString();
        }
        Socket r = new Socket();
        try {
            long t0 = System.currentTimeMillis();
            r.connect(new InetSocketAddress(host, port), 4000);
            r.setSoTimeout(4000);
            // exactly the hello the app's own handshake sends, with the offered id dropped in
            r.getOutputStream().write(withSessionId(buildHello(host, 0x0301, 0x0301, false), sid));
            r.getOutputStream().flush();
            byte[] hdr = readFully(r.getInputStream(), 5);
            long first = System.currentTimeMillis() - t0;
            if (hdr == null) {
                sb.append("محاولة استئناف: المودم أغلق الاتصال\n");
                return sb.toString();
            }
            int len = ((hdr[3] & 0xff) << 8) | (hdr[4] & 0xff);
            byte[] body = len > 0 && len < 16384 ? readFully(r.getInputStream(), len) : null;
            boolean same = false;
            if (body != null && body.length > 42 && (body[38] & 0xff) == sid.length) {
                same = true;
                for (int i = 0; i < sid.length; i++) {
                    if (body[39 + i] != sid[i]) { same = false; break; }
                }
            }
            byte[] next = readFully(r.getInputStream(), 5);
            int nextType = next == null ? -1 : (next[0] & 0xff);
            if (nextType == 20) {
                sb.append("استئناف: مقبول — نفس الـ session id وبعده ChangeCipherSpec على طول (مصافحة مختصرة) في ")
                  .append(first).append(" ms بدل ").append(full).append(" ms، يعني توفير ")
                  .append(full - first).append(" ms لكل طلب\n");
            } else if (nextType == 22) {
                sb.append("استئناف: المودم رفض الاستئناف وبدأ مصافحة كاملة (ServerHello ثم Certificate) في ")
                  .append(first).append(" ms، نفس الـ id=").append(same).append('\n');
            } else {
                sb.append("استئناف: رد غير متوقع (record type ").append(nextType).append(", نفس الـ id=")
                  .append(same).append(") في ").append(first).append(" ms\n");
            }
        } catch (IOException e) {
            sb.append("محاولة استئناف: ").append(e.getClass().getSimpleName()).append(": ")
              .append(e.getMessage()).append('\n');
        } finally {
            try { r.close(); } catch (IOException ignored) { }
        }
        return sb.toString();
    }

    /** The same hello, carrying the session id the modem handed out. */
    static byte[] withSessionId(byte[] h, byte[] sid) {
        byte[] out = new byte[h.length + sid.length];
        System.arraycopy(h, 0, out, 0, 44);
        out[43] = (byte) sid.length;
        System.arraycopy(sid, 0, out, 44, sid.length);
        System.arraycopy(h, 44, out, 44 + sid.length, h.length - 44);
        int rec = (((out[3] & 0xff) << 8) | (out[4] & 0xff)) + sid.length;
        out[3] = (byte) ((rec >> 8) & 0xff);
        out[4] = (byte) (rec & 0xff);
        int hs = (((out[6] & 0xff) << 16) | ((out[7] & 0xff) << 8) | (out[8] & 0xff)) + sid.length;
        out[6] = (byte) ((hs >> 16) & 0xff);
        out[7] = (byte) ((hs >> 8) & 0xff);
        out[8] = (byte) (hs & 0xff);
        return out;
    }

    /** The exact bytes we send. Public so the test harness can diff them against BC's. */
    public static byte[] buildHello(String host, int recordVersion, int handshakeVersion, boolean ext) throws IOException {
        return clientHello(host, recordVersion, handshakeVersion, ext);
    }

    private static byte[] clientHello(String host, int recordVersion, int handshakeVersion, boolean ext) throws IOException {
        ByteArrayOutputStream hs = new ByteArrayOutputStream();
        put16(hs, handshakeVersion);
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        hs.write(random);
        hs.write(0); // session id length
        put16(hs, SUITES.length * 2);
        for (int s : SUITES) put16(hs, s);
        hs.write(1); // one compression method
        hs.write(0); // null compression
        if (ext) {
            ByteArrayOutputStream e = new ByteArrayOutputStream();
            // server_name
            ByteArrayOutputStream sni = new ByteArrayOutputStream();
            put16(sni, host.getBytes("US-ASCII").length + 3);
            sni.write(0); // host_name
            put16(sni, host.getBytes("US-ASCII").length);
            sni.write(host.getBytes("US-ASCII"));
            put16(e, 0x0000); put16(e, sni.size()); e.write(sni.toByteArray());
            // supported_groups
            byte[] groups = { 0x00, 0x17, 0x00, 0x18, 0x00, 0x19 };
            put16(e, 0x000A); put16(e, groups.length + 2); put16(e, groups.length); e.write(groups);
            // ec_point_formats
            put16(e, 0x000B); put16(e, 2); e.write(1); e.write(0);
            // signature_algorithms
            byte[] algs = { 0x04, 0x01, 0x05, 0x01, 0x02, 0x01, 0x04, 0x03, 0x05, 0x03, 0x02, 0x03, 0x04, 0x02, 0x05, 0x02, 0x02, 0x02 };
            put16(e, 0x000D); put16(e, algs.length + 2); put16(e, algs.length); e.write(algs);
            // extended_master_secret
            put16(e, 0x0017); put16(e, 0);
            // renegotiation_info
            put16(e, 0xFF01); put16(e, 1); e.write(0);
            put16(hs, e.size());
            hs.write(e.toByteArray());
        }
        ByteArrayOutputStream rec = new ByteArrayOutputStream();
        rec.write(22);
        put16(rec, recordVersion);
        put16(rec, hs.size() + 4);
        rec.write(1); // client_hello
        int n = hs.size();
        rec.write((n >> 16) & 0xff);
        rec.write((n >> 8) & 0xff);
        rec.write(n & 0xff);
        rec.write(hs.toByteArray());
        return rec.toByteArray();
    }

    private static void put16(ByteArrayOutputStream o, int v) {
        o.write((v >> 8) & 0xff);
        o.write(v & 0xff);
    }

    private static byte[] readFully(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) return off == 0 ? null : null;
            off += r;
        }
        return b;
    }

    private static String hex4(int v) {
        String s = Integer.toHexString(v);
        while (s.length() < 4) s = "0" + s;
        return s;
    }

    private static String versionName(int v) {
        if (v == 0x0300) return "SSLv3";
        if (v == 0x0301) return "TLSv1";
        if (v == 0x0302) return "TLSv1.1";
        if (v == 0x0303) return "TLSv1.2";
        return "0x" + hex4(v);
    }

    private static String alertName(int desc) {
        switch (desc) {
            case 10: return "unexpected_message";
            case 20: return "bad_record_mac";
            case 21: return "decryption_failed";
            case 22: return "record_overflow";
            case 40: return "handshake_failure";
            case 42: return "bad_certificate";
            case 43: return "unsupported_certificate";
            case 46: return "certificate_unknown";
            case 47: return "illegal_parameter";
            case 48: return "unknown_ca";
            case 50: return "decode_error";
            case 51: return "decrypt_error";
            case 70: return "protocol_version";
            case 71: return "insufficient_security";
            case 80: return "internal_error";
            case 90: return "user_canceled";
            case 100: return "no_renegotiation";
            case 110: return "unsupported_extension";
            default: return "alert";
        }
    }

    private static String suiteName(int id) {
        switch (id) {
            case 0x0001: return "TLS_RSA_WITH_NULL_MD5";
            case 0x0002: return "TLS_RSA_WITH_NULL_SHA";
            case 0x0003: return "TLS_RSA_EXPORT_WITH_RC4_40_MD5";
            case 0x0004: return "TLS_RSA_WITH_RC4_128_MD5";
            case 0x0005: return "TLS_RSA_WITH_RC4_128_SHA";
            case 0x0008: return "TLS_RSA_EXPORT_WITH_DES40_CBC_SHA";
            case 0x0009: return "TLS_RSA_WITH_DES_CBC_SHA";
            case 0x000A: return "TLS_RSA_WITH_3DES_EDE_CBC_SHA";
            case 0x0012: return "TLS_DHE_DSS_WITH_DES_CBC_SHA";
            case 0x0013: return "TLS_DHE_DSS_EXPORT_WITH_DES40_CBC_SHA";
            case 0x0015: return "TLS_DH_anon_WITH_DES_CBC_SHA";
            case 0x0016: return "TLS_DHE_RSA_WITH_DES_CBC_SHA";
            case 0x0017: return "TLS_DHE_RSA_WITH_3DES_EDE_CBC_SHA";
            case 0x0018: return "TLS_DH_anon_WITH_3DES_EDE_CBC_SHA";
            case 0x002F: return "TLS_RSA_WITH_AES_128_CBC_SHA";
            case 0x0033: return "TLS_DHE_RSA_WITH_AES_128_CBC_SHA";
            case 0x0035: return "TLS_RSA_WITH_AES_256_CBC_SHA";
            case 0x0039: return "TLS_DHE_RSA_WITH_AES_256_CBC_SHA";
            case 0x003C: return "TLS_RSA_WITH_AES_128_CBC_SHA256";
            case 0x003D: return "TLS_RSA_WITH_AES_256_CBC_SHA256";
            case 0x0067: return "TLS_DHE_RSA_WITH_AES_128_CBC_SHA256";
            case 0x006B: return "TLS_DHE_RSA_WITH_AES_256_CBC_SHA256";
            case 0xC008: return "TLS_ECDHE_ECDSA_WITH_3DES_EDE_CBC_SHA";
            case 0xC009: return "TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA";
            case 0xC00A: return "TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA";
            case 0xC012: return "TLS_ECDHE_RSA_WITH_3DES_EDE_CBC_SHA";
            case 0xC013: return "TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA";
            case 0xC014: return "TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA";
            case 0xC02B: return "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256";
            case 0xC02C: return "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384";
            case 0xC02F: return "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256";
            case 0xC030: return "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384";
            default: return "suite";
        }
    }
}
