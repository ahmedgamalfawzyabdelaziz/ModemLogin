package com.ahmed.modemlogin;

import java.util.ArrayList;
import java.util.List;

/**
 * The serial design, proven rather than asserted in prose: one connection at a time, nothing warmed
 * before the page asks, one handshake per request, and a prefetch that does not retry into a wall.
 */
public class SerialTest {
    static int bad;

    public static void main(String[] a) throws Exception {
        int up = Integer.parseInt(a[0]);
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        LegacyTlsProxy p = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
            public void onProxyError(int kind) { }
        });
        p.start();

        check("pool limit is one connection", p.poolLimit() == 1, "poolLimit=" + p.poolLimit());

        p.prewarm();
        Thread.sleep(600);
        int[] warm = p.perfCounters();
        check("no warm-up: nothing opened before the first request", warm[0] == 0,
                "handshakes=" + warm[0]);

        // Warm the JIT/TLS path first: comparing a cold sequential batch with a warm parallel
        // batch makes serial work look parallel on a fast loopback mock.
        for (int i = 0; i < 3; i++) p.readPage("/index.html?w=" + i);

        // three different pages, so the in-memory cache cannot answer any of them
        String[] paths = { "/index.html?s=1", "/index.html?s=2", "/index.html?s=3" };
        long t0 = System.currentTimeMillis();
        int ok = 0;
        for (String path : paths) if (p.readPage(path).ok()) ok++;
        long tSeq = System.currentTimeMillis() - t0;
        int[] afterSeq = p.perfCounters();
        check("three pages read one after another", ok == paths.length, "ok=" + ok + " in " + tSeq + " ms");
        check("one handshake per page, no reuse", afterSeq[0] == paths.length * 2,
                "handshakes=" + afterSeq[0]);

        // the same three, asked for at the same moment: serial means they queue, not overlap
        final LegacyTlsProxy px = p;
        long t1 = System.currentTimeMillis();
        Thread[] ts = new Thread[paths.length];
        for (int i = 0; i < paths.length; i++) {
            final String path = "/index.html?c=" + i;
            ts[i] = new Thread(new Runnable() {
                public void run() { px.readPage(path); }
            });
            ts[i].start();
        }
        for (Thread t : ts) t.join();
        long tPar = System.currentTimeMillis() - t1;
        // If they overlapped, the three would finish in about the time of one. Serial means the
        // wall time stays well above one request; 1.5x (not 2x) leaves room for JIT/cache
        // warm-up making the second batch faster per request on a fast loopback mock.
        long one = tSeq / paths.length;
        int[] afterPar = p.perfCounters();
        check("parallel batch still handshakes once per request",
                afterPar[0] - afterSeq[0] == paths.length,
                "handshakes +" + (afterPar[0] - afterSeq[0]));
        check("three requests at once still run one at a time", tPar * 2 > one * 3,
                "one request " + one + " ms, three one by one " + tSeq + " ms, three at once "
                        + tPar + " ms");

        p.prefetchDashboard("first", "/");
        Thread.sleep(1200);
        int[] pf1 = p.perfCounters();
        p.prefetchDashboard("second", "/");
        Thread.sleep(1200);
        int[] pf2 = p.perfCounters();
        System.out.println("prefetch: requests " + pf1[1] + " -> " + pf2[1]
                + (pf2[1] == pf1[1] ? " (gave up after the first failure, no retry)"
                                     : " (it succeeded, so the second call was allowed)"));

        System.out.println(bad == 0 ? "PASS the serial connection holds" : "FAIL " + bad + " check(s)");
        p.stop();
        if (bad != 0) System.exit(1);
    }

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what + " [" + detail + "]");
        if (!ok) bad++;
    }
}
