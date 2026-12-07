import com.ahmed.modemlogin.*;
import java.util.*;

/** Cached-path timing against the mock: one exact combination vs the short-list probe. */
public class TimingTest {
  public static void main(String[] a) throws Exception {
    int port = Integer.parseInt(a[0]);
    List<TlsConnector> cs = new ArrayList<TlsConnector>();
    cs.add(new RawTlsConnector()); cs.add(new BcTlsConnector()); cs.add(new PlatformTlsConnector());
    long t0 = System.currentTimeMillis();
    TlsProbe.Selection s = TlsProbe.quickFirst(cs, "127.0.0.1", port);
    long t1 = System.currentTimeMillis();
    System.out.println("quickFirst (probe + tunnel check): " + (t1 - t0) + " ms -> " + s.describe());
    String spec = TlsProbe.spec(s);
    System.out.println("spec: " + spec);
    for (int i = 0; i < 3; i++) {
      long a0 = System.currentTimeMillis();
      TlsProbe.Selection h = TlsProbe.byHint(cs, "127.0.0.1", port, spec);
      long a1 = System.currentTimeMillis();
      System.out.println("byHint (cached, handshake only): " + (a1 - a0) + " ms -> " + h.describe());
    }
  }
}
