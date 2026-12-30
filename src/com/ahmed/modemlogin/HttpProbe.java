package com.ahmed.modemlogin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

/**
 * Plain HTTP probe: asks the modem's web server for the usual login paths and reports the status
 * line, the Location header and the start of the body. Redirects are never followed, so a redirect
 * is reported as a redirect. If a login form comes back over plain HTTP, TLS is not needed at all.
 */
public final class HttpProbe {

    /**
     * The paths this firmware actually serves a login on, in the order the app itself uses them: the
     * token, then the form that is posted to /. The old list of eight guesses cost eight handshakes
     * and came back empty every time on this modem, which read as "no login page found".
     */
    public static final String[] PATHS = {
        "/function_module/login_module/login_page/logintoken_lua.lua",
        "/"
    };

    private HttpProbe() { }

    public static String probe(String host, int port) {
        StringBuilder sb = new StringBuilder();
        List<String> forms = new ArrayList<String>();
        for (String path : PATHS) {
            String r = one(host, port, path);
            sb.append("GET ").append(path).append(" → ").append(r).append('\n');
            if (r.startsWith("FORM")) forms.add(path);
        }
        sb.append("خلاصة: ");
        if (forms.isEmpty()) {
            sb.append("مفيش فورم دخول على المسارات اللي المودم بيخدمها فعلاً: ")
              .append("الدخول بيتبعت POST / مع توكن من logintoken_lua.lua، وده اللي التطبيق بيعمله.");
        } else {
            sb.append("صفحة دخول بدون تشفير في: ").append(forms);
        }
        return sb.toString();
    }

    /** Returns "200 OK | Location: ... | body: ..." or "FORM ..." when the body has a login form. */
    private static String one(String host, int port, String path) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), 4000);
            s.setSoTimeout(5000);
            OutputStream out = s.getOutputStream();
            String req = "GET " + path + " HTTP/1.0\r\nHost: " + host
                    + "\r\nUser-Agent: ModemLogin\r\nAccept: */*\r\nConnection: close\r\n\r\n";
            out.write(req.getBytes("US-ASCII"));
            out.flush();
            byte[] all = readSome(s.getInputStream(), 8192);
            if (all == null || all.length == 0) return "لا رد";
            String text = new String(all, "ISO-8859-1");
            int split = text.indexOf("\r\n\r\n");
            String head = split < 0 ? text : text.substring(0, split);
            String body = split < 0 ? "" : text.substring(split + 4);
            String[] lines = head.split("\r\n");
            String status = lines.length > 0 ? lines[0].trim() : "(لا سطر حالة)";
            String location = null;
            for (String l : lines) if (l.toLowerCase().startsWith("location:"))
                location = l.substring(9).trim().split("[?#]", 2)[0]; // never a query: it can carry a token
            boolean tokenEndpoint = path.toLowerCase().contains("logintoken");
            String preview = tokenEndpoint
                    ? "[token endpoint body redacted, " + body.length() + " chars]"
                    : squash(body);
            if (preview.length() > 300) preview = preview.substring(0, 300) + "…";
            String low = body.toLowerCase();
            boolean form = low.contains("<form") && (low.contains("password") || low.contains("passwd"));
            String head2 = form ? "FORM " : "";
            return head2 + status + " | Location: " + (location == null ? "(لا يوجد)" : location)
                    + "\n      body: " + (preview.isEmpty() ? "(فارغ)" : preview);
        } catch (java.net.SocketTimeoutException e) {
            return "لا رد خلال 5 ثوان";
        } catch (IOException e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    private static byte[] readSome(InputStream in, int max) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] b = new byte[2048];
        try {
            int r;
            while (buf.size() < max && (r = in.read(b)) > 0) {
                buf.write(b, 0, Math.min(r, max - buf.size()));
                if (buf.size() >= max) break;
            }
        } catch (java.net.SocketTimeoutException ignored) {
            // a partial page is still useful for the preview
        }
        return buf.size() == 0 ? null : buf.toByteArray();
    }

    private static String squash(String s) {
        StringBuilder sb = new StringBuilder();
        boolean space = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t' || c == ' ') { space = true; continue; }
            if (space && sb.length() > 0) sb.append(' ');
            space = false;
            if (c >= 32 && c < 127 || c > 160) sb.append(c);
        }
        return sb.toString().trim();
    }
}
