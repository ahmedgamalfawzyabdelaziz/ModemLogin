import com.ahmed.modemlogin.*;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;

/**
 * Before/after timing on a keep-alive mock modem.
 * Old = the 2.0 proxy (connection per request), New = the 2.1 proxy (pool + keep-alive + asset cache).
 */
public class PerfTest {

    static volatile int accepts, requests;
    static final int ASSETS = 8;
    static int up;

    public static void main(String[] a) throws Exception {
        up = Integer.parseInt(a[0]);
        startServer(up);
        Thread.sleep(600);
        runOld();
        runNew();
    }

    // ---------------------------------------------------------------- mock modem (keep-alive)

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
        System.out.println("keep-alive mock up on " + port + " (TLSv1 / AES-256-CBC)");
    }

    static void serve(Socket s) {
        try {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.ISO_8859_1));
            while (true) {
                String l = r.readLine();
                if (l == null || l.isEmpty()) break;
                requests++;
                String path = l.split(" ")[1];
                int len = 0;
                boolean close = false;
                String h;
                while ((h = r.readLine()) != null && !h.isEmpty()) {
                    String lc = h.toLowerCase(Locale.ROOT);
                    if (lc.startsWith("content-length:")) len = Integer.parseInt(h.substring(15).trim());
                    if (lc.startsWith("connection:") && lc.contains("close")) close = true;
                }
                char[] bb = new char[len];
                int off = 0;
                while (off < len) {
                    int k = r.read(bb, off, len - off);
                    if (k < 0) break;
                    off += k;
                }
                byte[] body;
                String ctype;
                String extra = "Cache-Control: max-age=600\r\n";
                if (path.equals("/")) {
                    StringBuilder b = new StringBuilder("<html><head>");
                    for (int i = 1; i <= ASSETS; i++) {
                        String ext = i <= 2 ? ".css" : i <= 4 ? ".js" : i <= 6 ? ".png" : i == 7 ? ".ico" : ".svg";
                        b.append("<link rel=\"stylesheet\" href=\"/a").append(i).append(ext).append("\">");
                    }
                    b.append("</head><body>mock modem home</body></html>");
                    body = b.toString().getBytes(StandardCharsets.ISO_8859_1);
                    ctype = "text/html; charset=utf-8";
                    extra = "Cache-Control: no-store\r\n";
                } else if (path.endsWith(".css")) {
                    body = ("body{color:#222}/*" + path + "*/").getBytes(StandardCharsets.ISO_8859_1);
                    ctype = "text/css";
                } else if (path.endsWith(".js")) {
                    body = ("var p='" + path + "';").getBytes(StandardCharsets.ISO_8859_1);
                    ctype = "application/x-javascript";
                } else {
                    body = new byte[2048];
                    Arrays.fill(body, (byte) 0x41);
                    ctype = "image/png";
                }
                boolean shut = close || System.getProperty("close") != null;
                String hd = "HTTP/1.1 200 OK\r\nContent-Type: " + ctype + "\r\n" + extra
                        + "Content-Length: " + body.length + "\r\n"
                        + (shut ? "Connection: close\r\n" : "Connection: keep-alive\r\n") + "\r\n";
                out.write(hd.getBytes(StandardCharsets.ISO_8859_1));
                out.write(body);
                out.flush();
                if (shut) break;
            }
        } catch (Exception e) {
            // client went away
        } finally {
            try { s.close(); } catch (Exception ignored) { }
        }
    }

    // ---------------------------------------------------------------- page fetch through a proxy

    static String fetch(int port, String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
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
            int j = html.indexOf("href=\"", i);
            if (j < 0) break;
            int k = html.indexOf('"', j + 6);
            out.add(html.substring(j + 6, k));
            i = k;
        }
        return out;
    }

    static void runOld() throws Exception {
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        OldProxy p = new OldProxy("127.0.0.1", up, 1, cs, new OldProxy.Listener() {
            public void onProxyError(int kind) { }
        });
        int port = p.start();
        p.prewarm();
        Thread.sleep(400);
        accepts = 0; requests = 0;
        long t0 = System.currentTimeMillis();
        String html = fetch(port, "/");
        List<String> as = assets(html);
        for (String s : as) fetch(port, s);
        long t1 = System.currentTimeMillis();
        int acc1 = accepts, req1 = requests;
        long t2 = System.currentTimeMillis();
        for (String s : as) fetch(port, s);
        long t3 = System.currentTimeMillis();
        System.out.println("OLD  page load: " + (t1 - t0) + " ms, upstream handshakes " + acc1
                + ", requests " + req1 + " (" + as.size() + " assets)");
        System.out.println("OLD  second asset round: " + (t3 - t2) + " ms, extra handshakes " + (accepts - acc1)
                + ", cache hits 0 (no cache in 2.0)");
        p.stop();
        Thread.sleep(200);
    }

    static void runNew() throws Exception {
        List<TlsConnector> cs = new ArrayList<TlsConnector>();
        cs.add(new RawTlsConnector());
        LegacyTlsProxy p = new LegacyTlsProxy("127.0.0.1", up, 1, cs, new LegacyTlsProxy.Listener() {
            public void onProxyError(int kind) { }
        });
        int port = p.start();
        long w0 = System.currentTimeMillis();
        p.prewarm();
        Thread.sleep(600);
        long w1 = System.currentTimeMillis();
        int warmHandshakes = p.perfCounters()[0];
        accepts = 0; requests = 0;
        p.beginPage();
        long t0 = System.currentTimeMillis();
        String html = fetch(port, "/");
        List<String> as = assets(html);
        for (String s : as) fetch(port, s);
        long t1 = System.currentTimeMillis();
        int[] c1 = p.perfCounters();
        int acc1 = accepts, req1 = requests;
        p.beginPage();
        long t2 = System.currentTimeMillis();
        for (String s : as) fetch(port, s);
        long t3 = System.currentTimeMillis();
        int[] c2 = p.perfCounters();
        System.out.println("NEW  warm-up: " + (w1 - w0) + " ms, " + warmHandshakes + " handshakes opened ahead of the page");
        System.out.println("NEW  page load: " + (t1 - t0) + " ms, upstream handshakes " + acc1
                + " (page window " + c1[3] + "), requests " + req1 + ", first byte " + c1[4] + " ms");
        System.out.println("NEW  second asset round: " + (t3 - t2) + " ms, extra handshakes " + (accepts - acc1)
                + ", cache hits " + (c2[2] - c1[2]) + " of " + as.size());
        System.out.println("NEW  counters " + Arrays.toString(c2) + " = {handshakes, requests, cache hits, page handshakes, ttfb ms}");
        System.out.println("--- perfReport() ---");
        System.out.println(p.perfReport());
        p.stop();
    }
}
