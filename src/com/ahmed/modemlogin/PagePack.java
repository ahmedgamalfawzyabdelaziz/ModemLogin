package com.ahmed.modemlogin;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * The page pack: the modem's own static files, exported by the app's settings sheet (format MPK1)
 * and shipped inside the APK, so a cleared cache does not cost twenty handshakes before the page
 * can be used.
 *
 * A pack is only ever a starting point. Every file it seeds is revalidated against the modem with
 * the validator the modem itself sent, so a pack that has gone stale is replaced by the real bytes
 * on the first start rather than pinning an old page forever.
 */
final class PagePack {

    static final String MAGIC = "#MPK1 page files";

    static final class Entry {
        String path;
        String statusLine = "HTTP/1.1 200 OK";
        int status = 200;
        List<String[]> headers = new ArrayList<String[]>();
        byte[] body;
        /** The validator the modem sent with this file, if it sent one. */
        String etag;
        String lastModified;

        String header(String name) {
            for (String[] h : headers) if (h[0] != null && h[0].equalsIgnoreCase(name)) return h[1];
            return null;
        }
    }

    private PagePack() { }

    /**
     * Reads an MPK1 export. Returns null when the stream is not a pack this build understands, so a
     * damaged or foreign file is ignored instead of seeding the cache with rubbish.
     */
    static List<Entry> parse(InputStream in) throws java.io.IOException {
        if (in == null) return null;
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        String first = r.readLine();
        if (first == null || !first.startsWith(MAGIC)) return null;
        List<Entry> out = new ArrayList<Entry>();
        Entry cur = null;
        StringBuilder body = null;
        String line;
        while ((line = r.readLine()) != null) {
            if (line.startsWith("#end")) break;
            if (line.startsWith("#")) continue;
            if (line.startsWith("==== path ")) {
                if (cur != null && body != null) finish(cur, body, out);
                cur = new Entry();
                cur.path = line.substring("==== path ".length()).trim();
                body = null;
                continue;
            }
            if (cur == null) continue;
            if (line.startsWith("status ")) {
                cur.statusLine = line.substring("status ".length()).trim();
                cur.status = statusOf(cur.statusLine);
            } else if (line.startsWith("header ")) {
                String h = line.substring("header ".length());
                int colon = h.indexOf(':');
                if (colon > 0) {
                    String name = h.substring(0, colon).trim();
                    String value = h.substring(colon + 1).trim();
                    cur.headers.add(new String[] { name, value });
                    if (name.equalsIgnoreCase("etag")) cur.etag = value;
                    if (name.equalsIgnoreCase("last-modified")) cur.lastModified = value;
                }
            } else if (line.equals("body")) {
                body = new StringBuilder();
            } else if (body != null) {
                body.append(line.trim());
            }
        }
        if (cur != null && body != null) finish(cur, body, out);
        return out.isEmpty() ? null : out;
    }

    private static void finish(Entry e, StringBuilder hex, List<Entry> out) {
        if (e.path == null || e.path.length() == 0 || !e.path.startsWith("/")) return;
        if (e.status != 200) return;
        byte[] b = unhex(hex.toString());
        if (b == null) return;
        e.body = b;
        out.add(e);
    }

    private static int statusOf(String statusLine) {
        String[] parts = statusLine.split("\\s+");
        if (parts.length < 2) return 0;
        try {
            return Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static byte[] unhex(String s) {
        if (s == null) return null;
        if ((s.length() & 1) != 0) return null;
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
