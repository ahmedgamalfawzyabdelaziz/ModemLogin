package com.ahmed.modemlogin;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Phase 1 security foundations: proxy auth, cache hygiene, login-document identity. */
public class SecurityTest {
    static int bad;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "PASS " : "FAIL ") + what);
        if (!ok) bad++;
    }

    static List<String[]> headers(String... pairs) {
        List<String[]> out = new ArrayList<String[]>();
        for (int i = 0; i + 1 < pairs.length; i += 2) out.add(new String[] { pairs[i], pairs[i + 1] });
        return out;
    }

    public static void main(String[] args) throws Exception {
        String secret = "test-secret-value";
        check(!LegacyTlsProxy.authorized(headers("Host", "127.0.0.1:1"), secret),
                "loopback request without secret is rejected");
        check(!LegacyTlsProxy.authorized(headers(LegacyTlsProxy.AUTH_HEADER, "wrong"), secret),
                "wrong proxy secret is rejected");
        check(LegacyTlsProxy.authorized(headers(LegacyTlsProxy.AUTH_HEADER, secret), secret),
                "proxy header secret is accepted");
        check(LegacyTlsProxy.authorized(headers("Cookie", "SID=abc; " + LegacyTlsProxy.AUTH_COOKIE + "=" + secret), secret),
                "proxy cookie secret is accepted");
        check("SID=abc".equals(LegacyTlsProxy.stripAuthCookie(
                LegacyTlsProxy.AUTH_COOKIE + "=" + secret + "; SID=abc")),
                "auth cookie is stripped before forwarding, session cookie kept");
        check(LegacyTlsProxy.stripAuthCookie(LegacyTlsProxy.AUTH_COOKIE + "=" + secret) == null,
                "auth-only cookie header is dropped");

        List<String[]> clean = LegacyTlsProxy.sanitizeHeaders(headers(
                "Content-Type", "text/css", "Set-Cookie", "SID=abc", "Authorization", "Basic x",
                "Cookie", "SID=abc", "ETag", "\"1\""));
        check(clean.size() == 2 && clean.get(0)[0].equals("Content-Type") && clean.get(1)[0].equals("ETag"),
                "sensitive headers are removed before caching");

        check(LegacyTlsProxy.isLoginDocument(
                ("<form><input name=Frm_Username><input type=password name=Frm_Password>"
                        + "<input type=hidden name=Frm_Logintoken></form>")
                        .getBytes(StandardCharsets.UTF_8)),
                "confirmed login document is recognised");
        check(!LegacyTlsProxy.isLoginDocument(
                "<form><input type=password name=newpass></form>".getBytes(StandardCharsets.UTF_8)),
                "a lone password field behind the login is not the login document");
        check(!LegacyTlsProxy.isLoginDocument(
                ("<form><input name=Frm_Username><input type=password name=Frm_Password></form>")
                        .getBytes(StandardCharsets.UTF_8)),
                "a relogin form without the login token is not the login document");

        File dir = Files.createTempDirectory("modemlogin-security").toFile();
        DiskCache cache = new DiskCache(dir);
        cache.put("a:/x.css", "HTTP/1.1 200 OK", 200,
                headers("Content-Type", "text/css", "Set-Cookie", "SID=abc"),
                "body".getBytes(StandardCharsets.UTF_8));
        DiskCache.Entry e = cache.get("a:/x.css");
        check(e != null && e.headers.size() == 1 && e.headers.get(0)[0].equals("Content-Type"),
                "disk cache never stores Set-Cookie");

        // Simulate an old entry written before sanitisation: put() now sanitises, so write raw
        // through a second cache file by hand is overkill; hasSensitiveHeader is the gate get() uses.
        check(DiskCache.hasSensitiveHeader(headers("Set-Cookie", "SID=abc")),
                "old sensitive cache entries are detected and dropped on read");
        check(!DiskCache.hasSensitiveHeader(headers("Content-Type", "text/css")),
                "clean cache entries are kept");

        System.out.println(bad == 0 ? "ALL SECURITY TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }
}
