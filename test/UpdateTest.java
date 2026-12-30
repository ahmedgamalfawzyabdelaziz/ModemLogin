package com.ahmed.modemlogin;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;

/**
 * In-app updater: GitHub-shaped fixtures, version/asset selection, redirect policy,
 * resumable download (206 vs 200 vs bad range), cancellation, and SHA parsing.
 * Archive signature/package verification is platform code and is asserted statically
 * in SecurityTest; the positive install path needs two real releases on a phone.
 */
public class UpdateTest {
    static int bad;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "PASS " : "FAIL ") + what);
        if (!ok) bad++;
    }

    static final class Fake extends HttpURLConnection {
        int code = 200;
        byte[] body = new byte[0];
        final Map<String, String> responseHeaders = new HashMap<String, String>();
        boolean failMidStream;
        private int served;

        Fake(URL url) { super(url); }

        public void connect() { }
        public void disconnect() { }
        public boolean usingProxy() { return false; }
        public int getResponseCode() { return code; }
        public String getHeaderField(String name) {
            for (Map.Entry<String, String> e : responseHeaders.entrySet()) {
                if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
            }
            return null;
        }
        public InputStream getInputStream() {
            return new InputStream() {
                public int read() throws IOException {
                    byte[] one = new byte[1];
                    int n = read(one, 0, 1);
                    return n == -1 ? -1 : one[0] & 0xff;
                }
                public int read(byte[] b, int off, int len) throws IOException {
                    if (failMidStream && served >= body.length / 2 && served < body.length) {
                        throw new IOException("connection reset mid-stream");
                    }
                    if (served >= body.length) return -1;
                    int n = Math.min(len, body.length - served);
                    System.arraycopy(body, served, b, off, n);
                    served += n;
                    return n;
                }
            };
        }
    }

    static final class Factory implements UpdaterCore.ConnectionFactory {
        final Queue<Fake> queue = new ArrayDeque<Fake>();
        final java.util.List<Fake> opened = new java.util.ArrayList<Fake>();
        public HttpURLConnection open(URL url) {
            Fake fake = queue.poll();
            if (fake == null) fake = new Fake(url);
            // Rebind to the requested URL so redirect targets are observable.
            Fake bound = new Fake(url);
            bound.code = fake.code;
            bound.body = fake.body;
            bound.responseHeaders.putAll(fake.responseHeaders);
            bound.failMidStream = fake.failMidStream;
            opened.add(bound);
            return bound;
        }
    }

    static Fake fake(int code, String body) {
        Fake f = new Fake(null);
        f.code = code;
        f.body = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        return f;
    }

    static Fake fakeBytes(int code, byte[] body) {
        Fake f = new Fake(null);
        f.code = code;
        f.body = body;
        return f;
    }

    static String asset(String name, long size, String state, String digest) {
        String version = name.replace("ModemLogin-", "").replace("-no-pagepack.apk.sha256", "")
                .replace("-with-pagepack.apk", "").replace("-no-pagepack.apk", "")
                .replace(".idsig", "");
        return "{\"url\":\"https://api.github.com/repos/x/y/releases/assets/1\",\"id\":1,"
                + "\"name\":\"" + name + "\",\"label\":null,"
                + "\"uploader\":{\"login\":\"someone\",\"id\":9,\"avatar_url\":\"https://avatars.githubusercontent.com/u/9\"},"
                + "\"content_type\":\"application/octet-stream\",\"state\":\"" + state + "\","
                + "\"size\":" + size + ",\"digest\":" + (digest == null ? "null" : "\"" + digest + "\"") + ","
                + "\"download_count\":3,\"created_at\":\"2026-12-30T00:00:00Z\","
                + "\"browser_download_url\":\"https://github.com/ahmedgamalfawzyabdelaziz/ModemLogin/releases/download/v"
                + version + "/" + name + "\"}";
    }

    static String release(String tag, boolean draft, boolean pre, String assets) {
        return "{\"url\":\"https://api.github.com/repos/x/y/releases/1\","
                + "\"author\":{\"login\":\"someone\",\"name\":\"not-an-asset\"},"
                + "\"tag_name\":\"" + tag + "\",\"name\":\"Release " + tag + "\","
                + "\"draft\":" + draft + ",\"prerelease\":" + pre + ","
                + "\"body\":\"نص عربي مع \\\"اقتباس\\\" و\\u00e9 و\\nسطر\","
                + "\"assets\":[" + assets + "]}";
    }

    static String sha64(char c) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 64; i++) b.append(c);
        return b.toString();
    }

    public static void main(String[] args) throws Exception {
        // ---- version comparison
        check(UpdaterCore.compareVersions("4.10.0", "4.9.9") > 0, "4.10 newer than 4.9");
        check(UpdaterCore.compareVersions("v4.3.5", "4.3.5-no-pagepack") == 0, "v prefix and label ignored");
        check(UpdaterCore.compareVersions("4.3.4", "4.3.5") < 0, "older is older");
        check(UpdaterCore.compareVersions("4.3", "4.3.0") == 0, "missing segment is zero");
        check(UpdaterCore.parseVersion("4.x.1") == null, "non-numeric version rejected");
        check(UpdaterCore.parseVersion("") == null, "empty version rejected");

        // ---- GitHub-shaped parsing: author/uploader/body noise, asset order, decoys
        String apk = "ModemLogin-4.3.5-no-pagepack.apk";
        String json = "["
                + release("v4.4.0", false, true, asset("ModemLogin-4.4.0-no-pagepack.apk", 10, "uploaded", null)) + ","
                + release("v4.3.6", true, false, asset("ModemLogin-4.3.6-no-pagepack.apk", 10, "uploaded", null)) + ","
                + release("v4.3.5", false, false,
                        asset("ModemLogin-4.3.5-with-pagepack.apk", 99, "uploaded", null) + ","
                        + asset(apk + ".idsig", 5, "uploaded", null) + ","
                        + asset(apk + ".sha256", 99, "uploaded", null) + ","
                        + asset(apk, 2529611, "uploaded", "sha256:" + sha64('a'))) + ","
                + release("v4.3.4", false, false, asset("ModemLogin-4.3.4-no-pagepack.apk", 10, "uploaded", null))
                + "]";
        UpdaterCore.CheckResult parsed = UpdaterCore.parseReleases(json, "4.3.4");
        check(parsed.update != null && "4.3.5".equals(parsed.update.version),
                "newest stable chosen, draft/prerelease skipped");
        check(parsed.update != null && apk.equals(parsed.update.apkName)
                        && parsed.update.hasSha() && sha64('a').equals(parsed.update.apkDigest),
                "exact no-pagepack apk + sha + digest selected past uploader/decoys");
        check(UpdaterCore.parseReleases(json, "4.3.5").update == null,
                "same version is not an update");
        check(UpdaterCore.parseReleases(json, "4.9.0").update == null,
                "older release is not an update");

        // starter (incomplete upload) and duplicated assets are refused
        String starter = "[" + release("v4.3.5", false, false,
                asset(apk, 10, "starter", null)) + "]";
        check(!UpdaterCore.parseReleases(starter, "4.3.4").latestStable.hasApk(),
                "starter asset is not downloadable");
        String dup = "[" + release("v4.3.5", false, false,
                asset(apk, 10, "uploaded", null) + "," + asset(apk, 10, "uploaded", null)) + "]";
        check(!UpdaterCore.parseReleases(dup, "4.3.4").latestStable.hasApk(),
                "duplicated apk asset is refused, not guessed");
        boolean truncatedThrew = false;
        try { UpdaterCore.parseReleases("[{\"tag_name\":\"v1\"", "1.0"); }
        catch (IOException e) { truncatedThrew = true; }
        check(truncatedThrew, "truncated json fails closed");

        // ---- check(): headers, etag/304, rate limit
        Factory factory = new Factory();
        Fake ok = fake(200, json);
        ok.responseHeaders.put("ETag", "\"abc\"");
        factory.queue.add(ok);
        UpdaterCore.CheckResult checked = UpdaterCore.check("4.3.4", null, factory);
        check(checked.update != null && "\"abc\"".equals(checked.etag), "check parses and keeps etag");
        check("application/vnd.github+json".equals(
                        factory.opened.get(0).getRequestProperty("Accept"))
                        && factory.opened.get(0).getRequestProperty("Authorization") == null
                        && factory.opened.get(0).getRequestProperty("User-Agent") != null,
                "github headers sent, no authorization ever");
        Factory notModified = new Factory();
        notModified.queue.add(fake(304, ""));
        check(UpdaterCore.check("4.3.4", "\"abc\"", notModified).notModified,
                "304 means not modified");
        check("\"abc\"".equals(notModified.opened.get(0).getRequestProperty("If-None-Match")),
                "etag revalidated");
        Factory limited = new Factory();
        Fake limit = fake(403, "{\"message\":\"rate limit\"}");
        limit.responseHeaders.put("X-RateLimit-Remaining", "0");
        limit.responseHeaders.put("X-RateLimit-Reset",
                String.valueOf(System.currentTimeMillis() / 1000 + 600));
        limited.queue.add(limit);
        boolean limitThrew = false;
        try { UpdaterCore.check("4.3.4", null, limited); }
        catch (UpdaterCore.HttpFailure e) { limitThrew = e.code == 403 && e.retryAfterSeconds > 0; }
        check(limitThrew, "rate limit distinguished with retry time");

        // ---- redirect policy
        check(UpdaterCore.allowedUrl(new URL("https://github.com/a/b")), "github https allowed");
        check(UpdaterCore.allowedUrl(new URL("https://release-assets.githubusercontent.com/x?sig=1")),
                "signed asset host allowed");
        check(!UpdaterCore.allowedUrl(new URL("http://github.com/a/b")), "http downgrade blocked");
        check(!UpdaterCore.allowedUrl(new URL("https://evil.example.com/x")), "stranger host blocked");
        check(!UpdaterCore.allowedUrl(new URL("https://user@github.com/a")), "userinfo blocked");
        Factory redirect = new Factory();
        Fake hop = fake(302, "");
        hop.responseHeaders.put("Location", "https://evil.example.com/payload.apk");
        redirect.queue.add(hop);
        boolean redirectBlocked = false;
        try {
            UpdaterCore.openFollowing(new URL("https://github.com/x"), null, redirect);
        } catch (IOException e) { redirectBlocked = true; }
        check(redirectBlocked, "redirect to stranger host refused");

        // ---- sha file parsing
        check(sha64('b').equals(UpdaterCore.parseShaFile(sha64('b') + "  " + apk + "\n", apk)),
                "sha file parsed with matching name");
        check(UpdaterCore.parseShaFile(sha64('b') + "  Other.apk\n", apk) == null,
                "sha for another file proves nothing");
        check(UpdaterCore.parseShaFile("not-a-hash  " + apk, apk) == null,
                "garbage sha rejected");

        // ---- download: fresh, resume 206, restart on 200, bad range, cancel, oversize
        File dir = Files.createTempDirectory("modemlogin-update").toFile();
        byte[] payload = new byte[100000];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i % 251);
        UpdaterCore.Release rel = new UpdaterCore.Release();
        rel.version = "4.3.5";
        rel.apkName = apk;
        rel.apkUrl = "https://github.com/ahmedgamalfawzyabdelaziz/ModemLogin/releases/download/v4.3.5/" + apk;
        rel.apkSize = payload.length;

        File part = new File(dir, apk + ".part");
        Factory fresh = new Factory();
        Fake full = fakeBytes(200, payload);
        full.responseHeaders.put("Content-Length", String.valueOf(payload.length));
        fresh.queue.add(full);
        final long[] lastProgress = new long[3];
        UpdaterCore.DownloadOutcome outcome = UpdaterCore.download(rel, part,
                new UpdaterCore.Progress() {
                    public void onProgress(long done, long total, long speed) {
                        lastProgress[0] = done; lastProgress[1] = total; lastProgress[2] = speed;
                    }
                    public boolean isCancelled() { return false; }
                }, fresh, null);
        check(outcome.downloaded == payload.length && part.length() == payload.length
                        && lastProgress[0] == payload.length,
                "fresh download completes with real progress");
        check(UpdaterCore.sha256Hex(part).equals(UpdaterCore.sha256Hex(payload)),
                "downloaded bytes hash matches payload");

        // interrupt mid-stream, then resume with a correct 206
        File part2 = new File(dir, "resume.part");
        Factory interrupted = new Factory();
        Fake cut = fakeBytes(200, payload);
        cut.failMidStream = true;
        interrupted.queue.add(cut);
        boolean cutThrew = false;
        try { UpdaterCore.download(rel, part2, null, interrupted, null); }
        catch (IOException e) { cutThrew = true; }
        long kept = part2.length();
        check(cutThrew && kept > 0 && kept < payload.length,
                "mid-stream cut keeps a partial file");
        byte[] rest = new byte[payload.length - (int) kept];
        System.arraycopy(payload, (int) kept, rest, 0, rest.length);
        Factory resume = new Factory();
        Fake ranged = fakeBytes(206, rest);
        ranged.responseHeaders.put("Content-Range",
                "bytes " + kept + "-" + (payload.length - 1) + "/" + payload.length);
        resume.queue.add(ranged);
        UpdaterCore.DownloadOutcome resumed =
                UpdaterCore.download(rel, part2, null, resume, null);
        check(resumed.resumed && part2.length() == payload.length
                        && UpdaterCore.sha256Hex(part2).equals(UpdaterCore.sha256Hex(payload)),
                "206 resume appends exactly the missing tail");
        check(("bytes=" + kept + "-").equals(
                        resume.opened.get(0).getRequestProperty("Range")),
                "resume asks for the kept offset");
        check("identity".equals(resume.opened.get(0).getRequestProperty("Accept-Encoding")),
                "identity encoding keeps size/range honest");

        // server ignores Range and answers 200: restart, never append
        File part3 = new File(dir, "restart.part");
        Files.write(part3.toPath(), new byte[40000]);
        Factory restart = new Factory();
        restart.queue.add(fakeBytes(200, payload));
        UpdaterCore.DownloadOutcome restarted =
                UpdaterCore.download(rel, part3, null, restart, null);
        check(restarted.restarted && part3.length() == payload.length
                        && UpdaterCore.sha256Hex(part3).equals(UpdaterCore.sha256Hex(payload)),
                "200 answer to Range truncates and restarts");

        // wrong Content-Range start is refused and the partial is untouched
        File part4 = new File(dir, "badrange.part");
        Files.write(part4.toPath(), new byte[1000]);
        Factory badRange = new Factory();
        Fake wrong = fakeBytes(206, rest);
        wrong.responseHeaders.put("Content-Range", "bytes 0-999/" + payload.length);
        badRange.queue.add(wrong);
        boolean badRangeThrew = false;
        try { UpdaterCore.download(rel, part4, null, badRange, null); }
        catch (IOException e) { badRangeThrew = true; }
        check(badRangeThrew && part4.length() == 1000,
                "mismatched Content-Range refused, partial untouched");

        // cancellation stops and keeps the partial
        File part5 = new File(dir, "cancel.part");
        Factory cancelFactory = new Factory();
        cancelFactory.queue.add(fakeBytes(200, payload));
        boolean cancelThrew = false;
        try {
            UpdaterCore.download(rel, part5, new UpdaterCore.Progress() {
                public void onProgress(long done, long total, long speed) { }
                public boolean isCancelled() { return true; }
            }, cancelFactory, null);
        } catch (IOException e) {
            cancelThrew = "download cancelled".equals(e.getMessage());
        }
        check(cancelThrew, "cancellation aborts the download");

        // oversize body aborts
        UpdaterCore.Release small = new UpdaterCore.Release();
        small.version = "4.3.5";
        small.apkName = apk;
        small.apkUrl = rel.apkUrl;
        small.apkSize = 10;
        Factory oversize = new Factory();
        oversize.queue.add(fakeBytes(200, payload));
        boolean oversizeThrew = false;
        try { UpdaterCore.download(small, new File(dir, "over.part"), null, oversize, null); }
        catch (IOException e) { oversizeThrew = true; }
        check(oversizeThrew, "body beyond declared size aborts");

        check(UpdaterCore.parseContentRange("bytes 10-19/100") != null
                        && UpdaterCore.parseContentRange("bytes 10-19/*")[2] == -1
                        && UpdaterCore.parseContentRange("items 0-1/2") == null,
                "content-range parsing is strict");

        System.out.println(bad == 0 ? "ALL UPDATE TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }
}
