import com.ahmed.modemlogin.*;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.*;

/**
 * 2.3 measurements on a mock that behaves like the real firmware: HTTP/1.0 and the socket closed
 * after every response, so keep-alive can never work. Part A times each connector's handshake.
 * Part B times a page load for the 2.2 path against the 2.3 path.
 */
public class Perf23Test {

    static volatile int accepts, requests;
    static final int ASSETS = 20;
    static int up;

    public static void main(String[] a) throws Exception {
        up = Integer.parseInt(a[0]);
        startServer(up);
        Thread.sleep(700);
        System.out.println("=== A. handshake cost per connector (TLSv1, TLS_RSA_WITH_AES_256_CBC_SHA only) ===");
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new PlatformTlsConnector());
        cs.add(new RawTlsConnector());
        cs.add(new BcTlsConnector());
        for (TlsConnector c : cs) {
            long best = Long.MAX_VALUE;
            String detail = "";
            int ok = 0;
            for (int i = 0; i < 3; i++) {
                Socket raw = new Socket();
                long t0 = System.currentTimeMillis();
                try {
                    raw.connect(new InetSocketAddress("127.0.0.1", up), 5000);
                    TlsSession s = c.connect(raw, "127.0.0.1", up, "TLSv1",
                            new String[] { "TLS_RSA_WITH_AES_256_CBC_SHA" }, c.name().equals("RAW"));
                    long ms = System.currentTimeMillis() - t0;
                    detail = s.getProtocol() + " / " + s.getCipherSuite();
                    s.close();
                    ok++;
                    if (ms < best) best = ms;
                } catch (Exception e) {
                    detail = "FAILED " + e.getClass().getSimpleName() + ": " + e.getMessage();
                    try { raw.close(); } catch (Exception ignored) { }
                    break;
                }
            }
            System.out.println("  " + c.name() + ": " + (ok == 0 ? "no handshake" : "best " + best + " ms of " + ok)
                    + "  " + detail);
        }
        System.out.println("=== B. one page load: home + " + ASSETS + " assets, 6 in parallel, modem closes every response ===");
        runOld();
        runNew();
    }

    static void runOld() throws Exception {
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        OldProxy p = new OldProxy("127.0.0.1", up, 1, cs, new OldProxy.Listener() {
            public void onProxyError(int kind) { }
        });
        int port = p.start();
        p.prewarm();
        Thread.sleep(300);
        accepts = 0; requests = 0;
        long t0 = System.currentTimeMillis();
        String html = fetch(port, "/");
        List<String> as = assets(html);
        long t1 = System.currentTimeMillis();
        parallelFetch(port, as, 6);
        long t2 = System.currentTimeMillis();
        System.out.println("  2.2 path: page " + (t1 - t0) + " ms, all assets done " + (t2 - t0)
                + " ms, handshakes " + accepts + ", requests " + requests);
        p.stop();
        Thread.sleep(200);
    }

    static void runNew() throws Exception {
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new PlatformTlsConnector());
        cs.add(new RawTlsConnector());
        LegacyTlsProxy p = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
            public void onProxyError(int kind) { }
        });
        int port = p.start();
        p.prewarm();
        p.prefetchDashboard("test", "/");
        Thread.sleep(500);
        accepts = 0; requests = 0;
        p.beginPage();
        long t0 = System.currentTimeMillis();
        String html = fetch(port, "/");
        List<String> as = assets(html);
        long t1 = System.currentTimeMillis();
        parallelFetch(port, as, 6);
        long t2 = System.currentTimeMillis();
        int[] c1 = p.perfCounters();
        System.out.println("  2.3 path, first load: page " + (t1 - t0) + " ms, all assets done " + (t2 - t0)
                + " ms, handshakes " + accepts + ", requests " + requests + ", cache hits " + c1[2]);
        accepts = 0; requests = 0;
        p.beginPage();
        long t3 = System.currentTimeMillis();
        String html2 = fetch(port, "/");
        parallelFetch(port, assets(html2), 6);
        long t4 = System.currentTimeMillis();
        int[] c2 = p.perfCounters();
        System.out.println("  2.3 path, second load: " + (t4 - t3) + " ms, handshakes " + accepts
                + ", requests " + requests + ", cache hits " + (c2[2] - c1[2]));
        System.out.println("  connection: " + p.currentSpec());
        System.out.println("  --- perfReport ---");
        System.out.println(p.perfReport());
        p.stop();
    }

    static String fetch(int port, String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        String s = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        c.disconnect();
        return s;
    }

    static List<String> assets(String html) {
        List<String> out = new ArrayList<String>();
        int i = 0;
        while (true) {
            int j = html.indexOf("src=\"", i);
            if (j < 0) break;
            int k = html.indexOf('"', j + 5);
            out.add(html.substring(j + 5, k));
            i = k;
        }
        return out;
    }

    static void parallelFetch(final int port, List<String> paths, int width) throws Exception {
        ExecutorService ex = Executors.newFixedThreadPool(width);
        List<Future<?>> fs = new ArrayList<Future<?>>();
        for (final String p : paths) {
            fs.add(ex.submit(new Callable<Void>() {
                public Void call() throws Exception { fetch(port, p); return null; }
            }));
        }
        for (Future<?> f : fs) f.get();
        ex.shutdown();
    }

    // ---------------------------------------------------------------- mock firmware

    static void startServer(int port) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(new FileInputStream("srv.p12"), "changeit".toCharArray());
        KeyManagerFactory kmf = KeyManagerFactory.getInstance("SunX509");
        kmf.init(ks, "changeit".toCharArray());
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(kmf.getKeyManagers(), null, null);
        final SSLServerSocket ss = (SSLServerSocket) c.getServerSocketFactory().createServerSocket(port);
        ss.setEnabledProtocols(new String[] { "TLSv1" });
        ss.setEnabledCipherSuites(new String[] { "TLS_RSA_WITH_AES_256_CBC_SHA" });
        Thread t = new Thread(new Runnable() {
            public void run() {
                while (true) {
                    try {
                        final SSLSocket s = (SSLSocket) ss.accept();
                        accepts++;
                        Thread w = new Thread(new Runnable() {
                            public void run() { serve(s); }
                        });
                        w.setDaemon(true);
                        w.start();
                    } catch (Exception e) { return; }
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    static void serve(Socket s) {
        try {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.ISO_8859_1));
            String l = r.readLine();
            if (l == null) return;
            requests++;
            String path = l.split(" ")[1];
            int len = 0;
            String h;
            while ((h = r.readLine()) != null && !h.isEmpty()) {
                String lc = h.toLowerCase(Locale.ROOT);
                if (lc.startsWith("content-length:")) len = Integer.parseInt(h.substring(15).trim());
            }
            char[] bb = new char[len];
            int off = 0;
            while (off < len) {
                int k = r.read(bb, off, len - off);
                if (k < 0) break;
                off += k;
            }
            byte[] body;
            String ctype = "text/html";
            if (path.equals("/")) {
                StringBuilder b = new StringBuilder("<html><body>");
                for (int i = 1; i <= ASSETS; i++) b.append("<img src=\"/img").append(i).append(".png\">");
                b.append("</body></html>");
                body = b.toString().getBytes(StandardCharsets.ISO_8859_1);
            } else if (path.startsWith("/getpage.lua")) {
                Thread.sleep(1200);
                body = "<html><body>dashboard</body></html>".getBytes(StandardCharsets.ISO_8859_1);
            } else {
                body = new byte[2048];
                Arrays.fill(body, (byte) 0x42);
                ctype = "image/png";
            }
            String hd = "HTTP/1.0 200 OK\r\nContent-Type: " + ctype + "\r\nContent-Length: " + body.length
                    + "\r\n\r\n";
            out.write(hd.getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
            out.flush();
        } catch (Exception e) {
            // client went away
        } finally {
            try { s.close(); } catch (Exception ignored) { }
        }
    }
}
