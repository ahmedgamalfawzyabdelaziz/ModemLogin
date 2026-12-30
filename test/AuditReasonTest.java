package com.ahmed.modemlogin;

/** Proves the audit turns a firmware refusal into words he can act on. */
public class AuditReasonTest {

    static final String XML_404 = "<?xml version=\"1.0\"?><ajax_response_xml_root>"
            + "<IF_ERRORPARAM>SUCC</IF_ERRORPARAM><IF_ERRORTYPE>1</IF_ERRORTYPE>"
            + "<IF_ERRORSTR>SessionTimeout</IF_ERRORSTR><IF_ID>0</IF_ID></ajax_response_xml_root>";

    static int bad;

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what + " [" + detail + "]");
        if (!ok) bad++;
    }

    public static void main(String[] a) {
        LegacyTlsProxy.Page timeout = new LegacyTlsProxy.Page(404, XML_404, "HTTP 404", false);
        LegacyTlsProxy.Page missing = new LegacyTlsProxy.Page(404, "<html>Not Found</html>", "HTTP 404", false);
        LegacyTlsProxy.Page refused = new LegacyTlsProxy.Page(403, null, "HTTP 403", false);
        LegacyTlsProxy.Page noAnswer = new LegacyTlsProxy.Page(0, null, "SocketTimeoutException: Read timed out", false);
        LegacyTlsProxy.Page ok = new LegacyTlsProxy.Page(200, "<html>ok</html>", null, true);

        System.out.println("404 + SessionTimeout blob -> " + SettingsAudit.reason(timeout)
                + "   [session code: " + SettingsAudit.errorCode(timeout) + ", isSession=" + isSession(timeout) + "]");
        System.out.println("404 plain                  -> " + SettingsAudit.reason(missing));
        System.out.println("403                        -> " + SettingsAudit.reason(refused));
        System.out.println("no answer                  -> " + SettingsAudit.reason(noAnswer));
        System.out.println("200                        -> ok=" + ok.ok());
        System.out.println("paths: /getpage.lua is a page: " + isPage("/getpage.lua")
                + ", /style.css is a page: " + isPage("/style.css")
                + ", /getpage.gch?pid=1002&nextpage=x.gch is a page: " + isPage("/getpage.gch?pid=1002&nextpage=x.gch"));

        check("session code is read from the blob",
                "SessionTimeout".equals(SettingsAudit.errorCode(timeout)),
                String.valueOf(SettingsAudit.errorCode(timeout)));
        check("session timeout is explained as a session problem", isSession(timeout),
                SettingsAudit.reason(timeout));
        check("plain 404 is explained as a missing page",
                SettingsAudit.reason(missing).contains("404"), SettingsAudit.reason(missing));
        check("403 is explained as a refusal",
                SettingsAudit.reason(refused).contains("403"), SettingsAudit.reason(refused));
        check("no answer keeps the underlying reason",
                SettingsAudit.reason(noAnswer).contains("Read timed out"),
                SettingsAudit.reason(noAnswer));
        check("200 page is ok", ok.ok(), "ok=" + ok.ok());
        check("lua path counts as a page", isPage("/getpage.lua"), "/getpage.lua");
        check("css path does not count as a page", !isPage("/style.css"), "/style.css");
        check("gch path counts as a page", isPage("/getpage.gch?pid=1002&nextpage=x.gch"),
                "/getpage.gch?pid=1002&nextpage=x.gch");
        System.out.println(bad == 0 ? "ALL AUDIT REASON TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }

    static boolean isSession(LegacyTlsProxy.Page p) {
        String r = SettingsAudit.reason(p);
        return r.indexOf("الجلسة") >= 0;
    }

    static boolean isPage(String p) {
        try {
            java.lang.reflect.Method m = SettingsAudit.class.getDeclaredMethod("isPagePath", String.class);
            m.setAccessible(true);
            return (Boolean) m.invoke(null, p);
        } catch (Exception e) {
            return false;
        }
    }
}
