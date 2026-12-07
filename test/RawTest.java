import com.ahmed.modemlogin.*;
import java.io.*;
import java.net.*;

/** Proves the hand-written TLS 1.0 client: handshake, GET, POST, and a second connection.
 *  The mock modem closes after one request, so each request gets its own TLS connection. args: port */
public class RawTest {
  static String req(TlsSession s, String text) throws Exception {
    s.getOutputStream().write(text.getBytes("US-ASCII"));
    s.getOutputStream().flush();
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    InputStream in = s.getInputStream();
    byte[] b = new byte[4096];
    try {
      int r;
      while ((r = in.read(b)) > 0) buf.write(b, 0, r);
    } catch (IOException closed) { }
    return new String(buf.toByteArray(), "ISO-8859-1");
  }

  static TlsSession open(int port) throws Exception {
    Socket raw = new Socket();
    raw.connect(new InetSocketAddress("127.0.0.1", port), 5000);
    raw.setSoTimeout(5000);
    return new RawTlsConnector().connect(raw, "127.0.0.1", port, "TLSv1", new String[0], false);
  }

  public static void main(String[] a) throws Exception {
    int port = Integer.parseInt(a[0]);

    TlsSession s = open(port);
    System.out.println("1) handshake: " + s.getProtocol() + " / " + s.getCipherSuite());
    String r1 = req(s, "GET /index.html HTTP/1.0\r\nHost: modem\r\n\r\n");
    System.out.println("   GET /index.html -> " + first(r1));
    System.out.println("   body: " + body(r1));
    s.close();

    TlsSession s2 = open(port);
    System.out.println("2) handshake: " + s2.getProtocol() + " / " + s2.getCipherSuite());
    String r2 = req(s2, "POST /post HTTP/1.0\r\nHost: modem\r\nContent-Length: 10\r\n\r\nuser=x&k=v");
    System.out.println("   POST /post -> " + first(r2));
    System.out.println("   body: " + body(r2));
    s2.close();

    TlsSession s3 = open(port);
    System.out.println("3) second connection: " + s3.getProtocol() + " / " + s3.getCipherSuite());
    String r3 = req(s3, "GET /r1 HTTP/1.0\r\nHost: modem\r\n\r\n");
    System.out.println("   GET /r1 -> " + first(r3));
    s3.close();
  }

  static String first(String r) {
    int i = r.indexOf("\r\n");
    return i < 0 ? "(no status line)" : r.substring(0, i);
  }

  static String body(String r) {
    int i = r.indexOf("\r\n\r\n");
    return i < 0 ? "(none)" : r.substring(i + 4).trim();
  }
}
