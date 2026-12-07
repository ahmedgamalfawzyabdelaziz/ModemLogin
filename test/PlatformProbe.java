package com.ahmed.modemlogin;

/** Prints what the platform stack offers, the same question the app asks once at startup. */
public class PlatformProbe {
    public static void main(String[] a) {
        System.out.println("this platform offers TLSv1: " + PlatformTlsConnector.supportsTlsV1());
        String[] android15 = { "TLSv1.3", "TLSv1.2", "TLSv1.1", "TLSv1", "SSLv3" };
        String[] android16 = { "TLSv1.3", "TLSv1.2" };
        System.out.println("decision on an Android 15 style list: " + PlatformTlsConnector.hasTlsV1(android15));
        System.out.println("decision on an Android 16 style list: " + PlatformTlsConnector.hasTlsV1(android16));
        System.out.println("decision on a null list: " + PlatformTlsConnector.hasTlsV1(null));
    }
}
