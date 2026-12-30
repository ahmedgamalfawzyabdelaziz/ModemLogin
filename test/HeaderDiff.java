package com.ahmed.modemlogin;

import java.io.*;
import java.net.*;
import java.util.*;

/**
 * What the modem actually receives for the two requests that behaved differently on his phone:
 * the WebView's own GET / (forwarded browser headers) and the app's readPage("/") (its own four
 * headers). Same URL, same session. The mock prints both blocks to its log.
 */
public class HeaderDiff {
    static int port;
    static String authSecret;
    public static void main(String[] a) throws Exception {
        int up = Integer.parseInt(a[0]);
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        LegacyTlsProxy p = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
            public void onProxyError(int kind) { }
        });
        port = p.start(); authSecret = p.authSecret();

        System.out.println("== A. WebView style GET / (what Chrome sends, forwarded) ==");
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/").openConnection();
        if (authSecret != null) c.setRequestProperty(LegacyTlsProxy.AUTH_HEADER, authSecret);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16; 23013PC75G) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Version/4.0 Chrome/131.0 Mobile Safari/537.36");
        c.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8");
        c.setRequestProperty("Accept-Language", "ar,en-US;q=0.9,en;q=0.8");
        c.setRequestProperty("Cache-Control", "max-age=0");
        c.setRequestProperty("If-None-Match", "\"0\"");
        c.setRequestProperty("If-Modified-Since", "Mon, 07 Dec 2026 20:00:00 GMT");
        c.setRequestProperty("Referer", "http://127.0.0.1:" + port + "/");
        c.setRequestProperty("Origin", "http://127.0.0.1:" + port);
        c.setRequestProperty("sec-fetch-site", "same-origin");
        c.setRequestProperty("sec-fetch-mode", "navigate");
        c.setRequestProperty("sec-fetch-dest", "document");
        System.out.println("A -> " + c.getResponseCode());

        System.out.println("== B. readPage(\"/\") as the app sends it ==");
        LegacyTlsProxy.Page pg = p.readPage("/");
        System.out.println("B -> ok=" + pg.ok() + " why=" + pg.why + " bytes=" + (pg.body == null ? 0 : pg.body.length()));
        Thread.sleep(500);
        p.stop();
    }
}
