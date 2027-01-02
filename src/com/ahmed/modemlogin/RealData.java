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

    /** How much precision the source itself showed; never upgrade rounded card values. */
    enum QuotaPrecision { UNKNOWN, WHOLE_GB_ROUNDED, DECIMAL }

    static final long RETENTION_MS = 24L * 30L * 24L * 60L * 60L * 1000L;
    private static final long DAY_MS = 24L * 60L * 60L * 1000L;

    // ------------------------------------------------------------------ quota

    /** User-stated rule: renewal on day 16 at 12:00 ص local. Not an official WE reading. */
    static long nextUserRuleRenewalMs(long nowMs) {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.Locale.US);
        c.setTimeInMillis(nowMs);
        c.set(java.util.Calendar.DAY_OF_MONTH, 16);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        if (nowMs >= c.getTimeInMillis()) c.add(java.util.Calendar.MONTH, 1);
        return c.getTimeInMillis();
    }

    static final class QuotaSnapshot {
        final long atMs;
        final Source source;
        final String plan;          // null = unknown
        final Double totalGb;       // null = unknown
        final Double usedGb;        // null = unknown
        final Double remainingGb;   // null = unknown
        final Long renewalAtMs;     // null = unknown
        final QuotaPrecision precision;
        final int totalDecimals;    // -1 = source precision unknown
        final int usedDecimals;
        final int remainingDecimals;

        QuotaSnapshot(long atMs, Source source, String plan, Double totalGb, Double usedGb,
                      Double remainingGb, Long renewalAtMs) {
            this(atMs, source, plan, totalGb, usedGb, remainingGb, renewalAtMs,
                    QuotaPrecision.UNKNOWN, -1, -1, -1);
        }

        QuotaSnapshot(long atMs, Source source, String plan, Double totalGb, Double usedGb,
                      Double remainingGb, Long renewalAtMs, QuotaPrecision precision,
                      int totalDecimals, int usedDecimals, int remainingDecimals) {
            this.atMs = atMs;
            this.source = source;
            this.plan = clean(plan);
            this.totalGb = nonNegative(totalGb);
            this.usedGb = nonNegative(usedGb);
            this.remainingGb = nonNegative(remainingGb);
            this.renewalAtMs = renewalAtMs != null && renewalAtMs > 0 ? renewalAtMs : null;
            this.precision = precision == null ? QuotaPrecision.UNKNOWN : precision;
            this.totalDecimals = clampDecimals(totalDecimals);
            this.usedDecimals = clampDecimals(usedDecimals);
            this.remainingDecimals = clampDecimals(remainingDecimals);
        }

        private static int clampDecimals(int value) {
            return value < 0 ? -1 : Math.min(value, 6);
        }

        boolean roundedWholeGb() { return precision == QuotaPrecision.WHOLE_GB_ROUNDED; }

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
            this.ssid = cleanSsidValue(ssid);
            this.connectionType = clean(connectionType);
            this.ipv6Present = ipv6Present;
        }
        String maskedMac() {
            if (mac == null || mac.length() < 5) return "غير متاح";
            return "••:••:••:••:" + mac.substring(mac.length() - 5);
        }
        String key() {
            if (mac != null) return "mac|" + mac;
            if (ip != null) return "ip|" + ip;
            return "name|" + (hostname == null ? "" : hostname);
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

    /** Real Wi-Fi names/state read from the router; local display only, never exported. */
    static final class WifiSnapshot {
        final long atMs;
        final Source source;
        final String ssid;          // null = not read; never an SSID<digit> interface label
        final String guestSsid;     // null = not read
        final Boolean guestEnabled; // null = not read
        // Guest limits exactly as read from explicit firmware fields; null = not
        // read on the safe pages (never invented, never claimed unsupported).
        final String guestSpeedLimit;
        final String guestDataLimit;
        final String guestTimeLimit;
        WifiSnapshot(long atMs, Source source, String ssid, String guestSsid,
                     Boolean guestEnabled) {
            this(atMs, source, ssid, guestSsid, guestEnabled, null, null, null);
        }
        WifiSnapshot(long atMs, Source source, String ssid, String guestSsid,
                     Boolean guestEnabled, String guestSpeedLimit,
                     String guestDataLimit, String guestTimeLimit) {
            this.atMs = atMs;
            this.source = source;
            this.ssid = cleanSsidValue(ssid);
            this.guestSsid = cleanSsidValue(guestSsid);
            this.guestEnabled = guestEnabled;
            this.guestSpeedLimit = cleanLimitValue(guestSpeedLimit);
            this.guestDataLimit = cleanLimitValue(guestDataLimit);
            this.guestTimeLimit = cleanLimitValue(guestTimeLimit);
        }
        boolean hasAny() {
            return ssid != null || guestSsid != null || guestEnabled != null
                    || guestSpeedLimit != null || guestDataLimit != null
                    || guestTimeLimit != null;
        }
        boolean guestLimitKnown() {
            return guestSpeedLimit != null || guestDataLimit != null
                    || guestTimeLimit != null;
        }
    }

    /** Guest toggle is a router WRITE: executable only with proven backup AND rollback. */
    enum GuestToggleDecision { EXECUTE_WITH_VERIFY, OPEN_ORIGINAL_PAGE }
    static GuestToggleDecision guestToggleDecision(boolean backupProven,
                                                   boolean rollbackProven) {
        return backupProven && rollbackProven
                ? GuestToggleDecision.EXECUTE_WITH_VERIFY
                : GuestToggleDecision.OPEN_ORIGINAL_PAGE;
    }

    /** What the shell renders. Null snapshot = not connected / unknown, never a mock substitute. */
    static final class View {
        final QuotaSnapshot quota;
        final Forecast forecast;
        final DslSnapshot dsl;
        final DeviceSnapshot devices;
        final WifiSnapshot wifi;
        final String message;
        final int snapshotCount;
        final boolean busy;
        View(QuotaSnapshot quota, Forecast forecast, DslSnapshot dsl, DeviceSnapshot devices,
             String message, int snapshotCount) {
            this(quota, forecast, dsl, devices, null, message, snapshotCount, false);
        }
        View(QuotaSnapshot quota, Forecast forecast, DslSnapshot dsl, DeviceSnapshot devices,
             WifiSnapshot wifi, String message, int snapshotCount, boolean busy) {
            this.quota = quota;
            this.forecast = forecast;
            this.dsl = dsl;
            this.devices = devices;
            this.wifi = wifi;
            this.message = message;
            this.snapshotCount = snapshotCount;
            this.busy = busy;
        }
        boolean hasReal() { return quota != null || dsl != null || devices != null || wifi != null; }
    }

    /** A reading is "live" only within one refresh cycle; older is saved, never live. */
    static final long LIVE_WINDOW_MS = 90000L;

    static boolean isLiveReading(long atMs, long nowMs) {
        return atMs > 0 && nowMs - atMs >= 0 && nowMs - atMs <= LIVE_WINDOW_MS;
    }

    /** Arabic age: "منذ 43 دقيقة" / "منذ ساعتين" / "منذ 3 أيام". */
    static String ageText(long atMs, long nowMs) {
        long diff = Math.max(0, nowMs - atMs);
        long minutes = diff / 60000L;
        if (minutes < 1) return "منذ أقل من دقيقة";
        if (minutes == 1) return "منذ دقيقة";
        if (minutes == 2) return "منذ دقيقتين";
        if (minutes < 60) return "منذ " + minutes + " دقيقة";
        long hours = minutes / 60;
        if (hours == 1) return "منذ ساعة";
        if (hours == 2) return "منذ ساعتين";
        if (hours < 24) return "منذ " + hours + " ساعة";
        long days = hours / 24;
        if (days == 1) return "منذ يوم";
        if (days == 2) return "منذ يومين";
        return "منذ " + days + " يوم";
    }

    /**
     * The one freshness label for home/line/devices: live readings say so with
     * their 12-hour ص/م time; anything older is explicitly saved with its age
     * and is never presented as live.
     */
    static String freshnessLabel(long atMs, long nowMs) {
        if (atMs <= 0) return "غير متاح";
        if (isLiveReading(atMs, nowMs))
            return "قراءة حية من الراوتر " + TimeText.time(atMs);
        return "محفوظة من " + TimeText.time(atMs) + " (" + ageText(atMs, nowMs)
                + ") — مش قراءة حية";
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
        final List<WifiSnapshot> wifis = new ArrayList<WifiSnapshot>();
        int corruptLines;
        boolean corruptBackedUp;

        SnapshotStore(File file) { this.file = file; }

        synchronized void load(long nowMs) {
            quotas.clear(); dsls.clear(); deviceLists.clear(); wifis.clear(); corruptLines = 0;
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

        boolean lastDslKeptComplete;
        synchronized boolean addDsl(DslSnapshot s, long nowMs) {
            lastDslKeptComplete = false;
            if (s == null || !s.hasAny() || s.source == null || isShiftedDsl(s)
                    || s.source == Source.SYNTHETIC_FIXTURE || s.atMs <= 0
                    || s.atMs > nowMs + DAY_MS) return false;
            DslSnapshot latest = latestDsl();
            // A shell/partial home read must never hide the last complete reading:
            // only an explicit link-down state may replace a downstream rate.
            if (latest != null && latest.downKbps != null
                    && !"down".equalsIgnoreCase(s.linkStatus == null ? "" : s.linkStatus)
                    && (s.downKbps == null
                            || (latest.fieldCount() >= 8
                                    && s.fieldCount() * 2 < latest.fieldCount()))) {
                lastDslKeptComplete = true;
                return true; // kept last complete reading; not a save failure
            }
            if (latest != null && sameDsl(latest, s)) {
                // Same line values, newer read: replace the latest in place so its
                // time and Showtime advance. Returning early kept a 7:41 م reading
                // (Showtime 0h32m) on screen at 8:24 م while the router said 1h15m.
                dsls.remove(latest); dsls.add(s); prune(nowMs);
                if (save()) return true;
                dsls.remove(s); dsls.add(latest); return false;
            }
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
            if (latest != null && sameDevices(latest, s)) {
                deviceLists.remove(latest); deviceLists.add(s); prune(nowMs);
                if (save()) return true;
                deviceLists.remove(s); deviceLists.add(latest); return false;
            }
            deviceLists.add(s);
            prune(nowMs);
            if (save()) return true;
            deviceLists.remove(s);
            return false;
        }

        synchronized boolean addWifi(WifiSnapshot s, long nowMs) {
            if (s == null || !s.hasAny() || s.source == null
                    || s.source == Source.SYNTHETIC_FIXTURE || s.atMs <= 0
                    || s.atMs > nowMs + DAY_MS) return false;
            WifiSnapshot latest = latestWifi();
            if (latest != null) s = new WifiSnapshot(s.atMs, s.source,
                    s.ssid != null ? s.ssid : latest.ssid,
                    s.guestSsid != null ? s.guestSsid : latest.guestSsid,
                    s.guestEnabled != null ? s.guestEnabled : latest.guestEnabled,
                    s.guestSpeedLimit != null ? s.guestSpeedLimit : latest.guestSpeedLimit,
                    s.guestDataLimit != null ? s.guestDataLimit : latest.guestDataLimit,
                    s.guestTimeLimit != null ? s.guestTimeLimit : latest.guestTimeLimit);
            if (latest != null && eq(latest.ssid, s.ssid)
                    && eq(latest.guestSsid, s.guestSsid)
                    && eq(latest.guestEnabled, s.guestEnabled)
                    && eq(latest.guestSpeedLimit, s.guestSpeedLimit)
                    && eq(latest.guestDataLimit, s.guestDataLimit)
                    && eq(latest.guestTimeLimit, s.guestTimeLimit)) {
                wifis.remove(latest); wifis.add(s); prune(nowMs);
                if (save()) return true;
                wifis.remove(s); wifis.add(latest); return false;
            }
            wifis.add(s);
            prune(nowMs);
            if (save()) return true;
            wifis.remove(s);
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
            quotas.clear(); dsls.clear(); deviceLists.clear(); wifis.clear();
            corruptLines = 0; corruptBackedUp = false;
            return true;
        }

        synchronized int count() { return quotas.size() + dsls.size() + deviceLists.size() + wifis.size(); }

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

        synchronized WifiSnapshot latestWifi() {
            WifiSnapshot best = null;
            for (WifiSnapshot w : wifis) if (best == null || w.atMs >= best.atMs) best = w;
            return best;
        }

        synchronized View view(String message) { return view(message, false); }

        synchronized View view(String message, boolean busy) {
            return new View(latestQuota(), forecast(new ArrayList<QuotaSnapshot>(quotas)),
                    latestDsl(), latestDevices(), latestWifi(), message, count(), busy);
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
                        .append(" precision=").append(s.precision.name().toLowerCase(Locale.ROOT))
                        .append(" decimals=").append(s.totalDecimals).append('/')
                        .append(s.usedDecimals).append('/').append(s.remainingDecimals)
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
            for (int i = wifis.size() - 1; i >= 0; i--)
                if (wifis.get(i).atMs < cutoff) wifis.remove(i);
            while (count() > 5000) {
                // Oldest first across kinds; history is useful, unbounded growth is not.
                long q = quotas.isEmpty() ? Long.MAX_VALUE : quotas.get(0).atMs;
                long d = dsls.isEmpty() ? Long.MAX_VALUE : dsls.get(0).atMs;
                long v = deviceLists.isEmpty() ? Long.MAX_VALUE : deviceLists.get(0).atMs;
                long w = wifis.isEmpty() ? Long.MAX_VALUE : wifis.get(0).atMs;
                if (q <= d && q <= v && q <= w) quotas.remove(0);
                else if (d <= v && d <= w) dsls.remove(0);
                else if (v <= w) deviceLists.remove(0);
                else wifis.remove(0);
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
                    out.write("Q2|" + s.atMs + "|" + s.source + "|" + num(s.totalGb) + "|"
                            + num(s.usedGb) + "|" + num(s.remainingGb) + "|"
                            + (s.renewalAtMs == null ? "" : s.renewalAtMs) + "|" + esc(s.plan)
                            + "|" + s.precision.name() + "|" + s.totalDecimals + "|"
                            + s.usedDecimals + "|" + s.remainingDecimals);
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
                for (WifiSnapshot s : wifis) {
                    out.write("W2|" + s.atMs + "|" + s.source + "|" + esc(s.ssid)
                            + "|" + esc(s.guestSsid) + "|"
                            + (s.guestEnabled == null ? "" : s.guestEnabled ? "1" : "0")
                            + "|" + esc(s.guestSpeedLimit)
                            + "|" + esc(s.guestDataLimit)
                            + "|" + esc(s.guestTimeLimit));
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
            if (("Q".equals(f[0]) && f.length == 8)
                    || ("Q2".equals(f[0]) && f.length == 12)) {
                QuotaPrecision precision = QuotaPrecision.UNKNOWN;
                int totalDecimals = -1, usedDecimals = -1, remainingDecimals = -1;
                if (f.length == 12) {
                    try { precision = QuotaPrecision.valueOf(f[8]); }
                    catch (Exception ignored) { precision = QuotaPrecision.UNKNOWN; }
                    totalDecimals = parseIntOr(f[9], -1);
                    usedDecimals = parseIntOr(f[10], -1);
                    remainingDecimals = parseIntOr(f[11], -1);
                }
                QuotaSnapshot s = repairLegacyQuotaTotal(new QuotaSnapshot(
                        Long.parseLong(f[1]), Source.valueOf(f[2]), unesc(f[7]),
                        parseDouble(f[3]), parseDouble(f[4]), parseDouble(f[5]),
                        f[6].length() == 0 ? null : Long.valueOf(f[6]), precision,
                        totalDecimals, usedDecimals, remainingDecimals));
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
                // Pre-4.3.7 shifted snapshots (a label stored as a value) are dropped on
                // load so they can never be shown as the current reading again.
                if (s.hasAny() && !isShiftedDsl(s) && s.source != Source.SYNTHETIC_FIXTURE) dsls.add(s);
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
            } else if ("W2".equals(f[0]) && f.length == 9) {
                WifiSnapshot s = new WifiSnapshot(Long.parseLong(f[1]),
                        Source.valueOf(f[2]), unesc(f[3]), unesc(f[4]),
                        "1".equals(f[5]) ? Boolean.TRUE
                                : "0".equals(f[5]) ? Boolean.FALSE : null,
                        unesc(f[6]), unesc(f[7]), unesc(f[8]));
                if (s.hasAny() && s.source != Source.SYNTHETIC_FIXTURE) wifis.add(s);
                else corruptLines++;
            } else if ("W1".equals(f[0]) && f.length == 6) {
                WifiSnapshot s = new WifiSnapshot(Long.parseLong(f[1]),
                        Source.valueOf(f[2]), unesc(f[3]), unesc(f[4]),
                        "1".equals(f[5]) ? Boolean.TRUE
                                : "0".equals(f[5]) ? Boolean.FALSE : null);
                if (s.hasAny() && s.source != Source.SYNTHETIC_FIXTURE) wifis.add(s);
                else corruptLines++;
            } else {
                corruptLines++;
            }
        }
    }

    static boolean isShiftedDsl(DslSnapshot s) {
        return s != null && (isKnownDslLabel(s.linkStatus) || isKnownDslLabel(s.modulationType)
                || isKnownDslLabel(s.dataPath) || isKnownDslLabel(s.profile)
                || isKnownDslLabel(s.showtime) || isKnownDslLabel(s.linkEncap));
    }

    // ------------------------------------------------------------------ parsers

    private static final Pattern NUMBER_UNIT = Pattern.compile(
            "(-?[0-9]+(?:[.,][0-9]+)?)\\s*(GB|GiB|MB|MiB|جيجا|جيجابايت|ميجا)",
            Pattern.CASE_INSENSITIVE);

    private static final class QuotaValue {
        final double value;
        final int decimals;
        QuotaValue(double value, int decimals) { this.value = value; this.decimals = decimals; }
    }

    private static int decimalsOf(String number) {
        int dot = Math.max(number.indexOf('.'), number.indexOf(','));
        return dot < 0 ? 0 : number.length() - dot - 1;
    }

    private static QuotaValue quotaValue(String number, String unit) {
        double value = gbValue(number, unit);
        int decimals = decimalsOf(number);
        // An integer MB value can still be a fractional GB value after conversion.
        if (unit != null && (unit.equalsIgnoreCase("MB") || unit.equalsIgnoreCase("MiB")
                || unit.equals("ميجا")) && Math.abs(value - Math.rint(value)) > 0.000001)
            decimals = Math.max(decimals, 2);
        return new QuotaValue(value, decimals);
    }

    /**
     * Pre-4.4.1 snapshots could store used+remaining as total when the plan name carried
     * "(150 GB)" in parentheses. Repair only that exact rounded-sum shape on load; an
     * explicit plan total wins, and unrelated totals are never rewritten.
     */
    private static QuotaSnapshot repairLegacyQuotaTotal(QuotaSnapshot s) {
        if (s == null || s.plan == null) return s;
        QuotaValue explicit = explicitPlanTotal(s.plan);
        if (explicit == null) return s;
        boolean integral = s.usedGb != null && s.remainingGb != null
                && Math.abs(s.usedGb - Math.rint(s.usedGb)) < 0.000001
                && Math.abs(s.remainingGb - Math.rint(s.remainingGb)) < 0.000001;
        boolean roundedSum = integral && s.totalGb != null
                && Math.abs(s.usedGb + s.remainingGb - s.totalGb) < 0.000001
                && Math.abs(explicit.value - s.totalGb)
                        <= Math.max(2.0, explicit.value * 0.02);
        if (s.totalGb == null && integral
                && s.usedGb + s.remainingGb > explicit.value
                        + Math.max(2.0, explicit.value * 0.02)) return s;
        if (s.totalGb != null && !roundedSum
                && Math.abs(s.totalGb - explicit.value) > 0.000001) return s;
        if (s.totalGb != null && Math.abs(s.totalGb - explicit.value) < 0.000001
                && s.precision != QuotaPrecision.UNKNOWN) return s;
        QuotaPrecision precision = s.precision;
        int totalDecimals = explicit.decimals;
        int usedDecimals = s.usedDecimals, remainingDecimals = s.remainingDecimals;
        if (integral && precision == QuotaPrecision.UNKNOWN) {
            precision = QuotaPrecision.WHOLE_GB_ROUNDED;
            usedDecimals = 0;
            remainingDecimals = 0;
        }
        return new QuotaSnapshot(s.atMs, s.source, s.plan, explicit.value, s.usedGb,
                s.remainingGb, s.renewalAtMs, precision, totalDecimals, usedDecimals,
                remainingDecimals);
    }

    private static QuotaValue explicitPlanTotal(String plan) {
        Matcher m = Pattern.compile("[\\[(]\\s*([0-9]+(?:[.,][0-9]+)?)\\s*"
                + "(GB|GiB|MB|MiB)\\s*[\\])]", Pattern.CASE_INSENSITIVE).matcher(plan);
        if (!m.find()) return null;
        QuotaValue value = quotaValue(m.group(1), m.group(2));
        return value.value > 0 && value.value <= 100000 ? value : null;
    }

    /**
     * Labelled quota text only. Until the official WE portal structure is inspected with the user
     * signed in, this is proven against synthetic fixtures and must not be pointed at a guessed
     * endpoint. Missing or ambiguous labels yield null, never a guessed quota.
     */
    static QuotaSnapshot parseQuotaText(String text, long atMs, Source source) {
        if (text == null) return null;
        String normalized = normalizeDigits(text);
        QuotaValue remaining = labelledQuotaValue(normalized,
                "المتبقي من الباقة", "السعة المتبقية", "المتبقي", "متبقي",
                "remaining quota", "remaining balance", "remaining", "available quota", "left");
        QuotaValue used = labelledQuotaValue(normalized,
                "المستهلك من الباقة", "السعة المستهلكة", "المستهلك", "المستخدم",
                "used quota", "consumed", "usage", "used");
        QuotaValue total = labelledQuotaValue(normalized,
                "إجمالي الباقة", "اجمالي الباقة", "حجم الباقة", "السعة الأساسية",
                "total quota", "package size", "basic quota", "total",
                "الإجمالي", "الاجمالي");
        if (remaining == null || total == null) {
            QuotaValue[] ofPair = remainingOfTotal(normalized);
            if (ofPair != null) {
                if (remaining == null) remaining = ofPair[0];
                if (total == null) total = ofPair[1];
            }
        }
        String plan = labelledPlan(normalized);
        QuotaValue planTotal = planBracketGb(normalized);
        if (planTotal == null && plan != null) planTotal = explicitPlanTotal(plan);
        if (total == null) {
            total = planTotal;
        } else if (planTotal != null && remaining != null && used != null
                && Math.abs(total.value - (remaining.value + used.value)) < 0.000001
                && Math.abs(planTotal.value - total.value)
                        <= Math.max(2.0, planTotal.value * 0.02)) {
            // A labelled total that is exactly the rounded card sum must not displace
            // the explicit plan total. A genuinely different labelled total (add-ons)
            // is left alone.
            total = planTotal;
        }
        QuotaValue[] card = usageCardPair(normalized, total == null ? null : total.value);
        if (card != null) {
            if (remaining == null) remaining = card[0];
            if (used == null) used = card[1];
            if (total == null && remaining != null && used != null) {
                // Only derive a total when no explicit total exists anywhere. This is
                // a rounded sum, so its own precision stays unknown.
                total = new QuotaValue(remaining.value + used.value, -1);
            }
        }
        if (total != null && remaining != null && used != null
                && Math.abs(remaining.value + used.value - total.value)
                        > Math.max(2.0, total.value * 0.02)) {
            // Rounded card values may miss the plan total by about a GB; a larger gap is a
            // different number (bill/price) wearing a quota label, so refuse the whole reading.
            return null;
        }
        QuotaPrecision precision = QuotaPrecision.UNKNOWN;
        if ((remaining != null && remaining.decimals > 0)
                || (used != null && used.decimals > 0)) {
            precision = QuotaPrecision.DECIMAL;
        } else if (remaining != null && used != null
                && remaining.decimals == 0 && used.decimals == 0) {
            precision = QuotaPrecision.WHOLE_GB_ROUNDED;
        }
        QuotaSnapshot s = new QuotaSnapshot(atMs, source, plan,
                total == null ? null : total.value,
                used == null ? null : used.value,
                remaining == null ? null : remaining.value,
                labelledRenewal(normalized), precision,
                total == null ? -1 : total.decimals,
                used == null ? -1 : used.decimals,
                remaining == null ? -1 : remaining.decimals);
        return s.usable() ? s : null;
    }

    /** Specific WE failure reason for diagnostics; labels present is not "labels not found". */
    static String quotaFailureReason(String text) {
        if (text == null) return "quota_text_empty";
        String low = normalizeDigits(text).toLowerCase(Locale.ROOT);
        boolean labels = low.contains("remaining") || low.contains("used")
                || low.contains("current plan") || low.contains("المتبقي")
                || low.contains("المستهلك") || low.contains("الباقة الحالية");
        if (!labels) return "quota_labels_not_found";
        int units = 0;
        Matcher m = NUMBER_UNIT.matcher(normalizeDigits(text));
        while (m.find()) units++;
        boolean cardContext = low.contains("usage overview") || low.contains("home internet");
        if (cardContext && planBracketGb(normalizeDigits(text)) != null)
            return "quota_card_values_inconsistent_or_missing";
        if (units <= 1) return "quota_labels_present_one_value_only";
        return "quota_labels_present_values_inconsistent_or_unusable";
    }

    /** Plan-card total: "[150 GB]" or "(150 GB)" only near current plan, never stray. */
    private static QuotaValue planBracketGb(String text) {
        String low = text.toLowerCase(Locale.ROOT);
        int at = Math.max(low.indexOf("your current plan"), low.indexOf("current plan"));
        if (at < 0) at = Math.max(low.indexOf("الباقة الحالية"), low.indexOf("اسم الباقة"));
        if (at < 0) return null;
        String window = text.substring(at, Math.min(text.length(), at + 220));
        Matcher m = Pattern.compile("[\\[(]\\s*([0-9]+(?:[.,][0-9]+)?)\\s*"
                + "(GB|GiB|MB|MiB)\\s*[\\])]",
                Pattern.CASE_INSENSITIVE).matcher(window);
        if (!m.find()) return null;
        QuotaValue value = quotaValue(m.group(1), m.group(2));
        return value.value > 0 && value.value <= 100000 ? value : null;
    }

    /**
     * Real WE card shape: "104 Remaining" / "45 Used" with no unit beside either number,
     * inside a Usage Overview / Home Internet card. Both numbers must sit in that context,
     * neither may carry a bill/currency marker, and their rounded sum must fit the plan total.
     */
    private static QuotaValue[] usageCardPair(String text, Double total) {
        String low = text.toLowerCase(Locale.ROOT);
        int context = -1;
        for (String marker : new String[]{"usage overview", "home internet",
                "نظرة عامة على الاستخدام", "الإنترنت المنزلي"}) {
            int at = low.indexOf(marker);
            if (at >= 0 && (context < 0 || at < context)) context = at;
        }
        if (context < 0) return null;
        String segment = text.substring(context, Math.min(text.length(), context + 900));
        String segmentLow = segment.toLowerCase(Locale.ROOT);
        QuotaValue remaining = numberBeforeCardLabel(segment, segmentLow, "remaining", "المتبقي");
        QuotaValue used = numberBeforeCardLabel(segment, segmentLow, "used", "المستهلك");
        if (remaining == null || used == null) return null;
        if (total != null && (remaining.value > total + 0.01 || used.value > total + 0.01
                || Math.abs(remaining.value + used.value - total)
                        > Math.max(2.0, total * 0.02))) return null;
        return new QuotaValue[]{remaining, used};
    }

    private static QuotaValue numberBeforeCardLabel(String segment, String segmentLow,
                                                String... labels) {
        for (String label : labels) {
            Matcher m = Pattern.compile(
                    "(?<![0-9.,])([0-9]+(?:[.,][0-9]+)?)\\s*(GB|GiB|MB|MiB)?\\s+"
                            + Pattern.quote(label) + "(?![A-Za-z])",
                    Pattern.CASE_INSENSITIVE).matcher(segment);
            while (m.find()) {
                String before = segmentLow.substring(Math.max(0, m.start() - 48), m.start());
                int afterEnd = segmentLow.indexOf('\n', m.end());
                if (afterEnd < 0) afterEnd = segmentLow.length();
                String after = segmentLow.substring(m.end(),
                        Math.min(afterEnd, m.end() + 16));
                if (before.contains("egp") || before.contains("bill") || before.contains("invoice")
                        || before.contains("فاتورة") || before.contains("جنيه")
                        || after.contains("egp") || after.contains("جنيه")) continue;
                QuotaValue value = m.group(2) == null
                        ? new QuotaValue(Double.parseDouble(m.group(1).replace(',', '.')),
                                decimalsOf(m.group(1)))
                        : quotaValue(m.group(1), m.group(2));
                if (value.value >= 0 && value.value <= 100000) return value;
            }
        }
        return null;
    }

    /** "104.82 GB من 150 GB" near a quota/remaining label: remaining of total, never a bare pair. */
    private static QuotaValue[] remainingOfTotal(String text) {
        Pattern pair = Pattern.compile(
                "([0-9]+(?:[.,][0-9]+)?)\\s*(GB|GiB|MB|MiB|جيجا|جيجابايت|ميجا)"
                        + "\\s*(?:من|of|/)\\s*"
                        + "([0-9]+(?:[.,][0-9]+)?)\\s*(GB|GiB|MB|MiB|جيجا|جيجابايت|ميجا)",
                Pattern.CASE_INSENSITIVE);
        Matcher m = pair.matcher(text);
        while (m.find()) {
            String before = text.substring(Math.max(0, m.start() - 90), m.start())
                    .toLowerCase(Locale.ROOT);
            if (!(before.contains("متبقي") || before.contains("باقة")
                    || before.contains("remaining") || before.contains("quota")
                    || before.contains("available"))) continue;
            QuotaValue rem = quotaValue(m.group(1), m.group(2));
            QuotaValue tot = quotaValue(m.group(3), m.group(4));
            if (tot.value > 0 && rem.value >= 0 && rem.value <= tot.value)
                return new QuotaValue[]{rem, tot};
        }
        return null;
    }

    private static double gbValue(String number, String unit) {
        double value = Double.parseDouble(number.replace(',', '.'));
        if (unit != null && (unit.equalsIgnoreCase("MB") || unit.equalsIgnoreCase("MiB")
                || unit.equals("ميجا"))) value /= 1024.0;
        return value;
    }

    private static String labelledPlan(String text) {
        String[] labels = { "اسم الباقة", "الباقة الحالية", "your current plan", "current plan",
                "plan name", "package name", "current package" };
        String low = text.toLowerCase(Locale.ROOT);
        for (String label : labels) {
            boolean expiryLabel = label.contains("انتهاء") || label.contains("ينتهي")
                    || label.contains("تنتهي") || label.contains("صلاحية")
                    || label.contains("expir") || label.contains("valid");
            int at = low.indexOf(label.toLowerCase(Locale.ROOT));
            if (at < 0) continue;
            String rest = text.substring(at + label.length());
            rest = rest.replaceFirst("^[\\s:：\\-]+", "");
            // Card layout puts the plan name on the next line under the heading.
            while (rest.startsWith("\n") || rest.startsWith("\r")) {
                rest = rest.substring(1).replaceFirst("^[ \\t:：\\-]+", "");
            }
            int end = rest.length();
            for (char stop : new char[]{'\n', '\r', ';', '؛'}) {
                int i = rest.indexOf(stop);
                if (i >= 0) end = Math.min(end, i);
            }
            String plan = rest.substring(0, Math.min(end, 80)).trim();
            // A plan name is short and never a phone/account number or a credential label.
            if (plan.length() < 2 || plan.length() > 80) continue;
            if (plan.replaceAll("[^0-9]", "").length() >= 10) continue;
            String pl = plan.toLowerCase(Locale.ROOT);
            if (pl.contains("password") || pl.contains("كلمة المرور")
                    || pl.contains("username") || pl.contains("رقم الخدمة")) continue;
            return plan;
        }
        return null;
    }

    private static Long labelledRenewal(String text) {
        String[] labels = { "تاريخ تجديد الباقة", "تاريخ التجديد", "موعد التجديد",
                "تجديد الباقة", "يجدد في", "التجديد في", "تاريخ انتهاء الباقة",
                "انتهاء الباقة", "موعد الانتهاء", "صلاحية الباقة حتى", "تنتهي الباقة في",
                "ينتهي في", "تاريخ الانتهاء", "next renewal date", "renewal date",
                "renewal on", "renewal", "expiry date", "expiration date", "expires on",
                "expiry", "valid until", "valid through" };
        String low = text.toLowerCase(Locale.ROOT);
        Pattern date = Pattern.compile(
                "(20\\d\\d)[-/](\\d{1,2})[-/](\\d{1,2})"
                        + "|(\\d{1,2})[-/](\\d{1,2})[-/](20\\d\\d)");
        for (String label : labels) {
            boolean expiryLabel = label.contains("انتهاء") || label.contains("ينتهي")
                    || label.contains("تنتهي") || label.contains("صلاحية")
                    || label.contains("expir") || label.contains("valid");
            int at = low.indexOf(label.toLowerCase(Locale.ROOT));
            if (at < 0) continue;
            int from = at + label.length();
            String window = text.substring(from, Math.min(text.length(), from + 96));
            Matcher m = date.matcher(window);
            if (!m.find()) {
                Long named = namedMonthDate(window);
                if (named != null) return expiryLabel ? named + DAY_MS : named;
                continue;
            }
            try {
                int year, month, day;
                if (m.group(1) != null) {
                    year = Integer.parseInt(m.group(1));
                    month = Integer.parseInt(m.group(2));
                    day = Integer.parseInt(m.group(3));
                } else {
                    day = Integer.parseInt(m.group(4));
                    month = Integer.parseInt(m.group(5));
                    year = Integer.parseInt(m.group(6));
                }
                java.util.Calendar c = java.util.Calendar.getInstance();
                c.setLenient(false);
                c.clear();
                c.set(year, month - 1, day);
                // "Expiry 15" means valid through the end of day 15; renewal starts
                // at 12:00 ص on day 16. A renewal label is already that start.
                return c.getTimeInMillis() + (expiryLabel ? DAY_MS : 0L);
            } catch (Exception ignored) {
                // An impossible date is unknown, never guessed.
            }
        }
        return null;
    }

    private static Long namedMonthDate(String window) {
        String[] arabicMonths = {"يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو",
                "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر"};
        Matcher arabic = Pattern.compile("([0-9]{1,2})\\s+(\\S+)\\s+(20[0-9]{2})")
                .matcher(window);
        while (arabic.find()) {
            for (int i = 0; i < arabicMonths.length; i++) {
                if (!arabicMonths[i].equals(arabic.group(2))) continue;
                try {
                    java.util.Calendar c = java.util.Calendar.getInstance();
                    c.setLenient(false);
                    c.clear();
                    c.set(Integer.parseInt(arabic.group(3)), i,
                            Integer.parseInt(arabic.group(1)));
                    return c.getTimeInMillis();
                } catch (Exception ignored) {
                    return null;
                }
            }
        }
        String[] months = {"jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep",
                "oct", "nov", "dec"};
        Matcher m = Pattern.compile("(?i)([0-9]{1,2})\\s+([A-Za-z]{3,9})\\s+(20[0-9]{2})"
                + "|([A-Za-z]{3,9})\\s+([0-9]{1,2}),?\\s+(20[0-9]{2})").matcher(window);
        if (!m.find()) return null;
        String monthName = (m.group(2) != null ? m.group(2) : m.group(4))
                .toLowerCase(Locale.ROOT);
        int month = -1;
        for (int i = 0; i < months.length; i++)
            if (monthName.startsWith(months[i])) month = i;
        if (month < 0) return null;
        int day = Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(5));
        int year = Integer.parseInt(m.group(3) != null ? m.group(3) : m.group(6));
        try {
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.setLenient(false);
            c.clear();
            c.set(year, month, day);
            return c.getTimeInMillis();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static QuotaValue labelledQuotaValue(String text, String... labels) {
        String low = text.toLowerCase(Locale.ROOT);
        for (String label : labels) {
            String wanted = label.toLowerCase(Locale.ROOT);
            int fromSearch = 0;
            while (true) {
                int at = labelIndex(low.substring(fromSearch), wanted);
                if (at < 0) break;
                at += fromSearch;
                int from = at + label.length();
                int to = Math.min(text.length(), from + 80);
                String window = text.substring(from, to);
                String windowLow = window.toLowerCase(Locale.ROOT);
                for (String stop : new String[]{"المتبقي", "المستهلك", "المستخدم",
                        "حجم الباقة", "remaining", "used", "consumed", "total"}) {
                    int stopAt = windowLow.indexOf(stop);
                    if (stopAt > 0) {
                        window = window.substring(0, stopAt);
                        windowLow = window.toLowerCase(Locale.ROOT);
                    }
                }
                Matcher m = NUMBER_UNIT.matcher(window);
                if (m.find()) {
                    QuotaValue value = quotaValue(m.group(1), m.group(2));
                    if (value.value >= 0) return value;
                }
                fromSearch = at + Math.max(1, label.length());
            }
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
        if (crcDown == null) crcDown = labelledLong(text, "crc errors downstream");
        if (crcUp == null) crcUp = labelledLong(text, "crc errors upstream");
        if (fecDown == null) fecDown = labelledLong(text, "fec errors downstream");
        if (fecUp == null) fecUp = labelledLong(text, "fec errors upstream");
        Double powerDown = plausibleDb(pairDown(power), -30, 40);
        Double powerUp = plausibleDb(pairUp(power), -30, 40);
        if (powerDown == null) powerDown = plausibleDb(
                labelledNumber(text, "output power downstream"), -30, 40);
        if (powerUp == null) powerUp = plausibleDb(
                labelledNumber(text, "output power upstream"), -30, 40);
        Long depthDown = pairDown(depth), depthUp = pairUp(depth);
        if (depthDown == null) depthDown = labelledLong(text, "interleave depth downstream");
        if (depthUp == null) depthUp = labelledLong(text, "interleave depth upstream");
        Double delayDown = pairDown(delay), delayUp = pairUp(delay);
        if (delayDown == null) delayDown = labelledNumber(text, "interleave delay downstream");
        if (delayUp == null) delayUp = labelledNumber(text, "interleave delay upstream");
        Long inpDown = pairDown(inp), inpUp = pairUp(inp);
        if (inpDown == null) inpDown = labelledLong(text, "inp downstream");
        if (inpUp == null) inpUp = labelledLong(text, "inp upstream");
        if (crcDown == null && crcUp == null) crcDown = labelledLong(text, "crc errors", "crc");
        if (fecDown == null && fecUp == null) fecDown = labelledLong(text, "fec errors", "fec");
        Long uptime = parseShowtimeSeconds(showtime);
        if (uptime == null) uptime = labelledLong(text, "dsl uptime", "line uptime",
                "مدة تشغيل الخط");
        return new DslSnapshot(atMs, source, ratePlausible(down), ratePlausible(up),
                ratePlausible(attDown), ratePlausible(attUp), snrDown, snrUp,
                attDbDown, attDbUp, powerDown, powerUp,
                crcDown, fecDown, labelledLong(text, "hec errors", "hec"), uptime,
                labelledLong(text, "resync count", "resyncs", "عدد إعادة المزامنة"),
                crcDown, crcUp, fecDown, fecUp,
                depthDown, depthUp, delayDown, delayUp, inpDown, inpUp,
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

    /** Every DSL label the firmware prints; one of these is never a value (phone shift bug). */
    private static boolean isKnownDslLabel(String value) {
        if (value == null) return false;
        String v = value.trim().toLowerCase(Locale.ROOT).replaceAll("[:=]+$", "").trim();
        String[] labels = {"link status", "modulation type", "actual rate(up/down)",
                "actual rate (up/down)", "attainable rate(up/down)", "attainable rate (up/down)",
                "noise margin(up/down)", "noise margin (up/down)", "line attenuation(up/down)",
                "line attenuation (up/down)", "output power(up/down)", "output power (up/down)",
                "data path(up/down)", "data path (up/down)", "data path",
                "interleave depth(up/down)", "interleave depth (up/down)",
                "interleave delay(up/down)", "interleave delay (up/down)",
                "inp(up/down)", "inp (up/down)", "profile", "showtime start", "linkencap",
                "crc errors(up/down)", "crc errors (up/down)", "fec errors(up/down)",
                "fec errors (up/down)", "hec errors(up/down)", "hec errors (up/down)",
                "dsl link information", "dsl connection status"};
        for (String label : labels) if (v.equals(label)) return true;
        return false;
    }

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
                        if (value.length() == 0) continue;
                        // Empty value cell: the next line is the next label, not a value.
                        // A repeated label later in the page may still carry the real value.
                        if (!isKnownDslLabel(value)) return value;
                        break;
                    }
                }
                if (low.startsWith(wanted) && line.length() > label.length()) {
                    char next = line.charAt(label.length());
                    if (next == ':' || next == '=' || next == ' ' || next == '\t') {
                        String value = line.substring(label.length()).replaceFirst("^[:=\\s]+", "")
                                .trim();
                        if (value.length() > 0 && !isKnownDslLabel(value)) return value;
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
        for (String value : labelledValues(text, labels)) {
            Matcher m = Pattern.compile(
                    "(-?[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?|-?[0-9]+(?:\\.[0-9]+)?)"
                            + "\\s*(gbps|mbps|kbps|dbm|db|ms|symbols)?\\s*/\\s*"
                            + "(-?[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?|-?[0-9]+(?:\\.[0-9]+)?)"
                            + "\\s*(gbps|mbps|kbps|dbm|db|ms|symbols)?",
                    Pattern.CASE_INSENSITIVE).matcher(value);
            if (!m.find()) continue;
            double up = Double.parseDouble(m.group(1).replace(",", ""));
            double down = Double.parseDouble(m.group(3).replace(",", ""));
            String upUnit = m.group(2), downUnit = m.group(4);
            if (upUnit == null) upUnit = downUnit;
            if (downUnit == null) downUnit = upUnit;
            up = scalePairValue(up, upUnit);
            down = scalePairValue(down, downUnit);
            return new Double[]{up, down};
        }
        return null;
    }

    private static double scalePairValue(double value, String unit) {
        if (unit != null && unit.equalsIgnoreCase("gbps")) return value * 1000000.0;
        if (unit != null && unit.equalsIgnoreCase("mbps")) return value * 1000.0;
        return value;
    }

    private static java.util.List<String> labelledValues(String text, String... labels) {
        java.util.List<String> out = new ArrayList<String>();
        String[] lines = text.split("\n");
        for (String label : labels) {
            String wanted = label.toLowerCase(Locale.ROOT);
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].trim();
                String low = line.toLowerCase(Locale.ROOT);
                if (low.equals(wanted)) {
                    for (int j = i + 1; j < lines.length; j++) {
                        String value = lines[j].trim();
                        if (value.length() == 0) continue;
                        if (!isKnownDslLabel(value) && !out.contains(value)) out.add(value);
                        break;
                    }
                } else if (low.startsWith(wanted) && line.length() > label.length()) {
                    char next = line.charAt(label.length());
                    if (next == ':' || next == '=' || next == ' ' || next == '\t') {
                        String value = line.substring(label.length())
                                .replaceFirst("^[:=\\s]+", "").trim();
                        if (value.length() > 0 && !isKnownDslLabel(value)
                                && !out.contains(value)) out.add(value);
                    }
                }
            }
        }
        return out;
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
            String want = label.toLowerCase(Locale.ROOT);
            int searchFrom = 0;
            while (true) {
                int at = labelIndex(low.substring(searchFrom), want);
                if (at < 0) break;
                at += searchFrom;
                searchFrom = at + want.length();
                String window = labelWindow(text, at + label.length());
                String wtrim = window.trim().toLowerCase(Locale.ROOT);
                if (wtrim.startsWith("--") || wtrim.startsWith("n/a")) continue;
                Matcher m = Pattern.compile(
                        "(-?[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?|-?[0-9]+(?:\\.[0-9]+)?)"
                                + "\\s*(gbps|mbps|kbps|bps|gb/s|mb/s|kb/s)?",
                        Pattern.CASE_INSENSITIVE).matcher(window);
                if (!m.find()) continue;
                double value = Double.parseDouble(m.group(1).replace(",", ""));
                String unit = m.group(2);
                if (unit != null && unit.toLowerCase(Locale.ROOT).startsWith("g"))
                    value *= 1000000.0;
                else if (unit != null && unit.toLowerCase(Locale.ROOT).startsWith("m"))
                    value *= 1000.0;
                else if (unit != null && unit.equalsIgnoreCase("bps")) value /= 1000.0;
                else if (unit == null && value > 1000000.0 && value <= 1000000000.0)
                    value /= 1000.0; // raw bps with no unit
                else if (unit == null && value > 0 && value < 1000
                        && m.group(1).contains("."))
                    value *= 1000.0; // decimal sync rate, no unit: Mbps on this firmware
                if (value > 0 && value <= 1000000.0) return value;
            }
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
            String want = label.toLowerCase(Locale.ROOT);
            int searchFrom = 0;
            while (true) {
                int at = labelIndex(low.substring(searchFrom), want);
                if (at < 0) break;
                at += searchFrom;
                searchFrom = at + want.length();
                Matcher m = Pattern.compile(
                        "-?[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?|-?[0-9]+(?:\\.[0-9]+)?")
                        .matcher(labelWindow(text, at + label.length()));
                if (m.find()) return Double.parseDouble(m.group().replace(",", ""));
            }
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
            "\\b[0-9A-Fa-f]{2}(?:(?::[0-9A-Fa-f]{2}){5}|(?:-[0-9A-Fa-f]{2}){5})\\b");

    /**
     * Explicit Client-N blocks (the firmware's WLAN/LAN Client Status shape) plus the older
     * one-row IP+MAC table. A block is parsed only inside its own boundaries, so one client's
     * address can never pair with another's MAC. IPv6 is recorded as presence only.
     */
    static List<LanDevice> parseDevicesHtml(String html) {
        List<LanDevice> out = new ArrayList<LanDevice>();
        if (html == null || isLoginDocument(html)) return out;
        out.addAll(parseColumnarClientTables(html));
        if (!out.isEmpty()) return out;
        out.addAll(parseHeaderDeviceTables(html));
        if (!out.isEmpty()) return out;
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
                            if (m.find()) mac = m.group().replace("-", ":").toUpperCase(Locale.ROOT);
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
            String macValue = mac.group().replace("-", ":").toUpperCase(Locale.ROOT);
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
        if (!out.isEmpty()) return out;
        // ARP/MAC/DHCP tables flatten to lines; an IP and MAC on the same line (or the
        // next line, same row) are one device. The router's own address is not a device.
        for (int li = 0; li < lines.length; li++) {
            String window = lines[li];
            Matcher ipM = IPV4.matcher(window);
            Matcher macM = MAC.matcher(window);
            if (!ipM.find() || !macM.find()) continue;
            String ipValue = ipM.group();
            String macValue = macM.group().replace("-", ":").toUpperCase(Locale.ROOT);
            if ("192.168.1.1".equals(ipValue)) continue;
            if (!seen.add(macValue + "|" + ipValue)) continue;
            String hostname = null;
            for (String token : window.trim().split("\\s+")) {
                String t = token.trim();
                if (t.length() == 0 || t.length() > 64) continue;
                if (IPV4.matcher(t).find() || MAC.matcher(t).find()) continue;
                String low = t.toLowerCase(Locale.ROOT);
                if (low.contains("hostname") || low.contains("device") || low.contains("mac")
                        || low.contains("address") || low.equals("connected")
                        || low.equals("arp") || low.equals("dhcp") || low.equals("lan")
                        || low.equals("wlan") || low.equals("table") || low.equals("client")
                        || low.equals("status") || low.matches("[0-9]+")) continue;
                hostname = t;
                break;
            }
            out.add(new LanDevice(hostname, ipValue, macValue));
            if (out.size() >= 64) break;
        }
        return out;
    }


    private static List<List<String>> tableRows(String html) {
        List<List<String>> rows = new ArrayList<List<String>>();
        Matcher rowMatcher = ROW.matcher(html == null ? "" : html);
        while (rowMatcher.find() && rows.size() < 256) {
            List<String> cells = new ArrayList<String>();
            Matcher cellMatcher = CELL.matcher(rowMatcher.group(1));
            while (cellMatcher.find() && cells.size() < 32) {
                String cell = visibleText(cellMatcher.group(1)).trim()
                        .replaceAll("\\s+", " ");
                // Embedded synthetic blocks appended by visibleText are not cell values.
                int synthetic = cell.indexOf("WLAN Client Status Client-");
                if (synthetic >= 0) cell = cell.substring(0, synthetic).trim();
                cells.add(cell);
            }
            if (!cells.isEmpty()) rows.add(cells);
        }
        return rows;
    }

    private static String sectionBefore(String html, int at) {
        String before = html.substring(0, Math.max(0, at)).toLowerCase(Locale.ROOT);
        int wlan = before.lastIndexOf("wlan client status");
        int lan = before.lastIndexOf("lan client status");
        if (wlan < 0 && lan < 0) return null;
        return wlan > lan ? "WLAN" : "LAN";
    }

    private static LanDevice deviceFromFields(String name, String ssid, String ip,
                                              String mac, String section, boolean ipv6) {
        String cleanName = cleanDeviceValue(name);
        String cleanSsid = cleanDeviceValue(ssid);
        if ("-".equals(cleanSsid)) cleanSsid = null;
        Matcher ipMatcher = ip == null ? null : IPV4.matcher(ip);
        String cleanIp = ipMatcher != null && ipMatcher.find() ? ipMatcher.group() : null;
        if ("192.168.1.1".equals(cleanIp)) return null; // the router itself
        Matcher macMatcher = mac == null ? null : MAC.matcher(mac);
        String cleanMac = macMatcher != null && macMatcher.find()
                ? macMatcher.group().replace("-", ":").toUpperCase(Locale.ROOT) : null;
        boolean identity = (cleanMac != null
                && (cleanIp != null || cleanName != null || cleanSsid != null))
                || (cleanIp != null && (cleanName != null || cleanSsid != null));
        return identity ? new LanDevice(cleanName, cleanIp, cleanMac, cleanSsid,
                section, ipv6) : null;
    }

    /** ZTE transposed table: Client-1..N are columns; SSID/Name/IP/MAC are rows. */
    private static List<LanDevice> parseColumnarClientTables(String html) {
        List<LanDevice> out = new ArrayList<LanDevice>();
        Set<String> seen = new LinkedHashSet<String>();
        List<List<String>> rows = tableRows(html);
        Pattern clientHead = Pattern.compile("(?i)^client[- ]?([0-9]+)$");
        for (int r = 0; r < rows.size(); r++) {
            List<String> head = rows.get(r);
            if (head.size() < 2) continue;
            int firstClient = -1, clientCount = 0;
            for (int c = 0; c < head.size(); c++) {
                if (clientHead.matcher(head.get(c).trim()).matches()) {
                    if (firstClient < 0) firstClient = c;
                    clientCount++;
                }
            }
            if (firstClient < 0 || clientCount == 0) continue;
            // A one-client transposed table is valid; require labelled rows below.
            String[] names = new String[head.size()];
            String[] ssids = new String[head.size()];
            String[] ips = new String[head.size()];
            String[] macs = new String[head.size()];
            boolean[] ipv6 = new boolean[head.size()];
            int labelledRows = 0;
            for (int i = r + 1; i < rows.size() && i <= r + 12; i++) {
                List<String> row = rows.get(i);
                if (row.isEmpty()) continue;
                String label = row.get(0).trim().toLowerCase(Locale.ROOT);
                if (!isDeviceLabel(label)) {
                    if (labelledRows > 0) break;
                    continue;
                }
                labelledRows++;
                for (int c = firstClient; c < head.size() && c < row.size(); c++) {
                    if (!clientHead.matcher(head.get(c).trim()).matches()) continue;
                    String value = row.get(c);
                    if (label.equals("ssid")) ssids[c] = value;
                    else if (label.equals("name")) names[c] = value;
                    else if (label.startsWith("ipv4")) ips[c] = value;
                    else if (label.startsWith("mac")) macs[c] = value;
                    else if (label.startsWith("ipv6")) ipv6[c] = isIpv6Value(value);
                }
            }
            if (labelledRows < 2) continue;
            String section = sectionBefore(html, Math.max(0,
                    html.toLowerCase(Locale.ROOT).indexOf("client-")));
            for (int c = firstClient; c < head.size(); c++) {
                LanDevice device = deviceFromFields(names[c], ssids[c], ips[c], macs[c],
                        section, ipv6[c]);
                if (device != null && seen.add(device.key())) out.add(device);
            }
            if (!out.isEmpty()) return out;
        }
        return out;
    }

    /** DHCP/ARP/WLAN table with field names as column headers. */
    private static List<LanDevice> parseHeaderDeviceTables(String html) {
        List<LanDevice> out = new ArrayList<LanDevice>();
        Set<String> seen = new LinkedHashSet<String>();
        List<List<String>> rows = tableRows(html);
        for (int r = 0; r < rows.size(); r++) {
            List<String> head = rows.get(r);
            int nameCol = -1, ssidCol = -1, ipCol = -1, macCol = -1, ipv6Col = -1;
            for (int c = 0; c < head.size(); c++) {
                String label = head.get(c).trim().toLowerCase(Locale.ROOT);
                if (label.equals("ssid")) ssidCol = c;
                else if (label.equals("name") || label.contains("hostname")
                        || label.contains("device name") || label.equals("device")) nameCol = c;
                else if (label.startsWith("ipv4") || label.equals("ip")
                        || label.contains("ip address")) ipCol = c;
                else if (label.startsWith("ipv6")) ipv6Col = c;
                else if (label.startsWith("mac")) macCol = c;
            }
            if (macCol < 0 && ipCol < 0) continue;
            if (nameCol < 0 && ssidCol < 0 && (macCol < 0 || ipCol < 0)) continue;
            String section = sectionBefore(html, Math.max(0,
                    html.toLowerCase(Locale.ROOT).indexOf("client status")));
            for (int i = r + 1; i < rows.size() && i <= r + 128; i++) {
                List<String> row = rows.get(i);
                java.util.function.IntFunction<String> at = c ->
                        c >= 0 && c < row.size() ? row.get(c) : null;
                LanDevice device = deviceFromFields(at.apply(nameCol), at.apply(ssidCol),
                        at.apply(ipCol), at.apply(macCol), section,
                        ipv6Col >= 0 && ipv6Col < row.size()
                                && isIpv6Value(row.get(ipv6Col)));
                if (device != null && device.mac != null && seen.add(device.key()))
                    out.add(device);
                if (out.size() >= 64) break;
            }
            if (!out.isEmpty()) return out;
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
        // Interface labels are not values for any device field either.
        if (cleaned.toLowerCase(Locale.ROOT).replace(" ", "")
                .matches("(e?ssid)[-_]?[0-9]+")) return null;
        return cleaned;
    }

    private static boolean isIpv6Value(String value) {
        if (value == null) return false;
        String v = value.trim();
        return v.contains(":") && !"::".equals(v)
                && Pattern.compile("(?i)^[0-9a-f:]+(?:/[0-9]+)?$").matcher(v).matches();
    }

    static String cleanLimitValue(String value) {
        String cleaned = cleanDeviceValue(value);
        if (cleaned == null || "-".equals(cleaned)) return null;
        String low = cleaned.toLowerCase(Locale.ROOT);
        if (low.equals("unlimited") || low.equals("no limit") || low.equals("none")
                || low.equals("0")) return "بدون حد (كما قرأه الراوتر: " + cleaned + ")";
        return cleaned;
    }

    /** SSID1/SSID-2 etc. are interface labels on this firmware, never a network name. */
    static String cleanSsidValue(String value) {
        String cleaned = cleanDeviceValue(value);
        if (cleaned == null) return null;
        String low = cleaned.toLowerCase(Locale.ROOT).replace(" ", "");
        if (low.matches("(e?ssid|wlan|guestssid)[-_]?[0-9]*")
                || low.equals("ssid") || low.equals("essid")
                || low.equals("networkname") || low.equals("guest")
                || "-".equals(cleaned)) return null;
        return cleaned;
    }

    private static Boolean parseEnabledValue(String value) {
        if (value == null) return null;
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (v.equals("1") || v.equals("true") || v.equals("enable") || v.equals("enabled")
                || v.equals("on") || v.equals("yes") || v.equals("checked")) return Boolean.TRUE;
        if (v.equals("0") || v.equals("false") || v.equals("disable") || v.equals("disabled")
                || v.equals("off") || v.equals("no")) return Boolean.FALSE;
        return null;
    }

    /**
     * Real Wi-Fi / guest names and guest state from explicit fields only. Input
     * name/id SSID/ESSID (optionally indexed) carries the value; the client
     * table's SSID column carries only the interface label and is rejected by
     * cleanSsidValue. Guest state requires an explicit guest field: SSID2 alone
     * is not proof of a guest network. Secret inputs are never read.
     */
    static WifiSnapshot parseWifiHtml(String html, long atMs, Source source) {
        if (html == null || isLoginDocument(html)) return null;
        // Fast guard: visibleText/embedded extraction is expensive on huge
        // shell pages; a page with no ssid/guest word cannot carry these fields.
        String htmlLow = html.toLowerCase(Locale.ROOT);
        if (!htmlLow.contains("ssid") && !htmlLow.contains("guest")
                && !htmlLow.contains("essid") && !htmlLow.contains("network name"))
            return null;
        String ssid = null, guestSsid = null;
        Boolean guestEnabled = null;
        String guestSpeedLimit = null, guestDataLimit = null, guestTimeLimit = null;
        Matcher inputs = Pattern.compile("(?is)<(?:input|select)\\b[^>]*>").matcher(html);
        while (inputs.find()) {
            String tag = inputs.group();
            String type = attrValue(tag, "type");
            boolean checkbox = type != null && (type.equalsIgnoreCase("checkbox")
                    || type.equalsIgnoreCase("radio"));
            if (type != null && (type.equalsIgnoreCase("password")
                    || type.equalsIgnoreCase("button") || type.equalsIgnoreCase("submit")
                    || type.equalsIgnoreCase("file"))) continue;
            String name = attrValue(tag, "name");
            String id = attrValue(tag, "id");
            if (isSecretName(name) || isSecretName(id)) continue;
            String key = normalizeKey(name != null ? name : id);
            if (key.length() == 0) continue;
            boolean guest = key.contains("guest");
            String value = attrValue(tag, "value");
            if (tag.toLowerCase(Locale.ROOT).startsWith("<select")) {
                int end = html.toLowerCase(Locale.ROOT).indexOf("</select>",
                        inputs.start());
                String block = end > inputs.start()
                        ? html.substring(inputs.start(), end) : tag;
                Matcher options = Pattern.compile("(?is)<option\\b([^>]*)>(.*?)</option>")
                        .matcher(block);
                String chosen = null;
                while (options.find()) {
                    String ov = attrValue(options.group(1), "value");
                    if (ov == null) ov = visibleText(options.group(2)).trim();
                    if (chosen == null) chosen = ov;
                    if (options.group(1).toLowerCase(Locale.ROOT).contains("selected")) {
                        chosen = ov;
                        break;
                    }
                }
                value = chosen;
            }
            if (guest && (key.contains("bandwidth") || key.contains("ratelimit")
                    || key.contains("speedlimit") || key.contains("datalimit")
                    || key.contains("quota") || key.contains("timelimit")
                    || key.contains("duration") || key.contains("schedule"))) {
                String cleaned = cleanLimitValue(jsUnescape(value));
                if (cleaned != null) {
                    if ((key.contains("bandwidth") || key.contains("ratelimit")
                            || key.contains("speedlimit")) && guestSpeedLimit == null)
                        guestSpeedLimit = cleaned;
                    else if ((key.contains("datalimit") || key.contains("quota"))
                            && guestDataLimit == null) guestDataLimit = cleaned;
                    else if (guestTimeLimit == null) guestTimeLimit = cleaned;
                }
                continue;
            }
            if (guest && (key.contains("enable") || key.contains("switch")
                    || key.contains("status") || checkbox
                    || key.equals("guestnetwork") || key.equals("guestwlan"))) {
                Boolean parsed = checkbox
                        ? Boolean.valueOf(tag.toLowerCase(Locale.ROOT).contains("checked"))
                        : parseEnabledValue(value);
                if (parsed != null && guestEnabled == null) guestEnabled = parsed;
                continue;
            }
            if (checkbox) continue;
            boolean ssidKey = key.matches("(wlan|wifi|wireless)?(e?ssid)(name)?[0-9]*")
                    || key.matches("(e?ssid)(name)?[0-9]*")
                    || key.equals("networkname") || key.equals("wifiname");
            if (guest && key.contains("ssid")) {
                String cleaned = cleanSsidValue(jsUnescape(value));
                if (cleaned != null && guestSsid == null) guestSsid = cleaned;
            } else if (!guest && ssidKey && !key.contains("hide")
                    && !key.contains("broadcast")) {
                String cleaned = cleanSsidValue(jsUnescape(value));
                if (cleaned != null && ssid == null) ssid = cleaned;
            }
        }
        if (ssid == null || guestSsid == null || guestEnabled == null
                || guestSpeedLimit == null || guestDataLimit == null
                || guestTimeLimit == null) {
            String[] lines = visibleText(html).split("\\n");
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].trim();
                String low = line.toLowerCase(Locale.ROOT);
                String next = nextNonEmpty(lines, i + 1);
                if (next == null) continue;
                if (guestEnabled == null && (low.equals("guest network")
                        || low.equals("guest wlan") || low.equals("guest ssid status")
                        || low.equals("guest network status"))) {
                    guestEnabled = parseEnabledValue(next);
                } else if (guestSsid == null && (low.equals("guest ssid")
                        || low.equals("guest network name"))) {
                    guestSsid = cleanSsidValue(next);
                } else if (guestSpeedLimit == null && (low.equals("guest bandwidth limit")
                        || low.equals("guest speed limit")
                        || low.equals("guest rate limit"))) {
                    guestSpeedLimit = cleanLimitValue(next);
                } else if (guestDataLimit == null && (low.equals("guest data limit")
                        || low.equals("guest quota") || low.equals("guest traffic limit"))) {
                    guestDataLimit = cleanLimitValue(next);
                } else if (guestTimeLimit == null && (low.equals("guest time limit")
                        || low.equals("guest duration") || low.equals("guest schedule"))) {
                    guestTimeLimit = cleanLimitValue(next);
                } else if (ssid == null && (low.equals("ssid") || low.equals("essid")
                        || low.equals("network name") || low.equals("wlan name")
                        || low.equals("wi-fi name") || low.equals("wifi name"))) {
                    ssid = cleanSsidValue(next);
                }
            }
        }
        if (ssid == null) {
            Matcher assigns = Pattern.compile(
                    "(?is)\\b(?:frm_?)?(?:wlan_?|wifi_?)?e?ssid[0-9]*\\s*[:=]\\s*"
                            + "(?:'((?:[^'\\\\]|\\\\.)*)'|\"((?:[^\"\\\\]|\\\\.)*)\")")
                    .matcher(html);
            while (assigns.find() && ssid == null) {
                String v = assigns.group(1) != null ? assigns.group(1) : assigns.group(2);
                ssid = cleanSsidValue(jsUnescape(v));
            }
        }
        if (ssid == null || guestSsid == null || guestEnabled == null) {
            EmbeddedValues embedded = extractEmbedded(html);
            for (Map.Entry<String, String> e : embedded.byId.entrySet()) {
                String key = normalizeKey(e.getKey());
                if (isSecretName(e.getKey())) continue;
                boolean guest = key.contains("guest");
                if (guest && guestEnabled == null && (key.contains("enable")
                        || key.contains("status") || key.contains("switch")))
                    guestEnabled = parseEnabledValue(e.getValue());
                else if (guest && guestSsid == null && key.contains("ssid"))
                    guestSsid = cleanSsidValue(jsUnescape(e.getValue()));
                else if (!guest && ssid == null && key.matches("(wlan|wifi|wireless)?(e?ssid)(name)?[0-9]*"))
                    ssid = cleanSsidValue(jsUnescape(e.getValue()));
            }
        }
        if (guestEnabled == null || guestSsid == null) {
            Matcher ga = Pattern.compile("(?is)\\b([A-Za-z0-9_]*guest[A-Za-z0-9_]*)\\s*[:=]\\s*"
                    + "(?:'([^']*)'|\"([^\"]*)\"|([0-9]+))").matcher(html);
            while (ga.find()) {
                String key = normalizeKey(ga.group(1));
                String v = ga.group(2) != null ? ga.group(2)
                        : ga.group(3) != null ? ga.group(3) : ga.group(4);
                if (guestEnabled == null && (key.contains("enable")
                        || key.contains("status") || key.contains("switch")))
                    guestEnabled = parseEnabledValue(v);
                else if (guestSsid == null && key.contains("ssid"))
                    guestSsid = cleanSsidValue(jsUnescape(v));
            }
        }
        WifiSnapshot out = new WifiSnapshot(atMs, source, ssid, guestSsid, guestEnabled,
                guestSpeedLimit, guestDataLimit, guestTimeLimit);
        return out.hasAny() ? out : null;
    }

    /** The confirmed login document: username + password + token machinery together. */
    static boolean isLoginDocument(String html) {
        if (html == null) return false;
        String low = html.toLowerCase(Locale.ROOT);
        return low.contains("frm_username") && low.contains("frm_password")
                && (low.contains("frm_logintoken") || low.contains("logintoken_lua.lua"));
    }

    /**
     * Values embedded in firmware script/data without executing any of it. The phone's home
     * page carried 17 DSL labels and zero input/script values, so values may live in JS
     * objects/arrays/assignments or element assignments rather than input cells.
     */
    static final class EmbeddedValues {
        final Map<String, String> byId = new LinkedHashMap<String, String>();
        final Map<String, String> byClass = new LinkedHashMap<String, String>();
        final List<String> lines = new ArrayList<String>();
        int assignments;
        int objects;
        int arrays;
        int elements;
        int inputMapped;
        int deviceInputGroups;
        final java.util.List<String> mappedKeys = new ArrayList<String>();
        int total() { return byId.size() + byClass.size() + lines.size(); }
    }

    private static Map<String, String> scriptValues(String html) {
        return extractEmbedded(html).byId;
    }

    private static String jsUnescape(String value) {
        if (value == null) return null;
        String out = value.replace("\\'", "'").replace("\\\"", "\"")
                .replace("\\/", "/").replace("\\n", " ").replace("\\r", " ")
                .replace("\\t", " ").replace("\\\\", "\\").trim();
        out = out.replaceAll("(?is)<[^>]+>", " ").replaceAll("\\s+", " ").trim();
        return out.length() == 0 || out.length() > 160 ? null : out;
    }

    private static String normalizeKey(String key) {
        if (key == null) return "";
        String k = key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (k.startsWith("frm")) k = k.substring(3);
        return k;
    }

    private static String dslLabelForKey(String key) {
        String k = normalizeKey(key);
        if (k.length() == 0) return null;
        // Settings/limits are never readings, however DSL-like their names look.
        if (k.contains("limit") || k.contains("threshold") || k.contains("userprofile")
                || k.contains("wlan") || k.contains("ssid") || k.contains("config")
                || k.contains("setting") || k.contains("target") || k.contains("minrate")
                || k.contains("maxdelay") || k.contains("profileid")) return null;
        boolean up = k.contains("updown") || k.contains("upstream") || k.contains("upcurr") || k.contains("upmax")
                || k.contains("uprate") || k.contains("upspeed") || k.contains("upbitrate")
                || k.contains("upsync") || k.contains("uplink") || k.contains("txrate")
                || k.contains("sendrate") || k.endsWith("up") || k.contains("rateup")
                || k.contains("marginup") || k.contains("attenuationup")
                || k.contains("powerup") || k.contains("crcup") || k.contains("fecup")
                || k.contains("depthup") || k.contains("delayup") || k.contains("inpup");
        boolean down = k.contains("updown") || k.contains("downstream") || k.contains("downcurr")
                || k.contains("downmax") || k.contains("downrate") || k.contains("downspeed")
                || k.contains("downbitrate") || k.contains("downsync")
                || k.contains("downlink") || k.contains("rxrate") || k.contains("recvrate")
                || k.contains("receiverate") || k.endsWith("down") || k.contains("ratedown")
                || k.contains("margindown") || k.contains("attenuationdown")
                || k.contains("powerdown") || k.contains("crcdown") || k.contains("fecdown")
                || k.contains("depthdown") || k.contains("delaydown") || k.contains("inpdown");
        if (k.contains("linkstatus") || k.contains("dslstatus") || k.contains("linestatus")
                || k.equals("status") && k.contains("dsl")) return "Link Status";
        if (k.contains("modulation")) return "Modulation Type";
        boolean attainable = k.contains("attainable") || k.contains("maxbitrate")
                || k.contains("maxrate") || k.contains("maxsync") || k.contains("capacity");
        boolean rate = k.contains("currbitrate") || k.contains("actualrate")
                || k.contains("syncrate") || k.contains("linerate") || k.contains("linkrate")
                || k.contains("bitrate") || k.contains("downrate") || k.contains("uprate")
                || k.contains("downspeed") || k.contains("upspeed") || k.contains("rxrate")
                || k.contains("txrate") || k.contains("currrate") || k.contains("syncspeed")
                || k.endsWith("rate") || k.endsWith("speed");
        if (attainable && up && !down) return "Attainable Upstream";
        if (attainable && down && !up) return "Attainable Downstream";
        if (attainable) return "Attainable Rate(Up/Down)";
        if (rate && up && !down) return "Upstream Rate";
        if (rate && down && !up) return "Downstream Rate";
        if (rate) return "Actual Rate(Up/Down)";
        if (k.contains("noisemargin") || k.contains("snrmargin") || k.contains("snr")) {
            if (up && !down) return "SNR Margin Upstream";
            if (down && !up) return "SNR Margin Downstream";
            return "Noise Margin(Up/Down)";
        }
        if (k.contains("attenuation") || k.contains("lineattn") || k.endsWith("attn")) {
            if (up && !down) return "Attenuation Upstream";
            if (down && !up) return "Attenuation Downstream";
            return "Line Attenuation(Up/Down)";
        }
        if (k.contains("outputpower") || k.contains("txpower") || k.contains("transmitpower")) {
            if (up && !down) return "Output Power Upstream";
            if (down && !up) return "Output Power Downstream";
            return "Output Power(Up/Down)";
        }
        if (k.contains("datapath")) return "Data Path(Up/Down)";
        if (k.contains("interleavedepth") || k.contains("depth")) {
            if (up && !down) return "Interleave Depth Upstream";
            if (down && !up) return "Interleave Depth Downstream";
            return "Interleave Depth(Up/Down)";
        }
        if (k.contains("interleavedelay") || k.contains("delay")) {
            if (up && !down) return "Interleave Delay Upstream";
            if (down && !up) return "Interleave Delay Downstream";
            return "Interleave Delay(Up/Down)";
        }
        if (k.contains("inp")) {
            if (up && !down) return "INP Upstream";
            if (down && !up) return "INP Downstream";
            return "INP(Up/Down)";
        }
        if (k.contains("dslprofile") || k.endsWith("profile") || k.contains("vdslprofile"))
            return "Profile";
        if (k.contains("showtime") || k.contains("linktime") || k.contains("dsluptime"))
            return "Showtime Start";
        if (k.contains("linkencap") || k.contains("encapsulation")) return "LinkEncap";
        if (k.contains("crc")) {
            if (up && !down) return "CRC Errors Upstream";
            if (down && !up) return "CRC Errors Downstream";
            return "CRC Errors(Up/Down)";
        }
        if (k.contains("fec")) {
            if (up && !down) return "FEC Errors Upstream";
            if (down && !up) return "FEC Errors Downstream";
            return "FEC Errors(Up/Down)";
        }
        if (k.contains("hec")) return "HEC Errors";
        return null;
    }

    private static void addEmbeddedLine(EmbeddedValues out, String label, String rawValue) {
        String value = jsUnescape(rawValue);
        if (label == null || value == null || isKnownDslLabel(value)) return;
        String line = label + "\n" + value;
        if (!out.lines.contains(line)) out.lines.add(line);
    }

    /**
     * Home page evidence: 74 input values, 17 DSL labels, zero script values. The
     * values live in input name/id attributes, often in a form away from the label
     * table, so map by name/id and by client index; in-row inputs also keep their
     * table position through htmlWithValues.
     */
    private static void extractInputValues(String html, EmbeddedValues out) {
        Map<String, Map<String, String>> clients =
                new LinkedHashMap<String, Map<String, String>>();
        Matcher inputs = Pattern.compile("(?is)<input\\b[^>]*>").matcher(html);
        while (inputs.find()) {
            String tag = inputs.group();
            String type = attrValue(tag, "type");
            if (type != null && (type.equalsIgnoreCase("password")
                    || type.equalsIgnoreCase("button") || type.equalsIgnoreCase("submit")
                    || type.equalsIgnoreCase("checkbox") || type.equalsIgnoreCase("radio")
                    || type.equalsIgnoreCase("file"))) continue;
            String name = attrValue(tag, "name");
            String id = attrValue(tag, "id");
            if (isSecretName(name) || isSecretName(id)) continue;
            String value = jsUnescape(attrValue(tag, "value"));
            if (value == null) continue;
            String key = name != null ? name : id;
            if (key == null) continue;
            String label = dslLabelForKey(key);
            if (label == null && id != null) label = dslLabelForKey(id);
            if (label != null) {
                int before = out.lines.size();
                addEmbeddedLine(out, label, value);
                if (out.lines.size() > before) {
                    out.inputMapped++;
                    String safeKey = key.replaceAll("[^A-Za-z0-9_-]", "");
                    if (safeKey.length() > 0 && safeKey.length() <= 48
                            && !out.mappedKeys.contains(safeKey)) out.mappedKeys.add(safeKey);
                }
                continue;
            }
            String normalized = normalizeKey(key);
            Matcher suffix = Pattern.compile("^(.*?)([0-9]+)$").matcher(normalized);
            String base = suffix.matches() ? suffix.group(1) : normalized;
            String index = suffix.matches() ? suffix.group(2) : "0";
            Matcher embeddedIndex = Pattern.compile(
                    "^(client|device|host|wlan|lan|dhcp|arp)([0-9]+)(.*)$").matcher(base);
            if (embeddedIndex.matches()) {
                base = embeddedIndex.group(1) + embeddedIndex.group(3);
                index = embeddedIndex.group(2);
            }
            String field = null;
            if (base.contains("mac")) field = "mac";
            else if (base.contains("ipv6")) field = "ipv6";
            else if (base.contains("ipv4") || base.contains("ipaddress")
                    || base.endsWith("ip")) field = "ip";
            else if (base.contains("hostname") || base.contains("devicename")
                    || base.contains("clientname") || base.endsWith("name")) field = "name";
            else if (base.contains("ssid")) field = "ssid";
            boolean clientContext = base.contains("client") || base.contains("device")
                    || base.contains("host") || base.contains("wlan") || base.contains("lan")
                    || base.contains("dhcp") || base.contains("arp") || base.contains("mac");
            if (field == null || !clientContext) continue;
            String family = base.replace("macaddress", "").replace("mac", "")
                    .replace("ipv4address", "").replace("ipv4", "")
                    .replace("ipv6address", "").replace("ipv6", "")
                    .replace("ipaddress", "").replace("hostname", "")
                    .replace("devicename", "").replace("clientname", "")
                    .replace("ssid", "").replace("name", "").replace("ip", "");
            String group = family + "#" + index;
            Map<String, String> client = clients.get(group);
            if (client == null) {
                client = new LinkedHashMap<String, String>();
                clients.put(group, client);
            }
            if (!client.containsKey(field)) client.put(field, value);
            else if (!value.equals(client.get(field))) client.put(field, "");
        }
        out.deviceInputGroups = clients.size();
        int clientNo = 0;
        for (Map<String, String> client : clients.values()) {
            String mac = client.get("mac"), ip = client.get("ip");
            String name = client.get("name"), ssid = client.get("ssid");
            boolean hasMac = mac != null && MAC.matcher(mac).find();
            boolean hasIp = ip != null && IPV4.matcher(ip).find();
            if (!((hasMac && (hasIp || name != null || ssid != null))
                    || (hasIp && (name != null || ssid != null)))) continue;
            clientNo++;
            StringBuilder block = new StringBuilder();
            block.append("WLAN Client Status\nClient-").append(clientNo).append('\n');
            if (ssid != null) block.append("SSID\n").append(ssid).append('\n');
            if (name != null) block.append("Name\n").append(name).append('\n');
            if (ip != null) block.append("IPv4 Address\n").append(ip).append('\n');
            if (mac != null) block.append("MAC Address\n").append(mac).append('\n');
            if (client.get("ipv6") != null)
                block.append("IPv6 Address\n").append(client.get("ipv6")).append('\n');
            String line = block.toString().trim();
            if (!out.lines.contains(line)) {
                out.lines.add(line);
                out.inputMapped++;
            }
        }
    }


    private static void extractSelectTextareaValues(String html, EmbeddedValues out) {
        Matcher selects = Pattern.compile("(?is)<select\\b([^>]*)>(.*?)</select>").matcher(html);
        while (selects.find()) {
            String attrs = selects.group(1);
            String name = attrValue(attrs, "name");
            String id = attrValue(attrs, "id");
            if (isSecretName(name) || isSecretName(id)) continue;
            String key = name != null ? name : id;
            String label = key == null ? null : dslLabelForKey(key);
            if (label == null && id != null) label = dslLabelForKey(id);
            if (label == null) continue;
            Matcher options = Pattern.compile("(?is)<option\\b([^>]*)>(.*?)</option>")
                    .matcher(selects.group(2));
            String chosen = null;
            while (options.find()) {
                String value = attrValue(options.group(1), "value");
                if (value == null) value = visibleText(options.group(2)).trim();
                if (chosen == null) chosen = value;
                if (options.group(1).toLowerCase(Locale.ROOT).contains("selected")) {
                    chosen = value;
                    break;
                }
            }
            int before = out.lines.size();
            addEmbeddedLine(out, label, chosen);
            if (out.lines.size() > before) out.inputMapped++;
        }
        Matcher areas = Pattern.compile("(?is)<textarea\\b([^>]*)>(.*?)</textarea>").matcher(html);
        while (areas.find()) {
            String name = attrValue(areas.group(1), "name");
            String id = attrValue(areas.group(1), "id");
            if (isSecretName(name) || isSecretName(id)) continue;
            String key = name != null ? name : id;
            String label = key == null ? null : dslLabelForKey(key);
            if (label == null && id != null) label = dslLabelForKey(id);
            if (label == null) continue;
            int before = out.lines.size();
            addEmbeddedLine(out, label, visibleText(areas.group(2)).trim());
            if (out.lines.size() > before) out.inputMapped++;
        }
    }

    static EmbeddedValues extractEmbedded(String html) {
        EmbeddedValues out = new EmbeddedValues();
        if (html == null) return out;
        extractInputValues(html, out);
        extractSelectTextareaValues(html, out);
        String[] idPatterns = {
            "(?is)Transfer_meaning\\s*\\(\\s*['\"]([^'\"]+)['\"]\\s*,\\s*'((?:[^'\\\\]|\\\\.)*)'\\s*\\)",
            "(?is)Transfer_meaning\\s*\\(\\s*['\"]([^'\"]+)['\"]\\s*,\\s*\"((?:[^\"\\\\]|\\\\.)*)\"\\s*\\)",
            "(?is)getElementById\\s*\\(\\s*['\"]([^'\"]+)['\"]\\s*\\)\\s*\\.\\s*(?:innerHTML|innerText|textContent|value)\\s*=\\s*'((?:[^'\\\\]|\\\\.)*)'",
            "(?is)getElementById\\s*\\(\\s*['\"]([^'\"]+)['\"]\\s*\\)\\s*\\.\\s*(?:innerHTML|innerText|textContent|value)\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\"",
            "(?is)querySelector\\s*\\(\\s*['\"]#([A-Za-z0-9_\\-]+)['\"]\\s*\\)\\s*\\.\\s*(?:innerHTML|innerText|textContent|value)\\s*=\\s*'((?:[^'\\\\]|\\\\.)*)'",
            "(?is)querySelector\\s*\\(\\s*['\"]#([A-Za-z0-9_\\-]+)['\"]\\s*\\)\\s*\\.\\s*(?:innerHTML|innerText|textContent|value)\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\""};
        for (String pattern : idPatterns) {
            Matcher m = Pattern.compile(pattern).matcher(html);
            while (m.find()) {
                String value = jsUnescape(m.group(2));
                if (value != null && !isSecretName(m.group(1))) {
                    if (!out.byId.containsKey(m.group(1))) out.elements++;
                    out.byId.put(m.group(1), value);
                }
            }
        }
        Matcher classAssign = Pattern.compile(
                "(?is)querySelector\\s*\\(\\s*['\"]\\.([A-Za-z0-9_\\-]+)['\"]\\s*\\)\\s*\\.\\s*"
                        + "(?:innerHTML|innerText|textContent|value)\\s*=\\s*"
                        + "(?:'((?:[^'\\\\]|\\\\.)*)'|\"((?:[^\"\\\\]|\\\\.)*)\")").matcher(html);
        while (classAssign.find()) {
            String value = jsUnescape(classAssign.group(2) != null
                    ? classAssign.group(2) : classAssign.group(3));
            if (value != null && !isSecretName(classAssign.group(1))) {
                if (!out.byClass.containsKey(classAssign.group(1))) out.elements++;
                out.byClass.put(classAssign.group(1), value);
            }
        }
        // var el = document.getElementById('id'); el.textContent = 'value';
        Map<String, String> aliases = new LinkedHashMap<String, String>();
        Matcher alias = Pattern.compile(
                "(?is)(?:var|let|const)\\s+([A-Za-z_$][A-Za-z0-9_$]{0,63})\\s*=\\s*"
                        + "(?:document\\.)?getElementById\\s*\\(\\s*['\"]([^'\"]+)['\"]\\s*\\)")
                .matcher(html);
        while (alias.find()) aliases.put(alias.group(1), alias.group(2));
        for (Map.Entry<String, String> e : aliases.entrySet()) {
            Matcher m = Pattern.compile("(?is)\\b" + Pattern.quote(e.getKey())
                    + "\\s*\\.\\s*(?:innerHTML|innerText|textContent|value)\\s*=\\s*"
                    + "(?:'((?:[^'\\\\]|\\\\.)*)'|\"((?:[^\"\\\\]|\\\\.)*)\")").matcher(html);
            while (m.find()) {
                String value = jsUnescape(m.group(1) != null ? m.group(1) : m.group(2));
                if (value != null && !isSecretName(e.getValue())) {
                    if (!out.byId.containsKey(e.getValue())) out.elements++;
                    out.byId.put(e.getValue(), value);
                }
            }
        }
        // Client objects first: synthesize bounded Client-N blocks, IPv6 presence only later.
        Matcher objects = Pattern.compile("(?is)\\{([^{}]{1,1200})\\}").matcher(html);
        int clientNo = 0;
        while (objects.find()) {
            String body = objects.group(1);
            Map<String, String> fields = keyValues(body);
            boolean hasDsl = false;
            for (String key : fields.keySet()) if (dslLabelForKey(key) != null) hasDsl = true;
            String mac = firstField(fields, "mac", "macaddress");
            String ip = firstField(fields, "ipv4", "ipv4address", "ip", "ipaddress");
            String name = firstField(fields, "name", "hostname", "devicename");
            String ssid = firstField(fields, "ssid");
            String ipv6 = firstField(fields, "ipv6", "ipv6address");
            if ((mac != null && MAC.matcher(mac).find())
                    || (ip != null && IPV4.matcher(ip).find() && (name != null || ssid != null))) {
                out.objects++;
                clientNo++;
                StringBuilder block = new StringBuilder();
                block.append("WLAN Client Status\nClient-").append(clientNo).append('\n');
                if (ssid != null) block.append("SSID\n").append(ssid).append('\n');
                if (name != null) block.append("Name\n").append(name).append('\n');
                if (ip != null) block.append("IPv4 Address\n").append(ip).append('\n');
                if (mac != null) block.append("MAC Address\n").append(mac).append('\n');
                if (ipv6 != null) block.append("IPv6 Address\n").append(ipv6).append('\n');
                String line = block.toString().trim();
                if (!out.lines.contains(line)) out.lines.add(line);
                continue;
            }
            if (hasDsl) {
                out.objects++;
                for (Map.Entry<String, String> e : fields.entrySet())
                    addEmbeddedLine(out, dslLabelForKey(e.getKey()), e.getValue());
            }
            String label = firstField(fields, "label", "title", "key");
            String value = firstField(fields, "value", "text", "data");
            if (label != null && value != null) {
                String dslLabel = dslLabelForKey(label);
                if (dslLabel == null && isKnownDslLabel(label)) dslLabel = label.trim();
                if (dslLabel != null) { out.objects++; addEmbeddedLine(out, dslLabel, value); }
            }
        }

        Matcher indexed = Pattern.compile(
                "(?is)\\b([A-Za-z_$][A-Za-z0-9_$]{0,63})\\s*\\[\\s*([0-9]{1,3})\\s*\\]\\s*=\\s*"
                        + "(?:'((?:[^'\\\\]|\\\\.)*)'|\"((?:[^\"\\\\]|\\\\.)*)\")").matcher(html);
        Map<String, Map<String, String>> indexedClients =
                new LinkedHashMap<String, Map<String, String>>();
        while (indexed.find()) {
            String key = normalizeKey(indexed.group(1));
            if (isSecretName(indexed.group(1))) continue;
            String field = null;
            if (key.contains("mac")) field = "mac";
            else if (key.contains("ipv6")) field = "ipv6";
            else if (key.contains("ipv4") || key.contains("ipaddress") || key.endsWith("ip"))
                field = "ip";
            else if (key.contains("hostname") || key.contains("devicename")
                    || key.contains("clientname") || key.endsWith("name")) field = "name";
            else if (key.contains("ssid")) field = "ssid";
            boolean context = key.contains("client") || key.contains("device")
                    || key.contains("host") || key.contains("wlan") || key.contains("lan")
                    || key.contains("dhcp") || key.contains("arp");
            if (field == null || !context) continue;
            String value = jsUnescape(indexed.group(3) != null
                    ? indexed.group(3) : indexed.group(4));
            if (value == null) continue;
            String family = key.replace("macaddress", "").replace("mac", "")
                    .replace("ipv4address", "").replace("ipv4", "")
                    .replace("ipv6address", "").replace("ipv6", "")
                    .replace("ipaddress", "").replace("hostname", "")
                    .replace("devicename", "").replace("clientname", "")
                    .replace("ssid", "").replace("name", "").replace("ip", "");
            String group = family + "#" + indexed.group(2);
            Map<String, String> client = indexedClients.get(group);
            if (client == null) {
                client = new LinkedHashMap<String, String>();
                indexedClients.put(group, client);
            }
            if (!client.containsKey(field)) client.put(field, value);
        }
        for (Map<String, String> client : indexedClients.values()) {
            String mac = client.get("mac"), ip = client.get("ip");
            String name = client.get("name"), ssid = client.get("ssid");
            boolean hasMac = mac != null && MAC.matcher(mac).find();
            boolean hasIp = ip != null && IPV4.matcher(ip).find()
                    && !"192.168.1.1".equals(ip);
            if (!((hasMac && (hasIp || name != null))
                    || (hasIp && (name != null || ssid != null)))) continue;
            clientNo++;
            StringBuilder block = new StringBuilder();
            block.append("WLAN Client Status\nClient-").append(clientNo).append('\n');
            if (ssid != null) block.append("SSID\n").append(ssid).append('\n');
            if (name != null) block.append("Name\n").append(name).append('\n');
            if (ip != null) block.append("IPv4 Address\n").append(ip).append('\n');
            if (mac != null) block.append("MAC Address\n").append(mac).append('\n');
            if (client.get("ipv6") != null)
                block.append("IPv6 Address\n").append(client.get("ipv6")).append('\n');
            String line = block.toString().trim();
            if (!out.lines.contains(line)) out.lines.add(line);
        }
        // Assignments: var actualRate = '3000/24000 kbps'; window.dsl.profile = '17a';
        Matcher assigns = Pattern.compile(
                "(?is)(?:var|let|const|window\\.|[A-Za-z_$][A-Za-z0-9_$]{0,63}\\.)?\\s*"
                        + "([A-Za-z_$][A-Za-z0-9_$]{0,63})\\s*=\\s*"
                        + "(?:'((?:[^'\\\\]|\\\\.)*)'|\"((?:[^\"\\\\]|\\\\.)*)\"|(-?[0-9]+(?:\\.[0-9]+)?))")
                .matcher(html);
        while (assigns.find()) {
            String label = dslLabelForKey(assigns.group(1));
            if (label == null || isSecretName(assigns.group(1))) continue;
            String value = assigns.group(2) != null ? assigns.group(2)
                    : assigns.group(3) != null ? assigns.group(3) : assigns.group(4);
            int before = out.lines.size();
            addEmbeddedLine(out, label, value);
            if (out.lines.size() > before) out.assignments++;
        }
        // Pair arrays: ['Link Status','Up'] or ['actualRate','3000/24000 kbps'].
        Matcher pairs = Pattern.compile(
                "(?is)\\[\\s*(?:'((?:[^'\\\\]|\\\\.)*)'|\"((?:[^\"\\\\]|\\\\.)*)\")\\s*,\\s*"
                        + "(?:'((?:[^'\\\\]|\\\\.)*)'|\"((?:[^\"\\\\]|\\\\.)*)\"|(-?[0-9]+(?:\\.[0-9]+)?))\\s*\\]")
                .matcher(html);
        while (pairs.find()) {
            String key = pairs.group(1) != null ? pairs.group(1) : pairs.group(2);
            String value = pairs.group(3) != null ? pairs.group(3)
                    : pairs.group(4) != null ? pairs.group(4) : pairs.group(5);
            String label = dslLabelForKey(key);
            if (label == null && isKnownDslLabel(key)) label = key.trim();
            if (label == null || isSecretName(key)) continue;
            int before = out.lines.size();
            addEmbeddedLine(out, label, value);
            if (out.lines.size() > before) out.arrays++;
        }
        return out;
    }

    private static Map<String, String> keyValues(String body) {
        Map<String, String> fields = new LinkedHashMap<String, String>();
        Matcher m = Pattern.compile(
                "(?is)(?:^|[,;])\\s*(?:'([A-Za-z0-9_\\- ]+)'|\"([A-Za-z0-9_\\- ]+)\""
                        + "|([A-Za-z_$][A-Za-z0-9_$]{0,63}))\\s*:\\s*"
                        + "(?:'((?:[^'\\\\]|\\\\.)*)'|\"((?:[^\"\\\\]|\\\\.)*)\""
                        + "|(-?[0-9]+(?:\\.[0-9]+)?))").matcher(body);
        while (m.find()) {
            String key = m.group(1) != null ? m.group(1)
                    : m.group(2) != null ? m.group(2) : m.group(3);
            String value = m.group(4) != null ? m.group(4)
                    : m.group(5) != null ? m.group(5) : m.group(6);
            String clean = jsUnescape(value);
            if (key != null && clean != null && !isSecretName(key))
                fields.put(normalizeKey(key), clean);
        }
        return fields;
    }

    private static String firstField(Map<String, String> fields, String... keys) {
        for (String key : keys) {
            String value = fields.get(normalizeKey(key));
            if (value != null) return value;
        }
        return null;
    }

    private static boolean isSecretName(String name) {
        if (name == null) return false;
        String low = name.toLowerCase(Locale.ROOT);
        return low.contains("token") || low.contains("password") || low.contains("passwd")
                || low.contains("passphrase") || low.contains("psk") || low.contains("secret")
                || low.contains("wpa_key") || low.contains("wpakey") || low.contains("wlan_key")
                || low.matches(".*(^|[^a-z])auth([^a-z]|$).*")
                || low.contains("credential") || low.contains("private")
                || low.contains("serial")
                || low.matches(".*(^|[^a-z])pin([^a-z]|$).*");
    }

    private static String attrValue(String tag, String attr) {
        Matcher m = Pattern.compile("(?is)\\b" + attr + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))")
                .matcher(tag);
        if (!m.find()) return null;
        return m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
    }

    /** Put input/embedded values back into the markup so flattening keeps label/value pairing. */
    private static String htmlWithValues(String html) {
        EmbeddedValues embedded = extractEmbedded(html);
        String out = html;
        Matcher inputs = Pattern.compile("(?is)<input\\b[^>]*>").matcher(out);
        StringBuffer sb = new StringBuffer();
        while (inputs.find()) {
            String tag = inputs.group();
            String type = attrValue(tag, "type");
            String replacement = " ";
            if (type == null || !(type.equalsIgnoreCase("password") || type.equalsIgnoreCase("button")
                    || type.equalsIgnoreCase("submit") || type.equalsIgnoreCase("checkbox")
                    || type.equalsIgnoreCase("radio") || type.equalsIgnoreCase("file"))) {
                String value = attrValue(tag, "value");
                String id = attrValue(tag, "id");
                if (isSecretName(id) || isSecretName(attrValue(tag, "name"))) value = null;
                if ((value == null || value.trim().length() == 0) && id != null)
                    value = embedded.byId.get(id);
                if (value != null && value.trim().length() > 0)
                    replacement = "\n" + value.trim() + "\n";
            }
            inputs.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        inputs.appendTail(sb);
        out = sb.toString();
        if (!embedded.byId.isEmpty() || !embedded.byClass.isEmpty()) {
            Matcher cells = Pattern.compile(
                    "(?is)<(td|th|div|span|p)\\b([^>]*)>\\s*</\\1>").matcher(out);
            sb = new StringBuffer();
            while (cells.find()) {
                String attrs = cells.group(2);
                String id = attrValue(attrs, "id");
                String cls = attrValue(attrs, "class");
                String value = id == null ? null : embedded.byId.get(id);
                if (value == null && cls != null) {
                    for (String one : cls.trim().split("\\s+")) {
                        value = embedded.byClass.get(one);
                        if (value != null) break;
                    }
                }
                cells.appendReplacement(sb, Matcher.quoteReplacement(
                        value == null ? cells.group() : "\n" + value + "\n"));
            }
            cells.appendTail(sb);
            out = sb.toString();
        }
        if (!embedded.lines.isEmpty()) {
            StringBuilder extra = new StringBuilder("\n");
            for (String line : embedded.lines) extra.append(line).append('\n');
            out = out + extra.toString();
        }
        return out;
    }

    static String visibleText(String html) {
        if (html == null) return "";
        String text = htmlWithValues(html).replaceAll("(?is)<!--.*?-->", " ")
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

    interface DiscoveryProgress {
        void onPage(String friendlyName, int done, int queued);
    }

    interface CancelFlag {
        boolean cancelled();
    }

    static final class PageTrace {
        int index;
        String page = "unknown";
        String friendly = "unknown";
        String source = "unknown";
        String label = "unknown";
        int depth;
        int score;
        String outcome = "not_started";
        int httpStatus;
        String contentType = "unknown";
        long elapsedMs = -1;
        int bodyBytes = -1;
        boolean loginDocument;
        boolean sessionError;
        int dslLabels;
        int dslFields;
        boolean dslDownPresent;
        int inputValues;
        int inputMapped;
        boolean sessionRetried;
        int scriptValues;
        int embeddedValues;
        int jsAssignments;
        int jsObjects;
        int jsArrays;
        int elementValues;
        String queryKeys = "none";
        String sessionErrorReason = "none";
        int clientBlocks;
        int devicesParsed;
        boolean wifiSsidRead;
        boolean guestKnown;
        int linkCandidates;
        int safeLinks;
        int rejectedLinks;
        int duplicateLinks;
        int queuedLinks;
        String mappedKeys = "none";
        String sessionKeys = "none";
        String missingDsl = "unknown";
        int deviceInputGroups;
        int frameCount;
        String frameSources = "none";
        boolean homeShell;
        String homeShellReason = "none";
        String reason = "unknown";
    }

    static final class Discovery {
        DslSnapshot dsl;
        DeviceSnapshot devices;
        WifiSnapshot wifi;
        final List<String> readPages = new ArrayList<String>();
        final List<String> unreadPages = new ArrayList<String>();
        final List<PageTrace> trace = new ArrayList<PageTrace>();
        boolean sessionDropped;
        boolean cancelled;
        int timedOutPages;
        int visitedSeen;
        int visitedQueued;
        int visitedRejected;
        long startedAtMs;
        long finishedAtMs;
        String stopReason = "unknown";
        String summary = "unknown";
        String message;

        /** Why no device list resulted, from the traces alone (no body/query). */
        String devicesMissingReason() {
            if (devices != null && !devices.devices.isEmpty()) return "none";
            if (trace.isEmpty()) return "discovery_not_started";
            int sessionErrors = 0, read = 0, clientTables = 0, safe = 0, rejected = 0;
            for (PageTrace t : trace) {
                if (t.sessionError) sessionErrors++;
                if ("read".equals(t.outcome)) read++;
                clientTables += t.clientBlocks;
                safe += t.safeLinks; rejected += t.rejectedLinks;
            }
            if (cancelled) return "cancelled_between_pages_before_device_pages";
            if (sessionDropped) return "session_dropped_login_document";
            if (read == 0 && sessionErrors > 0)
                return "all_pages_session_error_http404_routing";
            if (read == 0) return "no_page_readable";
            if (safe == 0 && rejected > 0)
                return "home_links_all_rejected_by_allowlist";
            if (clientTables == 0)
                return "pages_read_but_no_client_table_found";
            return "client_table_present_but_no_device_rows_parsed";
        }

        /** Why SSID/guest state/limits are missing, from traces alone. */
        String wifiMissingReason() {
            if (wifi != null && wifi.ssid != null && wifi.guestEnabled != null
                    && wifi.guestLimitKnown()) return "none";
            if (trace.isEmpty()) return "discovery_not_started";
            if (cancelled) return "cancelled_between_pages_before_wifi_pages";
            if (sessionDropped) return "session_dropped_login_document";
            int sessionErrors = 0, read = 0, safe = 0, rejected = 0;
            boolean wifiPageRead = false;
            for (PageTrace t : trace) {
                if (t.sessionError) sessionErrors++;
                if ("read".equals(t.outcome)) {
                    read++;
                    String n = (t.page + " " + t.friendly).toLowerCase(Locale.ROOT);
                    if (n.contains("wlan") || n.contains("wifi") || n.contains("guest")
                            || n.contains("wireless") || n.contains("ssid")) wifiPageRead = true;
                }
                safe += t.safeLinks; rejected += t.rejectedLinks;
            }
            if (read == 0 && sessionErrors > 0)
                return "all_pages_session_error_http404_routing";
            if (read == 0) return "no_page_readable";
            if (safe == 0 && rejected > 0)
                return "home_links_all_rejected_by_allowlist";
            if (!wifiPageRead) return "pages_read_but_no_wifi_guest_page_reached";
            if (wifi == null) return "wifi_page_read_but_no_explicit_ssid_guest_fields";
            if (wifi.ssid == null) return "wifi_page_read_but_ssid_value_not_explicit";
            if (wifi.guestEnabled == null)
                return "ssid_read_but_guest_state_not_explicit_on_firmware";
            return "guest_state_read_but_no_explicit_guest_limit_fields";
        }

        String traceText() {
            StringBuilder out = new StringBuilder();
            out.append(DiagnosticsExport.TRACE_HEADER).append('\n');
            out.append("startedAtMs=").append(startedAtMs)
                    .append(" finishedAtMs=").append(finishedAtMs)
                    .append(" durationMs=").append(Math.max(0, finishedAtMs - startedAtMs))
                    .append('\n');
            out.append("visitedSeen=").append(visitedSeen)
                    .append(" visitedQueued=").append(visitedQueued)
                    .append(" visitedRejected=").append(visitedRejected)
                    .append(" attempted=").append(trace.size())
                    .append(" read=").append(readPages.size())
                    .append(" unread=").append(unreadPages.size())
                    .append(" timedOut=").append(timedOutPages)
                    .append(" cancelled=").append(cancelled)
                    .append(" sessionDropped=").append(sessionDropped)
                    .append('\n');
            out.append("resultDsl=").append(dsl != null)
                    .append(" resultDslDown=").append(dsl != null && dsl.downKbps != null)
                    .append(" resultDevices=")
                    .append(devices == null ? 0 : devices.devices.size())
                    .append(" resultWifiSsid=").append(wifi != null && wifi.ssid != null)
                    .append(" resultGuestKnown=")
                    .append(wifi != null && wifi.guestEnabled != null)
                    .append(" resultGuestLimitKnown=")
                    .append(wifi != null && wifi.guestLimitKnown())
                    .append('\n');
            out.append("stopReason=").append(stopReason).append('\n');
            out.append("devicesMissingReason=").append(devicesMissingReason()).append('\n');
            out.append("wifiMissingReason=").append(wifiMissingReason()).append('\n');
            out.append("summary=").append(summary).append('\n');
            for (PageTrace p : trace) {
                out.append("page[").append(p.index).append("] name=").append(p.page)
                        .append(" friendly=").append(p.friendly)
                        .append(" source=").append(p.source)
                        .append(" label=").append(p.label)
                        .append(" depth=").append(p.depth)
                        .append(" score=").append(p.score)
                        .append(" outcome=").append(p.outcome)
                        .append(" http=").append(p.httpStatus)
                        .append(" contentType=").append(p.contentType)
                        .append(" elapsedMs=").append(p.elapsedMs)
                        .append(" bodyBytes=").append(p.bodyBytes)
                        .append(" login=").append(p.loginDocument)
                        .append(" sessionError=").append(p.sessionError)
                        .append(" dslLabels=").append(p.dslLabels)
                        .append(" dslFields=").append(p.dslFields)
                        .append(" dslDown=").append(p.dslDownPresent)
                        .append(" inputValues=").append(p.inputValues)
                        .append(" inputMapped=").append(p.inputMapped)
                        .append(" sessionRetried=").append(p.sessionRetried)
                        .append(" scriptValues=").append(p.scriptValues)
                        .append(" embeddedValues=").append(p.embeddedValues)
                        .append(" jsAssignments=").append(p.jsAssignments)
                        .append(" jsObjects=").append(p.jsObjects)
                        .append(" jsArrays=").append(p.jsArrays)
                        .append(" elementValues=").append(p.elementValues)
                        .append(" queryKeys=").append(p.queryKeys)
                        .append(" sessionErrorReason=").append(p.sessionErrorReason)
                        .append(" clientBlocks=").append(p.clientBlocks)
                        .append(" devicesParsed=").append(p.devicesParsed)
                        .append(" wifiSsidRead=").append(p.wifiSsidRead)
                        .append(" guestKnown=").append(p.guestKnown)
                        .append(" linkCandidates=").append(p.linkCandidates)
                        .append(" safeLinks=").append(p.safeLinks)
                        .append(" rejectedLinks=").append(p.rejectedLinks)
                        .append(" duplicateLinks=").append(p.duplicateLinks)
                        .append(" queuedLinks=").append(p.queuedLinks)
                        .append(" mappedKeys=").append(p.mappedKeys)
                        .append(" missingDsl=").append(p.missingDsl)
                        .append(" deviceInputGroups=").append(p.deviceInputGroups)
                        .append(" sessionKeys=").append(p.sessionKeys)
                        .append(" frameCount=").append(p.frameCount)
                        .append(" frameSources=").append(p.frameSources)
                        .append(" homeShell=").append(p.homeShell)
                        .append(" homeShellReason=").append(p.homeShellReason)
                        .append(" reason=").append(p.reason)
                        .append('\n');
            }
            return DiagnosticsExport.redact(out.toString());
        }
    }

    static Discovery discover(PageReader reader, List<String> visited, long nowMs) {
        return discover(reader, visited, nowMs, 15000L, null, null);
    }

    /** A traceable discovery attempt that was blocked before any page could be read. */
    static Discovery notStartedDiscovery(String reason, String message, long nowMs) {
        Discovery result = new Discovery();
        result.startedAtMs = nowMs;
        result.finishedAtMs = System.currentTimeMillis();
        result.stopReason = reason == null ? "not_started" : reason;
        result.summary = "discovery did not start: " + result.stopReason;
        result.message = message;
        return result;
    }

    private static final class QueueEntry {
        final String path;
        final int depth;
        final int score;
        final String source;
        final String label;
        final String body;
        QueueEntry(String path, int depth, int score, String source, String label) {
            this(path, depth, score, source, label, null);
        }
        QueueEntry(String path, int depth, int score, String source, String label,
                   String body) {
            this.path = path;
            this.depth = depth;
            this.score = score;
            this.source = source;
            this.label = label;
            this.body = body;
        }
    }

    private static final class LinkScan {
        final List<QueueEntry> links = new ArrayList<QueueEntry>();
        int candidates;
        int rejected;
        int duplicates;
    }

    /**
     * GET-only discovery over a strict allowlist, prioritised so DSL/client pages come first:
     * pages the user actually visited, then status links (href, frame, GET form, or script
     * literals), to depth three and at most twelve pages, stopping as soon as both DSL and
     * devices are read. Each page has a hard deadline and the whole run can be cancelled, so
     * one slow firmware page cannot hang discovery; a timed-out read is abandoned without
     * touching the signed-in session (discovery reads never write cookies back).
     *
     * <p>Every attempted page leaves a redacted trace entry: basename only, no query/pid, no
     * body, and counts that distinguish a menu/shell page from a content page whose values the
     * parser could not extract.
     */
    /** Only pages that can carry DSL/device data; settings pages waste the session. */
    static boolean settingsDiscoveryPage(String path) {
        if (path == null) return true;
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.contains("sntp") || lower.contains("firewall")
                || lower.contains("system") || lower.contains("admin")
                || lower.contains("password") || lower.contains("upgrade")
                || lower.contains("backup") || lower.contains("restore")
                || lower.contains("_log") || lower.contains("log_")
                || lower.endsWith("log");
    }

    static boolean relevantDiscoveryPage(String path) {
        if (path == null) return false;
        String lower = path.toLowerCase(Locale.ROOT);
        if (settingsDiscoveryPage(path)) return false;
        return lower.contains("dsl") || lower.contains("wan") || lower.contains("wlan")
                || lower.contains("wifi") || lower.contains("wireless")
                || lower.contains("guest") || lower.contains("ssid")
                || lower.contains("dhcp") || lower.contains("client") || lower.contains("lan")
                || lower.contains("status") || lower.contains("internet")
                || lower.contains("network") || lower.contains("device")
                || lower.contains("localnet") || lower.contains("local_net")
                || lower.contains("eth") || lower.contains("arp")
                || lower.contains("terminal") || lower.contains("host")
                || lower.contains("home_") || lower.equals("/");
    }

    static Discovery discover(final PageReader reader, List<String> visited, long nowMs,
                              long pageTimeoutMs, DiscoveryProgress progress,
                              CancelFlag cancel) {
        return discover(reader, visited, nowMs, pageTimeoutMs, progress, cancel,
                null, null);
    }

    static Discovery discover(final PageReader reader, List<String> visited, long nowMs,
                              long pageTimeoutMs, DiscoveryProgress progress,
                              CancelFlag cancel, String liveDomHtml,
                              String liveDomPath) {
        return discover(reader, visited, nowMs, pageTimeoutMs, progress, cancel,
                liveDomHtml, liveDomPath, 45000L);
    }

    static Discovery discover(final PageReader reader, List<String> visited, long nowMs,
                              long pageTimeoutMs, DiscoveryProgress progress,
                              CancelFlag cancel, String liveDomHtml,
                              String liveDomPath, long overallTimeoutMs) {
        Discovery result = new Discovery();
        result.startedAtMs = nowMs;
        if (reader == null) {
            result.stopReason = "not_connected";
            result.summary = "discovery did not start because there is no signed-in router session";
            result.message = "لسه ما اتصلتش بالراوتر. افتح صفحة الراوتر وسجّل الدخول الأول، "
                    + "وبعدين شغّل الاكتشاف. تقدر تصدّر التشخيص من صفحة التشخيص.";
            result.finishedAtMs = System.currentTimeMillis();
            return result;
        }
        List<QueueEntry> queue = new ArrayList<QueueEntry>();
        Set<String> queued = new LinkedHashSet<String>();
        // Home first: it refreshes ZTE SID/_sessionTOKEN rotation and carries the
        // DSL input values; visited pages replayed before it answered session_error.
        if (liveDomHtml != null && liveDomHtml.length() > 0) {
            String domPath = liveDomPath == null || liveDomPath.length() == 0
                    ? "/current-router-page" : liveDomPath;
            queue.add(new QueueEntry(domPath, 0, 2000, "live-dom",
                    "current router page", liveDomHtml));
            queued.add(domPath);
        }
        enqueue(queue, queued, "/", 0, 1000, "home", "router home");
        // Self-discovery seeds proven on this firmware family: safe GET status pages,
        // ALWAYS queued (visited pages must never displace them, or data stays
        // incomplete until the user visits every page by hand) and prioritised
        // above visited/linked pages so the 12-page cap cannot starve them.
        boolean luaSeen = false, gchSeen = false;
        if (visited != null) for (String v : visited) {
            if (v == null) continue;
            if (v.contains(".lua")) luaSeen = true;
            if (v.contains(".gch")) gchSeen = true;
        }
        // One firmware family per run: lua seeds and gch fallbacks together
        // burn the 12-page cap before linked content pages are reached.
        boolean gchFamily = gchSeen && !luaSeen;
        if (!gchFamily) {
            String[] seeds = {"/internet_dsl_interface_lua.lua", "/wlanStatus_lua.lua",
                    "/Localnet_WLAN_AccessDev_lua.lua", "/home_wlanDevice_lua.lua",
                    "/home_lanDevice_lua.lua"};
            // Seeds are guesses (bare .lua paths answered 404 session_error on
            // his phone); the home page's own links outrank them below.
            for (int i = 0; i < seeds.length; i++)
                enqueue(queue, queued, seeds[i], 1, 400 - i, "seed", "status page");
        }
        if (visited != null) {
            result.visitedSeen = visited.size();
            List<QueueEntry> visitedEntries = new ArrayList<QueueEntry>();
            Set<String> visitedSeen = new LinkedHashSet<String>();
            for (String path : visited) {
                String safe = safeVisitedPath(path);
                if (safe != null && !settingsDiscoveryPage(safe) && visitedSeen.add(safe)) {
                    visitedEntries.add(new QueueEntry(safe, 1,
                            100 + statusScore(safe, ""), "visited", "visited page"));
                } else {
                    result.visitedRejected++;
                }
            }
            Collections.sort(visitedEntries, new Comparator<QueueEntry>() {
                public int compare(QueueEntry a, QueueEntry b) { return b.score - a.score; }
            });
            // Cap visited pages so home/fallback/discovered content can never be starved.
            for (QueueEntry entry : visitedEntries) {
                if (result.visitedQueued >= 5) {
                    result.visitedRejected++;
                    continue;
                }
                if (enqueue(queue, queued, entry.path, entry.depth, entry.score,
                        entry.source, entry.label)) result.visitedQueued++;
                else result.visitedRejected++;
            }
        }
        if (gchFamily) {
            enqueue(queue, queued, "/getpage.gch?pid=1002&nextpage=status_wan_t.gch", 1, 5,
                    "fallback", "documented fallback");
            enqueue(queue, queued, "/getpage.gch?pid=1002&nextpage=net_dhcp_t.gch", 1, 4,
                    "fallback", "documented fallback");
            enqueue(queue, queued, "/getpage.gch?pid=1002&nextpage=net_wlan_statistics_t.gch", 1, 3,
                    "fallback", "documented fallback");
        }
        Map<String, LanDevice> devices = new LinkedHashMap<String, LanDevice>();
        DslSnapshot bestDsl = null;
        WifiSnapshot bestWifi = null;
        long overallDeadline = System.currentTimeMillis()
                + Math.max(1L, overallTimeoutMs);
        java.util.concurrent.ExecutorService exec =
                java.util.concurrent.Executors.newCachedThreadPool(
                        new java.util.concurrent.ThreadFactory() {
                            public Thread newThread(Runnable r) {
                                Thread t = new Thread(r, "discovery-read");
                                t.setDaemon(true);
                                return t;
                            }
                        });
        int done = 0;
        boolean homeRetried = false;
        try {
            while (!queue.isEmpty() && done < 18) {
                if (System.currentTimeMillis() >= overallDeadline) {
                    result.stopReason = "overall_deadline";
                    break;
                }
                if (cancel != null && cancel.cancelled()) {
                    result.cancelled = true;
                    result.stopReason = "cancelled_between_pages";
                    break;
                }
                Collections.sort(queue, new Comparator<QueueEntry>() {
                    public int compare(QueueEntry a, QueueEntry b) { return b.score - a.score; }
                });
                QueueEntry entry = queue.remove(0);
                final String path = entry.path;
                PageTrace trace = new PageTrace();
                trace.index = done + 1;
                trace.page = tracePageName(path);
                trace.friendly = friendlyPageName(path);
                trace.source = entry.source;
                trace.label = safeTraceLabel(entry.label);
                trace.depth = entry.depth;
                trace.score = entry.score;
                trace.queryKeys = preservedQueryKeys(path);
                result.trace.add(trace);
                if (progress != null) progress.onPage(trace.friendly, done, queue.size() + 1);
                LegacyTlsProxy.Page page = entry.body == null ? null
                        : new LegacyTlsProxy.Page(200, entry.body, null, true);
                long pageStarted = System.currentTimeMillis();
                final java.util.concurrent.atomic.AtomicBoolean readStarted =
                        new java.util.concurrent.atomic.AtomicBoolean();
                java.util.concurrent.Future<LegacyTlsProxy.Page> future = page != null ? null :
                        exec.submit(new java.util.concurrent.Callable<LegacyTlsProxy.Page>() {
                            public LegacyTlsProxy.Page call() {
                                readStarted.set(true);
                                return reader.read(path);
                            }
                        });
                try {
                    if (page == null) page = future.get(Math.max(1L,
                            Math.min(pageTimeoutMs,
                                    overallDeadline - System.currentTimeMillis())),
                            java.util.concurrent.TimeUnit.MILLISECONDS);
                    trace.elapsedMs = System.currentTimeMillis() - pageStarted;
                } catch (java.util.concurrent.TimeoutException e) {
                    if (future != null) future.cancel(true);
                    trace.elapsedMs = System.currentTimeMillis() - pageStarted;
                    trace.outcome = readStarted.get() ? "timeout" : "timeout_waiting";
                    trace.reason = readStarted.get()
                            ? "page exceeded the per-page deadline and was skipped"
                            : "page never started before the deadline (an earlier read was stuck)";
                    result.timedOutPages++;
                    result.unreadPages.add(shortName(path));
                    done++;
                    continue;
                } catch (Exception e) {
                    trace.elapsedMs = System.currentTimeMillis() - pageStarted;
                    trace.outcome = "reader_error";
                    trace.reason = "reader failed with " + e.getClass().getSimpleName();
                    result.unreadPages.add(shortName(path));
                    done++;
                    continue;
                }
                done++;
                if (page != null) {
                    trace.httpStatus = page.status;
                    trace.contentType = page.contentType == null ? "unknown" : page.contentType;
                    trace.bodyBytes = page.body == null ? -1 : page.body.length();
                    trace.loginDocument = page.body != null && isLoginDocument(page.body);
                    trace.sessionError = page.body != null && hasSessionError(page.body);
                    trace.sessionRetried = page.sessionRetried;
                    trace.sessionKeys = page.sessionKeys == null ? "none" : page.sessionKeys;
                }
                if (page == null || !page.ok() || page.body == null || trace.sessionError) {
                    trace.outcome = page == null ? "no_response"
                            : trace.sessionError ? "session_error" : "unreadable";
                    trace.reason = unreadableReason(page, trace);
                    result.unreadPages.add(shortName(path));
                    continue;
                }
                if (trace.loginDocument) {
                    trace.outcome = "login_document";
                    trace.reason = "router returned the confirmed login document; session dropped";
                    result.sessionDropped = true;
                    result.stopReason = "session_dropped";
                    result.unreadPages.add(shortName(path));
                    break;
                }
                trace.outcome = "read";
                result.readPages.add(shortName(path));
                inspectPage(page.body, trace);
                DslSnapshot parsed = parseDslHtml(page.body, nowMs, Source.ROUTER_PAGE);
                trace.dslFields = parsed.fieldCount();
                trace.dslDownPresent = parsed.downKbps != null;
                trace.missingDsl = missingDslFields(parsed);
                if (parsed.hasAny() && (bestDsl == null
                        || dslScore(parsed) > dslScore(bestDsl))) bestDsl = parsed;
                List<LanDevice> parsedDevices = parseDevicesHtml(page.body);
                trace.devicesParsed = parsedDevices.size();
                for (LanDevice device : parsedDevices) {
                    LanDevice prior = devices.get(device.key());
                    devices.put(device.key(), prior == null ? device
                            : mergeDevice(prior, device));
                }
                WifiSnapshot parsedWifi = parseWifiHtml(page.body, nowMs,
                        Source.ROUTER_PAGE);
                if (parsedWifi != null) {
                    trace.wifiSsidRead = parsedWifi.ssid != null;
                    trace.guestKnown = parsedWifi.guestEnabled != null;
                    bestWifi = mergeWifi(bestWifi, parsedWifi);
                }
                trace.reason = pageReason(trace);
                boolean homeLike = "/".equals(path) || "live-dom".equals(entry.source);
                trace.homeShell = homeLike && trace.dslLabels == 0
                        && parsed.downKbps == null && parsedDevices.isEmpty()
                        && trace.inputValues <= 2;
                if (trace.homeShell) {
                    trace.homeShellReason = trace.frameCount > 0
                            ? "shell_with_frames_no_dsl_labels_or_values"
                            : "shell_without_frames_no_dsl_labels_or_values";
                    trace.reason += "; home shell incomplete (" + trace.homeShellReason + ")";
                }
                if (bestDsl != null && !devices.isEmpty() && bestWifi != null
                        && bestWifi.ssid != null && bestWifi.guestEnabled != null) {
                    result.stopReason = "complete";
                    break;
                }
                if (entry.depth < 3) {
                    LinkScan scan = linkedStatusPages(page.body);
                    if (!scan.links.isEmpty()) {
                        // Real menu routing beats guessed bare .lua seeds (404 on
                        // his phone); seeds must not eat the page cap.
                        for (int qi = queue.size() - 1; qi >= 0; qi--)
                            if ("seed".equals(queue.get(qi).source)) {
                                queued.remove(queue.get(qi).path);
                                queue.remove(qi);
                            }
                    }
                    trace.linkCandidates = scan.candidates;
                    trace.safeLinks = scan.links.size();
                    trace.rejectedLinks = scan.rejected;
                    trace.duplicateLinks = scan.duplicates;
                    for (QueueEntry linked : scan.links) {
                        // Menu junk must not burn the cap: non-frame links must be
                        // relevant status pages; firmware frames stay exempt.
                        if (!"frame".equals(linked.source)
                                && !relevantDiscoveryPage(linked.path)
                                && !relevantDiscoveryPage("/" + linked.label)) {
                            trace.rejectedLinks++;
                            continue;
                        }
                        if (queue.size() + done >= 18) {
                            int worst = -1;
                            for (int qi = 0; qi < queue.size(); qi++)
                                if (worst < 0 || queue.get(qi).score < queue.get(worst).score)
                                    worst = qi;
                            if (worst >= 0 && 650 + linked.score > queue.get(worst).score) {
                                queued.remove(queue.get(worst).path);
                                queue.remove(worst);
                            } else continue;
                        }
                        // The router's own menu links are authoritative routing
                        // (getpage/pid/nextpage); guessed seeds and visited
                        // replays must not consume the cap before them. His
                        // export: 79 home links, 1 accepted, cap eaten by seeds.
                        int linkedScore = 650 + linked.score
                                + (trace.homeShell && "frame".equals(linked.source) ? 500 : 0);
                        if (enqueue(queue, queued, linked.path, entry.depth + 1, linkedScore,
                                linked.source, linked.label)) trace.queuedLinks++;
                        else trace.duplicateLinks++;
                    }
                    // Shell home with no usable frame/link: re-read home once; the
                    // firmware sometimes serves a frame shell first, full page next.
                    if (trace.homeShell && trace.queuedLinks == 0 && !homeRetried
                            && trace.bodyBytes > 20000 && "/".equals(path)) {
                        homeRetried = true;
                        queued.remove("/");
                        if (enqueue(queue, queued, "/", 0, 900, "home-retry",
                                "router home")) trace.reason += "; home re-read queued once";
                    }
                } else {
                    trace.reason += "; depth limit reached, links not followed";
                }
            }
            if (result.stopReason.equals("unknown")) {
                result.stopReason = done >= 18 && !queue.isEmpty()
                        ? "page_cap_reached" : "queue_exhausted";
            }
        } finally {
            exec.shutdownNow();
        }
        result.finishedAtMs = System.currentTimeMillis();
        if (result.sessionDropped) {
            result.dsl = null;
            result.devices = null;
            result.wifi = null;
            result.summary = discoverySummary(result, bestDsl, devices.size());
            result.message = "جلسة الراوتر مش مسجّلة أو انتهت أثناء القراءة، فما اتحفظش أي "
                    + "بيانات جزئية. افتح صفحة الراوتر وسجّل الدخول، وبعدين جرّب الاكتشاف تاني. "
                    + "سجل آخر اكتشاف محفوظ وتقدر تصدّره من صفحة التشخيص.";
            return result;
        }
        // Stamp at finish, not start: the reading is as old as when the router
        // answered, and the freshness label must not age it by the run length.
        long readAt = result.finishedAtMs > 0 ? result.finishedAtMs : nowMs;
        result.dsl = bestDsl == null ? null : copyDslAt(bestDsl, readAt);
        result.wifi = bestWifi == null ? null : new WifiSnapshot(readAt,
                bestWifi.source, bestWifi.ssid, bestWifi.guestSsid,
                bestWifi.guestEnabled, bestWifi.guestSpeedLimit,
                bestWifi.guestDataLimit, bestWifi.guestTimeLimit);
        if (!devices.isEmpty())
            result.devices = new DeviceSnapshot(readAt, Source.ROUTER_PAGE,
                    new ArrayList<LanDevice>(devices.values()));
        result.summary = discoverySummary(result, bestDsl, devices.size());
        String slow = result.timedOutPages > 0
                ? " وفي " + result.timedOutPages + " صفحة عدّت مهلتها واتخطّت." : "";
        String counts = " جرّب " + result.trace.size() + " صفحة واتقرأ منها "
                + result.readPages.size() + ".";
        if (result.cancelled) {
            result.message = "اتلغى الاكتشاف بين الصفحات قبل ما يكمل قائمة الأجهزة "
                    + "والواي فاي والزائر؛ اللي اتقرأ قبل الإلغاء بس هو اللي اتحفظ، "
                    + "والاكتشاف الذاتي هيستأنف فورًا عند الرجوع للمقدمة."
                    + counts + slow + " تقدر تصدّر التشخيص من صفحة التشخيص.";
        } else if (result.dsl != null && result.devices != null) {
            result.message = "اتقرأت بيانات الخط والأجهزة"
                    + (result.wifi != null && result.wifi.ssid != null
                            ? " واسم شبكة الواي فاي" : "")
                    + " الحقيقية من الراوتر قراءة فقط، ذاتيًا من غير زيارة صفحات يدويًا."
                    + counts + slow;
        } else if (result.dsl != null) {
            result.message = "اتقرأت بيانات الخط الحقيقية، لكن قائمة الأجهزة لسه غير متاحة "
                    + "من صفحات الراوتر الآمنة." + counts + slow
                    + " الاكتشاف الذاتي هيعيد المحاولة تلقائيًا كل دقيقة طول ما التطبيق "
                    + "في المقدمة. صدّر التشخيص من صفحة التشخيص لو عايز نعرف الصفحات "
                    + "اللي اتجربت.";
        } else if (result.devices != null) {
            result.message = "اتقرأت قائمة الأجهزة الحقيقية، لكن بيانات الخط لسه غير متاحة "
                    + "من صفحات الراوتر." + counts + slow
                    + " صدّر التشخيص من صفحة التشخيص لو عايز نعرف الصفحات اللي اتجربت.";
        } else {
            result.message = "ما طلعتش قراءة من الاكتشاف." + counts + " "
                    + arabicFailureReason(result) + slow
                    + " دوس «تصدير التشخيص» في صفحة التشخيص وابعت الملف، "
                    + "وفيه كل صفحة اتجربت وسبب رفضها من غير بيانات حساسة.";
        }
        return result;
    }

    private static DslSnapshot copyDslAt(DslSnapshot d, long atMs) {
        return new DslSnapshot(atMs, d.source, d.downKbps, d.upKbps,
                d.attainableDownKbps, d.attainableUpKbps, d.snrDownDb, d.snrUpDb,
                d.attenuationDownDb, d.attenuationUpDb, d.outputPowerDownDbm,
                d.outputPowerUpDbm, d.crc, d.fec, d.hec, d.uptimeSec,
                d.resyncCount, d.crcDown, d.crcUp, d.fecDown, d.fecUp,
                d.interleaveDepthDown, d.interleaveDepthUp,
                d.interleaveDelayDownMs, d.interleaveDelayUpMs, d.inpDown,
                d.inpUp, d.linkStatus, d.modulationType, d.dataPath, d.profile,
                d.showtime, d.linkEncap);
    }

    private static LanDevice mergeDevice(LanDevice a, LanDevice b) {
        return new LanDevice(first(a.hostname, b.hostname), first(a.ip, b.ip),
                first(a.mac, b.mac), first(a.ssid, b.ssid),
                first(a.connectionType, b.connectionType),
                a.ipv6Present || b.ipv6Present);
    }

    private static WifiSnapshot mergeWifi(WifiSnapshot a, WifiSnapshot b) {
        if (a == null) return b;
        return new WifiSnapshot(b.atMs, b.source, first(a.ssid, b.ssid),
                first(a.guestSsid, b.guestSsid),
                a.guestEnabled != null ? a.guestEnabled : b.guestEnabled,
                first(a.guestSpeedLimit, b.guestSpeedLimit),
                first(a.guestDataLimit, b.guestDataLimit),
                first(a.guestTimeLimit, b.guestTimeLimit));
    }

    private static int dslScore(DslSnapshot dsl) {
        return (dsl.downKbps != null ? 1000 : 0) + (dsl.upKbps != null ? 100 : 0)
                + dsl.fieldCount();
    }

    private static String unreadableReason(LegacyTlsProxy.Page page, PageTrace trace) {
        if (page == null) return "reader returned no page";
        if (trace.sessionError) {
            trace.sessionErrorReason = page.status == 404
                    ? "http404_not_found_session_error_document_queryKeys_" + trace.queryKeys
                    : "http" + page.status + "_session_error_document_queryKeys_"
                            + trace.queryKeys;
            return page.status == 404
                    ? "router returned HTTP 404 with a session-error document; path/query "
                            + "routing failed, not proof the session dropped (preserved query "
                            + "keys: " + trace.queryKeys + ")"
                    : "router returned a session error document (HTTP " + page.status
                            + ", preserved query keys: " + trace.queryKeys + ")";
        }
        if (page.status != 0 && page.status != 200) return "HTTP " + page.status;
        if (page.body == null || page.body.length() == 0) return "empty response body";
        String why = page.why == null ? "" : page.why.toLowerCase(Locale.ROOT);
        if (why.contains("not html")) return "response was not HTML";
        if (why.contains("empty")) return "empty response body";
        if (page.status == 0) return "network/TLS read failed before an HTTP response";
        return "page was not accepted as readable HTML";
    }

    private static void inspectPage(String html, PageTrace trace) {
        String text = visibleText(html).toLowerCase(Locale.ROOT);
        String[] labels = {"link status", "modulation type", "actual rate(up/down)",
                "actual rate (up/down)", "attainable rate(up/down)",
                "attainable rate (up/down)", "noise margin(up/down)", "noise margin (up/down)",
                "line attenuation(up/down)", "line attenuation (up/down)",
                "output power(up/down)", "output power (up/down)", "data path",
                "interleave depth(up/down)", "interleave depth (up/down)",
                "interleave delay(up/down)", "interleave delay (up/down)",
                "inp(up/down)", "inp (up/down)", "profile", "showtime start", "linkencap",
                "crc errors(up/down)", "crc errors (up/down)", "fec errors(up/down)",
                "fec errors (up/down)", "dsl link information"};
        Set<String> found = new LinkedHashSet<String>();
        for (String label : labels) if (text.contains(label)) found.add(label);
        // Up/Down spelling variants are one firmware label, not two.
        trace.dslLabels = found.size();
        EmbeddedValues embedded = extractEmbedded(html);
        trace.scriptValues = embedded.byId.size() + embedded.byClass.size();
        trace.embeddedValues = embedded.total();
        trace.jsAssignments = embedded.assignments;
        trace.jsObjects = embedded.objects;
        trace.jsArrays = embedded.arrays;
        trace.elementValues = embedded.elements;
        trace.inputMapped = embedded.inputMapped;
        trace.mappedKeys = embedded.mappedKeys.isEmpty() ? "none"
                : joinKeys(embedded.mappedKeys);
        trace.deviceInputGroups = embedded.deviceInputGroups;
        Matcher inputs = Pattern.compile("(?is)<input\\b[^>]*>").matcher(html);
        while (inputs.find()) {
            String tag = inputs.group();
            String type = attrValue(tag, "type");
            if (type != null && (type.equalsIgnoreCase("password") || type.equalsIgnoreCase("button")
                    || type.equalsIgnoreCase("submit") || type.equalsIgnoreCase("checkbox")
                    || type.equalsIgnoreCase("radio") || type.equalsIgnoreCase("file"))) continue;
            if (isSecretName(attrValue(tag, "id")) || isSecretName(attrValue(tag, "name")))
                continue;
            String value = attrValue(tag, "value");
            if (value != null && value.trim().length() > 0) trace.inputValues++;
        }
        java.util.LinkedHashSet<String> frameSrcs = new java.util.LinkedHashSet<String>();
        Matcher frameTags = Pattern.compile("(?is)<(?:frame|iframe)\\b[^>]*>").matcher(html);
        while (frameTags.find()) {
            trace.frameCount++;
            String src = attrValue(frameTags.group(), "src");
            if (src != null && src.trim().length() > 0)
                frameSrcs.add(tracePageName(src.trim()));
        }
        Matcher frameMarkers = Pattern.compile(
                "<!--modemlogin-frame:([A-Za-z0-9_.-]{1,80})-->").matcher(html);
        while (frameMarkers.find()) {
            trace.frameCount++;
            frameSrcs.add(frameMarkers.group(1));
        }
        if (!frameSrcs.isEmpty()) trace.frameSources = joinKeys(frameSrcs);
        Matcher clients = Pattern.compile("(?im)^\\s*client[- ]?[0-9]+\\s*$")
                .matcher(visibleText(html));
        while (clients.find()) trace.clientBlocks++;
    }

    private static String pageReason(PageTrace trace) {
        if (trace.dslFields > 0 && trace.devicesParsed > 0)
            return "DSL fields and devices parsed";
        if (trace.dslFields > 0)
            return trace.dslDownPresent ? "DSL fields parsed; no devices on this page"
                    : "partial DSL identity parsed but downstream rate missing/rejected";
        if (trace.devicesParsed > 0) return "devices parsed; no DSL fields on this page";
        if (trace.dslLabels > 0)
            return "DSL labels present but no usable values extracted (inputValues="
                    + trace.inputValues + ", inputMapped=" + trace.inputMapped
                    + ", scriptValues=" + trace.scriptValues
                    + ", embeddedValues=" + trace.embeddedValues + ")";
        if (trace.clientBlocks > 0)
            return "client blocks present but no usable device identity extracted";
        return "readable page with no known DSL labels or client blocks (menu/shell/fallback page)";
    }

    static String joinKeys(java.util.Collection<String> keys) {
        StringBuilder out = new StringBuilder();
        for (String k : keys) {
            if (out.length() > 0) out.append(',');
            out.append(k);
            if (out.length() > 400) break;
        }
        return out.toString();
    }

    static String missingDslFields(DslSnapshot d) {
        if (d == null) return "all";
        List<String> missing = new ArrayList<String>();
        if (d.downKbps == null) missing.add("down");
        if (d.upKbps == null) missing.add("up");
        if (d.attainableDownKbps == null) missing.add("downAttainable");
        if (d.attainableUpKbps == null) missing.add("upAttainable");
        if (d.snrDownDb == null) missing.add("downNoise");
        if (d.snrUpDb == null) missing.add("upNoise");
        if (d.attenuationDownDb == null) missing.add("downAttenuation");
        if (d.attenuationUpDb == null) missing.add("upAttenuation");
        if (d.modulationType == null) missing.add("modulation");
        if (d.profile == null) missing.add("profile");
        if (d.showtime == null) missing.add("showtime");
        if (d.crcDown == null) missing.add("crcDown");
        if (d.fecDown == null) missing.add("fecDown");
        return missing.isEmpty() ? "none" : joinKeys(missing);
    }

    private static String discoverySummary(Discovery result, DslSnapshot bestDsl, int deviceCount) {
        int read = 0, timeouts = 0, http = 0, network = 0, session = 0;
        int labelPages = 0, maxLabels = 0, maxFields = 0, blocks = 0, safeLinks = 0;
        int inputValues = 0, inputMapped = 0, sessionRetries = 0;
        int scriptValues = 0, embeddedValues = 0;
        int jsAssignments = 0, jsObjects = 0, jsArrays = 0, elementValues = 0;
        int deviceInputGroups = 0;
        Set<String> mappedKeySet = new LinkedHashSet<String>();
        for (PageTrace p : result.trace) {
            if ("read".equals(p.outcome)) read++;
            if ("timeout".equals(p.outcome)) timeouts++;
            if (p.httpStatus != 0 && p.httpStatus != 200) http++;
            if ("no_response".equals(p.outcome) || "reader_error".equals(p.outcome)
                    || (p.httpStatus == 0 && "unreadable".equals(p.outcome))) network++;
            if (p.loginDocument || (p.sessionError && p.httpStatus != 404)) session++;
            if (p.dslLabels > 0) labelPages++;
            maxLabels = Math.max(maxLabels, p.dslLabels);
            maxFields = Math.max(maxFields, p.dslFields);
            blocks += p.clientBlocks;
            safeLinks += p.safeLinks;
            inputValues += p.inputValues;
            inputMapped += p.inputMapped;
            if (p.sessionRetried) sessionRetries++;
            scriptValues += p.scriptValues;
            embeddedValues += p.embeddedValues;
            jsAssignments += p.jsAssignments;
            jsObjects += p.jsObjects;
            jsArrays += p.jsArrays;
            elementValues += p.elementValues;
            deviceInputGroups += p.deviceInputGroups;
            if (!"none".equals(p.mappedKeys))
                for (String k : p.mappedKeys.split(",")) mappedKeySet.add(k);
        }
        String mappedKeys = mappedKeySet.isEmpty() ? "none" : joinKeys(mappedKeySet);
        String missingDsl = bestDsl == null ? "all" : missingDslFields(bestDsl);
        String base = "attempted=" + result.trace.size() + " read=" + read
                + " timeouts=" + timeouts + " httpFailures=" + http
                + " networkFailures=" + network + " sessionFailures=" + session
                + " dslLabelPages=" + labelPages + " maxDslLabels=" + maxLabels
                + " maxDslFields=" + maxFields + " clientBlocks=" + blocks
                + " safeLinksFound=" + safeLinks + " inputValues=" + inputValues
                + " inputMapped=" + inputMapped + " sessionRetries=" + sessionRetries
                + " scriptValues=" + scriptValues + " embeddedValues=" + embeddedValues
                + " jsAssignments=" + jsAssignments + " jsObjects=" + jsObjects
                + " jsArrays=" + jsArrays + " elementValues=" + elementValues + "; ";
        if (result.sessionDropped) return base + "session dropped, partial data discarded";
        if (result.cancelled) return base + "cancelled before the queue finished";
        if (bestDsl != null && bestDsl.downKbps != null && deviceCount > 0)
            return base + "DSL and devices read";
        if (bestDsl != null && deviceCount == 0)
            return base + "DSL read but no usable device list found";
        if (bestDsl == null && deviceCount > 0)
            return base + "devices read but no usable DSL fields found";
        if (result.trace.isEmpty()) return base + "no page was attempted";
        if (read == 0 && timeouts == result.trace.size())
            return base + "every attempted page timed out";
        if (read == 0)
            return base + "no attempted page returned readable HTML";
        if (labelPages == 0 && blocks == 0)
            return base + "readable pages were menu/shell/fallback pages: no DSL labels or "
                    + "client blocks, so content pages were not reached or not exposed as safe links";
        if (labelPages > 0 && maxFields == 0)
            return base + "DSL labels were reached but their values were empty or in a form "
                    + "the parser did not extract";
        if (blocks > 0 && deviceCount == 0)
            return base + "client blocks were reached but no usable device identity was extracted";
        return base + "pages were read but neither a complete DSL reading nor devices resulted";
    }

    private static String arabicFailureReason(Discovery result) {
        String summary = result.summary == null ? "" : result.summary;
        if (summary.contains("every attempted page timed out"))
            return "كل الصفحات اللي اتجربت عدّت مهلتها.";
        if (summary.contains("no attempted page returned readable HTML"))
            return "ولا صفحة رجعت HTML قابل للقراءة؛ التفاصيل في ملف التشخيص.";
        if (summary.contains("menu/shell/fallback"))
            return "الصفحات اللي اتقرأت كانت قوائم أو صفحات بديلة، ومفيهاش تسميات DSL "
                    + "ولا كتل أجهزة، يعني صفحات المحتوى ما اتوصلتش كروابط آمنة.";
        if (summary.contains("DSL labels were reached"))
            return "وصلنا لتسميات DSL لكن قيمها فاضية أو بصيغة لسه مش بتتستخرج.";
        if (summary.contains("client blocks were reached"))
            return "وصلنا لكتل أجهزة لكن من غير هوية جهاز قابلة للاستخدام.";
        return "السبب المحدد لكل صفحة محفوظ في سجل آخر اكتشاف.";
    }

    private static String tracePageName(String path) {
        if (path == null || "/".equals(path)) return "/";
        String name = shortName(path);
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        int query = name.indexOf('?');
        if (query >= 0) name = name.substring(0, query);
        return name.matches("[A-Za-z0-9_.-]{1,80}") ? name : "[page name omitted]";
    }

    private static String safeTraceLabel(String label) {
        if (label == null || label.trim().length() == 0) return "unknown";
        String clean = label.trim().replaceAll("\\s+", " ");
        String low = clean.toLowerCase(Locale.ROOT);
        String[] safe = {"internet", "local network", "dsl", "wlan", "lan", "wan", "dhcp",
                "status", "client", "clients", "home", "visited page", "router home",
                "documented fallback", "frame", "form", "script link", "link",
                "الإنترنت", "الشبكة المحلية", "الخط", "الأجهزة", "الحالة", "الرئيسية"};
        for (String word : safe) {
            if (low.equals(word)) return clean;
        }
        // Menu labels made only of known navigation words are useful; anything else could be a
        // device/SSID/account name and is omitted rather than guessed safe.
        String[] words = low.split("[^a-z0-9]+");
        boolean allSafe = words.length > 0;
        for (String word : words) {
            if (word.length() == 0) continue;
            boolean ok = false;
            for (String safeWord : safe) if (word.equals(safeWord)) ok = true;
            if (!ok) allSafe = false;
        }
        return allSafe && clean.length() <= 48 ? clean : "[label omitted]";
    }

    private static String friendlyPageName(String path) {
        String low = path.toLowerCase(Locale.ROOT);
        if (low.contains("dsl")) return "صفحة الخط DSL";
        if (low.contains("client")) return "صفحة الأجهزة المتصلة";
        if (low.contains("wlan")) return "صفحة الواي فاي";
        if (low.contains("local") || low.contains("lan")) return "صفحة الشبكة المحلية";
        if (low.contains("internet") || low.contains("wan")) return "صفحة الإنترنت";
        if ("/".equals(path)) return "الصفحة الرئيسية للراوتر";
        return "صفحة حالة الراوتر";
    }

    private static boolean enqueue(List<QueueEntry> queue, Set<String> queued, String path,
                                   int depth, int score, String source, String label) {
        if (path == null || !queued.add(path)) return false;
        queue.add(new QueueEntry(path, depth, score, source, label));
        return true;
    }

    private static boolean hasSessionError(String body) {
        return body != null && Pattern.compile("(?is)<IF_ERRORSTR>\\s*[^<]+</IF_ERRORSTR>")
                .matcher(body).find();
    }

    private static LinkScan linkedStatusPages(String html) {
        LinkScan scan = new LinkScan();
        Set<String> seen = new LinkedHashSet<String>();
        Matcher anchors = Pattern.compile(
                "(?is)<a\\b([^>]*)>(.*?)</a>").matcher(html);
        while (anchors.find()) {
            String attrs = anchors.group(1);
            String href = attrValue(attrs, "href");
            if (href == null) continue;
            scan.candidates++;
            String label = visibleText(anchors.group(2)).trim();
            if (label.length() == 0) label = attrValue(attrs, "title");
            if (label == null || label.length() == 0) label = attrValue(attrs, "aria-label");
            addLink(scan, seen, href, label == null ? "link" : label, "href");
        }
        Matcher frames = Pattern.compile("(?is)<(?:frame|iframe)\\b[^>]*>").matcher(html);
        while (frames.find()) {
            String src = attrValue(frames.group(), "src");
            if (src == null) continue;
            scan.candidates++;
            String label = attrValue(frames.group(), "title");
            if (label == null) label = attrValue(frames.group(), "name");
            addLink(scan, seen, src, label == null ? "frame" : label, "frame");
        }
        Matcher forms = Pattern.compile("(?is)<form\\b[^>]*>").matcher(html);
        while (forms.find()) {
            String tag = forms.group();
            String method = attrValue(tag, "method");
            if (method != null && !method.equalsIgnoreCase("get")) continue;
            String action = attrValue(tag, "action");
            if (action == null) continue;
            scan.candidates++;
            addLink(scan, seen, action, "form", "form");
        }
        Matcher meta = Pattern.compile("(?is)<meta\\b[^>]*>").matcher(html);
        while (meta.find()) {
            String tag = meta.group();
            String equiv = attrValue(tag, "http-equiv");
            String content = attrValue(tag, "content");
            if (equiv == null || !equiv.equalsIgnoreCase("refresh") || content == null) continue;
            Matcher url = Pattern.compile("(?is)url\\s*=\\s*([^;]+)$").matcher(content.trim());
            if (!url.find()) continue;
            scan.candidates++;
            addLink(scan, seen, url.group(1).trim().replaceAll("^['\"]|['\"]$", ""),
                    "status", "meta-refresh");
        }
        Matcher onclick = Pattern.compile(
                "(?is)onclick\\s*=\\s*[\"']([^\"']*)[\"']").matcher(html);
        while (onclick.find()) {
            Matcher pathIn = Pattern.compile(
                    "(?is)([^'\"\\s()]*(?:getpage\\.(?:gch|lua)|[A-Za-z0-9_\\-]+\\.(?:gch|lua))[^'\"\\s()]*)")
                    .matcher(onclick.group(1));
            while (pathIn.find()) {
                scan.candidates++;
                addLink(scan, seen, pathIn.group(1).replace("&amp;", "&"),
                        "onclick link", "onclick");
            }
        }
        Matcher js = Pattern.compile(
                "(?is)['\"]([^'\"]*(?:getpage\\.(?:gch|lua)|[A-Za-z0-9_\\-]+\\.(?:gch|lua))[^'\"]*)['\"]")
                .matcher(html);
        while (js.find()) {
            String href = js.group(1).trim().replace("&amp;", "&");
            String nameLow = href.toLowerCase(Locale.ROOT);
            // Script literals get a strict gate: navigation/status page names only. This now
            // includes the menu names themselves (internet/local/wlan/lan/wan/dhcp), which the
            // old status/client/dsl-only gate silently dropped before the content page.
            if (!(nameLow.contains("status") || nameLow.contains("client")
                    || nameLow.contains("dsl") || nameLow.contains("internet")
                    || nameLow.contains("local") || nameLow.contains("wlan")
                    || nameLow.contains("wifi") || nameLow.contains("wireless")
                    || nameLow.contains("guest") || nameLow.contains("ssid")
                    || nameLow.contains("lan") || nameLow.contains("wan")
                    || nameLow.contains("device") || nameLow.contains("home_")
                    || nameLow.contains("eth") || nameLow.contains("arp")
                    || nameLow.contains("dhcp"))) {
                scan.candidates++;
                scan.rejected++;
                continue;
            }
            scan.candidates++;
            addLink(scan, seen, href, "script link", "script");
        }
        Collections.sort(scan.links, new Comparator<QueueEntry>() {
            public int compare(QueueEntry a, QueueEntry b) { return b.score - a.score; }
        });
        return scan;
    }

    private static boolean frameSettingsPage(String path) {
        String low = path.toLowerCase(Locale.ROOT);
        String[] words = {"security", "account", "dmz", "remote", "management",
                "credential", "password", "admin", "system", "firewall", "sntp",
                "backup", "restore", "upgrade", "config", "_log", "log_"};
        for (String w : words) if (low.contains(w)) return true;
        return settingsDiscoveryPage(path);
    }

    private static void addLink(LinkScan scan, Set<String> seen, String href, String label,
                                String source) {
        String clean = href == null ? null : href.trim().replace("&amp;", "&");
        // A frame the firmware itself loads in the signed-in shell is a GET content
        // page even when its name is opaque; action/settings names stay rejected.
        String safe = "frame".equals(source) ? safeVisitedPath(clean)
                : safeStatusPath(clean, label);
        if (safe != null && "frame".equals(source) && frameSettingsPage(safe)) safe = null;
        if (safe == null) {
            scan.rejected++;
            return;
        }
        if (!seen.add(safe)) {
            scan.duplicates++;
            return;
        }
        scan.links.add(new QueueEntry(safe, 0, statusScore(safe, label), source, label));
    }

    private static int statusScore(String path, String label) {
        String hay = (path + " " + label).toLowerCase(Locale.ROOT);
        int score = 0;
        if (hay.contains("dsl")) score += 50;
        if (hay.contains("device") || hay.contains("أجهزة")
                || hay.contains("الاجهزة")) score += 60;
        if (hay.contains("client")) score += 45;
        if (hay.contains("wlan") || hay.contains("wifi")
                || hay.contains("wireless") || hay.contains("ssid")) score += 30;
        if (hay.contains("guest")) score += 35;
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
        return safePagePath(href, label, false);
    }

    /**
     * A page the user actually opened in this signed-in session may have an opaque firmware
     * name (no status/dsl/client word). Re-reading that exact GET page is still read-only, so
     * visited pages get this one relaxation; action/config names and every extra query
     * parameter are still rejected/dropped. Links discovered in page content do not get it.
     */
    static String safeVisitedPath(String href) {
        String safe = safeStatusPath(href, "");
        return safe != null ? safe : safePagePath(href, "", true);
    }

    private static String safePagePath(String href, String label, boolean allowOpaqueVisited) {
        if (href == null) return null;
        String value = href.trim().replace("&amp;", "&");
        // Live-DOM links carry the loopback origin the proxy rewrote in; strip exactly that
        // (and the router's own origin) so real getpage/pid/nextpage menu links are not all
        // rejected as external. Any other absolute origin stays rejected below.
        value = value.replaceFirst("(?i)^https?://(127\\.0\\.0\\.1|192\\.168\\.1\\.1)(:\\d+)?", "");
        if (value.startsWith("../")) value = value.replaceFirst("^(\\.\\./)+", "/");
        if (value.startsWith("./")) value = "/" + value.substring(2);
        String low = value.toLowerCase(Locale.ROOT);
        if (value.length() == 0 || value.length() > 512 || value.indexOf('%') >= 0
                || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0
                || value.indexOf(' ') >= 0 || low.startsWith("http:")
                || low.startsWith("https:") || low.startsWith("//")
                || low.startsWith("javascript:") || low.startsWith("mailto:")
                || low.startsWith("#")) return null;
        String hay = (value + " " + (label == null ? "" : label)).toLowerCase(Locale.ROOT);
        boolean wifiPage = wifiReadPage(hay);
        if (isActionName(hay, wifiPage) || hay.contains("logintoken") || hay.contains("login_token"))
            return null;
        boolean status = hay.contains("internet") || hay.contains("local network")
                || hay.contains("dsl") || hay.contains("wlan") || hay.contains("client")
                || hay.contains("status") || hay.contains("_lan") || hay.contains("lan_")
                || hay.contains("dhcp") || hay.contains("wan")
                || hay.contains("device") || hay.contains("localnet")
                || hay.contains("eth") || hay.contains("arp")
                || hay.contains("terminal") || hay.contains("home_")
                || hay.contains("wifi") || hay.contains("wireless")
                || hay.contains("guest") || hay.contains("ssid")
                || hay.contains("أجهزة");
        if (!status && !allowOpaqueVisited) return null;
        String path = value.split("#", 2)[0];
        String query = "";
        int q = path.indexOf('?');
        if (q >= 0) { query = path.substring(q + 1); path = path.substring(0, q); }
        if (!path.startsWith("/")) path = "/" + path;
        if (path.contains("..") || path.contains("\\") || path.contains("//")) return null;
        Matcher file = Pattern.compile("(?i)^/[A-Za-z0-9_\\-/]+\\.([a-z0-9]+)$").matcher(path);
        if (!file.matches()) return null;
        String ext = file.group(1).toLowerCase(Locale.ROOT);
        if (!(ext.equals("gch") || ext.equals("lua") || ext.equals("html")
                || ext.equals("htm"))) return null;
        String base = path.substring(path.lastIndexOf('/') + 1);
        if (isActionName(base.toLowerCase(Locale.ROOT), wifiPage)) return null;
        // Preserve only the non-secret parameters this firmware needs to route a status page.
        // The phone export proved dropping them turns real visited pages into 404
        // session_error documents; token/action/unknown parameters still never replay.
        List<String> kept = new ArrayList<String>();
        Set<String> seenKeys = new LinkedHashSet<String>();
        String nextpage = null;
        if (query.length() > 0) {
            for (String pair : query.split("&")) {
                if (pair.length() == 0) continue;
                int eq = pair.indexOf('=');
                String key = (eq >= 0 ? pair.substring(0, eq) : pair).trim();
                String val = eq >= 0 ? pair.substring(eq + 1).trim() : "";
                String keyLow = key.toLowerCase(Locale.ROOT);
                if (!seenKeys.add(keyLow)) continue;
                if (isSecretName(keyLow) || isActionName(keyLow, wifiPage)
                        || keyLow.contains("token") || keyLow.contains("session")
                        || keyLow.contains("cookie") || keyLow.contains("auth")) continue;
                boolean numericKey = keyLow.equals("pid") || keyLow.equals("id")
                        || keyLow.equals("index") || keyLow.equals("tab")
                        || keyLow.equals("menu") || keyLow.equals("submenu");
                boolean pageKey = keyLow.equals("nextpage") || keyLow.equals("page")
                        || keyLow.equals("subpage");
                boolean wordKey = keyLow.equals("lang") || keyLow.equals("language")
                        || keyLow.equals("type") || keyLow.equals("mode");
                if (numericKey && val.matches("[0-9]{1,8}")) {
                    kept.add(keyLow + "=" + val);
                } else if (pageKey && val.matches("[A-Za-z0-9_\\-]{1,80}\\.(gch|lua|html?)")
                        && !isActionName(val.toLowerCase(Locale.ROOT),
                                wifiReadPage(val.toLowerCase(Locale.ROOT)))
                        && !val.toLowerCase(Locale.ROOT).contains("logintoken")) {
                    kept.add(keyLow + "=" + val);
                    if (keyLow.equals("nextpage")) nextpage = val;
                } else if (pageKey) {
                    return null;
                } else if (wordKey && val.matches("[A-Za-z0-9_\\-]{1,24}")
                        && !isActionName(val.toLowerCase(Locale.ROOT), wifiPage)) {
                    kept.add(keyLow + "=" + val);
                }
                // Every other parameter is dropped, never replayed.
            }
        }
        String effective = nextpage != null ? nextpage : base;
        if (isActionName(effective.toLowerCase(Locale.ROOT),
                wifiReadPage(effective.toLowerCase(Locale.ROOT)))
                || effective.toLowerCase(Locale.ROOT).contains("logintoken")) return null;
        if (!status && !allowOpaqueVisited) return null;
        StringBuilder out = new StringBuilder(path);
        if (!kept.isEmpty()) {
            out.append('?');
            for (int i = 0; i < kept.size(); i++) {
                if (i > 0) out.append('&');
                out.append(kept.get(i));
            }
        }
        return out.toString();
    }

    /** Names of preserved allowlisted query keys only; values never enter a trace. */
    static String preservedQueryKeys(String path) {
        if (path == null) return "none";
        int q = path.indexOf('?');
        if (q < 0) return "none";
        List<String> keys = new ArrayList<String>();
        for (String pair : path.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            String key = (eq >= 0 ? pair.substring(0, eq) : pair).toLowerCase(Locale.ROOT);
            if (key.matches("[a-z]{1,16}")) keys.add(key);
        }
        return keys.isEmpty() ? "none" : join(keys, ",");
    }

    private static String join(List<String> values, String sep) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) out.append(sep);
            out.append(values.get(i));
        }
        return out.toString();
    }

    private static boolean isActionName(String low) {
        return isActionName(low, false);
    }

    private static boolean isActionName(String low, boolean wifiReadPage) {
        String[] actions = {"logout", "delete", "apply", "reboot", "restart", "remove",
                "save", "download", "export", "backup", "reset", "upgrade", "firmware",
                "kick", "disconnect", "block", "enable", "disable", "toggle", "clear",
                "release", "renew", "add_", "_add", "edit_", "_edit", "set_", "_set",
                "config", "action=", "flush", "deauth", "factory", "restore", "wps",
                "ping", "tracert", "diagnose_run"};
        for (String action : actions) {
            // WLAN/Guest settings pages carry SSID/guest state in their name
            // (wlan_config, guest_enable): reading them GET-only is safe, and
            // action parameters are still dropped/rejected below. Without
            // this, SSID/guest stayed unavailable with no reachable page.
            if (wifiReadPage && (action.equals("config") || action.equals("enable")
                    || action.equals("disable") || action.equals("set_")
                    || action.equals("_set"))) continue;
            if (low.contains(action)) return true;
        }
        return false;
    }

    private static boolean wifiReadPage(String hay) {
        return hay.contains("wlan") || hay.contains("wifi") || hay.contains("guest")
                || hay.contains("wireless") || hay.contains("ssid");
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
                && eq(a.profile,b.profile) && eq(a.dataPath,b.dataPath)
                && eq(a.showtime,b.showtime) && eq(a.uptimeSec,b.uptimeSec)
                && eq(a.linkEncap,b.linkEncap);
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

    private static int parseIntOr(String s, int fallback) {
        try { return Integer.parseInt(s); } catch (Exception e) { return fallback; }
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
