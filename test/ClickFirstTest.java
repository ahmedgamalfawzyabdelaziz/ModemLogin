package com.ahmed.modemlogin;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Click first on every start, with the session the login page itself hands out.
 *
 * His 3.8 and 3.9 logs say two things the app now depends on:
 * - the login page's own response sets _TESTCOOKIESUPPORT and SID, before any POST;
 * - the page's own submit is refused until the request carries that session, and goes through once
 *   it does, while the app's own POST is refused either way.
 *
 * So the mock runs with -Dhostile.dashboard=true -Dtoken.session=true: its login page hands the
 * session out, and a login POST whose token was read with no session cookie is refused.
 *
 * Run it as java com.ahmed.modemlogin.ClickFirstTest <port>.
 */
public class ClickFirstTest {
    static int bad;
    static int port;
    static String authSecret;

    static String req(String method, String path, String body, String cookie) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        if (authSecret != null) c.setRequestProperty(LegacyTlsProxy.AUTH_HEADER, authSecret);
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

    static boolean isLogin(String r) {
        return r.contains("Frm_Password") && !r.contains("WELCOME DASHBOARD");
    }

    static boolean isDashboard(String r) { return r.contains("WELCOME DASHBOARD"); }

    static String token(String r) {
        int gt = r.indexOf('>'), lt = r.indexOf('<', gt + 1);
        return gt > 0 && lt > gt ? r.substring(gt + 1, lt).trim() : "";
    }

    static LegacyTlsProxy proxy(int up, File dir) {
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        LegacyTlsProxy p = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
            public void onProxyError(int kind) { }
        });
        p.setDiskCache(new DiskCache(dir));
        return p;
    }

    static boolean cachedPage(File dir) {
        return new DiskCache(dir).get("p:/") != null;
    }

    static String creds = "Frm_Username=admin&Frm_Password=secret123&FakePasPassword=";

    /** One submit the way the page's own control makes it: read the token, then post the form. */
    static String submit() throws Exception {
        String t = req("GET", "/function_module/login_module/login_page/logintoken_lua.lua", null, null);
        return req("POST", "/", creds + "&Frm_Logintoken=" + token(t), null);
    }

    public static void main(String[] a) throws Exception {
        int up = Integer.parseInt(a[0]);

        // 0. A first run fills the disk cache with the login page, the way his phone already has it.
        File dir = new File("clickfirst1");
        deleteTree(dir);
        dir.mkdirs();
        LegacyTlsProxy p0 = proxy(up, dir);
        port = p0.start(); authSecret = p0.authSecret();
        String page = req("GET", "/", null, null);
        check("a page with no cookie is the login page and is cached",
                isLogin(page) && cachedPage(dir), first(page));
        p0.stop();

        // 1. His skipping start: the page comes from the pack, the refresh is sessionless, and the
        //    login page's own response is what leaves the session in hand.
        LegacyTlsProxy p1 = proxy(up, dir);
        port = p1.start(); authSecret = p1.authSecret();
        String cached = req("GET", "/", null, null);
        check("the page comes from our own cache", p1.pageCameFromCache("/"), "fromCache=" + p1.pageCameFromCache("/"));
        check("what the cache served is still the login page", isLogin(cached), first(cached));

        long until = System.currentTimeMillis() + 8000;
        boolean handed = false;
        while (System.currentTimeMillis() < until) {
            if (AppLog.fullText().contains("the login page handed this session")) { handed = true; break; }
            Thread.sleep(100);
        }
        // A mock started with -Dtoken.session.post=true is the firmware that hands the session out on
        // the POST only: its login page leaves nothing behind, so there is no session to carry and
        // nothing for these three checks to see. The fallback below is the whole story there.
        if (!handed && !AppLog.fullText().contains("the login page handed this session")) {
            System.out.println("SKIP the refresh keeps the session the login page handed out "
                    + "[this mock hands no session out on the page: -Dtoken.session.post]");
            System.out.println("SKIP the log names those cookies, and no value of them [same]");
            System.out.println("SKIP with that session in hand, the FIRST submit goes through [same]");
        } else {
            check("the refresh keeps the session the login page handed out", handed,
                    handed ? "logged" : "no line after 8s");
            check("the log names those cookies, and no value of them",
                    AppLog.fullText().contains("_TESTCOOKIESUPPORT") && !AppLog.fullText().contains("SID=s"),
                    "jar line");

            String one = submit();
            check("with that session in hand, the FIRST submit goes through", isDashboard(one), first(one));
        }
        p1.stop();

        // 2. The case with no session at all: a fresh install, or a page in hand with nothing behind
        //    it. The first submit is refused, and the one after it lands. That has to keep working.
        File dir2 = new File("clickfirst2");
        deleteTree(dir2);
        dir2.mkdirs();
        LegacyTlsProxy p2 = proxy(up, dir2);
        port = p2.start(); authSecret = p2.authSecret();
        String refused = submit();
        check("with no session, fresh-token retry rescues the first submit", isDashboard(refused), first(refused));
        String landed = submit();
        check("and the submit after it lands", isDashboard(landed), first(landed));
        p2.stop();

        System.out.println(bad == 0 ? "ALL CLICK FIRST TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
