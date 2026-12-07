package com.ahmed.modemlogin;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import javax.net.ssl.SSLException;

/**
 * Loopback reverse proxy to one modem host. Plain Java, no Android imports.
 *
 * - Talks TLS to the modem through a TlsConnector (BouncyCastle or the platform stack),
 *   chosen by TlsProbe at first use and remembered for the session.
 * - Follows redirects itself (max 5 hops, only to the modem host) and returns only the final page.
 * - Rewrites absolute modem URLs inside HTML/JavaScript bodies to the loopback origin.
 * - Never reads, stores or logs bodies, cookies or credentials beyond forwarding them.
 */
public class OldProxy {

    public static final int ERR_NO_NETWORK = 1;
    public static final int ERR_UNREACHABLE = 2;
    public static final int ERR_TIMEOUT = 3;
    public static final int ERR_TLS = 4;
    public static final int ERR_OTHER = 5;
    public static final int ERR_LOOP = 6;

    public interface Listener {
        void onProxyError(int kind);
    }

    private static final class ProxyException extends Exception {
        final int kind;
        ProxyException(int kind, Throwable cause) { super(cause); this.kind = kind; }
    }

    private static final class Resp {
        String statusLine;
        int status;
        List<String[]> headers = new ArrayList<String[]>();
        byte[] body = new byte[0];
        String header(String name) {
            for (String[] h : headers) if (h[0].equalsIgnoreCase(name)) return h[1];
            return null;
        }
        void remove(String name) {
            for (int i = headers.size() - 1; i >= 0; i--) if (headers.get(i)[0].equalsIgnoreCase(name)) headers.remove(i);
        }
    }

    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int MAX_HEADER = 64 * 1024;
    private static final int MAX_BODY = 32 * 1024 * 1024;
    private static final int MAX_HOPS = 5;

    private final String host;
    private final int tlsPort;
    private final int plainPort;
    private final Listener listener;
    private final List<TlsConnector> connectors;
    private final Pattern absUrl;

    private volatile boolean plainMode = false; // OFF by default
    private volatile TlsProbe.Selection selection;
    private ServerSocket server;
    private volatile boolean running;
    private volatile String hint;
    /** Cookies the modem has handed out, so a read-only page fetch is as authenticated as the page. */
    private final java.util.Map<String, String> sessionCookies = new java.util.LinkedHashMap<String, String>();

    public OldProxy(String host, int tlsPort, int plainPort, List<TlsConnector> connectors, Listener listener) {
        this.host = host;
        this.tlsPort = tlsPort;
        this.plainPort = plainPort;
        this.connectors = connectors;
        this.listener = listener;
        this.absUrl = Pattern.compile("https?://" + Pattern.quote(host) + "(:\\d+)?");
    }

    public void setPlainMode(boolean plain) { plainMode = plain; }
    public boolean isPlainMode() { return plainMode; }
    public TlsProbe.Selection getSelection() { return selection; }

    /** The combination to try first next time, as a short string; null until something worked. */
    public String currentSpec() { return TlsProbe.spec(selection); }

    /** Drops the remembered combination so the next attempt probes again. */
    public void reset() { selection = null; }

    /** A combination that worked in an earlier session, tried before any probing. */
    public void setHint(String spec) { hint = spec; }

    /**
     * Does the connection work before the WebView asks for the page, so the first request finds the
     * upstream path already settled instead of waiting on a probe.
     */
    public void prewarm() {
        if (selection != null) return;
        try {
            TlsProbe.Selection sel = TlsProbe.byHint(connectors, host, tlsPort, hint);
            if (sel == null) sel = TlsProbe.first(connectors, host, tlsPort);
            if (sel != null) selection = sel;
        } catch (Exception ignored) {
            // the first real request will report the failure through the listener
        }
    }

    /** Diagnostics: what the modem answers to a raw ClientHello, over plain HTTP, and per suite. */
    public String diagnose() { return diagnose(null); }

    public String diagnose(TlsProbe.Progress p) {
        String report = TlsProbe.fullReport(connectors, host, tlsPort, plainPort, p);
        if (TlsProbe.lastSuccess != null) selection = TlsProbe.lastSuccess; // reuse what the sweep found
        return report;
    }

    /**
     * One GET through the same tunnel and cookies the page uses, for the read-only settings audit.
     * Returns the body, or null when the page could not be read. Nothing else is ever sent.
     */
    public String fetchPage(String path) {
        try {
            Resp r = fetchFollowing("GET", path, new ArrayList<String[]>(), new byte[0]);
            if (r.status != 200 || r.body.length == 0) return null;
            String ct = r.header("Content-Type");
            if (ct != null && ct.toLowerCase(Locale.ROOT).indexOf("html") < 0) return null;
            return new String(r.body, StandardCharsets.ISO_8859_1);
        } catch (Exception e) {
            return null;
        }
    }

    public int start() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }));
        running = true;
        Thread t = new Thread(new Runnable() {
            public void run() {
                while (running) {
                    try {
                        final Socket c = server.accept();
                        Thread w = new Thread(new Runnable() {
                            public void run() { handle(c); }
                        });
                        w.setDaemon(true);
                        w.start();
                    } catch (IOException e) {
                        if (!running) return;
                    }
                }
            }
        });
        t.setDaemon(true);
        t.start();
        return server.getLocalPort();
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) { }
    }

    // ---------------------------------------------------------------- upstream connection

    /** An upstream connection: plain socket or TLS session over a socket. */
    private static final class Conn {
        final Socket raw; final TlsSession tls;
        Conn(Socket raw, TlsSession tls) { this.raw = raw; this.tls = tls; }
        InputStream in() throws IOException { return tls != null ? tls.getInputStream() : raw.getInputStream(); }
        OutputStream out() throws IOException { return tls != null ? tls.getOutputStream() : raw.getOutputStream(); }
        void close() {
            try { if (tls != null) tls.close(); } catch (Exception ignored) { }
            try { raw.close(); } catch (IOException ignored) { }
        }
    }

    private Conn openTls(int port) throws Exception {
        TlsProbe.Selection sel = selection;
        if (sel != null && port == tlsPort) {
            try {
                return connectWith(sel, port);
            } catch (Exception e) {
                selection = null; // modem changed its mind; probe again once
            }
        }
        if (port != tlsPort) {
            TlsProbe.Selection p = TlsProbe.first(connectors, host, port);
            return connectWith(p, port);
        }
        sel = TlsProbe.first(connectors, host, port);
        selection = sel;
        return connectWith(sel, port);
    }

    private Conn connectWith(TlsProbe.Selection sel, int port) throws Exception {
        Socket raw = new Socket();
        try {
            raw.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            raw.setSoTimeout(READ_TIMEOUT_MS);
            return new Conn(raw, sel.connector.connect(raw, host, port, sel.protocol, sel.suites, sel.bare));
        } catch (Exception e) {
            try { raw.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    private Conn openPlain(int port) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        s.setSoTimeout(READ_TIMEOUT_MS);
        return new Conn(s, null);
    }

    // ---------------------------------------------------------------- one client connection

    private void handle(Socket client) {
        try {
            client.setSoTimeout(READ_TIMEOUT_MS);
            InputStream cin = client.getInputStream();
            OutputStream cout = client.getOutputStream();
            String head = readHead(cin);
            if (head == null) return;
            String[] lines = head.split("\r\n");
            String[] rl = lines[0].split(" ");
            if (rl.length < 3) return;
            int port = client.getLocalPort();
            String loop = "127.0.0.1:" + port;
            String loopOrigin = "http://" + loop;

            boolean hostOk = false;
            List<String[]> hdrs = new ArrayList<String[]>();
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c <= 0) continue;
                hdrs.add(new String[] { lines[i].substring(0, c).trim(), lines[i].substring(c + 1).trim() });
            }
            for (String[] h : hdrs) {
                if (h[0].equalsIgnoreCase("host")) hostOk = h[1].equals(loop) || h[1].equals("localhost:" + port);
            }
            if (!hostOk) { sendStatus(cout, 400, "Bad Request"); return; } // anti DNS-rebinding

            // request body
            byte[] body = new byte[0];
            String te = null, cl = null;
            for (String[] h : hdrs) {
                if (h[0].equalsIgnoreCase("transfer-encoding")) te = h[1];
                if (h[0].equalsIgnoreCase("content-length")) cl = h[1];
            }
            if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) body = readChunked(cin);
            else if (cl != null) body = readN(cin, Integer.parseInt(cl.trim()));

            List<String[]> fwd = new ArrayList<String[]>();
            for (String[] h : hdrs) {
                String n = h[0].toLowerCase(Locale.ROOT);
                if (n.equals("host") || n.equals("connection") || n.equals("proxy-connection") || n.equals("keep-alive")
                        || n.equals("accept-encoding") || n.equals("upgrade-insecure-requests")
                        || n.equals("content-length") || n.equals("transfer-encoding") || n.equals("expect")) continue;
                fwd.add(n.equals("origin") || n.equals("referer")
                        ? new String[] { h[0], h[1].replace(loopOrigin, "https://" + host) } : h);
            }

            Resp r;
            try {
                r = fetchFollowing(rl[0], rl[1], fwd, body);
            } catch (ProxyException e) {
                if (listener != null) listener.onProxyError(e.kind);
                sendStatus(cout, 502, "Bad Gateway"); // empty body; the app shows its own Arabic message
                return;
            }
            rewriteAndSend(r, cout, loopOrigin);
        } catch (Exception e) {
            // client went away; nothing to report
        } finally {
            try { client.close(); } catch (IOException ignored) { }
        }
    }

    // ---------------------------------------------------------------- redirects

    private Resp fetchFollowing(String method, String target, List<String[]> headers, byte[] body) throws ProxyException {
        boolean tls = !plainMode;
        int port = tls ? tlsPort : plainPort;
        String path = target;
        Set<String> seen = new HashSet<String>();
        List<String> cookiesOut = new ArrayList<String>();
        Map<String, String> jar = new LinkedHashMap<String, String>(sessionCookies);
        for (int hop = 0; ; hop++) {
            String key = (tls ? "https" : "http") + "://" + host + ":" + port + " " + method + " " + path;
            if (!seen.add(key) || hop > MAX_HOPS) throw new ProxyException(ERR_LOOP, null);
            Resp r = once(tls, port, method, path, headers, body, jar);
            boolean redirect = r.status >= 300 && r.status < 400 && r.status != 304 && r.header("Location") != null;
            for (String[] h : r.headers) {
                if (h[0].equalsIgnoreCase("set-cookie")) {
                    cookiesOut.add(h[1]);
                    String nv = h[1].split(";", 2)[0];
                    int eq = nv.indexOf('=');
                    if (eq > 0) jar.put(nv.substring(0, eq).trim(), nv.substring(eq + 1).trim());
                }
            }
            if (!redirect) {
                sessionCookies.putAll(jar);
                r.remove("set-cookie");
                for (String c : cookiesOut) r.headers.add(new String[] { "Set-Cookie", c });
                return r;
            }
            String loc = r.header("Location").trim();
            Matcher m = Pattern.compile("(?i)^(https?)://([^/:?#]+)(?::(\\d+))?(.*)$").matcher(loc);
            if (m.matches()) {
                if (!m.group(2).equalsIgnoreCase(host)) throw new ProxyException(ERR_OTHER, null); // never leave the modem
                boolean https = m.group(1).equalsIgnoreCase("https");
                String p = m.group(4).isEmpty() ? "/" : m.group(4);
                if (!p.startsWith("/")) p = "/" + p;
                int given = m.group(3) == null ? -1 : Integer.parseInt(m.group(3));
                if (https) { tls = true; port = given > 0 ? given : tlsPort; }
                else if (plainMode) { tls = false; port = given > 0 ? given : plainPort; }
                else { tls = true; port = tlsPort; } // never downgrade to plain without the user's confirmation
                path = p;
            } else if (loc.startsWith("//")) {
                throw new ProxyException(ERR_OTHER, null);
            } else if (loc.startsWith("/")) {
                path = loc;
            } else {
                String base = path.split("[?#]", 2)[0];
                path = base.substring(0, base.lastIndexOf('/') + 1) + loc;
            }
            if (r.status != 307 && r.status != 308) { method = "GET"; body = new byte[0]; }
        }
    }

    private Resp once(boolean tls, int port, String method, String path, List<String[]> headers, byte[] body,
                      Map<String, String> jar) throws ProxyException {
        Conn up = null;
        try {
            try {
                up = tls ? openTls(port) : openPlain(port);
            } catch (Exception e) {
                throw new ProxyException(classify(e), e);
            }
            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(host).append("\r\n");
            Map<String, String> cookies = new LinkedHashMap<String, String>();
            for (String[] h : headers) {
                if (h[0].equalsIgnoreCase("cookie")) {
                    for (String part : h[1].split(";")) {
                        int eq = part.indexOf('=');
                        if (eq > 0) cookies.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
                    }
                } else {
                    req.append(h[0]).append(": ").append(h[1]).append("\r\n");
                }
            }
            cookies.putAll(jar);
            if (!cookies.isEmpty()) {
                StringBuilder cb = new StringBuilder();
                for (Map.Entry<String, String> e : cookies.entrySet()) {
                    if (cb.length() > 0) cb.append("; ");
                    cb.append(e.getKey()).append('=').append(e.getValue());
                }
                req.append("Cookie: ").append(cb).append("\r\n");
            }
            req.append("Accept-Encoding: identity\r\n");
            if (body.length > 0 || method.equals("POST") || method.equals("PUT"))
                req.append("Content-Length: ").append(body.length).append("\r\n");
            req.append("Connection: close\r\n\r\n");
            OutputStream uout = up.out();
            uout.write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (body.length > 0) uout.write(body);
            uout.flush();

            InputStream uin = up.in();
            String head;
            Resp r = new Resp();
            while (true) {
                head = readHead(uin);
                if (head == null) throw new ProxyException(ERR_OTHER, null);
                String[] l = head.split("\r\n");
                String[] sp = l[0].split(" ");
                r.statusLine = l[0];
                r.status = sp.length > 1 ? Integer.parseInt(sp[1]) : 0;
                r.headers.clear();
                for (int i = 1; i < l.length; i++) {
                    int c = l[i].indexOf(':');
                    if (c > 0) r.headers.add(new String[] { l[i].substring(0, c).trim(), l[i].substring(c + 1).trim() });
                }
                if (r.status >= 100 && r.status < 200) continue; // skip interim responses
                break;
            }
            boolean noBody = method.equals("HEAD") || r.status == 204 || r.status == 304;
            if (!noBody) {
                String te = r.header("Transfer-Encoding");
                String cl = r.header("Content-Length");
                if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) r.body = readChunked(uin);
                else if (cl != null) r.body = readN(uin, Integer.parseInt(cl.trim()));
                else r.body = readAll(uin);
                String ce = r.header("Content-Encoding");
                if (ce != null) {
                    String c = ce.toLowerCase(Locale.ROOT);
                    if (c.contains("gzip")) { r.body = readAll(new GZIPInputStream(new ByteArrayInputStream(r.body))); r.remove("Content-Encoding"); }
                    else if (c.contains("deflate")) { r.body = readAll(new InflaterInputStream(new ByteArrayInputStream(r.body))); r.remove("Content-Encoding"); }
                }
            }
            return r;
        } catch (ProxyException e) {
            throw e;
        } catch (Exception e) {
            throw new ProxyException(classify(e), e);
        } finally {
            if (up != null) up.close();
        }
    }

    // ---------------------------------------------------------------- response rewriting

    private void rewriteAndSend(Resp r, OutputStream out, String loopOrigin) throws IOException {
        String ct = String.valueOf(r.header("Content-Type")).toLowerCase(Locale.ROOT);
        boolean text = ct.contains("text/html") || ct.contains("javascript");
        byte[] body = r.body;
        if (text && body.length > 0) {
            String s = new String(body, StandardCharsets.ISO_8859_1); // byte-preserving
            body = absUrl.matcher(s).replaceAll(Matcher.quoteReplacement(loopOrigin)).getBytes(StandardCharsets.ISO_8859_1);
        }
        StringBuilder sb = new StringBuilder();
        sb.append(r.statusLine).append("\r\n");
        for (String[] h : r.headers) {
            String n = h[0].toLowerCase(Locale.ROOT);
            if (n.equals("content-length") || n.equals("transfer-encoding") || n.equals("connection")
                    || n.equals("strict-transport-security")) continue;
            String v = h[1];
            if (n.equals("location")) v = absUrl.matcher(v).replaceFirst(Matcher.quoteReplacement(loopOrigin));
            if (n.equals("set-cookie")) {
                // WebView origin is plain http on loopback; Secure/Domain would make it drop the cookie.
                v = v.replaceAll("(?i);\\s*secure", "").replaceAll("(?i);\\s*domain=[^;]*", "");
            }
            sb.append(h[0]).append(": ").append(v).append("\r\n");
        }
        sb.append("Content-Length: ").append(body.length).append("\r\nConnection: close\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    // ---------------------------------------------------------------- helpers

    static int classify(Throwable e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof SSLException) return ERR_TLS;
            t = t.getCause();
        }
        if (e instanceof SocketTimeoutException) return ERR_TIMEOUT;
        if (e instanceof UnknownHostException || e instanceof NoRouteToHostException) return ERR_NO_NETWORK;
        String m = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
        if (m.contains("network is unreachable") || m.contains("enetunreach")) return ERR_NO_NETWORK;
        if (e instanceof ConnectException) return ERR_UNREACHABLE;
        // BC and the platform stack sometimes wrap handshake problems in non-SSL exceptions
        if (m.contains("handshake") || m.contains("alert") || m.contains("protocol") || m.contains("cipher")) return ERR_TLS;
        return ERR_OTHER;
    }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream hb = new ByteArrayOutputStream();
        int state = 0, b;
        while (state < 4) {
            b = in.read();
            if (b < 0) return null;
            hb.write(b);
            if (hb.size() > MAX_HEADER) return null;
            if ((b == '\r' && (state == 0 || state == 2)) || (b == '\n' && (state == 1 || state == 3))) state++;
            else state = (b == '\r') ? 1 : 0;
        }
        return new String(hb.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        if (n < 0 || n > MAX_BODY) throw new IOException("bad length");
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int k = in.read(b, off, n - off);
            if (k < 0) throw new IOException("short body");
            off += k;
        }
        return b;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            o.write(buf, 0, n);
            if (o.size() > MAX_BODY) throw new IOException("too large");
        }
        return o.toByteArray();
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') break;
            if (b != '\r') sb.append((char) b);
        }
        return sb.toString();
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        while (true) {
            String l = readLine(in).trim();
            int semi = l.indexOf(';');
            if (semi >= 0) l = l.substring(0, semi);
            int n = Integer.parseInt(l, 16);
            if (n == 0) { while (readLine(in).length() > 0) { } break; }
            o.write(readN(in, n));
            readLine(in);
            if (o.size() > MAX_BODY) throw new IOException("too large");
        }
        return o.toByteArray();
    }

    private static void sendStatus(OutputStream o, int code, String text) throws IOException {
        o.write(("HTTP/1.1 " + code + " " + text + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1));
        o.flush();
    }
}
