package com.ahmed.modemlogin;

import java.io.*;
import java.net.*;
import java.util.*;

/**
 * The modem's own file downloads, which a WebView drops silently.
 *
 * His Log Management page has a "Download Log" button that did nothing: the modem answers with the log
 * as an attachment, the WebView has no download listener, so the tap produced no file and no dialog.
 * The proxy now recognises a file response and hands the bytes to the app, and this checks that on the
 * mock for a GET, for a POST, and that an ordinary page is not mistaken for a file.
 *
 * Run it as java com.ahmed.modemlogin.DownloadTest <port>.
 */
public class DownloadTest {
    static int bad;
    static int port;
    static String authSecret;

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what + " [" + detail + "]");
        if (!ok) bad++;
    }

    static String first(String s) { return s.length() > 70 ? s.substring(0, 70) : s; }

    /** One request through the proxy; returns the raw response as text (headers and body). */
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
        String b = in == null ? "" : new String(in.readAllBytes(), "ISO-8859-1");
        return code + "\n" + b;
    }

    public static void main(String[] a) throws Exception {
        int up = Integer.parseInt(a[0]);
        final List<String> names = new ArrayList<String>();
        final List<String> mimes = new ArrayList<String>();
        final List<byte[]> bodies = new ArrayList<byte[]>();

        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        LegacyTlsProxy p = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
            public void onProxyError(int kind) { }
        });
        p.setFileListener(new LegacyTlsProxy.FileListener() {
            public void onFile(String name, String mime, byte[] body) {
                names.add(name); mimes.add(mime); bodies.add(body);
            }
        });
        port = p.start(); authSecret = p.authSecret();

        // 1. An ordinary page is not a file.
        String page = req("GET", "/", null);
        check("a page is not mistaken for a file", names.isEmpty() && page.contains("Frm_Password"),
                "files=" + names.size() + " " + first(page));

        // 2. The log download, the way the page's button asks for it.
        String log = req("GET", "/log_download.lua", null);
        check("the log download still reaches the page", log.contains("LOG LINE 1"), first(log));
        check("and the app was handed the file", names.size() == 1, "files=" + names.size());
        check("with the name the modem gave it", names.size() == 1 && "system_log.txt".equals(names.get(0)),
                names.isEmpty() ? "none" : names.get(0));
        check("with the type the modem gave it", mimes.size() == 1 && mimes.get(0).toLowerCase(Locale.ROOT).contains("text/plain"),
                mimes.isEmpty() ? "none" : mimes.get(0));
        String body = bodies.isEmpty() ? "" : new String(bodies.get(0), "UTF-8");
        check("and the whole log in it", body.contains("LOG LINE 1") && body.contains("LOG LINE 2"),
                body.length() + "B");

        // 3. The same download asked for with a POST, which is how a form-based button would do it.
        String post = req("POST", "/log_download.lua", "action=download");
        check("a POST download is handed over too", names.size() == 2 && post.contains("LOG LINE 1"),
                "files=" + names.size() + " " + first(post));
        check("with the same name", names.size() == 2 && "system_log.txt".equals(names.get(1)),
                names.size() < 2 ? "none" : names.get(1));

        // 4. A name the modem sends without a disposition, from an opaque type, still gets a sane name.
        String bin = req("GET", "/backup.bin", null);
        check("an opaque body is treated as a file", names.size() == 3, "files=" + names.size());
        check("named from the path", names.size() == 3 && "backup.bin".equals(names.get(2)),
                names.size() < 3 ? "none" : names.get(2));

        p.stop();
        System.out.println(bad == 0 ? "ALL DOWNLOAD TESTS PASSED" : bad + " FAILED");
        System.exit(bad == 0 ? 0 : 1);
    }
}
