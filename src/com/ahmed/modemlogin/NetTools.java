package com.ahmed.modemlogin;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * The two measurements behind the sheet: a download sample with a latency probe, and four plain
 * reachability checks. Nothing here runs on its own, nothing is kept, and nothing touches the modem's
 * own settings - these are outbound requests only.
 */
final class NetTools {

    static final String SPEED_URL = "https://speed.cloudflare.com/__down?bytes=";
    static final String REACH_URL = "https://connectivitycheck.gstatic.com/generate_204";
    static final String DNS_NAME = "cloudflare.com";

    /** One check: which of the four it is, whether it passed, and how long it took. */
    static final class Check {
        final int kind;
        final boolean ok;
        final int ms;
        Check(int kind, boolean ok, int ms) { this.kind = kind; this.ok = ok; this.ms = ms; }
    }

    /** Download rate in megabits per second, plus the latency probe that came with it. */
    static final class Speed {
        final boolean ok;
        final double mbps;
        final int latencyMs;
        final long bytes;
        Speed(boolean ok, double mbps, int latencyMs, long bytes) {
            this.ok = ok; this.mbps = mbps; this.latencyMs = latencyMs; this.bytes = bytes;
        }
    }

    private NetTools() { }

    private static int tcpMs(String host, int port, int timeoutMs) {
        long t0 = System.nanoTime();
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return (int) ((System.nanoTime() - t0) / 1000000L);
        } catch (Exception e) {
            return -1;
        } finally {
            try { s.close(); } catch (Exception ignored) { }
        }
    }

    /** Median of three connects to the modem: the latency figure the sheet shows. */
    static int modemLatency(String host, int port) {
        int[] v = new int[3];
        int n = 0;
        for (int i = 0; i < 3; i++) {
            int ms = tcpMs(host, port, 2500);
            if (ms >= 0) v[n++] = ms;
        }
        if (n == 0) return -1;
        for (int i = 1; i < n; i++)
            for (int j = i; j > 0 && v[j] < v[j - 1]; j--) { int t = v[j]; v[j] = v[j - 1]; v[j - 1] = t; }
        return v[n / 2];
    }

    private static boolean dnsOk(int[] outMs) {
        long t0 = System.nanoTime();
        try {
            InetAddress[] all = InetAddress.getAllByName(DNS_NAME);
            if (all == null || all.length == 0) return false;
            outMs[0] = (int) ((System.nanoTime() - t0) / 1000000L);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean reachable(int[] outMs) {
        HttpURLConnection c = null;
        long t0 = System.nanoTime();
        try {
            c = (HttpURLConnection) new URL(REACH_URL).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setRequestMethod("GET");
            int code = c.getResponseCode();
            outMs[0] = (int) ((System.nanoTime() - t0) / 1000000L);
            return code >= 200 && code < 400;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** The four checks, in the order the sheet lists them. */
    static List<Check> networkCheck(String host, int tlsPort) {
        List<Check> out = new ArrayList<Check>();
        int[] ms = new int[1];
        ms[0] = 0;
        int tcp = tcpMs(host, tlsPort, 3000);
        out.add(new Check(0, tcp >= 0, Math.max(tcp, 0)));
        ms[0] = 0;
        out.add(new Check(1, dnsOk(ms), ms[0]));
        ms[0] = 0;
        out.add(new Check(2, reachable(ms), ms[0]));
        int rtt = modemLatency(host, tlsPort);
        out.add(new Check(3, rtt >= 0, Math.max(rtt, 0)));
        return out;
    }

    /**
     * A download sample that stops on a deadline, so a slow line still finishes in a few seconds and
     * the rate is measured over what actually arrived.
     */
    static Speed speedTest(long maxBytes, long deadlineMs) {
        int latency = -1;
        try {
            for (int i = 0; i < 3; i++) {
                long t0 = System.nanoTime();
                HttpURLConnection c = (HttpURLConnection) new URL(SPEED_URL + "0").openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(6000);
                c.getResponseCode();
                int ms = (int) ((System.nanoTime() - t0) / 1000000L);
                c.disconnect();
                if (latency < 0 || ms < latency) latency = ms;
            }
        } catch (Exception e) {
            latency = -1;
        }
        HttpURLConnection c = null;
        try {
            long t0 = System.nanoTime();
            c = (HttpURLConnection) new URL(SPEED_URL + maxBytes).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(10000);
            if (c.getResponseCode() != 200) return new Speed(false, 0, Math.max(latency, 0), 0);
            InputStream in = c.getInputStream();
            byte[] buf = new byte[16384];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total >= maxBytes) break;
                if ((System.nanoTime() - t0) / 1000000L > deadlineMs) break;
            }
            in.close();
            long elapsedMs = Math.max(1, (System.nanoTime() - t0) / 1000000L);
            if (total < 65536) return new Speed(false, 0, Math.max(latency, 0), total);
            double mbps = (total * 8.0) / (elapsedMs / 1000.0) / 1000000.0;
            return new Speed(true, mbps, Math.max(latency, 0), total);
        } catch (Exception e) {
            return new Speed(false, 0, Math.max(latency, 0), 0);
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
