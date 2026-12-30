package com.ahmed.modemlogin;

import java.io.*;
import java.net.*;
import java.util.*;

/**
 * The one fact the skip's safety net hangs on: the proxy knows whether this session has a page behind
 * the login. False on the form, true after a POST that lands, false again when the modem hands the
 * login page back, and false when a POST is refused. Run against the mock modem like the other proxy
 * tests: java com.ahmed.modemlogin.SkipSignalTest &lt;port&gt;.
 */
public class SkipSignalTest {
    static int bad;
    static int port;
    static String authSecret;

    static String req(String method, String path, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        if (authSecret != null) c.setRequestProperty(LegacyTlsProxy.AUTH_HEADER, authSecret);
        c.setRequestMethod(method);
        c.setInstanceFollowRedirects(false);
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

    public static void main(String[] a) throws Exception {
        int up = Integer.parseInt(a[0]);
        File dir = new File("skipsignal");
        deleteTree(dir);
        dir.mkdirs();
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        LegacyTlsProxy p = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
            public void onProxyError(int kind) { }
        });
        p.setDiskCache(new DiskCache(dir));
        port = p.start(); authSecret = p.authSecret();

        String page = req("GET", "/", null);
        check("a fresh session starts with no login",
                page.startsWith("200") && page.contains("Frm_Password") && !p.loggedIn(), first(page));

        String tok = req("GET", "/function_module/login_module/login_page/logintoken_lua.lua", null);
        String token = "";
        int gt = tok.indexOf('>'), lt = tok.indexOf('<', gt + 1);
        if (gt > 0 && lt > gt) token = tok.substring(gt + 1, lt);
        check("the token came back", tok.startsWith("200") && token.length() == 8, first(tok));

        String post = req("POST", "/", "Frm_Username=admin&Frm_Password=secret123&Frm_Logintoken=" + token);
        check("a POST that lands is a login", post.contains("DASHBOARD") && p.loggedIn(),
                first(post) + " loggedIn=" + p.loggedIn());

        String again = req("GET", "/", null);
        check("the login page after it takes the login away",
                again.contains("Frm_Password") && !p.loggedIn(), first(again) + " loggedIn=" + p.loggedIn());

        String decoy = req("POST", "/",
                "Frm_Username=admin&Frm_Password=secret123&FakePasPassword=x&Frm_Logintoken=" + token);
        check("a refused POST is not a login", !decoy.contains("DASHBOARD") && !p.loggedIn(),
                first(decoy) + " loggedIn=" + p.loggedIn());

        p.stop();
        System.out.println(bad == 0 ? "ALL SKIP SIGNAL TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
