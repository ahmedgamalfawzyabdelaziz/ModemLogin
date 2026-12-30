package com.ahmed.modemlogin;

/** WE portal guardrails: official hosts only, bounded auto-relogin, redacted structure trace. */
public class WePortalTest {
    static int bad;

    public static void main(String[] a) {
        long now = 1800000000000L;

        check("official start allowed", WePortal.allowedUrl("https://my.te.eg/"));
        check("official apex allowed", WePortal.allowedUrl("https://te.eg/account"));
        check("official www allowed", WePortal.allowedUrl("https://www.te.eg:443/x"));
        check("http blocked", !WePortal.allowedUrl("http://my.te.eg/"));
        check("lookalike blocked", !WePortal.allowedUrl("https://my.te.eg.evil.example/"));
        check("subdomain blocked", !WePortal.allowedUrl("https://evil.te.eg/"));
        check("userinfo blocked", !WePortal.allowedUrl("https://my.te.eg@evil.example/"));
        check("odd port blocked", !WePortal.allowedUrl("https://my.te.eg:8443/"));
        check("javascript blocked", !WePortal.allowedUrl("javascript:alert(1)"));
        check("null blocked", !WePortal.allowedUrl(null));
        check("redacted location drops query",
                "my.te.eg/quota".equals(WePortal.redactedLocation(
                        "https://my.te.eg/account/quota?token=SECRET&line=0123456789#x")));

        RealData.QuotaSnapshot q = RealData.parseQuotaText(
                "اسم الباقة: WE GOLD 300 Super\nالمتبقي 104.82 جيجا من 150 جيجا\n"
                        + "المستهلك 45.18 جيجا\nتاريخ التجديد 16/01/2027",
                now, RealData.Source.WE_OFFICIAL);
        check("labelled WE quota parses", q != null && q.remainingGb == 104.82
                && q.totalGb == 150.0 && q.usedGb == 45.18 && q.renewalAtMs != null
                && q.plan != null && q.plan.contains("WE GOLD"),
                q == null ? "null" : q.plan + " " + q.remainingGb + "/" + q.totalGb);
        RealData.QuotaSnapshot en = RealData.parseQuotaText(
                "Current plan: WE Space\nRemaining quota 75 GB\nUsed 25 GB\n"
                        + "Total quota 100 GB\nRenewal date 2027-01-16",
                now, RealData.Source.WE_OFFICIAL);
        check("english WE quota parses", en != null && en.remainingGb == 75.0
                && en.renewalAtMs != null, en == null ? "null" : "ok");
        check("bare numbers are not quota",
                RealData.parseQuotaText("104.82 GB من 150 GB", now,
                        RealData.Source.WE_OFFICIAL) == null);
        check("login page is not quota",
                RealData.parseQuotaText("تسجيل الدخول\nكلمة المرور", now,
                        RealData.Source.WE_OFFICIAL) == null);
        check("inconsistent quota rejected",
                RealData.parseQuotaText("المتبقي 90 جيجا\nالمستهلك 90 جيجا\nحجم الباقة 100 جيجا",
                        now, RealData.Source.WE_OFFICIAL) == null);


        // Real WE card shape, synthetic values only: total in plan bracket, bare card numbers.
        RealData.QuotaSnapshot card = RealData.parseQuotaText(
                "Your Current Plan\nSynthetic Home Plan [150 GB]\n"
                        + "Usage Overview\nHome Internet\n104 Remaining\n45 Used\n"
                        + "Bill amount 999 EGP",
                now, RealData.Source.WE_OFFICIAL);
        check("WE usage card exact shape parses", card != null && card.totalGb == 150.0
                && card.remainingGb == 104.0 && card.usedGb == 45.0
                && card.plan != null && card.plan.contains("Synthetic Home Plan"),
                card == null ? "null" : card.plan + " " + card.remainingGb + "+"
                        + card.usedGb + "/" + card.totalGb);
        check("WE card numbers without usage context rejected",
                RealData.parseQuotaText("Your Current Plan\nSynthetic Plan [150 GB]\n"
                        + "104 Remaining\n45 Used", now, RealData.Source.WE_OFFICIAL) == null);
        check("WE bill EGP numbers rejected as quota",
                RealData.parseQuotaText("Your Current Plan\nSynthetic Plan [150 GB]\n"
                        + "Usage Overview\nHome Internet\nBill 104 EGP Remaining\n"
                        + "Invoice 45 EGP Used", now, RealData.Source.WE_OFFICIAL) == null);
        check("WE card inconsistent sum rejected",
                RealData.parseQuotaText("Your Current Plan\nSynthetic Plan [150 GB]\n"
                        + "Usage Overview\nHome Internet\n20 Remaining\n20 Used",
                        now, RealData.Source.WE_OFFICIAL) == null);
        RealData.QuotaSnapshot cardDecimal = RealData.parseQuotaText(
                "Your Current Plan\nSynthetic Plan [100 GB]\nUsage Overview\n"
                        + "74.5 Remaining\n25.5 Used",
                now, RealData.Source.WE_OFFICIAL);
        check("WE card decimal numbers parse", cardDecimal != null
                && cardDecimal.remainingGb == 74.5 && cardDecimal.usedGb == 25.5,
                cardDecimal == null ? "null" : "ok");


        check("WE failure reason distinguishes labels present",
                "quota_labels_present_one_value_only".equals(RealData.quotaFailureReason(
                        "Remaining Used Current Plan [150 GB]"))
                        && "quota_labels_not_found".equals(
                                RealData.quotaFailureReason("Welcome")),
                RealData.quotaFailureReason("Remaining Used Current Plan [150 GB]"));
        RealData.QuotaSnapshot namedDate = RealData.parseQuotaText(
                "Current plan: Synthetic\nRemaining 75 GB\nUsed 25 GB\nTotal 100 GB\n"
                        + "Renewal date 16 Jan 2027", now, RealData.Source.WE_OFFICIAL);
        check("WE renewal named month parses", namedDate != null
                && namedDate.renewalAtMs != null, namedDate == null ? "null" : "ok");
        RealData.QuotaSnapshot secondLabel = RealData.parseQuotaText(
                "Remaining\nUsed 25 GB\nRemaining 75 GB\nTotal 100 GB",
                now, RealData.Source.WE_OFFICIAL);
        check("WE second remaining label used", secondLabel != null
                && secondLabel.remainingGb == 75.0,
                secondLabel == null ? "null" : String.valueOf(secondLabel.remainingGb));

        check("login detected", WePortal.looksLikeLogin("تسجيل الدخول كلمة المرور", true));
        check("captcha detected", WePortal.looksLikeCaptcha("أدخل رمز التحقق captcha"));
        check("rejected detected", WePortal.looksLikeRejectedLogin("كلمة المرور غير صحيحة"));
        check("quota page not login",
                !WePortal.looksLikeLogin("المتبقي 75 جيجا تسجيل الدخول", false));

        check("first auto attempt allowed",
                WePortal.AutoLoginPolicy.mayAttempt(0, 0, now));
        check("second attempt waits ten minutes",
                !WePortal.AutoLoginPolicy.mayAttempt(1, now, now + 60000));
        check("second attempt after gap allowed",
                WePortal.AutoLoginPolicy.mayAttempt(1, now, now + 11 * 60000));
        check("third attempt paused six hours",
                !WePortal.AutoLoginPolicy.mayAttempt(2, now, now + 60 * 60000));
        check("attempt allowed after pause",
                WePortal.AutoLoginPolicy.mayAttempt(2, now, now + 6 * 60 * 60000));

        String script = WePortal.autofillScript("user'\\\nname", "p@ss'</script>");
        check("autofill escapes credentials", script.contains("user\\'\\\\\\nname")
                && !script.contains("</script>") && script.contains("input[type=password]"));
        check("js string decode", "a\nb\"c".equals(
                WePortal.decodeJsString("\"a\\nb\\\"c\"")));
        check("js null decode", WePortal.decodeJsString("null") == null);

        String trace = WePortal.structureTrace(
                "https://my.te.eg/account/quota?token=SECRETTOKEN&line=01234567890",
                "المتبقي 104.82 جيجا\nرقم الخدمة 01234567890\npassword=hunter2\n"
                        + "cookie: session=SECRETTOKEN",
                null, "quota_labels_not_found", now);
        String exported = DiagnosticsExport.redact(trace);
        check("trace has labels/counts", exported.contains("knownLabels=المتبقي")
                && exported.contains("gbUnitCount=1"));
        check("trace has no identifiers/secrets", !exported.contains("SECRETTOKEN")
                && !exported.contains("01234567890") && !exported.contains("hunter2")
                && !exported.contains("token="));
        DiagnosticsExport.Info info = new DiagnosticsExport.Info();
        info.exportedAtMs = now;
        info.lastWeTrace = trace;
        String full = DiagnosticsExport.build(info);
        check("diagnostics export includes redacted WE trace",
                full.contains("last WE portal") && !full.contains("SECRETTOKEN")
                        && !full.contains("hunter2"));

        System.out.println(bad == 0 ? "ALL WE PORTAL TESTS PASSED" : "FAIL " + bad + " check(s)");
        if (bad != 0) System.exit(1);
    }

    static void check(String what, boolean ok) { check(what, ok, ""); }

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what
                + (detail == null || detail.length() == 0 ? "" : " [" + detail + "]"));
        if (!ok) bad++;
    }
}
