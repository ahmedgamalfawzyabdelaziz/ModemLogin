import com.ahmed.modemlogin.*;
import java.io.*;
import java.util.*;

/**
 * 2.4: what the disk cache is worth across a restart. Cold start one pays for everything, cold
 * start two should pay for nothing, and a warm load in the same run should pay nothing either.
 * The mock behaves like the firmware: HTTP/1.0, the socket closed after every response.
 */
public class Perf24Test {

    static int up;
    static int port;
    static File dir;
    static LegacyTlsProxy proxy;

    public static void main(String[] a) throws Exception {
        up = Integer.parseInt(a[0]);
        dir = new File(a[1]);
        deleteTree(dir);
        Perf23Test.startServer(up);
        Thread.sleep(700);

        System.out.println("=== 2.4 disk cache across restarts (mock: HTTP/1.0, socket closed per response) ===");
        round("cold start 1, empty cache ", false);
        round("cold start 2, new process ", false);
        round("warm load, same process  ", true);
        System.out.println("  cache on disk: " + new DiskCache(dir).describe());
        if (proxy != null) proxy.stop();
        System.exit(0);
    }

    static void round(String label, boolean reuse) throws Exception {
        if (!reuse || proxy == null) {
            if (proxy != null) proxy.stop();
            List<TlsConnector> cs = new ArrayList<TlsConnector>();
            cs.add(new PlatformTlsConnector());
            cs.add(new RawTlsConnector());
            cs.add(new BcTlsConnector());
            proxy = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
                public void onProxyError(int kind) { }
            });
            proxy.setDiskCache(new DiskCache(dir));
            port = proxy.start();
            proxy.prewarm();
            Thread.sleep(300);
        }
        Perf23Test.accepts = 0;
        Perf23Test.requests = 0;
        proxy.beginPage();
        long t0 = System.currentTimeMillis();
        String html = Perf23Test.fetch(port, "/");
        List<String> as = Perf23Test.assets(html);
        long t1 = System.currentTimeMillis();
        Perf23Test.parallelFetch(port, as, 6);
        long t2 = System.currentTimeMillis();
        int[] c = proxy.perfCounters();
        System.out.println("  " + label + ": page " + (t1 - t0) + " ms, all done " + (t2 - t0)
                + " ms, handshakes " + Perf23Test.accepts + ", requests " + Perf23Test.requests
                + ", memory hits " + c[2] + ", disk hits " + c[5]
                + ", assets " + as.size());
        if (!reuse) {
            proxy.stop();
            proxy = null;
        }
    }

    static void deleteTree(File f) {
        File[] fs = f.listFiles();
        if (fs != null) for (File k : fs) deleteTree(k);
        f.delete();
    }
}
