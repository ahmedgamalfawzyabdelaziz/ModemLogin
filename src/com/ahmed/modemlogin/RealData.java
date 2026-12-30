package com.ahmed.modemlogin;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Phase 2 read-only data foundation.
 *
 * <p>Nothing in this file invents a value. A field that was not read stays null and is shown as
 * unknown/unavailable. Parsers are deliberately conservative: the WE text parser only accepts
 * explicitly labelled quota values (its structure is proven only against a synthetic fixture until
 * the user signs in to the official portal and approves inspecting it), and the router parsers only
 * accept visible DSL labels or device rows carrying both an IPv4 address and a MAC address. Router
 * discovery is GET-only through the already authenticated proxy session; it never posts, clicks, or
 * changes a setting.
 */
final class RealData {
    private RealData() { }

    enum Source { WE_OFFICIAL, ROUTER_PAGE, SYNTHETIC_FIXTURE }

    static final long RETENTION_MS = 24L * 30L * 24L * 60L * 60L * 1000L;
    private static final long DAY_MS = 24L * 60L * 60L * 1000L;

    // ------------------------------------------------------------------ quota

    static final class QuotaSnapshot {
        final long atMs;
        final Source source;
        final String plan;          // null = unknown
        final Double totalGb;       // null = unknown
        final Double usedGb;        // null = unknown
        final Double remainingGb;   // null = unknown
        final Long renewalAtMs;     // null = unknown

        QuotaSnapshot(long atMs, Source source, String plan, Double totalGb, Double usedGb,
                      Double remainingGb, Long renewalAtMs) {
            this.atMs = atMs;
            this.source = source;
            this.plan = clean(plan);
            this.totalGb = nonNegative(totalGb);
            this.usedGb = nonNegative(usedGb);
            this.remainingGb = nonNegative(remainingGb);
            this.renewalAtMs = renewalAtMs != null && renewalAtMs > 0 ? renewalAtMs : null;
        }

        boolean usable() {
            if (source == null || atMs <= 0) return false;
            int known = (totalGb != null ? 1 : 0) + (usedGb != null ? 1 : 0)
                    + (remainingGb != null ? 1 : 0);
            if (known < 2) return false;
            if (totalGb != null && totalGb <= 0) return false;
            if (totalGb != null && usedGb != null && usedGb > totalGb + 0.01) return false;
            if (totalGb != null && remainingGb != null && remainingGb > totalGb + 0.01) return false;
            if (totalGb != null && usedGb != null && remainingGb != null
                    && Math.abs(usedGb + remainingGb - totalGb) > Math.max(0.05, totalGb * 0.01))
                return false;
            return true;
        }

        Double remaining() {
            if (remainingGb != null) return remainingGb;
            if (totalGb != null && usedGb != null) return Math.max(0, totalGb - usedGb);
            return null;
        }

        Double used() {
            if (usedGb != null) return usedGb;
            if (totalGb != null && remainingGb != null) return Math.max(0, totalGb - remainingGb);
            return null;
        }

        Double total() {
            if (totalGb != null) return totalGb;
            if (usedGb != null && remainingGb != null) return usedGb + remainingGb;
            return null;
        }

        Double usedPercent() {
            Double t = total(), u = used();
            return t == null || u == null || t <= 0 ? null : clamp(u * 100.0 / t, 0, 100);
        }

        Double remainingPercent() {
            Double t = total(), r = remaining();
            return t == null || r == null || t <= 0 ? null : clamp(r * 100.0 / t, 0, 100);
        }

        Long daysToRenewal(long nowMs) {
            if (renewalAtMs == null) return null;
            long diff = renewalAtMs - nowMs;
            return diff <= 0 ? 0L : (diff + DAY_MS - 1) / DAY_MS;
        }
    }

    static final class Forecast {
        final double dailyGb;
        final long exhaustionAtMs;
        final int snapshotsUsed;
        final long spanMs;
        Forecast(double dailyGb, long exhaustionAtMs, int snapshotsUsed, long spanMs) {
            this.dailyGb = dailyGb;
            this.exhaustionAtMs = exhaustionAtMs;
            this.snapshotsUsed = snapshotsUsed;
            this.spanMs = spanMs;
        }
    }

    /**
     * Average daily use and exhaustion from real snapshots only. A drop in used GB is treated as a
     * renewal/reset boundary, so an old cycle never contaminates the current rate. Fewer than two
     * usable snapshots, too short a span, or a non-positive rate means no forecast at all.
     */
    static Forecast forecast(List<QuotaSnapshot> snapshots) {
        if (snapshots == null) return null;
        List<QuotaSnapshot> usable = new ArrayList<QuotaSnapshot>();
        for (QuotaSnapshot s : snapshots) {
            if (s != null && s.usable() && s.used() != null && s.source != Source.SYNTHETIC_FIXTURE)
                usable.add(s);
        }
        Collections.sort(usable, new Comparator<QuotaSnapshot>() {
            public int compare(QuotaSnapshot a, QuotaSnapshot b) {
                return a.atMs < b.atMs ? -1 : a.atMs == b.atMs ? 0 : 1;
            }
        });
        int start = 0;
        for (int i = 1; i < usable.size(); i++) {
            if (usable.get(i).used() < usable.get(i - 1).used() - 0.001) start = i;
        }
        if (usable.size() - start < 2) return null;
        QuotaSnapshot first = usable.get(start);
        QuotaSnapshot last = usable.get(usable.size() - 1);
        long span = last.atMs - first.atMs;
        if (span < DAY_MS) return null; // one hour must not become a daily rate
        double delta = last.used() - first.used();
        if (delta <= 0 || last.remaining() == null) return null;
        double daily = delta / (span / (double) DAY_MS);
        if (!(daily > 0) || Double.isNaN(daily) || Double.isInfinite(daily)) return null;
        long exhaustion = last.atMs + Math.round(last.remaining() / daily * DAY_MS);
        return new Forecast(daily, exhaustion, usable.size() - start, span);
    }

    // ------------------------------------------------------------------ DSL / devices

    static final class DslSnapshot {
        final long atMs;
        final Source source;
        final Double downKbps, upKbps, attainableDownKbps, attainableUpKbps;
        final Double snrDownDb, snrUpDb, attenuationDownDb, attenuationUpDb;
        final Long crc, fec, hec, uptimeSec, resyncCount;

        DslSnapshot(long atMs, Source source, Double downKbps, Double upKbps,
                    Double attainableDownKbps, Double attainableUpKbps,
                    Double snrDownDb, Double snrUpDb, Double attenuationDownDb,
                    Double attenuationUpDb, Long crc, Long fec, Long hec,
                    Long uptimeSec, Long resyncCount) {
            this.atMs = atMs;
            this.source = source;
            this.downKbps = nonNegative(downKbps);
            this.upKbps = nonNegative(upKbps);
            this.attainableDownKbps = nonNegative(attainableDownKbps);
            this.attainableUpKbps = nonNegative(attainableUpKbps);
            this.snrDownDb = finite(snrDownDb);
            this.snrUpDb = finite(snrUpDb);
            this.attenuationDownDb = finite(attenuationDownDb);
            this.attenuationUpDb = finite(attenuationUpDb);
            this.crc = nonNegative(crc);
            this.fec = nonNegative(fec);
            this.hec = nonNegative(hec);
            this.uptimeSec = nonNegative(uptimeSec);
            this.resyncCount = nonNegative(resyncCount);
        }

        boolean hasAny() {
            return downKbps != null || upKbps != null || attainableDownKbps != null
                    || attainableUpKbps != null || snrDownDb != null || snrUpDb != null
                    || attenuationDownDb != null || attenuationUpDb != null || crc != null
                    || fec != null || hec != null || uptimeSec != null || resyncCount != null;
        }
    }

    static final class LanDevice {
        final String hostname; // null = unknown
        final String ip;
        final String mac;
        LanDevice(String hostname, String ip, String mac) {
            this.hostname = clean(hostname);
            this.ip = ip;
            this.mac = mac == null ? null : mac.toUpperCase(Locale.ROOT);
        }
        String maskedMac() {
            if (mac == null || mac.length() < 5) return "غير متاح";
            return "••:••:••:••:" + mac.substring(mac.length() - 5);
        }
    }

    static final class DeviceSnapshot {
        final long atMs;
        final Source source;
        final List<LanDevice> devices;
        DeviceSnapshot(long atMs, Source source, List<LanDevice> devices) {
            this.atMs = atMs;
            this.source = source;
            this.devices = devices == null
                    ? Collections.<LanDevice>emptyList()
                    : Collections.unmodifiableList(new ArrayList<LanDevice>(devices));
        }
    }

    /** What the shell renders. Null snapshot = not connected / unknown, never a mock substitute. */
    static final class View {
        final QuotaSnapshot quota;
        final Forecast forecast;
        final DslSnapshot dsl;
        final DeviceSnapshot devices;
        final String message;
        final int snapshotCount;
        final boolean busy;
        View(QuotaSnapshot quota, Forecast forecast, DslSnapshot dsl, DeviceSnapshot devices,
             String message, int snapshotCount) {
            this(quota, forecast, dsl, devices, message, snapshotCount, false);
        }
        View(QuotaSnapshot quota, Forecast forecast, DslSnapshot dsl, DeviceSnapshot devices,
             String message, int snapshotCount, boolean busy) {
            this.quota = quota;
            this.forecast = forecast;
            this.dsl = dsl;
            this.devices = devices;
            this.message = message;
            this.snapshotCount = snapshotCount;
            this.busy = busy;
        }
        boolean hasReal() { return quota != null || dsl != null || devices != null; }
    }

    // ------------------------------------------------------------------ snapshot store

    /**
     * Local append-style snapshot file (private app storage). Retention is 24 months, pruned on
     * load and on every add. Synthetic-fixture snapshots are refused so test data can never become
     * history. Export is redacted: no full MAC addresses and no WAN address is ever stored.
     */
    static final class SnapshotStore {
        private final File file;
        final List<QuotaSnapshot> quotas = new ArrayList<QuotaSnapshot>();
        final List<DslSnapshot> dsls = new ArrayList<DslSnapshot>();
        final List<DeviceSnapshot> deviceLists = new ArrayList<DeviceSnapshot>();
        int corruptLines;
        boolean corruptBackedUp;

        SnapshotStore(File file) { this.file = file; }

        synchronized void load(long nowMs) {
            quotas.clear(); dsls.clear(); deviceLists.clear(); corruptLines = 0;
            if (file == null || !file.isFile()) return;
            BufferedReader in = null;
            try {
                in = new BufferedReader(new InputStreamReader(
                        new FileInputStream(file), StandardCharsets.UTF_8));
                String line;
                while ((line = in.readLine()) != null) {
                    if (line.trim().length() == 0) continue;
                    try { parseLine(line); } catch (Exception e) { corruptLines++; }
                }
            } catch (Exception ignored) {
                // A damaged history file must not break the app; it simply yields no snapshots.
            } finally {
                if (in != null) try { in.close(); } catch (Exception ignored) { }
            }
            prune(nowMs);
            if (corruptLines > 0 && file != null && file.isFile()) {
                File backup = new File(file.getPath() + ".corrupt");
                if (!backup.exists()) {
                    try {
                        java.io.InputStream copyIn = new FileInputStream(file);
                        java.io.OutputStream copyOut = new FileOutputStream(backup);
                        byte[] buffer = new byte[8192];
                        int n;
                        while ((n = copyIn.read(buffer)) > 0) copyOut.write(buffer, 0, n);
                        copyOut.close();
                        copyIn.close();
                        corruptBackedUp = true;
                    } catch (Exception ignored) { }
                } else corruptBackedUp = true;
            }
        }

        synchronized boolean addQuota(QuotaSnapshot s, long nowMs) {
            if (s == null || !s.usable() || s.source == Source.SYNTHETIC_FIXTURE
                    || s.atMs > nowMs + DAY_MS) return false;
            quotas.add(s);
            prune(nowMs);
            if (save()) return true;
            quotas.remove(s);
            return false;
        }

        synchronized boolean addDsl(DslSnapshot s, long nowMs) {
            if (s == null || !s.hasAny() || s.source == null
                    || s.source == Source.SYNTHETIC_FIXTURE || s.atMs <= 0
                    || s.atMs > nowMs + DAY_MS) return false;
            DslSnapshot latest = latestDsl();
            if (latest != null && sameDsl(latest, s)) return true; // no duplicate history
            dsls.add(s);
            prune(nowMs);
            if (save()) return true;
            dsls.remove(s);
            return false;
        }

        synchronized boolean addDevices(DeviceSnapshot s, long nowMs) {
            if (s == null || s.devices.isEmpty() || s.source == null
                    || s.source == Source.SYNTHETIC_FIXTURE || s.atMs <= 0
                    || s.atMs > nowMs + DAY_MS) return false;
            DeviceSnapshot latest = latestDevices();
            if (latest != null && sameDevices(latest, s)) return true;
            deviceLists.add(s);
            prune(nowMs);
            if (save()) return true;
            deviceLists.remove(s);
            return false;
        }

        synchronized boolean deleteAll() {
            // File first: if deletion fails, memory and UI must keep telling the truth.
            if (file != null && file.exists() && !file.delete()) return false;
            quotas.clear(); dsls.clear(); deviceLists.clear();
            return true;
        }

        synchronized int count() { return quotas.size() + dsls.size() + deviceLists.size(); }

        synchronized QuotaSnapshot latestQuota() {
            QuotaSnapshot best = null;
            for (QuotaSnapshot s : quotas) if (best == null || s.atMs >= best.atMs) best = s;
            return best;
        }

        synchronized DslSnapshot latestDsl() {
            if (dsls.isEmpty()) return null;
            List<DslSnapshot> sorted = new ArrayList<DslSnapshot>(dsls);
            Collections.sort(sorted, new Comparator<DslSnapshot>() {
                public int compare(DslSnapshot a, DslSnapshot b) {
                    return a.atMs < b.atMs ? -1 : a.atMs == b.atMs ? 0 : 1;
                }
            });
            DslSnapshot merged = sorted.get(0);
            for (int i = 1; i < sorted.size(); i++) merged = merge(merged, sorted.get(i));
            // merge() keeps the first non-null, so re-merge newest-first per field:
            DslSnapshot newest = sorted.get(sorted.size() - 1);
            return new DslSnapshot(newest.atMs, newest.source,
                    latestField(sorted, 0), latestField(sorted, 1), latestField(sorted, 2),
                    latestField(sorted, 3), latestField(sorted, 4), latestField(sorted, 5),
                    latestField(sorted, 6), latestField(sorted, 7),
                    latestLongField(sorted, 0), latestLongField(sorted, 1),
                    latestLongField(sorted, 2), latestLongField(sorted, 3),
                    latestLongField(sorted, 4));
        }

        synchronized DeviceSnapshot latestDevices() {
            DeviceSnapshot best = null;
            for (DeviceSnapshot s : deviceLists) if (best == null || s.atMs >= best.atMs) best = s;
            return best;
        }

        synchronized View view(String message) { return view(message, false); }

        synchronized View view(String message, boolean busy) {
            return new View(latestQuota(), forecast(new ArrayList<QuotaSnapshot>(quotas)),
                    latestDsl(), latestDevices(), message, count(), busy);
        }

        synchronized String exportRedacted() {
            StringBuilder out = new StringBuilder();
            out.append("ModemLogin snapshots (redacted)\n");
            for (QuotaSnapshot s : quotas) {
                out.append("quota at=").append(s.atMs).append(" source=").append(s.source)
                        .append(" plan=").append(s.plan == null ? "unknown" : s.plan)
                        .append(" totalGb=").append(num(s.totalGb))
                        .append(" usedGb=").append(num(s.usedGb))
                        .append(" remainingGb=").append(num(s.remainingGb))
                        .append(" renewalAt=").append(s.renewalAtMs == null ? "unknown" : s.renewalAtMs)
                        .append('\n');
            }
            for (DslSnapshot s : dsls) {
                out.append("dsl at=").append(s.atMs).append(" source=").append(s.source)
                        .append(" downKbps=").append(num(s.downKbps))
                        .append(" upKbps=").append(num(s.upKbps))
                        .append(" snrDownDb=").append(num(s.snrDownDb))
                        .append(" snrUpDb=").append(num(s.snrUpDb))
                        .append(" attenuationDownDb=").append(num(s.attenuationDownDb))
                        .append(" attenuationUpDb=").append(num(s.attenuationUpDb))
                        .append(" crc=").append(num(s.crc)).append(" fec=").append(num(s.fec))
                        .append(" hec=").append(num(s.hec)).append('\n');
            }
            for (DeviceSnapshot s : deviceLists) {
                out.append("devices at=").append(s.atMs).append(" source=").append(s.source)
                        .append(" count=").append(s.devices.size()).append('\n');
                for (LanDevice d : s.devices) {
                    // No hostname, no local IP, no full MAC in an export that may be shared.
                    out.append("  device ").append(d.maskedMac()).append('\n');
                }
            }
            if (count() == 0) out.append("no snapshots\n");
            return out.toString();
        }

        private Double latestField(List<DslSnapshot> sorted, int field) {
            for (int i = sorted.size() - 1; i >= 0; i--) {
                DslSnapshot s = sorted.get(i);
                Double v = field == 0 ? s.downKbps : field == 1 ? s.upKbps
                        : field == 2 ? s.attainableDownKbps : field == 3 ? s.attainableUpKbps
                        : field == 4 ? s.snrDownDb : field == 5 ? s.snrUpDb
                        : field == 6 ? s.attenuationDownDb : s.attenuationUpDb;
                if (v != null) return v;
            }
            return null;
        }

        private Long latestLongField(List<DslSnapshot> sorted, int field) {
            for (int i = sorted.size() - 1; i >= 0; i--) {
                DslSnapshot s = sorted.get(i);
                Long v = field == 0 ? s.crc : field == 1 ? s.fec : field == 2 ? s.hec
                        : field == 3 ? s.uptimeSec : s.resyncCount;
                if (v != null) return v;
            }
            return null;
        }

        private void prune(long nowMs) {
            long cutoff = nowMs - RETENTION_MS;
            for (int i = quotas.size() - 1; i >= 0; i--) if (quotas.get(i).atMs < cutoff) quotas.remove(i);
            for (int i = dsls.size() - 1; i >= 0; i--) if (dsls.get(i).atMs < cutoff) dsls.remove(i);
            for (int i = deviceLists.size() - 1; i >= 0; i--)
                if (deviceLists.get(i).atMs < cutoff) deviceLists.remove(i);
            while (count() > 5000) {
                // Oldest first across kinds; history is useful, unbounded growth is not.
                long q = quotas.isEmpty() ? Long.MAX_VALUE : quotas.get(0).atMs;
                long d = dsls.isEmpty() ? Long.MAX_VALUE : dsls.get(0).atMs;
                long v = deviceLists.isEmpty() ? Long.MAX_VALUE : deviceLists.get(0).atMs;
                if (q <= d && q <= v) quotas.remove(0);
                else if (d <= v) dsls.remove(0);
                else deviceLists.remove(0);
            }
        }

        private boolean save() {
            if (file == null) return false;
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(file.getPath() + ".tmp");
            BufferedWriter out = null;
            try {
                out = new BufferedWriter(new OutputStreamWriter(
                        new FileOutputStream(tmp), StandardCharsets.UTF_8));
                for (QuotaSnapshot s : quotas) {
                    out.write("Q|" + s.atMs + "|" + s.source + "|" + num(s.totalGb) + "|"
                            + num(s.usedGb) + "|" + num(s.remainingGb) + "|"
                            + (s.renewalAtMs == null ? "" : s.renewalAtMs) + "|" + esc(s.plan));
                    out.newLine();
                }
                for (DslSnapshot s : dsls) {
                    out.write("D|" + s.atMs + "|" + s.source + "|" + num(s.downKbps) + "|"
                            + num(s.upKbps) + "|" + num(s.attainableDownKbps) + "|"
                            + num(s.attainableUpKbps) + "|" + num(s.snrDownDb) + "|"
                            + num(s.snrUpDb) + "|" + num(s.attenuationDownDb) + "|"
                            + num(s.attenuationUpDb) + "|" + num(s.crc) + "|" + num(s.fec)
                            + "|" + num(s.hec) + "|" + num(s.uptimeSec) + "|" + num(s.resyncCount));
                    out.newLine();
                }
                for (DeviceSnapshot s : deviceLists) {
                    StringBuilder line = new StringBuilder("V|" + s.atMs + "|" + s.source);
                    for (LanDevice d : s.devices) {
                        line.append('|').append(esc(d.hostname)).append(',')
                                .append(esc(d.ip)).append(',').append(esc(d.mac));
                    }
                    out.write(line.toString());
                    out.newLine();
                }
                out.flush();
                out.close();
                out = null;
                // Rename over the old file where the filesystem allows it; deleting first
                // would lose the whole history if the rename then failed.
                if (tmp.renameTo(file)) return true;
                if (file.exists() && !file.delete()) return false;
                return tmp.renameTo(file);
            } catch (Exception e) {
                return false;
            } finally {
                if (out != null) try { out.close(); } catch (Exception ignored) { }
            }
        }

        private void parseLine(String line) {
            String[] f = line.split("\\|", -1);
            if ("Q".equals(f[0]) && f.length == 8) {
                QuotaSnapshot s = new QuotaSnapshot(Long.parseLong(f[1]), Source.valueOf(f[2]),
                        unesc(f[7]), parseDouble(f[3]), parseDouble(f[4]), parseDouble(f[5]),
                        f[6].length() == 0 ? null : Long.valueOf(f[6]));
                if (s.usable() && s.source != Source.SYNTHETIC_FIXTURE) quotas.add(s);
                else corruptLines++;
            } else if ("D".equals(f[0]) && f.length == 16) {
                DslSnapshot s = new DslSnapshot(Long.parseLong(f[1]), Source.valueOf(f[2]),
                        parseDouble(f[3]), parseDouble(f[4]), parseDouble(f[5]), parseDouble(f[6]),
                        parseDouble(f[7]), parseDouble(f[8]), parseDouble(f[9]), parseDouble(f[10]),
                        parseLong(f[11]), parseLong(f[12]), parseLong(f[13]), parseLong(f[14]),
                        parseLong(f[15]));
                if (s.hasAny() && s.source != Source.SYNTHETIC_FIXTURE) dsls.add(s);
                else corruptLines++;
            } else if ("V".equals(f[0]) && f.length >= 4) {
                List<LanDevice> devices = new ArrayList<LanDevice>();
                for (int i = 3; i < f.length; i++) {
                    String[] d = f[i].split(",", -1);
                    if (d.length == 3 && isIpv4(unesc(d[1])) && isMac(unesc(d[2])))
                        devices.add(new LanDevice(unesc(d[0]), unesc(d[1]), unesc(d[2])));
                }
                Source source = Source.valueOf(f[2]);
                if (!devices.isEmpty() && source != Source.SYNTHETIC_FIXTURE)
                    deviceLists.add(new DeviceSnapshot(Long.parseLong(f[1]), source, devices));
                else corruptLines++;
            } else {
                corruptLines++;
            }
        }
    }

    // ------------------------------------------------------------------ parsers

    private static final Pattern NUMBER_UNIT = Pattern.compile(
            "(-?[0-9]+(?:[.,][0-9]+)?)\\s*(GB|GiB|MB|MiB|جيجا|جيجابايت|ميجا)",
            Pattern.CASE_INSENSITIVE);

    /**
     * Labelled quota text only. Until the official WE portal structure is inspected with the user
     * signed in, this is proven against synthetic fixtures and must not be pointed at a guessed
     * endpoint. Missing or ambiguous labels yield null, never a guessed quota.
     */
    static QuotaSnapshot parseQuotaText(String text, long atMs, Source source) {
        if (text == null) return null;
        String normalized = normalizeDigits(text);
        Double remaining = labelledGb(normalized,
                "المتبقي", "متبقي", "remaining", "left");
        Double used = labelledGb(normalized,
                "المستهلك", "المستخدم", "used", "consumed");
        Double total = labelledGb(normalized,
                "الإجمالي", "الاجمالي", "إجمالي الباقة", "total", "حجم الباقة");
        QuotaSnapshot s = new QuotaSnapshot(atMs, source, null, total, used, remaining, null);
        return s.usable() ? s : null;
    }

    private static Double labelledGb(String text, String... labels) {
        String low = text.toLowerCase(Locale.ROOT);
        for (String label : labels) {
            int at = labelIndex(low, label.toLowerCase(Locale.ROOT));
            if (at < 0) continue;
            int from = at + label.length();
            int to = Math.min(text.length(), from + 48);
            Matcher m = NUMBER_UNIT.matcher(text.substring(from, to));
            if (!m.find()) continue;
            double value = Double.parseDouble(m.group(1).replace(',', '.'));
            String unit = m.group(2);
            if (unit != null && (unit.equalsIgnoreCase("MB") || unit.equalsIgnoreCase("MiB")
                    || unit.equals("ميجا"))) value /= 1024.0;
            if (value >= 0) return value;
        }
        return null;
    }

    /** Visible-label DSL parser. Unknown labels/fields stay null; a login document yields empty. */
    static DslSnapshot parseDslHtml(String html, long atMs, Source source) {
        DslSnapshot empty = new DslSnapshot(atMs, source, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
        if (html == null || isLoginDocument(html)) return empty;
        String text = visibleText(html);
        return new DslSnapshot(atMs, source,
                labelledRateKbps(text, "downstream rate", "downstream sync", "sync downstream",
                        "سرعة التنزيل", "سرعة التحميل"),
                labelledRateKbps(text, "upstream rate", "upstream sync", "sync upstream",
                        "سرعة الرفع"),
                labelledRateKbps(text, "attainable downstream", "max downstream",
                        "أقصى سرعة تنزيل"),
                labelledRateKbps(text, "attainable upstream", "max upstream",
                        "أقصى سرعة رفع"),
                plausibleDb(labelledNumber(text, "snr margin downstream", "downstream snr",
                        "هامش الضوضاء للتنزيل", "snr downstream"), -10, 60),
                plausibleDb(labelledNumber(text, "snr margin upstream", "upstream snr",
                        "هامش الضوضاء للرفع", "snr upstream"), -10, 60),
                plausibleDb(labelledNumber(text, "attenuation downstream",
                        "downstream attenuation", "توهين التنزيل"), 0, 100),
                plausibleDb(labelledNumber(text, "attenuation upstream",
                        "upstream attenuation", "توهين الرفع"), 0, 100),
                labelledLong(text, "crc errors", "crc"),
                labelledLong(text, "fec errors", "fec"),
                labelledLong(text, "hec errors", "hec"),
                labelledLong(text, "dsl uptime", "line uptime", "مدة تشغيل الخط"),
                labelledLong(text, "resync count", "resyncs", "عدد إعادة المزامنة"));
    }

    /** Latin labels need word boundaries so "unused" never reads as "used". */
    private static int labelIndex(String lowText, String lowLabel) {
        int from = 0;
        while (true) {
            int at = lowText.indexOf(lowLabel, from);
            if (at < 0) return -1;
            boolean latin = lowLabel.length() > 0 && lowLabel.charAt(0) >= 'a'
                    && lowLabel.charAt(0) <= 'z';
            if (!latin) return at;
            boolean beforeOk = at == 0 || !Character.isLetter(lowText.charAt(at - 1));
            int end = at + lowLabel.length();
            boolean afterOk = end >= lowText.length()
                    || !Character.isLetter(lowText.charAt(end));
            if (beforeOk && afterOk) return at;
            from = at + 1;
        }
    }

    private static Double labelledRateKbps(String text, String... labels) {
        String low = text.toLowerCase(Locale.ROOT);
        for (String label : labels) {
            int at = labelIndex(low, label.toLowerCase(Locale.ROOT));
            if (at < 0) continue;
            int from = at + label.length();
            String window = labelWindow(text, from);
            Matcher m = Pattern.compile(
                    "(-?[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?|-?[0-9]+(?:\\.[0-9]+)?)"
                            + "\\s*(gbps|mbps|kbps|gb/s|mb/s|kb/s)?",
                    Pattern.CASE_INSENSITIVE).matcher(window);
            if (!m.find()) continue;
            double value = Double.parseDouble(m.group(1).replace(",", ""));
            String unit = m.group(2);
            if (unit != null && unit.toLowerCase(Locale.ROOT).startsWith("g")) value *= 1000000.0;
            else if (unit != null && unit.toLowerCase(Locale.ROOT).startsWith("m")) value *= 1000.0;
            if (value >= 0 && value <= 10000000.0) return value;
        }
        return null;
    }

    /**
     * The rest of the label's line plus the next line (label cell, then value cell). A missing
     * value ("--") therefore cannot steal the next row's number.
     */
    private static String labelWindow(String text, int from) {
        int end = Math.min(text.length(), from + 64);
        int firstNewline = text.indexOf('\n', from);
        if (firstNewline >= 0 && firstNewline < end) {
            int secondNewline = text.indexOf('\n', firstNewline + 1);
            if (secondNewline >= 0) end = Math.min(end, secondNewline);
        }
        return text.substring(from, end);
    }

    private static Double labelledNumber(String text, String... labels) {
        String low = text.toLowerCase(Locale.ROOT);
        for (String label : labels) {
            int at = labelIndex(low, label.toLowerCase(Locale.ROOT));
            if (at < 0) continue;
            int from = at + label.length();
            Matcher m = Pattern.compile(
                    "-?[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?|-?[0-9]+(?:\\.[0-9]+)?")
                    .matcher(labelWindow(text, from));
            if (m.find()) return Double.parseDouble(m.group().replace(",", ""));
        }
        return null;
    }

    private static Double plausibleDb(Double value, double lo, double hi) {
        return value == null || value < lo || value > hi ? null : value;
    }

    private static Long labelledLong(String text, String... labels) {
        Double value = labelledNumber(text, labels);
        return value == null || value < 0 ? null : Math.round(value);
    }

    private static final Pattern ROW = Pattern.compile("(?is)<tr\\b[^>]*>(.*?)</tr>");
    private static final Pattern CELL = Pattern.compile("(?is)<t[dh]\\b[^>]*>(.*?)</t[dh]>");
    private static final Pattern IPV4 = Pattern.compile(
            "\\b(?:(?:25[0-5]|2[0-4][0-9]|1?[0-9]{1,2})\\.){3}(?:25[0-5]|2[0-4][0-9]|1?[0-9]{1,2})\\b");
    private static final Pattern MAC = Pattern.compile(
            "\\b[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5}\\b");

    /**
     * Device rows only when a row carries both IPv4 and MAC. That pair is the documented synthetic
     * fixture shape; whether this firmware exposes such a table is exactly what discovery on the
     * user's router must prove. A login document yields no devices.
     */
    static List<LanDevice> parseDevicesHtml(String html) {
        List<LanDevice> out = new ArrayList<LanDevice>();
        if (html == null || isLoginDocument(html)) return out;
        Set<String> seen = new LinkedHashSet<String>();
        Matcher rows = ROW.matcher(html);
        while (rows.find()) {
            String row = rows.group(1);
            String text = visibleText(row);
            Matcher ip = IPV4.matcher(text);
            Matcher mac = MAC.matcher(text);
            if (!ip.find() || !mac.find()) continue;
            String ipValue = ip.group();
            String macValue = mac.group().toUpperCase(Locale.ROOT);
            if (!seen.add(macValue + "|" + ipValue)) continue;
            String hostname = null;
            Matcher cells = CELL.matcher(row);
            while (cells.find()) {
                String cell = visibleText(cells.group(1)).trim();
                if (cell.length() == 0 || cell.length() > 64) continue;
                if (IPV4.matcher(cell).find() || MAC.matcher(cell).find()) continue;
                String low = cell.toLowerCase(Locale.ROOT);
                if (low.contains("hostname") || low.contains("device") || low.contains("mac")
                        || low.contains("ip address") || low.equals("connected")) continue;
                hostname = cell;
                break;
            }
            out.add(new LanDevice(hostname, ipValue, macValue));
        }
        return out;
    }

    /** The confirmed login document: username + password + token machinery together. */
    static boolean isLoginDocument(String html) {
        if (html == null) return false;
        String low = html.toLowerCase(Locale.ROOT);
        return low.contains("frm_username") && low.contains("frm_password")
                && (low.contains("frm_logintoken") || low.contains("logintoken_lua.lua"));
    }

    static String visibleText(String html) {
        if (html == null) return "";
        String text = html.replaceAll("(?is)<!--.*?-->", " ")
                .replaceAll("(?is)<[^>]+style\\s*=\\s*[\"'][^\"']*display\\s*:\\s*none[^>]*>.*?</[^>]+>", " ")
                .replaceAll("(?is)<script\\b.*?</script>", " ")
                .replaceAll("(?is)<style\\b.*?</style>", " ")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(td|th|tr|div|p|li)>", "\n")
                .replaceAll("<[^>]+>", " ")
                .replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">");
        return normalizeDigits(text).replaceAll("[ \\t]+", " ");
    }

    static String normalizeDigits(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '٠' && c <= '٩') out.append((char) ('0' + c - '٠'));
            else if (c >= '۰' && c <= '۹') out.append((char) ('0' + c - '۰'));
            else if (c == '٫') out.append('.');
            else if (c == '٬') { /* thousands separator */ }
            else out.append(c);
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ discovery

    interface PageReader {
        LegacyTlsProxy.Page read(String path);
    }

    static final class Discovery {
        DslSnapshot dsl;
        DeviceSnapshot devices;
        final List<String> readPages = new ArrayList<String>();
        final List<String> unreadPages = new ArrayList<String>();
        boolean sessionDropped;
        String message;
    }

    /**
     * GET-only discovery over an explicit allowlist: the router home page, the status pages
     * already documented in this codebase, and status-like pages linked by an actual href from
     * that home page. Pages the user visited are deliberately NOT replayed: a visited path may be
     * an action (logout/delete/apply) and re-GETting it would not be read-only. If the home page
     * cannot be read or returns the login document, discovery stops and saves nothing.
     */
    static Discovery discover(PageReader reader, List<String> visited, long nowMs) {
        Discovery result = new Discovery();
        if (reader == null) {
            result.message = "لسه ما اتصلتش بالراوتر. افتح صفحة الراوتر وسجّل الدخول الأول.";
            return result;
        }
        // Documented pages first, so a cap can never starve them.
        List<String> order = new ArrayList<String>();
        order.add("/");
        order.add("/getpage.gch?pid=1002&nextpage=status_wan_t.gch");
        order.add("/getpage.gch?pid=1002&nextpage=net_dhcp_t.gch");
        order.add("/getpage.gch?pid=1002&nextpage=net_wlan_statistics_t.gch");

        Map<String, LanDevice> devices = new LinkedHashMap<String, LanDevice>();
        DslSnapshot merged = null;
        for (int i = 0; i < order.size() && i < 12; i++) {
            String path = order.get(i);
            LegacyTlsProxy.Page page;
            try {
                page = reader.read(path);
            } catch (Exception e) {
                result.unreadPages.add(shortName(path));
                if ("/".equals(path)) break;
                continue;
            }
            if (page == null || !page.ok() || page.body == null) {
                result.unreadPages.add(shortName(path));
                if ("/".equals(path)) break;
                continue;
            }
            if (isLoginDocument(page.body)) {
                result.sessionDropped = true;
                result.unreadPages.add(shortName(path));
                break;
            }
            result.readPages.add(shortName(path));
            if ("/".equals(path)) {
                for (String linked : linkedStatusPages(page.body)) {
                    if (order.size() >= 12) break;
                    if (!order.contains(linked)) order.add(linked);
                }
            }
            DslSnapshot parsed = parseDslHtml(page.body, nowMs, Source.ROUTER_PAGE);
            if (parsed.hasAny()) merged = merged == null ? parsed : merge(merged, parsed);
            for (LanDevice device : parseDevicesHtml(page.body))
                devices.put(device.mac + "|" + device.ip, device);
        }
        if (result.sessionDropped) {
            // Partial data from a session that dropped mid-read is discarded, not saved.
            result.dsl = null;
            result.devices = null;
            result.message = "جلسة الراوتر مش مسجّلة أو انتهت أثناء القراءة، فما اتحفظش أي بيانات جزئية. افتح صفحة الراوتر وسجّل الدخول، وبعدين جرّب الاكتشاف تاني.";
            return result;
        }
        result.dsl = merged;
        if (!devices.isEmpty())
            result.devices = new DeviceSnapshot(nowMs, Source.ROUTER_PAGE,
                    new ArrayList<LanDevice>(devices.values()));
        if (result.dsl != null || result.devices != null) {
            result.message = "اتقرأت بيانات حقيقية من صفحات الراوتر قراءة فقط.";
        } else if (!result.readPages.isEmpty()) {
            result.message = "اتقرأت صفحات الراوتر، لكن مفيش حقول DSL أو أجهزة معروفة فيها لسه؛ القيم غير متاحة ومش هنخمّنها.";
        } else {
            result.message = "ما اتقرأتش أي صفحة من الراوتر. تأكد إنك على واي فاي البيت ومسجّل الدخول.";
        }
        return result;
    }

    private static DslSnapshot merge(DslSnapshot a, DslSnapshot b) {
        return new DslSnapshot(b.atMs, Source.ROUTER_PAGE,
                first(a.downKbps, b.downKbps), first(a.upKbps, b.upKbps),
                first(a.attainableDownKbps, b.attainableDownKbps),
                first(a.attainableUpKbps, b.attainableUpKbps),
                first(a.snrDownDb, b.snrDownDb), first(a.snrUpDb, b.snrUpDb),
                first(a.attenuationDownDb, b.attenuationDownDb),
                first(a.attenuationUpDb, b.attenuationUpDb),
                first(a.crc, b.crc), first(a.fec, b.fec), first(a.hec, b.hec),
                first(a.uptimeSec, b.uptimeSec), first(a.resyncCount, b.resyncCount));
    }

    private static List<String> linkedStatusPages(String home) {
        List<String> out = new ArrayList<String>();
        Matcher m = Pattern.compile("(?is)href\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))")
                .matcher(home);
        Set<String> seen = new LinkedHashSet<String>();
        while (m.find()) {
            String href = m.group(1) != null ? m.group(1)
                    : m.group(2) != null ? m.group(2) : m.group(3);
            if (href == null) continue;
            href = href.trim().replace("&amp;", "&");
            String name = null;
            Matcher next = Pattern.compile("(?i)nextpage=([A-Za-z0-9_\\-]+\\.(?:gch|lua|html?))")
                    .matcher(href);
            if (next.find()) name = next.group(1);
            else {
                Matcher file = Pattern.compile("(?i)([A-Za-z0-9_\\-]+\\.(?:gch|lua|html?))$")
                        .matcher(href.split("[?#]", 2)[0]);
                if (file.find()) name = file.group(1);
            }
            if (name == null) continue;
            String low = name.toLowerCase(Locale.ROOT);
            if (!(low.contains("dsl") || low.contains("status") || low.contains("wan")
                    || low.contains("lan") || low.contains("dhcp") || low.contains("wlan")
                    || low.contains("device") || low.contains("client"))) continue;
            if (isActionName(low)) continue;
            if (!seen.add(low)) continue;
            out.add(name.indexOf(".gch") >= 0
                    ? "/getpage.gch?pid=1002&nextpage=" + name : "/" + name);
        }
        return out;
    }

    private static boolean isActionName(String low) {
        String[] actions = {"logout", "delete", "apply", "reboot", "restart", "remove",
                "add", "edit", "save", "set", "config", "download", "export", "backup",
                "reset", "upgrade", "firmware"};
        for (String action : actions) if (low.contains(action)) return true;
        return false;
    }

    static boolean isDiscoverablePath(String path) {
        if (path == null || path.length() == 0 || path.startsWith("http")) return false;
        String low = path.toLowerCase(Locale.ROOT);
        String[] notPages = {".css", ".js", ".png", ".jpg", ".jpeg", ".gif", ".ico", ".svg",
                ".woff", ".woff2", ".ttf", ".cgi"};
        for (String ext : notPages) if (low.contains(ext)) return false;
        // A visited download/export/log path is not a status page: re-GETting it could pull a
        // file again. Discovery only re-reads pages, never file endpoints.
        String[] notStatus = {"download", "export", "backup", "config", "logfile", "syslog",
                "logout", "delete", "apply", "reboot", "restart", "remove", "reset"};
        for (String word : notStatus) if (low.contains(word)) return false;
        return low.equals("/") || low.contains(".gch") || low.contains(".lua")
                || low.contains(".html") || low.contains(".htm") || low.contains("pid=");
    }

    private static String shortName(String path) {
        int i = path.indexOf("nextpage=");
        return i >= 0 ? path.substring(i + 9) : path;
    }

    private static boolean sameDsl(DslSnapshot a, DslSnapshot b) {
        return eq(a.downKbps,b.downKbps) && eq(a.upKbps,b.upKbps)
                && eq(a.attainableDownKbps,b.attainableDownKbps)
                && eq(a.attainableUpKbps,b.attainableUpKbps)
                && eq(a.snrDownDb,b.snrDownDb) && eq(a.snrUpDb,b.snrUpDb)
                && eq(a.attenuationDownDb,b.attenuationDownDb)
                && eq(a.attenuationUpDb,b.attenuationUpDb)
                && eq(a.crc,b.crc) && eq(a.fec,b.fec) && eq(a.hec,b.hec);
    }

    private static boolean sameDevices(DeviceSnapshot a, DeviceSnapshot b) {
        if (a.devices.size() != b.devices.size()) return false;
        Set<String> seen = new LinkedHashSet<String>();
        for (LanDevice d : a.devices) seen.add(d.mac + "|" + d.ip + "|" + d.hostname);
        for (LanDevice d : b.devices)
            if (!seen.contains(d.mac + "|" + d.ip + "|" + d.hostname)) return false;
        return true;
    }

    private static boolean eq(Object a, Object b) { return a == null ? b == null : a.equals(b); }

    // ------------------------------------------------------------------ helpers

    private static String clean(String s) {
        if (s == null) return null;
        String trimmed = s.trim();
        return trimmed.length() == 0 ? null : trimmed;
    }

    private static Double nonNegative(Double v) {
        return v == null || v.isNaN() || v.isInfinite() || v < 0 ? null : v;
    }

    private static Long nonNegative(Long v) { return v == null || v < 0 ? null : v; }

    private static Double finite(Double v) {
        return v == null || v.isNaN() || v.isInfinite() ? null : v;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static <T> T first(T a, T b) { return a != null ? a : b; }

    private static String num(Double v) { return v == null ? "" : String.valueOf(v); }
    private static String num(Long v) { return v == null ? "" : String.valueOf(v); }

    private static Double parseDouble(String s) {
        return s == null || s.length() == 0 ? null : Double.valueOf(s);
    }

    private static Long parseLong(String s) {
        return s == null || s.length() == 0 ? null : Long.valueOf(s);
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("%", "%25").replace("|", "%7C").replace(",", "%2C")
                .replace("\n", "%0A").replace("\r", "%0D");
    }

    private static String unesc(String s) {
        if (s == null || s.length() == 0) return null;
        return s.replace("%0D", "\r").replace("%0A", "\n").replace("%2C", ",")
                .replace("%7C", "|").replace("%25", "%");
    }

    private static boolean isIpv4(String s) { return s != null && IPV4.matcher(s).matches(); }
    private static boolean isMac(String s) { return s != null && MAC.matcher(s).matches(); }
}
