package com.ahmed.modemlogin;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** The platform TLS stack (Conscrypt on Android) with a private, trust-all SSLContext. */
public class PlatformTlsConnector implements TlsConnector {
    private final SSLSocketFactory factory;

    public PlatformTlsConnector() throws Exception {
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[] { new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String a) { }
            public void checkServerTrusted(X509Certificate[] c, String a) { }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        } }, new SecureRandom());
        factory = ctx.getSocketFactory();
    }

    public String name() { return "Platform"; }

    /**
     * Whether this platform's TLS stack still offers TLSv1 at all. Android 16 removed it, so on
     * those devices the platform connector is not a faster path that happens to fail, it is not a
     * path: asking once at start is enough, and the raw client is the connection.
     */
    static boolean supportsTlsV1() {
        Boolean known = tlsV1;
        if (known != null) return known.booleanValue();
        boolean ok = false;
        SSLSocket probe = null;
        try {
            // Ask a real socket, not the provider's static list: this is the same list connect()
            // checks, and it is the one the platform policy has already been applied to.
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[] { new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) { }
                public void checkServerTrusted(X509Certificate[] c, String a) { }
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            } }, new SecureRandom());
            probe = (SSLSocket) ctx.getSocketFactory().createSocket();
            ok = hasTlsV1(probe.getSupportedProtocols());
        } catch (Throwable ignored) {
            // no answer means no promise: treat it as absent
        } finally {
            if (probe != null) try { probe.close(); } catch (IOException ignored) { }
        }
        tlsV1 = Boolean.valueOf(ok);
        return ok;
    }

    /** The decision itself, on a protocol list, so it can be tested without an Android 16 phone. */
    static boolean hasTlsV1(String[] protocols) {
        if (protocols == null) return false;
        for (String p : protocols) if ("TLSv1".equals(p)) return true;
        return false;
    }

    private static volatile Boolean tlsV1;

    public String[] supportedSuites() { return factory.getSupportedCipherSuites(); }

    public TlsSession connect(Socket raw, String host, int port, String protocol, String[] suites, boolean bare) throws IOException {
        if (bare) throw new IOException("the platform stack always sends extensions");
        final SSLSocket s = (SSLSocket) factory.createSocket(raw, host, port, true);
        if (!Arrays.asList(s.getSupportedProtocols()).contains(protocol))
            throw new IOException("protocol not supported by platform: " + protocol);
        s.setEnabledProtocols(new String[] { protocol });
        List<String> sup = Arrays.asList(s.getSupportedCipherSuites());
        List<String> use = new ArrayList<String>();
        for (String c : suites) if (sup.contains(c)) use.add(c);
        if (use.isEmpty()) throw new IOException("no matching cipher suites on platform");
        s.setEnabledCipherSuites(use.toArray(new String[0]));
        s.startHandshake();
        return new TlsSession() {
            public InputStream getInputStream() { try { return s.getInputStream(); } catch (IOException e) { throw new RuntimeException(e); } }
            public OutputStream getOutputStream() { try { return s.getOutputStream(); } catch (IOException e) { throw new RuntimeException(e); } }
            public String getProtocol() { return s.getSession().getProtocol(); }
            public String getCipherSuite() { return s.getSession().getCipherSuite(); }
            public void close() throws IOException { s.close(); }
        };
    }
}
