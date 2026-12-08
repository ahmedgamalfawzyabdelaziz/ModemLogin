package com.ahmed.modemlogin;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * The two rules that keep the page cache honest on his firmware, where the page behind the login
 * carries a password field of its own. The mock is started in hostile mode for this test:
 * -Dhostile.dashboard=true, so the dashboard has a hidden login form and the session is keyed on a
 * cookie. Run it as java com.ahmed.modemlogin.CacheGuardTest &lt;port&gt;.
 */
public class CacheGuardTest {
    static int bad;
    static int port;

    static String req(String method, String path, String body, String cookie) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        c.setRequestMethod(method);
        c.setInstanceFollowRedirects(false);
        if (cookie != null) c.setRequestProperty("Cookie", cookie);
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            c.getOutputStream().write(body.getBytes("UTF-8"));
        }
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        String b = in == null ? "" : new String(in.readAllBytes());
        return code + " " + b.trim();
    }

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what + " [" + detail + "]");
        if (!ok) bad++;
    }

    static String first(String s) { return s.length() > 60 ? s.substring(0, 60) : s; }

    static LegacyTlsProxy proxy(int up, File dir) {
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        LegacyTlsProxy p = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
            public void onProxyError(int kind) { }
        });
        p.setDiskCache(new DiskCache(dir));
        return p;
    }

    static byte[] cachedPage(File dir) {
        DiskCache.Entry e = new DiskCache(dir).get("p:/");
        return e == null ? null : e.body;
    }

    static boolean cachedLogin(File dir) {
        byte[] b = cachedPage(dir);
        if (b == null) return false;
        String s = new String(b, StandardCharsets.ISO_8859_1);
        return s.indexOf("Frm_Password") >= 0 && s.indexOf("WELCOME DASHBOARD") < 0;
    }

    static String describe(File dir) {
        byte[] b = cachedPage(dir);
        if (b == null) return "nothing cached";
        String s = new String(b, StandardCharsets.ISO_8859_1);
        return b.length + "B, dashboard=" + (s.indexOf("WELCOME DASHBOARD") >= 0);
    }

    /** The mock's count of requests for "/" and the cookie the last one carried: "<count> <cookie>". */
    static String[] rootState() throws Exception {
        String r = req("GET", "/last-cookie", null, null);
        String rest = r.substring(r.indexOf(' ') + 1).trim();
        int sp = rest.indexOf(' ');
        return sp < 0 ? new String[] { rest, "" }
                : new String[] { rest.substring(0, sp), rest.substring(sp + 1).trim() };
    }

    /** Waits for the background refresh to ask the modem, and returns the cookie that request carried. */
    static String waitForRefresh(int before, long ms) throws Exception {
        long until = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < until) {
            String[] st = rootState();
            if (Integer.parseInt(st[0]) > before) return st[1].isEmpty() ? "-" : st[1];
            Thread.sleep(100);
        }
        return null;
    }

    public static void main(String[] a) throws Exception {
        int up = Integer.parseInt(a[0]);

        // 1. The background refresh must never replace the cached login page with the session's page.
        File dir = new File("cacheguard1");
        deleteTree(dir);
        dir.mkdirs();
        LegacyTlsProxy p = proxy(up, dir);
        port = p.start();

        String page = req("GET", "/", null, null);
        check("a request with no cookie caches the login page",
                page.contains("Frm_Password") && !page.contains("WELCOME DASHBOARD") && cachedLogin(dir), first(page));

        String tok = req("GET", "/function_module/login_module/login_page/logintoken_lua.lua", null, null);
        String token = "";
        int gt = tok.indexOf('>'), lt = tok.indexOf('<', gt + 1);
        if (gt > 0 && lt > gt) token = tok.substring(gt + 1, lt);
        String post = req("POST", "/", "Frm_Username=admin&Frm_Password=secret123&Frm_Logintoken=" + token, null);
        check("the mock's page behind the login carries a password field, like his",
                post.contains("WELCOME DASHBOARD") && post.toLowerCase(Locale.ROOT).contains("frm_password"),
                first(post));

        int before = Integer.parseInt(rootState()[0]);
        req("GET", "/", null, null); // served from our own disk, and that starts the refresh
        check("the page came from our own cache", p.pageCameFromCache("/"), "fromCache=" + p.pageCameFromCache("/"));

        String cookie = waitForRefresh(before, 5000);
        check("the background refresh asked the modem without the session cookie",
                cookie != null && cookie.indexOf("SESSION=on") < 0, cookie == null ? "no refresh request" : cookie);
        check("the refresh left the cached login page alone",
                cachedLogin(dir), describe(dir));
        p.stop();

        // 2. A page the browser fetched with a session cookie is that session's page: never stored.
        File dir2 = new File("cacheguard2");
        deleteTree(dir2);
        dir2.mkdirs();
        LegacyTlsProxy p2 = proxy(up, dir2);
        port = p2.start();
        String session = req("GET", "/", null, "SESSION=on");
        check("the modem answered the session request with the page behind the login",
                session.contains("WELCOME DASHBOARD"), first(session));
        check("a page fetched with a session cookie is never stored",
                cachedPage(dir2) == null, describe(dir2));
        check("the log says why it was not stored",
                AppLog.fullText().contains("the request carried a cookie"), "log line");
        check("that page is reported as the modem's, not the cache's",
                !p2.pageCameFromCache("/"), "fromCache=" + p2.pageCameFromCache("/"));
        p2.stop();

        System.out.println(bad == 0 ? "ALL CACHE GUARD TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
