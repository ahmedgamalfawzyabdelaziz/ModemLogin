package com.ahmed.modemlogin;

import java.io.*;
import java.net.*;
import java.util.*;

/**
 * The page pack: seeding a fresh install from an export, and the check that stops a stale pack from
 * pinning an old page. The mock modem runs with -Dpack.server=true, so it sends its own ETag and
 * Last-Modified, answers 304 only when the tag still matches, and can change a file or drop one.
 */
public class PackTest {
    static int bad;
    static int port;
    static String authSecret;

    static String req(String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        if (authSecret != null) c.setRequestProperty(LegacyTlsProxy.AUTH_HEADER, authSecret);
        c.setInstanceFollowRedirects(false);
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

    static PagePack.Entry entry(String path, String body) throws Exception {
        PagePack.Entry e = new PagePack.Entry();
        e.path = path;
        e.statusLine = "HTTP/1.1 200 OK";
        e.status = 200;
        e.body = body.getBytes("UTF-8");
        return e;
    }

    static String cut(String s) { return s.length() > 70 ? s.substring(0, 70) : s; }

    public static void main(String[] a) throws Exception {
        int up = Integer.parseInt(a[0]);
        String[] files = { "/css/a.css", "/js/a1.js", "/js/a2.js", "/js/a3.js" };

        // ---- 1. a cold session, then the export the settings sheet writes for him
        File d1 = new File("packcold");
        deleteTree(d1);
        d1.mkdirs();
        LegacyTlsProxy p1 = proxyOn(up, d1);
        port = p1.start(); authSecret = p1.authSecret();
        String page = req("/");
        check("cold session: the page is the login form",
                page.startsWith("200") && page.contains("Frm_Password"), cut(page));
        for (String f : files) req(f);
        File mpk = new File("pack1.mpk");
        String exported = p1.exportStaticPages(mpk);
        check("the export wrote a pack", exported != null && mpk.length() > 0, String.valueOf(exported));
        p1.stop();

        List<PagePack.Entry> entries = PagePack.parse(new FileInputStream(mpk));
        StringBuilder list = new StringBuilder();
        boolean pageIn = false, allEtags = true;
        if (entries != null) for (PagePack.Entry e : entries) {
            list.append(e.path).append(' ').append(e.body == null ? -1 : e.body.length).append("B; ");
            if ("/".equals(e.path)) pageIn = true;
            if (e.etag == null) allEtags = false;
        }
        check("the pack parses with its four static files",
                entries != null && entries.size() == 4, list.toString().trim());
        check("the pack never carries the page", !pageIn, "no / entry");
        check("every packed file carries the modem's own ETag", allEtags, "etag on all four");

        // ---- 2. a fresh install with the pack inside: served from disk, no handshake
        File d2 = new File("packcache");
        deleteTree(d2);
        d2.mkdirs();
        LegacyTlsProxy p2 = proxyOn(up, d2);
        port = p2.start(); authSecret = p2.authSecret();
        String seeded = p2.seedPack(entries, "pack-A");
        check("the pack seeded the cache", seeded != null && seeded.startsWith("4 of 4 files"), String.valueOf(seeded));
        check("the pack id is recorded", "pack-A".equals(p2.packId()), String.valueOf(p2.packId()));
        DiskCache c2 = new DiskCache(d2);
        check("nothing put the page in the cache", c2.get("p:/") == null && c2.get("a:/") == null,
                "entries=" + c2.count());
        int[] before = p2.perfCounters();
        String js = req("/js/a1.js");
        int[] after = p2.perfCounters();
        check("a seeded file is served with no handshake at all", after[0] == before[0],
                "handshakes " + before[0] + " -> " + after[0]);
        check("it came from the disk cache", after[5] > before[5],
                "disk hits " + before[5] + " -> " + after[5]);
        check("the bytes are the pack's bytes",
                js.contains("var modem=1") && !js.contains("/*v2*/"), cut(js));

        // ---- 3. the check that a pack is still true: the modem's own validators, 304 keeps the pack
        String rv1 = p2.revalidatePack();
        check("the whole pack checks as current against the modem",
                rv1 != null && rv1.contains("4 current") && rv1.contains("0 replaced") && rv1.contains("0 failed"),
                String.valueOf(rv1));
        check("the packed bytes are still there after a 304",
                new String(c2.get("a:/js/a1.js").body, "UTF-8").contains("var modem=1"), "kept");

        // ---- 4. a file the app already fetched is never overwritten by the pack
        c2.put("a:/js/a2.js", "HTTP/1.1 200 OK", 200, new ArrayList<String[]>(), "fetched from the modem".getBytes("UTF-8"));
        String seeded2 = p2.seedPack(entries, "pack-B");
        check("seeding skips a slot the app already filled",
                "fetched from the modem".equals(new String(c2.get("a:/js/a2.js").body, "UTF-8")), "kept the fetched copy");
        check("seeding again over a full cache seeds nothing new, and still records the pack",
                seeded2 != null && seeded2.startsWith("0 of 4") && "pack-B".equals(p2.packId()), String.valueOf(seeded2));

        // ---- 5. a stale pack: the modem's files changed, so the packed bytes must go
        req("/switch-v2");
        String rv2 = p2.revalidatePack();
        check("every changed file is replaced, none kept",
                rv2 != null && rv2.contains("4 replaced") && rv2.contains("0 current"), String.valueOf(rv2));
        check("the cache now holds the modem's new bytes, not the pack's",
                new String(c2.get("a:/js/a1.js").body, "UTF-8").contains("/*v2*/"),
                cut(new String(c2.get("a:/js/a1.js").body, "UTF-8")));
        check("the replacement is logged with the sizes",
                AppLog.fullText().contains("replaced /js/a1.js:"), "log line");

        // ---- 6. a file the modem no longer serves is dropped, not kept
        req("/switch-gone");
        String rv3 = p2.revalidatePack();
        check("a file the modem no longer serves is dropped",
                rv3 != null && rv3.contains("1 dropped") && c2.get("a:/js/a3.js") == null, String.valueOf(rv3));

        // ---- 7. a pack that tries to carry the page, or the token file, seeds neither
        File d3 = new File("packhostile");
        deleteTree(d3);
        d3.mkdirs();
        LegacyTlsProxy p3 = proxyOn(up, d3);
        List<PagePack.Entry> hostile = new ArrayList<PagePack.Entry>();
        hostile.add(entry("/", "<html><body>stale login page</body></html>"));
        hostile.add(entry("/function_module/login_module/login_page/logintoken_lua.lua", "11111111"));
        hostile.add(entry("/js/a9.js", "var nine=9;"));
        String s3 = p3.seedPack(hostile, "pack-hostile");
        DiskCache c3 = new DiskCache(d3);
        check("a pack cannot seed the page or the token file",
                c3.get("p:/") == null
                        && c3.get("a:/function_module/login_module/login_page/logintoken_lua.lua") == null,
                String.valueOf(s3));
        check("the one static file in that pack did seed", c3.get("a:/js/a9.js") != null, "a9 present");

        // ---- 8. a file that is not a pack is refused whole, and a non-200 block is skipped
        File junk = new File("packjunk.mpk");
        PrintWriter w = new PrintWriter(new OutputStreamWriter(new FileOutputStream(junk), "UTF-8"));
        w.println("this is not a pack at all");
        w.println("==== path /js/a1.js");
        w.close();
        check("a file that is not a pack is refused whole",
                PagePack.parse(new FileInputStream(junk)) == null, "null");
        File partial = new File("packpartial.mpk");
        w = new PrintWriter(new OutputStreamWriter(new FileOutputStream(partial), "UTF-8"));
        w.println("#MPK1 page files");
        w.println("==== path /js/a5.js");
        w.println("status HTTP/1.1 503 Busy");
        w.println("body");
        w.println("6a73");
        w.println("==== path /js/a6.js");
        w.println("status HTTP/1.1 200 OK");
        w.println("body");
        w.println("6a73");
        w.println("#end");
        w.close();
        List<PagePack.Entry> pe = PagePack.parse(new FileInputStream(partial));
        check("a block that is not a 200 is skipped, the good one kept",
                pe != null && pe.size() == 1 && "/js/a6.js".equals(pe.get(0).path),
                pe == null ? "null" : pe.size() + " entries");

        // ---- 9. his firmware's real ETag: one string on every file, so it must not be trusted
        File d4 = new File("packshared");
        deleteTree(d4);
        d4.mkdirs();
        LegacyTlsProxy p4 = proxyOn(up, d4);
        List<PagePack.Entry> shared = new ArrayList<PagePack.Entry>();
        for (PagePack.Entry e : entries) {
            PagePack.Entry c = entry(e.path, new String(e.body, "UTF-8"));
            c.etag = "\"4b34b59dcd276dea8e3ac28626d62846\"";
            c.headers.add(new String[] { "ETag", c.etag });
            shared.add(c);
        }
        String s4 = p4.seedPack(shared, "pack-shared");
        check("a pack whose ETag is one string on every file still seeds",
                s4 != null && s4.startsWith("4 of 4 files"), String.valueOf(s4));
        req("/switch-shared");
        String rv4 = p4.revalidatePack();
        // a3 was dropped in the round above and the modem still 404s it, so three are replaced.
        check("a validator shared by every file is not trusted: the bytes decide",
                rv4 != null && rv4.contains("3 replaced") && rv4.contains("0 current"), String.valueOf(rv4));
        check("the shared-ETag pack was replaced with the modem's bytes",
                new String(new DiskCache(d4).get("a:/js/a1.js").body, "UTF-8").contains("/*v2*/"), "v2 bytes");
        check("the log says why it compared the bytes",
                AppLog.fullText().contains("the modem's ETag is the same on every file"), "log line");

        p2.stop();
        System.out.println(bad == 0 ? "ALL PAGE PACK TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }
}
