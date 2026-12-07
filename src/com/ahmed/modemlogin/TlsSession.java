package com.ahmed.modemlogin;

import java.io.Closeable;
import java.io.InputStream;
import java.io.OutputStream;

/** An established TLS connection, independent of which TLS library produced it. */
public interface TlsSession extends Closeable {
    InputStream getInputStream();
    OutputStream getOutputStream();
    String getProtocol();
    String getCipherSuite();
}
