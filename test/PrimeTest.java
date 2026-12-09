package com.ahmed.modemlogin;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * What his 3.7 log says the modem wants, and the one request that answers it.
 *
 * Run the mock in his firmware's shape for this test: -Dhostile.dashboard=true
 * -Dtoken.session=true. In that mode a token read with no session cookie comes back as a token the
 * login POST refuses, and the modem hands its session out on something that is not a plain page
 * read. The two rules reproduce the 3.7 log exactly: first submit refused, second submit accepted.
 *
 * Then the same single submit, with the session in hand first, goes through on the first try.
 *
 * Run it as java com.ahmed.modemlogin.PrimeTest <port>.
 */
public class PrimeTest {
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

    static boolean isLogin(String r) {
        return r.contains("Frm_Password") && !r.contains("WELCOME DASHBOARD");
    }

    static boolean isDashboard(String r) {
        return r.contains("WELCOME DASHBOARD");
    }

    /** The token out of what the endpoint served, the same way the app reads it. */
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

    public static void main(String[] a) throws Exception {
        int up = Integer.parseInt(a[0]);
        String creds = "Frm_Username=admin&Frm_Password=secret123&FakePasPassword=";

        // 1. The shape his phone has: the first submit, token and all, is refused.
        File dir1 = new File("prime1");
        deleteTree(dir1);
        dir1.mkdirs();
        LegacyTlsProxy p1 = proxy(up, dir1);
        port = p1.start();

        String t1 = req("GET", "/function_module/login_module/login_page/logintoken_lua.lua", null, null);
        String r1 = req("POST", "/", creds + "&Frm_Logintoken=" + token(t1), null);
        check("the first submit, on a token read with no session, is refused", isLogin(r1), first(r1));

        // 2. And the second one goes through, which is the pattern the 3.7 log shows on every start.
        String t2 = req("GET", "/function_module/login_module/login_page/logintoken_lua.lua", null, null);
        String r2 = req("POST", "/", creds + "&Frm_Logintoken=" + token(t2), null);
        check("the second submit, on a token read with the session, goes through", isDashboard(r2), first(r2));
        p1.stop();

        // 3. The same single submit, with the session primed first, goes through the first time.
        File dir2 = new File("prime2");
        deleteTree(dir2);
        dir2.mkdirs();
        LegacyTlsProxy p2 = proxy(up, dir2);
        port = p2.start();

        check("a fresh proxy holds no session", !p2.hasSessionCookie(), p2.sessionCookieNames());
        long t0 = System.currentTimeMillis();
        boolean primed = p2.primeSession();
        long took = System.currentTimeMillis() - t0;
        check("priming gets a session", primed && p2.hasSessionCookie(), p2.sessionCookieNames() + " in " + took + "ms");

        String t3 = req("GET", "/function_module/login_module/login_page/logintoken_lua.lua", null, null);
        String r3 = req("POST", "/", creds + "&Frm_Logintoken=" + token(t3), null);
        check("the first submit after priming goes through", isDashboard(r3), first(r3));

        // 4. The log has to say which request handed the session out, or the next build is a guess.
        String log = AppLog.fullText();
        check("the log names the request that handed the session out",
                log.contains("session primed by a token read") || log.contains("session priming got"),
                log.contains("session primed by a token read") ? "token read" : "bare POST");
        check("the log names the cookies the modem set, and nothing else",
                log.contains("modem set ") && !log.contains("tk1"), "jar line");
        p2.stop();

        System.out.println(bad == 0 ? "ALL PRIME TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
