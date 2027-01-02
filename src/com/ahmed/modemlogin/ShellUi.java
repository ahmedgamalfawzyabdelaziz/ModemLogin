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
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The new five-page shell (home, landline, diagnostics, router settings, account), built entirely
 * in code with plain Android Views: no dependencies, no R references, Java 8, min API 24.
 *
 * <p>Home, Landline and Account render {@link RealData.View}: a null snapshot is shown as
 * «لسه ما اتصلتش» / «غير متاح», never replaced by mock numbers. Diagnostics and Router Settings render real local state; unavailable router
 * capabilities are stated plainly instead of mocked. No network access or
 * auto-fix lives here; the only way out is {@link Listener}.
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

        /** Read-only router discovery (GET pages only, after the user signed in). */
        default void onDiscoverRouter() { }

        /** Share the redacted snapshot export. */
        default void onExportSnapshots() { }

        /** Share a redacted diagnostics .txt chosen by the user; never uploaded. */
        default void onExportDiagnostics() { }

        /** Delete the locally saved last-discovery trace (coordinator confirms first). */
        default void onDeleteDiagnostics() { }

        /** Open the official WE portal (user signs in personally; saved login autofills there). */
        default void onOpenWe() { }

        /** Save WE credentials / enable keep-connected (user choice, never forced). */
        default void onSaveWeCredentials() { }

        /** Delete saved WE credentials/session (coordinator confirms first). */
        default void onDeleteWeData() { }

        /** Delete all local snapshots (the coordinator confirms first). */
        default void onDeleteSnapshots() { }

        /** Primary update action: check, download/resume, or install, by state. */
        default void onUpdatePrimary() { }

        /** Secondary update action: cancel a download, or re-check. */
        default void onUpdateSecondary() { }
        /** Request Wi-Fi name/password change; coordinator enforces backup/rollback gate. */
        default void onWifiChangeRequest() { }
        /** Request guest-network toggle; coordinator enforces backup/rollback gate. */
        default void onGuestToggleRequest() { }
        /** Request guest-network limit; coordinator enforces backup/rollback gate. */
        default void onGuestLimitRequest() { }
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
    private boolean diagnosticsTraceExists;
    private boolean weCredentialsSaved;
    private boolean weKeepSession = true;

    private RealData.View data;
    private UpdateManager.View updateView;
    private TextView updateStatus;
    private TextView updateDetail;
    private WavyProgressView updateProgress;
    private TextView updateProgressText;
    private Button updatePrimary;
    private Button updateSecondary;
    private TextView headerChip;
    private Page currentPage = Page.HOME;
    private State state = State.CONTENT;
    private boolean mockAutoResolve = true;
    private int refreshGeneration;

    private ShellUi(Activity activity, Listener listener, RealData.View data) {
        this.activity = activity;
        this.listener = listener;
        this.data = data == null
                ? new RealData.View(null, null, null, null, null, 0) : data;
        this.density = activity.getResources().getDisplayMetrics().density;
        int night = activity.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        this.dark = night == Configuration.UI_MODE_NIGHT_YES;
        this.p = dark ? Palette.dark() : Palette.light();
    }

    /** Creates the shell; keep the instance to drive page/state. */
    public static ShellUi create(Activity activity, Listener listener) {
        return create(activity, listener, null);
    }

    public static ShellUi create(Activity activity, Listener listener, RealData.View data) {
        ShellUi shell = new ShellUi(activity, listener, data);
        shell.buildRoot();
        return shell;
    }

    /**
     * Updates only the update card views. Download ticks must never rebuild pages:
     * that would lose scroll/focus and flicker. A full account rebuild (updateData)
     * re-renders the same snapshot, so navigation/recreation keep the progress.
     */
    public void setUpdateView(UpdateManager.View view) {
        updateView = view;
        renderUpdateCard();
    }

    private void renderUpdateCard() {
        if (updateView == null || updateStatus == null) return;
        updateStatus.setText(updateView.status);
        updateDetail.setText(updateView.detail);
        boolean showProgress = updateView.percent != -2;
        updateProgress.setVisibility(showProgress ? View.VISIBLE : View.GONE);
        updateProgressText.setVisibility(showProgress ? View.VISIBLE : View.GONE);
        if (showProgress) {
            boolean indeterminate = updateView.percent < 0;
            if (indeterminate) updateProgress.setIndeterminate();
            else updateProgress.setPercent(updateView.percent);
            StringBuilder line = new StringBuilder();
            if (indeterminate) line.append("الحجم الكلي غير معروف من السيرفر");
            else line.append(ltr(updateView.percent + "%"));
            line.append(" · ").append(ltr(UpdateManager.humanBytes(updateView.downloaded)));
            if (updateView.total > 0) {
                line.append(" من ").append(ltr(UpdateManager.humanBytes(updateView.total)));
            }
            if (updateView.speed > 0) {
                line.append(" · ").append(ltr(UpdateManager.humanBytes(updateView.speed) + "/s"));
            }
            updateProgressText.setText(line.toString());
            updateProgress.setContentDescription("تقدم تنزيل التحديث: " + line);
        }
        if (updateView.primaryLabel == null) {
            updatePrimary.setVisibility(View.GONE);
        } else {
            updatePrimary.setVisibility(View.VISIBLE);
            updatePrimary.setText(updateView.primaryLabel);
            updatePrimary.setEnabled(updateView.primaryEnabled);
            updatePrimary.setAlpha(updateView.primaryEnabled ? 1f : 0.55f);
            updatePrimary.setContentDescription(updateView.primaryLabel);
        }
        if (updateView.secondaryLabel == null) {
            updateSecondary.setVisibility(View.GONE);
        } else {
            updateSecondary.setVisibility(View.VISIBLE);
            updateSecondary.setText(updateView.secondaryLabel);
            updateSecondary.setContentDescription(updateView.secondaryLabel);
        }
    }

    private LinearLayout updateCard() {
        LinearLayout card = card();
        card.addView(cardTitle("تحديث التطبيق"), matchWrap());
        String current = updateView == null ? "غير معروف" : updateView.currentVersion;
        card.addView(valueRow("الإصدار الحالي", current), matchWrap());
        updateStatus = text("", 16, p.text, true);
        LinearLayout.LayoutParams statusLp = matchWrap();
        statusLp.topMargin = dp(8);
        card.addView(updateStatus, statusLp);
        updateDetail = note("");
        LinearLayout.LayoutParams detailLp = matchWrap();
        detailLp.topMargin = dp(4);
        card.addView(updateDetail, detailLp);
        updateProgress = new WavyProgressView(activity, p.surfaceAlt, p.teal);
        LinearLayout.LayoutParams progressLp = matchWrap();
        progressLp.topMargin = dp(12);
        card.addView(updateProgress, progressLp);
        updateProgressText = text("", 14, p.textDim, false);
        updateProgressText.setTextDirection(View.TEXT_DIRECTION_RTL);
        LinearLayout.LayoutParams progressTextLp = matchWrap();
        progressTextLp.topMargin = dp(6);
        card.addView(updateProgressText, progressTextLp);
        updatePrimary = primaryButton("التحقق من التحديثات");
        updatePrimary.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onUpdatePrimary();
            }
        });
        LinearLayout.LayoutParams primaryLp = matchWrap();
        primaryLp.topMargin = dp(12);
        card.addView(updatePrimary, primaryLp);
        updateSecondary = ghostButton("");
        updateSecondary.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onUpdateSecondary();
            }
        });
        LinearLayout.LayoutParams secondaryLp = matchWrap();
        secondaryLp.topMargin = dp(8);
        card.addView(updateSecondary, secondaryLp);
        renderUpdateCard();
        return card;
    }

    /** Re-renders the real-data pages in place, preserving page and overlay state. */
    public void updateData(RealData.View newData) {
        data = newData == null ? new RealData.View(null, null, null, null, null, 0) : newData;
        if (headerChip != null) {
            headerChip.setText("قراءة فقط");
        }
        replacePage(Page.HOME, homePage());
        replacePage(Page.LANDLINE, landlinePage());
        String note = diagNote == null ? null : String.valueOf(diagNote.getText());
        replacePage(Page.DIAGNOSTICS, diagnosticsPage());
        if (note != null && diagNote != null) diagNote.setText(note);
        replacePage(Page.ACCOUNT, accountPage());
        selectPage(currentPage);
    }

    private void replacePage(Page page, LinearLayout body) {
        ScrollView scroll = pageViews[page.ordinal()];
        if (scroll == null) return;
        final int scrollY = scroll.getScrollY();
        scroll.removeAllViews();
        scroll.addView(body, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (scrollY > 0) scroll.post(new Runnable() {
            @Override public void run() { scroll.scrollTo(0, scrollY); }
        });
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
        headerChip = chip("قراءة فقط", p.warnBg, p.warn);
        header.addView(headerChip, wrapWrap());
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

    // ------------------------------------------------------------------ pages

    private LinearLayout homePage() {
        LinearLayout page = pageBody(Page.HOME,
                "باقة WE الرسمية وحالة الراوتر — الحقيقي فقط، وغير المعروف يظهر غير متاح.");
        if (data.message != null) page.addView(noteCard(data.message), spaced());
        if (data.busy) page.addView(busyWave(data.message != null ? data.message
                : "جارٍ اكتشاف بيانات الراوتر قراءة فقط…"), spaced());

        LinearLayout hero = new LinearLayout(activity);
        hero.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable heroBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{p.navy, p.heroTeal});
        heroBg.setCornerRadius(dp(20));
        hero.setBackground(heroBg);
        hero.setPadding(dp(20), dp(20), dp(20), dp(20));
        RealData.QuotaSnapshot quota = data.quota;
        if (quota == null) {
            hero.addView(text("باقة WE", 15, p.heroDim, true), matchWrap());
            hero.addView(text("لسه ما اتصلتش", 30, p.onNavy, true), matchWrap());
            hero.addView(text("مفيش قراءة رسمية محفوظة لسه، فمفيش أرقام معروضة. "
                    + "افتح WE الرسمي من صفحة الحساب وسجّل دخولك بنفسك، "
                    + "وبعدين دوس قراءة الباقة.",
                    15, p.onNavy, false), matchWrap());
        } else {
            hero.addView(text(quota.plan == null ? (quota.source == RealData.Source.WE_OFFICIAL ? "باقة WE الرسمية" : "باقة WE") : quota.plan,
                    15, p.heroDim, true), matchWrap());
            TextView remaining = text(ltr(fmtQuota(quota.remaining(), quota.remainingDecimals)
                    + " GB"), 36, p.onNavy, true);
            remaining.setTextDirection(View.TEXT_DIRECTION_LTR);
            remaining.setGravity(Gravity.START);
            hero.addView(remaining, matchWrap());
            hero.addView(text("المتبقي من " + ltr(fmtQuota(quota.total(), quota.totalDecimals)
                    + " GB")
                    + " — مستخدم " + ltr(fmtQuota(quota.used(), quota.usedDecimals) + " GB")
                    + " (" + ltr(fmtPercent(quota) + "%") + ")",
                    15, p.onNavy, false), matchWrap());
            if (quota.roundedWholeGb()) {
                hero.addView(text("قيم البطاقة مقربة لأقرب جيجا كما تعرضها WE؛ "
                        + "الإجمالي من اسم الباقة الصريح.", 13, p.heroDim, false), matchWrap());
            }
            Double remainingPercent = quota.remainingPercent();
            BarView bar = new BarView(activity,
                    remainingPercent == null ? 0f : remainingPercent.floatValue() / 100f,
                    p.heroTrack, p.heroFill, dp(12));
            bar.setContentDescription("المتبقي من باقة WE الرسمية");
            LinearLayout.LayoutParams barLp = matchWrap();
            barLp.topMargin = dp(14);
            barLp.bottomMargin = dp(10);
            hero.addView(bar, barLp);
            long nowMs = System.currentTimeMillis();
            Long days = quota.daysToRenewal(nowMs);
            boolean renewalPast = quota.renewalAtMs != null
                    && quota.renewalAtMs <= nowMs;
            String renewalText;
            if (quota.renewalAtMs != null && !renewalPast) {
                renewalText = "التجديد الرسمي من WE: " + dateText(quota.renewalAtMs)
                        + " (بعد " + ltr(String.valueOf(days)) + " يوم)";
            } else if (renewalPast) {
                renewalText = "تاريخ التجديد الرسمي المسجل عدى؛ محتاج قراءة WE جديدة";
            } else {
                long rule = RealData.nextUserRuleRenewalMs(nowMs);
                long ruleDays = Math.max(0, (rule - nowMs + 86399999L) / 86400000L);
                String endDate = new java.text.SimpleDateFormat("yyyy-MM-dd",
                        java.util.Locale.US).format(new java.util.Date(rule - 86400000L));
                renewalText = "تنتهي بنهاية " + endDate
                        + "، والتجديد " + dateText(rule)
                        + " (بعد " + ltr(String.valueOf(ruleDays)) + " يوم؛ "
                        + "بحسب قاعدتك: WE تكتب 15 لأن الباقة تنتهي بنهاية يوم 15، "
                        + "وعند 12:00 ص يبدأ يوم 16 وهو موعد التجديد. "
                        + "مش قراءة WE رسمية — التاريخ مش مكتوب في صفحة WE الحالية، "
                        + "ولو ظهر في Usage Details هيتقدّم على القاعدة)";
            }
            hero.addView(text(renewalText, 14, p.heroDim, false), matchWrap());
            hero.addView(text("آخر قراءة رسمية: " + dateText(quota.atMs)
                            + (isStale(quota.atMs) ? " (قديمة — مش قراءة حالية)" : ""),
                    14, p.heroDim, false), matchWrap());
            if (data.forecast != null && !renewalPast
                    && data.forecast.exhaustionAtMs > System.currentTimeMillis()) {
                boolean beforeRenewal = quota.renewalAtMs == null
                        || data.forecast.exhaustionAtMs <= quota.renewalAtMs;
                hero.addView(text("متوسط الاستخدام " + ltr(fmt(data.forecast.dailyGb) + " GB")
                        + " في اليوم (من " + ltr(String.valueOf(data.forecast.snapshotsUsed))
                        + " قراءات حقيقية)، و"
                        + (beforeRenewal
                                ? "النفاد المتوقع " + dateText(data.forecast.exhaustionAtMs)
                                : "الإيقاع الحالي يكفي لحد التجديد"),
                        14, p.heroDim, false), matchWrap());
            }
        }
        page.addView(hero, spaced());

        LinearLayout connection = card();
        connection.addView(cardTitle("الراوتر والخط"), matchWrap());
        connection.addView(statusRow("قراءة الراوتر",
                data.dsl != null ? RealData.freshnessLabel(data.dsl.atMs,
                        System.currentTimeMillis())
                        : data.devices != null ? RealData.freshnessLabel(
                                data.devices.atMs, System.currentTimeMillis())
                        : "لسه ما اتصلتش",
                data.dsl != null || data.devices != null ? p.ok : p.info,
                data.dsl != null || data.devices != null ? p.okBg : p.infoBg), matchWrap());
        connection.addView(valueRow("عنوان الراوتر", "192.168.1.1"), matchWrap());
        connection.addView(valueRow("أجهزة معروفة",
                data.devices == null ? "غير متاح"
                        : String.valueOf(data.devices.devices.size())), matchWrap());
        connection.addView(valueRow("حالة الخط",
                data.dsl == null ? "غير متاح" : textOrUnknown(data.dsl.linkStatus)), matchWrap());
        connection.addView(pairHeader(), matchWrap());
        connection.addView(pairRow("سرعة المزامنة",
                data.dsl == null ? "غير متاح" : rateText(data.dsl.downKbps),
                data.dsl == null ? "غير متاح" : rateText(data.dsl.upKbps)), matchWrap());
        if (data.dsl != null) {
            connection.addView(valueRow("وقت قراءة الخط",
                    RealData.freshnessLabel(data.dsl.atMs,
                            System.currentTimeMillis())), matchWrap());
        }
        page.addView(connection, spaced());

        Button router = primaryButton("صفحة الراوتر");
        router.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onOpenRouterPage();
            }
        });
        page.addView(router, spaced());
        Button discover = ghostButton(data.busy ? "إلغاء التحديث" : "تحديث الآن");
        discover.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onDiscoverRouter();
            }
        });
        page.addView(discover, spaced());
        page.addView(noteCard("الاكتشاف بيقرأ صفحات الراوتر بعد تسجيل دخولك بس، "
                + "ومش بيغيّر أي إعداد. لو الحقول مش موجودة هتظهر غير متاحة."),
                spaced());
        return page;
    }

    private LinearLayout landlinePage() {
        LinearLayout page = pageBody(Page.LANDLINE,
                "قيم DSL والأجهزة من صفحات الراوتر قراءة فقط — غير المقروء يظهر غير متاح.");
        if (data.message != null) page.addView(noteCard(data.message), spaced());
        if (data.busy) page.addView(busyWave(data.message != null ? data.message
                : "جارٍ اكتشاف بيانات الراوتر قراءة فقط…"), spaced());

        LinearLayout dslCard = card();
        dslCard.addView(cardTitle("الخط الأرضي وDSL"), matchWrap());
        RealData.DslSnapshot dsl = data.dsl;
        if (dsl == null) {
            dslCard.addView(statusRow("حالة القراءة", "لسه ما اتصلتش", p.info, p.infoBg),
                    matchWrap());
            dslCard.addView(note("مفيش قراءة DSL حقيقية محفوظة لسه. افتح صفحة الراوتر "
                    + "وسجّل الدخول، وبعدين شغّل الاكتشاف قراءة فقط."), matchWrap());
        } else {
            dslCard.addView(statusRow("حالة الخط", textOrUnknown(dsl.linkStatus),
                    p.ok, p.okBg), matchWrap());
            dslCard.addView(valueRow("النوع / البروفايل",
                    textOrUnknown(dsl.modulationType) + " · " + textOrUnknown(dsl.profile)),
                    matchWrap());
            dslCard.addView(pairHeader(), matchWrap());
            dslCard.addView(pairRow("سرعة المزامنة", rateText(dsl.downKbps),
                    rateText(dsl.upKbps)), matchWrap());
            dslCard.addView(pairRow("أقصى سرعة", rateText(dsl.attainableDownKbps),
                    rateText(dsl.attainableUpKbps)), matchWrap());
            dslCard.addView(pairRow("هامش الضوضاء", dbText(dsl.snrDownDb),
                    dbText(dsl.snrUpDb)), matchWrap());
            dslCard.addView(pairRow("التوهين", dbText(dsl.attenuationDownDb),
                    dbText(dsl.attenuationUpDb)), matchWrap());
            dslCard.addView(pairRow("قدرة الإرسال", dbmText(dsl.outputPowerDownDbm),
                    dbmText(dsl.outputPowerUpDbm)), matchWrap());
            dslCard.addView(pairRow("أخطاء CRC", longText(dsl.crcDown),
                    longText(dsl.crcUp)), matchWrap());
            dslCard.addView(pairRow("أخطاء FEC", longText(dsl.fecDown),
                    longText(dsl.fecUp)), matchWrap());
            dslCard.addView(valueRow("مسار البيانات", textOrUnknown(dsl.dataPath)), matchWrap());
            dslCard.addView(valueRow("مدة الاتصال Showtime", textOrUnknown(dsl.showtime)), matchWrap());
            dslCard.addView(valueRow("وقت القراءة",
                    RealData.freshnessLabel(dsl.atMs, System.currentTimeMillis())),
                    matchWrap());
            dslCard.addView(note("المصدر: صفحة الراوتر. الحقول الناقصة غير متاحة على "
                    + "هذا الراوتر أو لم تُقرأ بعد، ولا تُستنتج من قراءة واحدة."),
                    matchWrap());
        }
        page.addView(dslCard, spaced());

        LinearLayout devicesCard = card();
        devicesCard.addView(cardTitle("الأجهزة على الشبكة"), matchWrap());
        if (data.devices == null || data.devices.devices.isEmpty()) {
            devicesCard.addView(statusRow("قائمة الأجهزة", "غير متاح", p.info, p.infoBg),
                    matchWrap());
            devicesCard.addView(note("لسه مفيش جدول أجهزة معروف اتقرأ من الراوتر. "
                    + "الاكتشاف الذاتي بيقرأ صفحات الراوتر الآمنة في الخلفية عند فتح "
                    + "التطبيق وكل دقيقة في المقدمة، من غير زيارة صفحات يدويًا. "
                    + "استهلاك كل جهاز مش هيتعرض إلا لو الراوتر بيقدمه فعلًا."),
                    matchWrap());
        } else {
            devicesCard.addView(valueRow("عدد الأجهزة المقروءة",
                    String.valueOf(data.devices.devices.size())), matchWrap());
            for (RealData.LanDevice device : data.devices.devices) {
                String title = device.hostname == null ? "الاسم غير متاح من الراوتر" : device.hostname;
                if (device.connectionType != null) title += " · " + device.connectionType;
                devicesCard.addView(valueRow(title,
                        (device.ip == null ? "IP غير متاح" : device.ip)
                                + " · " + device.maskedMac()), matchWrap());
                if (device.ssid != null) {
                    devicesCard.addView(valueRow("شبكة Wi-Fi", device.ssid), matchWrap());
                }
                devicesCard.addView(valueRow("IPv6", device.ipv6Present ? "موجود" : "غير متاح"),
                        matchWrap());
            }
            devicesCard.addView(valueRow("وقت القراءة",
                    RealData.freshnessLabel(data.devices.atMs,
                            System.currentTimeMillis())), matchWrap());
        }
        page.addView(devicesCard, spaced());

        Button discover = primaryButton(data.busy ? "إلغاء التحديث" : "تحديث الآن");
        discover.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onDiscoverRouter();
            }
        });
        page.addView(discover, spaced());
        page.addView(note("بعد تسجيل دخول الراوتر، البيانات بتتحدث تلقائيًا كل دقيقة "
                + "طول ما التطبيق مفتوح في المقدمة، وبتقف في الخلفية. "
                + "لو التحديث فشل، آخر قراءة صحيحة بتفضل معروضة موسومة "
                + "«محفوظة من كذا» بعمرها، ومش بتتقدم كأنها حية."), spaced());
        Button router = ghostButton("صفحة الراوتر");
        router.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onOpenRouterPage();
            }
        });
        page.addView(router, spaced());
        return page;
    }

    public void setDiagnosticsTraceExists(boolean exists) {
        diagnosticsTraceExists = exists;
    }

    public void setWeState(boolean credentialsSaved, boolean keepSession) {
        weCredentialsSaved = credentialsSaved;
        weKeepSession = keepSession;
    }

    private LinearLayout diagnosticsPage() {
        LinearLayout page = pageBody(Page.DIAGNOSTICS,
                "حالة حقيقية من آخر قراءات محفوظة، وتشخيص قابل للتصدير.");

        LinearLayout checks = card();
        checks.addView(cardTitle("آخر حالة معروفة"), matchWrap());
        checks.addView(statusRow("قراءة DSL", data.dsl == null ? "غير متاحة بعد" : "محفوظة",
                data.dsl == null ? p.warn : p.ok, data.dsl == null ? p.warnBg : p.okBg), matchWrap());
        checks.addView(statusRow("الأجهزة", data.devices == null ? "غير متاحة بعد"
                : data.devices.devices.size() + " جهاز", data.devices == null ? p.warn : p.ok,
                data.devices == null ? p.warnBg : p.okBg), matchWrap());
        checks.addView(statusRow("باقة WE", data.quota == null ? "غير مقروءة بعد" : "قراءة رسمية محفوظة",
                data.quota == null ? p.info : p.ok, data.quota == null ? p.infoBg : p.okBg), matchWrap());
        checks.addView(valueRow("التحديث التلقائي", "كل دقيقة في المقدمة فقط"), matchWrap());
        page.addView(checks, spaced());

        if (data.message != null) page.addView(noteCard(data.message), spaced());
        if (data.busy) page.addView(busyWave(data.message != null ? data.message
                : "جارٍ اكتشاف بيانات الراوتر قراءة فقط…"), spaced());

        Button run = primaryButton("تشغيل التشخيص");
        run.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                diagNote.setText("بدأ التشخيص الحقيقي؛ النتائج في الطبقة اللي فوق.");
                if (listener != null) listener.onDiagnostics();
            }
        });
        page.addView(run, spaced());

        LinearLayout exportCard = card();
        exportCard.addView(cardTitle("تصدير التشخيص"), matchWrap());
        exportCard.addView(valueRow("سجل آخر اكتشاف",
                diagnosticsTraceExists ? "محفوظ محليًا" : "لسه ما اتعملش اكتشاف"), matchWrap());
        exportCard.addView(note("الملف نصي .txt ومنقّح: إصدار التطبيق وحالة TLS والكاش "
                + "وكل صفحة جرّبها الاكتشاف وسبب نتيجتها، من غير كلمات مرور أو توكنات "
                + "أو كوكيز أو MAC كاملة أو IP أجهزة أو أسماء أجهزة أو SSID. "
                + "مفيش رفع تلقائي؛ انت بتختار تبعته لمين."), matchWrap());
        page.addView(exportCard, spaced());

        Button export = primaryButton("تصدير التشخيص");
        export.setContentDescription("تصدير ملف تشخيص نصي منقّح ومشاركته باختيارك");
        export.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onExportDiagnostics();
            }
        });
        page.addView(export, spaced());
        Button deleteTrace = ghostButton("حذف سجل آخر اكتشاف");
        deleteTrace.setEnabled(diagnosticsTraceExists && !data.busy);
        deleteTrace.setAlpha(diagnosticsTraceExists && !data.busy ? 1f : 0.55f);
        deleteTrace.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onDeleteDiagnostics();
            }
        });
        page.addView(deleteTrace, spaced());
        diagNote = note("لا يتم تنفيذ أي إصلاح تلقائي من هذه الصفحة.");
        page.addView(diagNote, spaced());
        return page;
    }

    private LinearLayout routerPage() {
        LinearLayout page = pageBody(Page.ROUTER,
                "مراجعة إعدادات الراوتر وتوصيات للقراءة فقط — لا تغيير تلقائي.");

        if (data.message != null) page.addView(noteCard(data.message), spaced());
        LinearLayout info = card();
        info.addView(cardTitle("الراوتر"), matchWrap());
        info.addView(valueRow("الموديل", "ZTE ZXHN H168N"), matchWrap());
        info.addView(valueRow("العنوان", "192.168.1.1"), matchWrap());
        info.addView(statusRow("الجلسة", "تتحقق عند فتح الصفحة", p.info, p.infoBg), matchWrap());
        page.addView(info, spaced());

        LinearLayout wifi = card();
        wifi.addView(cardTitle("الواي فاي"), matchWrap());
        String ssid = data.wifi != null ? data.wifi.ssid : null;
        if (ssid == null && data.devices != null)
            for (RealData.LanDevice d : data.devices.devices)
                if (d.ssid != null) { ssid = d.ssid; break; }
        wifi.addView(valueRow("اسم الشبكة الحالي", ssid == null ? "غير متاح" : ssid), matchWrap());
        String guestName = data.wifi != null && data.wifi.guestSsid != null
                ? data.wifi.guestSsid : "غير متاح";
        String guestState = data.wifi == null || data.wifi.guestEnabled == null
                ? "غير متاح" : data.wifi.guestEnabled ? "مفعّلة" : "ملغاة";
        wifi.addView(valueRow("شبكة الزائر", guestName), matchWrap());
        wifi.addView(valueRow("حالة شبكة الزائر", guestState), matchWrap());
        wifi.addView(valueRow("حد سرعة الزائر", limitText(
                data.wifi == null ? null : data.wifi.guestSpeedLimit)), matchWrap());
        wifi.addView(valueRow("حد بيانات الزائر", limitText(
                data.wifi == null ? null : data.wifi.guestDataLimit)), matchWrap());
        wifi.addView(valueRow("حد وقت الزائر", limitText(
                data.wifi == null ? null : data.wifi.guestTimeLimit)), matchWrap());
        wifi.addView(statusRow("تغيير الاسم/كلمة المرور", "محظور حتى يثبت الاسترجاع",
                p.warn, p.warnBg), matchWrap());
        wifi.addView(note("لن ننفذ تغييرًا قد يقطع الاتصال قبل إثبات نسخ إعدادات الراوتر "
                + "واسترجاعها على هذا الفيرموير. الزر التالي يعرض القيمة الحالية والمقترحة "
                + "والمخاطرة، ثم يفتح صفحة الراوتر الأصلية إن لم يثبت الاسترجاع. "
                + "كلمة مرور الواي فاي لا تُحفظ في سجل أو تصدير."), matchWrap());
        page.addView(wifi, spaced());
        Button wifiChange = primaryButton("تغيير اسم/كلمة مرور الواي فاي");
        wifiChange.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onWifiChangeRequest();
            }
        });
        page.addView(wifiChange, spaced());
        Button guestToggle = ghostButton(data.wifi != null
                && Boolean.TRUE.equals(data.wifi.guestEnabled)
                ? "إلغاء شبكة الزائر" : "تفعيل شبكة الزائر");
        guestToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onGuestToggleRequest();
            }
        });
        page.addView(guestToggle, spaced());
        Button guestLimit = ghostButton("حد شبكة الزائر (سرعة/بيانات/وقت)");
        guestLimit.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onGuestLimitRequest();
            }
        });
        page.addView(guestLimit, spaced());
        page.addView(note("تفعيل/إلغاء الزائر أو وضع حد لها كتابة في إعدادات الراوتر: "
                + "لا تنفيذ من التطبيق قبل إثبات النسخ الاحتياطي والاسترجاع على هذا "
                + "الفيرموير. حدود الزائر المعروضة هي ما قرأه الاكتشاف فعلًا من حقول "
                + "صريحة في صفحات الراوتر الآمنة؛ غير المقروء «غير متاح» ولا يعني "
                + "بالضرورة أن الفيرموير لا يدعمه، ولن نخترع حدًا غير مدعوم. الزر يعرض "
                + "الحالة الحالية والمقترحة والمخاطرة، وبعد تأكيدك الصريح يفتح صفحة "
                + "الراوتر الأصلية بدل تغيير غير آمن."), spaced());
        LinearLayout appSettings = card();
        appSettings.addView(cardTitle("إعدادات التطبيق والبيانات"), matchWrap());
        appSettings.addView(valueRow("اكتشاف الراوتر", "ذاتي قراءة فقط بالبيانات المحفوظة"), matchWrap());
        appSettings.addView(valueRow("التحديث التلقائي", "كل دقيقة في المقدمة، ويقف في الخلفية"), matchWrap());
        appSettings.addView(valueRow("تغيير إعدادات الراوتر", "لا تغيير تلقائي"), matchWrap());
        page.addView(appSettings, spaced());
        Button router = primaryButton("صفحة الراوتر");
        router.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onOpenRouterPage();
            }
        });
        page.addView(router, spaced());
        Button legacy = ghostButton("بيانات دخول الراوتر وإعدادات التطبيق");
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
                "ربط WE الرسمي والبيانات المحلية.");
        if (data.message != null) page.addView(noteCard(data.message), spaced());
        if (data.busy) page.addView(busyWave(data.message != null ? data.message
                : "جارٍ اكتشاف بيانات الراوتر قراءة فقط…"), spaced());

        LinearLayout account = card();
        account.addView(cardTitle("حساب WE"), matchWrap());
        boolean official = data.quota != null
                && data.quota.source == RealData.Source.WE_OFFICIAL;
        account.addView(statusRow("مصدر الباقة",
                official ? "WE الرسمي" : "غير مرتبط بعد",
                official ? p.ok : p.info, official ? p.okBg : p.infoBg),
                matchWrap());
        account.addView(valueRow("آخر قراءة رسمية",
                data.quota == null ? "لا يوجد" : dateText(data.quota.atMs)
                        + (isStale(data.quota.atMs) ? " (قديمة)" : "")), matchWrap());
        account.addView(valueRow("بيانات دخول WE",
                weCredentialsSaved ? "محفوظة مشفرة على الهاتف" : "مش محفوظة"), matchWrap());
        account.addView(valueRow("حفظ الجلسة",
                weKeepSession ? "مفعّل — إعادة دخول تلقائية عند انتهاء الجلسة" : "غير مفعّل"),
                matchWrap());
        page.addView(account, spaced());

        Button link = primaryButton("فتح WE الرسمي وتسجيل الدخول");
        link.setContentDescription("فتح بوابة WE الرسمية my.te.eg وتسجيل الدخول بنفسك");
        link.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onOpenWe();
            }
        });
        page.addView(link, spaced());
        if (!weCredentialsSaved || !weKeepSession) {
            Button saveWe = primaryButton(weCredentialsSaved
                    ? "فعّل «خليك عامل كونكت» لWE"
                    : "احفظ بيانات WE وخليك عامل كونكت");
            saveWe.setContentDescription("حفظ اسم مستخدم وكلمة مرور WE مشفرين على الهاتف "
                    + "وتفعيل إعادة الدخول التلقائية، باختيارك");
            saveWe.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (listener != null) listener.onSaveWeCredentials();
                }
            });
            page.addView(saveWe, spaced());
            page.addView(noteCard("خطوة اختيارية: من غيرها هتسجل دخول WE بنفسك كل ما "
                    + "الجلسة تنتهي. لو حفظت البيانات وفعّلت «خليك عامل كونكت»، "
                    + "البرنامج هيعيد الدخول لوحده على WE الرسمي بس."), spaced());
        }
        page.addView(noteCard("الدخول على my.te.eg الرسمي بس. لو اخترت حفظ اسم المستخدم "
                + "وكلمة المرور، بيتحفظوا مشفرين بمفتاح Android Keystore على هاتفك فقط: "
                + "مش في المحادثة، ومش في سجل أو تصدير التشخيص، ومفيش نسخ احتياطي سحابي. "
                + "الملء التلقائي وإعادة الدخول بيحصلوا على نطاق WE الرسمي بس، "
                + "ومفيش تجاوز CAPTCHA أو تحقق بخطوتين — لو WE طلبتهم هتكملهم بنفسك."), spaced());
        Button deleteWe = ghostButton("حذف بيانات WE المحفوظة");
        deleteWe.setEnabled(weCredentialsSaved);
        deleteWe.setAlpha(weCredentialsSaved ? 1f : 0.55f);
        deleteWe.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onDeleteWeData();
            }
        });
        page.addView(deleteWe, spaced());

        page.addView(updateCard(), spaced());

        LinearLayout local = card();
        local.addView(cardTitle("البيانات المحلية"), matchWrap());
        local.addView(valueRow("لقطات محفوظة", String.valueOf(data.snapshotCount)), matchWrap());
        local.addView(note("اللقطات محفوظة على الهاتف لمدة 24 شهرًا، وعناوين MAC الكاملة "
                + "محفوظة محليًا بس. التصدير منقّح: من غير أسماء أجهزة أو عناوين IP "
                + "أو MAC كاملة."), matchWrap());
        page.addView(local, spaced());

        Button export = ghostButton("تصدير اللقطات منقّحة");
        export.setEnabled(data.snapshotCount > 0 && !data.busy);
        export.setAlpha(data.snapshotCount > 0 && !data.busy ? 1f : 0.55f);
        export.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onExportSnapshots();
            }
        });
        page.addView(export, spaced());
        Button exportDiagnostics = ghostButton("تصدير التشخيص");
        exportDiagnostics.setContentDescription("تصدير ملف تشخيص نصي منقّح ومشاركته باختيارك");
        exportDiagnostics.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onExportDiagnostics();
            }
        });
        page.addView(exportDiagnostics, spaced());
        Button delete = ghostButton("حذف كل اللقطات");
        delete.setEnabled(data.snapshotCount > 0 && !data.busy);
        delete.setAlpha(data.snapshotCount > 0 && !data.busy ? 1f : 0.55f);
        delete.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onDeleteSnapshots();
            }
        });
        page.addView(delete, spaced());
        return page;
    }


    private static boolean isStale(long atMs) {
        return System.currentTimeMillis() - atMs > 7L * 24L * 60L * 60L * 1000L;
    }

    private static String fmt(Double value) {
        return value == null ? "غير متاح"
                : String.format(java.util.Locale.US, "%.2f", value);
    }

    /** Show only the precision WE itself showed; whole-GB card values get no invented .00. */
    private static String fmtQuota(Double value, int decimals) {
        if (value == null) return "غير متاح";
        if (decimals == 0) return String.format(java.util.Locale.US, "%.0f", value);
        if (decimals < 0 && Math.abs(value - Math.rint(value)) < 0.000001)
            return String.format(java.util.Locale.US, "%.0f", value);
        int shown = decimals < 0 ? 2 : Math.min(decimals, 6);
        return String.format(java.util.Locale.US, "%." + shown + "f", value);
    }

    private static String fmtPercent(RealData.QuotaSnapshot quota) {
        Double value = quota.usedPercent();
        if (value == null) return "غير متاح";
        return String.format(java.util.Locale.US,
                quota.roundedWholeGb() ? "%.1f" : "%.2f", value);
    }

    private static String rateText(Double kbps) {
        if (kbps == null) return "غير متاح";
        return kbps >= 1000 ? String.format(java.util.Locale.US, "%.2f Mbps", kbps / 1000.0)
                : String.format(java.util.Locale.US, "%.0f kbps", kbps);
    }

    private static String dbText(Double value) {
        return value == null ? "غير متاح"
                : String.format(java.util.Locale.US, "%.1f dB", value);
    }

    private LinearLayout busyWave(String label) {
        LinearLayout box = card();
        box.addView(text(label, 15, p.text, true), matchWrap());
        WavyProgressView wave = new WavyProgressView(activity, p.surfaceAlt, p.teal);
        wave.setIndeterminate();
        wave.setContentDescription(label);
        LinearLayout.LayoutParams lp = matchWrap();
        lp.topMargin = dp(8);
        box.addView(wave, lp);
        return box;
    }

    private static String limitText(String value) {
        return value == null ? "غير متاح" : value;
    }

    private static String textOrUnknown(String value) {
        return value == null ? "غير متاح" : value;
    }

    private static String dbmText(Double value) {
        return value == null ? "غير متاح"
                : String.format(java.util.Locale.US, "%.1f dBm", value);
    }

    private static String longText(Long value) {
        return value == null ? "غير متاح" : String.valueOf(value);
    }

    private static String dateText(long atMs) {
        return TimeText.dateTime(atMs);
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
            WavyProgressView wave = new WavyProgressView(activity, p.surfaceAlt, p.teal);
            wave.setIndeterminate();
            wave.setContentDescription(title);
            card.addView(wave, new LinearLayout.LayoutParams(dp(180), dp(18)));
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
        boolean mockPage = false;
        titleRow.addView(chip(mockPage ? MOCK_LABEL
                        : data.hasReal() ? "بيانات حقيقية جزئية" : "لسه ما اتصلتش",
                p.warnBg, p.warn), wrapWrap());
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
        // Both sides weighted: a long freshness value measured wrap-content
        // first and squeezed the label into one vertical letter per line
        // (4.5.7 screenshot: وقت القراءة broken beside محفوظة منذ 37 دقيقة).
        TextView labelView = text(label, 15, p.textDim, false);
        labelView.setSingleLine(false);
        row.addView(labelView,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView valueView = text(ltr(value), 15, p.text, true);
        valueView.setTextDirection(View.TEXT_DIRECTION_LTR);
        valueView.setGravity(Gravity.END);
        valueView.setSingleLine(false);
        valueView.setPadding(dp(8), 0, 0, 0);
        row.addView(valueView,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f));
        return row;
    }

    /** Compact DSL table header: label, download, upload on one RTL line. */
    private View pairHeader() {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(32));
        row.setPadding(0, dp(4), 0, dp(2));
        row.addView(pairCell("البند", 13, p.textDim, true, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        row.addView(pairCell("تنزيل ↓", 13, p.tealText, true, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(pairCell("رفع ↑", 13, p.tealText, true, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setContentDescription("جدول DSL: البند، التنزيل، الرفع");
        return row;
    }

    /**
     * One compact row per DSL pair, like the router page: label at the RTL start, then the
     * download and upload values side by side. Weighted cells keep the row inside narrow
     * screens with no horizontal scrolling; values wrap instead of being ellipsised/clipped.
     */
    private View pairRow(String label, String down, String up) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(44));
        row.setPadding(0, dp(5), 0, dp(5));
        row.addView(pairCell(label, 14, p.textDim, false, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        row.addView(pairCell(down, 13, p.text, true, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(pairCell(up, 13, p.text, true, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setContentDescription(label + ": تنزيل " + down + "، رفع " + up);
        return row;
    }

    private TextView pairCell(String value, int sp, int color, boolean bold, boolean center) {
        TextView cell = text(center ? ltr(value) : value, sp, color, bold);
        cell.setGravity(center ? Gravity.CENTER : Gravity.START);
        if (center) cell.setTextDirection(View.TEXT_DIRECTION_LTR);
        cell.setSingleLine(false);
        cell.setPadding(dp(2), 0, dp(2), 0);
        return cell;
    }

    private View statusRow(String label, String status, int fg, int bg) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        TextView labelView = text(label, 15, p.textDim, false);
        labelView.setSingleLine(false);
        row.addView(labelView,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView chipView = chip(status, bg, fg);
        chipView.setSingleLine(false);
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f);
        chipLp.setMarginStart(dp(8));
        row.addView(chipView, chipLp);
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
