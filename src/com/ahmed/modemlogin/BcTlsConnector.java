package com.ahmed.modemlogin;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bouncycastle.tls.CertificateRequest;
import org.bouncycastle.tls.CipherSuite;
import org.bouncycastle.tls.DefaultTlsClient;
import org.bouncycastle.tls.ProtocolVersion;
import org.bouncycastle.tls.TlsAuthentication;
import org.bouncycastle.tls.TlsClientProtocol;
import org.bouncycastle.tls.TlsCredentials;
import org.bouncycastle.tls.TlsServerCertificate;
import org.bouncycastle.tls.TlsUtils;
import org.bouncycastle.tls.crypto.TlsCrypto;
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto;

/**
 * BouncyCastle's low-level TLS client (org.bouncycastle.tls), not the JSSE layer.
 * It is used directly, so it never reads jdk.tls.disabledAlgorithms, registers no provider and
 * changes nothing global. Server certificates are not validated (the modem is self-signed).
 *
 * Every cipher suite constant BC knows is kept, together with whether BC can actually build it.
 * RC4, DES and the export suites are constants only: BC has no implementation for them, and the
 * diagnostics screen lists them as such instead of pretending they were offered.
 */
public final class BcTlsConnector implements TlsConnector {
    private final TlsCrypto crypto = new BcTlsCrypto(new SecureRandom());
    private final LinkedHashMap<String, Integer> all = new LinkedHashMap<String, Integer>();
    private final LinkedHashMap<String, Integer> usable = new LinkedHashMap<String, Integer>();
    private final List<String> unusable = new ArrayList<String>();

    public BcTlsConnector() throws Exception {
        for (Field f : CipherSuite.class.getFields()) {
            if (!Modifier.isStatic(f.getModifiers()) || f.getType() != int.class) continue;
            String n = f.getName();
            if (!n.startsWith("TLS_") || !n.contains("_WITH_")) continue;
            if (all.containsKey(n)) continue;
            int id = f.getInt(null);
            all.put(n, id);
            if (canBuild(id)) usable.put(n, id); else unusable.add(n);
        }
    }

    private boolean canBuild(int id) {
        try {
            return TlsUtils.isSupportedCipherSuite(crypto, id);
        } catch (Throwable t) {
            return false;
        }
    }

    /** BouncyCastle version shipped in this build, read from the jar manifest by build.sh. */
    public static String version() {
        return "BouncyCastle " + BcVersion.V;
    }

    public String name() { return "BC"; }

    /** Suites BC can really build. */
    public String[] supportedSuites() { return usable.keySet().toArray(new String[0]); }

    /** Every TLS_*_WITH_* constant BC defines, whether or not it can build it. */
    public List<String> allSuites() { return new ArrayList<String>(all.keySet()); }

    /** Suites that are only constants in BC: no RC4, no DES, no export or NULL ciphers. */
    public List<String> notImplementable() { return unusable; }

    public Integer idOf(String name) { return all.get(name); }

    public String suiteName(int id) {
        for (Map.Entry<String, Integer> e : all.entrySet()) if (e.getValue() == id) return e.getKey();
        return "0x" + Integer.toHexString(id);
    }

    private static ProtocolVersion version(String p) throws IOException {
        if (p.equals("TLSv1.2")) return ProtocolVersion.TLSv12;
        if (p.equals("TLSv1.1")) return ProtocolVersion.TLSv11;
        if (p.equals("TLSv1")) return ProtocolVersion.TLSv10;
        if (p.equals("SSLv3")) return ProtocolVersion.SSLv3;
        throw new IOException("unknown protocol " + p);
    }

    public TlsSession connect(Socket raw, String host, int port, String protocol, String[] suites, boolean bare)
            throws IOException {
        List<Integer> ids = new ArrayList<Integer>();
        for (String s : suites) {
            Integer i = all.get(s);
            if (i != null) ids.add(i);
        }
        if (ids.isEmpty()) throw new IOException("no matching cipher suites in BC");
        int[] arr = new int[ids.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = ids.get(i);
        return handshake(raw, protocol, arr, bare);
    }

    /** One suite only: used by the diagnostics sweep to find the single suite the modem accepts. */
    public TlsSession connectOne(Socket raw, String protocol, int suiteId, boolean bare) throws IOException {
        return handshake(raw, protocol, new int[] { suiteId }, bare);
    }

    private TlsSession handshake(Socket raw, final String protocol, final int[] arr, final boolean bare)
            throws IOException {
        final ProtocolVersion v = version(protocol);
        final TlsClientProtocol proto = new TlsClientProtocol(raw.getInputStream(), raw.getOutputStream());
        final int[] chosen = new int[1];
        DefaultTlsClient client = new DefaultTlsClient(crypto) {
            protected ProtocolVersion[] getSupportedVersions() { return v.only(); }
            public int[] getCipherSuites() { return arr; }
            public Hashtable getClientExtensions() throws IOException {
                if (!bare) return super.getClientExtensions();
                return null; // bare ClientHello: no SNI, no groups, no signature algorithms, no ALPN
            }
            public TlsAuthentication getAuthentication() {
                return new TlsAuthentication() {
                    public void notifyServerCertificate(TlsServerCertificate c) { }
                    public TlsCredentials getClientCredentials(CertificateRequest r) { return null; }
                };
            }
            public void notifyHandshakeComplete() throws IOException {
                super.notifyHandshakeComplete();
                chosen[0] = context.getSecurityParametersConnection().getCipherSuite();
            }
        };
        proto.connect(client);
        final String sn = suiteName(chosen[0]);
        return new TlsSession() {
            public InputStream getInputStream() { return proto.getInputStream(); }
            public OutputStream getOutputStream() { return proto.getOutputStream(); }
            public String getProtocol() { return protocol; }
            public String getCipherSuite() { return sn; }
            public void close() throws IOException { proto.close(); }
        };
    }
}
