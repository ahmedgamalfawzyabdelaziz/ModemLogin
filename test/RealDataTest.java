package com.ahmed.modemlogin;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Phase 2 read-only data: models, calculations, conservative parsers, store, discovery. */
public class RealDataTest {
    static int bad;

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what + " [" + detail + "]");
        if (!ok) bad++;
    }

    public static void main(String[] args) throws Exception {
        long day = 24L * 60L * 60L * 1000L;
        long now = 1800000000000L;

        // Quota calculations from known values only; unknown stays unknown.
        RealData.QuotaSnapshot q = new RealData.QuotaSnapshot(now, RealData.Source.WE_OFFICIAL,
                "Synthetic plan", 100.0, 25.0, null, now + 10 * day);
        check("remaining derived from total-used", q.remaining() == 75.0, String.valueOf(q.remaining()));
        check("used percent", q.usedPercent() == 25.0, String.valueOf(q.usedPercent()));
        check("days to renewal", q.daysToRenewal(now) == 10, String.valueOf(q.daysToRenewal(now)));
        RealData.QuotaSnapshot unknown = new RealData.QuotaSnapshot(now, RealData.Source.WE_OFFICIAL,
                null, null, 25.0, null, null);
        check("single quota value is not usable", !unknown.usable(), "known=1");
        check("unknown percent stays unknown", unknown.usedPercent() == null, "null");
        RealData.QuotaSnapshot inconsistent = new RealData.QuotaSnapshot(now,
                RealData.Source.WE_OFFICIAL, null, 100.0, 101.0, null, null);
        check("used above total rejected", !inconsistent.usable(), "101/100");

        // Forecast needs two real snapshots and ignores the pre-renewal cycle.
        List<RealData.QuotaSnapshot> history = Arrays.asList(
                new RealData.QuotaSnapshot(now - 20 * day, RealData.Source.WE_OFFICIAL, null,
                        100.0, 90.0, 10.0, null),
                new RealData.QuotaSnapshot(now - 10 * day, RealData.Source.WE_OFFICIAL, null,
                        100.0, 10.0, 90.0, null),
                new RealData.QuotaSnapshot(now, RealData.Source.WE_OFFICIAL, null,
                        100.0, 30.0, 70.0, null));
        RealData.Forecast forecast = RealData.forecast(history);
        check("forecast daily rate after renewal", forecast != null && forecast.dailyGb == 2.0,
                forecast == null ? "null" : String.valueOf(forecast.dailyGb));
        check("forecast exhaustion", forecast != null
                        && forecast.exhaustionAtMs == now + 35 * day,
                forecast == null ? "null" : String.valueOf(forecast.exhaustionAtMs - now));
        check("one snapshot gives no forecast",
                RealData.forecast(history.subList(2, 3)) == null, "null");
        check("synthetic snapshots give no forecast", RealData.forecast(Arrays.asList(
                new RealData.QuotaSnapshot(now - day, RealData.Source.SYNTHETIC_FIXTURE, null,
                        100.0, 10.0, 90.0, null),
                new RealData.QuotaSnapshot(now, RealData.Source.SYNTHETIC_FIXTURE, null,
                        100.0, 20.0, 80.0, null))) == null, "null");

        // WE parser: labelled synthetic fixture, Arabic digits and MB conversion; no labels = null.
        RealData.QuotaSnapshot parsed = RealData.parseQuotaText(
                "حجم الباقة ١٠٠ جيجا، المستهلك ٢٥ جيجا، المتبقي ٧٥ جيجا",
                now, RealData.Source.SYNTHETIC_FIXTURE);
        check("labelled quota fixture parses", parsed != null && parsed.totalGb == 100.0
                        && parsed.usedGb == 25.0 && parsed.remainingGb == 75.0,
                parsed == null ? "null" : parsed.totalGb + "/" + parsed.usedGb + "/" + parsed.remainingGb);
        RealData.QuotaSnapshot mb = RealData.parseQuotaText(
                "total 102400 MB used 25600 MB remaining 76800 MB",
                now, RealData.Source.SYNTHETIC_FIXTURE);
        check("MB quota converts to GB", mb != null && mb.totalGb == 100.0 && mb.remainingGb == 75.0,
                mb == null ? "null" : String.valueOf(mb.totalGb));
        check("unlabelled numbers are not a quota",
                RealData.parseQuotaText("100 25 75", now, RealData.Source.SYNTHETIC_FIXTURE) == null,
                "null");

        // DSL parser: visible labels and units; missing fields unknown; login page empty.
        String dslPage = "<html><body><table>"
                + "<tr><td>Downstream Rate</td><td>30 Mbps</td></tr>"
                + "<tr><td>Upstream Rate</td><td>3072 kbps</td></tr>"
                + "<tr><td>SNR Margin Downstream</td><td>12.5 dB</td></tr>"
                + "<tr><td>Attenuation Downstream</td><td>18 dB</td></tr>"
                + "<tr><td>CRC Errors</td><td>٤٢</td></tr>"
                + "</table></body></html>";
        RealData.DslSnapshot dsl = RealData.parseDslHtml(dslPage, now, RealData.Source.ROUTER_PAGE);
        check("DSL downstream Mbps to kbps", dsl.downKbps == 30000.0, String.valueOf(dsl.downKbps));
        check("DSL upstream kbps", dsl.upKbps == 3072.0, String.valueOf(dsl.upKbps));
        check("DSL SNR and CRC", dsl.snrDownDb == 12.5 && dsl.crc == 42,
                dsl.snrDownDb + "/" + dsl.crc);
        check("missing DSL field unknown", dsl.fec == null && dsl.snrUpDb == null, "null");
        String login = "<form><input name=Frm_Username><input type=password name=Frm_Password>"
                + "<input type=hidden name=Frm_Logintoken></form>Downstream Rate 99 Mbps";
        check("login document yields no DSL",
                !RealData.parseDslHtml(login, now, RealData.Source.ROUTER_PAGE).hasAny(), "empty");
        String dashboard = "<form><input type=password name=Frm_Password></form>"
                + "<table><tr><td>Downstream Rate</td><td>20 Mbps</td></tr></table>";
        check("dashboard relogin field is not login document",
                RealData.parseDslHtml(dashboard, now, RealData.Source.ROUTER_PAGE).downKbps == 20000.0,
                "20000");

        // Devices: row must carry IP+MAC; duplicates collapse; login yields none.
        String devicesPage = "<table><tr><th>Hostname</th><th>IP Address</th><th>MAC</th></tr>"
                + "<tr><td>Synthetic Phone</td><td>192.168.1.50</td><td>02:00:00:00:00:01</td></tr>"
                + "<tr><td>Synthetic Phone</td><td>192.168.1.50</td><td>02:00:00:00:00:01</td></tr>"
                + "<tr><td>No Mac</td><td>192.168.1.51</td><td>-</td></tr></table>";
        List<RealData.LanDevice> devices = RealData.parseDevicesHtml(devicesPage);
        check("device row parsed once", devices.size() == 1
                        && "Synthetic Phone".equals(devices.get(0).hostname),
                "size=" + devices.size());
        check("masked MAC hides prefix", devices.size() == 1
                        && !devices.get(0).maskedMac().contains("02:00"),
                devices.isEmpty() ? "none" : devices.get(0).maskedMac());
        check("login document yields no devices", RealData.parseDevicesHtml(login).isEmpty(), "empty");

        // Store: round-trip, synthetic refusal, 24-month prune, redacted export, delete.
        File dir = Files.createTempDirectory("modemlogin-realdata").toFile();
        File file = new File(dir, "snapshots.tsv");
        RealData.SnapshotStore store = new RealData.SnapshotStore(file);
        check("synthetic quota refused by store", !store.addQuota(parsed, now), "refused");
        check("real quota stored", store.addQuota(q, now), "stored");
        check("DSL stored", store.addDsl(dsl, now), "stored");
        check("devices stored", store.addDevices(new RealData.DeviceSnapshot(
                now, RealData.Source.ROUTER_PAGE, devices), now), "stored");
        RealData.SnapshotStore reloaded = new RealData.SnapshotStore(file);
        reloaded.load(now);
        check("store round-trip", reloaded.count() == 3 && reloaded.latestQuota() != null
                        && reloaded.latestDsl() != null && reloaded.latestDevices() != null,
                "count=" + reloaded.count());
        String export = reloaded.exportRedacted();
        check("export redacts full MAC", !export.contains("02:00:00:00:00:01"), "redacted");
        RealData.SnapshotStore old = new RealData.SnapshotStore(new File(dir, "old.tsv"));
        old.addQuota(new RealData.QuotaSnapshot(now - RealData.RETENTION_MS - day,
                RealData.Source.WE_OFFICIAL, null, 100.0, 10.0, 90.0, null), now);
        check("older than 24 months pruned", old.count() == 0, "count=" + old.count());
        Files.write(file.toPath(), Arrays.asList("garbage|line"),
                StandardCharsets.UTF_8);
        RealData.SnapshotStore corrupt = new RealData.SnapshotStore(file);
        corrupt.load(now);
        check("corrupt line skipped safely", corrupt.count() == 0 && corrupt.corruptLines == 1,
                "corrupt=" + corrupt.corruptLines);
        check("delete all", reloaded.deleteAll() && reloaded.count() == 0, "deleted");

        // Discovery: home-linked status page + documented fallbacks, GET reader only.
        final List<String> requested = new ArrayList<String>();
        RealData.PageReader reader = new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                requested.add(path);
                if ("/".equals(path)) return page("<a href='status_dsl_t.gch'>DSL</a>"
                        + "<a href='evil.css'>x</a>");
                if (path.contains("status_dsl_t.gch")) return page(dslPage);
                if (path.contains("net_dhcp_t.gch")) return page(devicesPage);
                return new LegacyTlsProxy.Page(404, "missing", "HTTP 404", false);
            }
        };
        RealData.Discovery discovery = RealData.discover(reader,
                Arrays.asList("/app.js", "https://example.invalid/status_dsl_t.gch"), now);
        check("discovery reads home-linked DSL page", discovery.dsl != null
                        && discovery.dsl.downKbps == 30000.0,
                discovery.dsl == null ? "null" : String.valueOf(discovery.dsl.downKbps));
        check("discovery reads devices", discovery.devices != null
                        && discovery.devices.devices.size() == 1, "1");
        check("discovery skips subresources and external paths",
                !requested.toString().contains("app.js") && !requested.toString().contains("example"),
                requested.toString());

        check("download paths are not discoverable",
                !RealData.isDiscoverablePath("/getpage.gch?nextpage=download_log_t.gch")
                        && !RealData.isDiscoverablePath("/backup_config.gch"),
                "excluded");
        RealData.Discovery dropped = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) { return page(login); }
        }, null, now);
        check("login during discovery stops safely", dropped.sessionDropped
                        && dropped.dsl == null && dropped.devices == null, "dropped");
        RealData.Discovery none = RealData.discover(null, null, now);
        check("no session means not connected message", none.message.contains("لسه ما اتصلتش"),
                none.message);

        // Adversarial same-case regressions.
        check("quota days are not GB", RealData.parseQuotaText(
                "المتبقي 5 أيام، المستهلك 25 جيجا، حجم الباقة 100 جيجا",
                now, RealData.Source.SYNTHETIC_FIXTURE) == null
                || RealData.parseQuotaText("المتبقي 5 أيام، المستهلك 25 جيجا، حجم الباقة 100 جيجا",
                        now, RealData.Source.SYNTHETIC_FIXTURE).remainingGb == null, "no days-as-GB");
        RealData.QuotaSnapshot unused = RealData.parseQuotaText(
                "unused 75 GB total 100 GB remaining 75 GB",
                now, RealData.Source.SYNTHETIC_FIXTURE);
        check("unused does not read as used", unused != null && unused.usedGb == null,
                unused == null ? "null" : String.valueOf(unused.usedGb));
        check("inconsistent quota sum rejected", !new RealData.QuotaSnapshot(now,
                RealData.Source.WE_OFFICIAL, null, 100.0, 90.0, 90.0, null).usable(), "90+90!=100");
        check("one-hour forecast refused", RealData.forecast(Arrays.asList(
                new RealData.QuotaSnapshot(now - 3600000L, RealData.Source.WE_OFFICIAL, null,
                        100.0, 10.0, 90.0, null),
                new RealData.QuotaSnapshot(now, RealData.Source.WE_OFFICIAL, null,
                        100.0, 11.0, 89.0, null))) == null, "null");
        RealData.DslSnapshot missing = RealData.parseDslHtml(
                "<table><tr><td>Downstream Rate</td><td>--</td></tr>"
                        + "<tr><td>Upstream Rate</td><td>3 Mbps</td></tr></table>",
                now, RealData.Source.ROUTER_PAGE);
        check("missing DSL value does not steal next row", missing.downKbps == null
                && missing.upKbps == 3000.0, missing.downKbps + "/" + missing.upKbps);
        RealData.DslSnapshot units = RealData.parseDslHtml(
                "<table><tr><td>Downstream Rate</td><td>30,000 kbps</td></tr>"
                        + "<tr><td>Upstream Rate</td><td>1 Gbps</td></tr>"
                        + "<tr><td>SNR Margin Downstream</td><td>9999 dB</td></tr></table>",
                now, RealData.Source.ROUTER_PAGE);
        check("DSL thousands and Gbps units", units.downKbps == 30000.0
                && units.upKbps == 1000000.0, units.downKbps + "/" + units.upKbps);
        check("implausible SNR rejected", units.snrDownDb == null, "null");
        check("hidden DSL value ignored", RealData.parseDslHtml(
                "<div style='display:none'>Downstream Rate 99 Mbps</div>",
                now, RealData.Source.ROUTER_PAGE).downKbps == null, "null");
        check("export has no hostname or local IP",
                !export.contains("Synthetic Phone") && !export.contains("192.168.1.50"), "redacted");
        RealData.SnapshotStore dedupe = new RealData.SnapshotStore(new File(dir, "dedupe.tsv"));
        dedupe.addDsl(dsl, now);
        dedupe.addDsl(dsl, now + 1000);
        check("identical DSL snapshot deduplicated", dedupe.count() == 1, "count=" + dedupe.count());

        final List<String> requested2 = new ArrayList<String>();
        RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                requested2.add(path);
                if ("/".equals(path)) return page("<script>status_dsl_t.gch</script>"
                        + "<a href='status_wlan_t.gch'>wlan</a>"
                        + "<a href='logout_status.gch'>logout</a>");
                return new LegacyTlsProxy.Page(404, "missing", "HTTP 404", false);
            }
        }, Arrays.asList("/logout.gch", "/delete_device.lua?x=1"), now);
        check("visited action pages never replayed",
                !requested2.toString().contains("logout") && !requested2.toString().contains("delete"),
                requested2.toString());
        check("script text is not a linked page",
                !requested2.toString().contains("status_dsl"), requested2.toString());
        RealData.Discovery homeFail = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                return new LegacyTlsProxy.Page(0, null, "no answer", false);
            }
        }, null, now);
        check("home failure stops discovery with no data", homeFail.readPages.isEmpty()
                && homeFail.dsl == null && homeFail.devices == null, "stopped");
        final int[] calls = {0};
        RealData.Discovery partial = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                calls[0]++;
                if ("/".equals(path)) return page(dslPage);
                return page(login);
            }
        }, null, now);
        check("session drop discards partial data", partial.sessionDropped
                && partial.dsl == null && partial.devices == null, "discarded");

        // Release gate: delete removes backup/tmp too; latest DSL is newest only.
        java.io.File delFile = new File(dir, "delete-all.tsv");
        RealData.SnapshotStore delStore = new RealData.SnapshotStore(delFile);
        delStore.addDsl(dsl, now);
        new File(delFile.getPath() + ".corrupt").createNewFile();
        new File(delFile.getPath() + ".tmp").createNewFile();
        check("delete all removes main, corrupt backup and tmp",
                delStore.deleteAll() && !delFile.exists()
                        && !new File(delFile.getPath() + ".corrupt").exists()
                        && !new File(delFile.getPath() + ".tmp").exists(), "gone");
        RealData.SnapshotStore mergeStore = new RealData.SnapshotStore(new File(dir, "merge.tsv"));
        mergeStore.addDsl(new RealData.DslSnapshot(now - 86400000L, RealData.Source.ROUTER_PAGE,
                null, null, null, null, 9.0, null, null, null, null, null, null, null, null), now);
        mergeStore.addDsl(new RealData.DslSnapshot(now, RealData.Source.ROUTER_PAGE,
                30000.0, null, null, null, null, null, null, null, null, null, null, null, null), now);
        check("latest DSL does not merge fields across times",
                mergeStore.latestDsl().downKbps == 30000.0
                        && mergeStore.latestDsl().snrDownDb == null, "newest only");

        System.out.println(bad == 0 ? "ALL REAL DATA TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }

    private static LegacyTlsProxy.Page page(String body) {
        return new LegacyTlsProxy.Page(200, body, null, true);
    }
}
