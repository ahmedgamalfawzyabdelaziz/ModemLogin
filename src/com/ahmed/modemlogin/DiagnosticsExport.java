package com.ahmed.modemlogin;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A user-triggered, redacted diagnostics export. Nothing is uploaded: MainActivity writes this
 * text to a private cache .txt and opens Android's share sheet, so the user chooses the target.
 *
 * <p>The export is deliberately structured rather than a raw log/page dump. Free-form values pass
 * through {@link #redact(String)} as a final gate, and discovery traces contain counts and page
 * basenames only -- never query strings, page bodies, credentials, cookies, device identities,
 * SSIDs, line identifiers, or signed URLs.
 */
final class DiagnosticsExport {
    private DiagnosticsExport() { }

    static final int MAX_TRACE_BYTES = 64 * 1024;
    static final String TRACE_HEADER = "ModemLogin last discovery trace (redacted) v1";
    static final String WE_TRACE_HEADER = "ModemLogin last WE portal trace (redacted) v1";

    static final class Info {
        long exportedAtMs;
        String appVersion;
        int appCode;
        String androidRelease;
        int androidApi;
        String deviceMaker;
        String deviceModel;
        String bcState;
        String routerTarget;
        boolean proxyStarted;
        boolean routerLoggedIn;
        String tlsSelection;
        String performance;
        int snapshotCount;
        String latestDslAt;
        String latestDevicesAt;
        String latestQuotaAt;
        String lastDiscoveryTrace;
        String lastWeTrace;
    }

    static String build(Info info) {
        Info in = info == null ? new Info() : info;
        StringBuilder out = new StringBuilder();
        out.append("ModemLogin diagnostics export (redacted)\n");
        out.append("exportedAt=").append(time(in.exportedAtMs)).append('\n');
        out.append("appVersion=").append(value(in.appVersion)).append('\n');
        out.append("appCode=").append(in.appCode).append('\n');
        out.append("android=").append(value(in.androidRelease))
                .append(" api=").append(in.androidApi).append('\n');
        out.append("device=").append(value(in.deviceMaker)).append(' ')
                .append(value(in.deviceModel)).append('\n');
        out.append("bouncyCastle=").append(value(in.bcState)).append('\n');
        out.append("routerTarget=").append(value(in.routerTarget)).append('\n');
        out.append("proxyStarted=").append(in.proxyStarted).append('\n');
        out.append("routerLoggedIn=").append(in.routerLoggedIn).append('\n');
        out.append("tlsSelection=").append(value(in.tlsSelection)).append('\n');
        out.append("snapshotCount=").append(Math.max(0, in.snapshotCount)).append('\n');
        out.append("latestDslAt=").append(value(in.latestDslAt)).append('\n');
        out.append("latestDevicesAt=").append(value(in.latestDevicesAt)).append('\n');
        out.append("latestQuotaAt=").append(value(in.latestQuotaAt)).append('\n');
        out.append("\n== performance/cache ==\n");
        out.append(in.performance == null || in.performance.trim().length() == 0
                ? "unavailable (router page/proxy not started in this run)\n"
                : ensureNewline(in.performance));
        out.append("\n== last discovery ==\n");
        if (in.lastDiscoveryTrace == null || in.lastDiscoveryTrace.trim().length() == 0) {
            out.append("no discovery trace saved yet; run read-only discovery, then export again\n");
        } else {
            out.append(ensureNewline(in.lastDiscoveryTrace.trim()));
        }
        out.append("\n== last WE portal ==\n");
        if (in.lastWeTrace == null || in.lastWeTrace.trim().length() == 0) {
            out.append("no WE portal trace saved yet; open WE, reach the quota page, "
                    + "press read, then export again\n");
        } else {
            out.append(ensureNewline(in.lastWeTrace.trim()));
        }
        out.append("\n== redaction ==\n");
        out.append("No passwords, tokens, cookies, full MAC addresses, device IPs, IPv6 addresses, "
                + "device names, SSIDs, PPPoE usernames, line numbers, query strings, or signed "
                + "URLs are included. This file was created only after the export button was "
                + "pressed and was not uploaded automatically.\n");
        return redact(out.toString());
    }

    private static String value(String s) {
        return s == null || s.trim().length() == 0 ? "unknown" : s.trim();
    }

    private static String time(long ms) {
        if (ms <= 0) return "unknown";
        return TimeText.dateTimeSeconds(ms);
    }

    private static String ensureNewline(String s) {
        return s.endsWith("\n") ? s : s + "\n";
    }

    /**
     * Final redaction gate for every free-form field and for a trace loaded from disk. The fixed
     * router target is the only IPv4 address allowed; every device address is removed.
     */
    static String redact(String text) {
        if (text == null) return "";
        String s = text;
        // URLs and query strings first: a signed URL must lose the whole query, not one key.
        s = Pattern.compile("(?i)\\bhttps?://[^\\s\"'<>]+").matcher(s)
                .replaceAll("[url omitted]");
        s = Pattern.compile("\\?[^\\s\"'<>]*").matcher(s).replaceAll("?[query omitted]");
        // Header-shaped secrets and labelled identity values.
        s = Pattern.compile("(?im)^\\s*(cookie|set-cookie|authorization|proxy-authorization)\\s*:.*$")
                .matcher(s).replaceAll("$1: [omitted]");
        s = Pattern.compile("(?i)\\b(password|passwd|pwd|passcode|pin|token|logintoken|"
                        + "sessionid|session_id|sessionkey|secret|auth|api[_-]?key|private[_-]?key|"
                        + "wpa[_-]?key|psk|frm_username|frm_password|frm_logintoken|"
                        + "pppoe[_ -]?username|username|user[_ -]?name|ssid|device[_ -]?name|"
                        + "hostname|line[_ -]?number|phone[_ -]?number|account[_ -]?number|"
                        + "serial(?:[_ -]?number)?)"
                        + "\\s*[:=]\\s*[^\\s,;|]+")
                .matcher(s).replaceAll("$1=[omitted]");
        // Full link/network identities, wherever they appear.
        s = Pattern.compile("(?i)\\b[0-9a-f]{2}(?::[0-9a-f]{2}){5}\\b")
                .matcher(s).replaceAll("[mac omitted]");
        s = Pattern.compile("(?i)\\b[0-9a-f]{2}(?:-[0-9a-f]{2}){5}\\b")
                .matcher(s).replaceAll("[mac omitted]");
        // IPv6, but a clock time (9:56:39) is not an address: require a hex letter,
        // a "::" compression, or at least five groups.
        java.util.regex.Matcher v6 = Pattern.compile(
                "(?i)(?<![0-9a-f:])(?:[0-9a-f]{0,4}:){2,7}[0-9a-f]{0,4}"
                        + "(?:/[0-9]{1,3})?(?![0-9a-f:])").matcher(s);
        StringBuffer v6clean = new StringBuffer();
        while (v6.find()) {
            String v = v6.group();
            boolean letter = v.matches("(?i).*[a-f].*");
            int groups = v.split(":").length;
            boolean address = letter || v.contains("::") || groups >= 5;
            v6.appendReplacement(v6clean, java.util.regex.Matcher.quoteReplacement(
                    address ? "[ipv6 omitted]" : v));
        }
        v6.appendTail(v6clean);
        s = v6clean.toString();
        java.util.regex.Matcher ip = Pattern.compile(
                "\\b(?:(?:25[0-5]|2[0-4][0-9]|1?[0-9]{1,2})\\.){3}"
                        + "(?:25[0-5]|2[0-4][0-9]|1?[0-9]{1,2})\\b").matcher(s);
        StringBuffer cleaned = new StringBuffer();
        while (ip.find()) {
            ip.appendReplacement(cleaned, java.util.regex.Matcher.quoteReplacement(
                    "192.168.1.1".equals(ip.group()) ? ip.group() : "[ip omitted]"));
        }
        ip.appendTail(cleaned);
        s = cleaned.toString();
        // Long mixed alphanumeric runs are treated as possible tokens/signatures. Ordinary page
        // basenames in traces are short and structured, so this does not hide the diagnosis.
        java.util.regex.Matcher token = Pattern.compile("[A-Za-z0-9+/_\\-]{24,}").matcher(s);
        cleaned = new StringBuffer();
        while (token.find()) {
            String v = token.group();
            boolean digit = false, alpha = false;
            for (int i = 0; i < v.length(); i++) {
                char c = v.charAt(i);
                if (c >= '0' && c <= '9') digit = true;
                else if (Character.isLetter(c)) alpha = true;
            }
            boolean knownSuite = v.startsWith("TLS_") || v.startsWith("SSL_")
                    || v.matches("(?i)http[0-9]+_[a-z0-9_]*")
                    || v.matches("(?i)(session_error|discovery)_[a-z0-9_]*");
            token.appendReplacement(cleaned, java.util.regex.Matcher.quoteReplacement(
                    digit && alpha && !knownSuite ? "[token omitted]" : v));
        }
        token.appendTail(cleaned);
        return cleaned.toString();
    }

    /**
     * Only the last discovery trace is kept, in app-private storage, replaced atomically on each
     * run and capped. It is diagnostic state, not monitoring: no page body or identity is stored.
     */
    static final class TraceStore {
        private final File file;

        TraceStore(File file) { this.file = file; }

        synchronized boolean save(String trace) {
            if (file == null || trace == null) return false;
            String safe = redact(trace.trim());
            if (safe.length() == 0) return false;
            if (!safe.startsWith(TRACE_HEADER) && !safe.startsWith(WE_TRACE_HEADER))
                safe = TRACE_HEADER + "\n" + safe;
            byte[] data = safe.getBytes(StandardCharsets.UTF_8);
            if (data.length > MAX_TRACE_BYTES) {
                String clipped = new String(data, 0, MAX_TRACE_BYTES - 128,
                        StandardCharsets.UTF_8);
                int cut = clipped.lastIndexOf('\n');
                safe = (cut > 0 ? clipped.substring(0, cut) : clipped)
                        + "\n[trace truncated at " + MAX_TRACE_BYTES + " bytes]\n";
                data = safe.getBytes(StandardCharsets.UTF_8);
            }
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(file.getPath() + ".tmp");
            FileOutputStream out = null;
            try {
                out = new FileOutputStream(tmp);
                out.write(data);
                out.flush();
                out.close();
                out = null;
                if (tmp.renameTo(file)) return true;
                if (file.exists() && !file.delete()) return false;
                return tmp.renameTo(file);
            } catch (Exception e) {
                return false;
            } finally {
                if (out != null) try { out.close(); } catch (Exception ignored) { }
                if (tmp.exists()) tmp.delete();
            }
        }

        synchronized String load() {
            if (file == null || !file.isFile()) return null;
            FileInputStream in = null;
            try {
                long len = file.length();
                if (len <= 0) return null;
                int read = (int) Math.min(len, MAX_TRACE_BYTES);
                byte[] data = new byte[read];
                in = new FileInputStream(file);
                int off = 0;
                while (off < read) {
                    int n = in.read(data, off, read - off);
                    if (n < 0) break;
                    off += n;
                }
                String text = new String(data, 0, off, StandardCharsets.UTF_8).trim();
                if (!text.startsWith(TRACE_HEADER) && !text.startsWith(WE_TRACE_HEADER)) return null;
                // Re-redact on load: an old/corrupt/hand-edited trace gets no free pass.
                return redact(text);
            } catch (Exception e) {
                return null;
            } finally {
                if (in != null) try { in.close(); } catch (Exception ignored) { }
            }
        }

        synchronized boolean exists() { return load() != null; }

        synchronized boolean delete() {
            if (file == null) return false;
            boolean ok = true;
            File tmp = new File(file.getPath() + ".tmp");
            if (tmp.exists() && !tmp.delete()) ok = false;
            if (file.exists() && !file.delete()) ok = false;
            return ok;
        }
    }
}
