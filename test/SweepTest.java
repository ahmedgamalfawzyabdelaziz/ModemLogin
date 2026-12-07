import com.ahmed.modemlogin.*;
import java.io.*;
import java.net.*;
import java.util.*;

/** args: upstreamPort. Runs the real probe code against the mock modem. */
public class SweepTest {
  public static void main(String[] a) throws Exception {
    int up = Integer.parseInt(a[0]);
    List<TlsConnector> cs = new ArrayList<TlsConnector>();
    BcTlsConnector bc = new BcTlsConnector();
    cs.add(bc);
    System.out.println("BC suites: implementable=" + bc.supportedSuites().length
        + " known=" + bc.allSuites().size() + " notImplementable=" + bc.notImplementable().size());
    System.out.println("notImplementable sample: " + bc.notImplementable().subList(0, Math.min(6, bc.notImplementable().size())));
    System.out.println("TLSv1 suite list size: " + TlsProbe.suitesForProtocol(bc, "TLSv1").length);
    System.out.println("--- bare ClientHello single suite (3DES) ---");
    Socket raw = new Socket();
    try {
      raw.connect(new InetSocketAddress("127.0.0.1", up), 4000);
      raw.setSoTimeout(4000);
      TlsSession s = bc.connectOne(raw, "TLSv1", 0x000A, true);
      System.out.println("bare OK: " + s.getCipherSuite());
      s.close();
    } catch (Exception e) {
      System.out.println("bare FAILED: " + e);
    } finally { try { raw.close(); } catch (IOException ignored) { } }
    System.out.println("--- first() ---");
    TlsProbe.Selection sel = TlsProbe.first(cs, "127.0.0.1", up);
    System.out.println(sel.describe());
    System.out.println("--- fullReport() ---");
    TlsProbe.budgetMs = 25000;
    long t0 = System.currentTimeMillis();
    String rep = TlsProbe.fullReport(cs, "127.0.0.1", up, 1, new TlsProbe.Progress() {
      public void step(String t) { System.out.println("[progress] " + t); }
    });
    System.out.println(rep);
    System.out.println("[report took " + (System.currentTimeMillis() - t0) + " ms]");
  }
}
