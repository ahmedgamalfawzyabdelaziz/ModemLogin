package com.ahmed.modemlogin;

import java.util.ArrayList;
import java.util.List;

/**
 * The whole path on the mock with the single serial connection: the first page, then the audit,
 * page by page, timed. The mock answers HTTP/1.0 and closes after every response, which is what the
 * modem does, so these are the numbers the serial design has to live with.
 */
public class SerialAuditTest {
    public static void main(String[] a) throws Exception {
        int up = Integer.parseInt(a[0]);

        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        LegacyTlsProxy p = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
            public void onProxyError(int kind) { System.out.println("   [proxy error kind=" + kind + "]"); }
        });
        int port = p.start();
        System.out.println("proxy on 127.0.0.1:" + port + ", upstream " + up + ", pool limit " + p.poolLimit());

        long t0 = System.currentTimeMillis();
        LegacyTlsProxy.Page first = p.readPage("/");
        long t1 = System.currentTimeMillis();
        System.out.println("first page: ok=" + first.ok() + ", " + (t1 - t0) + " ms, body "
                + (first.body == null ? 0 : first.body.length()) + " chars");

        long a0 = System.currentTimeMillis();
        SettingsAudit.Result r = SettingsAudit.run(p, "admin");
        long a1 = System.currentTimeMillis();
        System.out.println("audit wall time: " + (a1 - a0) + " ms for " + r.readCount + " page(s) read, "
                + r.unread.size() + " unread, values=" + r.values.size() + ", items=" + r.items.size()
                + (r.timedOut ? ", STOPPED ON THE TIME BUDGET" : ""));
        for (String u : r.unread) System.out.println("  unread: " + u);

        int[] c = p.perfCounters();
        System.out.println("counters: handshakes=" + c[0] + " requests=" + c[1] + " cache hits=" + c[2]
                + " page handshakes=" + c[3] + " disk hits=" + c[5]);
        p.stop();
    }
}
