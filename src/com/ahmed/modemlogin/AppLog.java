package com.ahmed.modemlogin;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The app's own log. A rolling buffer in memory plus one small file in app-private storage, capped
 * and rotated so it can never grow. Everything passes through {@link #redact} before it is stored:
 * no password, no credential store, cookie names only, no query values, no POST bodies, no page
 * contents. Nothing is ever sent anywhere; he copies the text by hand if he wants to share it.
 */
final class AppLog {

    /** Entries kept in memory, and the hard cap on the file on disk. */
    static final int MAX_ENTRIES = 400;
    static final long MAX_BYTES = 200 * 1024;
    private static final int MAX_LINE = 400;
    private static final String CLEAR = "\u0000clear";

    private static final ArrayDeque<String> memory = new ArrayDeque<String>();
    private static final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<String>();
    private static final SimpleDateFormat TS = new SimpleDateFormat("yyyy-MM-dd h:mm:ss.SSS", Locale.US);
    private static volatile File file;
    private static volatile boolean started;

    private AppLog() { }

    /** Points the log at its file and starts the writer. Safe to call more than once. */
    static void init(File f) {
        if (started) return;
        file = f;
        loadTail(f);
        started = true;
        Thread t = new Thread(new Runnable() {
            public void run() {
                while (true) {
                    String line;
                    try {
                        line = queue.take();
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (CLEAR.equals(line)) { wipe(); continue; }
                    write(line);
                }
            }
        });
        t.setDaemon(true);
        t.setName("applog");
        t.start();
    }

    static void i(String tag, String msg) { add("I", tag, msg); }

    static void w(String tag, String msg) { add("W", tag, msg); }

    static void e(String tag, String msg, Throwable t) {
        String extra = "";
        if (t != null) {
            extra = " | " + t.getClass().getSimpleName();
            String m = scrub(t.getMessage());
            if (m.length() > 0) extra = extra + ": " + m;
        }
        add("E", tag, msg + extra);
    }

    /**
     * Exception text is the one place a value could arrive already inside a sentence, so anything that
     * looks like a key (a long token mixing letters and digits) is masked there as well.
     */
    private static String scrub(String m) {
        if (m == null) return "";
        String s = redact(m.replace('\r', ' ').replace('\n', ' '));
        Matcher k = KEYLIKE.matcher(s);
        StringBuffer out = new StringBuffer();
        while (k.find()) {
            String tok = k.group();
            boolean digit = false, alpha = false;
            for (int i = 0; i < tok.length(); i++) {
                char c = tok.charAt(i);
                if (c >= '0' && c <= '9') digit = true;
                else if (Character.isLetter(c)) alpha = true;
            }
            k.appendReplacement(out, Matcher.quoteReplacement(digit && alpha ? "***" : tok));
        }
        k.appendTail(out);
        return out.toString();
    }

    static void add(String level, String tag, String msg) {
        String line = format(level, tag, msg);
        synchronized (memory) {
            memory.addLast(line);
            while (memory.size() > MAX_ENTRIES) memory.removeFirst();
        }
        if (started) queue.offer(line);
    }

    /** The whole buffer, oldest first, one entry per line. */
    static String dump() {
        StringBuilder b = new StringBuilder();
        synchronized (memory) {
            for (String s : memory) b.append(s).append('\n');
        }
        return b.toString();
    }

    /**
     * The whole run: the rotated file first, then the current file, in order. The log screen shows
     * the buffer, but a copy or a share has to carry everything, or the part that explains the
     * problem is the part that goes missing.
     */
    static String fullText() {
        StringBuilder b = new StringBuilder();
        File f = file;
        if (f != null) {
            appendFile(b, new File(f.getPath() + ".1"));
            appendFile(b, f);
        }
        if (b.length() == 0) return dump();
        return b.toString();
    }

    private static void appendFile(StringBuilder b, File f) {
        if (f == null || !f.isFile()) return;
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) b.append(new String(buf, 0, n, "UTF-8"));
        } catch (Exception e) {
            // a half-written tail is not worth failing the whole export over
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
        }
    }

    static int size() {
        synchronized (memory) { return memory.size(); }
    }

    /** Empties the buffer and deletes both files. */
    static void clear() {
        synchronized (memory) { memory.clear(); }
        if (started) queue.offer(CLEAR);
    }

    // ---------------------------------------------------------------- writing

    private static String format(String level, String tag, String msg) {
        String ts;
        long nowMs = System.currentTimeMillis();
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(nowMs);
        synchronized (TS) { ts = TS.format(new Date(nowMs))
                + (cal.get(java.util.Calendar.HOUR_OF_DAY) < 12 ? " ص" : " م"); }
        String body = msg == null ? "" : msg;
        body = body.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        if (body.indexOf("<html") >= 0 || body.indexOf("<script") >= 0 || body.indexOf("function(") >= 0)
            body = "<page content omitted>";
        String line = redact(ts + " " + level + " " + tag + "  " + body);
        if (line.length() > MAX_LINE) line = line.substring(0, MAX_LINE) + "...";
        return line;
    }

    private static void loadTail(File f) {
        String[] names = { f.getName() + ".1", f.getName() };
        List<String> lines = new ArrayList<String>();
        for (String n : names) {
            File g = new File(f.getParentFile(), n);
            if (!g.exists()) continue;
            try {
                RandomAccessFile r = new RandomAccessFile(g, "r");
                try {
                    long len = r.length();
                    long from = Math.max(0, len - MAX_BYTES);
                    r.seek(from);
                    byte[] buf = new byte[(int) (len - from)];
                    r.readFully(buf);
                    String all = new String(buf, "UTF-8");
                    int cut = all.indexOf('\n');
                    if (from > 0 && cut >= 0) all = all.substring(cut + 1);
                    for (String l : all.split("\n")) if (l.length() > 0) lines.add(l);
                } finally {
                    r.close();
                }
            } catch (Exception ignored) {
                // an unreadable file just means no history
            }
        }
        synchronized (memory) {
            memory.clear();
            for (String l : lines) {
                memory.addLast(l);
                while (memory.size() > MAX_ENTRIES) memory.removeFirst();
            }
        }
    }

    private static void write(String line) {
        File f = file;
        if (f == null) return;
        try {
            byte[] b = (line + "\n").getBytes("UTF-8");
            // two files at most, so the pair never passes MAX_BYTES together
            if (f.length() + b.length > MAX_BYTES / 2) rotate(f);
            FileOutputStream o = new FileOutputStream(f, true);
            try {
                o.write(b);
                o.flush();
            } finally {
                o.close();
            }
        } catch (Exception ignored) {
            // a full disk must never break the app
        }
    }

    private static void rotate(File f) {
        File old = new File(f.getParentFile(), f.getName() + ".1");
        if (old.exists()) old.delete();
        f.renameTo(old);
    }

    private static void wipe() {
        File f = file;
        if (f == null) return;
        if (f.exists()) f.delete();
        File old = new File(f.getParentFile(), f.getName() + ".1");
        if (old.exists()) old.delete();
    }

    // ---------------------------------------------------------------- redaction

    private static final Pattern SECRET = Pattern.compile(
            "(?i)(password|passwd|pwd|passcode|pass|pin|token|sessionid|session_id|sessionkey|secret|auth|key)"
                    + "\\s*[=:]\\s*[^\\s&;,]+");
    private static final Pattern QUERY = Pattern.compile("\\?[^\\s\"']*");
    private static final Pattern COOKIE = Pattern.compile("(?i)\\bcookie[^:]*:\\s*(.+)");
    private static final Pattern KEYLIKE = Pattern.compile("[A-Za-z0-9+/_\\-]{8,}");

    /**
     * The single place where a line loses what it must never carry. Applied to every entry before it
     * is buffered or written.
     */
    static String redact(String line) {
        if (line == null) return "";
        String s = QUERY.matcher(line).replaceAll("?<keys>");
        s = SECRET.matcher(s).replaceAll("$1=***");
        Matcher c = COOKIE.matcher(s);
        if (c.find()) {
            StringBuilder names = new StringBuilder();
            for (String part : c.group(1).split(";")) {
                String n = part.trim();
                int eq = n.indexOf('=');
                if (eq > 0) n = n.substring(0, eq).trim();
                if (n.length() == 0) continue;
                if (names.length() > 0) names.append(", ");
                names.append(n);
            }
            s = s.substring(0, c.start()) + "cookie names: " + names;
        }
        return s;
    }
}
