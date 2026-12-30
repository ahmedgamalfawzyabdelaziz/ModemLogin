package com.ahmed.modemlogin;

import java.io.*;
import java.net.*;
import java.util.*;

/** The login path on an empty cache: page, token, POST, and the token-less POST the proxy has to rescue. */
public class ColdLoginTest {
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
        for (int round = 1; round <= 2; round++) {
            File dir = new File("coldlogin" + round);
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
            check("round " + round + ": empty cache, the page is the login form",
                    page.startsWith("200") && page.contains("Frm_Password"), first(page));

            String tok = req("GET", "/function_module/login_module/login_page/logintoken_lua.lua", null);
            String token = "";
            int gt = tok.indexOf('>'), lt = tok.indexOf('<', gt + 1);
            if (gt > 0 && lt > gt) token = tok.substring(gt + 1, lt);
            check("round " + round + ": the token came back", tok.startsWith("200") && token.length() == 8, first(tok));
            check("round " + round + ": the token is the eight digits, not the markup", token.equals("69599146"), "len=" + token.length());

            String post = req("POST", "/", "Frm_Username=admin&Frm_Password=secret123&Frm_Logintoken=" + token);
            check("round " + round + ": the POST with the token lands on the dashboard",
                    post.startsWith("200") && post.contains("DASHBOARD"), first(post));

            String noTok = req("POST", "/", "Frm_Username=admin&Frm_Password=secret123");
            check("round " + round + ": a POST with no token is rescued by the proxy retry",
                    noTok.startsWith("200") && noTok.contains("DASHBOARD"), first(noTok));
            check("round " + round + ": the retry logged its reason",
                    AppLog.fullText().contains("came back as the login page"), "log line");
            check("round " + round + ": the wire body is logged with lengths",
                    AppLog.fullText().contains("login POST body:"), "log line");
            check("round " + round + ": the proxy read eight characters of token",
                    AppLog.fullText().contains("the token endpoint gave 8 characters"), "log line");
            String decoy = req("POST", "/", "Frm_Username=admin&Frm_Password=secret123&FakePasPassword=x&Frm_Logintoken=" + token);
            check("round " + round + ": a filled decoy password is refused, like his page would be",
                    decoy.startsWith("200") && !decoy.contains("DASHBOARD"), first(decoy));
            check("round " + round + ": the modem's own refusal text survives the log",
                    AppLog.fullText().contains("LOGIN FAILED"), "log line");
            p.stop();
        }
        System.out.println(bad == 0 ? "ALL COLD LOGIN TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
