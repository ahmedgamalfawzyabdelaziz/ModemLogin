package com.ahmed.modemlogin;

import java.io.*;
import java.net.*;
import java.util.*;

/**
 * Tonight's fault, reproduced: the page behind the login was cached and then served to the next
 * session, so the app opened on a dashboard whose login form was gone and whose navigation went
 * nowhere. Only the login document may ever be served from the cache.
 *
 * The mock runs with -Dsession.pages=true: GET / is the dashboard while a session is live and the
 * login page otherwise, and /switch-logout ends the session.
 */
public class StalePageTest {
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
        byte[] b = in == null ? new byte[0] : in.readAllBytes();
        return code + " " + new String(b, "UTF-8");
    }

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what + " [" + detail + "]");
        if (!ok) bad++;
    }

    static void deleteTree(File f) {
        File[] fs = f.listFiles();
        if (fs != null) for (File c : fs) deleteTree(c);
        f.delete();
    }

    static LegacyTlsProxy proxyOn(int up, File dir) {
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        LegacyTlsProxy p = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
            public void onProxyError(int kind) { }
        });
        p.setDiskCache(new DiskCache(dir));
        return p;
    }

    static String cut(String s) { return s.length() > 70 ? s.substring(0, 70) : s; }

    public static void main(String[] a) throws Exception {
        int up = Integer.parseInt(a[0]);
        File dir = new File("stalepage");
        deleteTree(dir);
        dir.mkdirs();
        LegacyTlsProxy p1 = proxyOn(up, dir);
        port = p1.start(); authSecret = p1.authSecret();

        String login = req("GET", "/", null);
        check("logged out: the login page, and it is the document", login.contains("Frm_Password"), cut(login));

        String tok = req("GET", "/function_module/login_module/login_page/logintoken_lua.lua", null);
        String token = "";
        int gt = tok.indexOf('>'), lt = tok.indexOf('<', gt + 1);
        if (gt > 0 && lt > gt) token = tok.substring(gt + 1, lt);
        String post = req("POST", "/", "Frm_Username=admin&Frm_Password=secret123&Frm_Logintoken=" + token);
        check("the login landed", post.contains("WELCOME DASHBOARD"), cut(post));

        // This is the GET that poisoned his cache at 20:57:40: the dashboard, fetched live.
        String dash = req("GET", "/", null);
        check("while the session is live, / is the dashboard",
                dash.contains("WELCOME DASHBOARD") && !dash.contains("Frm_Password"), cut(dash));

        DiskCache dc = new DiskCache(dir);
        DiskCache.Entry pe = dc.get("p:/");
        check("the dashboard was not written to the page cache",
                pe == null || !new String(pe.body, "ISO-8859-1").contains("WELCOME DASHBOARD"),
                pe == null ? "no p:/ entry" : pe.body.length + "B stored");

        // The session ends, the way his did.
        req("GET", "/switch-logout", null);

        String after = req("GET", "/", null);
        check("after the session ends, / is the login page again",
                after.contains("Frm_Password") && !after.contains("WELCOME DASHBOARD"), cut(after));

        // A brand new process on the same disk: the next cold start.
        p1.stop();
        LegacyTlsProxy p2 = proxyOn(up, dir);
        port = p2.start(); authSecret = p2.authSecret();
        String cold = req("GET", "/", null);
        check("the next cold start opens on the login page, not a stale dashboard",
                cold.contains("Frm_Password") && !cold.contains("WELCOME DASHBOARD"), cut(cold));
        p2.stop();

        // A cache that already holds a dashboard (his phone before this build) heals on first read.
        File dir2 = new File("stalepage2");
        deleteTree(dir2);
        dir2.mkdirs();
        DiskCache d2 = new DiskCache(dir2);
        StringBuilder dashBody = new StringBuilder(
                "<html><head><title>ZTE</title></head><body><div id=\"main\">WELCOME DASHBOARD</div>");
        for (int i = 0; i < 120; i++) dashBody.append("<div class=\"row\">interface ").append(i).append("</div>");
        dashBody.append("</body></html>");
        d2.put("p:/", "HTTP/1.1 200 OK", 200, new ArrayList<String[]>(),
                dashBody.toString().getBytes("ISO-8859-1"));
        LegacyTlsProxy p3 = proxyOn(up, dir2);
        port = p3.start(); authSecret = p3.authSecret();
        String healed = req("GET", "/", null);
        check("a dashboard already on disk is dropped, not served",
                healed.contains("Frm_Password") && !healed.contains("WELCOME DASHBOARD"), cut(healed));
        check("the drop is logged", AppLog.fullText().contains("dropped the cached page /"), "log line");
        DiskCache.Entry healedEntry = new DiskCache(dir2).get("p:/");
        check("what is left on the disk is the login page, never the dashboard",
                healedEntry == null || !new String(healedEntry.body, "ISO-8859-1").contains("WELCOME DASHBOARD"),
                healedEntry == null ? "no p:/ entry" : healedEntry.body.length + "B stored");
        p3.stop();

        System.out.println(bad == 0 ? "ALL STALE PAGE TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }
}
