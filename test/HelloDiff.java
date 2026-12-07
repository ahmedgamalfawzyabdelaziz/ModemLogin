import com.ahmed.modemlogin.*;
import java.io.*;
import java.net.*;
import java.util.*;

/** Captures the ClientHello that the raw probe sends and the one BC sends, and decodes both. */
public class HelloDiff {
  static final int PORT = 14470;

  static byte[] readN(InputStream in, int n) throws IOException {
    byte[] b = new byte[n]; int off = 0;
    while (off < n) { int r = in.read(b, off, n - off); if (r < 0) return null; off += r; }
    return b;
  }

  static String hx(int v) { String s = Integer.toHexString(v); return s.length() < 2 ? "0" + s : s; }

  static void dump(String label, byte[] hdr, byte[] body) {
    StringBuilder sb = new StringBuilder();
    for (byte x : hdr) sb.append(hx(x & 0xff));
    for (byte x : body) sb.append(hx(x & 0xff));
    String hex = sb.toString();
    System.out.println("---- " + label + " : record type " + (hdr[0] & 0xff) + ", record version 0x" + hx(hdr[1] & 0xff) + hx(hdr[2] & 0xff) + ", length " + body.length);
    for (int i = 0; i < hex.length(); i += 64) System.out.println("  " + hex.substring(i, Math.min(hex.length(), i + 64)));
    decode(body);
  }

  static void decode(byte[] b) {
    if (b[0] != 1) { System.out.println("  (not a ClientHello)"); return; }
    int hv = ((b[4] & 0xff) << 8) | (b[5] & 0xff);
    System.out.println("  handshake version 0x" + hx(hv >> 8) + hx(hv & 0xff));
    int sidLen = b[38] & 0xff;
    System.out.println("  session id length " + sidLen);
    int p = 39 + sidLen;
    int clen = ((b[p] & 0xff) << 8) | (b[p + 1] & 0xff);
    p += 2;
    StringBuilder cs = new StringBuilder();
    for (int i = 0; i < clen; i += 2) {
      int id = ((b[p + i] & 0xff) << 8) | (b[p + i + 1] & 0xff);
      cs.append(String.format("%04x ", id));
    }
    System.out.println("  cipher suites: " + (clen / 2) + " -> " + cs.toString().trim());
    p += clen;
    int compLen = b[p] & 0xff;
    p += 1;
    StringBuilder comp = new StringBuilder();
    for (int i = 0; i < compLen; i++) comp.append(b[p + i] & 0xff).append(' ');
    System.out.println("  compression: " + compLen + " -> " + comp.toString().trim());
    p += compLen;
    if (p >= b.length) { System.out.println("  extensions: NONE (no extensions field at all)"); return; }
    int extLen = ((b[p] & 0xff) << 8) | (b[p + 1] & 0xff);
    p += 2;
    System.out.println("  extensions: total " + extLen + " bytes, " + (extLen == 0 ? "(empty block)" : ""));
    int end = p + extLen;
    while (p + 4 <= end) {
      int type = ((b[p] & 0xff) << 8) | (b[p + 1] & 0xff);
      int len = ((b[p + 2] & 0xff) << 8) | (b[p + 3] & 0xff);
      System.out.println("    ext 0x" + String.format("%04x", type) + " len " + len + " " + extName(type));
      p += 4 + len;
    }
  }

  static String extName(int t) {
    switch (t) {
      case 0: return "server_name";
      case 10: return "supported_groups";
      case 11: return "ec_point_formats";
      case 13: return "signature_algorithms";
      case 23: return "extended_master_secret";
      case 35: return "session_ticket";
      case 65281: return "renegotiation_info";
      default: return "";
    }
  }

  public static void main(String[] a) throws Exception {
    final ServerSocket ss = new ServerSocket(PORT, 5, InetAddress.getByName("127.0.0.1"));
    final List<byte[][]> got = new ArrayList<byte[][]>();
    Thread t = new Thread(new Runnable() {
      public void run() {
        try {
          for (int i = 0; i < 2; i++) {
            Socket s = ss.accept();
            s.setSoTimeout(4000);
            byte[] hdr = readN(s.getInputStream(), 5);
            if (hdr == null) { s.close(); continue; }
            int len = ((hdr[3] & 0xff) << 8) | (hdr[4] & 0xff);
            byte[] body = readN(s.getInputStream(), len);
            got.add(new byte[][] { hdr, body });
            s.close();
          }
        } catch (Exception e) { }
      }
    });
    t.setDaemon(true); t.start();
    Thread.sleep(300);

    // 1. the hello our raw probe sends (TLSv1 record + TLSv1 handshake, no extensions)
    byte[] mine = RawProbe.buildHello("192.168.1.1", 0x0301, 0x0301, false);
    Socket s1 = new Socket("127.0.0.1", PORT);
    s1.getOutputStream().write(mine); s1.getOutputStream().flush();
    Thread.sleep(500);
    try { s1.close(); } catch (IOException ignored) { }

    // 2. the hello BC sends for TLSv1 with one suite
    BcTlsConnector bc = new BcTlsConnector();
    Socket s2 = new Socket("127.0.0.1", PORT);
    try {
      bc.connect(s2, "192.168.1.1", PORT, "TLSv1", new String[] { "TLS_RSA_WITH_AES_256_CBC_SHA" }, false);
    } catch (Exception e) {
      System.out.println("(BC connect ended as expected: " + e.getClass().getSimpleName() + ")");
    }
    try { s2.close(); } catch (IOException ignored) { }

    Thread.sleep(700);
    for (int i = 0; i < got.size(); i++) dump(i == 0 ? "RAW PROBE HELLO" : "BOUNCYCASTLE HELLO (TLSv1, 1 suite)", got.get(i)[0], got.get(i)[1]);
    ss.close();
  }
}
