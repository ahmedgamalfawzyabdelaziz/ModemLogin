package com.ahmed.modemlogin;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

/** Redacted diagnostics export + last-discovery trace persistence. */
public class DiagnosticsExportTest {
    static int bad;

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what + " [" + detail + "]");
        if (!ok) bad++;
    }

    static void absent(String what, String hay, String needle) {
        check(what, !hay.contains(needle), "absent");
    }

    public static void main(String[] args) throws Exception {
        String[] canaries = {
                "CANARY_PASSWORD_1", "CANARY_TOKEN_2", "CANARY_COOKIE_3", "CANARY_SSID_4",
                "CANARY_DEVICE_5", "CANARY_PPPOE_6", "CANARY_LINE_7", "CANARY_SERIAL_8",
                "02:11:22:33:44:55", "192.168.1.99", "fe80::1234:5678",
                "https://example.invalid/file?signature=CANARY_SIGNED_9"
        };
        DiagnosticsExport.Info info = new DiagnosticsExport.Info();
        info.exportedAtMs = 1800000000000L;
        info.appVersion = "4.3.8-no-pagepack";
        info.appCode = 43;
        info.androidRelease = "16";
        info.androidApi = 36;
        info.deviceMaker = "SyntheticMaker";
        info.deviceModel = "SyntheticModel";
        info.bcState = "loaded, BouncyCastle 1.78.1";
        info.routerTarget = "192.168.1.1";
        info.proxyStarted = true;
        info.routerLoggedIn = true;
        info.tlsSelection = "RAW / TLSv1 / TLS_RSA_WITH_AES_256_CBC_SHA";
        info.performance = "cache hits 10\npassword=CANARY_PASSWORD_1\n"
                + "Cookie: SID=CANARY_COOKIE_3\ndevice ip 192.168.1.99 mac 02:11:22:33:44:55\n"
                + "signed https://example.invalid/file?signature=CANARY_SIGNED_9";
        info.snapshotCount = 0;
        info.lastDiscoveryTrace = DiagnosticsExport.TRACE_HEADER + "\n"
                + "summary=attempted=7 read=7 menu/shell/fallback\n"
                + "page[1] name=status_dsl_t.gch label=[label omitted] outcome=read\n"
                + "ssid=CANARY_SSID_4 hostname=CANARY_DEVICE_5 "
                + "pppoe_username=CANARY_PPPOE_6 line_number=CANARY_LINE_7 "
                + "serial=CANARY_SERIAL_8 token=CANARY_TOKEN_2 ipv6=fe80::1234:5678";
        String export = DiagnosticsExport.build(info);
        check("export identifies build/device/tls", export.contains("4.3.8-no-pagepack")
                && export.contains("appCode=43") && export.contains("SyntheticModel")
                && export.contains("TLS_RSA_WITH_AES_256_CBC_SHA"), "header");
        check("export keeps fixed router target only", export.contains("192.168.1.1")
                && !export.contains("192.168.1.99"), "router only");
        for (String canary : canaries) absent("export redacts " + canary, export, canary);
        absent("export redacts query", export, "signature=");

        DiagnosticsExport.Info empty = new DiagnosticsExport.Info();
        empty.exportedAtMs = info.exportedAtMs;
        String emptyExport = DiagnosticsExport.build(empty);
        check("empty export still explains itself",
                emptyExport.contains("no discovery trace saved yet")
                        && emptyExport.contains("unavailable"), "empty");

        File dir = Files.createTempDirectory("modemlogin-diagnostics").toFile();
        File file = new File(dir, "last-discovery.txt");
        DiagnosticsExport.TraceStore store = new DiagnosticsExport.TraceStore(file);
        check("trace initially absent", !store.exists() && store.load() == null, "absent");
        check("trace saves redacted", store.save(info.lastDiscoveryTrace)
                && store.exists(), "saved");
        String loaded = store.load();
        for (String canary : canaries) absent("stored trace redacts " + canary, loaded, canary);
        check("trace replaces, not appends", store.save(
                DiagnosticsExport.TRACE_HEADER + "\nsummary=second run")
                && store.load().contains("second run")
                && !store.load().contains("attempted=7"), "replaced");
        check("trace delete removes file and tmp", store.delete()
                && !file.exists() && !new File(file.getPath() + ".tmp").exists(), "deleted");

        Files.write(file.toPath(), Arrays.asList("not a trace", "password=CANARY_PASSWORD_1"),
                StandardCharsets.UTF_8);
        check("corrupt/foreign trace ignored", store.load() == null, "ignored");
        StringBuilder big = new StringBuilder(DiagnosticsExport.TRACE_HEADER).append('\n');
        for (int i = 0; i < 9000; i++) big.append("page summary line ").append(i).append('\n');
        check("oversize trace capped", store.save(big.toString())
                && file.length() <= DiagnosticsExport.MAX_TRACE_BYTES + 128
                && store.load().contains("truncated"), "bytes=" + file.length());

        // Exact user shape: 3 visited + home + 3 fallbacks, all readable menu pages, no links.
        final String menu = "<html><body>Internet Local Network Status</body></html>";
        RealData.Discovery seven = RealData.discover(new RealData.PageReader() {
            public LegacyTlsProxy.Page read(String path) {
                return new LegacyTlsProxy.Page(200, menu, null, true, null, "html");
            }
        }, Arrays.asList(
                "/getpage.gch?pid=2001&nextpage=status_internet_t.gch&token=CANARY_TOKEN_2",
                "/getpage.gch?pid=2002&nextpage=status_local_t.gch",
                "/getpage.gch?pid=2003&nextpage=opaque_page_t.gch"), info.exportedAtMs);
        check("seven-page queue exhausts exactly", seven.trace.size() == 7
                && seven.readPages.size() == 7 && "queue_exhausted".equals(seven.stopReason),
                seven.summary);
        check("seven-page reason is specific", seven.summary.contains("menu/shell/fallback")
                && seven.message.contains("قوائم أو صفحات بديلة")
                && seven.message.contains("تصدير التشخيص"), seven.message);
        String sevenTrace = seven.traceText();
        check("trace lists every attempted page", sevenTrace.contains("page[1]")
                && sevenTrace.contains("page[7]") && sevenTrace.contains("attempted=7"),
                "7 pages");
        absent("trace has no query", sevenTrace, "token=");
        absent("trace has no pid", sevenTrace, "pid=");
        absent("trace has no canary", sevenTrace, "CANARY_TOKEN_2");

        System.out.println(bad == 0 ? "ALL DIAGNOSTICS EXPORT TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }
}
