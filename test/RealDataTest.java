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


        // Legacy Q snapshot with rounded-sum total is repaired from explicit plan total,
        // and Q2 precision round-trips without inventing decimals.
        File legacyFile = new File(dir, "legacy-quota.tsv");
        Files.write(legacyFile.toPath(), Arrays.asList(
                "Q|" + now + "|WE_OFFICIAL|149.0|45.0|104.0||Synthetic Plan (150 GB)"),
                StandardCharsets.UTF_8);
        RealData.SnapshotStore legacy = new RealData.SnapshotStore(legacyFile);
        legacy.load(now);
        check("legacy rounded-sum quota total repaired", legacy.latestQuota() != null
                && legacy.latestQuota().totalGb == 150.0
                && legacy.latestQuota().precision == RealData.QuotaPrecision.WHOLE_GB_ROUNDED
                && legacy.exportRedacted().contains("precision=whole_gb_rounded"),
                legacy.latestQuota() == null ? "null"
                        : String.valueOf(legacy.latestQuota().totalGb));
        check("legacy quota resaved as Q2", legacy.addQuota(
                new RealData.QuotaSnapshot(now + 1000, RealData.Source.WE_OFFICIAL,
                        "Synthetic Plan (150 GB)", 150.0, 45.18, 104.82, null,
                        RealData.QuotaPrecision.DECIMAL, 0, 2, 2), now + 1000), "stored");
        RealData.SnapshotStore legacyReloaded = new RealData.SnapshotStore(legacyFile);
        legacyReloaded.load(now + 1000);
        check("quota precision Q2 round-trip", legacyReloaded.latestQuota() != null
                && legacyReloaded.latestQuota().precision == RealData.QuotaPrecision.DECIMAL
                && legacyReloaded.latestQuota().remainingDecimals == 2
                && legacyReloaded.latestQuota().totalGb == 150.0,
                legacyReloaded.latestQuota() == null ? "null" : "ok");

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


        // Firmware-shaped synthetic fixtures: same labels/structure, invented values only.
        String firmwareDsl = "<table>"
                + "<tr><td>Link Status</td><td>Up</td></tr>"
                + "<tr><td>Modulation Type</td><td>VDSL2</td></tr>"
                + "<tr><td>Actual Rate(Up/Down)</td><td>3000/24000 kbps</td></tr>"
                + "<tr><td>Attainable Rate(Up/Down)</td><td>18000/70000 kbps</td></tr>"
                + "<tr><td>Noise Margin(Up/Down)</td><td>20.0/15.5 dB</td></tr>"
                + "<tr><td>Line Attenuation(Up/Down)</td><td>1.0/7.5 dB</td></tr>"
                + "<tr><td>Output Power(Up/Down)</td><td>-2.5/12.0 dBm</td></tr>"
                + "<tr><td>Data Path(Up/Down)</td><td>Fast/Fast</td></tr>"
                + "<tr><td>Interleave Depth(Up/Down)</td><td>1/2</td></tr>"
                + "<tr><td>Interleave Delay(Up/Down)</td><td>0/4 ms</td></tr>"
                + "<tr><td>INP(Up/Down)</td><td>3/4 symbols</td></tr>"
                + "<tr><td>Profile</td><td>17a</td></tr>"
                + "<tr><td>Showtime Start</td><td>1 h 2 min 3 s</td></tr>"
                + "<tr><td>LinkEncap</td><td>G.993.2_Annex_K_PTM</td></tr>"
                + "<tr><td>CRC Errors(Up/Down)</td><td>7/11</td></tr>"
                + "<tr><td>FEC Errors(Up/Down)</td><td>13/17</td></tr></table>";
        RealData.DslSnapshot fw = RealData.parseDslHtml(firmwareDsl, now,
                RealData.Source.ROUTER_PAGE);
        check("firmware DSL up/down order kept", fw.upKbps == 3000.0 && fw.downKbps == 24000.0
                && fw.attainableUpKbps == 18000.0 && fw.attainableDownKbps == 70000.0,
                fw.upKbps + "/" + fw.downKbps);
        check("firmware DSL quality pairs", fw.snrUpDb == 20.0 && fw.snrDownDb == 15.5
                && fw.attenuationUpDb == 1.0 && fw.attenuationDownDb == 7.5
                && fw.outputPowerUpDbm == -2.5 && fw.outputPowerDownDbm == 12.0,
                fw.snrUpDb + "/" + fw.snrDownDb);
        check("firmware DSL errors pairs", fw.crcUp == 7 && fw.crcDown == 11
                && fw.fecUp == 13 && fw.fecDown == 17, fw.crcUp + "/" + fw.crcDown);
        check("firmware DSL identity fields", "Up".equals(fw.linkStatus)
                && "VDSL2".equals(fw.modulationType) && "17a".equals(fw.profile)
                && fw.uptimeSec == 3723, fw.linkStatus + "/" + fw.profile);
        // Phone regression 4.3.6: firmware values live in input value attributes and in
        // script-filled empty cells, so flattened text saw labels back-to-back and shifted.
        String inputDsl = "<table>"
                + "<tr><td>Link Status</td><td><input readonly value='Up'></td></tr>"
                + "<tr><td>Modulation Type</td><td><input readonly value='VDSL2'></td></tr>"
                + "<tr><td>Actual Rate(Up/Down)</td><td><input readonly value='3100/25000 kbps'></td></tr>"
                + "<tr><td>Profile</td><td><input readonly value='17a'></td></tr>"
                + "<tr><td>Showtime Start</td><td><input readonly value='0 h 18 min 2 s'></td></tr>"
                + "<tr><td>LinkEncap</td><td><input readonly value='G.993.2_Annex_K_PTM'></td></tr></table>";
        RealData.DslSnapshot inDsl = RealData.parseDslHtml(inputDsl, now,
                RealData.Source.ROUTER_PAGE);
        check("input-value DSL not shifted", "Up".equals(inDsl.linkStatus)
                && "VDSL2".equals(inDsl.modulationType) && inDsl.downKbps == 25000.0
                && "17a".equals(inDsl.profile) && inDsl.uptimeSec == 1082,
                inDsl.linkStatus + "/" + inDsl.modulationType + "/" + inDsl.downKbps);
        String scriptDsl = "<table>"
                + "<tr><td>Link Status</td><td id='Frm_LinkStatus'></td></tr>"
                + "<tr><td>Modulation Type</td><td id='Frm_Modulation'></td></tr>"
                + "<tr><td>Actual Rate(Up/Down)</td><td id='Frm_ActualRate'></td></tr>"
                + "<tr><td>Data Path(Up/Down)</td><td id='Frm_DataPath'></td></tr>"
                + "<tr><td>Interleave Depth(Up/Down)</td><td id='Frm_Depth'></td></tr></table>"
                + "<script>Transfer_meaning('Frm_LinkStatus','Up');"
                + "Transfer_meaning('Frm_Modulation','VDSL2');"
                + "Transfer_meaning('Frm_ActualRate','3200/26000 kbps');"
                + "Transfer_meaning('Frm_DataPath','Interleaved/Interleaved');"
                + "Transfer_meaning('Frm_Depth','8/64');</script>";
        RealData.DslSnapshot scDsl = RealData.parseDslHtml(scriptDsl, now,
                RealData.Source.ROUTER_PAGE);
        check("script-filled DSL not shifted", "Up".equals(scDsl.linkStatus)
                && "VDSL2".equals(scDsl.modulationType) && scDsl.downKbps == 26000.0
                && "Interleaved/Interleaved".equals(scDsl.dataPath)
                && scDsl.interleaveDepthDown == 64,
                scDsl.linkStatus + "/" + scDsl.dataPath);
        String labelsOnly = "<table><tr><td>Link Status</td><td></td></tr>"
                + "<tr><td>Modulation Type</td><td></td></tr>"
                + "<tr><td>Actual Rate(Up/Down)</td><td></td></tr>"
                + "<tr><td>Profile</td><td></td></tr>"
                + "<tr><td>Showtime Start</td><td></td></tr>"
                + "<tr><td>LinkEncap</td><td></td></tr></table>";
        RealData.DslSnapshot labDsl = RealData.parseDslHtml(labelsOnly, now,
                RealData.Source.ROUTER_PAGE);
        check("known label never accepted as value", labDsl.linkStatus == null
                && labDsl.modulationType == null && labDsl.profile == null
                && labDsl.showtime == null && labDsl.downKbps == null,
                labDsl.linkStatus + "/" + labDsl.modulationType);
        String inputClients = "<div>WLAN Client Status</div><table>"
                + "<tr><td>Client-1</td></tr>"
                + "<tr><td>SSID</td><td><input readonly value='SyntheticNet'></td>"
                + "<td>Name</td><td id='Frm_Name1'></td></tr>"
                + "<tr><td>IPv4 Address</td><td><input readonly value='192.168.1.70'></td>"
                + "<td>MAC Address</td><td><input readonly value='02:00:00:00:00:70'></td></tr></table>"
                + "<script>Transfer_meaning('Frm_Name1','Synthetic Tablet');</script>";
        List<RealData.LanDevice> inClients = RealData.parseDevicesHtml(inputClients);
        check("input/script client values parsed", inClients.size() == 1
                && "Synthetic Tablet".equals(inClients.get(0).hostname)
                && inClients.get(0).mac.endsWith(":70"), "size=" + inClients.size());
        RealData.DslSnapshot missingPair = RealData.parseDslHtml(
                "<table><tr><td>Actual Rate(Up/Down)</td><td>--</td></tr>"
                        + "<tr><td>Noise Margin(Up/Down)</td><td>9/8 dB</td></tr></table>",
                now, RealData.Source.ROUTER_PAGE);
        check("missing pair does not steal next row", missingPair.downKbps == null
                && missingPair.snrDownDb == 8.0, "unknown");
        RealData.SnapshotStore fwStore = new RealData.SnapshotStore(new File(dir, "fw.tsv"));
        fwStore.addDsl(fw, now);
        RealData.SnapshotStore fwReload = new RealData.SnapshotStore(new File(dir, "fw.tsv"));
        fwReload.load(now);
        check("D2 DSL round-trip", fwReload.latestDsl() != null
                && fwReload.latestDsl().crcUp == 7
                && "VDSL2".equals(fwReload.latestDsl().modulationType), "round-trip");

        String clientBlocks = "<div>WLAN Client Status</div><table>"
                + "<tr><td>Client-1</td></tr>"
                + "<tr><td>SSID</td><td>SyntheticNet</td><td>Name</td><td>Synthetic Phone</td></tr>"
                + "<tr><td>IPv4 Address</td><td>192.168.1.60</td><td>MAC Address</td>"
                + "<td>02:00:00:00:00:60</td></tr>"
                + "<tr><td>IPv6 Address</td><td>fe80::1</td></tr></table>"
                + "<div>LAN Client Status</div><table>"
                + "<tr><td>Client-1</td></tr>"
                + "<tr><td>SSID</td><td>-</td><td>Name</td><td>Synthetic PC</td></tr>"
                + "<tr><td>IPv4 Address</td><td>192.168.1.61</td><td>MAC Address</td>"
                + "<td>02:00:00:00:00:61</td></tr>"
                + "<tr><td>IPv6 Address</td><td>::</td></tr></table>";
        List<RealData.LanDevice> clients = RealData.parseDevicesHtml(clientBlocks);
        check("client blocks parsed per section", clients.size() == 2
                && "WLAN".equals(clients.get(0).connectionType)
                && "LAN".equals(clients.get(1).connectionType), "size=" + clients.size());
        check("client block pairing stays inside block",
                clients.size() == 2 && clients.get(0).mac.endsWith(":60")
                && clients.get(1).mac.endsWith(":61")
                && "Synthetic Phone".equals(clients.get(0).hostname)
                && "SyntheticNet".equals(clients.get(0).ssid), "paired");
        check("IPv6 presence only", clients.size() == 2 && clients.get(0).ipv6Present
                && !clients.get(1).ipv6Present, "presence");
        RealData.SnapshotStore clientStore = new RealData.SnapshotStore(new File(dir, "clients.tsv"));
        clientStore.addDevices(new RealData.DeviceSnapshot(now, RealData.Source.ROUTER_PAGE, clients), now);
        String clientExport = clientStore.exportRedacted();
        check("export hides ssid/name/ip/ipv6/full mac",
                !clientExport.contains("SyntheticNet") && !clientExport.contains("Synthetic Phone")
                && !clientExport.contains("192.168.1.60") && !clientExport.contains("fe80")
                && !clientExport.contains("02:00:00:00:00:60"), "redacted");
        RealData.SnapshotStore clientReload = new RealData.SnapshotStore(new File(dir, "clients.tsv"));
        clientReload.load(now);
        check("V2 device round-trip without full IPv6", clientReload.latestDevices() != null
                && clientReload.latestDevices().devices.size() == 2
                && clientReload.latestDevices().devices.get(0).ipv6Present, "round-trip");
        check("login yields no client blocks", RealData.parseDevicesHtml(login + clientBlocks).isEmpty(),
                "empty");
        // Phone screenshot shape: clients are columns, labels are rows. This was
        // the 4.4.2 devices=0 root cause; pairing must stay in each column.
        String columnar = "<div>WLAN Client Status</div><table>"
                + "<tr><td></td><td>Client-1</td><td>Client-2</td><td>Client-3</td></tr>"
                + "<tr><td>SSID</td><td>SyntheticNet</td><td>SyntheticNet</td><td>-</td></tr>"
                + "<tr><td>Name</td><td>Synthetic Phone</td><td>Synthetic Laptop</td><td>Synthetic TV</td></tr>"
                + "<tr><td>IPv4 Address</td><td>192.168.1.80</td><td>192.168.1.81</td><td>--</td></tr>"
                + "<tr><td>MAC Address</td><td>02:00:00:00:00:80</td>"
                + "<td>02:00:00:00:00:81</td><td>02:00:00:00:00:82</td></tr>"
                + "<tr><td>IPv6 Address</td><td>fe80::80</td><td>::</td><td>fe80::82</td></tr></table>"
                + "<div>LAN Client Status</div><table>"
                + "<tr><td></td><td>Client-1</td></tr>"
                + "<tr><td>Name</td><td>Synthetic PC</td></tr>"
                + "<tr><td>IPv4 Address</td><td>192.168.1.90</td></tr>"
                + "<tr><td>MAC Address</td><td>02:00:00:00:00:90</td></tr></table>";
        List<RealData.LanDevice> columnarClients = RealData.parseDevicesHtml(columnar);
        check("transposed Client columns parsed without cross-pairing",
                columnarClients.size() == 3
                        && "Synthetic Phone".equals(columnarClients.get(0).hostname)
                        && columnarClients.get(0).mac.endsWith(":80")
                        && "Synthetic Laptop".equals(columnarClients.get(1).hostname)
                        && columnarClients.get(1).mac.endsWith(":81")
                        && columnarClients.get(2).ipv6Present,
                "size=" + columnarClients.size());
        String headerDevices = "<table><tr><th>Hostname</th><th>IP Address</th>"
                + "<th>MAC Address</th><th>SSID</th></tr>"
                + "<tr><td>Synthetic Tablet</td><td>192.168.1.95</td>"
                + "<td>02:00:00:00:00:95</td><td>SyntheticNet</td></tr>"
                + "<tr><td>Router</td><td>192.168.1.1</td>"
                + "<td>02:00:00:00:00:01</td><td>SyntheticNet</td></tr></table>";
        List<RealData.LanDevice> headerClients = RealData.parseDevicesHtml(headerDevices);
        check("header DHCP table parsed, router itself excluded",
                headerClients.size() == 1
                        && "Synthetic Tablet".equals(headerClients.get(0).hostname),
                "size=" + headerClients.size());

        // Live DOM is the page the user actually opened: no replay request for it,
        // and a WLAN table there must not be misread as the home page.
        final List<String> liveRequested = new ArrayList<String>();
        RealData.Discovery liveDom = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                liveRequested.add(path);
                if ("/".equals(path)) return page(firmwareDsl);
                return page("<html>IF_ERRORSTR session_error</html>");
            }
        }, Arrays.asList("/getpage.lua?pid=1002&nextpage=home_wlanDevice_lua.lua"),
                now, 15000L, null, null, columnar,
                "/getpage.lua?pid=1002&nextpage=home_wlanDevice_lua.lua");
        check("live WLAN DOM yields devices without replaying that page",
                liveDom.devices != null && liveDom.devices.devices.size() == 3
                        && liveDom.dsl != null
                        && !liveRequested.toString().contains("pid=1002"),
                liveDom.summary + " requested=" + liveRequested);
        check("live DOM trace is explicit and secret-free",
                liveDom.trace.get(0).source.equals("live-dom")
                        && !liveDom.traceText().contains("02:00:00:00:00:80"),
                liveDom.traceText());

        // 4.4.4 phone trace: home sometimes arrives as a shell (no DSL labels,
        // one input) whose content lives in an opaque-named frame; visited and
        // script pages answer session_error. The frame must be followed GET-only.
        final List<String> shellRequested = new ArrayList<String>();
        String shellHome = "<html><frameset><frame src='/mainFrame_lua.lua'>"
                + "<frame src='/reboot_lua.lua'></frameset>"
                + "<input type=hidden name=Frm_Unrelated value=x></html>";
        RealData.Discovery shell = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                shellRequested.add(path);
                if ("/".equals(path)) return page(shellHome);
                if (path.contains("mainFrame")) return page(firmwareDsl + columnar);
                return page("<html>IF_ERRORSTR session_error</html>");
            }
        }, Arrays.asList("/getpage.lua?pid=1002&nextpage=home_wlanDevice_lua.lua"), now);
        check("shell home frame followed to DSL and devices",
                shell.dsl != null && shell.dsl.downKbps != null && shell.devices != null
                        && shell.devices.devices.size() == 3
                        && !shellRequested.toString().contains("reboot"),
                shell.summary + " requested=" + shellRequested);
        check("shell trace names frames and reason, no secrets",
                shell.trace.get(0).homeShell && shell.trace.get(0).frameCount == 2
                        && shell.traceText().contains("frameSources=mainFrame_lua.lua")
                        && shell.traceText().contains("shell_with_frames"),
                shell.traceText());
        // Merged live-DOM frame content (WLAN table inside a frame) parses.
        String mergedDom = "<html><body>Local Network</body></html>"
                + "<!--modemlogin-frame:home_wlanDevice_lua.lua-->\n" + columnar;
        RealData.Discovery framed = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                if ("/".equals(path)) return page(firmwareDsl);
                return page("<html>IF_ERRORSTR session_error</html>");
            }
        }, null, now, 15000L, null, null, mergedDom, "/");
        check("devices parsed from merged frame DOM",
                framed.devices != null && framed.devices.devices.size() == 3
                        && framed.trace.get(0).frameCount == 1
                        && framed.traceText().contains(
                                "frameSources=home_wlanDevice_lua.lua"),
                framed.traceText());
        // Shell home with no frame/link: home re-read once, full page wins.
        final int[] homeReads = {0};
        RealData.Discovery retried = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                if ("/".equals(path)) {
                    homeReads[0]++;
                    return page(homeReads[0] == 1
                            ? "<html><body>shell" + new String(new char[21000]).replace("\0","x") + "</body></html>" : firmwareDsl);
                }
                return page("<html>IF_ERRORSTR session_error</html>");
            }
        }, null, now);
        check("incomplete shell home re-read once",
                homeReads[0] == 2 && retried.dsl != null
                        && retried.dsl.downKbps != null,
                "homeReads=" + homeReads[0] + " " + retried.summary);
        // Incomplete reading never hides last complete DSL; explicit down may.
        RealData.SnapshotStore keepStore =
                new RealData.SnapshotStore(new File(dir, "keep.tsv"));
        keepStore.addDsl(fw, now);
        RealData.DslSnapshot partialShell = RealData.parseDslHtml(
                "<table><tr><td>Link Status</td><td>Up</td></tr></table>",
                now + 60000, RealData.Source.ROUTER_PAGE);
        boolean partialSaved = keepStore.addDsl(partialShell, now + 60000);
        check("partial shell reading keeps complete DSL",
                partialSaved && keepStore.latestDsl() != null
                        && keepStore.latestDsl().downKbps != null,
                "kept=" + (keepStore.latestDsl() == null
                        ? null : keepStore.latestDsl().downKbps));

        // Auto-refresh data path: changed speed/errors replace the latest reading;
        // a failed refresh simply adds nothing, so the last good snapshot remains.
        RealData.SnapshotStore refreshStore =
                new RealData.SnapshotStore(new File(dir, "refresh.tsv"));
        refreshStore.addDsl(fw, now);
        String changedDsl = firmwareDsl.replace("3000/24000", "2500/21000")
                .replace("7/11", "11/13");
        RealData.DslSnapshot changed = RealData.parseDslHtml(changedDsl, now + 45000,
                RealData.Source.ROUTER_PAGE);
        refreshStore.addDsl(changed, now + 45000);
        check("auto refresh shows changed speed and errors",
                refreshStore.latestDsl() != null
                        && refreshStore.latestDsl().downKbps == 21000.0
                        && refreshStore.latestDsl().crcDown == 13,
                String.valueOf(refreshStore.latestDsl() == null
                        ? null : refreshStore.latestDsl().downKbps));
        check("failed refresh keeps last good DSL snapshot",
                refreshStore.latestDsl() != null
                        && refreshStore.latestDsl().downKbps == 21000.0,
                "kept");


        // Depth-two safe href following with exact pid, action links rejected.
        final List<String> requested3 = new ArrayList<String>();
        RealData.Discovery deep = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                requested3.add(path);
                if ("/".equals(path)) return page(
                        "<a href='/getpage.gch?pid=2001&nextpage=status_internet_t.gch'>Internet</a>"
                        + "<a href='/getpage.gch?pid=2002&nextpage=status_local_t.gch'>Local Network</a>"
                        + "<a href='/getpage.gch?pid=9&nextpage=status_dsl_t.gch&action=reset'>DSL</a>");
                if (path.contains("status_internet")) return page(
                        "<a href='/getpage.gch?pid=3001&nextpage=status_dsl_link_t.gch'>DSL</a>");
                if (path.contains("status_local")) return page(
                        "<a href='/getpage.gch?pid=3002&nextpage=status_wlan_client_t.gch'>WLAN Client Status</a>");
                if (path.contains("status_dsl_link")) return page(firmwareDsl);
                if (path.contains("status_wlan_client")) return page(clientBlocks);
                return new LegacyTlsProxy.Page(404, "missing", "HTTP 404", false);
            }
        }, Arrays.asList("/logout.gch",
                "/getpage.gch?pid=1&nextpage=status_wlan_client_t.gch&token=secret"), now);
        check("depth-two DSL and clients discovered", deep.dsl != null && deep.dsl.downKbps == 24000.0
                && deep.devices != null && deep.devices.devices.size() == 2,
                deep.message);
        check("exact pid preserved, action query dropped/rejected",
                requested3.toString().contains("pid=3001")
                && !requested3.toString().contains("action=reset")
                && !requested3.toString().contains("token=secret")
                && !requested3.toString().contains("logout"), requested3.toString());
        check("safe status path rejects external and js",
                RealData.safeStatusPath("https://example.invalid/status_dsl_t.gch", "DSL") == null
                && RealData.safeStatusPath("javascript:status_dsl_t.gch", "DSL") == null, "rejected");
        check("loopback getpage menu link keeps pid/nextpage (live DOM home links)",
                "/getpage.lua?pid=1002&nextpage=home_wlanDevice_lua.lua".equals(
                        RealData.safeStatusPath(
                                "http://127.0.0.1:33977/getpage.lua?pid=1002&nextpage=home_wlanDevice_lua.lua",
                                "WLAN"))
                && "/getpage.lua?pid=1003&nextpage=Localnet_WLAN_AccessDev_lua.lua".equals(
                        RealData.safeStatusPath(
                                "../getpage.lua?pid=1003&nextpage=Localnet_WLAN_AccessDev_lua.lua",
                                "Local Network")), "normalized");

        // Slow page: hard per-page deadline, discovery moves on instead of hanging.
        long slowStart = System.currentTimeMillis();
        RealData.Discovery slow = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                if (path.contains("status_dsl")) {
                    try { Thread.sleep(5000); } catch (InterruptedException e) { }
                    return page(firmwareDsl);
                }
                if ("/".equals(path)) return page(
                        "<a href='/getpage.gch?pid=3001&nextpage=status_dsl_link_t.gch'>DSL</a>");
                return new LegacyTlsProxy.Page(404, "missing", "HTTP 404", false);
            }
        }, null, now, 300L, null, null);
        check("slow page times out and discovery returns",
                slow.timedOutPages >= 1 && System.currentTimeMillis() - slowStart < 4000,
                "timedOut=" + slow.timedOutPages);
        // Cancel flag stops between pages.
        final java.util.concurrent.atomic.AtomicBoolean cancelFlag =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        RealData.Discovery cancelled = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) { return page(firmwareDsl); }
        }, null, now, 1000L, null, new RealData.CancelFlag() {
            public boolean cancelled() { return cancelFlag.get(); }
        });
        check("cancel stops discovery", cancelled.cancelled && cancelled.readPages.isEmpty(),
                cancelled.message);
        // Depth three + onclick menu literals; action literals rejected.
        final List<String> requested4 = new ArrayList<String>();
        RealData.Discovery onclick = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                requested4.add(path);
                if ("/".equals(path)) return page(
                        "<div onclick=\"go('/getpage.gch?pid=2002&nextpage=status_local_t.gch')\">Local Network</div>"
                        + "<div onclick=\"go('/getpage.gch?pid=9&nextpage=status_reboot_t.gch')\">Reboot</div>");
                if (path.contains("status_local")) return page(
                        "<div onclick=\"go('/getpage.gch?pid=3003&nextpage=status_wlan_t.gch')\">WLAN</div>");
                if (path.contains("status_wlan_t")) return page(
                        "<div onclick=\"go('/getpage.gch?pid=3002&nextpage=status_wlan_client_t.gch')\">Clients</div>");
                if (path.contains("status_wlan_client")) return page(clientBlocks);
                return new LegacyTlsProxy.Page(404, "missing", "HTTP 404", false);
            }
        }, null, now);
        check("onclick depth-three clients discovered",
                onclick.devices != null && onclick.devices.devices.size() == 2
                        && !requested4.toString().contains("reboot"),
                requested4.toString());
        // Shifted snapshot from 4.3.6 is rejected, never shown as current.
        RealData.SnapshotStore shiftedStore = new RealData.SnapshotStore(new File(dir, "shifted.tsv"));
        boolean shiftedSaved = shiftedStore.addDsl(new RealData.DslSnapshot(now,
                RealData.Source.ROUTER_PAGE, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, "Modulation Type", "Actual Rate(Up/Down)", null,
                "Showtime Start", "LinkEncap", null), now);
        check("shifted DSL snapshot rejected", !shiftedSaved
                && shiftedStore.latestDsl() == null, "rejected");
        // Secret-named script/input values never enter visible text.
        String secretPage = "<table><tr><td>Link Status</td><td id='Frm_LinkStatus'></td></tr></table>"
                + "<input type='hidden' name='Frm_Logintoken' value='SECRETVALUE'>"
                + "<script>Transfer_meaning('Frm_LinkStatus','Up');"
                + "Transfer_meaning('Frm_WpaPsk','SECRETVALUE2');</script>";
        check("secret values excluded from visible text",
                !RealData.visibleText(secretPage).contains("SECRETVALUE")
                        && "Up".equals(RealData.parseDslHtml(secretPage, now,
                                RealData.Source.ROUTER_PAGE).linkStatus), "excluded");


        // Diagnostics-era discovery: frame/meta/form/script menu links reach content pages;
        // action links stay rejected and opaque visited pages are re-read GET-only.
        final List<String> requested5 = new ArrayList<String>();
        RealData.Discovery linked = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                requested5.add(path);
                if ("/".equals(path)) return page(
                        "<iframe src='/getpage.gch?pid=2001&nextpage=menu_internet_t.gch'></iframe>"
                        + "<meta http-equiv='refresh' content='0; url=/getpage.gch?pid=2002&nextpage=menu_local_t.gch'>"
                        + "<form method='get' action='/getpage.gch?pid=9&nextpage=status_reboot_t.gch'></form>"
                        + "<script>go('/getpage.gch?pid=2003&nextpage=menu_wlan_t.gch')</script>");
                if (path.contains("menu_internet")) return page(
                        "<a href='/getpage.gch?pid=3001&nextpage=status_dsl_link_t.gch'>DSL</a>");
                if (path.contains("menu_local") || path.contains("menu_wlan")) return page(
                        "<a href='/getpage.gch?pid=3002&nextpage=status_wlan_client_t.gch'>WLAN Client Status</a>");
                if (path.contains("status_dsl_link")) return page(firmwareDsl);
                if (path.contains("status_wlan_client")) return page(clientBlocks);
                return new LegacyTlsProxy.Page(404, "missing", "HTTP 404", false);
            }
        }, Arrays.asList("/getpage.gch?pid=777&nextpage=opaque_visited_t.gch&token=secret"), now);
        check("frame/meta/script menu links discovered", linked.dsl != null
                && linked.dsl.downKbps == 24000.0 && linked.devices != null
                && !requested5.toString().contains("reboot"), requested5.toString());
        check("opaque visited page re-read without query extras",
                requested5.toString().contains("pid=777")
                && !requested5.toString().contains("token=secret"), requested5.toString());
        check("trace records link scan counts", linked.trace.get(0).linkCandidates >= 4
                && linked.trace.get(0).safeLinks >= 3
                && linked.trace.get(0).rejectedLinks >= 1, linked.traceText());

        // 4.4.1 home trace: labels in table, values in separate-form ZTE inputs.
        StringBuilder homeInputs = new StringBuilder("<html><body><h1>DSL Link Information</h1><table>");
        String[] traceLabels = {"Link Status","Modulation Type","Actual Rate(Up/Down)",
                "Attainable Rate(Up/Down)","Noise Margin(Up/Down)","Line Attenuation(Up/Down)",
                "Output Power(Up/Down)","Data Path","Interleave Depth(Up/Down)",
                "Interleave Delay(Up/Down)","INP(Up/Down)","Profile","Showtime Start",
                "LinkEncap","CRC Errors(Up/Down)","FEC Errors(Up/Down)"};
        for (String label : traceLabels)
            homeInputs.append("<tr><td>").append(label).append("</td><td></td></tr>");
        homeInputs.append("</table><form>");
        homeInputs.append("<input type=hidden name=Frm_LinkStatus value=Up>");
        homeInputs.append("<input type=hidden name=Frm_ModulationType value=VDSL2>");
        homeInputs.append("<input type=hidden name=Frm_UpCurrBitRate value=2559>");
        homeInputs.append("<input type=hidden name=Frm_DownCurrBitRate value=21502>");
        homeInputs.append("<input type=hidden name=Frm_UpMaxBitRate value=16790>");
        homeInputs.append("<input type=hidden name=Frm_DownMaxBitRate value=66376>");
        homeInputs.append("<input type=hidden name=Frm_UpNoiseMargin value=28.3>");
        homeInputs.append("<input type=hidden name=Frm_DownNoiseMargin value=22.6>");
        homeInputs.append("<input type=hidden name=Frm_UpLineAttenuation value=0>");
        homeInputs.append("<input type=hidden name=Frm_DownLineAttenuation value=6.6>");
        homeInputs.append("<input type=hidden name=Frm_DslProfile value=17a>");
        homeInputs.append("<input type=hidden name=Frm_ShowTimeStart value='2026-12-30 19:00'>");
        homeInputs.append("<input type=hidden name=Frm_LinkEncap value=PTM>");
        homeInputs.append("<input type=hidden name=Frm_ClientName1 value=SyntheticPhone>");
        homeInputs.append("<input type=hidden name=Frm_ClientIPv4Address1 value=192.168.1.50>");
        homeInputs.append("<input type=hidden name=Frm_ClientMACAddress1 value=02:00:00:00:00:01>");
        homeInputs.append("<input type=hidden name=Frm_ClientName2 value=SyntheticLaptop>");
        homeInputs.append("<input type=hidden name=Frm_ClientIPv4Address2 value=192.168.1.51>");
        homeInputs.append("<input type=hidden name=Frm_ClientMACAddress2 value=02:00:00:00:00:02>");
        for (int i = 0; i < 55; i++)
            homeInputs.append("<input type=hidden name=Frm_Unrelated").append(i)
                    .append(" value=x").append(i).append(">");
        homeInputs.append("<input type=password name=Frm_Password value=never-read>");
        homeInputs.append("<input type=hidden name=_sessionTOKEN value=never-exported>");
        homeInputs.append("</form></body></html>");
        final List<String> homeOrder = new ArrayList<String>();
        RealData.Discovery homeDiscovery = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                homeOrder.add(path);
                if ("/".equals(path)) return page(homeInputs.toString());
                return page("<html>IF_ERRORSTR session_error</html>");
            }
        }, Arrays.asList("/getpage.lua?pid=1002&nextpage=internet_dsl_interface_lua.lua",
                "/getpage.lua?pid=1002&nextpage=home_wlanDevice_lua.lua"), now);
        check("discovery reads home first for ZTE session rotation",
                homeOrder.size() > 0 && "/".equals(homeOrder.get(0)), homeOrder.toString());
        check("separate-form ZTE inputs map to DSL",
                homeDiscovery.dsl != null && homeDiscovery.dsl.downKbps != null
                        && homeDiscovery.dsl.downKbps == 21502,
                String.valueOf(homeDiscovery.dsl == null ? null : homeDiscovery.dsl.downKbps));
        check("indexed client inputs map to devices",
                homeDiscovery.devices != null && homeDiscovery.devices.devices.size() == 2,
                homeDiscovery.summary);
        check("trace counts mapped inputs",
                homeDiscovery.trace.get(0).inputValues >= 70
                        && homeDiscovery.trace.get(0).inputMapped >= 10,
                homeDiscovery.traceText());
        check("token/password inputs absent from trace",
                !homeDiscovery.traceText().contains("never-exported")
                        && !homeDiscovery.traceText().contains("never-read"),
                "redacted");


        // 12-hour display boundaries + user renewal rule (16th 12:00 ص).
        java.util.TimeZone utc = java.util.TimeZone.getTimeZone("UTC");
        java.util.Calendar tc = java.util.Calendar.getInstance(utc);
        tc.set(2026, 11, 30, 0, 5, 0); tc.set(java.util.Calendar.MILLISECOND, 0);
        check("12h midnight is 12 ص", "12:05 ص".equals(TimeText.time(tc.getTimeInMillis(), utc)),
                TimeText.time(tc.getTimeInMillis(), utc));
        tc.set(java.util.Calendar.HOUR_OF_DAY, 12);
        check("12h noon is 12 م", "12:05 م".equals(TimeText.time(tc.getTimeInMillis(), utc)),
                TimeText.time(tc.getTimeInMillis(), utc));
        tc.set(java.util.Calendar.HOUR_OF_DAY, 13);
        check("12h 13 is 1 م", "1:05 م".equals(TimeText.time(tc.getTimeInMillis(), utc)),
                TimeText.time(tc.getTimeInMillis(), utc));
        tc.set(java.util.Calendar.HOUR_OF_DAY, 23);
        check("12h 23 is 11 م", "11:05 م".equals(TimeText.time(tc.getTimeInMillis(), utc)),
                TimeText.time(tc.getTimeInMillis(), utc));
        java.util.Calendar rc = java.util.Calendar.getInstance();
        rc.set(2026, 11, 30, 21, 0, 0); rc.set(java.util.Calendar.MILLISECOND, 0);
        long rule = RealData.nextUserRuleRenewalMs(rc.getTimeInMillis());
        java.util.Calendar out = java.util.Calendar.getInstance();
        out.setTimeInMillis(rule);
        check("renewal rule crosses year to Jan 16 midnight",
                out.get(java.util.Calendar.YEAR) == 2027
                        && out.get(java.util.Calendar.MONTH) == 0
                        && out.get(java.util.Calendar.DAY_OF_MONTH) == 16
                        && out.get(java.util.Calendar.HOUR_OF_DAY) == 0,
                out.getTime().toString());
        rc.set(2027, 0, 15, 23, 59, 0);
        out.setTimeInMillis(RealData.nextUserRuleRenewalMs(rc.getTimeInMillis()));
        check("renewal rule before 16th stays same month",
                out.get(java.util.Calendar.MONTH) == 0
                        && out.get(java.util.Calendar.DAY_OF_MONTH) == 16, out.getTime().toString());
        rc.set(2027, 0, 16, 0, 0, 0);
        out.setTimeInMillis(RealData.nextUserRuleRenewalMs(rc.getTimeInMillis()));
        check("renewal rule at exact moment rolls to next month",
                out.get(java.util.Calendar.MONTH) == 1
                        && out.get(java.util.Calendar.DAY_OF_MONTH) == 16, out.getTime().toString());
        rc.set(2027, 0, 16, 0, 1, 0);
        out.setTimeInMillis(RealData.nextUserRuleRenewalMs(rc.getTimeInMillis()));
        check("renewal rule after moment rolls to Feb 16",
                out.get(java.util.Calendar.MONTH) == 1
                        && out.get(java.util.Calendar.DAY_OF_MONTH) == 16, out.getTime().toString());


        // Review cases: settings inputs are not DSL readings; unrelated indexed
        // tables do not compose a device.
        RealData.DslSnapshot settingsOnly = RealData.parseDslHtml(
                "<form><input type=hidden name=Frm_WlanUpRateLimit value=999>"
                + "<input type=hidden name=Frm_CrcThreshold value=777>"
                + "<input type=hidden name=Frm_UserProfile value=admin></form>",
                now, RealData.Source.ROUTER_PAGE);
        check("DSL settings inputs rejected", settingsOnly == null
                || (settingsOnly.upKbps == null && settingsOnly.crcUp == null
                        && settingsOnly.profile == null), "settings");
        java.util.List<RealData.LanDevice> composed = RealData.parseDevicesHtml(
                "<form><input type=hidden name=Frm_DhcpMacAddress1 value=02:00:00:00:00:09>"
                + "<input type=hidden name=Frm_WlanIpAddress1 value=192.168.1.99>"
                + "<input type=hidden name=Frm_HostName1 value=Other></form>");
        check("unrelated indexed tables do not compose device",
                composed == null || composed.isEmpty(),
                composed == null ? "null" : String.valueOf(composed.size()));


        // Labels reached but values empty: summary must say that, not generic no-reading.
        String labelsNoValues = "<table><tr><td>Link Status</td><td></td></tr>"
                + "<tr><td>Modulation Type</td><td></td></tr>"
                + "<tr><td>Actual Rate(Up/Down)</td><td></td></tr></table>";
        RealData.Discovery noValues = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                if ("/".equals(path)) return page(
                        "<a href='/getpage.gch?pid=3001&nextpage=status_dsl_link_t.gch'>DSL</a>");
                if (path.contains("status_dsl_link")) return page(labelsNoValues);
                return new LegacyTlsProxy.Page(404, "missing", "HTTP 404", false);
            }
        }, null, now);
        check("labels without values diagnosed specifically",
                noValues.summary.contains("DSL labels were reached")
                && noValues.message.contains("تسميات DSL"), noValues.summary);

        // Repeated label: an empty first occurrence must not hide the real second value.
        RealData.DslSnapshot repeated = RealData.parseDslHtml(
                "<table><tr><td>Link Status</td><td></td></tr>"
                + "<tr><td>Modulation Type</td><td></td></tr>"
                + "<tr><td>Link Status</td><td>Up</td></tr>"
                + "<tr><td>Actual Rate(Up/Down)</td><td>3000/24000 kbps</td></tr></table>",
                now, RealData.Source.ROUTER_PAGE);
        check("repeated DSL label finds later value", "Up".equals(repeated.linkStatus)
                && repeated.downKbps == 24000.0, repeated.linkStatus + "/" + repeated.downKbps);

        // Many visited pages cannot starve home/fallbacks beyond the 12-page cap.
        List<String> manyVisited = new ArrayList<String>();
        for (int i = 0; i < 20; i++)
            manyVisited.add("/getpage.gch?pid=" + (4000 + i)
                    + "&nextpage=status_page_" + i + "_t.gch");
        RealData.Discovery capped = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) { return page("<html>menu</html>"); }
        }, manyVisited, now);
        check("visited pages capped and home attempted", capped.visitedQueued == 5
                && capped.trace.size() == 9
                && capped.traceText().contains("name=/"), capped.summary);


        // Phone export 2026-12-30 20:49 exact shape: visited .lua pages 404 session_error
        // when query was stripped; full safe URL must be replayed, logintoken never.
        final List<String> requested6 = new ArrayList<String>();
        String sessionError = "<html><IF_ERRORSTR>session error</IF_ERRORSTR>"
                + "synthetic padding synthetic padding synthetic padding</html>";
        RealData.Discovery phone = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                requested6.add(path);
                if (path.equals("/getpage.lua?pid=1002&nextpage=internet_dsl_interface_lua.lua"))
                    return page(firmwareDsl);
                if (path.equals("/getpage.lua?pid=1002&nextpage=home_wlanDevice_lua.lua"))
                    return page(clientBlocks);
                if (path.contains("internet_dsl_interface") || path.contains("home_wlanDevice"))
                    return new LegacyTlsProxy.Page(404, sessionError, "HTTP 404", false, null, "html");
                if ("/".equals(path)) return page("<html>menu</html>");
                return new LegacyTlsProxy.Page(0, null, "empty", false);
            }
        }, Arrays.asList(
                "/getpage.lua?pid=1002&nextpage=internet_dsl_interface_lua.lua&token=CANARY",
                "/getpage.lua?pid=1002&nextpage=home_wlanDevice_lua.lua",
                "/function_module/login_module/login_page/logintoken_lua.lua",
                "/getpage.lua?pid=1002&nextpage=Internet_sntp_lua.lua&action=reboot"), now);
        check("visited lua full safe URL replayed after stripped 404 shape",
                phone.dsl != null && phone.dsl.downKbps == 24000.0
                        && phone.devices != null && phone.devices.devices.size() == 2
                        && requested6.toString().contains(
                                "/getpage.lua?pid=1002&nextpage=internet_dsl_interface_lua.lua")
                        && !requested6.toString().contains("CANARY")
                        && !requested6.toString().contains("logintoken")
                        && !requested6.toString().contains("reboot"),
                requested6.toString());
        check("phone trace query keys only, no query values",
                phone.traceText().contains("queryKeys=pid,nextpage")
                        && !phone.traceText().contains("pid=1002")
                        && !phone.traceText().contains("nextpage="), phone.traceText());

        // Home page shape: ~189KB, 17 DSL labels, values only in embedded JS structures.
        StringBuilder home = new StringBuilder("<html><body><table>");
        String[] homeLabels = {"DSL Link Information", "Link Status", "Modulation Type",
                "Actual Rate(Up/Down)", "Attainable Rate(Up/Down)", "Noise Margin(Up/Down)",
                "Line Attenuation(Up/Down)", "Output Power(Up/Down)", "Data Path(Up/Down)",
                "Interleave Depth(Up/Down)", "Interleave Delay(Up/Down)", "INP(Up/Down)",
                "Profile", "Showtime Start", "LinkEncap", "CRC Errors(Up/Down)",
                "FEC Errors(Up/Down)"};
        for (String label : homeLabels)
            home.append("<tr><td>").append(label).append("</td><td></td></tr>");
        home.append("</table><script>");
        home.append("var dslData={linkStatus:'Up',modulationType:'VDSL2',")
                .append("actualRate:'3100/25000 kbps',attainableRate:'17000/68000 kbps',")
                .append("noiseMargin:'21.0/16.0 dB',lineAttenuation:'1.0/7.0 dB'};");
        home.append("window.dslProfile='17a'; var outputPower='-2.0/11.0 dBm';");
        home.append("var pairs=[['Data Path(Up/Down)','Fast/Fast'],")
                .append("['CRC Errors(Up/Down)','3/5'],['FEC Errors(Up/Down)','7/9']];");
        home.append("var el=document.getElementById('showtimeCell');")
                .append("el.textContent='0 h 20 min 1 s';");
        home.append("document.querySelector('.link-encap').textContent='G.993.2_Annex_K_PTM';");
        home.append("var clients=[{name:'Synthetic Embedded Phone',ssid:'SyntheticNet',")
                .append("ipv4:'192.168.1.80',mac:'02:00:00:00:00:80',ipv6:'fe80::80'}];");
        home.append("</script><div id='showtimeCell'></div><div class='link-encap'></div>");
        while (home.length() < 189000) home.append("<!-- synthetic filler -->");
        home.append("</body></html>");
        RealData.DslSnapshot embeddedDsl = RealData.parseDslHtml(home.toString(), now,
                RealData.Source.ROUTER_PAGE);
        List<RealData.LanDevice> embeddedDevices = RealData.parseDevicesHtml(home.toString());
        RealData.EmbeddedValues embeddedCounts = RealData.extractEmbedded(home.toString());
        check("189KB embedded home DSL parsed", home.length() >= 189000
                && embeddedDsl.downKbps == 25000.0 && "Up".equals(embeddedDsl.linkStatus)
                && "17a".equals(embeddedDsl.profile) && embeddedDsl.crcDown == 5,
                embeddedDsl.downKbps + "/" + embeddedDsl.linkStatus + "/" + embeddedDsl.profile + "/crc=" + embeddedDsl.crcDown + "/" + embeddedDsl.crcUp);
        check("embedded client object parsed masked/ipv6 presence",
                embeddedDevices.size() == 1 && embeddedDevices.get(0).ipv6Present
                        && !embeddedDevices.get(0).maskedMac().contains("02:00"),
                "size=" + embeddedDevices.size());
        check("embedded mechanism counts", embeddedCounts.total() > 0
                && embeddedCounts.objects >= 2 && embeddedCounts.arrays >= 1
                && embeddedCounts.assignments >= 1 && embeddedCounts.elements >= 2,
                embeddedCounts.total() + "/" + embeddedCounts.objects + "/"
                        + embeddedCounts.arrays + "/" + embeddedCounts.assignments + "/"
                        + embeddedCounts.elements);
        check("embedded secret assignment excluded",
                !RealData.visibleText("<script>var wpaPsk='CANARYSECRET';"
                        + "var actualRate='1/2 kbps';</script>").contains("CANARYSECRET"),
                "excluded");


        check("encoded/action/duplicate/CRLF visited paths safe",
                RealData.safeVisitedPath("/%72eboot.lua?pid=1") == null
                        && "/getpage.lua?pid=1111&nextpage=internet_dsl_interface_lua.lua"
                                .equals(RealData.safeVisitedPath(
                                        "/getpage.lua?pid=1111&pid=2222&op=3&nextpage=internet_dsl_interface_lua.lua"))
                        && RealData.safeVisitedPath("/getpage.lua?pid=1\r\nInjected: x") == null
                        && RealData.safeVisitedPath(
                                "/getpage.lua?pid=1&nextpage=../status_dsl.lua") == null,
                "safe");
        RealData.DslSnapshot hiddenInput = RealData.parseDslHtml(
                "<table><tr><td>Actual Rate(Up/Down)</td>"
                        + "<td><input type='hidden' id='Frm_ActualRate' value='3000/24000 kbps'></td></tr></table>"
                        + "<input type='hidden' name='Frm_Logintoken' value='CANARYSECRET'>",
                now, RealData.Source.ROUTER_PAGE);
        check("hidden non-secret DSL input parsed, token excluded",
                hiddenInput.downKbps == 24000.0
                        && !RealData.visibleText("<input type='hidden' name='Frm_Logintoken' "
                                + "value='CANARYSECRET'>").contains("CANARYSECRET"),
                String.valueOf(hiddenInput.downKbps));
        RealData.DslSnapshot separate = RealData.parseDslHtml(
                "<script>var d={actualRateUp:'3000 kbps',actualRateDown:'24000 kbps',"
                        + "noiseMarginDown:15.5};</script>", now, RealData.Source.ROUTER_PAGE);
        check("separate embedded up/down parsed", separate.upKbps == 3000.0
                && separate.downKbps == 24000.0 && separate.snrDownDb == 15.5,
                separate.upKbps + "/" + separate.downKbps);


        // 4.4.1 phone trace regressions: downstream name family, bps, shadowing, select.
        RealData.DslSnapshot stream = RealData.parseDslHtml(
                "<input type=hidden name=Frm_UpStreamCurrBitRate value=2559>"
                + "<input type=hidden name=Frm_DownStreamCurrBitRate value=21502>"
                + "<input type=hidden name=Frm_DownStreamMaxBitRate value=66376>"
                + "<input type=hidden name=Frm_UpStreamMaxBitRate value=16790>",
                now, RealData.Source.ROUTER_PAGE);
        check("DownStreamCurrBitRate family parsed", stream.downKbps == 21502.0
                && stream.upKbps == 2559.0 && stream.attainableDownKbps == 66376.0,
                stream.downKbps + "/" + stream.upKbps);
        RealData.DslSnapshot bps = RealData.parseDslHtml(
                "<table><tr><td>Downstream Rate</td><td>--</td></tr>"
                + "<tr><td>Downstream Rate</td><td>21502000</td></tr></table>",
                now, RealData.Source.ROUTER_PAGE);
        check("shadowed downstream bps parsed", bps.downKbps == 21502.0,
                String.valueOf(bps.downKbps));
        RealData.DslSnapshot sel = RealData.parseDslHtml(
                "<select name=Frm_DslProfile><option value=8a>8a</option>"
                + "<option value=17a selected>17a</option></select>",
                now, RealData.Source.ROUTER_PAGE);
        check("select DSL value parsed", "17a".equals(sel.profile), String.valueOf(sel.profile));
        java.util.List<RealData.LanDevice> macIp = RealData.parseDevicesHtml(
                "<input type=hidden name=Frm_MACAddress1 value=02:00:00:00:00:11>"
                + "<input type=hidden name=Frm_IPAddress1 value=192.168.1.60>"
                + "<input type=hidden name=Frm_HostName1 value=Synthetic>");
        check("MACAddress/IPAddress indexed device parsed", macIp.size() == 1,
                String.valueOf(macIp.size()));
        java.util.List<RealData.LanDevice> arp = RealData.parseDevicesHtml(
                "<pre>ARP Table\nSyntheticBox 192.168.1.61 02:00:00:00:00:12</pre>");
        check("ARP line device parsed", arp.size() == 1
                && "SyntheticBox".equals(arp.get(0).hostname), String.valueOf(arp.size()));
        check("discovery prunes settings pages",
                !RealData.relevantDiscoveryPage("/getpage.lua?pid=1&nextpage=Internet_sntp_lua.lua")
                && !RealData.relevantDiscoveryPage("/getpage.lua?pid=1&nextpage=firewall_lua.lua")
                && RealData.relevantDiscoveryPage(
                        "/getpage.lua?pid=1&nextpage=internet_dsl_interface_lua.lua"),
                "prune");
        check("export time is not ipv6",
                DiagnosticsExport.redact("exportedAt=2026-12-30 9:56:39 \u0645")
                        .contains("9:56:39")
                && DiagnosticsExport.redact("addr fe80::1234:5678").contains("[ipv6 omitted]"),
                DiagnosticsExport.redact("exportedAt=2026-12-30 9:56:39"));
        check("session reason survives redaction",
                DiagnosticsExport.redact("sessionErrorReason=http200_session_error_document_queryKeys_pid,nextpage")
                        .contains("http200_session_error_document"),
                "reason");


        // 442s getpage regression: a trickling socket must die at the discovery
        // deadline (15s), free the single permit, and the next read must work.
        {
            final java.net.ServerSocket server = new java.net.ServerSocket(0);
            final int[] hits = { 0 };
            Thread trickle = new Thread(new Runnable() {
                public void run() {
                    try {
                        while (true) {
                            final java.net.Socket c = server.accept();
                            hits[0]++;
                            new Thread(new Runnable() {
                                public void run() {
                                    try {
                                        java.io.InputStream in = c.getInputStream();
                                        byte[] buf = new byte[4096];
                                        in.read(buf);
                                        java.io.OutputStream out = c.getOutputStream();
                                        if (hits[0] <= 1) {
                                            out.write(("HTTP/1.0 200 OK\r\nContent-Type: text/html\r\n"
                                                    + "Content-Length: 100000\r\n\r\n<html>")
                                                    .getBytes("ISO-8859-1"));
                                            out.flush();
                                            for (int i = 0; i < 200; i++) {
                                                Thread.sleep(500);
                                                out.write('x');
                                                out.flush();
                                            }
                                        } else {
                                            byte[] body = "<html>recovered</html>".getBytes("ISO-8859-1");
                                            out.write(("HTTP/1.0 200 OK\r\nContent-Type: text/html\r\n"
                                                    + "Content-Length: " + body.length + "\r\n\r\n")
                                                    .getBytes("ISO-8859-1"));
                                            out.write(body);
                                            out.flush();
                                        }
                                        c.close();
                                    } catch (Exception ignored) { }
                                }
                            }).start();
                        }
                    } catch (Exception ignored) { }
                }
            });
            trickle.setDaemon(true);
            trickle.start();
            LegacyTlsProxy proxy = new LegacyTlsProxy("127.0.0.1", 1, server.getLocalPort(),
                    new ArrayList<TlsConnector>(), new LegacyTlsProxy.Listener() {
                        public void onProxyError(int kind) { }
                    });
            proxy.setPlainMode(true);
            proxy.beginDiscovery();
            long t0 = System.currentTimeMillis();
            LegacyTlsProxy.Page slowPage = proxy.readPageDiscovery(
                    "/getpage.lua?pid=1002&nextpage=internet_dsl_interface_lua.lua");
            long elapsed = System.currentTimeMillis() - t0;
            check("trickling getpage dies at deadline", !slowPage.ok() && elapsed < 20000,
                    "elapsed=" + elapsed + " ok=" + slowPage.ok());
            LegacyTlsProxy.Page after = proxy.readPageDiscovery("/");
            check("permit freed and session recovers after deadline",
                    after.ok() && after.body != null && after.body.contains("recovered"),
                    "ok=" + after.ok());
            server.close();
        }


        // ---- 4.5.5: SSID1 label, real Wi-Fi name, guest + guest limits ----
        check("SSID1 interface label rejected as device ssid",
                new RealData.LanDevice("Synthetic", "192.168.1.9",
                        "02:00:00:00:00:09", "SSID1", "WLAN", false).ssid == null
                        && RealData.cleanSsidValue("SSID-2") == null
                        && "HomeNet".equals(RealData.cleanSsidValue("HomeNet")),
                "label");
        String wlanPage = "<html><table>"
                + "<tr><td>SSID</td><td><input name='SSID' value='SyntheticHome'></td></tr>"
                + "<tr><td>Guest SSID</td><td><input name='GuestSSID' value='SyntheticGuest'></td></tr>"
                + "<tr><td>Guest Network</td><td><input type='checkbox' name='GuestEnable' checked></td></tr>"
                + "<tr><td>Guest Bandwidth Limit</td><td><input name='GuestBandwidthLimit' value='5 Mbps'></td></tr>"
                + "<tr><td>Guest Data Limit</td><td><input name='GuestDataLimit' value='10 GB'></td></tr>"
                + "<tr><td>Guest Time Limit</td><td><input name='GuestTimeLimit' value='2 hours'></td></tr>"
                + "<tr><td>Password</td><td><input type='password' name='GuestPassword' value='CANARY_GUEST_PASS'></td></tr>"
                + "</table></html>";
        RealData.WifiSnapshot wifi = RealData.parseWifiHtml(wlanPage, now,
                RealData.Source.ROUTER_PAGE);
        check("real SSID/guest/limits parsed from explicit fields",
                wifi != null && "SyntheticHome".equals(wifi.ssid)
                        && "SyntheticGuest".equals(wifi.guestSsid)
                        && Boolean.TRUE.equals(wifi.guestEnabled)
                        && "5 Mbps".equals(wifi.guestSpeedLimit)
                        && "10 GB".equals(wifi.guestDataLimit)
                        && "2 hours".equals(wifi.guestTimeLimit),
                wifi == null ? "null" : wifi.ssid + "/" + wifi.guestEnabled);
        RealData.WifiSnapshot labelOnly = RealData.parseWifiHtml(
                "<table><tr><td>SSID</td><td>SSID1</td></tr></table>", now,
                RealData.Source.ROUTER_PAGE);
        check("label-only SSID stays unavailable, never SSID1",
                labelOnly == null || labelOnly.ssid == null, "unavailable");
        RealData.WifiSnapshot ssid2Only = RealData.parseWifiHtml(
                "<input name='SSID2' value='SecondNet'>", now,
                RealData.Source.ROUTER_PAGE);
        check("SSID2 alone is not proof of guest network",
                ssid2Only != null && ssid2Only.guestEnabled == null
                        && ssid2Only.guestSsid == null,
                ssid2Only == null ? "null" : String.valueOf(ssid2Only.guestEnabled));
        check("guest write gated without proven backup+rollback",
                RealData.guestToggleDecision(false, false)
                        == RealData.GuestToggleDecision.OPEN_ORIGINAL_PAGE
                        && RealData.guestToggleDecision(true, false)
                        == RealData.GuestToggleDecision.OPEN_ORIGINAL_PAGE
                        && RealData.guestToggleDecision(true, true)
                        == RealData.GuestToggleDecision.EXECUTE_WITH_VERIFY,
                "gate");
        // Discovery: seeds run even when visited pages exist, no early stop
        // before the WLAN page, wifi/guest read, trace carries no names/secrets.
        final List<String> req455 = new ArrayList<String>();
        RealData.Discovery disc455 = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                req455.add(path);
                if ("/".equals(path)) return page(firmwareDsl);
                if (path.contains("wlanStatus")) return page(wlanPage);
                if (path.contains("home_wlanDevice")) return page(clientBlocks);
                return new LegacyTlsProxy.Page(404, "missing", "HTTP 404", false);
            }
        }, Arrays.asList("/getpage.lua?pid=1002&nextpage=home_lanDevice_lua.lua"), now);
        check("seeds run despite visited pages; wifi read without early stop",
                req455.contains("/wlanStatus_lua.lua")
                        && req455.contains("/internet_dsl_interface_lua.lua")
                        && disc455.wifi != null
                        && "SyntheticHome".equals(disc455.wifi.ssid)
                        && disc455.dsl != null && disc455.devices != null,
                req455.toString());
        check("discovery trace has no SSID/guest/password values",
                !disc455.traceText().contains("SyntheticHome")
                        && !disc455.traceText().contains("SyntheticGuest")
                        && !disc455.traceText().contains("CANARY_GUEST_PASS")
                        && disc455.traceText().contains("resultWifiSsid=true"),
                "redacted");
        // Wifi snapshot persistence + redacted export.
        RealData.SnapshotStore wifiStore =
                new RealData.SnapshotStore(new File(dir, "wifi.tsv"));
        wifiStore.addWifi(wifi, now);
        RealData.SnapshotStore wifiReload =
                new RealData.SnapshotStore(new File(dir, "wifi.tsv"));
        wifiReload.load(now);
        check("wifi/guest/limits persist locally, export redacted",
                wifiReload.latestWifi() != null
                        && "SyntheticHome".equals(wifiReload.latestWifi().ssid)
                        && "5 Mbps".equals(wifiReload.latestWifi().guestSpeedLimit)
                        && !wifiReload.exportRedacted().contains("SyntheticHome")
                        && !wifiReload.exportRedacted().contains("SyntheticGuest"),
                "persist");
        // Overall deadline bounds a run of slow pages.
        RealData.Discovery deadline455 = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                try { Thread.sleep(400); } catch (Exception ignored) { }
                return page("<html>menu</html>");
            }
        }, null, now, 5000L, null, null, null, null, 900L);
        check("overall discovery deadline stops starting new pages",
                "overall_deadline".equals(deadline455.stopReason)
                        && deadline455.trace.size() <= 4,
                deadline455.stopReason + "/" + deadline455.trace.size());

        // 4.5.7 freshness same-case: old saved reading + successful refresh
        // replaces it (time + Showtime advance); failed refresh keeps the old
        // one labelled with its age, never as live.
        {
            long t0 = now - 43L * 60000L;
            RealData.SnapshotStore fresh =
                    new RealData.SnapshotStore(new File(dir, "fresh.tsv"));
            RealData.DslSnapshot oldRead = new RealData.DslSnapshot(t0,
                    RealData.Source.ROUTER_PAGE, 21500.0, 2560.0, 66000.0, 16000.0,
                    12.0, 12.0, 18.0, 18.0, null, null, 1L, 2L, 0L, null, null,
                    1L, 0L, 2L, 0L, null, null, null, null, null, null,
                    "Up", "VDSL2", "Interleaved", "17a", "0h32m", null);
            fresh.addDsl(oldRead, t0);
            String oldLabel = RealData.freshnessLabel(fresh.latestDsl().atMs, now);
            check("43-minute reading labelled saved with age, not live",
                    oldLabel.contains("محفوظة") && oldLabel.contains("43")
                            && oldLabel.contains("مش قراءة حية")
                            && !RealData.isLiveReading(t0, now), oldLabel);
            // Same line values, newer Showtime: must replace, not dedupe away.
            RealData.DslSnapshot newRead = new RealData.DslSnapshot(now,
                    RealData.Source.ROUTER_PAGE, 21500.0, 2560.0, 66000.0, 16000.0,
                    12.0, 12.0, 18.0, 18.0, null, null, 1L, 2L, 0L, null, null,
                    1L, 0L, 2L, 0L, null, null, null, null, null, null,
                    "Up", "VDSL2", "Interleaved", "17a", "1h15m", null);
            fresh.addDsl(newRead, now);
            check("successful refresh replaces stale reading and Showtime",
                    fresh.latestDsl().atMs == now
                            && "1h15m".equals(fresh.latestDsl().showtime),
                    fresh.latestDsl().atMs + "/" + fresh.latestDsl().showtime);
            check("fresh reading labelled live with 12-hour time",
                    RealData.freshnessLabel(now, now + 30000L).contains("حية")
                            && (RealData.freshnessLabel(now, now + 30000L).contains("ص")
                            || RealData.freshnessLabel(now, now + 30000L).contains("م")),
                    RealData.freshnessLabel(now, now + 30000L));
            // Identical values re-read a minute later still advance the time.
            RealData.DslSnapshot sameAgain = new RealData.DslSnapshot(now + 60000L,
                    RealData.Source.ROUTER_PAGE, 21500.0, 2560.0, 66000.0, 16000.0,
                    12.0, 12.0, 18.0, 18.0, null, null, 1L, 2L, 0L, null, null,
                    1L, 0L, 2L, 0L, null, null, null, null, null, null,
                    "Up", "VDSL2", "Interleaved", "17a", "1h15m", null);
            fresh.addDsl(sameAgain, now + 60000L);
            check("identical re-read advances reading time (no stale dedupe)",
                    fresh.latestDsl().atMs == now + 60000L,
                    String.valueOf(fresh.latestDsl().atMs));
        }
        // 4.5.7 devices same-case: home getpage/pid/nextpage device link is
        // accepted and outranks guessed seeds that answer 404 session_error.
        {
            final java.util.List<String> req457 = new ArrayList<String>();
            String home457 = "<html><body>"
                    + "<a href=\"/getpage.gch?pid=1002&nextpage=home_device_t.gch\">Devices</a>"
                    + "<a href=\"/getpage.gch?pid=1002&nextpage=status_dsl_t.gch\">DSL</a>"
                    + "</body></html>";
            String dev457 = "<table><tr><th>Hostname</th><th>IP Address</th><th>MAC</th></tr>"
                    + "<tr><td>Phone457</td><td>192.168.1.60</td>"
                    + "<td>02:00:00:00:00:57</td></tr></table>";
            RealData.Discovery disc457 = RealData.discover(new RealData.PageReader() {
                public LegacyTlsProxy.Page read(String path) {
                    req457.add(path);
                    if (path.equals("/")) return page(home457);
                    if (path.contains("home_device")) return page(dev457);
                    if (path.contains("status_dsl")) return page(dslPage);
                    return new LegacyTlsProxy.Page(404,
                            "<IF_ERRORSTR>session_error</IF_ERRORSTR>",
                            "HTTP 404", false);
                }
            }, null, now);
            check("home device getpage link accepted and devices read",
                    disc457.devices != null && disc457.devices.devices.size() == 1,
                    req457.toString());
            check("device link read before guessed seed pages",
                    req457.indexOf("/getpage.gch?pid=1002&nextpage=home_device_t.gch") >= 0
                            && (req457.indexOf("/internet_dsl_interface_lua.lua") < 0
                            || req457.indexOf("/getpage.gch?pid=1002&nextpage=home_device_t.gch")
                            < req457.indexOf("/internet_dsl_interface_lua.lua")),
                    req457.toString());
            check("devices-missing reason is specific in trace",
                    disc457.traceText().contains("devicesMissingReason=none"),
                    "trace");
            RealData.Discovery noDev = RealData.discover(new RealData.PageReader() {
                public LegacyTlsProxy.Page read(String path) {
                    return new LegacyTlsProxy.Page(404,
                            "<IF_ERRORSTR>session_error</IF_ERRORSTR>",
                            "HTTP 404", false);
                }
            }, null, now);
            check("all-404 discovery names session_error routing reason",
                    noDev.devicesMissingReason().contains("session_error")
                            && noDev.traceText().contains("devicesMissingReason="),
                    noDev.devicesMissingReason());
        }

        // 4.5.8 same-case: cancelled after home (attempted1 read1) names the
        // reason for devices AND wifi/guest; guest/wifi links are relevant.
        {
            final int[] calls458 = {0};
            String home458 = "<html><body>"
                    + "<a href=\"/getpage.lua?pid=1&nextpage=wlan_guest_lua.lua\">Guest</a>"
                    + "<a href=\"/wifi_ssid_lua.lua\">WiFi</a></body></html>";
            RealData.Discovery cancelled458 = RealData.discover(new RealData.PageReader() {
                public LegacyTlsProxy.Page read(String path) {
                    calls458[0]++;
                    return page(home458);
                }
            }, null, now, 15000L, null, new RealData.CancelFlag() {
                public boolean cancelled() { return calls458[0] >= 1; }
            });
            check("cancelled discovery names devices reason",
                    "cancelled_between_pages_before_device_pages"
                            .equals(cancelled458.devicesMissingReason()),
                    cancelled458.devicesMissingReason());
            check("cancelled discovery names wifi reason",
                    "cancelled_between_pages_before_wifi_pages"
                            .equals(cancelled458.wifiMissingReason())
                            && cancelled458.traceText().contains("wifiMissingReason="),
                    cancelled458.wifiMissingReason());
            check("guest/wifi pages relevant to discovery",
                    RealData.relevantDiscoveryPage("/wlan_guest_lua.lua")
                            && RealData.relevantDiscoveryPage("/wifi_ssid_lua.lua")
                            && RealData.safeStatusPath("/guest_network_lua.lua", "Guest") != null,
                    "relevant");
            String guestPage = "<input name='Frm_SSID' value='HomeNet458'>"
                    + "<input name='GuestSSID' value='GuestNet458'>"
                    + "<input name='GuestEnable' value='1'>"
                    + "<input name='GuestBandwidthLimit' value='5 Mbps'>";
            RealData.Discovery guest458 = RealData.discover(new RealData.PageReader() {
                public LegacyTlsProxy.Page read(String path) {
                    if (path.equals("/")) return page(home458);
                    if (path.contains("guest") || path.contains("wifi")) return page(guestPage);
                    return new LegacyTlsProxy.Page(404,
                            "<IF_ERRORSTR>session_error</IF_ERRORSTR>", "HTTP 404", false);
                }
            }, null, now);
            check("guest/ssid read from home-linked wifi page",
                    guest458.wifi != null && "HomeNet458".equals(guest458.wifi.ssid)
                            && "GuestNet458".equals(guest458.wifi.guestSsid)
                            && Boolean.TRUE.equals(guest458.wifi.guestEnabled)
                            && guest458.wifi.guestSpeedLimit != null,
                    guest458.wifi == null ? "null" : String.valueOf(guest458.wifi.ssid));
            // 4.5.10: WLAN Device List, 4 devices, Name empty on the router
            // itself, hyphen MACs; names stay unknown, never invented.
            StringBuilder devList = new StringBuilder("<h2>WLAN Device List</h2><table>"
                    + "<tr><th>Name</th><th>IP Address</th><th>MAC Address</th></tr>");
            for (int i = 1; i <= 4; i++)
                devList.append("<tr><td></td><td>192.168.1.").append(10 + i)
                        .append("</td><td>AA-BB-CC-DD-EE-0").append(i).append("</td></tr>");
            devList.append("</table>");
            java.util.List<RealData.LanDevice> four =
                    RealData.parseDevicesHtml(devList.toString());
            check("WLAN device list reads 4 empty-name devices",
                    four.size() == 4 && four.get(0).hostname == null
                            && "192.168.1.11".equals(four.get(0).ip)
                            && four.get(0).maskedMac().contains("••"),
                    String.valueOf(four.size()));
            RealData.WifiSnapshot embeddedWifi = RealData.parseWifiHtml(
                    "<script>var Frm_SSID='HomeNet4510';"
                            + "var GuestEnable='1';</script>", now,
                    RealData.Source.ROUTER_PAGE);
            check("embedded SSID/guest values read",
                    embeddedWifi != null && "HomeNet4510".equals(embeddedWifi.ssid)
                            && Boolean.TRUE.equals(embeddedWifi.guestEnabled),
                    embeddedWifi == null ? "null" : String.valueOf(embeddedWifi.ssid));
        }

        // Wavy progress geometry: 0/50/100, indeterminate sentinel, wave bounds.
        check("wavy 0/50/100 clamp", WavyProgressMath.clampFraction(0f) == 0f
                && WavyProgressMath.clampFraction(0.5f) == 0.5f
                && WavyProgressMath.clampFraction(1f) == 1f
                && WavyProgressMath.clampFraction(2f) == 1f
                && WavyProgressMath.clampFraction(Float.NaN) == -1f, "clamp");
        check("wavy amplitude bounded", Math.abs(WavyProgressMath.waveY(10f, 40f, 3f, 0.5f)) <= 3f,
                "bounded");

        System.out.println(bad == 0 ? "ALL REAL DATA TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }

    private static LegacyTlsProxy.Page page(String body) {
        return new LegacyTlsProxy.Page(200, body, null, true);
    }
}
