package com.ahmed.modemlogin;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Official WE portal guardrails and visible-page reading.
 *
 * <p>The user signs in personally in a WebView restricted to WE's official hosts. Credentials the
 * user explicitly chooses to save are encrypted by {@link CredentialStore} under an Android
 * Keystore key and are only ever injected into a page whose current URL passes
 * {@link #allowedUrl(String)}. Nothing here guesses an API endpoint, reads input values, bypasses
 * CAPTCHA/2FA, or sends credentials anywhere except the official page the user opened.
 */
final class WePortal {
    private WePortal() { }

    static final String START_URL = "https://my.te.eg/";
    private static final String[] HOSTS = { "my.te.eg", "te.eg", "www.te.eg" };

    /** HTTPS on an exact official host only: no subdomains, userinfo, or odd ports. */
    static boolean allowedUrl(String url) {
        if (url == null) return false;
        try {
            URI u = new URI(url.trim());
            if (!"https".equalsIgnoreCase(u.getScheme())) return false;
            if (u.getUserInfo() != null) return false;
            if (u.getPort() != -1 && u.getPort() != 443) return false;
            String host = u.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            for (String allowed : HOSTS) if (allowed.equals(host)) return true;
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** Host + final path segment only; query/fragment (which may carry tokens) never survive. */
    static String redactedLocation(String url) {
        if (!allowedUrl(url)) return "blocked/non-official";
        try {
            URI u = new URI(url.trim());
            String path = u.getPath() == null ? "" : u.getPath();
            String base = path.substring(path.lastIndexOf('/') + 1);
            if (base.length() == 0) base = "(root)";
            if (base.length() > 48) base = base.substring(0, 48);
            base = base.replaceAll("[^A-Za-z0-9._-]", "_");
            return u.getHost().toLowerCase(Locale.ROOT) + "/" + base;
        } catch (Exception e) {
            return "blocked/non-official";
        }
    }

    static boolean looksLikeLogin(String visibleText, boolean hasPasswordField) {
        if (hasPasswordField) return true;
        String s = lower(visibleText);
        return containsAny(s, "تسجيل الدخول", "كلمة المرور", "sign in", "log in", "login")
                && !containsAny(s, "المتبقي", "remaining quota", "remaining balance");
    }

    /** Signed-in markers only; a login shell must never count as authenticated. */
    static boolean looksAuthenticated(String visibleText) {
        String s = lower(visibleText);
        return containsAny(s, "تسجيل الخروج", "log out", "logout", "sign out",
                "your current plan", "usage overview", "الباقة الحالية");
    }

    static boolean looksLikeCaptcha(String visibleText) {
        String s = lower(visibleText);
        return containsAny(s, "captcha", "recaptcha", "hcaptcha", "رمز التحقق",
                "كود التحقق", "أدخل الرمز", "verification code", "one-time password", "otp");
    }

    static boolean looksLikeRejectedLogin(String visibleText) {
        String s = lower(visibleText);
        return containsAny(s, "كلمة المرور غير صحيحة", "بيانات غير صحيحة",
                "اسم المستخدم أو كلمة المرور", "invalid username", "invalid password",
                "incorrect password", "wrong password", "login failed", "فشل تسجيل الدخول");
    }

    /**
     * Bounded auto-relogin policy: at most two automatic attempts, at least ten minutes apart,
     * then a six-hour pause. A wrong saved password must never hammer WE into locking the account;
     * success or the user saving fresh credentials resets the counter.
     */
    static final class AutoLoginPolicy {
        static final int MAX_ATTEMPTS = 2;
        static final long MIN_GAP_MS = 10L * 60L * 1000L;
        static final long PAUSE_MS = 6L * 60L * 60L * 1000L;

        static boolean mayAttempt(int attempts, long lastAttemptMs, long nowMs) {
            if (attempts <= 0) return true;
            if (attempts >= MAX_ATTEMPTS)
                return nowMs - lastAttemptMs >= PAUSE_MS;
            return nowMs - lastAttemptMs >= MIN_GAP_MS;
        }

        static String blockedReason(int attempts, long lastAttemptMs, long nowMs) {
            if (mayAttempt(attempts, lastAttemptMs, nowMs)) return null;
            return attempts >= MAX_ATTEMPTS ? "auto_login_paused_after_failures"
                    : "auto_login_waiting_between_attempts";
        }
    }

    /**
     * Script that fills the visible login form on the official page and submits it once. It never
     * reads existing field values. Callers must check {@link #allowedUrl(String)} immediately
     * before evaluating it, and must not log the returned script (it contains the credentials).
     */
    static String autofillScript(String username, String password) {
        return "(function(){try{"
                + "var pw=null,ps=document.querySelectorAll('input[type=password]');"
                + "for(var i=0;i<ps.length;i++){var r=ps[i].getBoundingClientRect();"
                + "if(r.width>0&&r.height>0&&!ps[i].disabled){pw=ps[i];break;}}"
                + "if(!pw)return 'no-password-field';"
                + "var form=pw.form,user=null;"
                + "var scope=form||document;"
                + "var ins=scope.querySelectorAll('input');"
                + "for(var j=0;j<ins.length;j++){var t=(ins[j].type||'text').toLowerCase();"
                + "if(ins[j]===pw)break;"
                + "if((t==='text'||t==='tel'||t==='email'||t==='number')&&!ins[j].disabled){"
                + "var rr=ins[j].getBoundingClientRect();if(rr.width>0&&rr.height>0)user=ins[j];}}"
                + "if(!user)return 'no-username-field';"
                + "function set(el,v){el.focus();var d=Object.getOwnPropertyDescriptor("
                + "window.HTMLInputElement.prototype,'value');"
                + "if(d&&d.set)d.set.call(el,v);else el.value=v;"
                + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                + "el.dispatchEvent(new Event('change',{bubbles:true}));el.blur();}"
                // Fill FIRST: filling the service number after choosing the type
                // reset Service Type back to Select Type on the portal (his
                // screenshots), leaving Login disabled. Then choose LandLine,
                // verify it stuck, and only then submit.
                + "set(user," + jsString(username) + ");"
                + "set(pw," + jsString(password) + ");"
                + "var want='landline',typeConfirmed=false;"
                + "var sels=scope.querySelectorAll('select');"
                + "for(var si=0;si<sels.length;si++){var so=sels[si].options;"
                + "for(var oi=0;oi<so.length;oi++){var ot=((so[oi].text||'')+' '+(so[oi].value||'')).toLowerCase().replace(/[^a-z]/g,'');"
                + "if(ot.indexOf(want)>=0){if(sels[si].selectedIndex!==oi){sels[si].selectedIndex=oi;"
                + "sels[si].dispatchEvent(new Event('input',{bubbles:true}));"
                + "sels[si].dispatchEvent(new Event('change',{bubbles:true}));}"
                + "typeConfirmed=(sels[si].selectedIndex===oi);break;}}"
                + "if(typeConfirmed)break;}"
                + "function smallestExact(els,wantText){var best=null,bestArea=1e18;"
                + "for(var e=0;e<els.length;e++){var et=(els[e].innerText||'').trim().toLowerCase();"
                + "if(et!==wantText)continue;var er=els[e].getBoundingClientRect();"
                + "if(er.width<=0||er.height<=0)continue;var area=er.width*er.height;"
                + "if(area<bestArea){bestArea=area;best=els[e];}}return best;}"
                + "var bodyTxt=(document.body?document.body.innerText||'':'').toLowerCase();"
                + "if(!typeConfirmed&&bodyTxt.indexOf('select type')<0"
                + "&&bodyTxt.indexOf('landline')>=0)typeConfirmed=true;"
                + "if(!typeConfirmed&&bodyTxt.indexOf('select type')>=0){"
                + "var trigger=smallestExact(scope.querySelectorAll("
                + "'[role=combobox],button,div,span'),'select type')"
                + "||scope.querySelector('[role=combobox]');"
                + "if(trigger){trigger.click();"
                + "setTimeout(function(){var opt=smallestExact(document.querySelectorAll("
                + "'[role=option],li,div,span,button'),'landline');"
                + "if(opt)opt.click();},600);"
                + "return 'selected-service';}"
                + "return 'service-type-not-found';}"
                + "if(!typeConfirmed)return 'service-type-unconfirmed';"
                + "var btn=null,bs=scope.querySelectorAll("
                + "'button,input[type=submit],input[type=button]');"
                + "for(var k=0;k<bs.length;k++){var label=((bs[k].innerText||bs[k].value||'')+'')"
                + ".toLowerCase();var br=bs[k].getBoundingClientRect();"
                + "if(br.width>0&&br.height>0&&!bs[k].disabled&&"
                + "(label.indexOf('دخول')>=0||label.indexOf('login')>=0"
                + "||label.indexOf('sign in')>=0||bs[k].type==='submit')){btn=bs[k];break;}}"
                + "if(btn){btn.click();return 'submitted';}"
                // Never requestSubmit an unconfirmed/disabled form: that burned
                // bounded attempts without a real login (login_page_no_quota).
                + "return 'filled-no-submit';"
                + "}catch(e){return 'error';}})()";
    }

    /** Decodes the JSON-quoted string WebView.evaluateJavascript hands back. Null on garbage. */
    static String decodeJsString(String value) {
        if (value == null) return null;
        String v = value.trim();
        if (v.length() < 2 || v.charAt(0) != '"' || v.charAt(v.length() - 1) != '"')
            return "null".equals(v) ? null : v;
        StringBuilder out = new StringBuilder();
        for (int i = 1; i < v.length() - 1; i++) {
            char c = v.charAt(i);
            if (c != '\\' || i + 1 >= v.length() - 1) { out.append(c); continue; }
            char e = v.charAt(++i);
            switch (e) {
                case 'n': out.append('\n'); break;
                case 'r': out.append('\r'); break;
                case 't': out.append('\t'); break;
                case 'b': out.append('\b'); break;
                case 'f': out.append('\f'); break;
                case 'u':
                    if (i + 4 < v.length()) {
                        try {
                            out.append((char) Integer.parseInt(v.substring(i + 1, i + 5), 16));
                            i += 4;
                        } catch (NumberFormatException ex) { out.append('u'); }
                    } else out.append('u');
                    break;
                default: out.append(e);
            }
        }
        return out.toString();
    }

    private static String jsString(String s) {
        StringBuilder out = new StringBuilder("'");
        if (s != null) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '\\': out.append("\\\\"); break;
                    case '\'': out.append("\\'"); break;
                    case '\n': out.append("\\n"); break;
                    case '\r': out.append("\\r"); break;
                    case '<': out.append("\\u003c"); break;
                    case '>': out.append("\\u003e"); break;
                    case '&': out.append("\\u0026"); break;
                    default:
                        if (c < 0x20) out.append(String.format(Locale.US, "\\u%04x", (int) c));
                        else out.append(c);
                }
            }
        }
        return out.append('\'').toString();
    }

    /**
     * Structure-only trace for a failed quota parse: fixed known labels and counts, never raw page
     * lines, identifiers, numbers from the account, or the URL query.
     */
    static String structureTrace(String url, String visibleText,
                                 RealData.QuotaSnapshot parsed, String reason, long atMs) {
        String text = visibleText == null ? "" : visibleText;
        String s = lower(text);
        String[] labels = {
                "المتبقي", "المستهلك", "المستخدم", "حجم الباقة", "إجمالي الباقة",
                "تاريخ التجديد", "موعد التجديد", "اسم الباقة", "الباقة الحالية",
                "remaining", "used", "consumed", "total", "quota", "renewal",
                "expiry", "current plan", "package", "تسجيل الدخول", "كلمة المرور",
                "captcha", "رمز التحقق"
        };
        List<String> present = new ArrayList<String>();
        for (String label : labels) if (s.contains(label.toLowerCase(Locale.ROOT))) present.add(label);
        int lines = 0;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') lines++;
        StringBuilder out = new StringBuilder();
        out.append("ModemLogin last WE portal trace (redacted) v1\n");
        out.append("atMs=").append(atMs).append('\n');
        out.append("location=").append(redactedLocation(url)).append('\n');
        out.append("visibleChars=").append(text.length())
                .append(" visibleLines=").append(text.length() == 0 ? 0 : lines + 1).append('\n');
        out.append("knownLabels=").append(present.isEmpty() ? "none" : join(present)).append('\n');
        out.append("gbUnitCount=").append(count(s, "gb") + count(s, "جيجا"))
                .append(" mbUnitCount=").append(count(s, "mb") + count(s, "ميجا"))
                .append(" dateLikeCount=").append(dateLikeCount(text)).append('\n');
        out.append("loginLike=").append(looksLikeLogin(text, false))
                .append(" captchaLike=").append(looksLikeCaptcha(text))
                .append(" rejectedLike=").append(looksLikeRejectedLogin(text)).append('\n');
        out.append("parsed=").append(parsed != null);
        if (parsed != null) {
            out.append(" planKnown=").append(parsed.plan != null)
                    .append(" totalKnown=").append(parsed.totalGb != null)
                    .append(" usedKnown=").append(parsed.usedGb != null)
                    .append(" remainingKnown=").append(parsed.remainingGb != null)
                    .append(" renewalKnown=").append(parsed.renewalAtMs != null);
        }
        out.append('\n');
        out.append("reason=").append(reason == null ? "unknown" : reason).append('\n');
        out.append("summary=structure labels/counts only; no account identifiers, credentials, "
                + "cookies, query strings, or raw page text\n");
        return out.toString();
    }

    private static int dateLikeCount(String text) {
        int n = 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\\b(?:20\\d\\d[-/]\\d{1,2}[-/]\\d{1,2}|\\d{1,2}[-/]\\d{1,2}[-/]20\\d\\d)\\b")
                .matcher(text == null ? "" : text);
        while (m.find()) n++;
        return n;
    }

    private static int count(String s, String needle) {
        int n = 0, at = 0;
        while ((at = s.indexOf(needle, at)) >= 0) { n++; at += needle.length(); }
        return n;
    }

    private static String join(List<String> values) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) out.append('|');
            out.append(values.get(i));
        }
        return out.toString();
    }

    private static boolean containsAny(String s, String... needles) {
        for (String needle : needles) if (s.contains(needle)) return true;
        return false;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
