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
import java.net.URLDecoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.concurrent.Semaphore;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.security.MessageDigest;
import java.security.SecureRandom;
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
public class LegacyTlsProxy {

    public static final int ERR_NO_NETWORK = 1;
    public static final int ERR_UNREACHABLE = 2;
    public static final int ERR_TIMEOUT = 3;
    public static final int ERR_TLS = 4;
    public static final int ERR_OTHER = 5;
    public static final int ERR_LOOP = 6;

    public interface Listener {
        void onProxyError(int kind);
        /** documentRequest=false for subresources/XHR: their failure must not fail the page. */
        default void onProxyError(int kind, boolean documentRequest) { onProxyError(kind); }
    }

    static boolean isDocumentRequest(String method, String target, List<String[]> headers) {
        if (isStatic(target)) return false;
        String dest = null, accept = null;
        for (String[] h : headers) {
            if (h[0].equalsIgnoreCase("sec-fetch-dest")) dest = h[1].trim().toLowerCase(Locale.ROOT);
            if (h[0].equalsIgnoreCase("accept")) accept = h[1].toLowerCase(Locale.ROOT);
        }
        if (dest != null) return dest.equals("document") || dest.equals("iframe");
        if ("POST".equals(method)) return true;
        return accept != null && accept.contains("text/html");
    }

    /**
     * A response the modem means as a file rather than a page: its log download, a backup, anything it
     * marks as an attachment or sends as an opaque byte stream. A WebView with no download listener drops
     * these silently, which is exactly what happened to his Log Management download, so the proxy hands
     * the bytes to the app instead of relying on the WebView.
     */
    public interface FileListener {
        void onFile(String name, String mime, byte[] body);
    }

    private volatile FileListener fileListener;

    public void setFileListener(FileListener l) { fileListener = l; }

    /** True when the modem marks this response as a file, by disposition or by an opaque content type. */
    static boolean isFileResponse(Resp r) {
        String cd = r.header("Content-Disposition");
        if (cd != null && cd.toLowerCase(Locale.ROOT).contains("attachment")) return true;
        String ct = String.valueOf(r.header("Content-Type")).toLowerCase(Locale.ROOT);
        return ct.contains("application/octet-stream") || ct.contains("application/download")
                || ct.contains("application/x-download");
    }

    /** The name the modem gave the file, or one made from the path. Never a path, never empty. */
    static String fileNameOf(Resp r, String path) {
        String cd = r.header("Content-Disposition");
        if (cd != null) {
            Matcher m = Pattern.compile("filename\\*?\\s*=\\s*\"?([^\";\\r\\n]+)\"?", Pattern.CASE_INSENSITIVE).matcher(cd);
            if (m.find()) {
                String n = m.group(1).trim();
                int q = n.lastIndexOf("''"); // RFC 5987: UTF-8''name.txt
                if (q >= 0) n = n.substring(q + 2);
                try { n = URLDecoder.decode(n, "UTF-8"); } catch (Exception ignored) { }
                n = n.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
                if (n.length() > 0) return n;
            }
        }
        String base = path == null ? "" : path.substring(path.lastIndexOf('/') + 1);
        if (base.length() == 0) base = "modem-file";
        if (base.indexOf('.') < 0) base = base + ".txt";
        return base;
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
    private volatile Listener listener;

    /** Rebind after activity recreation so errors reach the live screen, not a destroyed one. */
    public void setListener(Listener l) { listener = l; }
    private final List<TlsConnector> connectors;
    private final Pattern absUrl;

    private volatile boolean plainMode = false; // OFF by default
    private volatile TlsProbe.Selection selection;
    private ServerSocket server;
    private volatile boolean running;
    private volatile String hint;
    /** Cookies the modem has handed out, so a read-only page fetch is as authenticated as the page. */
    private final java.util.Map<String, String> sessionCookies =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<String, String>());

    // Loopback is not a trust boundary on Android: another app can find this port. A per-process
    // secret, known only to this app's WebView (cookie) and its own fetches (header), gates handle().
    static final String AUTH_COOKIE = "__ml_auth";
    static final String AUTH_HEADER = "X-ModemLogin-Auth";
    private final String authSecret = newAuthSecret();

    private static String newAuthSecret() {
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        StringBuilder out = new StringBuilder();
        for (byte x : b) out.append(String.format("%02x", x & 0xff));
        return out.toString();
    }

    /** For MainActivity only: the cookie value its WebView must present. Never logged. */
    public String authSecret() { return authSecret; }

    static boolean authorized(List<String[]> headers, String secret) {
        if (headers == null || secret == null) return false;
        for (String[] h : headers) {
            if (h[0] == null || h[1] == null) continue;
            if (h[0].equalsIgnoreCase(AUTH_HEADER) && constantTimeEquals(h[1].trim(), secret)) return true;
            if (h[0].equalsIgnoreCase("cookie")) {
                for (String part : h[1].split(";")) {
                    int eq = part.indexOf('=');
                    if (eq > 0 && part.substring(0, eq).trim().equals(AUTH_COOKIE)
                            && constantTimeEquals(part.substring(eq + 1).trim(), secret)) return true;
                }
            }
        }
        return false;
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    /** The auth cookie removed, so the secret never reaches the modem. Other cookies pass through. */
    static String stripAuthCookie(String cookieHeader) {
        if (cookieHeader == null) return null;
        StringBuilder out = new StringBuilder();
        for (String part : cookieHeader.split(";")) {
            String t = part.trim();
            int eq = t.indexOf('=');
            if (eq > 0 && t.substring(0, eq).trim().equals(AUTH_COOKIE)) continue;
            if (t.length() == 0) continue;
            if (out.length() > 0) out.append("; ");
            out.append(t);
        }
        return out.length() == 0 ? null : out.toString();
    }

    /** Which paths the last serve of them came from the page cache. Read by the app's landing test. */
    private final java.util.Map<String, Boolean> pageFromCache = new java.util.concurrent.ConcurrentHashMap<String, Boolean>();

    /** A reconnect sets this: the next page request asks the modem, not our own disk. */
    private volatile boolean skipPageCacheOnce;

    // ---- upstream: this firmware holds one conversation at a time. A second connection opened
    // ---- while one is in flight comes back closed, so parallelism is not a tuning question here,
    // ---- it is unsupported. One request at a time, in order, on one connection. What makes a
    // ---- repeat load fast is the disk cache, not concurrency.
    private static final int POOL_SIZE = 1;
    private final Semaphore poolPermits = new Semaphore(POOL_SIZE, true);
    private final Deque<Conn> idleConns = new ArrayDeque<Conn>();
    /** Set once the prefetch has failed twice: it never retries into the same wall after that. */
    private volatile boolean prefetchOff;
    /** Small fixed waits, paid only when something has already failed. */
    private static final long RETRY_SETTLE_MS = 200;
    private static final long PREFETCH_SETTLE_MS = 600;
    private static final long PREFETCH_RETRY_MS = 1500;

    // ---- in-memory cache for static assets only. Never HTML, never a POST, dropped on reconnect.
    private static final String[] CACHE_EXT = { ".css", ".js", ".png", ".jpg", ".jpeg", ".gif", ".ico",
            ".woff", ".woff2", ".svg" };
    private static final long CACHE_TTL_MS = 6 * 60 * 60 * 1000L;
    private static final int CACHE_MAX_ENTRIES = 200;
    private static final long CACHE_MAX_BYTES = 12L * 1024 * 1024;
    private static final long CACHE_MAX_ITEM = 2L * 1024 * 1024;
    private long cacheBytes;
    private final java.util.Map<String, Cached> cache = new LinkedHashMap<String, Cached>(16, 0.75f, true);

    // ---- the same cache on disk. One handshake costs the modem about 0.8 s and it serialises them,
    // ---- so what a previous run already paid for must not be paid again after the app is closed.
    private volatile DiskCache disk;
    /** Set when a login lands in this run: from then on a page is always fetched, never served stale. */
    private volatile boolean loggedInThisRun;
    /** Login POSTs actually sent to the modem. Attempts count only from here. */
    private final java.util.concurrent.atomic.AtomicInteger loginPostsSeen =
            new java.util.concurrent.atomic.AtomicInteger();
    public int loginPostsSeen() { return loginPostsSeen.get(); }
    private int diskHitCount;
    private final java.util.Set<String> refreshing = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    // ---- one page held briefly so a prefetch can hand it to the WebView without a second wait
    private static final long PAGE_TTL_MS = 120000L;
    private final java.util.Map<String, Cached> pageCache = new java.util.HashMap<String, Cached>();

    // ---- measurements, in memory only. Nothing is written anywhere.
    private int handshakeCount;
    private int closedCount;
    private int reuseCount;
    private int http10Count;
    /** Set once the modem is seen answering HTTP/1.0 without keep-alive and dropping sockets. */
    private volatile boolean http10NoKeepAlive;
    private volatile boolean reuseDisabled;
    private int requestCount;
    private int cacheHitCount;
    private long ttfbFirstMs = -1;
    private int pageHandshakes;
    private boolean pageWindowOpen;
    private long pageStartMs;
    private boolean ttfbPending;
    private final java.util.List<Object[]> slowest = new java.util.ArrayList<Object[]>();

    // ---- the modem paths this session actually opened, for the read-only audit
    private final LinkedHashSet<String> visitedPages = new LinkedHashSet<String>();
    /** Discovery-local cookie jar: follows SID rotation without overwriting the live session. */
    private final java.util.Map<String, String> discoveryCookies =
            new LinkedHashMap<String, String>();
    /** ZTE session token captured only in memory; never logged, traced, or exported. */
    private volatile String sessionTokenName;
    private volatile String sessionTokenValue;
    private volatile String discoveryReferer = "/";
    /** Exact visited path incl. token, memory only; trace/export see safe path + key names. */
    private final java.util.Map<String, String> exactVisited =
            new LinkedHashMap<String, String>();
    private volatile boolean discoveryRetryUsed;
    /** Hard total deadline per request chain; socket timeouts shrink to what remains. */
    private final ThreadLocal<Long> deadlineAt = new ThreadLocal<Long>();
    private final ThreadLocal<Socket> activeSocket = new ThreadLocal<Socket>();
    private final ThreadLocal<Boolean> discoveryThread = new ThreadLocal<Boolean>();
    private final java.util.Set<Socket> activeSockets =
            java.util.Collections.synchronizedSet(new java.util.HashSet<Socket>());
    static final long DOCUMENT_DEADLINE_MS = 30000L;
    static final long DISCOVERY_DEADLINE_MS = 15000L;

    private long remainingMs() {
        Long d = deadlineAt.get();
        return d == null ? Long.MAX_VALUE : d - System.currentTimeMillis();
    }
    private void checkDeadline() throws IOException {
        long left = remainingMs();
        if (left <= 0) throw new IOException("deadline exceeded");
        Socket sk = activeSocket.get();
        if (sk != null && !sk.isClosed())
            sk.setSoTimeout((int) Math.max(1, Math.min(READ_TIMEOUT_MS, left)));
    }
    /** Cancel discovery for real: close upstream sockets so reads die and the permit frees. */
    public void cancelDiscovery() {
        synchronized (activeSockets) {
            for (Socket sk : new java.util.ArrayList<Socket>(activeSockets)) {
                try { sk.close(); } catch (IOException ignored) { }
            }
        }
    }
    /** Exact replay only when the query carries routing + token/session keys, never actions. */
    static boolean exactReplaySafe(String path) {
        if (path == null) return false;
        int q = path.indexOf('?');
        if (q < 0) return true;
        for (String part : path.substring(q + 1).split("&")) {
            String name = part.split("=", 2)[0].toLowerCase(Locale.ROOT);
            if (!(name.equals("pid") || name.equals("nextpage") || name.equals("page")
                    || name.equals("subpage") || name.contains("token")
                    || name.contains("session"))) return false;
        }
        return true;
    }

    String sessionKeyNames(String path) {
        StringBuilder out = new StringBuilder();
        synchronized (discoveryCookies) {
            for (String k : discoveryCookies.keySet()) {
                if (out.length() > 0) out.append(',');
                out.append("cookie:").append(k);
            }
        }
        if (path != null) {
            int q = path.indexOf('?');
            if (q >= 0) for (String part : path.substring(q + 1).split("&")) {
                String name = part.split("=", 2)[0];
                String low = name.toLowerCase(Locale.ROOT);
                if (low.contains("token") || low.contains("session")) {
                    if (out.length() > 0) out.append(',');
                    out.append("query:").append(name);
                }
            }
        }
        return out.length() == 0 ? "none" : out.toString();
    }

    public LegacyTlsProxy(String host, int tlsPort, int plainPort, List<TlsConnector> connectors, Listener listener) {
        this.host = host;
        this.tlsPort = tlsPort;
        this.plainPort = plainPort;
        this.connectors = connectors;
        this.listener = listener;
        this.absUrl = Pattern.compile("https?://" + Pattern.quote(host) + "(:\\d+)?");
    }

    private volatile String userAgent = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Mobile Safari/537.36";

    /** The WebView's own user agent, so a page fetch looks like the browser that already works. */
    public void setUserAgent(String ua) {
        if (ua != null && ua.length() > 0) userAgent = ua;
    }

    public void setPlainMode(boolean plain) {
        if (plainMode != plain) { plainMode = plain; clearPool(); }
    }
    public boolean isPlainMode() { return plainMode; }

    /** True once a POST in this session came back as anything other than the login page. */
    public boolean loggedIn() { return loggedInThisRun; }

    /** Discovery proved the session is gone: next attempt must log in again
     *  instead of trusting a stale loggedIn flag forever (4.5.7 stale live). */
    public void markSessionDropped() { loggedInThisRun = false; }

    /** One bounded login with saved credentials for self-discovery; values never logged. */
    public boolean loginSaved(String user, String pass) {
        if (loggedInThisRun) return true;
        if (user == null || pass == null) return false;
        try {
            prewarm();
            // No page read here: loginByPost resolves the token field first, then fetches the
            // token, then posts immediately. Any extra read in between rotates SID.
            String target = "/?Frm_Username=" + urlEncode(user)
                    + "&Frm_Password=" + urlEncode(pass);
            Resp r = loginByPost(target);
            loggedInThisRun = r != null && (r.status == 200 || r.status == 302 || r.status == 303)
                    && !looksLikeLoginPage(r);
            return loggedInThisRun;
        } catch (Exception e) {
            AppLog.w("login", "saved-login self-discovery failed: " + e.getClass().getSimpleName());
            return false;
        }
    }

    /** True when the last serve of this path was our own cached copy, not the modem's answer. */
    public boolean pageCameFromCache(String path) { return Boolean.TRUE.equals(pageFromCache.get(path)); }

    /** The next page request goes to the modem. A reconnect wants the modem's answer, not our disk. */
    public void skipPageCacheOnce() { skipPageCacheOnce = true; }
    public TlsProbe.Selection getSelection() { return selection; }

    /** The combination to try first next time, as a short string; null until something worked. */
    public String currentSpec() { return TlsProbe.spec(selection); }

    /** Drops the remembered combination so the next attempt probes again. */
    public void reset() {
        selection = null;
        AppLog.i("pool", "reset: selection, pool and cache dropped");
        clearPool();
        synchronized (cache) { cache.clear(); cacheBytes = 0; }
    }

    /** The cache on disk: set once the app knows its private cache directory. */
    public void setDiskCache(DiskCache d) {
        disk = d;
        if (d != null) AppLog.i("cache", "disk cache opened: " + d.describe());
    }

    public DiskCache diskCache() { return disk; }

    public int diskHits() { synchronized (this) { return diskHitCount; } }

    /** Empties both caches and says how much disk it freed. The button in the sheet calls this. */
    public long clearCaches() {
        DiskCache d = disk;
        long freed = d == null ? 0 : d.clear();
        synchronized (cache) { cache.clear(); cacheBytes = 0; }
        synchronized (pageCache) { pageCache.clear(); }
        AppLog.i("cache", "cleared by hand: " + freed + " bytes on disk");
        return freed;
    }

    /** A combination that worked in an earlier session, tried before any probing. */
    public void setHint(String spec) { hint = spec; }

    /**
     * Does the connection work before the WebView asks for the page, so the first request finds the
     * upstream path already settled instead of waiting on a probe.
     */
    public void prewarm() {
        if (selection == null) {
            try {
                TlsProbe.Selection sel = TlsProbe.byHint(connectors, host, tlsPort, hint);
                if (sel == null) sel = TlsProbe.first(connectors, host, tlsPort);
                if (sel != null) selection = sel;
            } catch (Exception ignored) {
                // the first real request will report the failure through the listener
            }
        }
        // No warm-up: every socket this modem is handed before the page asks for one is a socket
        // it closes, so warming only buys wait. The first page request opens its own connection.
    }

    /** Diagnostics: what the modem answers to a raw ClientHello, over plain HTTP, and per suite. */
    public String diagnose() { return diagnose(null); }

    public String diagnose(TlsProbe.Progress p) {
        String report = TlsProbe.fullReport(connectors, host, tlsPort, plainPort, p);
        if (TlsProbe.lastSuccess != null) selection = TlsProbe.lastSuccess; // reuse what the sweep found
        return report + "\n" + perfReport();
    }

    /**
     * One GET through the same tunnel and cookies the page uses, for the read-only settings audit.
     * Returns the body, or null when the page could not be read. Nothing else is ever sent.
     */
    /** The outcome of one read-only page fetch: the body even when it failed, and why. */
    static final class Page {
        final int status;
        final String body;
        final String why;
        final boolean ok;
        /** Redacted content-type category only (html/text/other/unknown), never raw parameters. */
        final String contentType;
        boolean sessionRetried;
        String sessionKeys = "none";
        /** The cookies this response set, name to value. The login page is what hands the session out. */
        final Map<String, String> cookies;
        Page(int status, String body, String why, boolean ok) {
            this(status, body, why, ok, null, "unknown");
        }
        Page(int status, String body, String why, boolean ok, Map<String, String> cookies) {
            this(status, body, why, ok, cookies, "unknown");
        }
        Page(int status, String body, String why, boolean ok, Map<String, String> cookies,
             String contentType) {
            this.status = status; this.body = body; this.why = why; this.ok = ok;
            this.cookies = cookies;
            this.contentType = contentType == null ? "unknown" : contentType;
        }
        boolean ok() { return ok; }
    }

    public String fetchPage(String path) {
        Page p = readPage(path);
        return p.ok() ? p.body : null;
    }

    /**
     * One GET with the headers a browser sends, so the modem sees the same kind of request that its
     * own frameset makes: user agent, accept, language and a referer on its own origin.
     */
    public Page readPage(String path) {
        return readPage(path, true);
    }

    /**
     * Discovery read: carries the signed-in session but never writes response cookies back over
     * it, so a status page cannot corrupt the live WebView session.
     */
    public Page readPageDiscovery(String path) {
        String exact;
        synchronized (exactVisited) { exact = exactVisited.get(path); }
        String target = exact != null ? exact : path;
        long previous = deadlineAt.get() == null ? 0 : deadlineAt.get();
        deadlineAt.set(System.currentTimeMillis() + DISCOVERY_DEADLINE_MS);
        discoveryThread.set(Boolean.TRUE);
        try {
            Page page = readPage(target, true, true, discoveryReferer);
            if (page != null) page.sessionKeys = sessionKeyNames(target);
            if (page != null && page.body != null && hasSessionErrorDocument(page.body)
                    && !"/".equals(path) && !discoveryRetryUsed
                    && remainingMs() > 3000) {
                // One changed-variable retry per run, not four identical ones: refresh
                // home for fresh cookie/token, then retry with the token appended.
                discoveryRetryUsed = true;
                Page home = readPage("/", true, true, "/");
                if (home != null && home.body != null) captureSessionToken(home.body);
                String retryTarget = withSessionToken(target);
                Page retry = readPage(retryTarget, true, true, discoveryReferer);
                if (retry != null) {
                    retry.sessionRetried = true;
                    retry.sessionKeys = sessionKeyNames(retryTarget);
                    if (retry.body != null && !hasSessionErrorDocument(retry.body)) {
                        discoveryReferer = path;
                        return retry;
                    }
                    page = retry;
                }
            }
            if (page != null && page.ok() && page.body != null
                    && !hasSessionErrorDocument(page.body)) discoveryReferer = path;
            return page;
        } finally {
            discoveryThread.remove();
            if (previous == 0) deadlineAt.remove(); else deadlineAt.set(previous);
        }
    }

    /** Starts a discovery run from the live session cookies, then tracks rotation locally. */
    public void beginDiscovery() {
        discoveryReferer = "/";
        discoveryRetryUsed = false;
        synchronized (discoveryCookies) {
            discoveryCookies.clear();
            synchronized (sessionCookies) { discoveryCookies.putAll(sessionCookies); }
        }
    }

    private String withSessionToken(String path) {
        String name = sessionTokenName, value = sessionTokenValue;
        if (path == null || "/".equals(path) || name == null || value == null) return path;
        // Replace a stale token parameter with the fresh captured one; appending a
        // second copy would replay the old value the router already rejected.
        java.util.regex.Matcher m = Pattern.compile("(?i)([?&])"
                + Pattern.quote(name) + "=[^&]*").matcher(path);
        if (m.find()) return m.replaceFirst("$1" + name + "=" + urlEncode(value));
        return path + (path.indexOf('?') >= 0 ? "&" : "?") + name + "=" + urlEncode(value);
    }

    private void captureSessionToken(String text) {
        if (text == null) return;
        Matcher m = Pattern.compile("(?i)([A-Za-z0-9_]*session_?token)"
                + "(?:\\s*=\\s*[\"']?|\\s+value\\s*=\\s*[\"']|\"\\s*:\\s*\")"
                + "([A-Za-z0-9._~%+\\-/=]{4,512})").matcher(text);
        if (m.find()) {
            sessionTokenName = m.group(1);
            sessionTokenValue = m.group(2);
            return;
        }
        Matcher input = Pattern.compile("(?is)<input\\b[^>]*(?:name|id)\\s*=\\s*"
                + "[\"']([A-Za-z0-9_]*session_?token)[\"'][^>]*>").matcher(text);
        if (input.find()) {
            Matcher value = Pattern.compile("(?is)\\bvalue\\s*=\\s*[\"']([^\"']{4,512})[\"']")
                    .matcher(input.group());
            if (value.find()) {
                sessionTokenName = input.group(1);
                sessionTokenValue = value.group(1);
            }
        }
    }

    private void captureRequestCookies(String cookieHeader) {
        if (cookieHeader == null) return;
        for (String part : cookieHeader.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String name = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            if (name.length() == 0 || AUTH_COOKIE.equals(name)) continue;
            sessionCookies.put(name, value);
        }
    }

    private static boolean hasSessionErrorDocument(String body) {
        if (body == null) return false;
        if (Pattern.compile("(?is)<IF_ERRORSTR>\\s*[^<]+</IF_ERRORSTR>")
                .matcher(body).find()) return true;
        return Pattern.compile("(?i)(?:session_error|session error)\\s*[:=]")
                .matcher(body).find();
    }

    /** Cache keys/logs never carry session/token/password query values. */
    static String safeCacheKey(String path) {
        if (path == null) return null;
        int q = path.indexOf('?');
        if (q < 0) return path;
        StringBuilder out = new StringBuilder(path.substring(0, q));
        String sep = "?";
        for (String part : path.substring(q + 1).split("&")) {
            String name = part.split("=", 2)[0].toLowerCase(Locale.ROOT);
            if (name.contains("token") || name.contains("session")
                    || name.contains("password") || name.contains("passwd")
                    || name.contains("secret") || name.contains("auth")) continue;
            out.append(sep).append(part);
            sep = "&";
        }
        return out.toString();
    }

    /**
     * The same read, optionally with no cookie at all. A sessionless read asks the question a browser
     * that has never logged in asks, and that is the only answer worth trusting as the login page: with
     * the session cookies the modem answers with the page behind the login, which on this firmware also
     * carries a password field.
     */
    Page readPage(String path, boolean withSession) {
        return readPage(path, withSession, false);
    }

    private Page readPage(String path, boolean withSession, boolean preserveSession) {
        return readPage(path, withSession, preserveSession, "/");
    }

    private Page readPage(String path, boolean withSession, boolean preserveSession,
                          String refererPath) {
        List<String[]> h = new ArrayList<String[]>();
        h.add(new String[] { "User-Agent", userAgent });
        h.add(new String[] { "Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8" });
        h.add(new String[] { "Accept-Language", "ar,en-US;q=0.8,en;q=0.7" });
        String safeReferer = refererPath == null || !refererPath.startsWith("/")
                ? "/" : safeCacheKey(refererPath.split("#", 2)[0]);
        h.add(new String[] { "Referer", "https://" + host + safeReferer });
        try {
            // Its own connection on purpose: the prefetch must not depend on a pooled socket that
            // the modem may already have dropped, and it must not take one from the page either.
            Resp r = fetchFollowing("GET", path, h, new byte[0], false, withSession, preserveSession);
            String body = r.body.length > 0 ? new String(r.body, StandardCharsets.ISO_8859_1) : null;
            captureSessionToken(path);
            captureSessionToken(body);
            Map<String, String> set = new LinkedHashMap<String, String>();
            for (String[] hh : r.headers) {
                if (!hh[0].equalsIgnoreCase("set-cookie")) continue;
                String nv = hh[1].split(";", 2)[0];
                int eq = nv.indexOf('=');
                if (eq > 0) set.put(nv.substring(0, eq).trim(), nv.substring(eq + 1).trim());
            }
            String ct = r.header("Content-Type");
            String category = contentTypeCategory(ct);
            if (r.status != 200)
                return new Page(r.status, body, "HTTP " + r.status, false, set, category);
            if (body == null)
                return new Page(r.status, null, "empty body", false, set, category);
            if (ct != null && ct.toLowerCase(Locale.ROOT).indexOf("html") < 0)
                return new Page(r.status, body, "not html", false, set, category);
            return new Page(r.status, body, null, true, set, category);
        } catch (Exception e) {
            String m = e.getMessage();
            return new Page(0, null, e.getClass().getSimpleName() + (m == null ? "" : ": " + m), false);
        }
    }

    private static String contentTypeCategory(String ct) {
        if (ct == null || ct.trim().length() == 0) return "unknown";
        String low = ct.toLowerCase(Locale.ROOT);
        if (low.contains("html")) return "html";
        if (low.startsWith("text/")) return "text";
        if (low.contains("json")) return "json";
        if (low.contains("xml")) return "xml";
        return "other";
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
        synchronized (visitedPages) { visitedPages.clear(); synchronized (exactVisited) { exactVisited.clear(); } }
        synchronized (discoveryCookies) { discoveryCookies.clear(); }
        sessionTokenName = null;
        sessionTokenValue = null;
        discoveryReferer = "/";
        clearPool();
        try { if (server != null) server.close(); } catch (IOException ignored) { }
    }

    // ---------------------------------------------------------------- upstream connection

    /** An upstream connection: plain socket or TLS session over a socket. */
    private static final class Conn {
        final Socket raw; final TlsSession tls;
        final boolean tlsMode; final int port; final String identity;
        Conn(Socket raw, TlsSession tls) { this(raw, tls, tls != null, -1, tls != null ? "tls" : "plain"); }
        Conn(Socket raw, TlsSession tls, boolean tlsMode, int port, String identity) {
            this.raw = raw; this.tls = tls; this.tlsMode = tlsMode; this.port = port; this.identity = identity;
        }
        boolean matches(boolean wantTls, int wantPort, String wantIdentity) {
            return tlsMode == wantTls && port == wantPort && identity.equals(wantIdentity);
        }
        InputStream in() throws IOException { return tls != null ? tls.getInputStream() : raw.getInputStream(); }
        OutputStream out() throws IOException { return tls != null ? tls.getOutputStream() : raw.getOutputStream(); }
        void close() {
            try { if (tls != null) tls.close(); } catch (Exception ignored) { }
            try { raw.close(); } catch (IOException ignored) { }
        }
        /**
         * True only when the peer has not closed the connection and left nothing behind: a 1 ms read
         * must time out. Anything else means this socket cannot be reused safely.
         */
        boolean reusableNow() {
            int old;
            try {
                old = raw.getSoTimeout();
            } catch (Exception e) {
                return false;
            }
            try {
                raw.setSoTimeout(1);
                in().read(); // a byte or -1: stray data or a closed peer, both unusable
                return false;
            } catch (java.net.SocketTimeoutException e) {
                return true;
            } catch (Exception e) {
                return false;
            } finally {
                try { raw.setSoTimeout(old); } catch (Exception ignored) { }
            }
        }
    }

    private static String identityOf(TlsProbe.Selection sel) {
        return sel == null ? "tls-probe" : sel.connector.name() + "|" + sel.protocol + "|" + sel.suites + "|" + sel.bare;
    }

    private String currentIdentity(boolean tls) {
        if (!tls) return "plain";
        TlsProbe.Selection sel = selection;
        return sel == null ? "tls-probe" : identityOf(sel);
    }

    private Conn openTls(int port) throws Exception {
        Conn c = openTlsUncounted(port);
        synchronized (this) {
            handshakeCount++;
            if (pageWindowOpen) pageHandshakes++;
        }
        return c;
    }

    private Conn openTlsUncounted(int port) throws Exception {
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
        long t0 = System.currentTimeMillis();
        try {
            raw.connect(new InetSocketAddress(host, port),
                    (int) Math.max(1, Math.min(CONNECT_TIMEOUT_MS, remainingMs())));
            raw.setSoTimeout((int) Math.max(1, Math.min(READ_TIMEOUT_MS, remainingMs())));
            TlsSession session = sel.connector.connect(raw, host, port, sel.protocol, sel.suites, sel.bare);
            AppLog.i("tls", "handshake " + sel.connector.name() + " " + sel.protocol + " "
                    + sel.negotiatedSuite + (sel.bare ? " bare-hello" : " with-extensions")
                    + " " + (System.currentTimeMillis() - t0) + "ms");
            return new Conn(raw, session, true, port, identityOf(sel));
        } catch (Exception e) {
            AppLog.e("tls", "handshake failed " + sel.connector.name() + " " + sel.protocol
                    + " after " + (System.currentTimeMillis() - t0) + "ms", e);
            try { raw.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    private Conn openPlain(int port) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port),
                (int) Math.max(1, Math.min(CONNECT_TIMEOUT_MS, remainingMs())));
        s.setSoTimeout((int) Math.max(1, Math.min(READ_TIMEOUT_MS, remainingMs())));
        return new Conn(s, null, false, port, "plain");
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
            String method = rl[0];
            synchronized (this) { requestCount++; }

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
            if (!authorized(hdrs, authSecret)) {
                AppLog.w("proxy", "rejected a loopback request without the app session secret");
                sendStatus(cout, 403, "Forbidden");
                return;
            }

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
                if (n.equals(AUTH_HEADER.toLowerCase(Locale.ROOT))) continue; // never forwarded
                if (n.equals("cookie")) {
                    String kept = stripAuthCookie(h[1]);
                    captureRequestCookies(kept);
                    if (kept != null) fwd.add(new String[] { h[0], kept });
                    continue;
                }
                if (n.equals("host") || n.equals("connection") || n.equals("proxy-connection") || n.equals("keep-alive")
                        || n.equals("accept-encoding") || n.equals("upgrade-insecure-requests")
                        || n.equals("content-length") || n.equals("transfer-encoding") || n.equals("expect")
                        // A conditional request makes the modem answer 304 with no body, and the disk
                        // cache only keeps 200s, so the cache never refilled after he cleared it.
                        // Ask for the whole thing: Chrome keeps its own copy either way.
                        || n.equals("if-none-match") || n.equals("if-modified-since") || n.equals("if-range")) continue;
                fwd.add(n.equals("origin") || n.equals("referer")
                        ? new String[] { h[0], h[1].replace(loopOrigin, "https://" + host) } : h);
            }

            captureSessionToken(rl[1]);
            if (method.equals("GET") && isLoginAttempt(rl[1])) {
                // NEVER forward a credential-bearing GET: this firmware resets it, and the
                // WebView error page then shows the credentials in the URL. Convert here to
                // the correct token POST, then redirect to a clean "/" so neither the address
                // nor any error/history entry carries the password.
                long t0 = System.currentTimeMillis();
                try {
                    Resp r = loginByPost(rl[1]);
                    loggedInThisRun = (r.status == 200 || r.status == 302 || r.status == 303)
                            && !looksLikeLoginPage(r);
                    AppLog.w("login", "intercepted a GET login before it reached the modem; "
                            + "sent POST with token (" + (loginTokenSent ? "yes" : "no")
                            + "), answered " + r.status + ", redirecting to clean /");
                    Resp redir = new Resp();
                    redir.status = 303;
                    redir.statusLine = "HTTP/1.1 303 See Other";
                    redir.body = new byte[0];
                    redir.headers.add(new String[] { "Location", "/" });
                    for (String[] h : r.headers)
                        if (h[0].equalsIgnoreCase("set-cookie")) redir.headers.add(h);
                    recordSlow("POST / (converted GET login)", System.currentTimeMillis() - t0);
                    rewriteAndSend(redir, cout, loopOrigin);
                } catch (ProxyException e) {
                    AppLog.e("login", "converted POST login failed kind=" + e.kind, e.getCause());
                    if (listener != null) listener.onProxyError(e.kind, true);
                    sendStatus(cout, 502, "Bad Gateway");
                }
                return;
            }
            String pageKey = method.equals("GET") ? safeCacheKey(targetPath(rl[1])) : null;
            if (pageKey != null) {
                Cached ph = null;
                if (skipPageCacheOnce) {
                    skipPageCacheOnce = false;
                    AppLog.i("cache", "page " + pageKey + " goes to the modem: this is a reconnect");
                } else {
                    ph = pageGet(pageKey);
                    if (ph == null) ph = pageDiskGet(pageKey);
                }
                if (ph != null && !isLoginDocument(ph.body)) {
                    // A page behind the login belongs to one session. Serving it to the next one
                    // handed him a dashboard whose navigation went nowhere and whose login form
                    // was not there. Only the login document is ever served from cache.
                    forgetPage(pageKey);
                    ph = null;
                } else if (ph != null && loggedInThisRun) {
                    // The login page is cached for the cold start, not for after a login: once the
                    // session is live the modem's own answer is the only correct one.
                    ph = null;
                }
                if (ph != null) {
                    synchronized (this) { cacheHitCount++; }
                    pageFromCache.put(pageKey, Boolean.TRUE);
                    AppLog.i("cache", "page hit " + pageKey + " " + ph.body.length + "B");
                    rewriteAndSend(fromCache(ph), cout, loopOrigin);
                    return;
                }
                pageFromCache.put(pageKey, Boolean.FALSE);
            }
            String cacheKey = method.equals("GET") && isStatic(rl[1]) ? safeCacheKey(targetPath(rl[1])) : null;
            if (cacheKey != null) {
                Cached hit = cacheLookup(cacheKey);
                if (hit != null) {
                    synchronized (this) { cacheHitCount++; }
                    AppLog.i("cache", (hit.disk ? "disk hit " : "hit ") + cacheKey + " "
                            + hit.body.length + "B");
                    rewriteAndSend(fromCache(hit), cout, loopOrigin);
                    return;
                }
            }

            if (cacheKey != null) AppLog.i("cache", "miss " + cacheKey);

            Resp r;
            long t0 = System.currentTimeMillis();
            try {
                r = fetchFollowing(method, rl[1], fwd, body);
                if (method.equals("POST") && isLoginForm(body))
                    loginPostsSeen.incrementAndGet();
            } catch (ProxyException e) {
                // A login that arrives as GET /?Frm_Username=... is closed by this firmware. Send it
                // the way the page's own script would have: token first, then POST / with the fields.
                if (method.equals("GET") && isLoginAttempt(rl[1])) {
                    try {
                        r = loginByPost(rl[1]);
                        AppLog.w("login", "the GET login was closed; sent it as POST with the token field filled ("
                                + (loginTokenSent ? "yes" : "no") + ") and it answered " + r.status);
                    } catch (ProxyException e2) {
                        AppLog.e("http", "POST / login failed kind=" + e2.kind
                                + " after " + (System.currentTimeMillis() - t0) + "ms", e2.getCause());
                        if (listener != null) listener.onProxyError(e2.kind, isDocumentRequest(method, rl[1], hdrs));
                        sendStatus(cout, 502, "Bad Gateway");
                        return;
                    }
                } else {
                    AppLog.e("http", method + " " + pathOf(rl[1]) + " failed kind=" + e.kind
                            + " after " + (System.currentTimeMillis() - t0) + "ms", e.getCause());
                    if (listener != null) listener.onProxyError(e.kind, isDocumentRequest(method, rl[1], hdrs));
                    sendStatus(cout, 502, "Bad Gateway"); // empty body; the app shows its own Arabic message
                    return;
                }
            }
            AppLog.i("http", method + " " + pathOf(rl[1]) + " " + r.status + " "
                    + (System.currentTimeMillis() - t0) + "ms " + r.body.length + "B");
            if (method.equals("GET") && isLoginAttempt(rl[1]))
                AppLog.i("login", "the modem answered the login request with " + r.status
                        + " (" + r.body.length + "B)");
            if (method.equals("POST") && isLoginForm(body) && looksLikeLoginPage(r)) {
                // The page posted its own form and the modem handed the login page back: exactly what
                // his 3.2.1 log shows. One server-side retry, with the token fetched in this session.
                AppLog.w("login", "the POST carried the credentials and came back as the login page; retrying with the token");
                AppLog.i("login", "the page's own login POST body: " + fieldSummary(body)
                        + " (name and length, never the value)");
                try {
                    // The page's own POST was attempt one; this retry is attempt two, no third.
                    Resp r2 = loginByPost("/?" + new String(body, StandardCharsets.ISO_8859_1), false);
                    if (!looksLikeLoginPage(r2)) {
                        r = r2;
                        AppLog.w("login", "the token retry answered " + r2.status + " (" + r2.body.length + "B)");
                    } else {
                        AppLog.w("login", "the token retry answered the login page too (" + r2.body.length + "B)");
                    }
                } catch (ProxyException e2) {
                    AppLog.e("login", "the token retry failed kind=" + e2.kind, e2.getCause());
                }
            }
            if (method.equals("POST") && (r.status == 200 || r.status == 302 || r.status == 303)
                    && !looksLikeLoginPage(r)) {
                loggedInThisRun = true;
            }
            if (method.equals("POST") && (r.status == 200 || r.status == 302 || r.status == 303)) {
                // Only the page the modem itself named. Guessing a path was the bug: it asked for
                // /getpage.lua, which this firmware does not serve, and the modem answered by
                // closing the connection, twice, on every cold start.
                String loc = r.header("Location");
                prefetchDashboard("after the login post",
                        loc != null && loc.startsWith("/") && !loc.startsWith("//") ? loc : null);
            }
            recordSlow(method + " " + pathOf(rl[1]), System.currentTimeMillis() - t0);
            if (cacheKey != null && r.status == 200) {
                cachePut(cacheKey, r);
                diskPut("a:" + cacheKey, r);
                AppLog.i("cache", "store " + cacheKey + " " + r.body.length + "B");
            }
            if (r.body != null && r.body.length > 0)
                captureSessionToken(new String(r.body, StandardCharsets.ISO_8859_1));
            if (r.status == 200 && method.equals("GET")) {
                String ct = r.header("Content-Type");
                if (ct != null && ct.toLowerCase(Locale.ROOT).indexOf("html") >= 0) {
                    String pp = targetPath(rl[1]);
                    String safeVisited = RealData.safeVisitedPath(pp);
                    if (safeVisited != null) {
                        synchronized (visitedPages) {
                            visitedPages.remove(safeVisited);
                            visitedPages.add(safeVisited);
                            synchronized (exactVisited) { exactVisited.put(safeVisited, exactReplaySafe(pp) ? pp : safeVisited); }
                            while (visitedPages.size() > 32) {
                                java.util.Iterator<String> it = visitedPages.iterator();
                                it.next();
                                it.remove();
                            }
                        }
                    }
                    boolean loginPath = pp.equals("/") || pp.toLowerCase(Locale.ROOT).indexOf("login") >= 0;
                    if (pp.equals("/") && !looksLikeLoginPage(r)
                            && (hasCookieHeader(fwd) || !sessionCookies.isEmpty()))
                        loggedInThisRun = true; // valid saved WebView session, no POST needed
                    if (loginPath && looksLikeLoginPage(r)) {
                        // The confirmed login form at the login path is the one page worth keeping,
                        // even though its own response hands out the session cookie. Headers are
                        // sanitized before disk, so no Set-Cookie is stored with it.
                        diskPut("p:" + pp, r);
                        loggedInThisRun = false; // the session is gone: the cached login page is good again
                        // Keep visited menu paths across login: they are the
                        // routing evidence discovery needs after self-login.
                        synchronized (discoveryCookies) { discoveryCookies.clear(); }
                        sessionTokenName = null;
                        sessionTokenValue = null;
                    } else {
                        // Anything else -- the page behind the login, a settings page with a
                        // password field, a session answer -- is never cached as a login page.
                        // It also does not evict the cached login page: that copy is for the
                        // next cold start, and a live session passing through is no reason
                        // to throw it away.
                        if (hasCookieHeader(fwd) || !sessionCookies.isEmpty()) {
                            AppLog.i("cache", "not stored " + pp + " " + r.body.length
                                    + "B: the request carried a cookie, so the page belongs to that session");
                        }
                    }
                }
            }
            // His Log Management download is one of these: the modem answers with the log as an
            // attachment, the WebView has no download listener, and the tap did nothing at all. Hand the
            // bytes to the app here, where both a GET and a POST land, and relay the response as before.
            if (isFileResponse(r) && r.body != null && r.body.length > 0) {
                String name = fileNameOf(r, pathOf(rl[1]));
                AppLog.i("download", "the modem sent a file: " + name + " " + r.body.length + "B, "
                        + String.valueOf(r.header("Content-Type")));
                FileListener fl = fileListener;
                if (fl != null) {
                    try { fl.onFile(name, String.valueOf(r.header("Content-Type")), r.body); }
                    catch (Throwable t) { AppLog.e("download", "handing the file to the app failed", t); }
                }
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
        return fetchFollowing(method, target, headers, body, true);
    }

    private Resp fetchFollowing(String method, String target, List<String[]> headers, byte[] body,
                                boolean pooled) throws ProxyException {
        return fetchFollowing(method, target, headers, body, pooled, true);
    }

    private Resp fetchFollowing(String method, String target, List<String[]> headers, byte[] body,
                                boolean pooled, boolean withSession) throws ProxyException {
        return fetchFollowing(method, target, headers, body, pooled, withSession, false);
    }

    private Resp fetchFollowing(String method, String target, List<String[]> headers, byte[] body,
                                boolean pooled, boolean withSession,
                                boolean preserveSession) throws ProxyException {
        if (deadlineAt.get() == null) {
            deadlineAt.set(System.currentTimeMillis() + DOCUMENT_DEADLINE_MS);
            try {
                return fetchFollowingInner(method, target, headers, body, pooled,
                        withSession, preserveSession);
            } finally { deadlineAt.remove(); }
        }
        return fetchFollowingInner(method, target, headers, body, pooled,
                withSession, preserveSession);
    }

    private Resp fetchFollowingInner(String method, String target, List<String[]> headers,
                                byte[] body, boolean pooled, boolean withSession,
                                boolean preserveSession) throws ProxyException {
        boolean tls = !plainMode;
        int port = tls ? tlsPort : plainPort;
        String path = target;
        Set<String> seen = new HashSet<String>();
        List<String> cookiesOut = new ArrayList<String>();
        Map<String, String> jar;
        if (withSession && preserveSession) {
            synchronized (discoveryCookies) {
                if (discoveryCookies.isEmpty()) {
                    synchronized (sessionCookies) { discoveryCookies.putAll(sessionCookies); }
                }
                jar = new LinkedHashMap<String, String>(discoveryCookies);
            }
        } else if (withSession) {
            synchronized (sessionCookies) {
                jar = new LinkedHashMap<String, String>(sessionCookies);
            }
        } else {
            jar = new LinkedHashMap<String, String>();
        }
        for (int hop = 0; ; hop++) {
            String key = (tls ? "https" : "http") + "://" + host + ":" + port + " " + method + " " + path;
            if (!seen.add(key) || hop > MAX_HOPS) throw new ProxyException(ERR_LOOP, null);
            Resp r = once(tls, port, method, path, headers, body, jar, pooled, preserveSession);
            boolean redirect = r.status >= 300 && r.status < 400 && r.status != 304 && r.header("Location") != null;
            StringBuilder setNames = new StringBuilder();
            for (String[] h : r.headers) {
                if (h[0].equalsIgnoreCase("set-cookie")) {
                    cookiesOut.add(h[1]);
                    String nv = h[1].split(";", 2)[0];
                    int eq = nv.indexOf('=');
                    if (eq > 0) {
                        String name = nv.substring(0, eq).trim();
                        jar.put(name, nv.substring(eq + 1).trim());
                        if (setNames.length() > 0) setNames.append(',');
                        setNames.append(name);
                    }
                }
            }
            // Names only, never values. This one line is how the next log says which request in the
            // start hands the modem's session out, which is the question the 3.7 log could not answer.
            if (setNames.length() > 0)
                AppLog.i("jar", "modem set " + setNames + " on " + method + " " + pathOf(path));
            if (withSession && preserveSession) {
                synchronized (discoveryCookies) {
                    discoveryCookies.clear();
                    discoveryCookies.putAll(jar);
                }
            }
            if (!redirect) {
                // A sessionless read learns nothing: its cookies are not the session's.
                if (withSession && !preserveSession) sessionCookies.putAll(jar);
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
            if (preserveSession && !"/".equals(path)
                    && RealData.safeVisitedPath(path) == null) {
                // Discovery is read-only end to end: a safe first page may not redirect the
                // signed-in session into an action/config page.
                throw new ProxyException(ERR_OTHER, null);
            }
            if (r.status != 307 && r.status != 308) { method = "GET"; body = new byte[0]; }
        }
    }

    private Resp once(boolean tls, int port, String method, String path, List<String[]> headers, byte[] body,
                      Map<String, String> jar, boolean pooled, boolean keepCookies)
            throws ProxyException {
        boolean idempotent = method.equals("GET") || method.equals("HEAD");
        ProxyException first = null;
        Map<String, String> tryJar = jar;
        List<String[]> tryHeaders = headers;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                Resp ok = onceAttempt(tls, port, method, path, tryHeaders, body, tryJar, pooled && attempt == 0);
                if (tryJar != jar && jar != null && tryJar != null) jar.putAll(tryJar);
                return ok;
            } catch (ProxyException e) {
                if (attempt == 0 && idempotent && remainingMs() > 2000
                        && !String.valueOf(e.getMessage()).contains("deadline")) {
                    if (!keepCookies
                            && ((tryJar != null && !tryJar.isEmpty()) || hasCookieHeader(tryHeaders))) {
                        // A stale cookie is the one thing the app can change without touching the
                        // modem: the same request without cookies is the next thing worth trying.
                        AppLog.w("pool", "request failed with cookies, one retry without them: " + reasonOf(e));
                        tryJar = new LinkedHashMap<String, String>();
                        tryHeaders = withoutCookies(tryHeaders);
                        first = e;
                        try {
                            Thread.sleep(RETRY_SETTLE_MS);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                        continue;
                    }
                    AppLog.w("pool", "request failed, one retry on a new connection: " + reasonOf(e));
                    first = e;
                    // The modem drops the first connection after a start, and retrying instantly
                    // can arrive while it is still tearing that socket down. A short settle costs
                    // 200 ms once and turns that lost handshake into a retry that wins.
                    try {
                        Thread.sleep(RETRY_SETTLE_MS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                    continue; // a connection the modem dropped costs one retry, nothing else
                }
                AppLog.w("pool", "request failed twice on the serial connection: " + reasonOf(e));
                throw e;
            }
        }
        throw first != null ? first : new ProxyException(ERR_OTHER, null);
    }

    /**
     * One request on an upstream connection. A borrowed pooled socket goes back to the pool only when the
     * response was framed well enough to know exactly where it ended.
     */
    private Resp onceAttempt(boolean tls, int port, String method, String path, List<String[]> headers, byte[] body,
                             Map<String, String> jar, boolean allowPooled) throws ProxyException {
        Conn up = null;
        boolean reusable = false;
        try {
            long wait = Math.min(remainingMs(), DOCUMENT_DEADLINE_MS);
            if (wait <= 0 || !poolPermits.tryAcquire(wait,
                    java.util.concurrent.TimeUnit.MILLISECONDS))
                throw new ProxyException(ERR_OTHER,
                        new IOException("deadline exceeded waiting for modem connection"));
        } catch (InterruptedException ie) {
            throw new ProxyException(ERR_OTHER, ie);
        }
        try {
            if (allowPooled) up = borrowConn(tls, port, currentIdentity(tls));
            if (up == null) {
                try {
                    up = tls ? openTls(port) : openPlain(port);
                } catch (Exception e) {
                    throw new ProxyException(classify(e), e);
                }
            }
            activeSocket.set(up.raw);
            if (Boolean.TRUE.equals(discoveryThread.get())) activeSockets.add(up.raw);
            checkDeadline();
            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(host).append("\r\n");
            Map<String, String> cookies = new LinkedHashMap<String, String>();
            cookies.putAll(jar);
            for (String[] h : headers) {
                if (h[0].equalsIgnoreCase("cookie")) {
                    // The WebView's current cookie wins over any older jar copy: SID
                    // rotation otherwise sends a stale session and ZTE answers
                    // session_error even though the visible page is signed in.
                    for (String part : h[1].split(";")) {
                        int eq = part.indexOf('=');
                        if (eq > 0) cookies.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
                    }
                } else {
                    req.append(h[0]).append(": ").append(h[1]).append("\r\n");
                }
            }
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
            req.append("Connection: keep-alive\r\n\r\n");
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
            synchronized (this) {
                if (pageWindowOpen && ttfbPending) {
                    ttfbFirstMs = System.currentTimeMillis() - pageStartMs;
                    ttfbPending = false;
                }
            }
            boolean noBody = method.equals("HEAD") || r.status == 204 || r.status == 304;
            reusable = true;
            String connHdr = r.header("Connection");
            String connLow = connHdr == null ? "" : connHdr.toLowerCase(Locale.ROOT);
            if (connLow.contains("close")) reusable = false;
            if (r.statusLine != null && r.statusLine.startsWith("HTTP/1.0")) {
                synchronized (this) { http10Count++; }
                if (!connLow.contains("keep-alive")) {
                    reusable = false;
                    http10NoKeepAlive = true;
                    if (!reuseDisabled) {
                        // Do not wait for a failure to notice: this modem closes after every
                        // response, so a socket left in the pool is a socket that will be dead.
                        reuseDisabled = true;
                        clearPool();
                        AppLog.w("pool", "modem answers HTTP/1.0 and drops the socket: reuse disabled, "
                                + "every request opens its own connection");
                    }
                }
            }
            if (!reusable) synchronized (this) { closedCount++; }
            if (!noBody) {
                String te = r.header("Transfer-Encoding");
                String cl = r.header("Content-Length");
                if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
                    r.body = readChunked(uin);
                } else if (cl != null) {
                    r.body = readN(uin, Integer.parseInt(cl.trim()));
                } else {
                    r.body = readAll(uin);   // framed by the close: this socket is finished
                    reusable = false;
                }
                String ce = r.header("Content-Encoding");
                if (ce != null) {
                    String c = ce.toLowerCase(Locale.ROOT);
                    if (c.contains("gzip")) { r.body = readAll(new GZIPInputStream(new ByteArrayInputStream(r.body))); r.remove("Content-Encoding"); }
                    else if (c.contains("deflate")) { r.body = readAll(new InflaterInputStream(new ByteArrayInputStream(r.body))); r.remove("Content-Encoding"); }
                }
            }
            return r;
        } catch (ProxyException e) {
            reusable = false; // a failed exchange leaves the socket in an unknown state
            throw e;
        } catch (Exception e) {
            reusable = false;
            throw new ProxyException(classify(e), e);
        } finally {
            if (up != null) activeSockets.remove(up.raw);
            activeSocket.remove();
            returnConn(up, reusable);
            poolPermits.release();
        }
    }

    /** The token endpoint this firmware's own login page reads before it posts the form. */
    private static final String LOGIN_TOKEN_PATH =
            "/function_module/login_module/login_page/logintoken_lua.lua";

    /** Field names and value lengths of a form body. Never the values. */
    private static String fieldSummary(byte[] body) {
        if (body == null || body.length == 0) return "none";
        StringBuilder out = new StringBuilder();
        for (String part : new String(body, StandardCharsets.ISO_8859_1).split("&")) {
            if (part.length() == 0) continue;
            int eq = part.indexOf('=');
            String name = eq > 0 ? part.substring(0, eq) : part;
            int len = eq > 0 ? part.length() - eq - 1 : 0;
            if (out.length() > 0) out.append(' ');
            out.append(name).append('(').append(len).append(')');
        }
        return out.length() == 0 ? "none" : out.toString();
    }

    /** The readable text of a page body: tags, scripts and styles removed, whitespace collapsed, capped. */
    private static String visibleText(byte[] body) {
        if (body == null || body.length == 0) return "(empty)";
        String t = new String(body, StandardCharsets.ISO_8859_1);
        t = t.replaceAll("(?is)<script.*?</script>", " ").replaceAll("(?is)<style.*?</style>", " ");
        t = t.replaceAll("(?s)<!--.*?-->", " ").replaceAll("<[^>]*>", " ");
        t = t.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">");
        t = t.replaceAll("\\s+", " ").trim();
        if (t.length() > 160) t = t.substring(0, 160);
        return t.length() == 0 ? "(no visible text)" : t;
    }

    /** True when a POST body carries both credential fields. */
    private static boolean isLoginForm(byte[] body) {
        if (body == null || body.length == 0) return false;
        String b = new String(body, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        return b.indexOf("frm_username=") >= 0 && b.indexOf("frm_password=") >= 0;
    }

    private static boolean isLoginAttempt(String target) {
        String low = target.toLowerCase(Locale.ROOT);
        return low.indexOf("frm_username=") >= 0 && low.indexOf("frm_password=") >= 0;
    }

    /**
     * The login the way the page's own script does it: read the token, then POST / with the same
     * fields in the body. Used only when the page's own navigation was closed by the modem, which
     * is the one case where the WebView would otherwise get a 502 and an error page.
     */
    private boolean loginTokenSent;
    private String tokenField;

    private Resp loginByPost(String target) throws ProxyException {
        return loginByPost(target, true);
    }

    private Resp loginByPost(String target, boolean retryOnce) throws ProxyException {
        loginTokenSent = false;
        int q = target.indexOf('?');
        String query = q >= 0 ? target.substring(q + 1) : target;
        // Resolve the token FIELD before fetching the token VALUE. tokenFieldName() may have to
        // read the login page, and that read rotates SID; doing it after the token fetch bound
        // the token to the previous session, so correct credentials were refused.
        String field = tokenFieldName();
        String token = null;
        try {
            Page t = readPage(LOGIN_TOKEN_PATH);
            if (t.ok() && t.body != null) token = tokenValue(t.body);
        } catch (Exception ignored) {
            token = null; // no token: still worth trying the POST, some builds do not ask for one
        }
        // Rebuild canonically: credentials first, other non-token fields next, exactly one fresh
        // token last. The page-POST retry used to append a second token after the stale one the
        // page had already sent, and this firmware reads the first.
        StringBuilder b = new StringBuilder();
        String user = null, pass = null;
        List<String> rest = new ArrayList<String>();
        for (String part : query.split("&")) {
            if (part.length() == 0) continue;
            int eq = part.indexOf('=');
            String name = eq > 0 ? part.substring(0, eq) : part;
            String low = name.toLowerCase(Locale.ROOT);
            if (low.contains("token")) continue;
            if (name.equals("Frm_Username")) user = part;
            else if (name.equals("Frm_Password")) pass = part;
            else rest.add(part);
        }
        if (user != null) b.append(user);
        if (pass != null) { if (b.length() > 0) b.append('&'); b.append(pass); }
        // The page's own POST carries the decoy field empty; a POST without it
        // is not the shape this firmware accepts. Add it empty when absent;
        // never fill it, and never rewrite a filled decoy (that refusal is
        // the firmware's own signal and must survive).
        boolean fakeSeen = false;
        for (String part : rest)
            if (part.split("=", 2)[0].equalsIgnoreCase("FakePasPassword"))
                fakeSeen = true;
        if (!fakeSeen) rest.add("FakePasPassword=");
        for (String part : rest) { if (b.length() > 0) b.append('&'); b.append(part); }
        if (token != null && token.length() > 0 && field != null) {
            if (b.length() > 0) b.append('&');
            b.append(field).append('=').append(urlEncode(token));
            loginTokenSent = true;
        }
        byte[] body = b.toString().getBytes(StandardCharsets.ISO_8859_1);
        List<String[]> h = new ArrayList<String[]>();
        h.add(new String[] { "User-Agent", userAgent });
        h.add(new String[] { "Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8" });
        h.add(new String[] { "Accept-Language", "ar,en-US;q=0.8,en;q=0.7" });
        h.add(new String[] { "Referer", "https://" + host + "/" });
        h.add(new String[] { "Content-Type", "application/x-www-form-urlencoded" });
        // Field names only, and the cookies the token response set: if the firmware binds the token to
        // the session, a POST on a fresh jar is refused and the log has to show which of the two it was.
        StringBuilder fields = new StringBuilder("Frm_Username,Frm_Password");
        if (loginTokenSent) fields.append(',').append(tokenField == null ? "?" : tokenField);
        AppLog.i("login", "login POST fields: " + fields + " (names only), token field "
                + (loginTokenSent ? "filled" : "missing") + ", cookies carried: " + keys(sessionCookies));
        AppLog.i("login", "login POST body: " + fieldSummary(body) + " (name and length, never the value)");
        Resp r = fetchFollowing("POST", "/", h, body, false);
        loginPostsSeen.incrementAndGet(); // counted only once it reached the router
        if (looksLikeLoginPage(r)) {
            AppLog.w("login", "the modem answered the login POST with the login page again (" + r.body.length
                    + "B); page text: " + visibleText(r.body));
            if (retryOnce) {
                // A refusal is where this firmware hands out the session the next token must be
                // read under. One bounded retry with a fresh token in that session; never a loop.
                AppLog.w("login", "retrying once with a fresh token in the refusal session");
                Resp r2 = loginByPost(target, false);
                if (!looksLikeLoginPage(r2)) return r2;
            }
        }
        return r;
    }

    /**
     * The name of the hidden field the login page puts the token in. Read out of the page the modem
     * served, never guessed: if the page does not name one, no token is sent at all.
     */
    private String tokenFieldName() {
        String html = null;
        Cached mem = pageGet("/");
        if (mem != null && mem.body != null) html = new String(mem.body, StandardCharsets.ISO_8859_1);
        if (html == null) {
            DiskCache d = disk;
            if (d != null) {
                DiskCache.Entry e = d.get("p:/");
                if (e != null && e.body != null) html = new String(e.body, StandardCharsets.ISO_8859_1);
            }
        }
        if (html != null) {
            String name = parseTokenField(html);
            if (name != null) { tokenField = name; return name; }
        }
        // He cleared the cache by hand once and the POST then went out with no token at all: the name
        // is remembered for the session, and if it was never learned the login page is read once.
        if (tokenField != null) return tokenField;
        Page lp = readPage("/");
        if (lp.ok() && lp.body != null) {
            String name = parseTokenField(lp.body);
            if (name != null) tokenField = name;
        }
        return tokenField;
    }

    /**
     * The token value out of what the endpoint served. The named assignment first, because the first
     * and last quote in the body are not the token when the response carries any markup at all.
     */
    private static String tokenValue(String body) {
        if (body == null) return null;
        String v = null;
        // 1) the page's own shape: logintoken = "..."
        Matcher m = Pattern.compile("(?i)(?:login)?token\\s*=\\s*[\"']([^\"']{1,512})[\"']").matcher(body);
        if (m.find()) v = m.group(1);
        // 2) this firmware's shape: <ajax_response_xml_root>69599146</ajax_response_xml_root>
        if (v == null) {
            Matcher x = Pattern.compile(">([^<>]{1,128})<").matcher(body);
            while (x.find()) {
                String t = x.group(1).trim();
                if (t.length() > 0 && !t.matches("(?i).*\\b(xml|html|body|head|meta|div|span)\\b.*")) { v = t; break; }
            }
        }
        // 3) last resort: the text between the first and last quote
        if (v == null) {
            int a = body.indexOf('"'), b = body.lastIndexOf('"');
            v = a >= 0 && b > a ? body.substring(a + 1, b) : body.trim();
        }
        v = v.trim();
        if (v.length() == 0 || v.length() > 512) return null;
        AppLog.i("login", "the token endpoint gave " + v.length() + " characters");
        return v;
    }

    /** The name of the token input in a login page, or null when the page names none. */
    private static String parseTokenField(String html) {
        if (html == null || html.toLowerCase(Locale.ROOT).indexOf("logintoken_lua.lua") < 0) return null;
        Matcher m = Pattern.compile("(?:id|name)\\s*=\\s*[\"']([A-Za-z0-9_]*(?i:token)[A-Za-z0-9_]*)[\"']")
                .matcher(html);
        return m.find() ? m.group(1) : null;
    }

    /** True when the body is the modem's login form rather than the page behind it. */
    private static boolean looksLikeLoginPage(Resp r) {
        return r != null && r.status == 200 && isLoginDocument(r.body);
    }

    /** The first 200 characters of a body, whitespace collapsed. Secrets are scrubbed on the way to the log. */
    private static String snippet(byte[] body) {
        if (body == null || body.length == 0) return "(empty)";
        String t = new String(body, StandardCharsets.ISO_8859_1).replaceAll("\\s+", " ").trim();
        return t.length() > 200 ? t.substring(0, 200) : t;
    }

    private static String keys(Map<String, String> m) {
        if (m == null || m.isEmpty()) return "none";
        StringBuilder b = new StringBuilder();
        for (String k : m.keySet()) { if (b.length() > 0) b.append(','); b.append(k); }
        return b.toString();
    }

    private static String urlEncode(String v) {
        try {
            return java.net.URLEncoder.encode(v, "UTF-8");
        } catch (Exception e) {
            return v;
        }
    }

    private static boolean hasCookieHeader(List<String[]> hs) {
        if (hs == null) return false;
        for (String[] h : hs) {
            if (h[0] != null && h[0].equalsIgnoreCase("cookie")) return true;
        }
        return false;
    }

    /** The same headers without any Cookie, for the one retry that follows a closed connection. */
    private static List<String[]> withoutCookies(List<String[]> hs) {
        List<String[]> out = new ArrayList<String[]>();
        if (hs == null) return out;
        for (String[] h : hs) {
            if (h[0] == null || !h[0].equalsIgnoreCase("cookie")) out.add(h);
        }
        return out;
    }

    private Conn borrowConn(boolean tls, int port, String identity) {
        if (reuseDisabled) return null;
        synchronized (idleConns) {
            while (!idleConns.isEmpty()) {
                Conn c = idleConns.pollFirst();
                if (!c.matches(tls, port, identity)) {
                    AppLog.w("pool", "discarded idle socket: connection identity changed");
                    c.close();
                    continue;
                }
                if (c.reusableNow()) {
                    synchronized (this) { reuseCount++; }
                    AppLog.i("pool", "reuse idle socket (" + (idleConns.size() + 1) + " idle)");
                    return c;
                }
                AppLog.w("pool", "discarded idle socket: the modem closed it");
                c.close(); // the modem dropped it while it sat idle
            }
            return null;
        }
    }

    private void returnConn(Conn c, boolean reusable) {
        if (c == null) return;
        if (reuseDisabled) { c.close(); return; }
        if (reusable) {
            synchronized (idleConns) {
                if (idleConns.size() < POOL_SIZE) { idleConns.addLast(c); return; }
            }
        }
        c.close();
    }

    /** The exception, short, for a log line that explains itself. */
    private static String reasonOf(Throwable e) {
        Throwable c = e;
        while (c.getCause() != null && c.getCause() != c) c = c.getCause();
        String m = c.getMessage();
        return c.getClass().getSimpleName() + (m == null ? "" : ": " + m);
    }

    /** How many upstream connections may be open at once: one, by the modem's own rules. */
    public int poolLimit() { return POOL_SIZE; }

    /** Drops idle upstream sockets: after a reconnect, or when the modem changed its mind. */
    private void clearPool() {
        synchronized (idleConns) {
            while (!idleConns.isEmpty()) idleConns.pollFirst().close();
        }
    }

    // ---------------------------------------------------------------- response rewriting

    // ---------------------------------------------------------------- static asset cache + measurements

    private static final class Cached {
        String statusLine;
        int status;
        List<String[]> headers;
        byte[] body;
        long expires;
        boolean disk;
    }

    /** A request target with any absolute origin stripped: path and query kept. */
    static String targetPath(String target) {
        String t = target;
        int s = t.indexOf("://");
        if (s >= 0) {
            int slash = t.indexOf('/', s + 3);
            t = slash >= 0 ? t.substring(slash) : "/";
        }
        return t.length() == 0 ? "/" : t;
    }

    /** The modem path for a request target, with any absolute origin and query string stripped. */
    static String pathOf(String target) {
        String t = target;
        int s = t.indexOf("://");
        if (s >= 0) {
            int slash = t.indexOf('/', s + 3);
            t = slash >= 0 ? t.substring(slash) : "/";
        }
        int q = t.indexOf('?');
        if (q >= 0) t = t.substring(0, q);
        int h = t.indexOf('#');
        if (h >= 0) t = t.substring(0, h);
        return t.length() == 0 ? "/" : t;
    }

    private static boolean isStatic(String path) {
        String p = pathOf(path).toLowerCase(Locale.ROOT);
        for (String e : CACHE_EXT) if (p.endsWith(e)) return true;
        return false;
    }

    /** Memory first, then the copy on disk. A disk hit is one handshake the modem does not see. */
    private Cached cacheLookup(String key) {
        Cached c = cacheGet(key);
        if (c != null) return c;
        DiskCache d = disk;
        if (d == null) return null;
        DiskCache.Entry e = d.get("a:" + key);
        if (e == null) return null;
        Cached k = new Cached();
        k.statusLine = e.statusLine;
        k.status = e.status;
        k.headers = e.headers;
        k.body = e.body;
        k.expires = Long.MAX_VALUE;
        k.disk = true;
        synchronized (this) { diskHitCount++; }
        rememberInMemory(key, k);
        return k;
    }

    /** Keeps the memory copy in step with what was just read from disk, inside the memory caps. */
    private void rememberInMemory(String key, Cached c) {
        synchronized (cache) {
            Cached old = cache.remove(key);
            if (old != null) cacheBytes -= old.body.length;
            cache.put(key, c);
            cacheBytes += c.body.length;
            while ((cache.size() > CACHE_MAX_ENTRIES || cacheBytes > CACHE_MAX_BYTES) && !cache.isEmpty()) {
                java.util.Iterator<String> it = cache.keySet().iterator();
                if (!it.hasNext()) break;
                Cached gone = cache.remove(it.next());
                if (gone != null) cacheBytes -= gone.body.length;
            }
        }
    }

    static List<String[]> sanitizeHeaders(List<String[]> headers) {
        List<String[]> out = new ArrayList<String[]>();
        if (headers == null) return out;
        for (String[] h : headers) {
            if (h[0] == null) continue;
            String n = h[0].toLowerCase(Locale.ROOT);
            if (n.equals("set-cookie") || n.equals("cookie") || n.equals("authorization")
                    || n.equals("proxy-authorization")) continue;
            out.add(h);
        }
        return out;
    }

    private void diskPut(String key, Resp r) {
        DiskCache d = disk;
        if (d == null || r.body == null) return;
        d.put(key, r.statusLine, r.status, sanitizeHeaders(r.headers), r.body);
    }

    /**
     * A page that was already fetched in an earlier run: the WebView gets it at once, and one
     * background fetch brings it up to date. Pages are the only thing ever refreshed behind a
     * request; an image, a stylesheet or a script is served from disk and left alone.
     */
    private Cached pageDiskGet(final String path) {
        DiskCache d = disk;
        if (d == null) return null;
        DiskCache.Entry e = d.get("p:" + path);
        if (e == null) return null;
        Cached c = new Cached();
        c.statusLine = e.statusLine;
        c.status = e.status;
        c.headers = e.headers;
        c.body = e.body;
        c.expires = Long.MAX_VALUE;
        c.disk = true;
        synchronized (this) { diskHitCount++; }
        AppLog.i("cache", "page from disk " + path + " " + e.body.length + "B, refreshing in the background");
        if (refreshing.add(path)) {
            Thread t = new Thread(new Runnable() {
                public void run() {
                    try {
                        refreshPageNow(path);
                    } finally {
                        refreshing.remove(path);
                    }
                }
            }, "page-refresh");
            t.setDaemon(true);
            t.start();
        }
        return c;
    }

    /**
     * Fetches a page again and replaces what the cache holds. A refresh that only logs the new size
     * is a lie: the next request went on reading the old body. A page behind the login is dropped
     * instead of stored.
     */
    private void refreshPageNow(String path) {
        try {
            // The REQUEST carries no cookies on purpose: with them the modem answers with the page
            // behind the login, and this firmware's page behind the login carries a password field, so
            // every check downstream would take it for the login page and keep it. A sessionless read
            // can only ever be the login page: that is what a browser that has never logged in gets.
            //
            // The RESPONSE's cookies are the opposite and are kept. His 3.9 log shows the login page
            // handing out _TESTCOOKIESUPPORT and SID, and the page's own submit is refused until the
            // request carries them. Keeping them here is what makes the click's first submit the one
            // that goes through, and it costs nothing: this read was already happening.
            Page p = readPage(path, false);
            if (!p.ok()) {
                AppLog.w("cache", "page refresh failed " + path + ": " + p.why);
                return;
            }
            byte[] b = p.body.getBytes(StandardCharsets.ISO_8859_1);
            if (!isLoginDocument(b)) {
                forgetPage(path);
                AppLog.i("cache", "page refreshed " + path + " " + b.length + "B, not the login page: dropped");
                return;
            }
            if (p.cookies != null && !p.cookies.isEmpty()) {
                sessionCookies.putAll(p.cookies);
                AppLog.i("jar", "the login page handed this session " + keys(p.cookies)
                        + ": the click's first submit carries it");
            }
            DiskCache d = disk;
            if (d != null) {
                java.util.List<String[]> h = new ArrayList<String[]>();
                h.add(new String[] { "Content-Type", "text/html; charset=utf-8" });
                h.add(new String[] { "Content-Length", String.valueOf(b.length) });
                d.put("p:" + path, "HTTP/1.1 200 OK", 200, h, b);
            }
            synchronized (pageCache) { pageCache.remove(path); }
            AppLog.i("cache", "page refreshed " + path + " " + b.length + "B, cache replaced");
        } catch (Throwable t) {
            AppLog.w("cache", "page refresh threw " + path + ": " + t);
        }
    }

    /** Drops a cached document, in memory and on disk. */
    private void forgetPage(String path) {
        synchronized (pageCache) { pageCache.remove(path); }
        DiskCache d = disk;
        if (d != null && d.remove("p:" + path)) {
            AppLog.i("cache", "dropped the cached page " + path + ": it belongs to a session, not to the next one");
        }
    }

    /** True when a body is the modem's login form: the only document worth keeping. */
    static boolean isLoginDocument(byte[] body) {
        if (body == null || body.length == 0) return false;
        String b = new String(body, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        boolean password = b.indexOf("type=\"password\"") >= 0 || b.indexOf("type=password") >= 0
                || b.indexOf("frm_password") >= 0;
        // A password field alone is not the login page: pages behind the login carry one too,
        // and this firmware's dashboard even carries a relogin form. The real login form is
        // the one with username, password and the login-token machinery together.
        return password && b.indexOf("frm_username") >= 0
                && (b.indexOf("frm_logintoken") >= 0 || b.indexOf("logintoken_lua.lua") >= 0);
    }

    private Cached cacheGet(String key) {
        synchronized (cache) {
            Cached c = cache.get(key);
            if (c == null) return null;
            if (c.expires < System.currentTimeMillis()) { cache.remove(key); return null; }
            return c;
        }
    }

    private void cachePut(String key, Resp r) {
        String cc = r.header("Cache-Control");
        if (cc != null) {
            String low = cc.toLowerCase(Locale.ROOT);
            if (low.contains("no-store") || low.contains("no-cache") || low.contains("private")) return;
        }
        long ttl = CACHE_TTL_MS;
        if (cc != null) {
            int i = cc.toLowerCase(Locale.ROOT).indexOf("max-age=");
            if (i >= 0) {
                int j = i + 8, k = j;
                while (k < cc.length() && Character.isDigit(cc.charAt(k))) k++;
                try { ttl = Math.min(CACHE_TTL_MS, Long.parseLong(cc.substring(j, k)) * 1000L); } catch (Exception ignored) { }
            }
        }
        if (r.body.length > CACHE_MAX_ITEM) return;
        Cached c = new Cached();
        c.statusLine = r.statusLine;
        c.status = r.status;
        c.headers = sanitizeHeaders(r.headers);
        c.body = r.body;
        c.expires = System.currentTimeMillis() + ttl;
        synchronized (cache) {
            Cached old = cache.remove(key);
            if (old != null) cacheBytes -= old.body.length;
            while ((cache.size() >= CACHE_MAX_ENTRIES || cacheBytes + r.body.length > CACHE_MAX_BYTES)
                    && !cache.isEmpty()) {
                java.util.Iterator<String> it = cache.keySet().iterator();
                if (!it.hasNext()) break;
                String k = it.next();
                Cached gone = cache.remove(k);
                if (gone != null) cacheBytes -= gone.body.length;
            }
            cache.put(key, c);
            cacheBytes += r.body.length;
        }
    }

    private Resp fromCache(Cached c) {
        Resp r = new Resp();
        r.statusLine = c.statusLine;
        r.status = c.status;
        r.body = c.body;
        r.headers = new ArrayList<String[]>();
        for (String[] h : c.headers) {
            if (h[0].equalsIgnoreCase("Connection") || h[0].equalsIgnoreCase("Keep-Alive")
                    || h[0].equalsIgnoreCase("Transfer-Encoding")) continue;
            // A stored page must not hand the WebView a cookie the modem set minutes or days ago.
            if (h[0].equalsIgnoreCase("Set-Cookie") || h[0].equalsIgnoreCase("Cookie")
                    || h[0].equalsIgnoreCase("Authorization")) continue;
            r.headers.add(h);
        }
        r.headers.add(new String[] { "Content-Length", String.valueOf(c.body.length) });
        return r;
    }

    /** Starts a new page-load window: handshakes and first-byte time are counted from here. */
    public void beginPage() {
        synchronized (this) {
            pageStartMs = System.currentTimeMillis();
            ttfbPending = true;
            pageHandshakes = 0;
            pageWindowOpen = true;
        }
    }

    /** The modem pages this session opened, for the read-only audit. */
    public List<String> visitedPages() {
        synchronized (visitedPages) { return new ArrayList<String>(visitedPages); }
    }

    private void recordSlow(String what, long ms) {
        synchronized (slowest) {
            slowest.add(new Object[] { what, Long.valueOf(ms) });
            java.util.Collections.sort(slowest, new java.util.Comparator<Object[]>() {
                public int compare(Object[] a, Object[] b) {
                    return ((Long) b[1]).compareTo((Long) a[1]);
                }
            });
            while (slowest.size() > 5) slowest.remove(slowest.size() - 1);
        }
    }

    private Cached pageGet(String key) {
        synchronized (pageCache) {
            Cached c = pageCache.get(key);
            if (c == null) return null;
            if (c.expires < System.currentTimeMillis()) { pageCache.remove(key); return null; }
            return c;
        }
    }

    /**
     * Fetches the dashboard before the WebView asks for it, in the background, and holds it briefly.
     * The modem takes tens of seconds to generate that page; this does not make it faster, it makes
     * sure nobody is looking at a spinner while it happens.
     */
    public void prefetchDashboard(final String why, final String path) {
        if (prefetchOff) return;
        if (path == null) {
            AppLog.i("prefetch", "skipped (" + why + "): the modem did not name a page to fetch");
            return;
        }
        if (poolPermits.availablePermits() < POOL_SIZE) {
            // Something is already talking to the modem. With one connection, queueing behind it
            // would only delay the page the user is waiting for.
            AppLog.i("prefetch", "skipped (" + why + "): a request is in flight");
            return;
        }
        Thread t = new Thread(new Runnable() {
            public void run() {
                // One settle, one retry. The path now comes from the modem's own redirect, so a
                // failure here means the modem refused the page, not that we asked for the wrong one.
                Page p = null;
                for (int attempt = 0; attempt < 2; attempt++) {
                    try {
                        Thread.sleep(attempt == 0 ? PREFETCH_SETTLE_MS : PREFETCH_RETRY_MS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    p = readPage(path);
                    if (p.ok()) break;
                    AppLog.w("prefetch", path + " not prefetched (" + p.why + ")"
                            + (attempt == 0 ? ", one retry after the page settles" : ""));
                }
                if (p == null || !p.ok()) {
                    prefetchOff = true;
                    AppLog.w("prefetch", path + " not prefetched twice"
                            + "; prefetch switched off for this session, the cache carries it");
                    return;
                }
                byte[] pb = p.body.getBytes(StandardCharsets.ISO_8859_1);
                if (!isLoginDocument(pb)) {
                    // Prefetched, then thrown away: a dashboard is only good for the session that
                    // fetched it, and the next one must never be served it.
                    AppLog.i("prefetch", path + " ready (" + pb.length + "B) " + why
                            + ", not cached: it belongs to this session");
                    return;
                }
                Cached c = new Cached();
                c.statusLine = "HTTP/1.1 200 OK";
                c.status = 200;
                c.headers = new ArrayList<String[]>();
                c.headers.add(new String[] { "Content-Type", "text/html; charset=utf-8" });
                c.body = p.body.getBytes(StandardCharsets.ISO_8859_1);
                c.expires = System.currentTimeMillis() + PAGE_TTL_MS;
                synchronized (pageCache) { pageCache.put(path, c); }
                diskPut("p:" + path, pageResp(c));
                AppLog.i("prefetch", path + " ready (" + c.body.length + "B) " + why);
            }
        });
        t.setDaemon(true);
        t.start();
    }

    /**
     * Writes the static files the login page needs, straight out of the disk cache, as one text
     * pack: the headers each file was served with and its bytes in hex, and nothing else. HTML,
     * .lua and .gch are never included, so no response that carries a session token can end up in
     * the file. This is the input the next build ships inside the APK.
     */
    public String exportStaticPages(java.io.File out) throws IOException {
        DiskCache d = disk;
        if (d == null) return null;
        java.util.List<DiskCache.Entry> keep = new ArrayList<DiskCache.Entry>();
        for (DiskCache.Entry e : d.all()) {
            if (e.key == null || !e.key.startsWith("a:") || e.body == null) continue;
            if (!isStaticAsset(e.key.substring(2))) continue;
            keep.add(e);
        }
        java.util.Collections.sort(keep, new java.util.Comparator<DiskCache.Entry>() {
            public int compare(DiskCache.Entry a, DiskCache.Entry b) { return a.key.compareTo(b.key); }
        });
        if (keep.isEmpty()) return null;
        java.io.PrintWriter w = new java.io.PrintWriter(new java.io.OutputStreamWriter(
                new java.io.FileOutputStream(out), "UTF-8"));
        try {
            w.println("#MPK1 page files");
            w.println("#built " + TimeText.dateTimeSeconds(System.currentTimeMillis()));
            w.println("#count " + keep.size());
            for (DiskCache.Entry e : keep) {
                w.println("==== path " + e.key.substring(2));
                w.println("status " + (e.statusLine == null || e.statusLine.length() == 0
                        ? "HTTP/1.1 200 OK" : e.statusLine));
                for (String[] h : e.headers) {
                    if (h[0] == null || h[0].length() == 0) continue;
                    if (h[0].equalsIgnoreCase("set-cookie")) continue;
                    if (h[0].equalsIgnoreCase("content-encoding")) continue; // bodies are stored decoded
                    w.println("header " + h[0] + ": " + (h[1] == null ? "" : h[1]));
                }
                w.println("body");
                w.println(hex(e.body));
            }
            w.println("#end");
        } finally {
            w.close();
        }
        return keep.size() + " files, " + out.length() + " bytes";
    }

    // ---------------------------------------------------------------- the page pack

    /** Where the pack records what it seeded: the id on the first line, then one path per line. */
    private static final String PACK_META = "m:pack";

    private static String headerOf(java.util.List<String[]> headers, String name) {
        if (headers == null) return null;
        for (String[] h : headers) if (h[0] != null && h[0].equalsIgnoreCase(name)) return h[1];
        return null;
    }

    /** Seeds the disk cache from a page pack. Returns a summary for the log, or null when it seeded nothing. */
    public String seedPack(java.util.List<PagePack.Entry> entries, String packId) {
        DiskCache d = disk;
        if (d == null || entries == null || entries.isEmpty()) return null;
        int files = 0, already = 0;
        long bytes = 0;
        StringBuilder paths = new StringBuilder();
        for (PagePack.Entry e : entries) {
            // A pack never carries the page or the token file, only the static files it can cache.
            if (!isStaticAsset(e.path)) continue;
            if (paths.length() > 0) paths.append('\n');
            paths.append(e.path);
            // Never over a file the app already fetched from the modem: the modem's copy wins. The
            // pack is still recorded, so the sheet can say what it covers instead of "no pack".
            if (d.get("a:" + e.path) != null) { already++; continue; }
            d.put("a:" + e.path, e.statusLine, e.status, e.headers, e.body);
            files++;
            bytes += e.body.length;
        }
        if (paths.length() == 0) return null; // a pack with no static file in it at all
        byte[] meta = (packId + "\n" + files + " " + (files + already) + "\n" + paths)
                .getBytes(StandardCharsets.ISO_8859_1);
        d.put(PACK_META, "HTTP/1.1 200 OK", 200, new ArrayList<String[]>(), meta);
        return files + " of " + (files + already) + " files, " + bytes + " bytes, pack " + packId;
    }

    /** The id of the pack that seeded this cache, or null when no pack has. */
    public String packId() {
        DiskCache d = disk;
        if (d == null) return null;
        DiskCache.Entry m = d.get(PACK_META);
        if (m == null || m.body == null) return null;
        String all = new String(m.body, StandardCharsets.ISO_8859_1);
        int nl = all.indexOf('\n');
        return nl < 0 ? all.trim() : all.substring(0, nl).trim();
    }

    /** The last pack check: {current, replaced, dropped, failed}, or null when none has run. */
    public int[] lastPack;

    /** {seeded, covered} as recorded when the pack landed, or null. */
    public int[] packCounts() {
        DiskCache d = disk;
        if (d == null) return null;
        DiskCache.Entry m = d.get(PACK_META);
        if (m == null || m.body == null) return null;
        String[] lines = new String(m.body, StandardCharsets.ISO_8859_1).split("\n");
        if (lines.length < 2) return null;
        String[] n = lines[1].trim().split(" ");
        try {
            return new int[] { Integer.parseInt(n[0]), Integer.parseInt(n[1]) };
        } catch (Exception e) {
            return null;
        }
    }

    /** How long ago the pack seeded this cache, or -1 when no pack has. */
    public long packAgeMs() {
        DiskCache d = disk;
        if (d == null) return -1;
        DiskCache.Entry m = d.get(PACK_META);
        if (m == null) return -1;
        return System.currentTimeMillis() - m.storedAt;
    }

    /** The paths the pack seeded, or null when none has. */
    public java.util.List<String> packPaths() {
        DiskCache d = disk;
        if (d == null) return null;
        DiskCache.Entry m = d.get(PACK_META);
        if (m == null || m.body == null) return null;
        String[] lines = new String(m.body, StandardCharsets.ISO_8859_1).split("\n");
        java.util.List<String> out = new ArrayList<String>();
        for (int i = 1; i < lines.length; i++) if (lines[i].startsWith("/")) out.add(lines[i].trim());
        return out.isEmpty() ? null : out;
    }

    /**
     * Checks every file the pack seeded against the modem, with the validator the modem itself sent.
     * A 304 keeps the packed copy; a 200 replaces it. That is what stops a stale pack from pinning
     * an old page: the first start after a firmware change replaces every file that changed, and the
     * log names each one with its old and new size.
     */
    public String revalidatePack() {
        java.util.List<String> paths = packPaths();
        if (paths == null) return null;
        // This firmware sends the same ETag string on every file ("4b34b59d..."), so the tag says
        // nothing about which file changed: a conditional request for a file that did change would
        // come back 304 and the pack would keep its old bytes. A validator is only used when every
        // path carries its own; otherwise the bytes are compared.
        java.util.Set<String> tags = new java.util.HashSet<String>();
        boolean ownValidators = true;
        for (String path : paths) {
            DiskCache d0 = disk;
            DiskCache.Entry e0 = d0 == null ? null : d0.get("a:" + path);
            String tag = e0 == null ? null : headerOf(e0.headers, "etag");
            if (tag == null || tag.length() == 0) continue;
            if (!tags.add(tag)) { ownValidators = false; break; }
        }
        if (!ownValidators) AppLog.i("pack", "the modem's ETag is the same on every file, so the check "
                + "compares the bytes instead of trusting it");
        int current = 0, replaced = 0, dropped = 0, failed = 0;
        for (String path : paths) {
            DiskCache d = disk;
            DiskCache.Entry cached = d == null ? null : d.get("a:" + path);
            if (cached == null) continue;
            java.util.List<String[]> h = new ArrayList<String[]>();
            h.add(new String[] { "User-Agent", userAgent });
            h.add(new String[] { "Accept", "*/*" });
            h.add(new String[] { "Referer", "https://" + host + "/" });
            String etag = null, lastMod = null;
            for (String[] hh : cached.headers) {
                if (hh[0].equalsIgnoreCase("etag")) etag = hh[1];
                if (hh[0].equalsIgnoreCase("last-modified")) lastMod = hh[1];
            }
            if (ownValidators && etag != null) h.add(new String[] { "If-None-Match", etag });
            if (ownValidators && lastMod != null) h.add(new String[] { "If-Modified-Since", lastMod });
            try {
                // Through the serial pool, so the check queues behind the page instead of opening a
                // second connection the modem would refuse.
                Resp r = fetchFollowing("GET", path, h, new byte[0], true);
                if (r.status == 304) { current++; continue; }
                if (r.status == 200 && r.body != null && r.body.length > 0) {
                    if (java.util.Arrays.equals(r.body, cached.body)) { current++; continue; }
                    diskPut("a:" + path, r);
                    replaced++;
                    AppLog.w("pack", "replaced " + path + ": " + cached.body.length + "B -> " + r.body.length + "B");
                } else if (r.status == 404 || r.status == 410) {
                    if (d != null && d.remove("a:" + path)) {
                        dropped++;
                        AppLog.w("pack", "dropped " + path + ": the modem no longer serves it");
                    } else failed++;
                } else failed++;
            } catch (Exception e) {
                failed++;
                AppLog.w("pack", "could not check " + path + ": " + e.getClass().getSimpleName());
            }
        }
        lastPack = new int[] { current, replaced, dropped, failed };
        String summary = "pack revalidated: " + current + " current, " + replaced + " replaced, "
                + dropped + " dropped, " + failed + " failed";
        AppLog.i("pack", summary);
        return summary;
    }

    /** Hex, not base64: java.util.Base64 needs API 26 and this app runs from 24. */
    private static String hex(byte[] b) {
        char[] digits = "0123456789abcdef".toCharArray();
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(digits[(x >> 4) & 0xf]).append(digits[x & 0xf]);
        }
        return sb.toString();
    }

    /** The same extensions the asset cache trusts, so the export and the cache agree on "static". */
    private static boolean isStaticAsset(String path) {
        String low = path.toLowerCase(Locale.ROOT);
        int q = low.indexOf('?');
        if (q >= 0) low = low.substring(0, q);
        for (String ext : CACHE_EXT) {
            if (low.endsWith(ext)) return true;
        }
        return false;
    }

    private static Resp pageResp(Cached c) {
        Resp r = new Resp();
        r.statusLine = c.statusLine;
        r.status = c.status;
        r.headers = c.headers;
        r.body = c.body;
        return r;
    }

    /** Raw counters: {handshakes, requests, cache hits, handshakes for the last page load, first byte ms, disk hits}. */
    public int[] perfCounters() {
        synchronized (this) {
            return new int[] { handshakeCount, requestCount, cacheHitCount, pageHandshakes, (int) ttfbFirstMs,
                    diskHitCount };
        }
    }

    /** The performance section. In memory only; nothing is written or logged. */
    public String perfReport() {
        int hs, req, hits, ph, cacheSize;
        long ttfb;
        synchronized (this) { hs = handshakeCount; req = requestCount; hits = cacheHitCount; ph = pageHandshakes; ttfb = ttfbFirstMs; }
        synchronized (cache) { cacheSize = cache.size(); }
        StringBuilder b = new StringBuilder();
        b.append("== الأداء ==\n");
        b.append("أول بايت لآخر صفحة: ").append(ttfb < 0 ? "—" : Bidi.ltr(ttfb + " ms")).append('\n');
        b.append("مصافحات TLS لآخر تحميل صفحة: ").append(ph).append('\n');
        b.append("طلبات من الكاش: ").append(hits).append(" من ").append(req).append('\n');
        b.append("مصافحات TLS في الجلسة: ").append(hs).append('\n');
        b.append("عناصر في الكاش: ").append(cacheSize).append('\n');
        int dh;
        synchronized (this) { dh = diskHitCount; }
        DiskCache d = disk;
        b.append("طلبات اتجابت من الكاش على القرص: ").append(dh).append('\n');
        b.append("مصافحات اتوفّرت من القرص: ").append(dh).append('\n');
        b.append("الكاش على القرص: ").append(d == null ? "مقفول" : d.describe()).append('\n');
        b.append("الكاش على القرص بيفضل بعد ما التطبيق يقفل، فالصور والملفات اللي اتحملت في جلسة "
                + "بتتخدم من القرص في الجلسة اللي بعدها من غير مصافحة جديدة.\n");
        b.append("المودم بيمسك اتصال واحد بس في المرة: أي اتصال تاني بيتقفل عليه، فالتطبيق بيمشي "
                + "طلب ورا طلب على نفس الاتصال من غير أي توازي. اللي بيفرق فعلاً إننا منطلبش مصافحة "
                + "أصلاً، وده شغل الكاش على القرص.\n");
        if (!PlatformTlsConnector.supportsTlsV1())
            b.append("أندرويد 16 شال TLSv1 من الستاك بتاع النظام، فالعميل الخام (RAW) هو المسار الدائم "
                    + "مش بديل، ومفيش مصافحة أسرع بندور عليها. المكسب كله جاي من الكاش على القرص.\n");
        int closed, reused, http10;
        synchronized (this) { closed = closedCount; reused = reuseCount; http10 = http10Count; }
        if (http10NoKeepAlive || reuseDisabled)
            b.append("المودم بيقفل الاتصال بعد كل رد (HTTP/1.0 بدون keep-alive)، فكل طلب بيدفع مصافحة جديدة\n");
        else if (reused > 0)
            b.append("الاتصال بيفضل مفتوح بين الطلبات: ").append(reused).append(" إعادة استخدام\n");
        b.append("ردود HTTP/1.0: ").append(http10).append(" / قفلت الاتصال: ").append(closed)
                .append(" / أعادت الاستخدام: ").append(reused).append('\n');
        b.append("أبطأ خمسة طلبات:\n");
        synchronized (slowest) {
            if (slowest.isEmpty()) b.append("  —\n");
            for (Object[] o : slowest) b.append("  ").append(o[0]).append("  ").append(Bidi.ltr(o[1] + " ms")).append('\n');
        }
        return b.toString();
    }

    /**
     * The firmware page carries no viewport meta, so WebView falls back to a 980 CSS px layout and
     * shrinks the whole page to fit the phone: small text, small controls, and a dead band under a
     * page that never uses the screen. This puts the device's own width at the top of the document
     * and caps the two things that force a sideways scroll, so the page lays out at the phone's
     * width at scale 1. Nothing else is touched: no colour, no content, no other style.
     */
    private static final String FIT =
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            + "<style>html{-webkit-text-size-adjust:100%}table{max-width:100%}"
            + "img{max-width:100%;height:auto}</style>";

    private static int atIgnoreCase(String s, String what) {
        for (int i = 0, n = s.length() - what.length(); i <= n; i++) {
            if (s.regionMatches(true, i, what, 0, what.length())) return i;
        }
        return -1;
    }

    static String fit(String s) {
        int at = atIgnoreCase(s, "<head");
        int close = at < 0 ? -1 : s.indexOf('>', at);
        if (close < 0) {
            at = atIgnoreCase(s, "<html");
            close = at < 0 ? -1 : s.indexOf('>', at);
        }
        if (close >= 0) return s.substring(0, close + 1) + FIT + s.substring(close + 1);
        return FIT + s;
    }

    /** True when a body is an HTML document rather than a fragment or a small script. */
    private static boolean looksLikeDocument(String s) {
        String t = s.toLowerCase(Locale.ROOT);
        return t.indexOf("<html") >= 0 || t.indexOf("<head") >= 0 || t.indexOf("<body") >= 0
                || t.indexOf("<!doctype") >= 0;
    }

    private void rewriteAndSend(Resp r, OutputStream out, String loopOrigin) throws IOException {
        String ct = String.valueOf(r.header("Content-Type")).toLowerCase(Locale.ROOT);
        boolean text = ct.contains("text/html") || ct.contains("javascript");
        byte[] body = r.body;
        if (text && body.length > 0) {
            String s = new String(body, StandardCharsets.ISO_8859_1); // byte-preserving
            s = absUrl.matcher(s).replaceAll(Matcher.quoteReplacement(loopOrigin));
            // Only a real document gets the meta. The token file is text/html on this firmware and has
            // no <head>; injecting there put a <meta> in front of the token and the page's own script
            // then read the meta's quotes instead of the token.
            if (ct.contains("text/html") && looksLikeDocument(s)) {
                // Login form must never submit GET (credentials in URL, modem resets it).
                if (isLoginDocument(body))
                    s = s.replaceAll("(?i)(<form[^>]*\\bmethod\\s*=\\s*[\"']?)get\\b", "$1post");
                s = fit(s);
            }
            body = s.getBytes(StandardCharsets.ISO_8859_1);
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

    private String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream hb = new ByteArrayOutputStream();
        int state = 0, b;
        while (state < 4) {
            checkDeadline();
            b = in.read();
            if (b < 0) return null;
            hb.write(b);
            if (hb.size() > MAX_HEADER) return null;
            if ((b == '\r' && (state == 0 || state == 2)) || (b == '\n' && (state == 1 || state == 3))) state++;
            else state = (b == '\r') ? 1 : 0;
        }
        return new String(hb.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private byte[] readN(InputStream in, int n) throws IOException {
        if (n < 0 || n > MAX_BODY) throw new IOException("bad length");
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            checkDeadline();
            int k = in.read(b, off, n - off);
            if (k < 0) throw new IOException("short body");
            off += k;
        }
        return b;
    }

    private byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while (true) {
            checkDeadline();
            n = in.read(buf);
            if (n <= 0) break;
            o.write(buf, 0, n);
            if (o.size() > MAX_BODY) throw new IOException("too large");
        }
        return o.toByteArray();
    }

    private String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while (true) {
            checkDeadline();
            b = in.read();
            if (b < 0) break;
            if (b == '\n') break;
            if (b != '\r') sb.append((char) b);
        }
        return sb.toString();
    }

    private byte[] readChunked(InputStream in) throws IOException {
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
