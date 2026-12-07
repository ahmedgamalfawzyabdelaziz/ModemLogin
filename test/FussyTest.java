import com.ahmed.modemlogin.*;
import java.io.*;
import java.net.*;
import java.util.*;

/** The regression test for the cipher-list-length bug. args: fussyPort */
public class FussyTest {
  public static void main(String[] a) throws Exception {
    int port = Integer.parseInt(a[0]);
    List<TlsConnector> cs = new ArrayList<TlsConnector>();
    BcTlsConnector bc = new BcTlsConnector();
    cs.add(bc);
    String[] full = TlsProbe.suitesForProtocol(bc, "TLSv1");
    System.out.println("OLD behaviour: full TLSv1 list of " + full.length + " suites");
    Socket raw = new Socket();
    try {
      raw.connect(new InetSocketAddress("127.0.0.1", port), 4000);
      raw.setSoTimeout(4000);
      TlsSession s = bc.connect(raw, "127.0.0.1", port, "TLSv1", full, false);
      System.out.println("  UNEXPECTED: full list worked, suite " + s.getCipherSuite());
      s.close();
    } catch (Exception e) {
      System.out.println("  rejected as expected: " + e);
    } finally { try { raw.close(); } catch (IOException ignored) { } }

    System.out.println("NEW behaviour: quickFirst with short lists");
    TlsProbe.Selection sel = TlsProbe.quickFirst(cs, "127.0.0.1", port);
    System.out.println("  connected: " + sel.describe());
    System.out.println("  winning list length: " + sel.listLength + ", shape: " + (sel.bare ? "no-ext" : "normal"));
  }
}
