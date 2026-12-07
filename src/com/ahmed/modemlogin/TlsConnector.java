package com.ahmed.modemlogin;

import java.io.IOException;
import java.net.Socket;

/** One TLS implementation that can talk to the modem. No Android imports. */
public interface TlsConnector {
    String name();

    String[] supportedSuites();

    /**
     * Runs a client handshake over raw using exactly this protocol and these suites.
     * bare=true sends a ClientHello with no TLS extensions at all, for old embedded servers
     * that choke on a modern ClientHello.
     */
    TlsSession connect(Socket raw, String host, int port, String protocol, String[] suites, boolean bare)
            throws IOException;
}
