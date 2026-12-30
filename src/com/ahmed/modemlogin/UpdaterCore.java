package com.ahmed.modemlogin;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Update logic with no platform UI dependencies, so the JVM suites can drive it directly.
 * The only network source is the public GitHub Releases API for this repository; no token
 * is ever sent. Transport policy is fail-closed: https only, an explicit host allowlist,
 * manual redirects, bounded bodies, and a resumable download that never appends a full
 * 200 response onto a partial file.
 */
final class UpdaterCore {
    static final String REPO = "ahmedgamalfawzyabdelaziz/ModemLogin";
    static final String RELEASES_URL =
            "https://api.github.com/repos/" + REPO + "/releases?per_page=20";
    static final long MAX_API_BYTES = 2L * 1024 * 1024;
    static final long MAX_SHA_BYTES = 4096;
    static final long MAX_APK_BYTES = 100L * 1024 * 1024;
    static final int MAX_REDIRECTS = 5;

    private UpdaterCore() { }

    static final class Release {
        String tag;
        String version;          // numeric, e.g. 4.3.5
        boolean draft;
        boolean prerelease;
        String apkName;
        String apkUrl;
        long apkSize = -1;
        String apkDigest;        // sha256 hex from the asset digest field, or null
        String shaName;
        String shaUrl;
        long shaSize = -1;

        boolean hasApk() { return apkName != null && apkUrl != null; }
        boolean hasSha() { return shaName != null && shaUrl != null; }
    }

    static final class CheckResult {
        Release latestStable;    // newest non-draft, non-prerelease release, or null
        Release update;          // latestStable when strictly newer than current, else null
        String etag;
        boolean notModified;
    }

    static final class HttpFailure extends IOException {
        final int code;
        final long retryAfterSeconds;
        HttpFailure(int code, String message, long retryAfterSeconds) {
            super(message);
            this.code = code;
            this.retryAfterSeconds = retryAfterSeconds;
        }
    }

    interface Progress {
        void onProgress(long downloaded, long total, long bytesPerSecond);
        boolean isCancelled();
    }

    interface ConnectionFactory {
        HttpURLConnection open(URL url) throws IOException;
    }

    static final ConnectionFactory DEFAULT_FACTORY = new ConnectionFactory() {
        public HttpURLConnection open(URL url) throws IOException {
            return (HttpURLConnection) url.openConnection();
        }
    };

    // ------------------------------------------------------------ versions

    /** Strips a leading v and any -label suffix; returns numeric segments or null. */
    static int[] parseVersion(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int dash = s.indexOf('-');
        if (dash >= 0) s = s.substring(0, dash);
        int plus = s.indexOf('+');
        if (plus >= 0) s = s.substring(0, plus);
        if (s.length() == 0) return null;
        String[] parts = s.split("\\.");
        if (parts.length == 0 || parts.length > 6) return null;
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.length() == 0 || p.length() > 9) return null;
            for (int j = 0; j < p.length(); j++) {
                if (!Character.isDigit(p.charAt(j))) return null;
            }
            try { out[i] = Integer.parseInt(p); } catch (NumberFormatException e) { return null; }
        }
        return out;
    }

    static String versionText(String raw) {
        int[] v = parseVersion(raw);
        if (v == null) return null;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            if (i > 0) b.append('.');
            b.append(v[i]);
        }
        return b.toString();
    }

    /** Negative/zero/positive like Comparable; unparsable sorts below parsable. */
    static int compareVersions(String a, String b) {
        int[] va = parseVersion(a);
        int[] vb = parseVersion(b);
        if (va == null && vb == null) return 0;
        if (va == null) return -1;
        if (vb == null) return 1;
        int n = Math.max(va.length, vb.length);
        for (int i = 0; i < n; i++) {
            int x = i < va.length ? va[i] : 0;
            int y = i < vb.length ? vb[i] : 0;
            if (x != y) return x < y ? -1 : 1;
        }
        return 0;
    }

    // ------------------------------------------------------------ URL policy

    static boolean allowedHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.US);
        return h.equals("api.github.com") || h.equals("github.com")
                || h.equals("release-assets.githubusercontent.com")
                || h.equals("objects.githubusercontent.com")
                || h.equals("github-releases.githubusercontent.com");
    }

    static boolean allowedUrl(URL url) {
        return url != null && "https".equalsIgnoreCase(url.getProtocol())
                && allowedHost(url.getHost())
                && url.getUserInfo() == null;
    }

    /**
     * Opens a GET following redirects manually under the allowlist. The caller owns the
     * returned connection and must disconnect it. Extra headers are applied on every hop;
     * callers must never pass credentials here.
     */
    static HttpURLConnection openFollowing(URL start, Map<String, String> headers,
                                           ConnectionFactory factory) throws IOException {
        URL url = start;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (!allowedUrl(url)) throw new IOException("blocked update host");
            HttpURLConnection c = factory.open(url);
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod("GET");
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "ModemLogin-updater");
            c.setRequestProperty("Accept-Encoding", "identity");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    c.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = c.getHeaderField("Location");
                c.disconnect();
                if (location == null || hop == MAX_REDIRECTS) {
                    throw new IOException("update redirect failed");
                }
                url = new URL(url, location);
                continue;
            }
            return c;
        }
        throw new IOException("too many update redirects");
    }

    private static long retryAfter(HttpURLConnection c) {
        String v = c.getHeaderField("Retry-After");
        if (v != null) {
            try { return Math.max(0, Long.parseLong(v.trim())); } catch (Exception ignored) { }
        }
        String remaining = c.getHeaderField("X-RateLimit-Remaining");
        String reset = c.getHeaderField("X-RateLimit-Reset");
        if ("0".equals(remaining) && reset != null) {
            try {
                long until = Long.parseLong(reset.trim()) - System.currentTimeMillis() / 1000L;
                return Math.max(0, until);
            } catch (Exception ignored) { }
        }
        return -1;
    }

    static byte[] readBounded(InputStream in, long maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) throw new IOException("update response too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------ GitHub check

    static CheckResult check(String currentVersion, String etag,
                             ConnectionFactory factory) throws IOException {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Accept", "application/vnd.github+json");
        headers.put("X-GitHub-Api-Version", "2022-11-28");
        if (etag != null && etag.length() > 0) headers.put("If-None-Match", etag);
        HttpURLConnection c = openFollowing(new URL(RELEASES_URL), headers, factory);
        try {
            int code = c.getResponseCode();
            if (code == 304) {
                CheckResult r = new CheckResult();
                r.notModified = true;
                r.etag = etag;
                return r;
            }
            if (code != 200) {
                throw new HttpFailure(code, "github releases http " + code, retryAfter(c));
            }
            byte[] body = readBounded(c.getInputStream(), MAX_API_BYTES);
            CheckResult r = parseReleases(new String(body, "UTF-8"), currentVersion);
            r.etag = c.getHeaderField("ETag");
            return r;
        } finally {
            c.disconnect();
        }
    }

    static CheckResult parseReleases(String json, String currentVersion) throws IOException {
        Object root = new Json(json).parse();
        if (!(root instanceof List)) throw new IOException("releases json is not a list");
        CheckResult result = new CheckResult();
        for (Object item : (List<?>) root) {
            if (!(item instanceof Map)) continue;
            Release r = releaseFrom((Map<?, ?>) item);
            if (r == null || r.draft || r.prerelease) continue;
            if (result.latestStable == null
                    || compareVersions(r.version, result.latestStable.version) > 0) {
                result.latestStable = r;
            }
        }
        if (result.latestStable != null
                && compareVersions(result.latestStable.version, currentVersion) > 0) {
            result.update = result.latestStable;
        }
        return result;
    }

    private static Release releaseFrom(Map<?, ?> map) {
        Object tag = map.get("tag_name");
        if (!(tag instanceof String)) return null;
        String version = versionText((String) tag);
        if (version == null) return null;
        Release r = new Release();
        r.tag = (String) tag;
        r.version = version;
        r.draft = Boolean.TRUE.equals(map.get("draft"));
        r.prerelease = Boolean.TRUE.equals(map.get("prerelease"));
        Object assets = map.get("assets");
        if (!(assets instanceof List)) return r;
        String wantApk = "ModemLogin-" + version + "-no-pagepack.apk";
        String wantSha = wantApk + ".sha256";
        int apkMatches = 0;
        int shaMatches = 0;
        for (Object item : (List<?>) assets) {
            if (!(item instanceof Map)) continue;
            Map<?, ?> a = (Map<?, ?>) item;
            Object name = a.get("name");
            Object url = a.get("browser_download_url");
            Object state = a.get("state");
            if (!(name instanceof String) || !(url instanceof String)) continue;
            if (state != null && !"uploaded".equals(state)) continue;
            if (wantApk.equals(name)) {
                apkMatches++;
                r.apkName = (String) name;
                r.apkUrl = (String) url;
                r.apkSize = longOf(a.get("size"));
                r.apkDigest = digestOf(a.get("digest"));
            } else if (wantSha.equals(name)) {
                shaMatches++;
                r.shaName = (String) name;
                r.shaUrl = (String) url;
                r.shaSize = longOf(a.get("size"));
            }
        }
        // Ambiguity is a refusal, never a guess: drop duplicated assets entirely.
        if (apkMatches != 1) { r.apkName = null; r.apkUrl = null; r.apkSize = -1; r.apkDigest = null; }
        if (shaMatches != 1) { r.shaName = null; r.shaUrl = null; r.shaSize = -1; }
        if (r.apkUrl != null && !releaseAssetUrl(r.apkUrl, r.tag, r.apkName)) {
            r.apkName = null; r.apkUrl = null;
        }
        if (r.shaUrl != null && !releaseAssetUrl(r.shaUrl, r.tag, r.shaName)) {
            r.shaName = null; r.shaUrl = null;
        }
        if (r.apkSize > MAX_APK_BYTES) { r.apkName = null; r.apkUrl = null; }
        return r;
    }

    private static boolean allowedUrlQuiet(String raw) {
        try { return allowedUrl(new URL(raw)); } catch (Exception e) { return false; }
    }

    /** Asset URLs must be this repository's own release download path, not any github.com path. */
    static boolean releaseAssetUrl(String raw, String tag, String name) {
        if (!allowedUrlQuiet(raw) || tag == null || name == null) return false;
        try {
            URL url = new URL(raw);
            if (!"github.com".equalsIgnoreCase(url.getHost())) return false;
            String want = "/" + REPO + "/releases/download/" + tag + "/" + name;
            return want.equals(url.getPath());
        } catch (Exception e) {
            return false;
        }
    }

    private static long longOf(Object v) {
        if (v instanceof Number) return ((Number) v).longValue();
        return -1;
    }

    private static String digestOf(Object v) {
        if (!(v instanceof String)) return null;
        String s = ((String) v).trim().toLowerCase(Locale.US);
        if (s.startsWith("sha256:")) s = s.substring("sha256:".length());
        return isSha256Hex(s) ? s : null;
    }

    static boolean isSha256Hex(String s) {
        if (s == null || s.length() != 64) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    /** Parses "<hex>  <filename>" and requires the filename to match the APK asset. */
    static String parseShaFile(String text, String apkName) {
        if (text == null) return null;
        String[] lines = text.split("\\r?\\n");
        for (String line : lines) {
            String t = line.trim();
            if (t.length() < 64) continue;
            String hex = t.substring(0, 64).toLowerCase(Locale.US);
            if (!isSha256Hex(hex)) continue;
            String rest = t.substring(64).trim();
            if (rest.startsWith("*")) rest = rest.substring(1).trim();
            if (rest.length() == 0 || rest.equals(apkName)) return hex;
            return null; // a hash for some other file proves nothing about this APK
        }
        return null;
    }

    static String fetchSha(Release release, ConnectionFactory factory) throws IOException {
        if (!release.hasSha()) return null;
        HttpURLConnection c = openFollowing(new URL(release.shaUrl), null, factory);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new HttpFailure(code, "sha http " + code, retryAfter(c));
            byte[] body = readBounded(c.getInputStream(), MAX_SHA_BYTES);
            return parseShaFile(new String(body, "UTF-8"), release.apkName);
        } finally {
            c.disconnect();
        }
    }

    // ------------------------------------------------------------ download

    static final class DownloadOutcome {
        long downloaded;
        long total;       // -1 when the server never stated a total
        boolean resumed;
        boolean restarted;
    }

    /**
     * Downloads into {@code part}, resuming from its current length when the server proves
     * the range. A 200 answer to a Range request truncates and restarts; it is never
     * appended. Any byte beyond the declared asset size aborts. Cancellation is polled
     * between reads and also interrupts via {@link #disconnectQuietly} from the owner.
     */
    static DownloadOutcome download(Release release, File part, Progress progress,
                                    ConnectionFactory factory,
                                    HttpURLConnection[] activeSlot) throws IOException {
        long existing = part.exists() ? part.length() : 0;
        if (release.apkSize >= 0 && existing > release.apkSize) {
            if (!part.delete()) throw new IOException("stale partial file");
            existing = 0;
        }
        Map<String, String> headers = new LinkedHashMap<String, String>();
        if (existing > 0) headers.put("Range", "bytes=" + existing + "-");
        HttpURLConnection c = openFollowing(new URL(release.apkUrl), headers, factory);
        if (activeSlot != null) activeSlot[0] = c;
        try {
            int code = c.getResponseCode();
            boolean append = false;
            long total = release.apkSize;
            if (existing > 0 && code == 206) {
                long[] range = parseContentRange(c.getHeaderField("Content-Range"));
                if (range == null || range[0] != existing) {
                    throw new IOException("resume range mismatch");
                }
                if (range[2] >= 0) {
                    if (release.apkSize >= 0 && range[2] != release.apkSize) {
                        throw new IOException("resume total mismatch");
                    }
                    total = range[2];
                }
                append = true;
            } else if (code == 200) {
                long len = c.getContentLength();
                if (len >= 0) {
                    if (release.apkSize >= 0 && len != release.apkSize) {
                        throw new IOException("download size mismatch");
                    }
                    total = len;
                }
                append = false;
            } else if (code == 416 && existing > 0 && release.apkSize == existing) {
                DownloadOutcome done = new DownloadOutcome();
                done.downloaded = existing;
                done.total = total;
                done.resumed = true;
                return done;
            } else {
                throw new HttpFailure(code, "apk http " + code, retryAfter(c));
            }
            if (total > MAX_APK_BYTES) throw new IOException("apk too large");

            File parent = part.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("cannot create update directory");
            }
            long downloaded = append ? existing : 0;
            long startedAt = System.currentTimeMillis();
            long startedBytes = downloaded;
            long lastReport = 0;
            InputStream in = c.getInputStream();
            FileOutputStream out = new FileOutputStream(part, append);
            try {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (progress != null && progress.isCancelled()) {
                        throw new IOException("download cancelled");
                    }
                    downloaded += n;
                    if (total >= 0 && downloaded > total) {
                        throw new IOException("download exceeded declared size");
                    }
                    if (downloaded > MAX_APK_BYTES) throw new IOException("apk too large");
                    out.write(buf, 0, n);
                    long now = System.currentTimeMillis();
                    if (progress != null && now - lastReport >= 250) {
                        lastReport = now;
                        long elapsed = Math.max(1, now - startedAt);
                        long speed = (downloaded - startedBytes) * 1000L / elapsed;
                        progress.onProgress(downloaded, total, speed);
                    }
                }
                out.flush();
                out.getFD().sync();
            } finally {
                try { out.close(); } catch (IOException ignored) { }
                try { in.close(); } catch (IOException ignored) { }
            }
            if (progress != null && progress.isCancelled()) {
                throw new IOException("download cancelled");
            }
            if (total >= 0 && downloaded != total) {
                throw new IOException("download incomplete");
            }
            if (progress != null) progress.onProgress(downloaded, total, 0);
            DownloadOutcome outcome = new DownloadOutcome();
            outcome.downloaded = downloaded;
            outcome.total = total;
            outcome.resumed = append && existing > 0;
            outcome.restarted = existing > 0 && !append;
            return outcome;
        } finally {
            if (activeSlot != null && activeSlot[0] == c) activeSlot[0] = null;
            c.disconnect();
        }
    }

    /** "bytes start-end/total" with total possibly "*"; returns {start,end,total|-1}. */
    static long[] parseContentRange(String value) {
        if (value == null) return null;
        String s = value.trim().toLowerCase(Locale.US);
        if (!s.startsWith("bytes ")) return null;
        s = s.substring(6).trim();
        int dash = s.indexOf('-');
        int slash = s.indexOf('/');
        if (dash <= 0 || slash <= dash) return null;
        try {
            long start = Long.parseLong(s.substring(0, dash).trim());
            long end = Long.parseLong(s.substring(dash + 1, slash).trim());
            String totalText = s.substring(slash + 1).trim();
            long total = "*".equals(totalText) ? -1 : Long.parseLong(totalText);
            if (start < 0 || end < start || (total >= 0 && end >= total)) return null;
            return new long[]{start, end, total};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static void disconnectQuietly(HttpURLConnection c) {
        if (c != null) {
            try { c.disconnect(); } catch (Exception ignored) { }
        }
    }

    static String sha256Hex(File file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("sha256 unavailable");
        }
        InputStream in = new FileInputStream(file);
        try {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) != -1) digest.update(buf, 0, n);
        } finally {
            in.close();
        }
        return hex(digest.digest());
    }

    static String sha256Hex(byte[] bytes) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            return null;
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder b = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            b.append(Character.forDigit((value >> 4) & 0xf, 16));
            b.append(Character.forDigit(value & 0xf, 16));
        }
        return b.toString();
    }

    // ------------------------------------------------------------ tiny JSON

    /** Minimal strict JSON reader: objects, arrays, strings, numbers, booleans, null. */
    static final class Json {
        private final String s;
        private int pos;

        Json(String s) { this.s = s == null ? "" : s; }

        Object parse() throws IOException {
            Object value = value(0);
            skip();
            if (pos != s.length()) throw new IOException("trailing json");
            return value;
        }

        private void skip() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') pos++;
                else break;
            }
        }

        private Object value(int depth) throws IOException {
            if (depth > 64) throw new IOException("json too deep");
            skip();
            if (pos >= s.length()) throw new IOException("truncated json");
            char c = s.charAt(pos);
            if (c == '{') return object(depth);
            if (c == '[') return array(depth);
            if (c == '"') return string();
            if (c == 't') { expect("true"); return Boolean.TRUE; }
            if (c == 'f') { expect("false"); return Boolean.FALSE; }
            if (c == 'n') { expect("null"); return null; }
            return number();
        }

        private void expect(String literal) throws IOException {
            if (!s.startsWith(literal, pos)) throw new IOException("bad json literal");
            pos += literal.length();
        }

        private Map<String, Object> object(int depth) throws IOException {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            pos++; // {
            skip();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return out; }
            while (true) {
                skip();
                if (pos >= s.length() || s.charAt(pos) != '"') {
                    throw new IOException("bad json object key");
                }
                String key = string();
                skip();
                if (pos >= s.length() || s.charAt(pos) != ':') {
                    throw new IOException("bad json object colon");
                }
                pos++;
                out.put(key, value(depth + 1));
                skip();
                if (pos >= s.length()) throw new IOException("truncated json object");
                char c = s.charAt(pos++);
                if (c == '}') return out;
                if (c != ',') throw new IOException("bad json object separator");
            }
        }

        private List<Object> array(int depth) throws IOException {
            List<Object> out = new ArrayList<Object>();
            pos++; // [
            skip();
            if (pos < s.length() && s.charAt(pos) == ']') { pos++; return out; }
            while (true) {
                out.add(value(depth + 1));
                skip();
                if (pos >= s.length()) throw new IOException("truncated json array");
                char c = s.charAt(pos++);
                if (c == ']') return out;
                if (c != ',') throw new IOException("bad json array separator");
            }
        }

        private String string() throws IOException {
            StringBuilder b = new StringBuilder();
            pos++; // opening quote
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return b.toString();
                if (c == '\\') {
                    if (pos >= s.length()) break;
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': b.append('"'); break;
                        case '\\': b.append('\\'); break;
                        case '/': b.append('/'); break;
                        case 'b': b.append('\b'); break;
                        case 'f': b.append('\f'); break;
                        case 'n': b.append('\n'); break;
                        case 'r': b.append('\r'); break;
                        case 't': b.append('\t'); break;
                        case 'u': {
                            if (pos + 4 > s.length()) throw new IOException("bad json unicode");
                            int code;
                            try {
                                code = Integer.parseInt(s.substring(pos, pos + 4), 16);
                            } catch (NumberFormatException ex) {
                                throw new IOException("bad json unicode");
                            }
                            pos += 4;
                            // Combine a surrogate pair when the low half follows.
                            if (Character.isHighSurrogate((char) code)
                                    && pos + 6 <= s.length()
                                    && s.charAt(pos) == '\\' && s.charAt(pos + 1) == 'u') {
                                try {
                                    int low = Integer.parseInt(s.substring(pos + 2, pos + 6), 16);
                                    if (Character.isLowSurrogate((char) low)) {
                                        b.append((char) code).append((char) low);
                                        pos += 6;
                                        break;
                                    }
                                } catch (NumberFormatException ignored) { }
                            }
                            b.append((char) code);
                            break;
                        }
                        default: throw new IOException("bad json escape");
                    }
                } else {
                    b.append(c);
                }
            }
            throw new IOException("truncated json string");
        }

        private Number number() throws IOException {
            int start = pos;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.'
                        || c == 'e' || c == 'E') pos++;
                else break;
            }
            if (start == pos) throw new IOException("bad json value");
            String text = s.substring(start, pos);
            try {
                if (text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0) {
                    return Long.valueOf(text);
                }
                return Double.valueOf(text);
            } catch (NumberFormatException e) {
                throw new IOException("bad json number");
            }
        }
    }
}
