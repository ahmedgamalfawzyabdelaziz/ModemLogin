package com.ahmed.modemlogin;

import java.io.*;
import java.net.*;
import java.util.*;

public class LoginTest {
    static int bad;
    static int port;
    static String authSecret;

    static String get(String path, String ifNoneMatch) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        if (authSecret != null) c.setRequestProperty(LegacyTlsProxy.AUTH_HEADER, authSecret);
        c.setInstanceFollowRedirects(false);
        if (ifNoneMatch != null) c.setRequestProperty("If-None-Match", ifNoneMatch);
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        String b = in == null ? "" : new String(in.readAllBytes());
        return code + " " + b.trim();
    }

    static String post(String path, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        if (authSecret != null) c.setRequestProperty(LegacyTlsProxy.AUTH_HEADER, authSecret);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        c.getOutputStream().write(body.getBytes("UTF-8"));
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        String b = in == null ? "" : new String(in.readAllBytes());
        return code + " " + b.trim();
    }

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what + " [" + detail + "]");
        if (!ok) bad++;
    }

    public static void main(String[] a) throws Exception {
        int up = Integer.parseInt(a[0]);
        File dir = new File("logincache");
        deleteTree(dir);
        dir.mkdirs();
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        LegacyTlsProxy p = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
            public void onProxyError(int kind) { }
        });
        p.setDiskCache(new DiskCache(dir));
        port = p.start(); authSecret = p.authSecret();

        String page = get("/", null);
        check("plain GET / is the login page", page.startsWith("200") && page.contains("password"), first(page));

        String login = get("/?Frm_Username=admin&Frm_Password=secret123&Frm_Login=1", null);
        check("route A recovered: GET login intercepted, clean 303 to / (no credentials in URL)",
                login.startsWith("303"), first(login));
        String afterGet = get("/", null);
        check("clean / after converted login is the dashboard",
                afterGet.startsWith("200") && afterGet.contains("DASHBOARD"), first(afterGet));
        String log = AppLog.fullText();
        check("route A carried the token on the POST", log.contains("token field filled"), "log line");
        check("route A logged the POST field names", log.contains("login POST fields: Frm_Username,Frm_Password"), "log line");
        check("route A carried the token session cookie", log.contains("cookie names: TOKSESS"), "log line");

        String posted = post("/", "Frm_Username=admin&Frm_Password=secret123&Frm_Login=1");
        check("a refused POST login is retried with the token and lands",
                posted.startsWith("200") && posted.contains("DASHBOARD"), first(posted));
        check("the refused POST was logged with its body",
                AppLog.fullText().contains("came back as the login page"), "log line");

        // 4.5.6 same-case: the page POST already carries a stale token. The retry must REPLACE
        // it with exactly one fresh token, not append a second one after it (firmware reads first).
        String stale = post("/", "Frm_Username=admin&Frm_Password=<redacted>&Frm_Logintoken=00000000");
        check("stale-token POST retry replaces the token and lands",
                stale.startsWith("200") && stale.contains("DASHBOARD"), first(stale));

        String asset = get("/css/a.css", "\"abc\"");
        check("conditional asset request answered 200 with a body", asset.startsWith("200") && asset.length() > 20,
                first(asset));
        String again = get("/css/a.css", "\"abc\"");
        check("asset is now in the disk cache", new DiskCache(dir).count() > 0,
                "entries=" + new DiskCache(dir).count());
        check("second read answered from the cache", again.startsWith("200"), first(again));

        System.out.println(bad == 0 ? "ALL LOGIN TESTS PASSED" : bad + " FAILED");
        p.stop();
        if (bad != 0) System.exit(1);
    }

    static String first(String s) { return s.length() > 60 ? s.substring(0, 60) : s; }

    static void deleteTree(File f) {
        File[] fs = f.listFiles();
        if (fs != null) for (File x : fs) deleteTree(x);
        f.delete();
    }
}
