package com.ahmed.modemlogin;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Finds which implementation, protocol, cipher suite and ClientHello shape completes a real handshake.
 *
 * The modem's TLS server cannot parse a long cipher-suite list: it answers handshake_failure(40) to a
 * 63-suite ClientHello but names TLS_RSA_WITH_AES_256_CBC_SHA when offered a short list. So the short
 * candidate lists are tried first and the full sweep is only the fallback detail.
 *
 * No Android imports, so the same code runs in the JVM test against a mock modem.
 */
public final class TlsProbe {
    /** Order matters: TLSv1 first, SSLv3 last. */
    public static final String[] PROTOCOLS = { "TLSv1", "TLSv1.1", "TLSv1.2", "SSLv3" };
    public static final int CONNECT_TIMEOUT_MS = 4000;
    public static final int ATTEMPT_TIMEOUT_MS = 4000;
    public static final long SWEEP_BUDGET_MS = 180000L;
    public static final int MAX_ATTEMPTS_PER_PROTOCOL = 120;
    /** Tests shorten this. */
    public static long budgetMs = SWEEP_BUDGET_MS;
    /** The combination that completed a handshake during the last report, if any. */
    public static volatile Selection lastSuccess;
    /** One line per short-list attempt of the last quickFirst call: what was offered and what came back. */
    public static final List<String> quickLog = new ArrayList<String>();

    public interface Progress { void step(String text); }

    public static final class Selection {
        public final TlsConnector connector;
        public final String protocol;
        public final String[] suites;
        public final boolean bare;
        public int listLength;
        public String negotiatedSuite;
        /** Which connectors were tried and failed before this one won, for the log. */
        public String failures = "";

        Selection(TlsConnector c, String p, String[] s, boolean b) {
            connector = c; protocol = p; suites = s; bare = b; listLength = s.length;
        }

        public String describe() {
            return connector.name() + " / " + protocol + " / " + negotiatedSuite
                    + " / قائمة " + listLength + (bare ? " / no-ext" : "");
        }
    }

    /** What the hello actually carries: RAW always sends its own 32-suite hello with no extensions. */
    static String shape(TlsConnector c, boolean bare) {
        if (c instanceof RawTlsConnector) return "hello خام بلا إضافات";
        return bare ? "بلا إضافات" : "مع إضافات";
    }

    static int offered(TlsConnector c, int listLength) {
        return c instanceof RawTlsConnector ? RawProbe.SUITES.length : listLength;
    }

    private TlsProbe() { }

    /**
     * Short candidate lists, shortest first: the suite the modem named alone, then small classic sets,
     * then the exact 32-suite list the raw probe uses, then null meaning the full per-protocol list.
     */
    public static String[][] candidateLists(TlsConnector c) {
        if (!(c instanceof BcTlsConnector)) return new String[][] { null };
        BcTlsConnector bc = (BcTlsConnector) c;
        List<String> raw = new ArrayList<String>();
        for (int id : RawProbe.SUITES) {
            String n = bc.suiteName(id);
            if (n != null && n.startsWith("TLS_")) raw.add(n);
        }
        return new String[][] {
            { "TLS_RSA_WITH_AES_256_CBC_SHA" },
            { "TLS_RSA_WITH_AES_256_CBC_SHA", "TLS_RSA_WITH_AES_128_CBC_SHA", "TLS_RSA_WITH_3DES_EDE_CBC_SHA" },
            { "TLS_RSA_WITH_AES_256_CBC_SHA", "TLS_RSA_WITH_AES_128_CBC_SHA", "TLS_RSA_WITH_3DES_EDE_CBC_SHA",
              "TLS_RSA_WITH_AES_256_CBC_SHA256", "TLS_RSA_WITH_AES_128_CBC_SHA256" },
            raw.toArray(new String[0]),
            null
        };
    }

    /** Every implementable suite for one protocol, most likely first. */
    public static String[] suitesForProtocol(TlsConnector c, String protocol) {
        List<String> classic = new ArrayList<String>();
        List<String> rsa = new ArrayList<String>();
        List<String> dhe = new ArrayList<String>();
        List<String> dh = new ArrayList<String>();
        List<String> rest = new ArrayList<String>();
        for (String s : c.supportedSuites()) {
            if (!s.contains("_WITH_") || s.contains("_NULL_") || s.contains("_anon_")) continue;
            boolean tls12Only = s.contains("_GCM_") || s.contains("_CCM") || s.contains("CHACHA")
                    || s.contains("_SHA256") || s.contains("_SHA384");
            if (!protocol.equals("TLSv1.2") && tls12Only) continue;
            if (s.startsWith("TLS_RSA_WITH_3DES") || s.startsWith("TLS_RSA_WITH_AES_128_CBC")
                    || s.startsWith("TLS_RSA_WITH_AES_256_CBC")) classic.add(s);
            else if (s.startsWith("TLS_RSA_WITH_")) rsa.add(s);
            else if (s.startsWith("TLS_DHE_RSA_") || s.startsWith("TLS_ECDHE_RSA_")) dhe.add(s);
            else if (s.startsWith("TLS_DH_") || s.startsWith("TLS_ECDH_")) dh.add(s);
            else rest.add(s);
        }
        List<String> out = new ArrayList<String>();
        out.addAll(classic);
        out.addAll(rsa);
        out.addAll(dhe);
        out.addAll(rest);
        out.addAll(dh);
        return out.toArray(new String[0]);
    }

    /** Proves the tunnel carries HTTP, not just that a handshake finished. */
    static boolean verifyTunnel(TlsSession s) {
        try {
            s.getOutputStream().write("GET / HTTP/1.0\r\nHost: modem\r\n\r\n".getBytes("US-ASCII"));
            s.getOutputStream().flush();
            InputStream in = s.getInputStream();
            byte[] b = new byte[64];
            return in.read(b) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static TlsSession handshake(TlsConnector c, String host, int port, String proto, String[] suites, boolean bare)
            throws Exception {
        Socket raw = new Socket();
        boolean ok = false;
        try {
            raw.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            raw.setSoTimeout(ATTEMPT_TIMEOUT_MS);
            TlsSession s = c.connect(raw, host, port, proto, suites, bare);
            ok = true;
            return s;
        } finally {
            if (!ok) { try { raw.close(); } catch (Exception ignored) { } }
        }
    }

    /**
     * Short lists first, both ClientHello shapes, and a real HTTP request through the tunnel before a
     * candidate is accepted. This is what normal page loads use.
     */
    public static Selection quickFirst(List<TlsConnector> connectors, String host, int port) throws Exception {
        Exception last = null;
        quickLog.clear();
        StringBuilder fails = new StringBuilder();
        java.util.Set<String> said = new java.util.HashSet<String>();
        for (TlsConnector c : connectors) {
            for (String proto : PROTOCOLS) {
                for (String[] cand : candidateLists(c)) {
                    String[] suites = cand != null ? cand : suitesForProtocol(c, proto);
                    if (suites.length == 0) continue;
                    for (int m = 0; m < 2; m++) {
                        boolean bare = m == 1;
                        if (bare && !(c instanceof BcTlsConnector)) continue;
                        TlsSession s = null;
                        String tag = c.name() + " " + proto + (bare ? " no-ext" : "")
                                + " [" + suites.length + " suite]";
                        try {
                            s = handshake(c, host, port, proto, suites, bare);
                            String neg = s.getCipherSuite();
                            boolean tunnel = verifyTunnel(s);
                            try { s.close(); } catch (Exception ignored) { }
                            if (!tunnel) {
                                last = new java.io.IOException("handshake ok but no HTTP through the tunnel");
                                quickLog.add(tag + ": handshake ok، لكن لا HTTP داخل النفق");
                                continue;
                            }
                            Selection sel = new Selection(c, proto, suites, bare);
                            sel.negotiatedSuite = neg;
                            sel.failures = fails.toString().trim();
                            quickLog.add(tag + ": OK " + neg);
                            if (sel.failures.length() > 0)
                                AppLog.w("tls", "fell back to " + c.name() + " " + proto
                                        + " after " + sel.failures);
                            return sel;
                        } catch (java.net.ConnectException e) {
                            quickLog.add(tag + ": " + errName(e));
                            throw e;
                        } catch (Exception e) {
                            last = e;
                            quickLog.add(tag + ": " + errName(e));
                            if (said.add(c.name())) {
                                // Loud on purpose: this line must be in the log even when a later
                                // connector works, or the fallback hides why it fell back.
                                String why = errName(e);
                                String msg = e.getMessage();
                                if (msg != null && msg.length() > 0) why = why + ": " + msg;
                                AppLog.w(c.name().toLowerCase(java.util.Locale.ROOT),
                                        "connector " + c.name() + " failed at " + proto + " -> " + why);
                                fails.append(c.name()).append(": ").append(why).append("; ");
                            }
                        } finally {
                            if (s != null) { try { s.close(); } catch (Exception ignored) { } }
                        }
                    }
                }
            }
        }
        if (last == null) last = new javax.net.ssl.SSLHandshakeException("no usable TLS implementation");
        throw last;
    }

    /** quickFirst, then the old full-list attempt as a last resort. */
    public static Selection first(List<TlsConnector> connectors, String host, int port) throws Exception {
        try {
            return quickFirst(connectors, host, port);
        } catch (java.net.ConnectException e) {
            throw e;
        } catch (Exception ignored) {
            // fall through
        }
        Exception last = null;
        for (TlsConnector c : connectors) {
            for (String p : PROTOCOLS) {
                String[] suites = suitesForProtocol(c, p);
                if (suites.length == 0) continue;
                for (int m = 0; m < 2; m++) {
                    boolean bare = m == 1;
                    if (bare && !(c instanceof BcTlsConnector)) continue;
                    TlsSession s = null;
                    try {
                        s = handshake(c, host, port, p, suites, bare);
                        String neg = s.getCipherSuite();
                        boolean tunnel = verifyTunnel(s);
                        try { s.close(); } catch (Exception ignored) { }
                        if (!tunnel) continue;
                        Selection sel = new Selection(c, p, suites, bare);
                        sel.negotiatedSuite = neg;
                        return sel;
                    } catch (java.net.ConnectException e) {
                        throw e;
                    } catch (Exception e) {
                        last = e;
                    } finally {
                        if (s != null) { try { s.close(); } catch (Exception ignored) { } }
                    }
                }
            }
        }
        if (last == null) last = new javax.net.ssl.SSLHandshakeException("no usable TLS implementation");
        throw last;
    }

    /** A remembered combination as one short string: connector|protocol|suite|bare. */
    public static String spec(Selection s) {
        if (s == null) return null;
        String suite = s.suites != null && s.suites.length == 1 ? s.suites[0] : "";
        return s.connector.name() + "|" + s.protocol + "|" + suite + "|" + (s.bare ? "1" : "0");
    }

    /**
     * The fast path: try exactly the combination that worked last time and nothing else. Returns null
     * when there is no hint or the modem no longer accepts it, so the caller falls back to probing.
     * No tunnel check here on purpose - a wrong guess costs one failed request, not a second handshake.
     */
    public static Selection byHint(List<TlsConnector> connectors, String host, int port, String spec) throws Exception {
        if (spec == null) return null;
        String[] p = spec.split("\\|");
        if (p.length < 4) return null;
        TlsConnector pick = null;
        for (TlsConnector c : connectors) if (c.name().equals(p[0])) pick = c;
        if (pick == null) return null;
        String[] suites = p[2].length() == 0 ? suitesForProtocol(pick, p[1]) : new String[] { p[2] };
        if (suites.length == 0) return null;
        boolean bare = "1".equals(p[3]);
        TlsSession s = handshake(pick, host, port, p[1], suites, bare);
        try {
            Selection sel = new Selection(pick, p[1], suites, bare);
            sel.negotiatedSuite = s.getCipherSuite();
            return sel;
        } finally {
            try { s.close(); } catch (Exception ignored) { }
        }
    }

    private static String errName(Exception e) {
        if (e instanceof java.net.SocketTimeoutException) return "timeout 4s";
        String m = e.getMessage();
        String n = e.getClass().getSimpleName();
        if (m != null && m.length() > 0 && m.length() < 70) return n + ": " + m;
        return n;
    }

    private static String histogram(Map<String, Integer> errs) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : errs.entrySet())
            sb.append(sb.length() == 0 ? "" : ", ").append(e.getKey()).append(" ×").append(e.getValue());
        return sb.toString();
    }

    private static String join(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String s : items) sb.append(sb.length() == 0 ? "" : ", ").append(s);
        return sb.toString();
    }

    /** The diagnostics screen: short summary first, then the detail. Nothing is logged. */
    public static String fullReport(List<TlsConnector> connectors, String host, int tlsPort, int plainPort, Progress p) {
        StringBuilder sum = new StringBuilder();
        StringBuilder det = new StringBuilder();
        long deadline = System.currentTimeMillis() + budgetMs;
        lastSuccess = null;

        // ---- 0. short candidate lists: usually connects in seconds
        if (p != null) p.step("تجربة قوائم قصيرة…");
        Selection quick = null;
        String quickErr = null;
        try {
            quick = quickFirst(connectors, host, tlsPort);
        } catch (Exception e) {
            quickErr = errName(e);
        }
        if (quick != null) {
            lastSuccess = quick;
            sum.append("اتصال: OK ").append(quick.negotiatedSuite)
               .append(" — ").append(offered(quick.connector, quick.listLength)).append(" suite، ")
               .append(shape(quick.connector, quick.bare)).append('\n');
            det.append("== 0. قوائم قصيرة ==\n")
               .append("نجح: ").append(quick.connector.name()).append(' ').append(quick.protocol).append(' ')
               .append(quick.negotiatedSuite)
               .append(" بـ").append(offered(quick.connector, quick.listLength)).append(" suite، ")
               .append(shape(quick.connector, quick.bare))
               .append("، وتحقّق بطلب HTTP داخل النفق\n");
            det.append("محاولات القوائم القصيرة:\n");
            for (String l : quickLog) det.append("  ").append(l).append('\n');
        } else {
            sum.append("اتصال: فشلت كل القوائم القصيرة — نتيجة كل محاولة:\n");
            for (String l : quickLog) sum.append("  ").append(l).append('\n');
            det.append("== 0. قوائم قصيرة ==\n");
            for (String l : quickLog) det.append(l).append('\n');
        }

        // ---- 1. what we are offering
        det.append("\n== 1. ما يُعرض في ClientHello ==\n");
        for (TlsConnector c : connectors) {
            if (c instanceof BcTlsConnector) {
                BcTlsConnector bc = (BcTlsConnector) c;
                det.append("BC: ").append(bc.supportedSuites().length).append(" suite قابلة للتنفيذ من ")
                   .append(bc.allSuites().size()).append(" ثابتًا معروفًا\n");
                for (String proto : PROTOCOLS)
                    det.append("  ").append(proto).append(": ").append(suitesForProtocol(c, proto).length).append(" suite\n");
                det.append("لا يمكن تنفيذها في BC (").append(bc.notImplementable().size()).append("): ")
                   .append(join(bc.notImplementable())).append('\n');
            } else {
                det.append(c.name()).append(": ").append(c.supportedSuites().length).append(" suite\n");
            }
        }

        det.append("\n== 1b. ClientHello الذي نرسله فعلاً ==\n");
        try {
            byte[] h = RawProbe.buildHello(host, 0x0301, 0x0301, false);
            int pos = 11 + 32;
            int sidLen = h[pos] & 0xff;
            pos += 1 + sidLen;
            int listLen = ((h[pos] & 0xff) << 8) | (h[pos + 1] & 0xff);   // cipher_suites length in BYTES
            int n = listLen / 2;
            pos += 2 + listLen;
            int compLen = h[pos] & 0xff;
            boolean ext = pos + 1 + compLen < h.length;
            det.append("RAW: ").append(h.length).append(" بايت، record 0x")
               .append(String.format("%02x%02x", h[1], h[2])).append("، handshake 0x")
               .append(String.format("%02x%02x", h[9], h[10])).append("، session id ").append(sidLen)
               .append("، ").append(n).append(" suite (").append(listLen).append(" بايت)، إضافات: ").append(ext ? "نعم" : "لا يوجد حقل إضافات")
               .append('\n');
            det.append("hex: ").append(hex(h)).append('\n');
            det.append("BC: يضيف 0x00ff (SCSV) و5 إضافات: 0x0017، 0x0016، 0x000a، 0x0005، 0x000b\n");
        } catch (Exception e) {
            det.append("تعذّر بناء ClientHello: ").append(e).append('\n');
        }

        // ---- 2. raw ClientHello, no library
        det.append("\n== 2. ClientHello خام بدون مكتبة (يكشف ما يختاره المودم) ==\n");
        if (p != null) p.step("ClientHello خام…");
        String raw = RawProbe.probe(host, tlsPort);
        det.append(raw).append('\n');
        sum.append("خام: ").append(firstLine(raw)).append('\n');
        // read-only: does the modem offer a session id, and would it resume one?
        String resume = RawProbe.resume(host, tlsPort);
        det.append(resume).append('\n');
        sum.append("استئناف: ").append(firstLine(resume)).append('\n');

        // ---- 3. plain HTTP
        det.append("\n== 3. HTTP بدون تشفير (بدون متابعة التحويل) ==\n");
        if (p != null) p.step("فحص HTTP…");
        String http = HttpProbe.probe(host, plainPort);
        det.append(http).append('\n');
        sum.append("HTTP: ").append(lastLine(http)).append('\n');

        // ---- 4. per-suite sweep, only when the short lists all failed
        if (quick != null) {
            det.append("\n== 4. فردي: تم تخطيه لأن القائمة القصيرة نجحت ==\n");
        } else {
            det.append("\n== 4. فردي: كل بروتوكول × كل suite × وضع الإضافات ==\n");
            for (TlsConnector c : connectors) {
                for (String proto : PROTOCOLS) {
                    String[] suites = suitesForProtocol(c, proto);
                    if (suites.length == 0) continue;
                    Map<String, Integer> errs = new LinkedHashMap<String, Integer>();
                    String ok = null, okMode = null, abort = null;
                    int tried = 0;
                    boolean truncated = false;
                    for (int m = 0; m < 2 && ok == null && !truncated && abort == null; m++) {
                        boolean bare = m == 1;
                        if (bare && !(c instanceof BcTlsConnector)) continue;
                        for (String suite : suites) {
                            if (System.currentTimeMillis() > deadline) { truncated = true; break; }
                            if (tried >= MAX_ATTEMPTS_PER_PROTOCOL) { truncated = true; break; }
                            tried++;
                            if (p != null && tried % 25 == 0)
                                p.step(c.name() + " " + proto + (bare ? " (no-ext)" : "") + ": " + tried + " محاولة…");
                            try {
                                TlsSession s = handshake(c, host, tlsPort, proto, new String[] { suite }, bare);
                                ok = s.getCipherSuite();
                                try { s.close(); } catch (Exception ignored) { }
                                okMode = bare ? "no-ext" : "normal";
                                det.append(c.name()).append(' ').append(proto).append(bare ? " no-ext" : "")
                                   .append(": OK ").append(suite).append(" بعد ").append(tried).append(" محاولة\n");
                                Selection sel = new Selection(c, proto, new String[] { suite }, bare);
                                sel.negotiatedSuite = ok;
                                lastSuccess = sel;
                                break;
                            } catch (java.net.ConnectException e) {
                                errs.put("ConnectException", 1);
                                truncated = true;
                                break;
                            } catch (Exception e) {
                                String k = errName(e);
                                Integer n = errs.get(k);
                                errs.put(k, n == null ? 1 : n + 1);
                                String low = k.toLowerCase(Locale.US);
                                if (low.contains("protocol_version") || low.contains("unsupported_protocol")
                                        || low.contains("protocol not supported")) {
                                    abort = k;
                                    break;
                                }
                            }
                        }
                    }
                    if (ok != null) {
                        sum.append(c.name()).append(' ').append(proto).append(": OK ").append(ok)
                           .append(" (").append(okMode).append(")\n");
                    } else {
                        sum.append(c.name()).append(' ').append(proto).append(": ").append(tried)
                           .append(" suite في وضعين، كلها فشلت: ").append(histogram(errs))
                           .append(abort != null ? " [المودم يرفض هذا البروتوكول]" : "")
                           .append(truncated ? " [توقف عند حد المحاولات أو الوقت]" : "").append('\n');
                    }
                }
            }
        }

        StringBuilder out = new StringBuilder();
        out.append("== الخلاصة ==\n").append(sum).append('\n');
        out.append("== التفاصيل ==\n").append(det);
        return out.toString();
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    private static String firstLine(String s) {
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }

    private static String lastLine(String s) {
        int i = s.lastIndexOf('\n');
        return i < 0 ? s : s.substring(i + 1);
    }
}
