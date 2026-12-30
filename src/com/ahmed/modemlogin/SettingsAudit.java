package com.ahmed.modemlogin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the modem's own settings pages with GET requests only and turns what it actually finds into a
 * short list of suggestions. Nothing here writes: no POST, no form submit, no click on a modem control.
 * Every suggestion quotes a value that was read; a page that could not be read is reported as such.
 */
final class SettingsAudit {

    /** Where to look. The home page usually names its own pages; these are the ZTE fallbacks. */
    static final String[] FALLBACK_PAGES = {
        "/getpage.gch?pid=1002&nextpage=net_wlan_basic_t.gch",
        "/getpage.gch?pid=1002&nextpage=net_wlan_ssid_t.gch",
        "/getpage.gch?pid=1002&nextpage=net_wlan_security_t.gch",
        "/getpage.gch?pid=1002&nextpage=net_wlan_advance_t.gch",
        "/getpage.gch?pid=1002&nextpage=net_dhcp_t.gch",
        "/getpage.gch?pid=1002&nextpage=net_wan_t.gch",
        "/getpage.gch?pid=1002&nextpage=status_wan_t.gch",
        "/getpage.gch?pid=1002&nextpage=net_wlan_statistics_t.gch"
    };

    private static final int MAX_PAGES = 12;
    /** Each page can take tens of seconds on this firmware, so the audit gives up rather than hang. */
    private static final long BUDGET_MS = 90000L;

    static final class Item {
        final String title, why, gain, risk, where;
        Item(String title, String why, String gain, String risk, String where) {
            this.title = title; this.why = why; this.gain = gain; this.risk = risk; this.where = where;
        }
    }

    static final class Result {
        final Map<String, String> values = new LinkedHashMap<String, String>();
        final List<String> unread = new ArrayList<String>();
        final List<Item> items = new ArrayList<Item>();
        boolean sessionDropped;
        boolean sessionExpired;
        boolean timedOut;
        String sessionCode;
        boolean anyPage;
        /** How many modem pages this app session had already opened, and how many of them were read. */
        int visitedCount;
        int readCount;
    }

    private SettingsAudit() { }

    static Result run(LegacyTlsProxy proxy, String savedUser) {
        Result res = new Result();
        long started = System.currentTimeMillis();
        Set<String> pages = new LinkedHashSet<String>();
        // The pages he actually opened in the app come first: those are the ones that exist on this firmware.
        List<String> visited = proxy.visitedPages();
        res.visitedCount = visited.size();
        for (String v : visited) {
            if (pages.size() >= MAX_PAGES) break;
            String safe = RealData.safeVisitedPath(v);
            if (safe != null && isPagePath(safe)) pages.add(safe);
        }
        LegacyTlsProxy.Page hp = proxy.readPage("/");
        String home = hp.ok() ? hp.body : null;
        if (home == null) AppLog.w("audit", "home unread: " + hp.why);
        if (home != null) {
            res.anyPage = true;
            Matcher m = Pattern.compile("([A-Za-z0-9_\\-]+\\.(?:gch|lua|html?))").matcher(home);
            while (m.find() && pages.size() < MAX_PAGES) {
                String name = m.group(1);
                pages.add(name.indexOf(".gch") >= 0
                        ? "/getpage.gch?pid=1002&nextpage=" + name : "/" + name);
            }
            parse(home, res.values);
        } else {
            res.unread.add("الصفحة الرئيسية — " + reason(hp));
        }
        for (String p : FALLBACK_PAGES) {
            if (pages.size() >= MAX_PAGES) break;
            pages.add(p);
        }
        AppLog.i("audit", "pages: visited " + res.visitedCount + ", queued " + pages.size());
        for (String path : pages) {
            if (res.sessionDropped) break;
            if (System.currentTimeMillis() - started > BUDGET_MS) {
                res.timedOut = true;
                AppLog.w("audit", "stopped after the time budget");
                break;
            }
            LegacyTlsProxy.Page page = proxy.readPage(path);
            if (!page.ok() && isSessionCode(page)) {
                // one keepalive read of the home page, then a single retry of the same page
                AppLog.w("audit", "session looked expired at " + shortName(path) + ", pinging home once");
                LegacyTlsProxy.Page ping = proxy.readPage("/");
                boolean alive = ping.ok() && ping.body != null && !isLoginPage(ping.body);
                page = proxy.readPage(path);
                if (!page.ok() && isSessionCode(page)) {
                    if (alive) {
                        // The home page answered as a real page, so the session is fine and this
                        // path simply is not on this firmware: its reply is a session blob, not an
                        // expired session. Note the page and keep the rest of the queue.
                        AppLog.w("audit", "home answered, so the session is alive: " + shortName(path)
                                + " is not a page on this firmware, carrying on");
                        res.unread.add(shortName(path) + " — " + reason(page));
                        continue;
                    }
                    res.sessionExpired = true;
                    res.sessionCode = errorCode(page);
                    res.unread.add(shortName(path) + " — " + reason(page));
                    break;
                }
                AppLog.i("audit", "session still alive after the ping at " + shortName(path));
            }
            String html = page.ok() ? page.body : null;
            if (html == null) {
                AppLog.w("audit", "page " + shortName(path) + " unread: " + reason(page));
                res.unread.add(shortName(path) + " — " + reason(page));
                continue;
            }
            if (isLoginPage(html)) {
                AppLog.w("audit", "page " + shortName(path) + " returned the login screen");
                res.sessionDropped = true;
                res.unread.add(shortName(path));
                continue;
            }
            AppLog.i("audit", "page " + shortName(path) + " read " + html.length() + "B");
            res.anyPage = true;
            res.readCount++;
            parse(html, res.values);
        }
        if (home != null) res.readCount++;
        advise(res, savedUser);
        AppLog.i("audit", "result: values=" + res.values.size() + " items=" + res.items.size()
                + " read=" + res.readCount + " unread=" + res.unread.size()
                + (res.sessionExpired ? " session=" + res.sessionCode : "")
                + (res.timedOut ? " timed-out" : ""));
        return res;
    }

    /** Test hook: parse one page body and advise from it, with no network involved. */
    static Result analyze(String html, String savedUser) {
        Result r = new Result();
        r.anyPage = true;
        parse(html, r.values);
        advise(r, savedUser);
        return r;
    }

    private static boolean isPagePath(String p) {
        String low = p.toLowerCase(Locale.ROOT);
        String[] notPages = { ".css", ".js", ".png", ".jpg", ".jpeg", ".gif", ".ico", ".svg", ".woff",
                ".woff2", ".ttf", ".cgi" };
        for (String n : notPages) if (low.indexOf(n) >= 0) return false;
        if (low.equals("/") || low.length() == 0) return false;
        return low.indexOf(".gch") >= 0 || low.indexOf(".lua") >= 0 || low.indexOf(".html") >= 0
                || low.indexOf(".htm") >= 0 || low.indexOf("pid=") >= 0;
    }

    private static final Pattern ERRSTR = Pattern.compile("(?is)<IF_ERRORSTR>\\s*([^<]*)</IF_ERRORSTR>");

    /** The firmware hides its refusal in an XML blob inside the body, even on a 404. */
    static String errorCode(LegacyTlsProxy.Page p) {
        if (p == null || p.body == null) return null;
        Matcher m = ERRSTR.matcher(p.body);
        if (!m.find()) return null;
        String code = m.group(1).trim();
        return code.length() == 0 ? null : code;
    }

    private static boolean isSessionCode(LegacyTlsProxy.Page p) {
        String code = errorCode(p);
        if (code == null) return false;
        String low = code.toLowerCase(Locale.ROOT);
        return low.indexOf("sessiontimeout") >= 0 || low.indexOf("session") >= 0 && low.indexOf("timeout") >= 0;
    }

    /** Why a read failed, in words he can act on. */
    static String reason(LegacyTlsProxy.Page p) {
        String code = errorCode(p);
        if (code != null) {
            String low = code.toLowerCase(Locale.ROOT);
            if (low.indexOf("sessiontimeout") >= 0) return "الجلسة انتهت عند المودم (" + code + ")";
            if (low.indexOf("succ") >= 0) return "المودم رد برد فاضي (" + code + ")";
            return "المودم رد بـ " + code;
        }
        if (p.status == 404) return "الصفحة مش موجودة على الفيرموير ده (404)";
        if (p.status == 401 || p.status == 403) return "المودم رفض الطلب (" + p.status + ")";
        if (p.status == 0) return "مفيش رد من المودم: " + p.why;
        return p.why == null ? ("HTTP " + p.status) : p.why;
    }

    private static String shortName(String path) {
        int i = path.indexOf("nextpage=");
        return i >= 0 ? path.substring(i + 9) : path;
    }

    static boolean isLoginPage(String html) {
        String low = html.toLowerCase(Locale.ROOT);
        return low.contains("frm_password") || low.contains("login.gch") || low.contains("name=\"password\"");
    }

    // ------------------------------------------------------------------ parsing

    private static final Pattern SELECT = Pattern.compile("(?is)<select\\b([^>]*)>(.*?)</select>");
    private static final Pattern OPTION = Pattern.compile("(?is)<option\\b([^>]*)>([^<]*)");
    private static final Pattern INPUT = Pattern.compile("(?is)<input\\b([^>]*)>");

    private static String attr(String attrs, String name) {
        Matcher m = Pattern.compile("(?is)\\b" + name + "\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))").matcher(attrs);
        if (!m.find()) return null;
        return m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4);
    }

    private static void put(Map<String, String> out, String name, String value) {
        if (name == null || name.length() == 0 || value == null) return;
        out.put(name.toLowerCase(Locale.ROOT), value.trim());
    }

    /** var name = 'value'; and PageAttr.name = 'value'; which is how these pages carry their values. */
    private static final Pattern VAR = Pattern.compile(
            "(?is)\\bvar\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*(?:'([^']*)'|\"([^\"]*)\"|(-?[0-9]+(?:\\.[0-9]+)?))");
    private static final Pattern DOTVAR = Pattern.compile(
            "(?is)\\b[A-Za-z_][A-Za-z0-9_]*\\.([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*(?:'([^']*)'|\"([^\"]*)\"|(-?[0-9]+(?:\\.[0-9]+)?))");

    private static void parseScript(String html, Map<String, String> out) {
        Matcher v = VAR.matcher(html);
        while (v.find()) {
            String val = v.group(2) != null ? v.group(2) : v.group(3) != null ? v.group(3) : v.group(4);
            put(out, v.group(1), val);
        }
        Matcher d = DOTVAR.matcher(html);
        while (d.find()) {
            String val = d.group(2) != null ? d.group(2) : d.group(3) != null ? d.group(3) : d.group(4);
            put(out, d.group(1), val);
        }
    }

    private static void parse(String html, Map<String, String> out) {
        parseScript(html, out);
        Matcher sel = SELECT.matcher(html);
        while (sel.find()) {
            String name = attr(sel.group(1), "name");
            if (name == null) continue;
            Matcher opt = OPTION.matcher(sel.group(2));
            String chosen = null, chosenText = null, first = null, firstText = null;
            while (opt.find()) {
                String val = attr(opt.group(1), "value");
                String text = opt.group(2).trim();
                if (val == null) val = text;
                if (first == null) { first = val; firstText = text; }
                if (opt.group(1).toLowerCase(Locale.ROOT).contains("selected")) { chosen = val; chosenText = text; }
            }
            put(out, name, chosen != null ? chosen : first);
            put(out, name + "_label", chosenText != null ? chosenText : firstText);
        }
        Matcher in = INPUT.matcher(html);
        while (in.find()) {
            String attrs = in.group(1);
            String name = attr(attrs, "name");
            if (name == null) continue;
            String type = attr(attrs, "type");
            String value = attr(attrs, "value");
            if (type != null && (type.equalsIgnoreCase("checkbox") || type.equalsIgnoreCase("radio"))) {
                boolean on = attrs.toLowerCase(Locale.ROOT).contains("checked");
                put(out, name, on ? (value == null ? "1" : value) : "0");
            } else if (value != null) {
                put(out, name, value);
            }
            String label = labelBefore(html, in.start());
            if (label != null) put(out, name + "_label", label);
        }
    }

    /** The visible text just before a tag, which is how these pages label their fields. */
    private static final java.util.Set<String> TAG_WORDS = new java.util.HashSet<String>(java.util.Arrays.asList(
            "td", "tr", "div", "span", "th", "br", "p", "li", "b", "i", "font", "table", "tbody",
            "input", "select", "option", "form", "label", "a", "nbsp", "html", "body", "center"));

    private static String labelBefore(String html, int tagStart) {
        int end = html.lastIndexOf('>', tagStart);
        for (int tries = 0; tries < 6 && end > 0; tries++) {
            int start = html.lastIndexOf('<', end);
            if (start < 0 || start >= end) return null;
            String text = html.substring(start + 1, end).trim();
            if (text.length() > 0 && text.length() <= 40 && !text.startsWith("/")
                    && !TAG_WORDS.contains(text.toLowerCase(Locale.ROOT)))
                return text;
            end = html.lastIndexOf('>', start);
        }
        return null;
    }

    // ------------------------------------------------------------------ rules

    private static String first(Map<String, String> v, String... names) {
        for (String n : names) {
            String s = v.get(n.toLowerCase(Locale.ROOT));
            if (s != null && s.length() > 0) return s;
        }
        return null;
    }

    private static String label(Map<String, String> v, String... names) {
        for (String n : names) {
            String s = v.get((n + "_label").toLowerCase(Locale.ROOT));
            if (s != null && s.length() > 0) return s;
        }
        return null;
    }

    private static void advise(Result res, String savedUser) {
        Map<String, String> v = res.values;

        String sec = first(v, "wlansecuritymode", "securitymode", "wlanauthmode", "wlensecmode", "authmode");
        if (sec != null) {
            String up = sec.toUpperCase(Locale.ROOT);
            if (up.contains("WEP") || up.contains("TKIP") || up.equals("OPEN") || up.equals("NONE") || up.equals("0")) {
                res.items.add(new Item(
                        "تشفير الواي فاي ضعيف (" + sec + ")",
                        "المودم مضبوط على " + sec + "، وده تشفير قديم سهل كسره.",
                        "شبكة أصعب في الاختراق وكلمة سر أقوى.",
                        "الأجهزة القديمة جدًا ممكن متتصلش بعد التغيير، وساعتها ترجع الإعداد القديم.",
                        "الشبكة اللاسلكية ← الأمان ← نمط الأمان: WPA2-PSK، والتشفير: AES"));
            }
        }

        String wps = first(v, "wpsenable", "wlanwpsenable", "wpsenabled", "wpsmode");
        if (wps != null && (wps.equals("1") || wps.equalsIgnoreCase("on") || wps.equalsIgnoreCase("true")
                || wps.equalsIgnoreCase("enable") || wps.equalsIgnoreCase("enabled"))) {
            res.items.add(new Item(
                    "WPS شغّال",
                    "خاصية WPS مفتوحة على المودم (" + wps + ")، وهي أسهل باب لدخول حد على الشبكة.",
                    "تقليل فرص الدخول من غير كلمة السر.",
                    "الأجهزة اللي بتتصل بزرار WPS هتحتاج كلمة السر بعد كده.",
                    "الشبكة اللاسلكية ← WPS ← إيقاف"));
        }

        String ch = first(v, "wlanchannel", "channel", "wlanchan", "wirelesschannel");
        if (ch != null) {
            int channel = -1;
            try { channel = Integer.parseInt(ch.trim()); } catch (Exception ignored) { }
            if (channel >= 1 && channel <= 13) {
                res.items.add(new Item(
                        "قناة الواي فاي ثابتة على " + channel,
                        "القناة متحددة يدويًا على " + channel + "، والقنوات 1 و6 و11 هي الأكثر زحمة في المنازل.",
                        "لو خليتها تلقائية، المودم يختار قناة أهدى وقت التشويش.",
                        "التغيير بيعمل قطع قصير للشبكة لثواني، والأجهزة هتعيد الاتصال لوحدها.",
                        "الشبكة اللاسلكية ← القناة ← تلقائي (أو قناة بعيدة عن جيرانك)"));
            }
        }

        String bw = first(v, "wlanbandwidth", "bandwidth", "htbw", "wlanhtbw", "channelwidth");
        if (bw != null && (bw.equals("40") || bw.equalsIgnoreCase("40mhz") || bw.equals("1"))) {
            res.items.add(new Item(
                    "عرض القناة 40 ميجاهرتز على 2.4",
                    "المودم على عرض قناة واسع (" + bw + ") في نطاق 2.4، وده بياخد مساحة أكبر ويزود التشويش.",
                    "اتصال أثبت في الأماكن المزدحمة بالشبكات.",
                    "أقصى سرعة نظرية تقل شوية، لكن الاستقرار يزيد.",
                    "الشبكة اللاسلكية ← الإعدادات المتقدمة ← عرض القناة: 20 ميجاهرتز"));
        }

        String hide = first(v, "hidessid", "wlanhidessid", "ssidhidden", "hidessidenable", "hiddenssid");
        if (hide != null && (hide.equals("1") || hide.equalsIgnoreCase("on") || hide.equalsIgnoreCase("true"))) {
            res.items.add(new Item(
                    "اسم الشبكة مخفي",
                    "إخفاء الاسم مش بيحمي الشبكة، وبيخلي الأجهزة تدور عليها أكتر.",
                    "ظهور الشبكة في القائمة وسهولة الاتصال بيها.",
                    "أي جهاز متصل لازم تضيف الشبكة يدويًا بعد التغيير.",
                    "الشبكة اللاسلكية ← SSID ← إظهار الاسم"));
        }

        String dns = first(v, "dnsmode", "dnsmode_select", "primarydns", "dns1", "preferreddns");
        if (dns != null && (dns.equals("0") || dns.equalsIgnoreCase("auto") || dns.equalsIgnoreCase("dynamic"))) {
            res.items.add(new Item(
                    "خدمة الأسماء تلقائية من المشغّل",
                    "المودم بياخد DNS من الشبكة (" + dns + ")، وساعات ده أبطأ في فتح المواقع.",
                    "فتح أسرع للمواقع باستخدام DNS عام معروف.",
                    "بعض خدمات المشغّل المحلية ممكن متشتغلش لو DNS اتغيّر.",
                    "الإنترنت ← إعدادات WAN ← DNS: يدوي (1.1.1.1 و 1.0.0.1)"));
        }

        if (savedUser != null && savedUser.trim().equalsIgnoreCase("admin")) {
            res.items.add(new Item(
                    "اسم مستخدم المودم الافتراضي (admin)",
                    "التطبيق بيدخل باسم admin، وهو الاسم الافتراضي المعروف لكل مودم ZTE.",
                    "حساب إدارة أصعب في التخمين.",
                    "لازم تحدّث الاسم المحفوظ في التطبيق بعد التغيير، وإلا الدخول التلقائي يوقف.",
                    "الإدارة ← إدارة المستخدمين ← تغيير اسم المستخدم"));
        }
    }
}
