package com.ahmed.modemlogin;

/** Runs the resumption probe from the desktop: java ResumeProbe <host> <port>. */
public class ResumeProbe {
    public static void main(String[] a) throws Exception {
        String host = a.length > 0 ? a[0] : "127.0.0.1";
        int port = a.length > 1 ? Integer.parseInt(a[1]) : 8443;
        System.out.print(RawProbe.resume(host, port));
    }
}
