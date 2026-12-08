package com.ahmed.modemlogin;

import java.io.*;
import java.net.*;
import java.util.*;

public class LoginTest {
    static int bad;
    static int port;

    static String get(String path, String ifNoneMatch) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        c.setInstanceFollowRedirects(false);
        if (ifNoneMatch != null) c.setRequestProperty("If-None-Match", ifNoneMatch);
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
        port = p.start();

        String page = get("/", null);
        check("plain GET / is the login page", page.startsWith("200") && page.contains("password"), first(page));

        String login = get("/?Frm_Username=admin&Frm_Password=secret123&Frm_Login=1", null);
        check("route A recovered: the GET login came back as a 200 dashboard",
                login.startsWith("200") && login.contains("DASHBOARD"), first(login));
        String log = AppLog.fullText();
        check("route A carried the token on the POST", log.contains("token field filled (yes)"), "log line");

        String asset = get("/css/a.css", "\"abc\"");
        check("conditional asset request answered 200 with a body", asset.startsWith("200") && asset.length() > 20,
                first(asset));
        String again = get("/css/a.css", "\"abc\"");
        check("asset is now in the disk cache", new DiskCache(dir).count() > 0,
                "entries=" + new DiskCache(dir).count());
        check("second read answered from the cache", again.startsWith("200"), first(again));

        System.out.println(bad == 0 ? "ALL LOGIN TESTS PASSED" : bad + " FAILED");
        p.stop();
    }

    static String first(String s) { return s.length() > 60 ? s.substring(0, 60) : s; }

    static void deleteTree(File f) {
        File[] fs = f.listFiles();
        if (fs != null) for (File x : fs) deleteTree(x);
        f.delete();
    }
}
