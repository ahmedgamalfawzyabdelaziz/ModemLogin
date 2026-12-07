import java.io.*;
import java.net.*;

/**
 * A mock modem with the bug the real one has: it refuses any ClientHello whose cipher-suite list is
 * longer than maxSuites, answering alert(40) handshake_failure before looking at the suites.
 * args: listenPort backendPort maxSuites
 */
public class FussyServer {
  static byte[] readN(InputStream in, int n) throws IOException {
    byte[] b = new byte[n]; int off = 0;
    while (off < n) { int r = in.read(b, off, n - off); if (r < 0) return null; off += r; }
    return b;
  }

  public static void main(String[] a) throws Exception {
    final int listen = Integer.parseInt(a[0]), backend = Integer.parseInt(a[1]), max = Integer.parseInt(a[2]);
    ServerSocket ss = new ServerSocket(listen, 50, InetAddress.getByName("127.0.0.1"));
    System.out.println("fussy modem on " + listen + " -> backend " + backend + ", maxSuites=" + max);
    while (true) {
      final Socket c = ss.accept();
      Thread t = new Thread(new Runnable() {
        public void run() {
          try {
            c.setSoTimeout(8000);
            InputStream in = c.getInputStream();
            byte[] hdr = readN(in, 5);
            if (hdr == null) { c.close(); return; }
            int len = ((hdr[3] & 0xff) << 8) | (hdr[4] & 0xff);
            byte[] body = readN(in, len);
            int count = -1;
            if (hdr[0] == 22 && body != null && body.length > 40 && body[0] == 1) {
              int sidLen = body[38] & 0xff;
              int p = 39 + sidLen;
              count = (((body[p] & 0xff) << 8) | (body[p + 1] & 0xff)) / 2;
            }
            if (count < 0) { c.close(); return; }
            if (count > max) {
              System.out.println("  rejected: ClientHello with " + count + " suites");
              OutputStream o = c.getOutputStream();
              o.write(new byte[] { 0x15, 0x03, 0x01, 0x00, 0x02, 0x02, 0x28 });
              o.flush();
              c.close();
              return;
            }
            System.out.println("  accepted: ClientHello with " + count + " suites");
            final Socket b = new Socket("127.0.0.1", backend);
            OutputStream bo = b.getOutputStream();
            bo.write(hdr); bo.write(body); bo.flush();
            Thread up = new Thread(new Runnable() { public void run() {
              try { copy(c.getInputStream(), b.getOutputStream()); } catch (IOException e) { }
              try { b.close(); } catch (IOException e) { }
            }});
            up.start();
            try { copy(b.getInputStream(), c.getOutputStream()); } catch (IOException e) { }
            try { c.close(); } catch (IOException e) { }
          } catch (Exception e) { }
        }
      });
      t.setDaemon(true); t.start();
    }
  }

  static void copy(InputStream in, OutputStream out) throws IOException {
    byte[] buf = new byte[4096]; int r;
    while ((r = in.read(buf)) > 0) { out.write(buf, 0, r); out.flush(); }
  }
}
