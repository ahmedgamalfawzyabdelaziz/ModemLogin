package com.ahmed.modemlogin;

/** Proves the audit turns a firmware refusal into words he can act on. */
public class AuditReasonTest {

    static final String XML_404 = "<?xml version=\"1.0\"?><ajax_response_xml_root>"
            + "<IF_ERRORPARAM>SUCC</IF_ERRORPARAM><IF_ERRORTYPE>1</IF_ERRORTYPE>"
            + "<IF_ERRORSTR>SessionTimeout</IF_ERRORSTR><IF_ID>0</IF_ID></ajax_response_xml_root>";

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
