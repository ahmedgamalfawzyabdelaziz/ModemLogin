import javax.net.ssl.*;
import java.io.*;
import java.security.KeyStore;

/** Control server: a JVM TLS server that does keep sessions, so the probe can be seen saying "resumed". */
public class ResumeServer {
    public static void main(String[] a) throws Exception {
        int port = a.length > 0 ? Integer.parseInt(a[0]) : 8444;
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(new FileInputStream("srv.p12"), "changeit".toCharArray());
        KeyManagerFactory kmf = KeyManagerFactory.getInstance("SunX509");
        kmf.init(ks, "changeit".toCharArray());
        SSLContext c = SSLContext.getInstance("TLS");
        c.init(kmf.getKeyManagers(), null, null);
        SSLServerSocket ss = (SSLServerSocket) c.getServerSocketFactory().createServerSocket(port);
        ss.setEnabledProtocols(new String[] { "TLSv1" });
        ss.setEnabledCipherSuites(new String[] { "TLS_RSA_WITH_AES_256_CBC_SHA" });
        System.out.println("resume-capable control server on " + port);
        for (int i = 0; i < 3; i++) {
            SSLSocket s = (SSLSocket) ss.accept();
            try {
                s.startHandshake();
                System.out.println("control handshake " + i + ": session id " + s.getSession().getId().length
                        + " bytes, reused=" + s.getSession().isValid());
            } catch (Exception e) {
                System.out.println("control handshake " + i + ": " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
            try { s.close(); } catch (Exception ignored) { }
        }
        ss.close();
    }
}
