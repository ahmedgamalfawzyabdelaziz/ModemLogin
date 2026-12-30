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
 * accept visible DSL labels (including the firmware's Up/Down pairs) or explicit client blocks.
 * Router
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
        final Double outputPowerDownDbm, outputPowerUpDbm;
        final Long crc, fec, hec, uptimeSec, resyncCount;
        final Long crcDown, crcUp, fecDown, fecUp;
        final Long interleaveDepthDown, interleaveDepthUp;
        final Double interleaveDelayDownMs, interleaveDelayUpMs;
        final Long inpDown, inpUp;
        final String linkStatus, modulationType, dataPath, profile, showtime, linkEncap;

        DslSnapshot(long atMs, Source source, Double downKbps, Double upKbps,
                    Double attainableDownKbps, Double attainableUpKbps,
                    Double snrDownDb, Double snrUpDb, Double attenuationDownDb,
                    Double attenuationUpDb, Long crc, Long fec, Long hec,
                    Long uptimeSec, Long resyncCount) {
            this(atMs, source, downKbps, upKbps, attainableDownKbps, attainableUpKbps,
                    snrDownDb, snrUpDb, attenuationDownDb, attenuationUpDb, null, null,
                    crc, fec, hec, uptimeSec, resyncCount, crc, null, fec, null,
                    null, null, null, null, null, null, null, null, null, null, null, null);
        }

        DslSnapshot(long atMs, Source source, Double downKbps, Double upKbps,
                    Double attainableDownKbps, Double attainableUpKbps,
                    Double snrDownDb, Double snrUpDb, Double attenuationDownDb,
                    Double attenuationUpDb, Double outputPowerDownDbm, Double outputPowerUpDbm,
                    Long crc, Long fec, Long hec, Long uptimeSec, Long resyncCount,
                    Long crcDown, Long crcUp, Long fecDown, Long fecUp,
                    Long interleaveDepthDown, Long interleaveDepthUp,
                    Double interleaveDelayDownMs, Double interleaveDelayUpMs,
                    Long inpDown, Long inpUp, String linkStatus, String modulationType,
                    String dataPath, String profile, String showtime, String linkEncap) {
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
            this.outputPowerDownDbm = finite(outputPowerDownDbm);
            this.outputPowerUpDbm = finite(outputPowerUpDbm);
            this.crcDown = nonNegative(crcDown != null ? crcDown : crc);
            this.crcUp = nonNegative(crcUp);
            this.fecDown = nonNegative(fecDown != null ? fecDown : fec);
            this.fecUp = nonNegative(fecUp);
            this.crc = this.crcDown;
            this.fec = this.fecDown;
            this.hec = nonNegative(hec);
            this.uptimeSec = nonNegative(uptimeSec);
            this.resyncCount = nonNegative(resyncCount);
            this.interleaveDepthDown = nonNegative(interleaveDepthDown);
            this.interleaveDepthUp = nonNegative(interleaveDepthUp);
            this.interleaveDelayDownMs = nonNegative(interleaveDelayDownMs);
            this.interleaveDelayUpMs = nonNegative(interleaveDelayUpMs);
            this.inpDown = nonNegative(inpDown);
            this.inpUp = nonNegative(inpUp);
            this.linkStatus = clean(linkStatus);
            this.modulationType = clean(modulationType);
            this.dataPath = clean(dataPath);
            this.profile = clean(profile);
            this.showtime = clean(showtime);
            this.linkEncap = clean(linkEncap);
        }

        boolean hasAny() {
            return downKbps != null || upKbps != null || attainableDownKbps != null
                    || attainableUpKbps != null || snrDownDb != null || snrUpDb != null
                    || attenuationDownDb != null || attenuationUpDb != null
                    || outputPowerDownDbm != null || outputPowerUpDbm != null
                    || crcDown != null || crcUp != null || fecDown != null || fecUp != null
                    || hec != null || uptimeSec != null || resyncCount != null
                    || linkStatus != null || modulationType != null || profile != null;
        }

        int fieldCount() {
            Object[] values = {downKbps, upKbps, attainableDownKbps, attainableUpKbps,
                    snrDownDb, snrUpDb, attenuationDownDb, attenuationUpDb,
                    outputPowerDownDbm, outputPowerUpDbm, crcDown, crcUp, fecDown, fecUp,
                    linkStatus, modulationType, dataPath, profile, showtime, linkEncap};
            int n = 0;
            for (Object v : values) if (v != null) n++;
            return n;
        }
    }

    static final class LanDevice {
        final String hostname; // null = unknown; never an SSID
        final String ip;       // null = unknown
        final String mac;      // null = unknown
        final String ssid;     // null = unknown; local display only, never exported
        final String connectionType; // WLAN / LAN / null
        final boolean ipv6Present;   // presence only: a full IPv6 address is never stored
        LanDevice(String hostname, String ip, String mac) {
            this(hostname, ip, mac, null, null, false);
        }
        LanDevice(String hostname, String ip, String mac, String ssid,
                  String connectionType, boolean ipv6Present) {
            this.hostname = clean(hostname);
            this.ip = clean(ip);
            this.mac = mac == null ? null : mac.toUpperCase(Locale.ROOT);
            this.ssid = clean(ssid);
            this.connectionType = clean(connectionType);
            this.ipv6Present = ipv6Present;
        }
        String maskedMac() {
            if (mac == null || mac.length() < 5) return "غير متاح";
            return "••:••:••:••:" + mac.substring(mac.length() - 5);
        }
        String key() {
            return (mac == null ? "" : mac) + "|" + (ip == null ? "" : ip) + "|"
                    + (hostname == null ? "" : hostname) + "|"
                    + (connectionType == null ? "" : connectionType);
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
            // The corrupt backup and temp file carry the same data, so they go too.
            if (file != null) {
                // Side files first: if one cannot go, the main history is still intact
                // and the failure message stays true.
                File[] all = { new File(file.getPath() + ".tmp"),
                        new File(file.getPath() + ".corrupt"), file };
                for (File f : all) if (f.exists() && !f.delete()) return false;
            }
            quotas.clear(); dsls.clear(); deviceLists.clear();
            corruptLines = 0; corruptBackedUp = false;
            return true;
        }

        synchronized int count() { return quotas.size() + dsls.size() + deviceLists.size(); }

        synchronized QuotaSnapshot latestQuota() {
            QuotaSnapshot best = null;
            for (QuotaSnapshot s : quotas) if (best == null || s.atMs >= best.atMs) best = s;
            return best;
        }

        synchronized DslSnapshot latestDsl() {
            // Newest snapshot only: merging fields across times would present values
            // read hours apart as one current reading.
            DslSnapshot best = null;
            for (DslSnapshot d : dsls) if (best == null || d.atMs >= best.atMs) best = d;
            return best;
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
                        .append(" crcDown=").append(num(s.crcDown))
                        .append(" crcUp=").append(num(s.crcUp))
                        .append(" fecDown=").append(num(s.fecDown))
                        .append(" fecUp=").append(num(s.fecUp))
                        .append(" linkStatus=").append(s.linkStatus == null ? "unknown" : s.linkStatus)
                        .append(" modulation=").append(s.modulationType == null ? "unknown" : s.modulationType)
                        .append(" profile=").append(s.profile == null ? "unknown" : s.profile)
                        .append('\n');
            }
            for (DeviceSnapshot s : deviceLists) {
                out.append("devices at=").append(s.atMs).append(" source=").append(s.source)
                        .append(" count=").append(s.devices.size()).append('\n');
                for (LanDevice d : s.devices) {
                    // No hostname, SSID, local IP, IPv6, or full MAC in a shared export.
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
                    out.write("D2|" + s.atMs + "|" + s.source + "|" + num(s.downKbps) + "|"
                            + num(s.upKbps) + "|" + num(s.attainableDownKbps) + "|"
                            + num(s.attainableUpKbps) + "|" + num(s.snrDownDb) + "|"
                            + num(s.snrUpDb) + "|" + num(s.attenuationDownDb) + "|"
                            + num(s.attenuationUpDb) + "|" + num(s.outputPowerDownDbm) + "|"
                            + num(s.outputPowerUpDbm) + "|" + num(s.crcDown) + "|" + num(s.crcUp)
                            + "|" + num(s.fecDown) + "|" + num(s.fecUp) + "|" + num(s.hec)
                            + "|" + num(s.uptimeSec) + "|" + num(s.resyncCount) + "|"
                            + num(s.interleaveDepthDown) + "|" + num(s.interleaveDepthUp) + "|"
                            + num(s.interleaveDelayDownMs) + "|" + num(s.interleaveDelayUpMs) + "|"
                            + num(s.inpDown) + "|" + num(s.inpUp) + "|" + esc(s.linkStatus) + "|"
                            + esc(s.modulationType) + "|" + esc(s.dataPath) + "|" + esc(s.profile)
                            + "|" + esc(s.showtime) + "|" + esc(s.linkEncap));
                    out.newLine();
                }
                for (DeviceSnapshot s : deviceLists) {
                    StringBuilder line = new StringBuilder("V2|" + s.atMs + "|" + s.source);
                    for (LanDevice d : s.devices) {
                        line.append('|').append(esc(d.hostname)).append(',')
                                .append(esc(d.ip)).append(',').append(esc(d.mac)).append(',')
                                .append(esc(d.ssid)).append(',').append(esc(d.connectionType))
                                .append(',').append(d.ipv6Present ? "1" : "0");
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
            } else if ("D2".equals(f[0]) && f.length == 32) {
                DslSnapshot s = new DslSnapshot(Long.parseLong(f[1]), Source.valueOf(f[2]),
                        parseDouble(f[3]), parseDouble(f[4]), parseDouble(f[5]), parseDouble(f[6]),
                        parseDouble(f[7]), parseDouble(f[8]), parseDouble(f[9]), parseDouble(f[10]),
                        parseDouble(f[11]), parseDouble(f[12]), parseLong(f[13]), parseLong(f[15]),
                        parseLong(f[17]), parseLong(f[18]), parseLong(f[19]),
                        parseLong(f[13]), parseLong(f[14]), parseLong(f[15]), parseLong(f[16]),
                        parseLong(f[20]), parseLong(f[21]), parseDouble(f[22]), parseDouble(f[23]),
                        parseLong(f[24]), parseLong(f[25]), unesc(f[26]), unesc(f[27]),
                        unesc(f[28]), unesc(f[29]), unesc(f[30]), unesc(f[31]));
                if (s.hasAny() && s.source != Source.SYNTHETIC_FIXTURE) dsls.add(s);
                else corruptLines++;
            } else if ("V2".equals(f[0]) && f.length >= 4) {
                List<LanDevice> devices = new ArrayList<LanDevice>();
                for (int i = 3; i < f.length; i++) {
                    String[] d = f[i].split(",", -1);
                    if (d.length == 6) {
                        String ip = unesc(d[1]), mac = unesc(d[2]);
                        if ((ip == null || isIpv4(ip)) && (mac == null || isMac(mac))
                                && (ip != null || mac != null || unesc(d[0]) != null))
                            devices.add(new LanDevice(unesc(d[0]), ip, mac, unesc(d[3]),
                                    unesc(d[4]), "1".equals(d[5])));
                    }
                }
                Source source = Source.valueOf(f[2]);
                if (!devices.isEmpty() && source != Source.SYNTHETIC_FIXTURE)
                    deviceLists.add(new DeviceSnapshot(Long.parseLong(f[1]), source, devices));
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
        // Firmware pairs are explicitly Up/Down in the label. Keep that order here:
        // pair[0] is upstream, pair[1] downstream. Never infer or swap it.
        Double[] actual = labelledPair(text, "actual rate(up/down)", "actual rate (up/down)");
        Double[] attainable = labelledPair(text, "attainable rate(up/down)",
                "attainable rate (up/down)");
        Double[] noise = labelledPair(text, "noise margin(up/down)", "noise margin (up/down)");
        Double[] attenuation = labelledPair(text, "line attenuation(up/down)",
                "line attenuation (up/down)");
        Double[] power = labelledPair(text, "output power(up/down)", "output power (up/down)");
        Long[] depth = labelledLongPair(text, "interleave depth(up/down)",
                "interleave depth (up/down)");
        Double[] delay = labelledPair(text, "interleave delay(up/down)",
                "interleave delay (up/down)");
        Long[] inp = labelledLongPair(text, "inp(up/down)", "inp (up/down)");
        Long[] crcPair = labelledLongPair(text, "crc errors(up/down)", "crc errors (up/down)");
        Long[] fecPair = labelledLongPair(text, "fec errors(up/down)", "fec errors (up/down)");
        String showtime = labelledText(text, "showtime start");
        Double down = pairDown(actual), up = pairUp(actual);
        if (down == null) down = labelledRateKbps(text, "downstream rate", "downstream sync",
                "sync downstream", "سرعة التنزيل", "سرعة التحميل");
        if (up == null) up = labelledRateKbps(text, "upstream rate", "upstream sync",
                "sync upstream", "سرعة الرفع");
        Double attDown = pairDown(attainable), attUp = pairUp(attainable);
        if (attDown == null) attDown = labelledRateKbps(text, "attainable downstream",
                "max downstream", "أقصى سرعة تنزيل");
        if (attUp == null) attUp = labelledRateKbps(text, "attainable upstream",
                "max upstream", "أقصى سرعة رفع");
        Double snrDown = plausibleDb(pairDown(noise), -10, 60);
        Double snrUp = plausibleDb(pairUp(noise), -10, 60);
        if (snrDown == null) snrDown = plausibleDb(labelledNumber(text,
                "snr margin downstream", "downstream snr", "هامش الضوضاء للتنزيل",
                "snr downstream"), -10, 60);
        if (snrUp == null) snrUp = plausibleDb(labelledNumber(text,
                "snr margin upstream", "upstream snr", "هامش الضوضاء للرفع",
                "snr upstream"), -10, 60);
        Double attDbDown = plausibleDb(pairDown(attenuation), 0, 100);
        Double attDbUp = plausibleDb(pairUp(attenuation), 0, 100);
        if (attDbDown == null) attDbDown = plausibleDb(labelledNumber(text,
                "attenuation downstream", "downstream attenuation", "توهين التنزيل"), 0, 100);
        if (attDbUp == null) attDbUp = plausibleDb(labelledNumber(text,
                "attenuation upstream", "upstream attenuation", "توهين الرفع"), 0, 100);
        Long crcDown = pairDown(crcPair), crcUp = pairUp(crcPair);
        Long fecDown = pairDown(fecPair), fecUp = pairUp(fecPair);
        if (crcDown == null && crcUp == null) crcDown = labelledLong(text, "crc errors", "crc");
        if (fecDown == null && fecUp == null) fecDown = labelledLong(text, "fec errors", "fec");
        Long uptime = parseShowtimeSeconds(showtime);
        if (uptime == null) uptime = labelledLong(text, "dsl uptime", "line uptime",
                "مدة تشغيل الخط");
        return new DslSnapshot(atMs, source, ratePlausible(down), ratePlausible(up),
                ratePlausible(attDown), ratePlausible(attUp), snrDown, snrUp,
                attDbDown, attDbUp,
                plausibleDb(pairDown(power), -30, 40), plausibleDb(pairUp(power), -30, 40),
                crcDown, fecDown, labelledLong(text, "hec errors", "hec"), uptime,
                labelledLong(text, "resync count", "resyncs", "عدد إعادة المزامنة"),
                crcDown, crcUp, fecDown, fecUp,
                pairDown(depth), pairUp(depth), pairDown(delay), pairUp(delay),
                pairDown(inp), pairUp(inp),
                labelledText(text, "link status"), labelledText(text, "modulation type"),
                labelledText(text, "data path(up/down)", "data path (up/down)", "data path"),
                labelledText(text, "profile"), showtime, labelledText(text, "linkencap"));
    }

    private static Double ratePlausible(Double v) {
        return v == null || v < 0 || v > 10000000.0 ? null : v;
    }
    private static Double pairUp(Double[] pair) { return pair == null ? null : pair[0]; }
    private static Double pairDown(Double[] pair) { return pair == null ? null : pair[1]; }
    private static Long pairUp(Long[] pair) { return pair == null ? null : pair[0]; }
    private static Long pairDown(Long[] pair) { return pair == null ? null : pair[1]; }

    /** Value on the label's line or the next non-empty line (label cell, then value cell). */
    private static String labelledValue(String text, String... labels) {
        String[] lines = text.split("\n");
        for (String label : labels) {
            String wanted = label.toLowerCase(Locale.ROOT);
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].trim();
                String low = line.toLowerCase(Locale.ROOT);
                if (low.equals(wanted)) {
                    for (int j = i + 1; j < lines.length; j++) {
                        String value = lines[j].trim();
                        if (value.length() > 0) return value;
                    }
                    return null;
                }
                if (low.startsWith(wanted) && line.length() > label.length()) {
                    char next = line.charAt(label.length());
                    if (next == ':' || next == '=' || next == ' ' || next == '\t') {
                        String value = line.substring(label.length()).replaceFirst("^[:=\\s]+", "")
                                .trim();
                        if (value.length() > 0) return value;
                    }
                }
            }
        }
        return null;
    }

    private static String labelledText(String text, String... labels) {
        String value = labelledValue(text, labels);
        if (value == null) return null;
        value = value.trim();
        if (value.length() == 0 || value.length() > 80 || "--".equals(value)
                || "n/a".equalsIgnoreCase(value)) return null;
        return value;
    }

    private static Double[] labelledPair(String text, String... labels) {
        String value = labelledValue(text, labels);
        if (value == null) return null;
        Matcher m = Pattern.compile(
                "(-?[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?|-?[0-9]+(?:\\.[0-9]+)?)"
                        + "\\s*/\\s*"
                        + "(-?[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?|-?[0-9]+(?:\\.[0-9]+)?)"
                        + "\\s*(gbps|mbps|kbps|dbm|db|ms|symbols)?",
                Pattern.CASE_INSENSITIVE).matcher(value);
        if (!m.find()) return null;
        double up = Double.parseDouble(m.group(1).replace(",", ""));
        double down = Double.parseDouble(m.group(2).replace(",", ""));
        String unit = m.group(3);
        if (unit != null && unit.equalsIgnoreCase("gbps")) { up *= 1000000.0; down *= 1000000.0; }
        else if (unit != null && unit.equalsIgnoreCase("mbps")) { up *= 1000.0; down *= 1000.0; }
        return new Double[]{up, down};
    }

    private static Long[] labelledLongPair(String text, String... labels) {
        Double[] pair = labelledPair(text, labels);
        if (pair == null || pair[0] < 0 || pair[1] < 0) return null;
        return new Long[]{Math.round(pair[0]), Math.round(pair[1])};
    }

    private static Long parseShowtimeSeconds(String showtime) {
        if (showtime == null) return null;
        Matcher m = Pattern.compile(
                "(?i)(?:([0-9]+)\\s*d(?:ays?)?\\s*)?([0-9]+)\\s*h\\s*([0-9]+)\\s*min\\s*([0-9]+)\\s*s")
                .matcher(showtime);
        if (!m.find()) return null;
        long days = m.group(1) == null ? 0 : Long.parseLong(m.group(1));
        return ((days * 24 + Long.parseLong(m.group(2))) * 60
                + Long.parseLong(m.group(3))) * 60 + Long.parseLong(m.group(4));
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
     * Explicit Client-N blocks (the firmware's WLAN/LAN Client Status shape) plus the older
     * one-row IP+MAC table. A block is parsed only inside its own boundaries, so one client's
     * address can never pair with another's MAC. IPv6 is recorded as presence only.
     */
    static List<LanDevice> parseDevicesHtml(String html) {
        List<LanDevice> out = new ArrayList<LanDevice>();
        if (html == null || isLoginDocument(html)) return out;
        Set<String> seen = new LinkedHashSet<String>();
        String text = visibleText(html);
        String[] lines = text.split("\n");
        String section = null;
        int i = 0;
        while (i < lines.length) {
            String line = lines[i].trim();
            String low = line.toLowerCase(Locale.ROOT);
            if (low.contains("wlan client status")) section = "WLAN";
            else if (low.contains("lan client status")) section = "LAN";
            Matcher client = Pattern.compile("(?i)^client[- ]?([0-9]+)$").matcher(line);
            if (!client.matches()) { i++; continue; }
            String name = null, ssid = null, ip = null, mac = null;
            boolean ipv6 = false;
            i++;
            while (i < lines.length) {
                String current = lines[i].trim();
                String currentLow = current.toLowerCase(Locale.ROOT);
                if (Pattern.compile("(?i)^client[- ]?[0-9]+$").matcher(current).matches()
                        || currentLow.contains("wlan client status")
                        || currentLow.contains("lan client status")
                        || currentLow.equals("lan status")) break;
                // Multi-column rows flatten to label, value, label, value.
                if (isDeviceLabel(currentLow)) {
                    String value = nextNonEmpty(lines, i + 1);
                    if (value != null && !isDeviceLabel(value.toLowerCase(Locale.ROOT))) {
                        if (currentLow.equals("ssid")) ssid = cleanDeviceValue(value);
                        else if (currentLow.equals("name")) name = cleanDeviceValue(value);
                        else if (currentLow.startsWith("ipv4")) {
                            Matcher m = IPV4.matcher(value);
                            if (m.find()) ip = m.group();
                        } else if (currentLow.startsWith("mac")) {
                            Matcher m = MAC.matcher(value);
                            if (m.find()) mac = m.group().toUpperCase(Locale.ROOT);
                        } else if (currentLow.startsWith("ipv6")) {
                            ipv6 = isIpv6Value(value);
                        }
                    }
                }
                i++;
            }
            if (ip != null || mac != null || name != null) {
                LanDevice device = new LanDevice(name, ip, mac, ssid, section, ipv6);
                if (seen.add(device.key())) out.add(device);
            }
        }
        if (!out.isEmpty()) return out;
        Matcher rows = ROW.matcher(html);
        while (rows.find()) {
            String row = rows.group(1);
            String rowText = visibleText(row);
            Matcher ip = IPV4.matcher(rowText);
            Matcher mac = MAC.matcher(rowText);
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

    private static boolean isDeviceLabel(String low) {
        return low.equals("ssid") || low.equals("name") || low.startsWith("ipv4")
                || low.startsWith("ipv6") || low.startsWith("mac address") || low.equals("mac");
    }

    private static String nextNonEmpty(String[] lines, int from) {
        for (int i = from; i < lines.length; i++) {
            String value = lines[i].trim();
            if (value.length() > 0) return value;
        }
        return null;
    }

    private static String cleanDeviceValue(String value) {
        if (value == null) return null;
        String cleaned = value.trim();
        if (cleaned.length() == 0 || cleaned.length() > 64 || "--".equals(cleaned)
                || "n/a".equalsIgnoreCase(cleaned)) return null;
        return cleaned;
    }

    private static boolean isIpv6Value(String value) {
        if (value == null) return false;
        String v = value.trim();
        return v.contains(":") && !"::".equals(v)
                && Pattern.compile("(?i)^[0-9a-f:]+(?:/[0-9]+)?$").matcher(v).matches();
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
     * GET-only discovery over a strict allowlist. It follows only explicit hrefs whose visible
     * label or page name is a status label (Internet, Local Network, DSL, WLAN/LAN client,
     * status), to depth two, preserving a numeric pid but dropping every other query parameter.
     * Action words in the label, page name, or query reject the link outright. Pages the user
     * actually visited are re-read only when they pass that same strict status test. If the home
     * page cannot be read or returns the login document, discovery stops and saves nothing.
     */
    static Discovery discover(PageReader reader, List<String> visited, long nowMs) {
        Discovery result = new Discovery();
        if (reader == null) {
            result.message = "لسه ما اتصلتش بالراوتر. افتح صفحة الراوتر وسجّل الدخول الأول.";
            return result;
        }
        List<String[]> queue = new ArrayList<String[]>(); // path, depth
        Set<String> queued = new LinkedHashSet<String>();
        enqueue(queue, queued, "/", 0);
        // Documented pages next, so a cap can never starve them.
        enqueue(queue, queued, "/getpage.gch?pid=1002&nextpage=status_wan_t.gch", 1);
        enqueue(queue, queued, "/getpage.gch?pid=1002&nextpage=net_dhcp_t.gch", 1);
        enqueue(queue, queued, "/getpage.gch?pid=1002&nextpage=net_wlan_statistics_t.gch", 1);
        if (visited != null) {
            for (String path : visited) {
                String safe = safeStatusPath(path, "");
                if (safe != null) enqueue(queue, queued, safe, 1);
            }
        }
        Map<String, LanDevice> devices = new LinkedHashMap<String, LanDevice>();
        DslSnapshot bestDsl = null;
        for (int i = 0; i < queue.size() && i < 16; i++) {
            String path = queue.get(i)[0];
            int depth = Integer.parseInt(queue.get(i)[1]);
            LegacyTlsProxy.Page page;
            try {
                page = reader.read(path);
            } catch (Exception e) {
                result.unreadPages.add(shortName(path));
                if ("/".equals(path)) break;
                continue;
            }
            if (page == null || !page.ok() || page.body == null || hasSessionError(page.body)) {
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
            if (depth < 2) {
                for (String linked : linkedStatusPages(page.body)) {
                    if (queue.size() >= 16) break;
                    enqueue(queue, queued, linked, depth + 1);
                }
            }
            DslSnapshot parsed = parseDslHtml(page.body, nowMs, Source.ROUTER_PAGE);
            // Most complete single page wins; fields are never merged across pages/times.
            if (parsed.hasAny() && (bestDsl == null
                    || parsed.fieldCount() > bestDsl.fieldCount())) bestDsl = parsed;
            for (LanDevice device : parseDevicesHtml(page.body))
                devices.put(device.key(), device);
        }
        if (result.sessionDropped) {
            result.dsl = null;
            result.devices = null;
            result.message = "جلسة الراوتر مش مسجّلة أو انتهت أثناء القراءة، فما اتحفظش أي بيانات جزئية. افتح صفحة الراوتر وسجّل الدخول، وبعدين جرّب الاكتشاف تاني.";
            return result;
        }
        result.dsl = bestDsl;
        if (!devices.isEmpty())
            result.devices = new DeviceSnapshot(nowMs, Source.ROUTER_PAGE,
                    new ArrayList<LanDevice>(devices.values()));
        if (result.dsl != null && result.devices != null) {
            result.message = "اتقرأت بيانات الخط والأجهزة الحقيقية من صفحات الراوتر قراءة فقط.";
        } else if (result.dsl != null) {
            result.message = "اتقرأت بيانات الخط الحقيقية، لكن قائمة الأجهزة لسه غير متاحة من صفحات الراوتر.";
        } else if (result.devices != null) {
            result.message = "اتقرأت قائمة الأجهزة الحقيقية، لكن بيانات الخط لسه غير متاحة من صفحات الراوتر.";
        } else if (!result.readPages.isEmpty()) {
            result.message = "اتقرأت صفحات الراوتر، لكن مفيش حقول DSL أو أجهزة معروفة فيها لسه؛ القيم غير متاحة ومش هنخمّنها.";
        } else {
            result.message = "ما اتقرأتش أي صفحة من الراوتر. تأكد إنك على واي فاي البيت ومسجّل الدخول.";
        }
        return result;
    }

    private static void enqueue(List<String[]> queue, Set<String> queued, String path, int depth) {
        if (path != null && queued.add(path)) queue.add(new String[]{path, String.valueOf(depth)});
    }

    private static boolean hasSessionError(String body) {
        return body != null && Pattern.compile("(?is)<IF_ERRORSTR>\\s*[^<]+</IF_ERRORSTR>")
                .matcher(body).find();
    }

    private static List<String> linkedStatusPages(String html) {
        List<String[]> scored = new ArrayList<String[]>();
        Matcher m = Pattern.compile(
                "(?is)<a\\b[^>]*href\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))[^>]*>(.*?)</a>")
                .matcher(html);
        Set<String> seen = new LinkedHashSet<String>();
        while (m.find()) {
            String href = m.group(1) != null ? m.group(1)
                    : m.group(2) != null ? m.group(2) : m.group(3);
            if (href == null) continue;
            String label = visibleText(m.group(4)).trim();
            String safe = safeStatusPath(href.trim().replace("&amp;", "&"), label);
            if (safe == null || !seen.add(safe)) continue;
            scored.add(new String[]{safe, String.valueOf(statusScore(safe, label))});
        }
        Collections.sort(scored, new Comparator<String[]>() {
            public int compare(String[] a, String[] b) {
                return Integer.parseInt(b[1]) - Integer.parseInt(a[1]);
            }
        });
        List<String> out = new ArrayList<String>();
        for (String[] entry : scored) out.add(entry[0]);
        return out;
    }

    private static int statusScore(String path, String label) {
        String hay = (path + " " + label).toLowerCase(Locale.ROOT);
        int score = 0;
        if (hay.contains("dsl")) score += 50;
        if (hay.contains("client")) score += 45;
        if (hay.contains("wlan")) score += 30;
        if (hay.contains("internet")) score += 25;
        if (hay.contains("local network") || hay.contains("lan")) score += 20;
        if (hay.contains("status")) score += 10;
        return score;
    }

    /**
     * Strict status-page sanitizer: explicit relative page, numeric pid preserved, every other
     * query parameter dropped, action words anywhere reject. Returns null when not provably a
     * read-only status page.
     */
    static String safeStatusPath(String href, String label) {
        if (href == null) return null;
        String value = href.trim();
        String low = value.toLowerCase(Locale.ROOT);
        if (value.length() == 0 || low.startsWith("http:") || low.startsWith("https:")
                || low.startsWith("//") || low.startsWith("javascript:")
                || low.startsWith("mailto:") || low.startsWith("#")) return null;
        String hay = (value + " " + (label == null ? "" : label)).toLowerCase(Locale.ROOT);
        if (isActionName(hay)) return null;
        boolean status = hay.contains("internet") || hay.contains("local network")
                || hay.contains("dsl") || hay.contains("wlan") || hay.contains("client")
                || hay.contains("status") || hay.contains("_lan") || hay.contains("lan_")
                || hay.contains("dhcp") || hay.contains("wan");
        if (!status) return null;
        String path = value.split("#", 2)[0];
        String query = "";
        int q = path.indexOf('?');
        if (q >= 0) { query = path.substring(q + 1); path = path.substring(0, q); }
        String name = null;
        Matcher next = Pattern.compile("(?i)(?:^|&)nextpage=([A-Za-z0-9_\\-]+\\.(?:gch|lua|html?))(?:&|$)")
                .matcher(query);
        if (next.find()) name = next.group(1);
        else {
            Matcher file = Pattern.compile("(?i)([A-Za-z0-9_\\-]+\\.(?:gch|lua|html?))$")
                    .matcher(path);
            if (file.find()) name = file.group(1);
        }
        if (name == null) return null;
        String nameLow = name.toLowerCase(Locale.ROOT);
        if (isActionName(nameLow)) return null;
        if (nameLow.endsWith(".gch")) {
            String pid = "1002";
            Matcher pidMatcher = Pattern.compile("(?i)(?:^|&)pid=([0-9]{1,8})(?:&|$)")
                    .matcher(query);
            if (pidMatcher.find()) pid = pidMatcher.group(1);
            return "/getpage.gch?pid=" + pid + "&nextpage=" + name;
        }
        return "/" + name;
    }

    private static boolean isActionName(String low) {
        String[] actions = {"logout", "delete", "apply", "reboot", "restart", "remove",
                "save", "download", "export", "backup", "reset", "upgrade", "firmware",
                "kick", "disconnect", "block", "enable", "disable", "toggle", "clear",
                "release", "renew", "add_", "_add", "edit_", "_edit", "set_", "_set",
                "config", "action="};
        for (String action : actions) if (low.contains(action)) return true;
        return false;
    }

    static boolean isDiscoverablePath(String path) {
        return "/".equals(path) || safeStatusPath(path, "") != null;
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
                && eq(a.outputPowerDownDbm,b.outputPowerDownDbm)
                && eq(a.outputPowerUpDbm,b.outputPowerUpDbm)
                && eq(a.crcDown,b.crcDown) && eq(a.crcUp,b.crcUp)
                && eq(a.fecDown,b.fecDown) && eq(a.fecUp,b.fecUp) && eq(a.hec,b.hec)
                && eq(a.linkStatus,b.linkStatus) && eq(a.modulationType,b.modulationType)
                && eq(a.profile,b.profile) && eq(a.dataPath,b.dataPath);
    }

    private static boolean sameDevices(DeviceSnapshot a, DeviceSnapshot b) {
        if (a.devices.size() != b.devices.size()) return false;
        Set<String> seen = new LinkedHashSet<String>();
        for (LanDevice d : a.devices) seen.add(d.key() + "|" + d.ssid + "|" + d.ipv6Present);
        for (LanDevice d : b.devices)
            if (!seen.contains(d.key() + "|" + d.ssid + "|" + d.ipv6Present)) return false;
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
