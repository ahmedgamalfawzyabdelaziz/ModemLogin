package com.ahmed.modemlogin;

import java.io.*;
import java.net.*;
import java.util.*;

/**
 * 3.2 measured the way his log measures it: the login page plus the twenty static files it pulls,
 * one request at a time through the proxy, counting handshakes. Then the second open with the
 * background refresh, the stale-cookie recovery, and the page-file export.
 */
public class ColdTest {
    static int bad;
    static int port;
    static String authSecret;
    static List<Integer> errs = new ArrayList<Integer>();

    static String get(String path, String cookie) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        if (authSecret != null) c.setRequestProperty(LegacyTlsProxy.AUTH_HEADER, authSecret);
        c.setInstanceFollowRedirects(false);
        if (cookie != null) c.setRequestProperty("Cookie", cookie);
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        String b = in == null ? "" : new String(in.readAllBytes()).trim();
        return code + " " + (b.length() > 40 ? b.substring(0, 40) : b);
    }

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what + " [" + detail + "]");
        if (!ok) bad++;
    }

    public static void main(String[] a) throws Exception {
        int up = Integer.parseInt(a[0]);
        File dir = new File("coldcache");
        deleteTree(dir);
        dir.mkdirs();
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        LegacyTlsProxy p = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
            public void onProxyError(int kind) { errs.add(kind); }
        });
        p.setDiskCache(new DiskCache(dir));
        port = p.start(); authSecret = p.authSecret();

        String[] assets = new String[20];
        assets[0] = "/css/a.css";
        for (int i = 1; i <= 6; i++) assets[i] = "/js/a" + i + ".js";
        for (int i = 7; i <= 19; i++) assets[i] = "/img/a" + (i - 6) + ".gif";

        long t0 = System.currentTimeMillis();
        String page = get("/", null);
        for (String s : assets) get(s, null);
        long cold = System.currentTimeMillis() - t0;
        int[] c1 = p.perfCounters();
        int hs = c1[0], req = c1[1];
        System.out.println("cold start: " + (assets.length + 1) + " requests, " + hs + " handshakes, " + cold + " ms");
        check("page served", page.startsWith("200"), page);
        check("one handshake per request, nothing else", hs == req,
                "handshakes=" + hs + " requests=" + req);
        check("no prefetch handshakes before the page", hs <= assets.length + 1, "handshakes=" + hs);

        errs.clear();
        long t1 = System.currentTimeMillis();
        String again = get("/", null);
        long warm = System.currentTimeMillis() - t1;
        Thread.sleep(4000);
        String log = AppLog.fullText();
        System.out.println("second open: " + warm + " ms, " + again);
        check("page from disk in the second open", warm < 200, warm + " ms");
        check("background refresh completed", log.contains("page refreshed /"), "log has 'page refreshed /'");
        check("no proxy error during the refresh", errs.isEmpty(), "errors=" + errs);

        errs.clear();
        String recovered = get("/abs", "stale=1");
        check("recovered from a request the modem closed", recovered.startsWith("200"), recovered);
        check("the closed request did not surface as an error", errs.isEmpty(), "errors=" + errs);

        File out = new File("coldcache/pagefiles.txt");
        String summary = p.exportStaticPages(out);
        System.out.println("export: " + summary);
        String text = new String(java.nio.file.Files.readAllBytes(out.toPath()), "UTF-8");
        int paths = 0;
        for (String s : assets) if (text.contains("==== path " + s)) paths++;
        check("export has all twenty static files", paths == 20, paths + "/20");
        check("export has no page, no .lua, no .gch", !text.contains("==== path /abs")
                && !text.contains(".lua") && !text.contains(".gch"), "clean");
        check("export has no cookie, token or password", !text.toLowerCase().contains("set-cookie")
                && !text.toLowerCase().contains("token") && !text.toLowerCase().contains("password"), "clean");
        check("export carries headers", text.contains("header Content-Type: text/css"), "content types present");
        System.out.println(bad == 0 ? "ALL COLD TESTS PASSED" : bad + " FAILED");
        p.stop();
        if (bad != 0) System.exit(1);
    }

    static void deleteTree(File f) {
        File[] fs = f.listFiles();
        if (fs != null) for (File x : fs) deleteTree(x);
        f.delete();
    }
}
