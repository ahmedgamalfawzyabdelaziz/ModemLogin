package com.ahmed.modemlogin;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * The static-asset and page cache, on disk, in the app's private cache directory.
 *
 * One handshake to this modem costs about 0.8 s and the modem serialises them, so the only real win
 * is not asking at all: what one run already paid for is kept here and survives the process dying
 * and the phone rebooting. Nothing secret is stored: only responses the modem served over an
 * authenticated page, keyed by path, plus the response headers the page needs to render.
 */
public final class DiskCache {

    /** 40 MB total, 4 MB per item, oldest first out. */
    public static final long MAX_TOTAL = 40L * 1024 * 1024;
    public static final long MAX_ITEM = 4L * 1024 * 1024;

    public static final class Entry {
        public String key;
        public String statusLine;
        public int status;
        public List<String[]> headers = new ArrayList<String[]>();
        public byte[] body;
        public long storedAt;
    }

    private final File dir;
    private long total;
    private int count;

    public DiskCache(File dir) {
        this.dir = dir;
        if (dir != null && !dir.isDirectory()) dir.mkdirs();
        scan();
        if (total > MAX_TOTAL) evict();
    }

    public boolean enabled() { return dir != null && dir.isDirectory(); }
    public int count() { synchronized (this) { return count; } }
    public long totalBytes() { synchronized (this) { return total; } }

    private void scan() {
        if (!enabled()) return;
        long t = 0;
        int n = 0;
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (!f.getName().endsWith(".c")) continue;
                t += f.length();
                n++;
            }
        }
        synchronized (this) { total = t; count = n; }
    }

    private File fileFor(String key) {
        String h;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(key.getBytes("UTF-8"));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x & 0xff));
            h = b.toString();
        } catch (Exception e) {
            h = Integer.toHexString(key.hashCode());
        }
        return new File(dir, h + ".c");
    }

    /** A stored entry, or null. Reading it marks it as recently used, for the eviction order. */
    static boolean hasSensitiveHeader(List<String[]> headers) {
        if (headers == null) return false;
        for (String[] h : headers) {
            if (h[0] == null) continue;
            String n = h[0].toLowerCase(java.util.Locale.ROOT);
            if (n.equals("set-cookie") || n.equals("cookie") || n.equals("authorization")
                    || n.equals("proxy-authorization")) return true;
        }
        return false;
    }

    static List<String[]> sanitizeHeaders(List<String[]> headers) {
        List<String[]> out = new ArrayList<String[]>();
        if (headers == null) return out;
        for (String[] h : headers) {
            if (h[0] == null) continue;
            String n = h[0].toLowerCase(java.util.Locale.ROOT);
            if (n.equals("set-cookie") || n.equals("cookie") || n.equals("authorization")
                    || n.equals("proxy-authorization")) continue;
            out.add(h);
        }
        return out;
    }

    public Entry get(String key) {
        if (!enabled()) return null;
        File f = fileFor(key);
        if (!f.isFile()) return null;
        Entry e = new Entry();
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)));
            try {
                e.key = in.readUTF();
                e.statusLine = in.readUTF();
                e.status = in.readInt();
                e.storedAt = in.readLong();
                int n = in.readInt();
                for (int i = 0; i < n; i++) {
                    String name = in.readUTF();
                    String value = in.readUTF();
                    e.headers.add(new String[] { name, value });
                }
                int len = in.readInt();
                if (len < 0 || len > MAX_ITEM) throw new IllegalStateException("bad length " + len);
                e.body = new byte[len];
                in.readFully(e.body);
            } finally {
                in.close();
            }
        } catch (Exception bad) {
            f.delete();
            scan();
            return null;
        }
        if (!key.equals(e.key)) return null;
        if (hasSensitiveHeader(e.headers)) { // an old entry may carry a session cookie: drop only it
            f.delete();
            scan();
            return null;
        }
        f.setLastModified(System.currentTimeMillis());
        return e;
    }

    /** Every stored entry. Used only by the page-file export, which keeps a handful of small ones. */
    public java.util.List<Entry> all() {
        java.util.List<Entry> out = new java.util.ArrayList<Entry>();
        if (!enabled()) return out;
        File[] fs = dir.listFiles();
        if (fs == null) return out;
        for (File f : fs) {
            if (!f.getName().endsWith(".c")) continue;
            Entry e = readFile(f);
            if (e != null && hasSensitiveHeader(e.headers)) { f.delete(); continue; }
            if (e != null) out.add(e);
        }
        return out;
    }

    private Entry readFile(File f) {
        Entry e = new Entry();
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)));
            try {
                e.key = in.readUTF();
                e.statusLine = in.readUTF();
                e.status = in.readInt();
                e.storedAt = in.readLong();
                int n = in.readInt();
                for (int i = 0; i < n; i++) {
                    String name = in.readUTF();
                    String value = in.readUTF();
                    e.headers.add(new String[] { name, value });
                }
                int len = in.readInt();
                if (len < 0 || len > MAX_ITEM) throw new IllegalStateException("bad length " + len);
                e.body = new byte[len];
                in.readFully(e.body);
            } finally {
                in.close();
            }
        } catch (Exception bad) {
            return null;
        }
        return e;
    }

    /** Drops one entry: used when the modem says a file it used to serve is gone. */
    public boolean remove(String key) {
        if (!enabled()) return false;
        File f = fileFor(key);
        long len = f.isFile() ? f.length() : 0;
        if (!f.delete()) return false;
        synchronized (this) {
            total -= len;
            if (count > 0) count--;
        }
        return true;
    }

    /** Stores one response. Silently does nothing when it is too big or the disk refuses. */
    public void put(String key, String statusLine, int status, List<String[]> headers, byte[] body) {
        if (!enabled() || body == null || body.length > MAX_ITEM) return;
        headers = sanitizeHeaders(headers);
        File f = fileFor(key);
        File tmp = new File(dir, f.getName() + ".tmp");
        boolean existed = f.isFile();
        long old = existed ? f.length() : 0;
        try {
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)));
            try {
                out.writeUTF(key);
                out.writeUTF(statusLine == null ? "" : statusLine);
                out.writeInt(status);
                out.writeLong(System.currentTimeMillis());
                out.writeInt(headers == null ? 0 : headers.size());
                if (headers != null) {
                    for (String[] h : headers) {
                        out.writeUTF(h[0] == null ? "" : h[0]);
                        out.writeUTF(h[1] == null ? "" : h[1]);
                    }
                }
                out.writeInt(body.length);
                out.write(body);
            } finally {
                out.close();
            }
            if (!tmp.renameTo(f)) {
                tmp.delete();
                return;
            }
            synchronized (this) {
                total += f.length() - old;
                if (!existed) count++;
            }
        } catch (Exception e) {
            tmp.delete();
            return;
        }
        if (total > MAX_TOTAL) evict();
    }

    /** Oldest first, until the cache is back under the cap. */
    private void evict() {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        List<File> all = new ArrayList<File>();
        for (File f : fs) if (f.getName().endsWith(".c")) all.add(f);
        File[] arr = all.toArray(new File[0]);
        Arrays.sort(arr, new Comparator<File>() {
            public int compare(File a, File b) { return Long.valueOf(a.lastModified()).compareTo(Long.valueOf(b.lastModified())); }
        });
        long t;
        int n;
        synchronized (this) { t = total; n = count; }
        for (File f : arr) {
            if (t <= MAX_TOTAL) break;
            long len = f.length();
            if (f.delete()) { t -= len; n--; }
        }
        synchronized (this) { total = t; count = n; }
    }

    /** Deletes everything. Returns the bytes that were held. */
    public long clear() {
        long freed;
        synchronized (this) { freed = total; }
        if (enabled()) {
            File[] fs = dir.listFiles();
            if (fs != null) for (File f : fs) if (f.getName().endsWith(".c") || f.getName().endsWith(".tmp")) f.delete();
        }
        synchronized (this) { total = 0; count = 0; }
        return freed;
    }

    /** e.g. "12.4 MB في 63 عنصر" */
    public String describe() {
        long t;
        int n;
        synchronized (this) { t = total; n = count; }
        String mb = String.format(java.util.Locale.US, "%.1f", t / (1024.0 * 1024.0));
        return Bidi.ltr(mb + " MB") + " في " + n + " عنصر";
    }
}
