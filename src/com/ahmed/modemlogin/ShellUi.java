package com.ahmed.modemlogin;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The new five-page shell (home, landline, diagnostics, router settings, account), built entirely
 * in code with plain Android Views: no dependencies, no R references, Java 8, min API 24.
 *
 * <p>Everything shown is synthetic mock data and is labelled «بيانات تجريبية» on every page.
 * There is no WE/DSL parsing, no network access, no account data and no auto-fix here; the only
 * way out is {@link Listener}. The 150 GB plan shape is illustrative only.
 *
 * <p>Integration for the coordinator:
 * <pre>
 *   ShellUi shell = ShellUi.create(this, listener);   // or ShellUi.build(this, listener)
 *   setContentView(shell.root());
 *   shell.selectPage(ShellUi.Page.HOME);
 *   shell.setState(ShellUi.State.LOADING);            // CONTENT/EMPTY/ERROR/OFFLINE/STALE
 *   shell.setStateBarVisible(false);                  // hide the demo state switcher
 *   shell.setMockAutoResolve(false);                  // once real data drives setState()
 * </pre>
 * The shell paints its own background and follows the system light/dark mode
 * ({@code uiMode}) at build time. The manifest does not list {@code uiMode} in
 * {@code configChanges}, so a theme change recreates the activity and the shell is rebuilt with
 * the right palette; if {@code uiMode} is ever added to {@code configChanges}, rebuild the shell
 * in {@code onConfigurationChanged}. Window insets (status/navigation bars) stay the
 * coordinator's job, as with the current screen.
 *
 * <p>The palette below mirrors the {@code shell_*} colours in {@code res/values/colors.xml} and
 * {@code res/values-night/colors.xml}; keep the two in sync if either changes. The shell does not
 * read those resources, so it also works before the coordinator switches the activity theme to
 * {@code @style/shell_theme}.
 */
public final class ShellUi {

    /** The only way out of the shell. Only the router page is required. */
    public interface Listener {
        /** Open the original router page (the existing WebView flow). */
        void onOpenRouterPage();

        /** Open the existing in-app settings sheet, if the coordinator wants it reachable. */
        default void onOpenLegacySettings() { }

        /** Run the existing diagnostics flow. */
        default void onDiagnostics() { }

        /** The user asked to refresh a page (refresh/retry buttons). */
        default void onRefreshRequested(Page page) { }
    }

    public enum Page { HOME, LANDLINE, DIAGNOSTICS, ROUTER, ACCOUNT }

    /** What the content area shows. STALE keeps the content and adds a banner above it. */
    public enum State { CONTENT, LOADING, EMPTY, ERROR, OFFLINE, STALE }

    private static final String[] PAGE_TITLES = {
            "الرئيسية", "الخط الأرضي", "التشخيص", "إعدادات الراوتر", "الحساب"
    };
    private static final String MOCK_LABEL = "بيانات تجريبية";

    private final Activity activity;
    private final Listener listener;
    private final Palette p;
    private final float density;
    private final boolean dark;

    private LinearLayout root;
    private final ScrollView[] pageViews = new ScrollView[Page.values().length];
    private final LinearLayout[] navItems = new LinearLayout[Page.values().length];
    private final IconView[] navIcons = new IconView[Page.values().length];
    private final TextView[] navLabels = new TextView[Page.values().length];
    private HorizontalScrollView stateBar;
    private final Button[] stateChips = new Button[State.values().length];
    private LinearLayout staleBanner;
    private FrameLayout overlay;
    private TextView diagNote;

    private Page currentPage = Page.HOME;
    private State state = State.CONTENT;
    private boolean mockAutoResolve = true;
    private int refreshGeneration;

    private ShellUi(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        this.density = activity.getResources().getDisplayMetrics().density;
        int night = activity.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        this.dark = night == Configuration.UI_MODE_NIGHT_YES;
        this.p = dark ? Palette.dark() : Palette.light();
    }

    /** Creates the shell; keep the instance to drive page/state. */
    public static ShellUi create(Activity activity, Listener listener) {
        ShellUi shell = new ShellUi(activity, listener);
        shell.buildRoot();
        return shell;
    }

    /** Convenience for a fire-and-forget shell with no page/state control. */
    public static View build(Activity activity, Listener listener) {
        return create(activity, listener).root();
    }

    public View root() {
        return root;
    }

    public Page currentPage() {
        return currentPage;
    }

    public State state() {
        return state;
    }

    public boolean isDark() {
        return dark;
    }

    /** Shows one page and marks it selected in the bottom navigation. */
    public void selectPage(Page page) {
        currentPage = page;
        for (Page each : Page.values()) {
            boolean selected = each == page;
            pageViews[each.ordinal()].setVisibility(selected ? View.VISIBLE : View.GONE);
            navItems[each.ordinal()].setSelected(selected);
            navItems[each.ordinal()].setBackground(rounded(
                    selected ? p.selectedNavBg : 0x00000000, 14, 0, 0));
            navIcons[each.ordinal()].setColor(selected ? p.tealText : p.textDim);
            navLabels[each.ordinal()].setTextColor(selected ? p.tealText : p.textDim);
            navLabels[each.ordinal()].setTypeface(null,
                    selected ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    /**
     * Switches the content area between content and the loading/empty/error/offline card.
     * STALE keeps the current page visible under a "data may be old" banner.
     */
    public void setState(State newState) {
        state = newState;
        boolean overlayState = newState == State.LOADING || newState == State.EMPTY
                || newState == State.ERROR || newState == State.OFFLINE;
        staleBanner.setVisibility(newState == State.STALE ? View.VISIBLE : View.GONE);
        overlay.setVisibility(overlayState ? View.VISIBLE : View.GONE);
        if (overlayState) {
            overlay.removeAllViews();
            overlay.addView(stateCard(newState), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER));
        }
        for (State each : State.values()) {
            boolean selected = each == newState;
            Button chip = stateChips[each.ordinal()];
            chip.setSelected(selected);
            chip.setBackground(buttonBg(selected ? p.teal : p.chipBg,
                    selected ? p.tealPressed : p.surfaceAlt, 24));
            chip.setTextColor(selected ? p.onTeal : p.text);
        }
    }

    /** The state switcher is a demo aid; hide it once real states drive the shell. */
    public void setStateBarVisible(boolean visible) {
        stateBar.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /**
     * While true (the mock default), refresh/retry shows LOADING and returns to CONTENT after a
     * short delay so the shell can be tried without a backend. Turn it off when real data calls
     * {@link #setState(State)} itself; {@link Listener#onRefreshRequested(Page)} still fires.
     */
    public void setMockAutoResolve(boolean enabled) {
        mockAutoResolve = enabled;
    }

    // ------------------------------------------------------------------ root layout

    private void buildRoot() {
        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setBackgroundColor(p.bg);

        root.addView(header(), matchWrap());
        root.addView(stateBar(), matchWrap());
        stateBar.setVisibility(View.GONE); // demo switcher: hidden unless explicitly shown

        staleBanner = staleBanner();
        staleBanner.setVisibility(View.GONE);
        root.addView(staleBanner, matchWrap());

        FrameLayout content = new FrameLayout(activity);
        pageViews[Page.HOME.ordinal()] = page(homePage());
        pageViews[Page.LANDLINE.ordinal()] = page(landlinePage());
        pageViews[Page.DIAGNOSTICS.ordinal()] = page(diagnosticsPage());
        pageViews[Page.ROUTER.ordinal()] = page(routerPage());
        pageViews[Page.ACCOUNT.ordinal()] = page(accountPage());
        for (ScrollView pageView : pageViews) {
            content.addView(pageView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(p.bg);
        overlay.setVisibility(View.GONE);
        overlay.setPadding(dp(16), dp(16), dp(16), dp(16));
        content.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(bottomNav(), matchWrap());
        selectPage(Page.HOME);
        setState(State.CONTENT);
    }

    private View header() {
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(p.navy);
        header.setPadding(dp(16), dp(12), dp(16), dp(12));
        header.setMinimumHeight(dp(64));

        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = text("ModemLogin", 20, p.onNavy, true);
        title.setTextDirection(View.TEXT_DIRECTION_LTR);
        title.setGravity(Gravity.START);
        titles.addView(title, matchWrap());
        titles.addView(text("لوحة متابعة الخط والراوتر", 14, p.navyDim, false), matchWrap());
        header.addView(titles, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(chip(MOCK_LABEL, p.warnBg, p.warn), wrapWrap());
        return header;
    }

    /** Demo switcher for the five content states; every chip is a >=48dp touch target. */
    private View stateBar() {
        String[] labels = {"المحتوى", "جارٍ التحميل", "فارغ", "خطأ", "غير متصل", "بيانات قديمة"};
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(4));
        for (final State each : State.values()) {
            Button chip = new Button(activity);
            chip.setText(labels[each.ordinal()]);
            chip.setAllCaps(false);
            chip.setTextSize(14);
            chip.setMinHeight(dp(48));
            chip.setMinimumHeight(dp(48));
            chip.setPadding(dp(16), 0, dp(16), 0);
            chip.setContentDescription("حالة العرض: " + labels[each.ordinal()]);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    setState(each);
                }
            });
            stateChips[each.ordinal()] = chip;
            LinearLayout.LayoutParams lp = wrapWrap();
            lp.setMarginStart(dp(4));
            lp.setMarginEnd(dp(4));
            row.addView(chip, lp);
        }
        stateBar = new HorizontalScrollView(activity);
        stateBar.setHorizontalScrollBarEnabled(false);
        stateBar.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return stateBar;
    }

    private LinearLayout staleBanner() {
        LinearLayout banner = new LinearLayout(activity);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackground(rounded(p.warnBg, 0, 0, 0));
        banner.setPadding(dp(16), dp(4), dp(8), dp(4));
        TextView label = text("البيانات المعروضة قديمة — آخر تحديث منذ "
                + ltr("30") + " دقيقة (" + MOCK_LABEL + ")", 14, p.warn, true);
        banner.addView(label, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button refresh = ghostButton("تحديث");
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                requestRefresh();
            }
        });
        banner.addView(refresh, wrapWrap());
        return banner;
    }

    private View bottomNav() {
        LinearLayout nav = new LinearLayout(activity);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(p.surface);
        nav.setPadding(dp(4), dp(6), dp(4), dp(6));
        // Top hairline so the bar reads as separate from the page in both themes.
        View line = new View(activity);
        line.setBackgroundColor(p.border);
        LinearLayout wrap = new LinearLayout(activity);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        wrap.addView(nav, matchWrap());

        for (final Page page : Page.values()) {
            LinearLayout item = new LinearLayout(activity);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setMinimumHeight(dp(64));
            item.setPadding(dp(2), dp(6), dp(2), dp(6));
            item.setClickable(true);
            item.setFocusable(true);
            item.setContentDescription("التنقل: " + PAGE_TITLES[page.ordinal()]);
            IconView icon = new IconView(activity, page, dp(24));
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            item.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));
            TextView label = text(PAGE_TITLES[page.ordinal()], 12, p.textDim, false);
            label.setGravity(Gravity.CENTER);
            label.setMaxLines(1);
            item.addView(label, matchWrap());
            item.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    selectPage(page);
                }
            });
            navItems[page.ordinal()] = item;
            navIcons[page.ordinal()] = icon;
            navLabels[page.ordinal()] = label;
            nav.addView(item, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        return wrap;
    }

    // ------------------------------------------------------------------ pages (all mock)

    private LinearLayout homePage() {
        LinearLayout page = pageBody(Page.HOME,
                "نظرة سريعة على الباقة والاتصال — أرقام توضيحية فقط.");

        LinearLayout hero = new LinearLayout(activity);
        hero.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable heroBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{p.navy, p.heroTeal});
        heroBg.setCornerRadius(dp(20));
        hero.setBackground(heroBg);
        hero.setPadding(dp(20), dp(20), dp(20), dp(20));
        hero.addView(text("الباقة التجريبية", 15, p.heroDim, true), matchWrap());
        TextView remaining = text(ltr("60.0 GB"), 36, p.onNavy, true);
        remaining.setTextDirection(View.TEXT_DIRECTION_LTR);
        remaining.setGravity(Gravity.START);
        hero.addView(remaining, matchWrap());
        hero.addView(text("المتبقي من " + ltr("150 GB") + " — مستخدم " + ltr("90.0 GB")
                + " (" + ltr("60%") + ")", 15, p.onNavy, false), matchWrap());
        BarView bar = new BarView(activity, 0.40f, p.heroTrack, p.heroFill, dp(12));
        bar.setContentDescription("المتبقي 60 من 150 جيجابايت، بيانات تجريبية");
        LinearLayout.LayoutParams barLp = matchWrap();
        barLp.topMargin = dp(14);
        barLp.bottomMargin = dp(10);
        hero.addView(bar, barLp);
        hero.addView(text("التجديد: يوم " + ltr("16") + " من الشهر (تجريبي) — تبقّى "
                + ltr("12") + " يومًا", 14, p.heroDim, false), matchWrap());
        page.addView(hero, spaced());

        LinearLayout stats = new LinearLayout(activity);
        stats.setOrientation(LinearLayout.HORIZONTAL);
        stats.addView(statCard("المستخدم", "90.0 GB"), weight());
        stats.addView(statCard("المتبقي", "60.0 GB"), weightWithStartMargin());
        stats.addView(statCard("أيام متبقية", "12"), weightWithStartMargin());
        page.addView(stats, spaced());

        LinearLayout connection = card();
        connection.addView(cardTitle("حالة الاتصال"), matchWrap());
        connection.addView(statusRow("الراوتر", "متصل (تجريبي)", p.ok, p.okBg), matchWrap());
        connection.addView(valueRow("عنوان الراوتر", "192.168.1.1"), matchWrap());
        connection.addView(valueRow("آخر تحديث", "منذ 5 دقائق (تجريبي)"), matchWrap());
        page.addView(connection, spaced());

        Button router = primaryButton("صفحة الراوتر");
        router.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onOpenRouterPage();
            }
        });
        page.addView(router, spaced());
        Button refresh = ghostButton("تحديث البيانات");
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                requestRefresh();
            }
        });
        page.addView(refresh, spaced());
        return page;
    }

    private LinearLayout landlinePage() {
        LinearLayout page = pageBody(Page.LANDLINE,
                "بيانات الخط وDSL ستظهر هنا بعد ربط مصدر حقيقي — المعروض الآن تجريبي.");

        LinearLayout line = card();
        line.addView(cardTitle("الخط الأرضي"), matchWrap());
        line.addView(valueRow("رقم الخط", "02 •••• ••••"), matchWrap());
        line.addView(valueRow("الباقة", "باقة أرضي تجريبية"), matchWrap());
        line.addView(statusRow("حالة الخط", "نشط (تجريبي)", p.ok, p.okBg), matchWrap());
        page.addView(line, spaced());

        LinearLayout dsl = card();
        dsl.addView(cardTitle("قيم DSL التجريبية"), matchWrap());
        dsl.addView(note("ليست قراءة حقيقية من الخط — أرقام توضيحية لشكل العرض فقط."),
                matchWrap());
        dsl.addView(valueRow("سرعة التنزيل", "30 Mbps"), matchWrap());
        dsl.addView(valueRow("سرعة الرفع", "3 Mbps"), matchWrap());
        dsl.addView(valueRow("هامش الضوضاء", "12.5 dB"), matchWrap());
        dsl.addView(valueRow("التوهين", "18.0 dB"), matchWrap());
        page.addView(dsl, spaced());

        page.addView(noteCard("لن تظهر قيم حقيقية هنا إلا بعد ربط مصدر رسمي أو قراءة "
                + "موثّقة من الراوتر، ولن تُخترع أرقام في غياب المصدر."), spaced());
        Button refresh = ghostButton("تحديث");
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                requestRefresh();
            }
        });
        page.addView(refresh, spaced());
        return page;
    }

    private LinearLayout diagnosticsPage() {
        LinearLayout page = pageBody(Page.DIAGNOSTICS,
                "فحوصات الاتصال — النتائج المعروضة تجريبية حتى يُربط الفحص الحقيقي.");

        LinearLayout checks = card();
        checks.addView(cardTitle("فحوصات تجريبية"), matchWrap());
        checks.addView(statusRow("الوصول إلى الراوتر", "ناجح (تجريبي)", p.ok, p.okBg),
                matchWrap());
        checks.addView(statusRow("أسماء النطاقات DNS", "ناجح (تجريبي)", p.ok, p.okBg),
                matchWrap());
        checks.addView(statusRow("الإنترنت", "بطيء (تجريبي)", p.warn, p.warnBg), matchWrap());
        checks.addView(valueRow("زمن الاستجابة للراوتر", "8 ms"), matchWrap());
        page.addView(checks, spaced());

        Button run = primaryButton("تشغيل التشخيص");
        run.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                diagNote.setText("أُرسل طلب التشخيص (" + MOCK_LABEL + ").");
                if (listener != null) listener.onDiagnostics();
            }
        });
        page.addView(run, spaced());
        diagNote = note("لا يتم تنفيذ أي إصلاح تلقائي من هذه الصفحة.");
        page.addView(diagNote, spaced());
        return page;
    }

    private LinearLayout routerPage() {
        LinearLayout page = pageBody(Page.ROUTER,
                "مراجعة إعدادات الراوتر وتوصيات للقراءة فقط — لا تغيير تلقائي.");

        LinearLayout info = card();
        info.addView(cardTitle("الراوتر"), matchWrap());
        info.addView(valueRow("الموديل", "ZTE ZXHN H168N"), matchWrap());
        info.addView(valueRow("العنوان", "192.168.1.1"), matchWrap());
        info.addView(statusRow("الجلسة", "غير مسجّل (تجريبي)", p.info, p.infoBg), matchWrap());
        page.addView(info, spaced());

        LinearLayout advice = card();
        advice.addView(cardTitle("توصيات تجريبية"), matchWrap());
        advice.addView(statusRow("قناة الواي فاي", "توصية فقط", p.warn, p.warnBg), matchWrap());
        advice.addView(note("مثال لشكل التوصية: تُعرض مع سببها ومكسبها وخطرها، ولا تُطبَّق "
                + "أي إعدادات تلقائيًا — التطبيق يكون يدويًا من صفحة الراوتر بعد نسخة احتياطية "
                + "وإمكانية تراجع موثّقة."), matchWrap());
        page.addView(advice, spaced());

        Button router = primaryButton("صفحة الراوتر");
        router.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onOpenRouterPage();
            }
        });
        page.addView(router, spaced());
        Button legacy = ghostButton("إعدادات التطبيق الحالية");
        legacy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onOpenLegacySettings();
            }
        });
        page.addView(legacy, spaced());
        return page;
    }

    private LinearLayout accountPage() {
        LinearLayout page = pageBody(Page.ACCOUNT,
                "حالة ربط الحساب — لا توجد بيانات حساب حقيقية في هذه الواجهة.");

        LinearLayout account = card();
        account.addView(cardTitle("الحساب التجريبي"), matchWrap());
        account.addView(valueRow("المعرّف", "••••••"), matchWrap());
        account.addView(statusRow("مصدر البيانات", "غير مرتبط بعد", p.info, p.infoBg),
                matchWrap());
        account.addView(valueRow("حفظ الجلسة", "معطّل (تجريبي)"), matchWrap());
        account.addView(valueRow("آخر مزامنة", "لا يوجد"), matchWrap());
        page.addView(account, spaced());

        Button link = primaryButton("ربط الحساب لاحقًا");
        link.setEnabled(false);
        link.setAlpha(0.55f);
        link.setContentDescription("ربط الحساب لاحقًا، غير مفعّل بعد");
        page.addView(link, spaced());
        page.addView(noteCard("سيُفعَّل الربط بعد اعتماد مصدر رسمي فقط، وستسجّل الدخول "
                + "بنفسك — لن تُطلب كلمة المرور داخل هذه الواجهة ولن تُحفظ هنا."), spaced());
        return page;
    }

    // ------------------------------------------------------------------ state card

    private View stateCard(State forState) {
        LinearLayout card = card();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(24), dp(28), dp(24), dp(24));

        String title;
        String body;
        String action = null;
        int symbolColor;
        int symbolBg;
        String symbol;
        switch (forState) {
            case LOADING:
                title = "جارٍ التحميل…";
                body = "يتم جلب البيانات (" + MOCK_LABEL + ").";
                symbol = null;
                symbolColor = p.info;
                symbolBg = p.infoBg;
                break;
            case EMPTY:
                title = "لا توجد بيانات بعد";
                body = "لم يصل أي محتوى لهذه الصفحة بعد (" + MOCK_LABEL + ").";
                action = "تحديث";
                symbol = "—";
                symbolColor = p.info;
                symbolBg = p.infoBg;
                break;
            case ERROR:
                title = "حدث خطأ";
                body = "تعذّر تحميل بيانات هذه الصفحة (" + MOCK_LABEL + "). جرّب مرة أخرى.";
                action = "إعادة المحاولة";
                symbol = "!";
                symbolColor = p.bad;
                symbolBg = p.badBg;
                break;
            case OFFLINE:
            default:
                title = "غير متصل";
                body = "لا يوجد اتصال حاليًا (" + MOCK_LABEL + "). تأكد أنك على شبكة "
                        + "الواي فاي الخاصة بالراوتر ثم أعد المحاولة.";
                action = "إعادة المحاولة";
                symbol = "×";
                symbolColor = p.warn;
                symbolBg = p.warnBg;
                break;
        }

        if (forState == State.LOADING) {
            ProgressBar spinner = new ProgressBar(activity);
            spinner.setIndeterminate(true);
            spinner.setContentDescription(title);
            card.addView(spinner, new LinearLayout.LayoutParams(dp(48), dp(48)));
        } else {
            TextView badge = text(symbol, 26, symbolColor, true);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(oval(symbolBg));
            badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            card.addView(badge, new LinearLayout.LayoutParams(dp(56), dp(56)));
        }
        TextView titleView = text(title, 19, p.text, true);
        titleView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = matchWrap();
        titleLp.topMargin = dp(16);
        card.addView(titleView, titleLp);
        TextView bodyView = text(body, 15, p.textDim, false);
        bodyView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams bodyLp = matchWrap();
        bodyLp.topMargin = dp(8);
        card.addView(bodyView, bodyLp);
        if (action != null) {
            Button retry = primaryButton(action);
            retry.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    requestRefresh();
                }
            });
            LinearLayout.LayoutParams retryLp = matchWrap();
            retryLp.topMargin = dp(20);
            card.addView(retry, retryLp);
        }
        card.setContentDescription(title + ". " + body);
        return card;
    }

    private void requestRefresh() {
        if (listener != null) listener.onRefreshRequested(currentPage);
        if (!mockAutoResolve) return;
        final int generation = ++refreshGeneration;
        setState(State.LOADING);
        root.postDelayed(new Runnable() {
            @Override public void run() {
                if (generation == refreshGeneration && state == State.LOADING) {
                    setState(State.CONTENT);
                }
            }
        }, 900);
    }

    // ------------------------------------------------------------------ building blocks

    private ScrollView page(LinearLayout body) {
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.addView(body, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    /** Page scaffold: title, mock chip, subtitle. Every page carries the mock label. */
    private LinearLayout pageBody(Page page, String subtitle) {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(16), dp(16), dp(24));

        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(text(PAGE_TITLES[page.ordinal()], 24, p.text, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleRow.addView(chip(MOCK_LABEL, p.warnBg, p.warn), wrapWrap());
        body.addView(titleRow, matchWrap());
        LinearLayout.LayoutParams subLp = matchWrap();
        subLp.topMargin = dp(4);
        subLp.bottomMargin = dp(4);
        body.addView(text(subtitle, 15, p.textDim, false), subLp);
        return body;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(p.surface, 16, p.border, 1));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        if (Build.VERSION.SDK_INT >= 21) card.setElevation(dp(1));
        return card;
    }

    private View noteCard(String message) {
        LinearLayout card = card();
        card.addView(note(message), matchWrap());
        return card;
    }

    private TextView cardTitle(String title) {
        TextView view = text(title, 17, p.text, true);
        view.setPadding(0, 0, 0, dp(8));
        return view;
    }

    private TextView note(String message) {
        return text(message, 14, p.textDim, false);
    }

    /** Label at the start (right in RTL), LTR value at the end (left). Row is >=48dp tall. */
    private View valueRow(String label, String value) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        row.addView(text(label, 15, p.textDim, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView valueView = text(ltr(value), 15, p.text, true);
        valueView.setTextDirection(View.TEXT_DIRECTION_LTR);
        valueView.setGravity(Gravity.END);
        row.addView(valueView, wrapWrap());
        return row;
    }

    private View statusRow(String label, String status, int fg, int bg) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        row.addView(text(label, 15, p.textDim, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(chip(status, bg, fg), wrapWrap());
        return row;
    }

    private View statCard(String label, String value) {
        LinearLayout card = card();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(8), dp(14), dp(8), dp(14));
        TextView valueView = text(ltr(value), 18, p.text, true);
        valueView.setTextDirection(View.TEXT_DIRECTION_LTR);
        valueView.setGravity(Gravity.CENTER);
        card.addView(valueView, matchWrap());
        TextView labelView = text(label, 13, p.textDim, false);
        labelView.setGravity(Gravity.CENTER);
        card.addView(labelView, matchWrap());
        return card;
    }

    private TextView chip(String label, int bg, int fg) {
        TextView chip = text(label, 13, fg, true);
        chip.setGravity(Gravity.CENTER);
        chip.setBackground(rounded(bg, 999, 0, 0));
        chip.setPadding(dp(12), dp(6), dp(12), dp(6));
        chip.setMinHeight(dp(32));
        return chip;
    }

    private Button primaryButton(String label) {
        Button button = baseButton(label);
        button.setBackground(buttonBg(p.teal, p.tealPressed, 14));
        button.setTextColor(p.onTeal);
        return button;
    }

    private Button ghostButton(String label) {
        Button button = baseButton(label);
        button.setBackground(buttonBg(p.surface, p.surfaceAlt, 14));
        button.setTextColor(p.tealText);
        return button;
    }

    private Button baseButton(String label) {
        Button button = new Button(activity);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(16);
        button.setTypeface(null, Typeface.BOLD);
        button.setMinHeight(dp(52));
        button.setMinimumHeight(dp(52));
        button.setPadding(dp(20), 0, dp(20), 0);
        return button;
    }

    private StateListDrawable buttonBg(int normal, int pressed, int radiusDp) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed},
                rounded(pressed, radiusDp, 0, 0));
        states.addState(new int[]{}, rounded(normal, radiusDp, 0, 0));
        return states;
    }

    private GradientDrawable rounded(int fill, int radiusDp, int stroke, int strokeDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) drawable.setStroke(dp(strokeDp), stroke);
        return drawable;
    }

    private GradientDrawable oval(int fill) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(fill);
        return drawable;
    }

    private TextView text(String value, int sp, int color, boolean bold) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setGravity(Gravity.START);
        view.setTextDirection(View.TEXT_DIRECTION_RTL);
        if (bold) view.setTypeface(null, Typeface.BOLD);
        view.setLineSpacing(0, 1.15f);
        return view;
    }

    /** Keeps a number/unit one left-to-right run inside Arabic text (same trick as Bidi). */
    private static String ltr(String s) {
        return "\u2066" + s + "\u2069";
    }

    private int dp(int value) {
        return Math.round(value * density);
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams spaced() {
        LinearLayout.LayoutParams lp = matchWrap();
        lp.topMargin = dp(12);
        return lp;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private LinearLayout.LayoutParams weightWithStartMargin() {
        LinearLayout.LayoutParams lp = weight();
        lp.setMarginStart(dp(10));
        return lp;
    }

    // ------------------------------------------------------------------ palette

    /** Teal/navy palette. Mirrors the shell_* resources; keep both in sync. */
    private static final class Palette {
        final int bg, surface, surfaceAlt, text, textDim, border;
        final int teal, tealPressed, onTeal, tealText;
        final int navy, onNavy, navyDim, heroTeal, heroTrack, heroFill, heroDim;
        final int ok, okBg, warn, warnBg, bad, badBg, info, infoBg;
        final int chipBg, selectedNavBg;

        private Palette(int[] c) {
            bg = c[0]; surface = c[1]; surfaceAlt = c[2]; text = c[3]; textDim = c[4];
            border = c[5]; teal = c[6]; tealPressed = c[7]; onTeal = c[8]; tealText = c[9];
            navy = c[10]; onNavy = c[11]; navyDim = c[12]; heroTeal = c[13];
            heroTrack = c[14]; heroFill = c[15]; ok = c[16]; okBg = c[17]; warn = c[18];
            warnBg = c[19]; bad = c[20]; badBg = c[21]; info = c[22]; infoBg = c[23];
            chipBg = c[24]; selectedNavBg = c[25]; heroDim = c[26];
        }

        static Palette light() {
            return new Palette(new int[]{
                    0xFFF4F7F9, 0xFFFFFFFF, 0xFFE9F2F5, 0xFF102A43, 0xFF42566B, 0xFFC7D6DF,
                    0xFF00695C, 0xFF004D40, 0xFFFFFFFF, 0xFF00695C,
                    0xFF0B2A4A, 0xFFFFFFFF, 0xFFB9CFE2, 0xFF00796B, 0xFF3D5A73, 0xFF4FD8C4,
                    0xFF1B6B3A, 0xFFE1F1E6, 0xFF7A5200, 0xFFFFF0D2, 0xFFB3261E, 0xFFFBE9E7,
                    0xFF0B4F8A, 0xFFE0EDF9, 0xFFE9F2F5, 0xFFDDF0EC, 0xFFE3F0F8});
        }

        static Palette dark() {
            return new Palette(new int[]{
                    0xFF0A1622, 0xFF122636, 0xFF1A3247, 0xFFEAF2F7, 0xFFA9BECD, 0xFF2A4559,
                    0xFF35C9B8, 0xFF2AA695, 0xFF04211C, 0xFF4FD8C4,
                    0xFF0E2236, 0xFFEAF2F7, 0xFF9FB8CC, 0xFF0B4F45, 0xFF24404F, 0xFF4FD8C4,
                    0xFF6FD598, 0xFF14352A, 0xFFFFC46B, 0xFF3A2E12, 0xFFFF9D94, 0xFF3D1E1B,
                    0xFF8FC3F5, 0xFF16324A, 0xFF1A3247, 0xFF14423C, 0xFFB9D2E4});
        }
    }

    // ------------------------------------------------------------------ drawn views

    /** Quota track/fill bar; fraction is the remaining share. */
    private static final class BarView extends View {
        private final float fraction;
        private final int trackColor;
        private final int fillColor;
        private final int heightPx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        BarView(Activity activity, float fraction, int trackColor, int fillColor, int heightPx) {
            super(activity);
            this.fraction = Math.max(0f, Math.min(1f, fraction));
            this.trackColor = trackColor;
            this.fillColor = fillColor;
            this.heightPx = heightPx;
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), heightPx);
        }

        @Override protected void onDraw(Canvas canvas) {
            float r = getHeight() / 2f;
            paint.setColor(trackColor);
            canvas.drawRoundRect(new RectF(0, 0, getWidth(), getHeight()), r, r, paint);
            if (fraction > 0f) {
                paint.setColor(fillColor);
                float fillWidth = Math.max(getHeight(), getWidth() * fraction);
                // RTL shell: the remaining share grows from the right (start) edge.
                canvas.drawRoundRect(new RectF(getWidth() - fillWidth, 0,
                        getWidth(), getHeight()), r, r, paint);
            }
        }
    }

    /** Simple stroke icons for the bottom navigation, drawn so no assets are needed. */
    private static final class IconView extends View {
        private final Page page;
        private final int sizePx;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        IconView(Activity activity, Page page, int sizePx) {
            super(activity);
            this.page = page;
            this.sizePx = sizePx;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
        }

        void setColor(int color) {
            stroke.setColor(color);
            fill.setColor(color);
            invalidate();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(sizePx, sizePx);
        }

        @Override protected void onDraw(Canvas canvas) {
            float s = getWidth() / 24f;
            stroke.setStrokeWidth(1.9f * s);
            Path path = new Path();
            switch (page) {
                case HOME:
                    path.moveTo(4 * s, 11 * s);
                    path.lineTo(12 * s, 4 * s);
                    path.lineTo(20 * s, 11 * s);
                    path.moveTo(6.5f * s, 9.5f * s);
                    path.lineTo(6.5f * s, 20 * s);
                    path.lineTo(17.5f * s, 20 * s);
                    path.lineTo(17.5f * s, 9.5f * s);
                    path.moveTo(10.5f * s, 20 * s);
                    path.lineTo(10.5f * s, 15 * s);
                    path.lineTo(13.5f * s, 15 * s);
                    path.lineTo(13.5f * s, 20 * s);
                    canvas.drawPath(path, stroke);
                    break;
                case LANDLINE:
                    // Telephone pole with sagging wires.
                    path.moveTo(12 * s, 21 * s);
                    path.lineTo(12 * s, 5 * s);
                    path.moveTo(5 * s, 7 * s);
                    path.lineTo(19 * s, 7 * s);
                    path.moveTo(5 * s, 7 * s);
                    path.quadTo(8.5f * s, 10.5f * s, 12 * s, 7 * s);
                    path.quadTo(15.5f * s, 10.5f * s, 19 * s, 7 * s);
                    canvas.drawPath(path, stroke);
                    canvas.drawCircle(6.5f * s, 7 * s, 1.1f * s, fill);
                    canvas.drawCircle(17.5f * s, 7 * s, 1.1f * s, fill);
                    break;
                case DIAGNOSTICS:
                    path.moveTo(3 * s, 12 * s);
                    path.lineTo(8 * s, 12 * s);
                    path.lineTo(10.5f * s, 6 * s);
                    path.lineTo(14 * s, 18 * s);
                    path.lineTo(16 * s, 12 * s);
                    path.lineTo(21 * s, 12 * s);
                    canvas.drawPath(path, stroke);
                    break;
                case ROUTER:
                    path.moveTo(8 * s, 10 * s);
                    path.lineTo(6 * s, 4 * s);
                    path.moveTo(16 * s, 10 * s);
                    path.lineTo(18 * s, 4 * s);
                    canvas.drawPath(path, stroke);
                    canvas.drawRoundRect(new RectF(4 * s, 10 * s, 20 * s, 19 * s),
                            2 * s, 2 * s, stroke);
                    canvas.drawCircle(8 * s, 14.5f * s, 1.1f * s, fill);
                    canvas.drawCircle(12 * s, 14.5f * s, 1.1f * s, fill);
                    break;
                case ACCOUNT:
                default:
                    canvas.drawCircle(12 * s, 8 * s, 3.5f * s, stroke);
                    path.addArc(new RectF(5 * s, 13 * s, 19 * s, 25 * s), 180, 180);
                    canvas.drawPath(path, stroke);
                    break;
            }
        }
    }
}
