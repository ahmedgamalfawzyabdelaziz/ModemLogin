package com.ahmed.modemlogin;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.provider.MediaStore;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceError;
import android.webkit.WebResourceResponse;
import android.webkit.DownloadListener;
import android.webkit.WebSettings;
import android.webkit.ValueCallback;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebStorage;
import android.app.KeyguardManager;
import android.content.Context;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * One screen: the modem page, edge to edge. Everything else - connection state, saved login,
 * diagnostics, reconnect - lives behind the small gear in the corner.
 */
public class MainActivity extends Activity implements LegacyTlsProxy.Listener {

    private final RouterUiState routerState = new RouterUiState();

    private static final String HOST = "192.168.1.1";
    private static final String LOCAL = "http://127.0.0.1:";
    private static final int SHEET_ANIM_MS = 220;

    private static volatile LegacyTlsProxy proxy;
    private static volatile int port;
    private static MainActivity current;
    private static final Object PROXY_LOCK = new Object();
    private static boolean startBusy;
    private Prefs prefs;
    private CredentialStore store;
    private CredentialStore weStore;
    private CredentialStore weCookieStore;
    private static DiagnosticsExport.TraceStore weTrace;

    private FrameLayout root;
    private WebView web;
    private View splash;
    private ConnectView connect;
    private StatusStrip strip;
    private Switch darkSwitch, animSwitch, stripSwitch;
    private boolean connected;
    private String lastSpeed;
    private View errorCard;
    private TextView errorText;
    private View sheetRoot;
    private View scrim;
    private LinearLayout panel;
    private TextView statusLine;
    private TextView note;
    private TextView cacheInfo;
    private TextView packInfo;
    private String lastOkAt;
    private EditText userField;
    private EditText passField;
    private Switch autoSwitch;
    private static final int AUTO_LOGIN_MAX = 2;
    /** How long a start whose first click has not landed waits before it says so in the log. */
    private static final int SKIP_CHECK_MS = 4500;
    private int autoTries;
    /** One second chance for the credential read per page, so a keystore that was not ready cannot
     *  leave a start with nothing filled in and nothing clicked. */
    private boolean credRetried;
    private String autoTriedUrl;
    private boolean autoCapped;
    private boolean autoInFlight;
    private LoginPolicy policy;
    private boolean packChecked;
    private boolean packAsset;
    private TextView plainRow;
    private LinearLayout speedCard;
    private LinearLayout netCard;
    private TextView speedText;
    private View speedRow;
    private View netRow;
    private boolean speedBusy;
    private boolean netBusy;
    private LinearLayout auditCard;
    private View auditRow;
    private static boolean auditBusy;
    private View diagOverlay;
    private View logOverlay;
    private TextView logText;
    private ScrollView logScroll;
    private TextView diagText;

    private ShellUi shell;
    private View shellRoot;
    private UpdateManager updateManager;
    private final UpdateManager.Listener updateListener = new UpdateManager.Listener() {
        public void onUpdateStateChanged(final UpdateManager.View view) {
            runOnUiThread(new Runnable() {
                public void run() {
                    if (shell != null) shell.setUpdateView(view);
                }
            });
        }
    };
    private View routerBar;
    private TextView routerDiscoverButton;
    private TextView routerBackButton;
    private TextView routerTitle;
    private int topInset;
    private long lastRouterCloseAt;
    // Process-wide: recreation must not create a second store/discovery racing the first.
    private static RealData.SnapshotStore snapshots;
    private static DiagnosticsExport.TraceStore diagnosticsTrace;
    private static boolean diagnosticsExportBusy;
    private static boolean discoveryBusy;
    private static int discoveryGeneration;
    private static int deleteGeneration;
    private static String discoveryMessage;
    private static final java.util.concurrent.atomic.AtomicBoolean discoveryCancel =
            new java.util.concurrent.atomic.AtomicBoolean();
    private boolean routerOpen;
    private boolean backgroundLogin;
    private int backgroundLoginGeneration;
    private static boolean sessionReloginUsed;
    private static long backgroundLoginFailedAt;
    private boolean foreground;
    private static boolean autoRefreshRunning;
    // A pause-cancelled automatic discovery resumes immediately on return;
    // a user-pressed cancel does not. Export 4.5.7: cancelled_between_pages
    // after 1 page, then the 55s guard kept live data stale.
    private static boolean autoRefreshPending;
    private static long lastRouterRefreshAt;
    private static long lastAutoAttemptAt;
    private final android.os.Handler autoRefreshHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable autoRefreshTick = new Runnable() {
        public void run() {
            if (!foreground) return;
            try {
                refreshShellData(); // age labels advance even between reads
                if (canAutoRefreshRouter()) discoverRouterData(true);
            } catch (Exception ignored) {
                // A UI exception must not kill the minute chain while foreground.
            } finally {
                scheduleAutoRefresh();
            }
        }
    };
    private View weRoot;
    private WebView weWeb;
    private TextView weStatus;
    private TextView weCredsButton;
    private boolean weOpen;
    private boolean weInspectBusy;
    private long weLastInspectAt;
    private String weLastInspectUrl;
    private boolean weAutoSubmittedThisLoad;
    private boolean weAuthenticated;
    private int weInspectRetries;
    private long weSilentAttemptAt;
    private static final int REQ_WE_CREDENTIAL_GUARD = 4319;
    private Runnable pendingWeGuardAction;
    private boolean autofillPending;
    private boolean diagBusy;
    private boolean shareBusy;
    private boolean pageShareBusy;
    private long lastExportAt;
    private int diagGeneration;
    private boolean sheetOpen;
    private boolean tlsFailedOnce;
    private String bcError;
    private String bcVersion;

    private float density;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        current = this;
        if (proxy != null) { proxy.setListener(this); bindFileListener(proxy); }
        density = getResources().getDisplayMetrics().density;
        AppLog.init(new File(getFilesDir(), "modem.log"));
        clearSharedLogs();
        // Read from the package, never a literal: a log that names the wrong build costs a night.
        AppLog.i("app", "start version " + versionName() + " (" + versionCode() + ") on Android " + Build.VERSION.RELEASE);
        prefs = new Prefs(this);
        policy = new LoginPolicy(prefs.postRefusals());
        store = new CredentialStore(this);
        weStore = new CredentialStore(this, "we_login_key", "we-cred.bin");
        weCookieStore = new CredentialStore(this, "we_cookie_key", "we-cookies.bin");
        if (weTrace == null)
            weTrace = new DiagnosticsExport.TraceStore(
                    new File(getFilesDir(), "last-we.txt"));
        if (diagnosticsTrace == null)
            diagnosticsTrace = new DiagnosticsExport.TraceStore(
                    new File(getFilesDir(), "last-discovery.txt"));
        if (snapshots == null) {
            snapshots = new RealData.SnapshotStore(new File(getFilesDir(), "snapshots.tsv"));
            snapshots.load(System.currentTimeMillis());
            if (snapshots.corruptLines > 0) {
                discoveryMessage = snapshots.corruptBackedUp
                        ? "ملف اللقطات كان فيه سطور تالفة؛ اتحفظت نسخة منه والباقي اتقرأ."
                        : "ملف اللقطات كان فيه سطور تالفة واتخطت.";
            }
        }
        buildUi();
        if (b != null) {
            int page = b.getInt("shellPage", 0);
            if (page >= 0 && page < ShellUi.Page.values().length)
                shell.selectPage(ShellUi.Page.values()[page]);
            tlsFailedOnce = b.getBoolean("tlsFailedOnce", false);
            autoTries = b.getInt("autoTries", 0);
            autoTriedUrl = b.getString("autoTriedUrl");
            autoCapped = b.getBoolean("autoCapped", false);
            if (b.getBoolean("routerOpen", false)) openRouterPage();
            if (b.getBoolean("weOpen", false)) openWePortal();
            if (b.getBoolean("sheetOpen", false)) openSheet();
            if (b.getBoolean("diagOpen", false)) {
                diagText.setText("التشخيص اتقفل بسبب إعادة إنشاء الشاشة؛ شغّله تاني.");
                diagOverlay.setVisibility(View.VISIBLE);
            }
            if (b.getBoolean("logOpen", false)) showLog();
        }
        // The five-page shell is the front door. The router connection starts only when the
        // user opens the original router page; discovery reuses that signed-in session.
        // Light update check on open (throttled inside); never downloads by itself.
        if (updateManager != null) updateManager.maybeAutoCheck();
        maybeSilentWeRefresh();
    }

    private void updatePrimary() {
        if (updateManager == null) return;
        UpdateManager.View view = updateManager.view();
        if (view.state == UpdateManager.State.READY && !updateManager.canInstall()) {
            new AlertDialog.Builder(this)
                    .setTitle("السماح بتثبيت التحديث")
                    .setMessage("Android محتاج تسمح لـModemLogin بتثبيت التطبيقات مرة واحدة "
                            + "عشان يقدر يفتح مثبّت التحديث المتحقق منه. "
                            + "هنفتح إعدادات النظام، وبعد ما ترجع هنفتح مثبّت النظام تلقائيًا.")
                    .setPositiveButton("فتح الإعدادات", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface dialog, int which) {
                            updateManager.openInstallPermissionSettings(MainActivity.this);
                        }
                    })
                    .setNegativeButton("مش دلوقتي", null)
                    .show();
            return;
        }
        updateManager.primaryAction(this);
    }

    private int dp(float v) { return Math.round(v * density); }

    private int col(int id) { return getColor(id); }

    // ------------------------------------------------------------------ ui

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(col(R.color.bg));

        web = new WebView(this) {
            @Override protected void onScrollChanged(int l, int t, int ol, int ot) {
                super.onScrollChanged(l, t, ol, ot);
                if (routerOpen && routerBar != null
                        && routerBar.getVisibility() != View.VISIBLE) refreshRouterBar();
            }
        };
        web.setVisibility(View.INVISIBLE);
        noAutofill(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setSaveFormData(false);
        s.setSavePassword(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        // The page is laid out at the phone's own width at scale 1, from the viewport the proxy
        // puts at the top of every HTML document (LegacyTlsProxy.FIT). Without it WebView falls back
        // to a 980 px layout shrunk to fit the screen, which is the small text and the dead band.
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(false);
        // A short page leaves the WebView's own background showing underneath it.
        web.setBackgroundColor(col(R.color.bg));
        AppLog.i("app", "start: page fitted to "
                + Math.round(getResources().getDisplayMetrics().widthPixels / density)
                + " dp wide, android " + Build.VERSION.RELEASE);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onScaleChanged(WebView v, float oldScale, float newScale) {
                super.onScaleChanged(v, oldScale, newScale);
                // Pinch zoom inside the page must never bury the native exit bar.
                refreshRouterBar();
            }

            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap icon) {
                routerState.pageStarted();
                credRetried = false;
                refreshRouterBar();
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (url == null || !url.startsWith(LOCAL)) return;
                // A button that opens its target with window.open would be ignored by a WebView that has
                // no window handler. Send it to the same page instead, so the request reaches the proxy.
                web.evaluateJavascript("(function(){if(window.__mlOpen)return;window.__mlOpen=1;"
                        + "window.open=function(u){try{if(u)location.href=u;}catch(e){}return null;};})()", null);
                showPage();
            }

            @Override
            public void onReceivedHttpError(WebView v, WebResourceRequest r, WebResourceResponse e) {
                int code = e.getStatusCode();
                if (!r.isForMainFrame() || code < 400) return;
                if (routerState.isShown() && !routerState.isLoading()) {
                    Toast.makeText(MainActivity.this,
                            "الصفحة دي ردت بخطأ " + code + "؛ ارجع للخلف أو أعد الاتصال.",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                showError(R.string.err_generic);
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame() && e.getErrorCode() != -3 /* ERROR_ABORTED: navigation replaced */) showError(R.string.err_network);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if ("127.0.0.1".equals(r.getUrl().getHost())) return false;
                Toast.makeText(MainActivity.this,
                        "الرابط ده بره صفحة الراوتر، فمش هيتفتح من هنا.",
                        Toast.LENGTH_SHORT).show();
                return true;
            }
        });
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // The modem's own downloads: the proxy hands the bytes over when it sees a file response. This
        // listener is the fallback for a download the proxy did not recognise, and it names it in the log.
        web.setDownloadListener(new DownloadListener() {
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimetype, long contentLength) {
                AppLog.i("download", "the page started a download: " + url + " (" + contentLength + "B, "
                        + mimetype + ")");
                fetchDownload(url, mimetype, contentDisposition);
            }
        });

        // the connect screen: the router draws its own signal while the page is being reached
        FrameLayout sp = new FrameLayout(this);
        sp.setBackgroundColor(col(R.color.bg));
        connect = new ConnectView(this);
        connect.setInk(col(R.color.accent), col(R.color.text_dim), col(R.color.bad));
        sp.addView(connect, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView caption = new TextView(this);
        caption.setText(R.string.connect_caption);
        caption.setTextSize(14);
        caption.setTextColor(col(R.color.text_dim));
        caption.setGravity(Gravity.CENTER);
        caption.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        FrameLayout.LayoutParams capLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        capLp.bottomMargin = dp(96);
        sp.addView(caption, capLp);
        WavyProgressView wave = new WavyProgressView(this, col(R.color.text_dim), col(R.color.accent));
        wave.setIndeterminate();
        wave.setContentDescription("جارٍ تحميل صفحة الراوتر");
        FrameLayout.LayoutParams waveLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(18), Gravity.BOTTOM);
        waveLp.leftMargin = dp(32);
        waveLp.rightMargin = dp(32);
        waveLp.bottomMargin = dp(64);
        sp.addView(wave, waveLp);
        splash = sp;
        root.addView(splash, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // error card
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackgroundResource(R.drawable.card_bg);
        card.setPadding(dp(26), dp(28), dp(26), dp(20));
        card.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        errorText = new TextView(this);
        errorText.setTextSize(16);
        errorText.setTextColor(col(R.color.text));
        errorText.setGravity(Gravity.CENTER);
        errorText.setLineSpacing(dp(4), 1f);
        card.addView(errorText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView retry = pill(getString(R.string.act_retry), R.drawable.btn_primary, R.color.accent_ink);
        retry.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { retryNow(); }
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        rlp.topMargin = dp(20);
        card.addView(retry, rlp);
        TextView diagLink = link(getString(R.string.act_diagnostics));
        diagLink.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showDiagnostics(); }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(14);
        card.addView(diagLink, dlp);
        errorCard = card;
        errorCard.setVisibility(View.GONE);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        clp.leftMargin = dp(28);
        clp.rightMargin = dp(28);
        root.addView(errorCard, clp);

        // the gear
        final GearView gear = new GearView(this);
        gear.setInk(col(R.color.gear));
        gear.setAlpha(0.75f);
        gear.setContentDescription("إعدادات التطبيق");
        gear.setClickable(true);
        gear.setFocusable(true);
        gear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openSheet(); }
        });
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(dp(48), dp(48),
                Gravity.BOTTOM | Gravity.END);
        glp.rightMargin = dp(12);
        glp.bottomMargin = dp(12);
        root.addView(gear, glp);

        buildStrip();

        shell = ShellUi.create(this, new ShellUi.Listener() {
            public void onOpenRouterPage() { openRouterPage(); }
            public void onOpenLegacySettings() { openSheet(); }
            public void onDiagnostics() { showDiagnostics(); }
            public void onDiscoverRouter() { discoverRouterData(); }
            public void onExportSnapshots() { exportSnapshots(); }
            public void onExportDiagnostics() { exportDiagnostics(); }
            public void onDeleteDiagnostics() { confirmDeleteDiagnostics(); }
            public void onOpenWe() { openWePortal(); }
            public void onSaveWeCredentials() {
                guardWeCredentialEdit(new Runnable() {
                    public void run() { showWeCredentialDialog(true); }
                });
            }
            public void onDeleteWeData() { confirmDeleteWeData(); }
            public void onDeleteSnapshots() { confirmDeleteSnapshots(); }
            public void onUpdatePrimary() { updatePrimary(); }
            public void onUpdateSecondary() {
                if (updateManager != null) updateManager.secondaryAction();
            }
            public void onWifiChangeRequest() { showWifiChangeDialog(); }
            public void onGuestToggleRequest() { showGuestToggleDialog(); }
            public void onGuestLimitRequest() { showGuestLimitDialog(); }
            public void onRefreshRequested(ShellUi.Page page) {
                if (page == ShellUi.Page.HOME || page == ShellUi.Page.LANDLINE)
                    discoverRouterData();
            }
        }, snapshots.view(discoveryMessage, discoveryBusy));
        shell.setDiagnosticsTraceExists(diagnosticsTrace != null && diagnosticsTrace.exists());
        shell.setWeState(weStore != null && weStore.exists(),
                prefs != null && prefs.weKeepSession());
        shell.setMockAutoResolve(false); // real states only; no fake refresh resolution
        shell.setStateBarVisible(false); // demo state switcher must not trap the user
        shellRoot = shell.root();
        root.addView(shellRoot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        updateManager = UpdateManager.get(this);
        shell.setUpdateView(updateManager.view());
        updateManager.setListener(updateListener);

        buildRouterBar();
        buildSheet();
        buildDiagnostics();
        buildLog();
        buildWePortal();

        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b,
                    int ol, int ot, int orr, int ob) {
                if (r - l != orr - ol || b - t != ob - ot) refreshRouterBar();
            }
        });
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                topInset = insets.getSystemWindowInsetTop();
                if (shellRoot != null) shellRoot.setPadding(0, topInset,
                        0, insets.getSystemWindowInsetBottom());
                refreshRouterBar();
                return insets;
            }
        });

        setContentView(root);
    }

    private TextView pill(String label, int bg, int inkColor) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(15);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(col(inkColor));
        t.setBackgroundResource(bg);
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    private TextView link(String label) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(13);
        t.setTextColor(col(R.color.accent));
        t.setPadding(dp(8), dp(4), dp(8), dp(4));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    /**
     * Always-visible exit from the original router page. It sits above the WebView, splash and
     * error card, but below the settings sheet and diagnostics/log overlays. Leaving only hides
     * the page: the proxy session stays signed in, so read-only discovery can run right after.
     */
    private void buildRouterBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(col(R.color.card));
        bar.setPadding(dp(8), dp(4), dp(8), dp(4));
        bar.setElevation(dp(6));
        bar.setVisibility(View.GONE);

        routerBackButton = pill("رجوع للوحة", R.drawable.btn_primary, R.color.accent_ink);
        routerBackButton.setContentDescription("رجوع للوحة التطبيق من صفحة الراوتر");
        routerBackButton.setMinHeight(dp(48));
        routerBackButton.setPadding(dp(14), 0, dp(14), 0);
        routerBackButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closeRouterPage(); }
        });
        bar.addView(routerBackButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));

        routerTitle = new TextView(this);
        routerTitle.setText("صفحة الراوتر");
        routerTitle.setTextSize(16);
        routerTitle.setTextColor(col(R.color.text));
        routerTitle.setGravity(Gravity.CENTER);
        routerTitle.setSingleLine(true);
        routerTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(routerTitle, new LinearLayout.LayoutParams(0, dp(48), 1f));

        routerDiscoverButton = pill("اكتشاف قراءة فقط", R.drawable.btn_ghost, R.color.text);
        routerDiscoverButton.setContentDescription("الرجوع للوحة وتشغيل اكتشاف بيانات الراوتر قراءة فقط");
        routerDiscoverButton.setMinHeight(dp(48));
        routerDiscoverButton.setPadding(dp(12), 0, dp(12), 0);
        routerDiscoverButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!routerDiscoverButton.isEnabled()) return;
                closeRouterPage();
                discoverRouterData();
            }
        });
        bar.addView(routerDiscoverButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));

        routerBar = bar;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56), Gravity.TOP);
        root.addView(routerBar, lp);
    }

    private void refreshRouterBar() {
        if (routerBar == null) return;
        boolean overlayOpen = sheetOpen || weOpen
                || (diagOverlay != null && diagOverlay.getVisibility() == View.VISIBLE)
                || (logOverlay != null && logOverlay.getVisibility() == View.VISIBLE);
        // Below overlays means hidden under them: translationZ alone kept the bar
        // drawn (and tappable) above sheet/diagnostics/log despite child order.
        routerBar.setVisibility(routerOpen && !overlayOpen ? View.VISIBLE : View.GONE);
        routerBar.setTranslationZ(overlayOpen ? 0 : dp(12));
        if (routerOpen && !overlayOpen) routerBar.bringToFront();
        // Window width, not display width: in split-screen / a shrunk window the display
        // metrics still report the full screen, so full-length labels overflowed the bar
        // and pushed its buttons off-screen (user: bar vanishes when shrinking, returns
        // when enlarging). Root width is the truth; config/display only before layout.
        int widthPx = root != null ? root.getWidth() : 0;
        int widthDp = widthPx > 0 ? (int) (widthPx / density)
                : getResources().getConfiguration().screenWidthDp;
        if (widthDp <= 0)
            widthDp = (int) (getResources().getDisplayMetrics().widthPixels / density);
        boolean compact = widthDp < 420;
        if (routerTitle != null)
            routerTitle.setVisibility(widthDp < 340 ? View.GONE : View.VISIBLE);
        if (routerBackButton != null) {
            routerBackButton.setText(compact ? "رجوع" : "رجوع للوحة");
            routerBackButton.setPadding(dp(compact ? 10 : 14), 0, dp(compact ? 10 : 14), 0);
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) routerBar.getLayoutParams();
        lp.topMargin = topInset;
        routerBar.setLayoutParams(lp);
        if (web != null) web.setPadding(0, topInset + (routerOpen ? dp(56) : 0), 0, 0);
        if (proxy != null && proxy.loggedIn() && prefs != null && !prefs.routerKnown())
            prefs.setRouterKnown(true);
        if (routerDiscoverButton != null) {
            LegacyTlsProxy p = proxy;
            boolean ready = routerOpen && p != null && p.loggedIn()
                    && routerState.isShown() && !routerState.isStarting()
                    && !routerState.isLoading() && !routerState.isFailed()
                    && !auditBusy && !diagBusy;
            routerDiscoverButton.setEnabled(ready || discoveryBusy);
            routerDiscoverButton.setAlpha(ready || discoveryBusy ? 1f : 0.45f);
            // Compact text must survive this refresh too; full text here re-overflowed
            // the shrunk bar even after the compact branch above shortened it.
            routerDiscoverButton.setText(discoveryBusy
                    ? (compact ? "إلغاء" : "إلغاء الاكتشاف")
                    : (compact ? "اكتشاف" : "اكتشاف قراءة فقط"));
            routerDiscoverButton.setPadding(dp(compact ? 10 : 12), 0, dp(compact ? 10 : 12), 0);
        }
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        refreshRouterBar();
        refreshShellData();
    }

    private void showWifiChangeDialog() {
        String current = "غير متاح";
        try {
            RealData.View v = snapshots.view(null, false);
            if (v.wifi != null && v.wifi.ssid != null) current = v.wifi.ssid;
            else if (v.devices != null) for (RealData.LanDevice d : v.devices.devices)
                if (d.ssid != null) { current = d.ssid; break; }
        } catch (Exception ignored) { }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        TextView cur = new TextView(this);
        cur.setText("الحالي: " + current + "\nالمخاطرة: تغيير الاسم أو كلمة المرور يفصل الأجهزة، "
                + "وقد يمنع رجوع الهاتف للراوتر إن فشل الحفظ.");
        box.addView(cur);
        final EditText ssid = new EditText(this);
        ssid.setHint("اسم الشبكة المقترح");
        ssid.setSingleLine(true);
        box.addView(ssid);
        final EditText pass = new EditText(this);
        pass.setHint("كلمة المرور المقترحة (8 أحرف على الأقل)");
        pass.setSingleLine(true);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(pass);
        new AlertDialog.Builder(this).setTitle("تغيير الواي فاي")
                .setView(box)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("مراجعة وتأكيد", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String n = ssid.getText().toString().trim();
                        String p = pass.getText().toString();
                        pass.setText("");
                        if (n.length() == 0 || n.length() > 32 || p.length() < 8 || p.length() > 63) {
                            Toast.makeText(MainActivity.this,
                                    "الاسم لازم 1–32 حرفًا وكلمة المرور 8–63 حرفًا.",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("الاسترجاع غير مثبت بعد")
                                .setMessage("المقترح: " + n + "\nلن ينفذ التطبيق التغيير قبل إثبات "
                                        + "نسخ إعدادات هذا الفيرموير واسترجاعها والتحقق بعد التغيير. "
                                        + "افتح صفحة الراوتر الأصلية ونفّذه هناك يدويًا إن اخترت.")
                                .setNegativeButton("إلغاء", null)
                                .setPositiveButton("فتح صفحة الراوتر", new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface dd, int ww) { openRouterPage(); }
                                }).show();
                    }
                }).show();
    }

    /**
     * Guest-network toggle is a router WRITE. Until config backup AND rollback
     * are proven on this firmware it is never executed from the app: the user
     * sees current/proposed/risk, confirms explicitly, then gets the honest
     * explanation and the original router page. No password is asked or stored.
     */
    private void showGuestToggleDialog() {
        String guestName = "غير متاح";
        String current = "غير متاح (لسه ما اتقرأتش من الراوتر)";
        Boolean enabled = null;
        try {
            RealData.View v = snapshots.view(null, false);
            if (v.wifi != null) {
                enabled = v.wifi.guestEnabled;
                if (v.wifi.guestSsid != null) guestName = v.wifi.guestSsid;
            }
        } catch (Exception ignored) { }
        if (enabled != null) current = enabled ? "مفعّلة" : "ملغاة";
        final String proposed = enabled != null && enabled
                ? "إلغاء شبكة الزائر" : "تفعيل شبكة الزائر";
        new AlertDialog.Builder(this)
                .setTitle(proposed)
                .setMessage("اسم شبكة الزائر: " + guestName
                        + "\nالحالة الحالية: " + current
                        + "\nالمقترح: " + proposed
                        + "\nالمخاطرة: التغيير بيكتب إعدادات في الراوتر؛ لو فشل الحفظ "
                        + "أو انقطع الاتصال أثناءه ممكن الشبكة تفضل في حالة غير مؤكدة، "
                        + "وأجهزة الزائر هتتفصل عند الإلغاء.")
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("تأكيد صريح: " + proposed,
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        // Backup/rollback are not proven on this firmware, so the
                        // decision is always the original page in this build.
                        if (RealData.guestToggleDecision(false, false)
                                == RealData.GuestToggleDecision.EXECUTE_WITH_VERIFY) {
                            Toast.makeText(MainActivity.this,
                                    "التنفيذ غير متاح في هذه النسخة.",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("النسخ والاسترجاع غير مثبتين بعد")
                                .setMessage("لن ينفذ التطبيق " + proposed
                                        + " قبل إثبات نسخ إعدادات هذا الفيرموير "
                                        + "واسترجاعها والتحقق من الحالة بعد التغيير. "
                                        + "افتح صفحة الراوتر الأصلية ونفّذه هناك يدويًا "
                                        + "إن اخترت؛ بعدها الاكتشاف الذاتي هيقرأ الحالة "
                                        + "الجديدة ويعرضها هنا للتحقق.")
                                .setNegativeButton("مش دلوقتي", null)
                                .setPositiveButton("فتح صفحة الراوتر الأصلية",
                                        new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface dd, int ww) {
                                        openRouterPage();
                                    }
                                }).show();
                    }
                }).show();
    }

    /**
     * Guest limit (speed/data/time) is a router WRITE and only meaningful for
     * limit types the firmware actually exposes. Current values shown are what
     * discovery read from explicit fields; unread types stay "غير متاح" and are
     * never invented or claimed unsupported. Same backup/rollback gate as the
     * guest toggle: explicit confirm, then explain + original page, no write.
     */
    private void showGuestLimitDialog() {
        String speed = "غير متاح", data = "غير متاح", time = "غير متاح";
        try {
            RealData.View v = snapshots.view(null, false);
            if (v.wifi != null) {
                if (v.wifi.guestSpeedLimit != null) speed = v.wifi.guestSpeedLimit;
                if (v.wifi.guestDataLimit != null) data = v.wifi.guestDataLimit;
                if (v.wifi.guestTimeLimit != null) time = v.wifi.guestTimeLimit;
            }
        } catch (Exception ignored) { }
        final EditText proposed = new EditText(this);
        proposed.setHint("الحد المقترح كما ستكتبه في صفحة الراوتر (مثال: سرعة 5 Mbps)");
        proposed.setSingleLine(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        TextView cur = new TextView(this);
        cur.setText("الحالي كما قرأه الاكتشاف من الراوتر:"
                + "\nحد السرعة: " + speed
                + "\nحد البيانات: " + data
                + "\nحد الوقت: " + time
                + "\nغير المقروء «غير متاح» ولا يعني بالضرورة أن الفيرموير لا يدعمه؛ "
                + "لن نخترع حدًا غير مدعوم."
                + "\nالمخاطرة: كتابة إعدادات في الراوتر؛ حد خاطئ قد يبطئ أو يقطع "
                + "أجهزة الزائر، وفشل الحفظ قد يترك الحالة غير مؤكدة.");
        box.addView(cur);
        box.addView(proposed);
        new AlertDialog.Builder(this)
                .setTitle("حد شبكة الزائر")
                .setView(box)
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("تأكيد صريح للمقترح",
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String want = proposed.getText().toString().trim();
                        if (want.length() == 0 || want.length() > 80) {
                            Toast.makeText(MainActivity.this,
                                    "اكتب الحد المقترح أولًا (حتى 80 حرفًا).",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        if (RealData.guestToggleDecision(false, false)
                                == RealData.GuestToggleDecision.EXECUTE_WITH_VERIFY) {
                            Toast.makeText(MainActivity.this,
                                    "التنفيذ غير متاح في هذه النسخة.",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("النسخ والاسترجاع غير مثبتين بعد")
                                .setMessage("المقترح: " + want
                                        + "\nلن ينفذ التطبيق حد الزائر قبل إثبات "
                                        + "نسخ إعدادات هذا الفيرموير واسترجاعها "
                                        + "والتحقق من القيمة بعد التغيير. افتح صفحة "
                                        + "الراوتر الأصلية ونفّذه هناك يدويًا إن "
                                        + "اخترت؛ بعدها الاكتشاف الذاتي هيقرأ القيمة "
                                        + "الجديدة ويعرضها هنا للتحقق.")
                                .setNegativeButton("مش دلوقتي", null)
                                .setPositiveButton("فتح صفحة الراوتر الأصلية",
                                        new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface dd, int ww) {
                                        openRouterPage();
                                    }
                                }).show();
                    }
                }).show();
    }

    private void buildSheet() {
        sheetRoot = new FrameLayout(this);
        sheetRoot.setVisibility(View.GONE);

        scrim = new View(this);
        scrim.setBackgroundColor(col(R.color.scrim));
        scrim.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closeSheet(); }
        });
        ((FrameLayout) sheetRoot).addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundResource(R.drawable.sheet_bg);
        panel.setPadding(dp(20), dp(10), dp(20), dp(20));
        panel.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        scroll.addView(panel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View handle = new View(this);
        handle.setBackgroundResource(R.drawable.handle);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(36), dp(4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.topMargin = dp(2);
        hlp.bottomMargin = dp(16);
        panel.addView(handle, hlp);

        statusLine = new TextView(this);
        statusLine.setTextSize(16);
        statusLine.setTextColor(col(R.color.text));
        statusLine.setText(R.string.status_offline);
        panel.addView(statusLine);

        panel.addView(sectionLabel(R.string.section_settings));

        userField = field(R.string.field_user, false);
        panel.addView(userField);
        passField = field(R.string.field_pass, true);
        panel.addView(passField);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        TextView save = pill(getString(R.string.act_save), R.drawable.btn_primary, R.color.accent_ink);
        save.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { saveLogin(); }
        });
        TextView forget = pill(getString(R.string.act_forget), R.drawable.btn_ghost, R.color.text_dim);
        forget.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { forgetLogin(); }
        });
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(dp(96), dp(44));
        flp.setMarginStart(dp(10));
        actions.addView(save, new LinearLayout.LayoutParams(0, dp(44), 1f));
        actions.addView(forget, flp);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(14);
        panel.addView(actions, alp);

        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setPadding(0, dp(16), 0, 0);
        TextView autoLabel = new TextView(this);
        autoLabel.setText(R.string.auto_login);
        autoLabel.setTextSize(15);
        autoLabel.setTextColor(col(R.color.text));
        autoRow.addView(autoLabel, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        autoSwitch = new Switch(this);
        autoSwitch.setChecked(prefs.autoLogin());
        autoSwitch.setThumbTintList(android.content.res.ColorStateList.valueOf(col(R.color.accent)));
        autoSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                prefs.setAutoLogin(on);
                note.setVisibility(View.INVISIBLE);
                if (on && routerOpen && routerState.isShown()) autofill();
            }
        });
        autoRow.addView(autoSwitch);
        panel.addView(autoRow);

        panel.addView(switchRow(R.string.connect_anim, prefs.connectAnim(),
                new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                prefs.setConnectAnim(on);
                AppLog.i("feature", "connect animation " + (on ? "on" : "off"));
            }
        }));
        panel.addView(switchRow(R.string.status_strip, prefs.statusStrip(),
                new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                prefs.setStatusStrip(on);
                if (strip != null) {
                    strip.setVisibility(on ? View.VISIBLE : View.GONE);
                    if (!on) strip.hide();
                }
                AppLog.i("feature", "status strip " + (on ? "on" : "off"));
            }
        }));

        cacheInfo = new TextView(this);
        cacheInfo.setTextSize(12);
        cacheInfo.setTextColor(col(R.color.text_dim));
        cacheInfo.setPadding(0, dp(14), 0, 0);
        cacheInfo.setText(R.string.cache_off);
        panel.addView(cacheInfo);

        packInfo = new TextView(this);
        packInfo.setTextSize(12);
        packInfo.setTextColor(col(R.color.text_dim));
        packInfo.setPadding(0, dp(6), 0, 0);
        packInfo.setText(R.string.pack_none);
        panel.addView(packInfo);

        panel.addView(row(R.string.clear_cache, new View.OnClickListener() {
            public void onClick(View v) { confirmClearCache(); }
        }));


        note = new TextView(this);
        note.setTextSize(13);
        note.setTextColor(col(R.color.text_dim));
        note.setPadding(0, dp(10), 0, 0);
        note.setVisibility(View.INVISIBLE);
        panel.addView(note);

        panel.addView(divider());

        panel.addView(row(R.string.act_reconnect, new View.OnClickListener() {
            public void onClick(View v) { closeSheet(); retryNow(); }
        }));

        panel.addView(divider());

        speedRow = row(R.string.act_speed, new View.OnClickListener() {
            public void onClick(View v) { runSpeedTest(); }
        });
        panel.addView(speedRow);
        speedCard = resultCard();
        speedText = cardLine();
        speedCard.addView(speedText);
        panel.addView(speedCard);

        netRow = row(R.string.act_network, new View.OnClickListener() {
            public void onClick(View v) { runNetworkCheck(); }
        });
        panel.addView(netRow);
        netCard = resultCard();
        panel.addView(netCard);

        auditRow = row(R.string.act_settings_audit, new View.OnClickListener() {
            public void onClick(View v) { runSettingsAudit(); }
        });
        panel.addView(auditRow);
        auditCard = resultCard();
        panel.addView(auditCard);

        panel.addView(divider());

        panel.addView(row(R.string.act_page_files, new View.OnClickListener() {
            public void onClick(View v) { sharePageFiles(); }
        }));

        panel.addView(row(R.string.act_diagnostics, new View.OnClickListener() {
            public void onClick(View v) { showDiagnostics(); }
        }));
        panel.addView(row(R.string.act_log, new View.OnClickListener() {
            public void onClick(View v) { showLog(); }
        }));
        plainRow = row(R.string.act_plain, new View.OnClickListener() {
            public void onClick(View v) { confirmPlain(); }
        });
        plainRow.setTextColor(col(R.color.text_dim));
        plainRow.setVisibility(View.GONE);
        panel.addView(plainRow);

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        ((FrameLayout) sheetRoot).addView(scroll, plp);
        root.addView(sheetRoot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

private void confirmClearCache() {
        if (discoveryBusy || auditBusy || diagBusy) {
            Toast.makeText(this, "في فحص شغال دلوقتي؛ استنى لما يخلص قبل مسح الكاش.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.clear_cache)
                .setMessage("الكاش المحلي هيتمسح، ومسار الدخول هيرجع للطريقة المعروفة. تكمل؟")
                .setNegativeButton(R.string.dlg_no, null)
                .setPositiveButton(R.string.act_clear, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { clearCacheNow(); }
                }).show();
    }

    private void clearCacheNow() {
                if (discoveryBusy || auditBusy || diagBusy) return;
                LegacyTlsProxy p = proxy;
                long freed = p == null ? 0 : p.clearCaches();
                if (p != null) seedPackIfNeeded(p); // the pack lives in the APK, so it comes back
                boolean wasSkipping = policy != null && policy.skipping();
                if (policy != null) policy.reset();
                prefs.setPostRefusals(0); // clearing the cache is always a way back to the known-good path
                if (wasSkipping)
                    AppLog.i("login", "the cache was cleared: the app's own login is tried first again");
                updateCacheInfo();
                String mb = String.format(java.util.Locale.US, "%.1f", freed / (1024.0 * 1024.0));
                Toast.makeText(MainActivity.this, getString(R.string.cache_cleared, mb), Toast.LENGTH_SHORT).show();
                AppLog.i("cache", "user cleared the cache: " + freed + " bytes");
    }

    private void buildStrip() {
        strip = new StatusStrip(this);
        strip.setOnRefresh(new Runnable() {
            public void run() { runSpeedTest(); }
        });
        strip.setVisibility(prefs.statusStrip() ? View.VISIBLE : View.GONE);
        root.addView(strip, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        updateStrip();
    }

    /** One short form of the connection, e.g. "Platform TLSv1", for the strip and the widget. */
    private String specShort() {
        LegacyTlsProxy p = proxy;
        String spec = p == null ? null : p.currentSpec();
        if (spec == null) return null;
        String[] parts = spec.split("\\|");
        if (parts.length < 2) return spec;
        return parts[0] + " " + parts[1];
    }

    private void updateStrip() {
        if (strip == null) return;
        String shortSpec = specShort();
        String head = connected
                ? getString(R.string.strip_state_on, shortSpec == null ? "" : " — " + shortSpec)
                : getString(R.string.strip_state_off);
        strip.setLines(head, lastSpeed == null
                ? getString(R.string.strip_no_speed)
                : getString(R.string.strip_speed, lastSpeed));
    }

    private LinearLayout switchRow(int labelRes, boolean value,
            android.widget.CompoundButton.OnCheckedChangeListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        row.setPadding(0, dp(12), 0, 0);
        TextView label = new TextView(this);
        label.setText(labelRes);
        label.setTextSize(15);
        label.setTextColor(col(R.color.text));
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final Switch sw = new Switch(this);
        label.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { sw.setChecked(!sw.isChecked()); }
        });
        sw.setChecked(value);
        sw.setThumbTintList(android.content.res.ColorStateList.valueOf(col(R.color.accent)));
        sw.setOnCheckedChangeListener(l);
        row.addView(sw);
        return row;
    }

    /** How much the disk cache is holding, in the sheet, so مسح الكاش has a number next to it. */
    private void updateCacheInfo() {
        if (cacheInfo == null) return;
        LegacyTlsProxy p = proxy;
        DiskCache d = p == null ? null : p.diskCache();
        cacheInfo.setText(d == null ? getString(R.string.cache_off) : getString(R.string.cache_info, d.describe()));
        if (packInfo == null) return;
        java.util.List<String> paths = p == null ? null : p.packPaths();
        if (paths == null) {
            // Two different things, two different sentences: no pack in this APK, or a pack that
            // has not been recorded in the cache yet.
            packInfo.setText(packAsset ? R.string.pack_not_recorded : R.string.pack_none);
            return;
        }
        int[] last = p.lastPack;
        String tail = last == null
                ? getString(R.string.pack_unchecked)
                : getString(R.string.pack_checked, last[0], last[1], last[2]);
        int[] counts = p.packCounts();
        String head = getString(R.string.pack_info, paths.size());
        if (counts != null && counts[0] < counts[1]) {
            head += getString(R.string.pack_already, counts[1] - counts[0]);
        }
        packInfo.setText(head + tail);
    }

    /** The version name the phone is actually running. */
    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** The version code the phone is actually running. */
    @SuppressWarnings("deprecation")
    private int versionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return -1;
        }
    }

    /** True when this APK carries a pack at all, whatever the cache holds. */
    private boolean hasPackAsset() {
        try {
            String[] listed = getAssets().list("");
            if (listed != null) for (String s : listed) if ("pagepack.mpk".equals(s)) return true;
        } catch (Exception ignored) { }
        return false;
    }

    /** Imports the page pack that ships inside the APK, once per pack id. */
    private void seedPackIfNeeded(final LegacyTlsProxy p) {
        try {
            boolean found = false;
            packAsset = hasPackAsset();
            found = packAsset;
            if (!found) {
                AppLog.i("pack", "this build carries no page pack");
                return;
            }
            java.io.InputStream in = getAssets().open("pagepack.mpk");
            java.util.List<PagePack.Entry> entries;
            try { entries = PagePack.parse(in); } finally { in.close(); }
            if (entries == null) { AppLog.w("pack", "the shipped page pack could not be read; ignored"); return; }
            String id = entries.size() + "-" + packDigest(entries);
            if (id.equals(p.packId())) return; // this very pack already seeded the cache
            String summary = p.seedPack(entries, id);
            if (summary != null) {
                AppLog.i("pack", "seeded " + summary);
            } else {
                AppLog.w("pack", "the pack holds no static file; nothing seeded");
            }
        } catch (Exception e) {
            AppLog.w("pack", "page pack not seeded: " + e.getClass().getSimpleName());
        }
    }

    /** A short digest of the pack's contents, so a different pack is never taken for this one. */
    private static String packDigest(java.util.List<PagePack.Entry> entries) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            for (PagePack.Entry e : entries) { md.update(e.path.getBytes("UTF-8")); md.update(e.body); }
            byte[] d = md.digest();
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 8; i++) b.append(String.format("%02x", d[i]));
            return b.toString();
        } catch (Exception e) {
            return "?";
        }
    }

    /** One pack check per session, in the background, a few seconds after the page is usable. */
    private void checkPackOnce() {
        if (packChecked) return;
        packChecked = true;
        new Thread(new Runnable() {
            public void run() {
                LegacyTlsProxy p = proxy;
                if (p == null || p.packPaths() == null) return;
                // A pack seeded minutes ago came from this modem; checking it would only cost
                // handshakes on the first start. Once every six hours is enough to catch a change.
                long age = p.packAgeMs();
                if (age >= 0 && age < 6L * 60 * 60 * 1000) return;
                // Late enough that his first taps are not queued behind the check on the one
                // connection the modem allows.
                try { Thread.sleep(20000); } catch (InterruptedException ignored) { return; }
                p.revalidatePack();
            }
        }, "pack-check").start();
    }

    private void showPage() {
        if (isFinishing() || !routerState.pageFinished()) return;
        hideSplash();
        errorCard.setVisibility(View.GONE);
        if (web != null) web.setVisibility(routerOpen || backgroundLogin ? View.VISIBLE : View.INVISIBLE);
        if (backgroundLogin && shellRoot != null) shellRoot.bringToFront();
        if (routerOpen || backgroundLogin) { autofillPending = false; autofill(); }
        else autofillPending = true;
        refreshRouterBar();
        AppLog.i("app", "page shown");
        checkPackOnce();
    }

    private LinearLayout resultCard() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.field_bg);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        box.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        box.setLayoutParams(lp);
        return box;
    }

    private TextView cardLine() {
        TextView t = new TextView(this);
        t.setTextSize(15);
        t.setTextColor(col(R.color.text));
        return t;
    }

    // ------------------------------------------------------------------ downloads

    /** The last file saved, so a download the proxy already saved is not saved twice. */
    private String lastSavedName;
    private long lastSavedAt;

    /** Writes a file the modem sent into the phone's Downloads. No storage permission is needed for
     *  that on Android 10 and later; below that it goes to the app's own Downloads folder. */
    private void saveDownload(final String name, final String mime, final byte[] body) {
        final String safe = name == null || name.length() == 0 ? "modem-file.txt" : name;
        final String type = mime == null || mime.indexOf('/') < 0 ? "text/plain" : mime;
        String where = null;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, safe);
                v.put(MediaStore.MediaColumns.MIME_TYPE, type);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (u == null) throw new java.io.IOException("the Downloads entry was refused");
                OutputStream o = getContentResolver().openOutputStream(u);
                if (o == null) throw new java.io.IOException("no stream for the Downloads entry");
                try { o.write(body); } finally { o.close(); }
                where = Environment.DIRECTORY_DOWNLOADS + "/" + safe;
            } else {
                File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) dir = new File(getFilesDir(), "downloads");
                if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("no folder");
                File f = new File(dir, safe);
                FileOutputStream o = new FileOutputStream(f);
                try { o.write(body); } finally { o.close(); }
                where = f.getAbsolutePath();
            }
        } catch (Exception e) {
            AppLog.e("download", "the file could not be saved", e);
        }
        if (where != null) {
            lastSavedName = safe;
            lastSavedAt = System.currentTimeMillis();
            AppLog.i("download", "saved " + safe + " (" + body.length + "B) to " + where);
        }
        final boolean ok = where != null;
        runOnUiThread(new Runnable() {
            public void run() {
                Toast.makeText(MainActivity.this, ok ? getString(R.string.download_saved, safe)
                        : getString(R.string.download_failed), Toast.LENGTH_LONG).show();
            }
        });
    }

    /** Fallback for a download the proxy did not hand over: fetch it through the loopback proxy and
     *  save it the same way. Skipped when the proxy saved this same name a moment ago. */
    private void fetchDownload(final String url, final String mime, final String disposition) {
        String wanted = disposition != null && disposition.toLowerCase(java.util.Locale.ROOT).contains("filename")
                ? disposition.replaceAll("(?i).*filename\\*?\\s*=\\s*\"?", "").replaceAll("\".*", "").trim()
                : (url == null ? null : url.substring(url.lastIndexOf('/') + 1));
        if (wanted != null && wanted.equals(lastSavedName)
                && System.currentTimeMillis() - lastSavedAt < 5000) {
            AppLog.i("download", "already saved by the proxy: " + lastSavedName);
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (url == null || !url.startsWith(LOCAL + port + "/")) {
                        AppLog.w("download", "refused a download outside the loopback proxy");
                        return;
                    }
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    if (proxy != null) c.setRequestProperty(LegacyTlsProxy.AUTH_HEADER, proxy.authSecret());
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(20000);
                    int code = c.getResponseCode();
                    if (code != 200) { AppLog.w("download", "the download answered " + code); return; }
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    InputStream in = c.getInputStream();
                    try {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            b.write(buf, 0, n);
                            if (b.size() > 8 * 1024 * 1024) { AppLog.w("download", "the file is too large"); return; }
                        }
                    } finally { in.close(); }
                    String name = disposition != null && disposition.toLowerCase(java.util.Locale.ROOT).contains("filename")
                            ? disposition.replaceAll("(?i).*filename\\*?\\s*=\\s*\"?", "").replaceAll("\".*", "").trim()
                            : url.substring(url.lastIndexOf('/') + 1);
                    saveDownload(name, mime, b.toByteArray());
                } catch (Exception e) {
                    AppLog.e("download", "the download failed", e);
                }
            }
        }).start();
    }

    // ------------------------------------------------------------------ speed test

    private void runSpeedTest() {
        if (speedBusy) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.act_speed)
                .setMessage("فحص السرعة بينزّل بيانات حقيقية لحد حوالي 25 ميجا، "
                        + "وهيتحسب من باقتك. تكمل؟")
                .setNegativeButton(R.string.dlg_no, null)
                .setPositiveButton("قياس", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { runSpeedTestNow(); }
                }).show();
    }

    private void runSpeedTestNow() {
        if (speedBusy) return;
        speedBusy = true;
        speedCard.setVisibility(View.VISIBLE);
        speedRow.setAlpha(0.5f);
        speedText.setTextColor(col(R.color.text_dim));
        speedText.setText(R.string.speed_running);
        new Thread(new Runnable() {
            public void run() {
                final NetTools.Speed s = NetTools.speedTest(25000000L, 7000L);
                AppLog.i("speed", s.ok
                        ? Bidi.ltr(String.format(java.util.Locale.US, "%.1f Mbps", s.mbps)) + ", "
                                + Bidi.ltr(String.format(java.util.Locale.US, "%d ms", s.latencyMs)) + ", "
                                + Bidi.ltr(String.format(java.util.Locale.US, "%d bytes", s.bytes))
                        : "speed test failed");
                runOnUiThread(new Runnable() {
                    public void run() {
                        speedBusy = false;
                        speedRow.setAlpha(1f);
                        if (s.ok) {
                            lastSpeed = Bidi.ltr(String.format(java.util.Locale.US, "%.1f Mbps", s.mbps))
                                    + " · " + Bidi.ltr(String.format(java.util.Locale.US, "%d ms", s.latencyMs));
                            updateStrip();
                            speedText.setTextColor(col(R.color.text));
                            speedText.setText(getString(R.string.speed_result,
                                    String.format(java.util.Locale.US, "%.1f", s.mbps), s.latencyMs));
                        } else {
                            speedText.setTextColor(col(R.color.text_dim));
                            speedText.setText(R.string.speed_failed);
                        }
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ network check

    private void runNetworkCheck() {
        if (netBusy) return;
        netBusy = true;
        netRow.setAlpha(0.5f);
        netCard.removeAllViews();
        netCard.setVisibility(View.VISIBLE);
        TextView running = cardLine();
        running.setTextColor(col(R.color.text_dim));
        running.setText(R.string.net_running);
        netCard.addView(running);
        new Thread(new Runnable() {
            public void run() {
                final List<NetTools.Check> checks = NetTools.networkCheck(HOST, 443);
                String[] tags = { "modem", "dns", "wan", "rtt" };
                for (NetTools.Check c : checks)
                    AppLog.i("net", tags[c.kind] + " " + (c.ok ? "ok " + c.ms + "ms" : "failed"));
                runOnUiThread(new Runnable() {
                    public void run() {
                        netBusy = false;
                        netRow.setAlpha(1f);
                        netCard.removeAllViews();
                        int[] labels = { R.string.net_modem, R.string.net_dns,
                                R.string.net_wan, R.string.net_rtt };
                        for (NetTools.Check c : checks)
                            netCard.addView(checkRow(getString(labels[c.kind]), c.ok, c.ms));
                    }
                });
            }
        }).start();
    }

    private View checkRow(String label, boolean ok, int ms) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(5), 0, dp(5));
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(14);
        l.setTextColor(col(R.color.text));
        r.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = new TextView(this);
        v.setTextSize(14);
        v.setTextColor(col(ok ? R.color.ok : R.color.bad));
        v.setText(ok ? "\u2713 " + Bidi.ltr(getString(R.string.net_ms, ms)) : "\u2717 " + getString(R.string.net_failed));
        r.addView(v);
        return r;
    }

    // ------------------------------------------------------------------ read-only settings audit

    private void runSettingsAudit() {
        if (auditBusy || discoveryBusy || diagBusy) {
            Toast.makeText(this, "في فحص شغال دلوقتي؛ استنى لما يخلص.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (proxy == null) {
            auditCard.removeAllViews();
            auditCard.setVisibility(View.VISIBLE);
            auditCard.addView(readOnlyLine());
            TextView t = cardLine();
            t.setTextColor(col(R.color.text_dim));
            t.setText(R.string.diag_no_router_yet);
            auditCard.addView(t);
            return;
        }
        auditBusy = true;
        auditRow.setAlpha(0.5f);
        auditCard.removeAllViews();
        auditCard.setVisibility(View.VISIBLE);
        auditCard.addView(readOnlyLine());
        TextView running = cardLine();
        running.setTextColor(col(R.color.text_dim));
        running.setText(R.string.audit_running);
        auditCard.addView(running);
        final LegacyTlsProxy p = proxy;
        final String[] cred = store.load();
        new Thread(new Runnable() {
            public void run() {
                SettingsAudit.Result rr = null;
                try { rr = p == null ? null : SettingsAudit.run(p, cred == null ? null : cred[0]); }
                catch (Exception ignored) { rr = null; }
                final SettingsAudit.Result r = rr;
                final MainActivity target = current != null ? current : MainActivity.this;
                target.runOnUiThread(new Runnable() {
                    public void run() { target.renderAudit(r); }
                });
            }
        }).start();
    }

    private TextView readOnlyLine() {
        TextView t = cardLine();
        t.setText(R.string.audit_readonly);
        t.setTextSize(12);
        t.setTextColor(col(R.color.accent));
        t.setPadding(0, 0, 0, dp(8));
        return t;
    }

    private void renderAudit(SettingsAudit.Result r) {
        auditBusy = false;
        auditRow.setAlpha(1f);
        auditCard.removeAllViews();
        auditCard.addView(readOnlyLine());
        if (r == null) {
            TextView t = cardLine();
            t.setTextColor(col(R.color.text_dim));
            t.setText(R.string.err_generic);
            auditCard.addView(t);
            return;
        }
        if (r.sessionExpired) {
            TextView t = cardLine();
            t.setTextSize(13);
            t.setTextColor(col(R.color.text_dim));
            t.setText(r.sessionCode == null ? getString(R.string.audit_session)
                    : getString(R.string.audit_session_code, r.sessionCode));
            t.setPadding(0, 0, 0, dp(8));
            auditCard.addView(t);
        } else if (r.sessionDropped) {
            TextView t = cardLine();
            t.setTextSize(13);
            t.setTextColor(col(R.color.text_dim));
            t.setText(R.string.audit_session);
            t.setPadding(0, 0, 0, dp(8));
            auditCard.addView(t);
        }
        if (r.items.isEmpty()) {
            TextView t = cardLine();
            t.setTextSize(14);
            t.setTextColor(col(R.color.text_dim));
            if (r.visitedCount == 0) t.setText(R.string.audit_need_visit);
            else if (r.values.isEmpty()) t.setText(getString(R.string.audit_no_fields, r.readCount));
            else t.setText(R.string.audit_none);
            auditCard.addView(t);
        }
        if (r.timedOut) {
            TextView t = cardLine();
            t.setTextSize(12);
            t.setTextColor(col(R.color.text_dim));
            t.setText(R.string.audit_timed_out);
            t.setPadding(0, dp(6), 0, 0);
            auditCard.addView(t);
        }
        for (SettingsAudit.Item it : r.items) auditCard.addView(auditItem(it));
        for (String u : r.unread) {
            TextView t = cardLine();
            t.setTextSize(12);
            t.setTextColor(col(R.color.text_dim));
            t.setText(getString(R.string.audit_unread, u));
            t.setPadding(0, dp(6), 0, 0);
            auditCard.addView(t);
        }
    }

    private View auditItem(SettingsAudit.Item it) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(10), 0, dp(10));
        TextView title = cardLine();
        title.setText(it.title);
        title.setTextSize(15);
        box.addView(title);
        String[][] lines = {
                { getString(R.string.audit_why), it.why },
                { getString(R.string.audit_gain), it.gain },
                { getString(R.string.audit_risk), it.risk },
                { getString(R.string.audit_where), it.where } };
        for (String[] l : lines) {
            TextView t = cardLine();
            t.setTextSize(12);
            t.setTextColor(col(R.color.text_dim));
            t.setText(getString(R.string.audit_line, l[0], l[1]));
            t.setLineSpacing(dp(2), 1f);
            box.addView(t);
        }
        return box;
    }

    private TextView sectionLabel(int res) {
        TextView t = new TextView(this);
        t.setText(res);
        t.setTextSize(13);
        t.setTextColor(col(R.color.text_dim));
        t.setPadding(0, dp(22), 0, dp(8));
        return t;
    }

    private EditText field(int hint, boolean password) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setContentDescription(getString(hint));
        e.setTextSize(15);
        e.setSingleLine(true);
        e.setTextColor(col(R.color.text));
        e.setHintTextColor(col(R.color.text_dim));
        e.setBackgroundResource(R.drawable.field_bg);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        e.setInputType(InputType.TYPE_CLASS_TEXT
                | (password ? InputType.TYPE_TEXT_VARIATION_PASSWORD : 0));
        noAutofill(e);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        e.setLayoutParams(lp);
        return e;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(col(R.color.divider));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(18);
        v.setLayoutParams(lp);
        return v;
    }

    private TextView row(int label, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(16);
        t.setTextColor(col(R.color.text));
        t.setPadding(dp(4), dp(16), dp(4), dp(16));
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(l);
        return t;
    }

    private void buildDiagnostics() {
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(col(R.color.scrim));
        overlay.setClickable(true); // taps must not leak to the router bar/buttons underneath
        overlay.setVisibility(View.GONE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.card_bg);
        box.setPadding(dp(20), dp(18), dp(20), dp(16));
        TextView title = new TextView(this);
        title.setText(R.string.diag_title);
        title.setTextSize(17);
        title.setTextColor(col(R.color.text));
        title.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        box.addView(title);
        diagText = new TextView(this);
        diagText.setTextSize(11);
        diagText.setTextColor(col(R.color.text));
        diagText.setTypeface(Typeface.MONOSPACE);
        diagText.setTextIsSelectable(true);
        diagText.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        diagText.setText(R.string.diag_running);
        ScrollView sv = new ScrollView(this);
        sv.addView(diagText);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = dp(12);
        box.addView(sv, slp);
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        TextView copy = pill(getString(R.string.act_copy), R.drawable.btn_ghost, R.color.text_dim);
        copy.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { copyDiagnostics(); }
        });
        TextView close = pill(getString(R.string.act_close), R.drawable.btn_primary, R.color.accent_ink);
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { diagOverlay.setVisibility(View.GONE); refreshRouterBar(); }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(110), dp(44));
        clp.setMarginStart(dp(10));
        bottom.addView(close, new LinearLayout.LayoutParams(0, dp(44), 1f));
        bottom.addView(copy, clp);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(14);
        box.addView(bottom, blp);
        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        boxLp.setMargins(dp(14), dp(24), dp(14), dp(24));
        overlay.addView(box, boxLp);
        diagOverlay = overlay;
        root.addView(diagOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void buildLog() {
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(col(R.color.scrim));
        overlay.setClickable(true); // taps must not leak to the router bar/buttons underneath
        overlay.setVisibility(View.GONE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.card_bg);
        box.setPadding(dp(20), dp(18), dp(20), dp(16));
        TextView title = new TextView(this);
        title.setText(R.string.log_title);
        title.setTextSize(17);
        title.setTextColor(col(R.color.text));
        title.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        box.addView(title);
        TextView note = new TextView(this);
        note.setText(R.string.log_note);
        note.setTextSize(11);
        note.setTextColor(col(R.color.text_dim));
        note.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dp(6);
        box.addView(note, nlp);
        logText = new TextView(this);
        logText.setTextSize(10);
        logText.setTextColor(col(R.color.text));
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setTextIsSelectable(true);
        logText.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        logScroll = new ScrollView(this);
        logScroll.addView(logText);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = dp(12);
        box.addView(logScroll, slp);
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        TextView close = pill(getString(R.string.act_close), R.drawable.btn_primary, R.color.accent_ink);
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { logOverlay.setVisibility(View.GONE); refreshRouterBar(); }
        });
        TextView clear = pill(getString(R.string.act_clear), R.drawable.btn_ghost, R.color.text_dim);
        clear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { clearLog(); }
        });
        TextView copy = pill(getString(R.string.act_copy), R.drawable.btn_ghost, R.color.text_dim);
        copy.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { copyLog(); }
        });
        TextView share = pill(getString(R.string.act_share), R.drawable.btn_ghost, R.color.text_dim);
        share.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { shareLog(); }
        });
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        sl.setMarginStart(dp(6));
        bottom.addView(close, new LinearLayout.LayoutParams(0, dp(44), 1f));
        bottom.addView(clear, sl);
        bottom.addView(copy, sl);
        bottom.addView(share, sl);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(14);
        box.addView(bottom, blp);
        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        boxLp.setMargins(dp(14), dp(24), dp(14), dp(24));
        overlay.addView(box, boxLp);
        logOverlay = overlay;
        root.addView(logOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void showLog() {
        String text = AppLog.dump();
        logText.setText(text.length() == 0 ? getString(R.string.log_empty) : text);
        logOverlay.setVisibility(View.VISIBLE);
        refreshRouterBar();
        logScroll.post(new Runnable() {
            public void run() { logScroll.fullScroll(View.FOCUS_DOWN); }
        });
    }

    private void copyLog() {
        // The whole run, not just the tail that happens to still be in the buffer.
        String text = AppLog.fullText();
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm == null) { Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show(); return; }
        cm.setPrimaryClip(ClipData.newPlainText("log", text));
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
    }

    /**
     * Writes the whole log to a .txt in the app's cache and hands it to the share sheet, so it
     * leaves the phone as a file instead of a paste that gets cut off.
     */
    private void shareLog() {
        if (shareBusy) return;
        shareBusy = true;
        try {
            java.io.File dir = new java.io.File(getCacheDir(), LogFileProvider.DIR);
            dir.mkdirs();
            clearOldSharedFiles(dir);
            long nowMs = System.currentTimeMillis();
            String stamp = TimeText.fileStamp(nowMs);
            String name = "modem-log-" + stamp + "-" + (nowMs % 100000) + ".txt";
            byte[] data = AppLog.fullText().getBytes("UTF-8");
            java.io.File out = new java.io.File(dir, name);
            java.io.FileOutputStream fo = new java.io.FileOutputStream(out);
            try { fo.write(data); } finally { fo.close(); }
            Uri u = LogFileProvider.uriFor(name);
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_STREAM, u);
            i.putExtra(Intent.EXTRA_SUBJECT, name);
            i.setClipData(ClipData.newUri(getContentResolver(), name, u));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            AppLog.i("log", "share: " + data.length + " bytes as " + name);
            startActivity(Intent.createChooser(i, getString(R.string.share_log)));
        } catch (Throwable t) {
            AppLog.e("log", "share failed", t);
            Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show();
        } finally { shareBusy = false; }
    }

    /**
     * Writes the static files the modem served for the login page into one text pack and hands it
     * to the share sheet. Static files only: no HTML, no .lua, no .gch, so nothing that carries a
     * session token leaves the phone.
     */
    private void sharePageFiles() {
        if (pageShareBusy) return;
        final LegacyTlsProxy p = proxy;
        if (p == null) {
            Toast.makeText(this, R.string.page_files_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        pageShareBusy = true;
        Toast.makeText(this, R.string.page_files_working, Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            public void run() {
                java.io.File dir = new java.io.File(getCacheDir(), LogFileProvider.DIR);
                dir.mkdirs();
                String stamp = TimeText.fileStamp(System.currentTimeMillis());
                final String name = "modem-pages-" + stamp + ".txt";
                java.io.File out = new java.io.File(dir, name);
                String summary = null;
                try {
                    summary = p.exportStaticPages(out);
                } catch (Throwable t) {
                    AppLog.e("pages", "export failed", t);
                }
                if (summary == null) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            pageShareBusy = false;
                            Toast.makeText(MainActivity.this, R.string.page_files_empty, Toast.LENGTH_SHORT).show();
                        }
                    });
                    return;
                }
                AppLog.i("pages", "page files: " + summary + " as " + name);
                runOnUiThread(new Runnable() {
                    public void run() {
                        try {
                            Uri u = LogFileProvider.uriFor(name);
                            Intent i = new Intent(Intent.ACTION_SEND);
                            i.setType("text/plain");
                            i.putExtra(Intent.EXTRA_STREAM, u);
                            i.putExtra(Intent.EXTRA_SUBJECT, name);
                            i.setClipData(ClipData.newUri(getContentResolver(), name, u));
                            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(Intent.createChooser(i, getString(R.string.share_page_files)));
                        } catch (Throwable t) {
                            AppLog.e("pages", "share failed", t);
                            Toast.makeText(MainActivity.this, R.string.share_failed, Toast.LENGTH_SHORT).show();
                        } finally { pageShareBusy = false; }
                    }
                });
            }
        }).start();
    }

    /**
     * Only day-old shared files are dead weight. Deleting every share file on recreation could
     * pull a .txt from under a share target that has not read it yet.
     */
    private void clearSharedLogs() {
        clearOldSharedFiles(new java.io.File(getCacheDir(), LogFileProvider.DIR));
    }

    private void clearLog() {
        new AlertDialog.Builder(this)
                .setTitle("مسح السجل؟")
                .setMessage("السجل المحلي هيتمسح ومش هيترجع.")
                .setNegativeButton(R.string.dlg_no, null)
                .setPositiveButton(R.string.act_clear, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { clearLogNow(); }
                }).show();
    }

    private void clearLogNow() {
        AppLog.clear();
        AppLog.i("app", "log cleared by hand");
        showLog();
        Toast.makeText(this, R.string.log_cleared, Toast.LENGTH_SHORT).show();
    }

    private void copyDiagnostics() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm == null) { Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show(); return; }
        cm.setPrimaryClip(ClipData.newPlainText("diagnose", diagText.getText().toString()));
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ sheet

    private void openSheet() {
        if (sheetOpen) return;
        sheetOpen = true;
        refreshRouterBar();
        refreshSheet();
        scrim.animate().withEndAction(null).cancel();
        panel.animate().withEndAction(null).cancel();
        sheetRoot.setVisibility(View.VISIBLE);
        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(SHEET_ANIM_MS).start();
        panel.post(new Runnable() {
            public void run() {
                panel.setTranslationY(panel.getHeight());
                panel.animate().translationY(0f).setDuration(SHEET_ANIM_MS)
                        .setInterpolator(new DecelerateInterpolator()).start();
            }
        });
    }

    private void closeSheet() {
        if (!sheetOpen) return;
        sheetOpen = false;
        refreshRouterBar();
        panel.animate().translationY(panel.getHeight()).setDuration(SHEET_ANIM_MS)
                .setInterpolator(new DecelerateInterpolator()).start();
        scrim.animate().alpha(0f).setDuration(SHEET_ANIM_MS).withEndAction(new Runnable() {
            public void run() { sheetRoot.setVisibility(View.GONE); }
        }).start();
    }

    private void refreshSheet() {
        LegacyTlsProxy p = proxy;
        TlsProbe.Selection sel = p == null ? null : p.getSelection();
        if (sel == null) {
            statusLine.setText(R.string.status_offline);
            statusLine.setTextColor(col(R.color.text_dim));
        } else {
            statusLine.setText(getString(R.string.status_connected, shortLabel(sel)));
            statusLine.setTextColor(col(R.color.text));
        }
        String[] c = store.load();
        userField.setText(c != null ? c[0] : "admin");
        passField.setText("");
        autoSwitch.setChecked(prefs.autoLogin());
        note.setText(c != null
                ? "بيانات الراوتر محفوظة مشفرة على الهاتف؛ كلمة المرور لا تظهر بعد الحفظ."
                : "اكتب بيانات الراوتر هنا داخل التطبيق واحفظها؛ هتتخزن مشفرة على الهاتف.");
        note.setTextColor(col(R.color.text_dim));
        note.setVisibility(View.VISIBLE);
        plainRow.setVisibility(tlsFailedOnce ? View.VISIBLE : View.GONE);
    }

    /** "TLS 1.0 / AES-256" - enough to see at a glance, no internals. */
    private static String shortLabel(TlsProbe.Selection sel) {
        String suite = sel.negotiatedSuite == null ? "" : sel.negotiatedSuite;
        String bits = suite.contains("AES_256") ? "AES-256"
                : suite.contains("AES_128") ? "AES-128"
                : suite.contains("3DES") ? "3DES" : suite;
        String proto = "TLSv1".equals(sel.protocol) ? "TLS 1.0" : sel.protocol;
        return bits.length() == 0 ? proto : proto + " / " + bits;
    }

    private void showNote(int res) {
        note.setText(res);
        note.setTextColor(col(R.color.text_dim));
        note.setVisibility(View.VISIBLE);
    }

    private void saveLogin() {
        if (discoveryBusy || auditBusy || diagBusy) {
            note.setText("في فحص شغال دلوقتي؛ استنى لما يخلص قبل الحفظ.");
            note.setVisibility(View.VISIBLE);
            return;
        }
        String u = userField.getText().toString().trim();
        String p = passField.getText().toString();
        if (u.length() == 0) { showNote(R.string.need_user); return; }
        if (p.length() == 0) {
            // A second tap right after a successful save must not turn success into a warning.
            boolean justSaved = note.getVisibility() == View.VISIBLE
                    && getString(R.string.saved_ok).equals(note.getText().toString());
            if (!justSaved) showNote(R.string.need_pass);
            return;
        }
        try {
            store.save(u, p);
            passField.setText("");
            autoTries = 0;
            autoCapped = false;
            autoInFlight = false;
            prefs.setAutoLogin(true);
            autoSwitch.setChecked(true);
            showNote(R.string.saved_ok);
            if (routerOpen && routerState.isShown()) autofill();
        } catch (Exception e) {
            showNote(R.string.save_failed);
        }
    }

    private void forgetLogin() {
        new AlertDialog.Builder(this)
                .setTitle("نسيان بيانات الدخول؟")
                .setMessage("اسم المستخدم وكلمة المرور المحفوظين هيتمسحوا من الهاتف.")
                .setNegativeButton(R.string.dlg_no, null)
                .setPositiveButton(R.string.act_forget, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { forgetLoginNow(); }
                }).show();
    }

    private void forgetLoginNow() {
        store.forget();
        userField.setText("admin");
        passField.setText("");
        showNote(R.string.forgotten_ok);
    }

    // ------------------------------------------------------------------ work

    private List<TlsConnector> connectors() {
        List<TlsConnector> list = new ArrayList<TlsConnector>();
        // The platform stack is only an option where it still speaks TLSv1. Android 16 removed it,
        // so there the Platform attempt is not a faster path that fails, it is not a path at all:
        // ask once here and say so once, instead of failing it on every connection.
        boolean platform = PlatformTlsConnector.supportsTlsV1();
        if (platform) {
            try { list.add(new PlatformTlsConnector()); } catch (Exception ignored) { }
        } else {
            AppLog.i("platform", "TLSv1 not in this platform's stack (Android 16 removed it): "
                    + "Platform skipped, the raw client is the connection, not a fallback");
        }
        try { list.add(new RawTlsConnector()); } catch (Throwable ignored) { }
        TlsConnector bc = loadBc();
        if (bc != null) list.add(bc);
        return list;
    }

    private TlsConnector loadBc() {
        try {
            TlsConnector c = new BcTlsConnector();
            bcVersion = BcTlsConnector.version();
            return c;
        } catch (Throwable t) {
            bcError = t.getClass().getName() + ": " + t.getMessage();
            return null;
        }
    }

    /** Opens the original router page surface; starts the existing flow on first use. */
    private void openRouterPage() {
        if (backgroundLogin) {
            backgroundLoginGeneration++;
            backgroundLogin = false;
            discoveryBusy = false; autoRefreshRunning = false;
            discoveryMessage = "فتحت صفحة الراوتر؛ الدخول اليدوي/التلقائي فيها هو المسار دلوقتي.";
        }
        if (!routerOpen && System.currentTimeMillis() - lastRouterCloseAt > 60000L) {
            // A later explicit reopen is a new bounded episode; an old cap must not leave
            // the form merely filled forever. Rapid close/reopen keeps the cap.
            autoTries = 0;
            autoCapped = false;
        }
        routerOpen = true;
        if (shellRoot != null) shellRoot.setVisibility(View.GONE);
        refreshRouterBar();
        switch (routerState.open()) {
            case SHOW_PAGE:
                hideSplash();
                errorCard.setVisibility(View.GONE);
                web.setVisibility(View.VISIBLE);
                if (autofillPending) { autofillPending = false; autofill(); }
                break;
            case SHOW_LOADING:
                // Re-entering during load/login only resumes the view; it must not reload
                // the page or consume another automatic-login attempt.
                errorCard.setVisibility(View.GONE);
                web.setVisibility(View.INVISIBLE);
                showSplash();
                break;
            case SHOW_ERROR:
                failedState(true);
                if (routerState.errorRes() != 0) errorText.setText(routerState.errorRes());
                break;
            case START:
            default:
                showSplash(); // recreation during a start must not leave a blank page
                startWork();
                break;
        }
    }

    private void closeRouterPage() {
        routerOpen = false;
        autoInFlight = false;
        lastRouterCloseAt = System.currentTimeMillis();
        hideSplash();
        web.setVisibility(View.INVISIBLE);
        errorCard.setVisibility(View.GONE);
        if (shellRoot != null) shellRoot.setVisibility(View.VISIBLE);
        refreshRouterBar();
        refreshShellData();
    }

    private void bindFileListener(LegacyTlsProxy p) {
        p.setFileListener(new LegacyTlsProxy.FileListener() {
            public void onFile(final String name, final String mime, final byte[] body) {
                MainActivity target = current != null ? current : MainActivity.this;
                target.saveDownload(name, mime, body);
            }
        });
    }

    private void startWork() {
        synchronized (PROXY_LOCK) {
            if (startBusy) return;
            startBusy = true;
        }
        if (routerState.isStarting() || routerState.isLoading()) {
            synchronized (PROXY_LOCK) { startBusy = false; }
            return;
        }
        routerState.startBegan();
        routerOpen = true;
        if (shellRoot != null) shellRoot.setVisibility(View.GONE);
        refreshRouterBar();
        failedState(false);
        showSplash();
        new Thread(new Runnable() {
            public void run() {
                try {
                    synchronized (PROXY_LOCK) {
                    if (proxy == null) {
                        LegacyTlsProxy p = new LegacyTlsProxy(HOST, 443, 80, connectors(), MainActivity.this);
                        p.setHint(prefs.selection());
                        p.setUserAgent(WebSettings.getDefaultUserAgent(MainActivity.this));
                        // The whole point of this build: what one run paid for, the next run keeps.
                        p.setDiskCache(new DiskCache(new java.io.File(getCacheDir(), "http")));
                        seedPackIfNeeded(p);
                        bindFileListener(p);
                        if (isDestroyed()) { startBusy = false; return; }
                        port = p.start();
                        if (isDestroyed()) { p.stop(); startBusy = false; return; }
                        proxy = p;
                        // The proxy requires this per-process secret; only this app's WebView gets it.
                        CookieManager.getInstance().setCookie(LOCAL + port + "/",
                                LegacyTlsProxy.AUTH_COOKIE + "=" + p.authSecret() + "; Path=/; HttpOnly");
                    }
                    }
                    proxy.prewarm();
                    // No prefetch before login: there is no session yet and the page the modem
                    // would serve is the login page the user is already looking at.
                    String spec = proxy.currentSpec();
                    if (spec != null) prefs.setSelection(spec);
                    proxy.beginPage();
                    long t0 = System.currentTimeMillis();
                    final String html = fetch(LOCAL + port + "/", proxy.authSecret());
                    // A page can come from the disk cache with the modem switched off, so the
                    // connection state is the live handshake, never the fact that HTML arrived.
                    connected = html != null && proxy.currentSpec() != null;
                    if (connected) {
                        lastOkAt = TimeText.time(System.currentTimeMillis());
                    }
                    AppLog.i("app", "first page " + (html == null ? "failed" : html.length() + "B")
                            + " in " + (System.currentTimeMillis() - t0) + "ms, connection "
                            + proxy.currentSpec());
                    runOnUiThread(new Runnable() {
                        public void run() {
                            routerState.startFinished();
                            synchronized (PROXY_LOCK) { startBusy = false; }
                            if (isFinishing() || isDestroyed()) return;
                            connect.setStage(html == null ? ConnectView.FAILED : ConnectView.CONNECTED);
                            updateStrip();
                            updateCacheInfo();
                            showPage(html);
                        }
                    });
                } catch (final Exception e) {
                    connected = false;
                    AppLog.e("app", "start failed", e);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            connect.setStage(ConnectView.FAILED);
                            updateStrip();
                        }
                    });
                    runOnUiThread(new Runnable() {
                        public void run() {
                            routerState.startFinished();
                            synchronized (PROXY_LOCK) { startBusy = false; }
                            if (isFinishing() || isDestroyed()) return;
                            showError(R.string.err_generic);
                        }
                    });
                }
            }
        }).start();
    }

    private void retryNow() {
        if (discoveryBusy || auditBusy || diagBusy) {
            Toast.makeText(this, "في فحص شغال دلوقتي؛ استنى لما يخلص قبل إعادة الاتصال.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (routerState.isStarting() || routerState.isLoading()) return; // never corrupt an in-flight load
        routerState.retryBegan();
        LegacyTlsProxy p = proxy;
        // Judge the start that is ending before its state is dropped, then start over: a reconnect is a
        // fresh start, and the counter that stops the app trying twice in one start must not carry over.
        checkSkipOutcome();
        autoTries = 0;
        autoTriedUrl = null;
        autoCapped = false;
        if (policy != null) policy.restart();
        if (p != null) {
            p.reset();
            p.skipPageCacheOnce(); // a reconnect asks the modem, not our own disk
        }
        startWork();
    }

    private void showSplash() {
        splash.animate().withEndAction(null).cancel();
        splash.setVisibility(View.VISIBLE);
        splash.setAlpha(1f);
        if (prefs.connectAnim()) {
            AppLog.i("anim", "connect screen started");
            connect.setStage(ConnectView.CONNECTING);
            connect.start();
        }
    }

    private void hideSplash() {
        if (splash.getVisibility() != View.VISIBLE) return;
        connect.stop();
        splash.animate().alpha(0f).setDuration(180).withEndAction(new Runnable() {
            public void run() { splash.setVisibility(View.GONE); }
        }).start();
    }

    /** The page HTML is already in hand, so the first frame is the finished page, not a white screen. */
    private void showPage(String html) {
        String base = LOCAL + port + "/";
        if (html != null) {
            web.loadDataWithBaseURL(base, html, "text/html", "utf-8", base);
        } else {
            web.loadUrl(base);
        }
    }

    private void failedState(boolean on) {
        if (on) {
            hideSplash();
            web.setVisibility(View.INVISIBLE);
            errorCard.setVisibility(View.VISIBLE);
        } else {
            errorCard.setVisibility(View.GONE);
        }
    }

    private void showError(int res) {
        routerState.failed(res);
        refreshRouterBar();
        if (!routerOpen) return;
        failedState(true);
        errorText.setText(res);
    }

    @Override
    public void onProxyError(int kind) { onProxyError(kind, true); }

    @Override
    public void onProxyError(final int kind, final boolean documentRequest) {
        if (!documentRequest) return; // a failed subresource must not fail the document
        final MainActivity target = current != null ? current : this;
        target.runOnUiThread(new Runnable() {
            public void run() {
                if (target.routerState.isShown() && !target.routerState.isLoading()) return; // background errors must not trap a shown page
                if (kind == LegacyTlsProxy.ERR_TLS) target.tlsFailedOnce = true;
                target.showError(kind == LegacyTlsProxy.ERR_NO_NETWORK || kind == LegacyTlsProxy.ERR_UNREACHABLE
                        || kind == LegacyTlsProxy.ERR_TIMEOUT ? R.string.err_network
                        : kind == LegacyTlsProxy.ERR_TLS ? R.string.err_secure : R.string.err_generic);
            }
        });
    }

    private void confirmPlain() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.dlg_title)
                .setMessage(R.string.dlg_message)
                .setNegativeButton(R.string.dlg_no, null)
                .setPositiveButton(R.string.dlg_yes, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        closeSheet();
                        if (proxy != null) proxy.setPlainMode(true);
                        if (!routerState.isStarting() && !routerState.isLoading()) startWork();
                        else Toast.makeText(MainActivity.this,
                                "الاتصال غير المشفر هيتطبق في المحاولة الجاية.",
                                Toast.LENGTH_LONG).show();
                    }
                }).show();
    }

    /** Fetches the first page through the proxy so the WebView can show it complete. Null on any doubt. */
    private static String fetch(String url, String authSecret) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(7000);
            c.setReadTimeout(9000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("Accept-Encoding", "identity");
            if (authSecret != null) c.setRequestProperty(LegacyTlsProxy.AUTH_HEADER, authSecret);
            if (c.getResponseCode() != 200) return null;
            InputStream in = c.getInputStream();
            if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0 && bo.size() < 2 * 1024 * 1024) bo.write(buf, 0, n);
            in.close();
            String s = bo.toString("UTF-8");
            return s.length() < 40 || s.indexOf('<') < 0 ? null : s;
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ------------------------------------------------------------------ saved login

    private static void noAutofill(View v) {
        if (Build.VERSION.SDK_INT >= 26) v.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    }

    private static String js(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c < 0x20 || c == '<' || c == '>' || c == '&' || c == '\u2028' || c == '\u2029')
                sb.append(String.format("\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.append('"').toString();
    }

    /**
     * Fills the two fields and, when automatic login is on, submits once. The guard keeps a wrong
     * password from bouncing between the form and the error page on every load.
     */
    private void autofill() {
        if (autoInFlight) return; // overlapping calls must not burn both attempts on one form
        final String[] c = store.load();
        if (c == null) {
            // This used to return without a word, and his 20:35 start shows what that costs: the first page
            // of a cold start came up, the credentials could not be read, so nothing was filled in and
            // nothing was clicked, and the log said only that the page was shown. One line names it, and one
            // retry 600 ms later gives the keystore its second chance on the same page.
            AppLog.w("login", "nothing filled in: " + store.lastFailure());
            if (!credRetried && web != null) {
                credRetried = true;
                autoTriedUrl = null; // the retry is this same start, not a second attempt at it
                web.postDelayed(new Runnable() { public void run() { if (web != null) autofill(); } }, 600);
            }
            return;
        }
        String url = web.getUrl();
        if (url == null || !url.startsWith(LOCAL)) {
            AppLog.i("login", "nothing filled in: the page is not the loopback page yet");
            return;
        }
        boolean auto = prefs.autoLogin() || backgroundLogin;
        // Fixed once per start, so a refusal counted now cannot change this start's own path.
        policy.beginRun();
        final String shownPath = url.split("\\?", 2)[0]; // never the query: a login attempt carries the password in it
        autoCapped = false;
        if (auto && proxy != null && proxy.pageCameFromCache(shownPath)) {
            auto = false; // a cached form may carry a stale token; never burn an attempt on it
            AppLog.i("login", "cached login form: filled only, no automatic attempt consumed");
        }
        final int attemptNo = autoTries + 1;
        if (auto) {
            autoTriedUrl = shownPath;
            if (!LoginPolicy.mayAutoLogin(autoTries, AUTO_LOGIN_MAX)) {
                auto = false;
                autoCapped = true; // reported below, where the page itself says whether the form is gone
            } else {
                // The click is the login path on every start. His 3.8 log settles it: the app's own POST
                // comes back as the login page even with a fresh token and the session cookie in hand
                // (19:33:51 and 19:34:20), while the page's own submit goes through. There is nothing
                // worth trying first, and nothing left to skip.
                AppLog.i("login", "auto login attempt " + attemptNo + " of " + AUTO_LOGIN_MAX + " on "
                        + shownPath + ": the click, nothing posted by the app");
            }
        }
        // Confirmed login form only: Frm_Username + Frm_Password in the same form, and the click
        // target inside that form. A password field elsewhere (change-password, Wi-Fi) is never
        // filled or clicked.
        // Match the manual tap that works, exactly. Diagnosis (4.5.6 phone):
        // fields filled, auto stopped after two, manual Login entered. The old
        // script searched for the click target INSIDE the form only and fell
        // back to f.submit() -- but on this firmware the Login control and
        // Frm_Logintoken live OUTSIDE the form, so f.submit()/a bare submit
        // input bypassed the page handler that fetches/copies the token, and
        // the POST went out tokenless and was refused. It also burned an
        // attempt for a click that may never have submitted. Now: find the
        // real Login control anywhere in the document, replay the manual
        // event order (focus/keys/input/change/blur, then mousedown/mouseup/
        // click on the button), never f.submit(), keep the FakePasPassword
        // decoy empty, and count an attempt only when the proxy sees the
        // login POST actually reach the router.
        final String script = "(function(u,p,auto){"
                + "function q(s){try{return document.querySelector(s);}catch(e){return null;}}"
                + "function qa(s){try{return document.querySelectorAll(s);}catch(e){return [];}}"
                + "function fire(e,t){try{e.dispatchEvent(new Event(t,{bubbles:true,cancelable:true}));}catch(x){}}"
                + "function setv(e,v){try{e.focus();}catch(x){}"
                + "fire(e,'keydown');var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
                + "if(d&&d.set)d.set.call(e,v);else e.value=v;"
                + "fire(e,'input');fire(e,'keyup');fire(e,'change');try{e.blur();}catch(x){}fire(e,'blur');}"
                + "if(window.__ml_started)return 'already-started';window.__ml_started=true;"
                + "window.__ml_state='start';window.__ml_posted=false;window.__ml_clicks=0;"
                + "var pw=document.getElementById('Frm_Password')||q('input[name=Frm_Password]');"
                + "var us=document.getElementById('Frm_Username')||q('input[name=Frm_Username]');"
                + "if(!pw||!us||!pw.form||pw.form!==us.form){window.__ml_state='nofield';return 'nofield';}"
                + "var f=pw.form;"
                + "try{f.method='post';f.setAttribute('method','post');"
                + "f.action=location.pathname;f.setAttribute('action',location.pathname);"
                + "if(location.search.indexOf('Frm_Password')>=0)"
                + "history.replaceState(null,'',location.pathname);}catch(e){}"
                + "setv(us,u);setv(pw,p);"
                + "var fakes=qa('input[name*=Fake i],input[id*=Fake i]');"
                + "for(var fi=0;fi<fakes.length;fi++){if(fakes[fi]!==pw&&fakes[fi].value)setv(fakes[fi],'');}"
                + "function tf(){try{return document.querySelector('input[id*=oken i],input[name*=oken i]');}catch(e){return null;}}"
                + "if(!auto){window.__ml_state='filled';return 'filled';}"
                + "try{f.addEventListener('submit',function(){window.__ml_state='submitted';window.__ml_posted=true;},true);}catch(e){}"
                + "function vis(e){try{if(!e||e.disabled)return false;var r=e.getBoundingClientRect();return r.width>0&&r.height>0;}catch(x){return !!e;}}"
                + "function label(e){return ((e.id||'')+' '+(e.name||'')+' '+(e.value||'')+' '+(e.textContent||'')+' '+(e.className||'')).toLowerCase();}"
                + "function bound(e){try{if(!e)return false;"
                + "if(e.onclick||(e.getAttribute&&e.getAttribute('onclick')))return true;"
                + "var jq=window.jQuery;if(!jq||!jq._data)return false;"
                + "var a=jq._data(e,'events'),b=jq._data(f,'events');"
                + "return !!((a&&a.click&&a.click.length)||(b&&b.submit&&b.submit.length));}catch(x){return false;}}"
                + "function ctl(){var all=qa('input,button,a,[onclick]'),best=null,bs=-1;"
                + "for(var i=0;i<all.length;i++){var e=all[i];if(e===pw||e===us)continue;"
                + "var ty=(e.type||'').toLowerCase();"
                + "if(ty==='hidden'||ty==='password'||ty==='text'||ty==='checkbox')continue;"
                + "if(!vis(e))continue;var lb=label(e);"
                + "if(e.tagName==='A'&&!bound(e))continue;"
                + "if(/logout|log out|reset|cancel|forgot|register/.test(lb))continue;"
                + "var sc=0;if(/login|log in|sign in/.test(lb))sc+=50;"
                + "if(ty==='submit')sc+=20;if(ty==='button')sc+=15;"
                + "if(bound(e))sc+=30;if(e.form===f)sc+=10;"
                + "if(sc>bs){bs=sc;best=e;}}return bs>=20?best:null;}"
                + "function clickSeq(e){try{e.scrollIntoView();}catch(x){}"
                + "try{e.focus();}catch(x){}fire(e,'mousedown');fire(e,'mouseup');"
                + "window.__ml_clicks++;e.click();window.__ml_state='clicked-'+window.__ml_clicks;}"
                + "var where0=location.href,waited=0,clickedAt=-1;"
                + "function tick(){try{"
                + "if(!document.body||!document.body.contains(pw))return;"
                + "if(location.href!==where0||window.__ml_posted)return;"
                + "var e=ctl(),tv=tf(),tok=!!(tv&&tv.value&&tv.value.length);"
                + "if(clickedAt>=0){"
                + "if(waited-clickedAt>=12000&&window.__ml_clicks<2&&e){clickSeq(e);clickedAt=waited;}"
                + "else if(waited-clickedAt>=24000){window.__ml_state='click-no-submit';return;}"
                + "waited+=100;setTimeout(tick,100);return;}"
                + "var ready=document.readyState==='complete'&&e&&waited>=2000&&(tok||bound(e)||waited>=7000);"
                + "if(ready||waited>=20000){"
                + "if(e){clickSeq(e);clickedAt=waited;waited+=100;setTimeout(tick,100);}"
                + "else window.__ml_state='no-button';return;}"
                + "waited+=100;setTimeout(tick,100);}catch(x){window.__ml_state='click-failed';}}"
                + "setTimeout(tick,100);"
                + "return 'click mode, confirmed login form';"
                + "})(" + js(c[0]) + "," + js(c[1]) + "," + (auto ? "true" : "false") + ");";
        final boolean wasAuto = auto;
        final boolean cappedNow = autoCapped;
        final int tries = attemptNo;
        final boolean clickedFirst = auto && attemptNo == 1;
        ValueCallback<String> after = new ValueCallback<String>() {
            public void onReceiveValue(String v) {
                autoInFlight = false;
                String shown = v == null ? "?" : v.replace("\"", "");
                boolean form = !shown.contains("nofield");
                boolean fromCache = proxy != null && proxy.pageCameFromCache(shownPath);
                // No attempt is counted here: a filled form / a click that never
                // submits burns nothing. readLoginState counts only a login POST
                // the proxy actually sent to the router.
                if (shown.contains("nofield")) {
                    if (fromCache) {
                        // Our own cached copy: a page with no form on it says nothing about the session.
                        AppLog.i("login", "the page has no login form, but it came from our own cache: not a login");
                    } else {
                        // The modem answered this session with a page that has no form: the login landed.
                        AppLog.i("login", "the login form is gone after " + tries + " attempt(s): the login landed");
                        policy.landed();
                        autoTries = LoginPolicy.afterLanded();
                        autoCapped = false;
                    }
                } else if (cappedNow) {
                    AppLog.i("login", "auto login stopped after " + AUTO_LOGIN_MAX + " attempts on " + shownPath
                            + "; the form is still there, leaving it to him");
                    Toast.makeText(MainActivity.this,
                            "الدخول التلقائي وقف بعد محاولتين؛ البيانات مملوءة، دوس دخول يدوي أو احفظ البيانات من الإعدادات لمحاولة جديدة.",
                            Toast.LENGTH_LONG).show();
                }
                AppLog.i("login", "login form: " + shown);
                if (clickedFirst && form) web.postDelayed(new Runnable() {
                    public void run() { checkSkipOutcome(); }
                }, SKIP_CHECK_MS);
            }
        };
        autoInFlight = true;
        final int postsBefore = proxy == null ? 0 : proxy.loginPostsSeen();
        final boolean[] counted = { false };
        web.evaluateJavascript(script, after);
        if (wasAuto) {
            // Poll the page state and the proxy's actual-POST counter together:
            // the attempt exists only when a login POST reached the router.
            final int[] polls = { 3, 8, 15, 25, 40 };
            for (final int sec : polls) {
                web.postDelayed(new Runnable() {
                    public void run() { readLoginState(sec, postsBefore, counted); }
                }, sec * 1000L);
            }
        }
    }

    /**
     * Reads the page state and counts the attempt iff a login POST actually
     * reached the router since this episode began (proxy counter). A click
     * that never submitted counts nothing, however long it waited.
     */
    private void readLoginState(final int afterSeconds, final int postsBefore,
                                final boolean[] counted) {
        int posts = proxy == null ? postsBefore : proxy.loginPostsSeen();
        if (!counted[0] && posts > postsBefore) {
            counted[0] = true;
            autoTries = LoginPolicy.afterActualPost(autoTries);
            AppLog.i("login", "login POST reached the router: auto attempt "
                    + autoTries + " of " + AUTO_LOGIN_MAX + " counted");
        }
        if (web == null) return;
        web.evaluateJavascript("window.__ml_state||'gone'", new ValueCallback<String>() {
            public void onReceiveValue(String v) {
                String st = v == null ? "?" : v.replace("\"", "");
                AppLog.i("login", "auto login state after " + afterSeconds + "s: " + st
                        + " counted=" + counted[0]);
            }
        });
    }

    /**
     * A start that skipped the app's own login gets one look: if the modem has not given this session
     * a page behind the login, the click did not work, and the next start goes back to the app's own
     * login. Called from a timer after the click and again when the app closes.
     */
    private void checkSkipOutcome() {
        LoginPolicy pol = policy;
        if (pol == null || pol.landedThisRun()) return; // the modem served this session a page with no login form
        LegacyTlsProxy p = proxy;
        if (p != null && p.loggedIn()) return;
        AppLog.w("login", "the first click did not get in on this start: the page is still the login form");
    }

    // ------------------------------------------------------------------ diagnostics

    private void showDiagnostics() {
        diagOverlay.setVisibility(View.VISIBLE);
        refreshRouterBar();
        if (diagBusy || discoveryBusy || auditBusy) {
            if (!diagBusy) diagText.setText("في فحص شغال دلوقتي؛ استنى لما يخلص وبعدين شغّل التشخيص.");
            return;
        }
        diagBusy = true;
        final int generation = ++diagGeneration;
        diagText.setText(R.string.diag_running);
        final LegacyTlsProxy p = proxy;
        new Thread(new Runnable() {
            public void run() {
                StringBuilder head = new StringBuilder();
                if (bcError != null) head.append("BC: NOT LOADED  ").append(bcError).append('\n');
                else if (bcVersion != null) head.append("BC: loaded, ").append(bcVersion).append('\n');
                else head.append("BC: not started yet\n");
                head.append("الهدف: ").append(HOST).append('\n');
                final String prefix = head.toString();
                if (p == null) {
                    final String out = prefix + getString(R.string.diag_no_router_yet);
                    runOnUiThread(new Runnable() { public void run() {
                        if (generation == diagGeneration) diagText.setText(out);
                        diagBusy = false;
                    } });
                    return;
                }
                String report;
                try { report = p.diagnose(new TlsProbe.Progress() {
                    public void step(final String text) {
                        runOnUiThread(new Runnable() { public void run() { if (generation == diagGeneration) diagText.setText(prefix + text); } });
                    }
                }); } catch (Exception e) { report = "diagnostics failed: "
                        + e.getClass().getSimpleName(); }
                TlsProbe.Selection sel = p.getSelection();
                if (sel != null) report = report + "\n" + getString(R.string.diag_selected) + " " + sel.describe();
                final String out = prefix + "\n" + report;
                runOnUiThread(new Runnable() {
                    public void run() {
                        diagBusy = false;
                        if (generation != diagGeneration) return;
                        diagText.setText(out);
                        String spec = p.currentSpec();
                        if (spec != null) prefs.setSelection(spec);
                    }
                });
            }
        }).start();
    }


    // ------------------------------------------------------------------ phase 2 real data

    private void refreshShellData() {
        if (weCredsButton != null) weCredsButton.setText(
                weStore != null && weStore.exists() && prefs != null && prefs.weKeepSession()
                        ? "بيانات WE المحفوظة" : "احفظ WE وخليك كونكت");
        if (shell != null) shell.setWeState(weStore != null && weStore.exists(),
                prefs != null && prefs.weKeepSession());
        if (shell != null) shell.setDiagnosticsTraceExists(
                diagnosticsTrace != null && diagnosticsTrace.exists());
        if (shell != null && snapshots != null)
            shell.updateData(snapshots.view(discoveryMessage, discoveryBusy));
    }

    private void saveDiscoveryTrace(RealData.Discovery result) {
        if (diagnosticsTrace != null && result != null)
            diagnosticsTrace.save(result.traceText());
    }

    /**
     * Read-only discovery through the session the user already signed in to. It never starts a
     * login, never posts, and never changes a router setting. Without that session it says so
     * instead of guessing.
     */
    private LegacyTlsProxy ensureProxy() {
        synchronized (PROXY_LOCK) {
            if (proxy != null) return proxy;
            try {
                LegacyTlsProxy p = new LegacyTlsProxy(HOST, 443, 80, connectors(), this);
                p.setHint(prefs.selection());
                p.setUserAgent(WebSettings.getDefaultUserAgent(this));
                p.setDiskCache(new DiskCache(new java.io.File(getCacheDir(), "http")));
                seedPackIfNeeded(p);
                bindFileListener(p);
                port = p.start();
                proxy = p;
                CookieManager.getInstance().setCookie(LOCAL + port + "/",
                        LegacyTlsProxy.AUTH_COOKIE + "=" + p.authSecret() + "; Path=/; HttpOnly");
                return p;
            } catch (Exception e) { return null; }
        }
    }
    private boolean loginWithSaved(LegacyTlsProxy p) {
        // Identity gate: never send saved router credentials to an unknown
        // 192.168.1.1 on a foreign network before this router was confirmed once.
        if (prefs == null || (!prefs.routerKnown() && prefs.selection() == null)) return false;
        String[] c = store == null ? null : store.load();
        return c != null && c.length == 2 && p.loginSaved(c[0], c[1]);
    }
    private void discoverRouterData() { discoverRouterData(false); }

    private boolean canAutoRefreshRouter() {
        LegacyTlsProxy p = proxy;
        // Foreground only. An open shell page/overlay/router page must not block
        // self-discovery; only an in-flight router login/load or another check
        // does, so two logins never race the same session.
        return foreground
                && ((p != null && p.loggedIn()) || (store != null && store.exists()))
                && !discoveryBusy && !auditBusy && !diagBusy
                // A hidden router page still loading must not block shell live
                // refresh forever; only a visible load/login races discovery.
                && !(routerOpen && (routerState.isStarting() || routerState.isLoading()))
                // Never rotate the session under a visible login form: a background saved-login
                // POST between the page load and the click invalidates its SID/token pair.
                && !(routerOpen && routerState.isShown() && (p == null || !p.loggedIn()));
    }

    private void scheduleAutoRefresh() {
        autoRefreshHandler.removeCallbacks(autoRefreshTick);
        if (!foreground) return;
        // One real read a minute from attempt start, not a minute after a
        // long discovery finishes (that stretched the period past a minute
        // and let the home page age silently).
        long delay = 60000L;
        if (lastAutoAttemptAt > 0) {
            long elapsed = System.currentTimeMillis() - lastAutoAttemptAt;
            delay = Math.max(5000L, 60000L - elapsed);
        }
        autoRefreshHandler.postDelayed(autoRefreshTick, delay);
    }

    private void resumePendingAutoRefresh() {
        if (foreground && autoRefreshPending && !discoveryBusy
                && canAutoRefreshRouter()) discoverRouterData(true);
    }

    private void discoverRouterData(final boolean automatic) {
        if (automatic) {
            long nowMs = System.currentTimeMillis();
            // One automatic attempt a minute at most, success or failure, so a
            // wrong saved password is never hammered on every resume.
            if (!autoRefreshPending && nowMs - lastAutoAttemptAt < 55000L) return;
            if (!canAutoRefreshRouter()) return;
            if (!autoRefreshPending) sessionReloginUsed = false;
            autoRefreshPending = false;
            lastAutoAttemptAt = nowMs;
        }
        if (discoveryBusy) {
            if (automatic) return;
            // The same button cancels: discovery stops between pages, session untouched.
            autoRefreshPending = false;
            discoveryCancel.set(true);
            if (proxy != null) proxy.cancelDiscovery();
            discoveryMessage = "جارٍ إلغاء الاكتشاف…";
            refreshShellData();
            refreshRouterBar();
            return;
        }
        if (auditBusy || diagBusy) {
            discoveryMessage = "في فحص شغال دلوقتي؛ استنى لما يخلص وبعدين شغّل الاكتشاف. "
                    + "تقدر تصدّر التشخيص من صفحة التشخيص.";
            saveDiscoveryTrace(RealData.notStartedDiscovery("another_check_busy",
                    discoveryMessage, System.currentTimeMillis()));
            refreshShellData();
            refreshRouterBar();
            return;
        }
        if (routerOpen && (routerState.isStarting() || routerState.isLoading())) {
            discoveryMessage = "صفحة الراوتر لسه بتحمّل أو بتسجّل الدخول؛ استنى لحظة وجرّب تاني.";
            refreshShellData(); refreshRouterBar(); return;
        }
        discoveryBusy = true;
        autoRefreshRunning = automatic;
        discoveryCancel.set(false);
        discoveryMessage = "جارٍ تسجيل الدخول بالبيانات المحفوظة واستكشاف صفحات الراوتر الآمنة ذاتيًا…";
        refreshShellData(); refreshRouterBar();
        new Thread(new Runnable() { public void run() {
            LegacyTlsProxy p = null;
            boolean ok = false;
            try {
                p = ensureProxy();
                // The app's own POST is historically refused by this firmware even
                // with fresh token+cookies; the page's own Login click is what
                // works manually. Background self-login therefore uses the
                // hidden WebView click below, never a doomed POST first.
                ok = p != null && p.loggedIn();
            } catch (Exception ignored) { ok = false; }
            final LegacyTlsProxy fp = p;
            final boolean loginOk = ok;
            runOnUiThread(new Runnable() { public void run() {
                if (discoveryCancel.get()) {
                    discoveryBusy = false; autoRefreshRunning = false;
                    discoveryMessage = "اتلغى الاكتشاف.";
                    scheduleAutoRefresh();
                    refreshShellData(); refreshRouterBar();
                    resumePendingAutoRefresh();
                    return;
                }
                if (!loginOk && fp != null && store != null && store.exists()
                        && prefs != null && prefs.autoLogin()
                        && (prefs.routerKnown() || prefs.selection() != null)
                        && !routerOpen
                        && (!autoRefreshRunning
                            || System.currentTimeMillis() - backgroundLoginFailedAt > 300000L)) {
                    startBackgroundRouterLogin(fp);
                    return;
                }
                if (!loginOk || fp == null) {
                    discoveryBusy = false; autoRefreshRunning = false;
                    discoveryMessage = store != null && store.exists()
                            ? "تعذر تسجيل الدخول الذاتي بالبيانات المحفوظة؛ افتح صفحة الراوتر للتحقق منها، وآخر قراءة صحيحة لسه معروضة."
                            : "احفظ اسم مستخدم وكلمة مرور الراوتر من إعدادات التطبيق أولًا عشان الاكتشاف يشتغل ذاتيًا.";
                    saveDiscoveryTrace(RealData.notStartedDiscovery("saved_login_failed",
                            discoveryMessage, System.currentTimeMillis()));
                    scheduleAutoRefresh(); refreshShellData(); refreshRouterBar(); return;
                }
                fp.beginDiscovery();
                captureRouterDom(fp);
            }});
        }}).start();
    }

    /** Hidden page-login: same WebView, form handler and click as the manual
     * tap that works, while the shell stays visible. Bounded poll; cancel and
     * pause stop it, success hands the live session to discovery. */
    private void startBackgroundRouterLogin(final LegacyTlsProxy p) {
        final int generation = ++backgroundLoginGeneration;
        backgroundLogin = true;
        autoTries = 0;
        autoCapped = false;
        autoInFlight = false;
        discoveryMessage = "جارٍ تسجيل الدخول ذاتيًا من صفحة الراوتر في الخلفية…";
        refreshShellData(); refreshRouterBar();
        if (web != null) {
            // VISIBLE but behind the opaque shell: an INVISIBLE WebView can
            // have its page timers throttled, and the click script is timer-driven.
            web.setVisibility(View.VISIBLE);
            if (shellRoot != null) shellRoot.bringToFront();
            p.skipPageCacheOnce();
            web.loadUrl(LOCAL + port + "/");
        }
        final long deadline = System.currentTimeMillis() + 45000L;
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() { public void run() {
            if (generation != backgroundLoginGeneration || !backgroundLogin) return;
            if (discoveryCancel.get() || !foreground) {
                backgroundLogin = false;
                if (web != null) web.stopLoading();
                discoveryBusy = false; autoRefreshRunning = false;
                discoveryMessage = "اتلغى الاكتشاف.";
                scheduleAutoRefresh(); refreshShellData(); refreshRouterBar();
                resumePendingAutoRefresh();
                return;
            }
            if (p.loggedIn()) {
                // Let dashboard frames/resources settle on the single modem
                // connection before discovery reads rotate the session.
                if (System.currentTimeMillis() < deadline - 42000L) {
                    autoRefreshHandler.postDelayed(poll[0], 1000L);
                    return;
                }
                backgroundLoginFailedAt = 0;
                p.beginDiscovery();
                captureRouterDom(p);
                return;
            }
            if (System.currentTimeMillis() > deadline) {
                backgroundLogin = false;
                backgroundLoginFailedAt = System.currentTimeMillis();
                if (web != null) web.stopLoading();
                discoveryBusy = false; autoRefreshRunning = false;
                discoveryMessage = "تعذر تسجيل الدخول الذاتي بالبيانات المحفوظة؛ "
                        + "افتح صفحة الراوتر للتحقق منها، وآخر قراءة صحيحة لسه معروضة.";
                saveDiscoveryTrace(RealData.notStartedDiscovery("saved_login_failed",
                        discoveryMessage, System.currentTimeMillis()));
                scheduleAutoRefresh(); refreshShellData(); refreshRouterBar();
                return;
            }
            autoRefreshHandler.postDelayed(poll[0], 1000L);
        }};
        autoRefreshHandler.postDelayed(poll[0], 1000L);
    }

    /**
     * Snapshot of the page the user is already signed in to, read from the live DOM:
     * no extra request, no token/Referer replay. Secret inputs and scripts are removed
     * inside the page before anything returns; values script wrote into inputs are
     * synced first, which is exactly what the raw HTML was missing.
     */
    private void captureRouterDom(final LegacyTlsProxy p) {
        // Self-discovery at app open has no router page yet: never wait on a
        // blank WebView DOM, go straight to the allowlisted GET seeds.
        if (web == null || (!routerOpen && !backgroundLogin)) {
            backgroundLogin = false;
            startDiscovery(p, null, null);
            return;
        }
        final boolean[] done = { false };
        // Recursive same-origin frame capture: ZTE firmware serves the visible
        // WLAN/LAN table inside a frame, so top-document-only snapshots missed it.
        // Secrets/scripts removed in every document; caps: depth 3, 12 frames,
        // ~700KB total; cycles and cross-origin frames are skipped.
        String script = "(function(){try{"
                + "var budget=[700000],seen=[],out=[];"
                + "function clean(doc){var live=doc.querySelectorAll('input,select,textarea');"
                + "var c=doc.documentElement.cloneNode(true);"
                + "var cl=c.querySelectorAll('input,select,textarea');"
                + "for(var i=Math.min(live.length,cl.length)-1;i>=0;i--){"
                + "var n=((live[i].name||'')+' '+(live[i].id||'')).toLowerCase();"
                + "if(/password|passwd|passphrase|token|session|pppoe|serial|secret|psk|wpakey|wpa_key|wlan_key|credential|pin|auth|cookie/.test(n)"
                + "||live[i].type==='password'){cl[i].remove();continue;}"
                + "if(live[i].tagName==='SELECT'){cl[i].setAttribute('data-value',live[i].value);"
                + "for(var j=0;j<cl[i].options.length;j++)"
                + "cl[i].options[j].selected=(j===live[i].selectedIndex);}"
                + "else if(live[i].tagName==='TEXTAREA'){cl[i].textContent=live[i].value;}"
                + "else{cl[i].setAttribute('value',live[i].value);}}"
                + "var x=c.querySelectorAll('script,object,embed,link,frame,iframe');"
                + "for(var k=0;k<x.length;k++)x[k].remove();"
                + "var ln=c.querySelectorAll('a,form');"
                + "for(var m=0;m<ln.length;m++){"
                + "var u=(ln[m].getAttribute('href')||ln[m].getAttribute('action')||'').toLowerCase();"
                + "if(/token|session|password|secret|auth|cookie/.test(u)){"
                + "ln[m].removeAttribute('href');ln[m].removeAttribute('action');}}"
                + "return c.outerHTML;}"
                + "function walk(win,depth){if(depth>3||out.length>=13||budget[0]<=0)return;"
                + "var doc;try{doc=win.document;}catch(e){return;}"
                + "if(!doc||!doc.documentElement)return;"
                + "for(var i=0;i<seen.length;i++)if(seen[i]===doc)return;"
                + "seen.push(doc);"
                + "var path='/';try{path=win.location.pathname||'/';}catch(e){}"
                + "var cap=depth===0?Math.min(300000,budget[0]):budget[0];"
                + "var html=clean(doc).slice(0,Math.max(0,cap));"
                + "budget[0]-=html.length;out.push({path:path,html:html});"
                + "var frames=doc.querySelectorAll('frame,iframe');"
                + "for(var j=0;j<frames.length;j++){"
                + "try{var cw=frames[j].contentWindow;"
                + "if(cw&&cw.location.origin===location.origin)walk(cw,depth+1);}"
                + "catch(e){}}}"
                + "walk(window,0);return JSON.stringify(out);"
                + "}catch(e){return '';}})()";
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            public void run() {
                if (done[0]) return;
                done[0] = true;
                if (discoveryCancel.get()) {
                    discoveryBusy = false; autoRefreshRunning = false;
                    discoveryMessage = "اتلغى الاكتشاف.";
                    scheduleAutoRefresh(); refreshShellData(); refreshRouterBar();
                    resumePendingAutoRefresh();
                    return;
                }
                startDiscovery(p, null, null);
            }
        }, 3000);
        try {
            web.evaluateJavascript(script, new ValueCallback<String>() {
                public void onReceiveValue(String value) {
                    if (done[0]) return;
                    done[0] = true;
                    String dom = null;
                    String domPath = null;
                    try {
                        Object parsed = new org.json.JSONTokener(value).nextValue();
                        if (parsed instanceof String && ((String) parsed).length() > 0) {
                            org.json.JSONArray docs =
                                    new org.json.JSONArray((String) parsed);
                            StringBuilder merged = new StringBuilder();
                            for (int i = 0; i < docs.length() && i < 13; i++) {
                                org.json.JSONObject doc = docs.getJSONObject(i);
                                String path = doc.optString("path", "/");
                                String html = doc.optString("html", "");
                                if (html.length() == 0) continue;
                                if (i == 0) domPath = RealData.safeVisitedPath(path);
                                else {
                                    String safe = RealData.safeVisitedPath(path);
                                    String name = safe == null ? "frame" : safe;
                                    int slash = name.lastIndexOf('/');
                                    if (slash >= 0) name = name.substring(slash + 1);
                                    int q = name.indexOf('?');
                                    if (q >= 0) name = name.substring(0, q);
                                    if (!name.matches("[A-Za-z0-9_.-]{1,80}"))
                                        name = "frame";
                                    merged.append("<!--modemlogin-frame:")
                                            .append(name).append("-->\n");
                                }
                                merged.append(html).append('\n');
                                if (merged.length() > 720000) break;
                            }
                            if (merged.length() > 0) dom = merged.toString();
                        }
                    } catch (Exception ignored) { }
                    if (discoveryCancel.get()) {
                        discoveryBusy = false;
                        autoRefreshRunning = false;
                        discoveryMessage = "اتلغى الاكتشاف.";
                        scheduleAutoRefresh();
                        refreshShellData();
                        refreshRouterBar();
                        resumePendingAutoRefresh();
                        return;
                    }
                    startDiscovery(p, dom, domPath);
                }
            });
        } catch (Exception e) {
            if (!done[0]) { done[0] = true; startDiscovery(p, null, null); }
        }
    }

    private RealData.Discovery runDiscoveryOnce(final LegacyTlsProxy p,
            final String domHtml, final String domPath, final int generation) {
        return RealData.discover(
                new RealData.PageReader() {
                    public LegacyTlsProxy.Page read(String path) {
                        return p.readPageDiscovery(path);
                    }
                }, p.visitedPages(), System.currentTimeMillis(), 15000L,
                new RealData.DiscoveryProgress() {
                    public void onPage(final String name, final int done,
                                       final int queued) {
                        final MainActivity t = current != null ? current : MainActivity.this;
                        t.runOnUiThread(new Runnable() {
                            public void run() {
                                if (generation != discoveryGeneration || !discoveryBusy)
                                    return;
                                discoveryMessage = "بيقرأ " + name + "… ("
                                        + (done + 1) + " من " + (done + queued)
                                        + " صفحة كحد أقصى) — دوس إلغاء الاكتشاف لو عايز توقف.";
                                t.refreshShellData();
                            }
                        });
                    }
                },
                new RealData.CancelFlag() {
                    public boolean cancelled() { return discoveryCancel.get(); }
                }, domHtml, domPath);
    }

    private void startDiscovery(final LegacyTlsProxy p, final String domHtml,
                                final String domPath) {
        backgroundLogin = false;
        final int generation = ++discoveryGeneration;
        final int deletesAtStart = deleteGeneration;
        discoveryMessage = "جارٍ قراءة صفحات الراوتر قراءة فقط…";
        refreshShellData();
        refreshRouterBar();
        new Thread(new Runnable() {
            public void run() {
                String message;
                try {
                    RealData.Discovery result =
                            runDiscoveryOnce(p, domHtml, domPath, generation);
                    // Session proved gone mid-read: re-login once with the saved
                    // credentials and re-read in the same minute, instead of
                    // trusting a stale loggedIn flag and ageing for 37 minutes.
                    if (result.sessionDropped && !discoveryCancel.get()) {
                        p.markSessionDropped();
                        if (!sessionReloginUsed) {
                            sessionReloginUsed = true;
                            autoRefreshPending = true;
                        }
                    } else if (result.dsl == null && result.devices == null
                            && result.wifi == null && result.readPages.isEmpty()
                            && !result.cancelled) {
                        p.markSessionDropped();
                    }
                    final long now = System.currentTimeMillis();
                    boolean saved = true;
                    if (deletesAtStart != deleteGeneration) {
                        saved = false;
                    } else {
                        if (result.dsl != null) saved = snapshots.addDsl(result.dsl, now) && saved;
                        if (result.devices != null)
                            saved = snapshots.addDevices(result.devices, now) && saved;
                        if (result.wifi != null)
                            saved = snapshots.addWifi(result.wifi, now) && saved;
                    }
                    boolean traceSaved = diagnosticsTrace == null
                            || diagnosticsTrace.save(result.traceText());
                    boolean readSomething = result.dsl != null || result.devices != null
                            || result.wifi != null;
                    if (readSomething && saved) {
                        long latest = 0;
                        if (snapshots.latestDsl() != null)
                            latest = Math.max(latest, snapshots.latestDsl().atMs);
                        if (snapshots.latestDevices() != null)
                            latest = Math.max(latest, snapshots.latestDevices().atMs);
                        if (snapshots.latestWifi() != null)
                            latest = Math.max(latest, snapshots.latestWifi().atMs);
                        if (latest > 0) lastRouterRefreshAt = latest;
                    }
                    String refreshState = readSomething && saved
                            ? " " + RealData.freshnessLabel(lastRouterRefreshAt,
                                    System.currentTimeMillis()) + "."
                            : " التحديث ما جابش قراءة جديدة؛ آخر قراءة صحيحة لسه معروضة"
                                    + (lastRouterRefreshAt > 0
                                            ? " (" + RealData.freshnessLabel(
                                                    lastRouterRefreshAt,
                                                    System.currentTimeMillis()) + ")."
                                            : ".");
                    message = (saved ? result.message
                            : result.message + " لكن حفظ اللقطة محليًا فشل.") + refreshState;
                    if (snapshots.lastDslKeptComplete)
                        message += " القراءة الجديدة جزئية، فأُبقيت آخر قراءة كاملة "
                                + "بوقتها بدل تقديم الجزئية كحية.";
                    if (!"none".equals(result.wifiMissingReason()))
                        message += " سبب عدم اكتمال الواي فاي/الزائر: "
                                + result.wifiMissingReason() + ".";
                    if (!traceSaved) message += " وحفظ سجل التشخيص محليًا فشل.";
                    AppLog.i("discovery", "wifiSsid=" + (result.wifi != null
                            && result.wifi.ssid != null)
                            + " guestKnown=" + (result.wifi != null
                            && result.wifi.guestEnabled != null)
                            + " attempted=" + result.trace.size()
                            + " read=" + result.readPages.size()
                            + " unread=" + result.unreadPages.size()
                            + " dsl=" + (result.dsl != null)
                            + " devices=" + (result.devices == null ? 0 : result.devices.devices.size())
                            + " sessionDropped=" + result.sessionDropped
                            + " stop=" + result.stopReason
                            + " wifiMissing=" + result.wifiMissingReason());
                } catch (Exception e) {
                    // A thrown discovery must never leave discoveryBusy set:
                    // that silently killed every later minute refresh.
                    message = "الاكتشاف وقف بخطأ داخلي (" + e.getClass().getSimpleName()
                            + ")؛ آخر قراءة صحيحة لسه معروضة وهيعيد المحاولة تلقائيًا.";
                    AppLog.w("discovery", "discovery failed: "
                            + e.getClass().getSimpleName());
                }
                final String finalMessage = message;
                final MainActivity target = current != null ? current : MainActivity.this;
                target.runOnUiThread(new Runnable() {
                    public void run() {
                        if (generation != discoveryGeneration) return;
                        discoveryBusy = false;
                        autoRefreshRunning = false;
                        discoveryMessage = finalMessage;
                        scheduleAutoRefresh();
                        target.refreshShellData();
                        target.refreshRouterBar();
                        target.resumePendingAutoRefresh();
                    }
                });
            }
        }).start();
    }

    private void exportSnapshots() {
        if (snapshots == null || snapshots.count() == 0) return;
        long now = System.currentTimeMillis();
        if (now - lastExportAt < 2000) return;
        lastExportAt = now;
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_SUBJECT, "ModemLogin snapshots (redacted)");
        intent.putExtra(Intent.EXTRA_TEXT, snapshots.exportRedacted());
        try {
            startActivity(Intent.createChooser(intent, "تصدير اللقطات منقّحة"));
        } catch (Exception e) {
            Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * User-triggered diagnostics export: a redacted .txt in private cache handed to Android's
     * share sheet. Nothing is uploaded, and the file is never deleted from under a share target
     * that may read it late; only day-old share files are cleaned up.
     */
    private void exportDiagnostics() {
        if (diagnosticsExportBusy) return;
        diagnosticsExportBusy = true;
        try {
            DiagnosticsExport.Info info = new DiagnosticsExport.Info();
            info.exportedAtMs = System.currentTimeMillis();
            info.appVersion = versionName();
            info.appCode = versionCode();
            info.androidRelease = Build.VERSION.RELEASE;
            info.androidApi = Build.VERSION.SDK_INT;
            info.deviceMaker = Build.MANUFACTURER;
            info.deviceModel = Build.MODEL;
            info.bcState = bcError != null ? "not loaded"
                    : bcVersion != null ? "loaded, " + bcVersion : "not started yet";
            info.routerTarget = HOST;
            LegacyTlsProxy p = proxy;
            info.proxyStarted = p != null;
            info.routerLoggedIn = p != null && p.loggedIn();
            TlsProbe.Selection selection = p == null ? null : p.getSelection();
            info.tlsSelection = selection == null ? "not selected yet" : selection.describe();
            info.performance = p == null ? null : p.perfReport();
            info.snapshotCount = snapshots == null ? 0 : snapshots.count();
            info.latestDslAt = snapshots == null || snapshots.latestDsl() == null ? null
                    : String.valueOf(snapshots.latestDsl().atMs);
            info.latestDevicesAt = snapshots == null || snapshots.latestDevices() == null ? null
                    : String.valueOf(snapshots.latestDevices().atMs);
            info.lastDiscoveryTrace = diagnosticsTrace == null ? null : diagnosticsTrace.load();
            info.lastWeTrace = weTrace == null ? null : weTrace.load();
            info.latestQuotaAt = snapshots == null || snapshots.latestQuota() == null ? null
                    : String.valueOf(snapshots.latestQuota().atMs);

            String text = DiagnosticsExport.build(info);
            java.io.File dir = new java.io.File(getCacheDir(), LogFileProvider.DIR);
            dir.mkdirs();
            clearOldSharedFiles(dir);
            String stamp = TimeText.fileStamp(info.exportedAtMs);
            String name = "modemlogin-diagnostics-" + stamp + "-"
                    + (info.exportedAtMs % 100000) + ".txt";
            java.io.File out = new java.io.File(dir, name);
            java.io.FileOutputStream fo = new java.io.FileOutputStream(out);
            try { fo.write(text.getBytes("UTF-8")); } finally { fo.close(); }
            Uri uri = LogFileProvider.uriFor(name);
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("text/plain");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.putExtra(Intent.EXTRA_SUBJECT, name);
            intent.setClipData(ClipData.newUri(getContentResolver(), name, uri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            AppLog.i("diagnostics", "export: " + text.length() + " chars as " + name);
            startActivity(Intent.createChooser(intent, "تصدير التشخيص"));
        } catch (Throwable t) {
            AppLog.e("diagnostics", "export failed", t);
            Toast.makeText(this, R.string.share_failed, Toast.LENGTH_SHORT).show();
        } finally {
            diagnosticsExportBusy = false;
        }
    }

    private void confirmDeleteDiagnostics() {
        if (diagnosticsTrace == null || !diagnosticsTrace.exists()) {
            Toast.makeText(this, "مفيش سجل اكتشاف محفوظ.", Toast.LENGTH_SHORT).show();
            refreshShellData();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("حذف سجل آخر اكتشاف؟")
                .setMessage("هيتمسح سجل آخر اكتشاف المحفوظ محليًا بس. "
                        + "اللقطات وإعدادات الراوتر وبيانات الدخول مش هتتأثر.")
                .setPositiveButton("حذف", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        boolean deleted = diagnosticsTrace.delete();
                        discoveryMessage = deleted ? "اتمسح سجل آخر اكتشاف."
                                : "حذف سجل آخر اكتشاف فشل؛ السجل لسه محفوظ.";
                        refreshShellData();
                    }
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private static void clearOldSharedFiles(java.io.File dir) {
        java.io.File[] stale = dir.listFiles();
        if (stale == null) return;
        long cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L;
        for (java.io.File f : stale)
            if (f.isFile() && f.lastModified() < cutoff) f.delete();
    }

    private void confirmDeleteSnapshots() {
        if (snapshots == null || snapshots.count() == 0) return;
        new AlertDialog.Builder(this)
                .setTitle("حذف كل اللقطات؟")
                .setMessage("هتتمسح لقطات الباقة والخط والأجهزة المحفوظة على الهاتف. "
                        + "إعدادات الراوتر وبيانات الدخول مش هتتأثر.")
                .setPositiveButton("حذف", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        boolean deleted = snapshots.deleteAll();
                        if (deleted) deleteGeneration++;
                        discoveryMessage = deleted ? "اتمسحت كل اللقطات المحلية."
                                : "حذف اللقطات فشل؛ البيانات لسه محفوظة.";
                        refreshShellData();
                    }
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    // ------------------------------------------------------------------ WE portal

    /**
     * Official WE portal in its own WebView, restricted to WE's official hosts. The user signs in
     * personally; credentials they explicitly save are encrypted under an Android Keystore key on
     * this phone only (allowBackup=false, never logged/exported) and are injected only into a page
     * whose current URL is an exact official host. Session cookies persist in the app-private
     * WebView store, with an encrypted backup of the cookies Android exposes, so reopening WE
     * normally lands already connected; if WE expired the session, one bounded auto-relogin runs
     * and CAPTCHA/2FA or a rejected password hands control back to the user with a clear message.
     */
    private void buildWePortal() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(col(R.color.bg));
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(8), dp(8), dp(8));
        bar.setBackgroundColor(col(R.color.card));
        TextView back = pill("رجوع", R.drawable.btn_ghost, R.color.text);
        back.setPadding(dp(16), dp(10), dp(16), dp(10));
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closeWePortal(); }
        });
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        TextView read = pill("قراءة الباقة", R.drawable.btn_primary, R.color.accent_ink);
        read.setPadding(dp(16), dp(10), dp(16), dp(10));
        read.setContentDescription("قراءة الباقة من صفحة WE الرسمية الظاهرة");
        read.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { inspectWePage(true); }
        });
        LinearLayout.LayoutParams readLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
        readLp.setMarginStart(dp(8));
        bar.addView(read, readLp);
        TextView creds = pill(weStore != null && weStore.exists()
                        && prefs != null && prefs.weKeepSession()
                        ? "بيانات WE المحفوظة" : "احفظ WE وخليك كونكت",
                R.drawable.btn_ghost, R.color.text);
        weCredsButton = creds;
        creds.setPadding(dp(16), dp(10), dp(16), dp(10));
        creds.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { guardWeCredentialEdit(new Runnable() {
                public void run() { showWeCredentialDialog(); }
            }); }
        });
        LinearLayout.LayoutParams credsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48));
        credsLp.setMarginStart(dp(8));
        bar.addView(creds, credsLp);
        box.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        weStatus = new TextView(this);
        weStatus.setTextSize(14);
        weStatus.setTextColor(col(R.color.text_dim));
        weStatus.setPadding(dp(16), dp(8), dp(16), dp(8));
        weStatus.setText("WE الرسمي: my.te.eg — سجّل دخولك بنفسك، وبعد ما توصل لصفحة الباقة "
                + "دوس «قراءة الباقة».");
        box.addView(weStatus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        weWeb = new WebView(this);
        noAutofill(weWeb);
        WebSettings ws = weWeb.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setSaveFormData(false);
        ws.setSavePassword(false);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        if (Build.VERSION.SDK_INT >= 21)
            ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= 21)
            cookies.setAcceptThirdPartyCookies(weWeb, true); // CAPTCHA widgets the user completes
        weWeb.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String url = r.getUrl() == null ? null : r.getUrl().toString();
                if (WePortal.allowedUrl(url)) return false;
                Toast.makeText(MainActivity.this,
                        "الرابط ده بره نطاق WE الرسمي، فمش هيتفتح من هنا.",
                        Toast.LENGTH_SHORT).show();
                AppLog.i("we", "blocked non-official navigation");
                return true;
            }

            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap icon) {
                weAutoSubmittedThisLoad = false;
                // A new load may be an expired-session redirect to login; until an
                // inspection confirms authentication again, never save cookies.
                weAuthenticated = false;
                if (weStatus != null && WePortal.allowedUrl(url))
                    weStatus.setText("جارٍ فتح WE الرسمي…");
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (!WePortal.allowedUrl(url)) return;
                // Never back up cookies here: a login/expired page finishing used to
                // overwrite the good authenticated backup with cleared session cookies.
                // Backup happens only after a quota/authenticated page is confirmed.
                // The portal is a SPA shell (trace: 95 visible chars, login shell):
                // one inspection at 1.2s can run before the form/quota renders, so
                // inspect repeatedly until a definitive state is seen.
                weInspectRetries = 0;
                scheduleWeInspect(1200);
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame() && e.getErrorCode() != -3 && weStatus != null)
                    weStatus.setText("صفحة WE ما فتحتش (شبكة/اتصال). جرّب تاني وانت متصل بالنت.");
            }
        });
        box.addView(weWeb, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        box.setVisibility(View.GONE);
        weRoot = box;
        root.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void scheduleWeInspect(long delayMs) {
        if (weWeb == null) return;
        weWeb.postDelayed(new Runnable() {
            public void run() { inspectWePage(false); }
        }, delayMs);
    }

    private void openWePortal() {
        if (weRoot == null) return;
        weOpen = true;
        weRoot.setVisibility(View.VISIBLE);
        restoreWeCookieBackup();
        refreshRouterBar();
        String url = weWeb.getUrl();
        if (url == null || !WePortal.allowedUrl(url)) {
            weWeb.loadUrl(WePortal.START_URL);
        } else {
            inspectWePage(false);
        }
        refreshShellData();
    }

    private void closeWePortal() {
        weOpen = false;
        if (weRoot != null) weRoot.setVisibility(View.GONE);
        if (weAuthenticated) saveWeCookieBackup();
        CookieManager.getInstance().flush();
        refreshRouterBar();
        refreshShellData();
    }

    /** On app open: quietly renew the WE session/quota at most every six hours, no UI shown. */
    private void maybeSilentWeRefresh() {
        if (weWeb == null || prefs == null || !prefs.weKeepSession()) return;
        if (weStore == null || !weStore.exists()) return;
        long now = System.currentTimeMillis();
        if (now - prefs.weLastRefresh() < 6L * 60L * 60L * 1000L) return;
        // Do not stamp the six-hour window before success: a failed/expired silent
        // refresh used to block every retry for six hours. Last-refresh is stamped
        // only when a quota is actually read; this in-memory guard stops loops.
        if (now - weSilentAttemptAt < 10L * 60L * 1000L) return;
        weSilentAttemptAt = now;
        restoreWeCookieBackup();
        if (weWeb.getUrl() == null) weWeb.loadUrl(WePortal.START_URL);
        else weWeb.reload();
        AppLog.i("we", "silent session refresh started");
    }

    private void saveWeCookieBackup() {
        if (!weAuthenticated) return;
        if (prefs == null || !prefs.weKeepSession() || weCookieStore == null) return;
        try {
            String cookie = CookieManager.getInstance().getCookie(WePortal.START_URL);
            if (cookie != null && cookie.length() > 0 && cookie.length() < 8192)
                weCookieStore.save("cookies", cookie);
            CookieManager.getInstance().flush();
        } catch (Exception ignored) {
            // The WebView's own app-private cookie store still holds the session.
        }
    }

    private void restoreWeCookieBackup() {
        if (prefs == null || !prefs.weKeepSession() || weCookieStore == null) return;
        try {
            String[] saved = weCookieStore.load();
            if (saved == null || saved.length < 2 || saved[1] == null) return;
            CookieManager cookies = CookieManager.getInstance();
            // Never clobber a live/rotated session with the older backup on every
            // open: restoring stale pairs over a valid session invalidated it and
            // forced a fresh login. Backup is only for a cold/empty cookie store.
            String live = cookies.getCookie(WePortal.START_URL);
            java.util.Set<String> liveNames = new java.util.HashSet<String>();
            if (live != null) for (String pair : live.split(";")) {
                String p = pair.trim();
                int eq = p.indexOf('=');
                if (eq > 0) liveNames.add(p.substring(0, eq).trim());
            }
            for (String pair : saved[1].split(";")) {
                String p = pair.trim();
                int eq = p.indexOf('=');
                // Add only names the live store lacks: a tracking/expired cookie
                // must not block restoring the session cookie, and a rotated live
                // value must never be overwritten by the older backup.
                if (eq > 0 && !liveNames.contains(p.substring(0, eq).trim())) {
                    cookies.setCookie(WePortal.START_URL, p + "; Path=/; Secure");
                    cookies.setCookie("https://te.eg/", p + "; Path=/; Secure");
                    cookies.setCookie("https://www.te.eg/", p + "; Path=/; Secure");
                }
            }
            cookies.flush();
        } catch (Exception ignored) { }
    }

    /**
     * Reads only the visible text of the current official page (never input values). A parsed
     * quota becomes a dated official snapshot; a login page triggers one bounded auto-relogin
     * with the saved credentials; CAPTCHA/2FA or a rejected login stops and explains.
     */
    private void inspectWePage(final boolean userPressed) {
        if (weWeb == null || weInspectBusy) return;
        final String url = weWeb.getUrl();
        if (!WePortal.allowedUrl(url)) {
            if (userPressed && weStatus != null)
                weStatus.setText("الصفحة الحالية مش على نطاق WE الرسمي، فمش هقرأ منها حاجة.");
            return;
        }
        long now = System.currentTimeMillis();
        if (!userPressed && url.equals(weLastInspectUrl) && now - weLastInspectAt < 1500) return;
        weLastInspectUrl = url;
        weLastInspectAt = now;
        weInspectBusy = true;
        String script = "(function(){var pw=document.querySelector('input[type=password]');"
                + "var t=(document.body&&document.body.innerText)||'';"
                + "return (pw?'1':'0')+'\\n'+t.slice(0,120000);})()";
        weWeb.evaluateJavascript(script, new ValueCallback<String>() {
            public void onReceiveValue(String value) {
                weInspectBusy = false;
                String decoded = WePortal.decodeJsString(value);
                if (decoded == null) {
                    if (userPressed && weStatus != null)
                        weStatus.setText("ما قدرتش أقرأ الصفحة الظاهرة؛ استنى تحميلها ودوس قراءة الباقة تاني.");
                    return;
                }
                boolean hasPassword = decoded.startsWith("1\n");
                String text = decoded.length() > 2 ? decoded.substring(2) : "";
                handleWeVisibleText(url, text, hasPassword, userPressed);
            }
        });
    }

    private void handleWeVisibleText(String url, String text, boolean hasPassword,
                                     boolean userPressed) {
        long now = System.currentTimeMillis();
        RealData.QuotaSnapshot quota = RealData.parseQuotaText(
                text, now, RealData.Source.WE_OFFICIAL);
        if (quota != null) {
            weAuthenticated = true;
            weInspectRetries = 0;
            boolean saved = snapshots != null && snapshots.addQuota(quota, now);
            prefs.resetWeAutoAttempts();
            prefs.setWeLastRefresh(now);
            saveWeCookieBackup();
            if (weTrace != null) weTrace.save(WePortal.structureTrace(
                    url, text, quota, saved ? "quota_saved" : "quota_save_failed", now));
            discoveryMessage = saved
                    ? "اتقرت باقة WE الرسمية واتحفظت كلقطة مؤرخة."
                    : "اتقرت باقة WE لكن حفظ اللقطة محليًا فشل.";
            boolean keepConnected = weStore != null && weStore.exists()
                    && prefs != null && prefs.weKeepSession();
            if (weStatus != null) weStatus.setText(discoveryMessage
                    + (quota.renewalAtMs == null
                            ? " تاريخ التجديد مش مكتوب في صفحة WE الحالية، فاللوحة هتعرضه "
                                    + "بحسب قاعدتك (تنتهي بنهاية 15، والتجديد 16 الساعة 12:00 ص) وموسوم إنه مش "
                                    + "قراءة رسمية. لو فتحت Usage Details / More Details "
                                    + "وظهر التاريخ صراحة، دوس قراءة الباقة من هناك وهيتقدّم "
                                    + "على القاعدة."
                            : " تاريخ التجديد الرسمي اتقرأ من WE وهيتقدّم على قاعدة 16.")
                    + (keepConnected
                            ? " و«خليك عامل كونكت» مفعّل، فمش هتحتاج تسجل دخول كل شوية."
                            : " عشان ما تسجلش دخول كل شوية، دوس «احفظ WE وخليك كونكت» "
                                    + "فوق واحفظ بياناتك مشفرة على هاتفك وفعّل الخيار؛ "
                                    + "دي خطوة اختيارية ومش هتتعمل من غيرك.")
                    + " تقدر ترجع للوحة وتشوفها في الرئيسية والحساب.");
            AppLog.i("we", "quota read saved=" + saved);
            refreshShellData();
            return;
        }
        boolean captcha = WePortal.looksLikeCaptcha(text);
        boolean rejected = WePortal.looksLikeRejectedLogin(text);
        boolean login = WePortal.looksLikeLogin(text, hasPassword);
        if (login || rejected) weAuthenticated = false;
        if (!login && !captcha && !rejected && WePortal.looksAuthenticated(text)) {
            // Signed-in page without a parseable quota card still proves the session:
            // reset the auto-login counter and back up the live cookies.
            weAuthenticated = true;
            prefs.resetWeAutoAttempts();
            saveWeCookieBackup();
        }
        if (!login && !captcha && !rejected && !hasPassword
                && text.trim().length() < 2000 && weInspectRetries < 4) {
            // SPA shell not rendered yet (trace: 95 chars): wait and look again
            // instead of declaring login/no-quota from an empty shell.
            weInspectRetries++;
            scheduleWeInspect(2000);
            return;
        }
        String reason = captcha ? "captcha_or_2fa_needs_user"
                : rejected ? "login_rejected"
                : login ? "login_page_no_quota" : RealData.quotaFailureReason(text);
        if (weTrace != null) weTrace.save(WePortal.structureTrace(url, text, null, reason, now));
        if (captcha) {
            if (weStatus != null) weStatus.setText(
                    "WE طالب تحقق (CAPTCHA/رمز). كمّله بنفسك هنا، وبعد ما توصل لصفحة الباقة "
                            + "دوس «قراءة الباقة». مش هتجاوز التحقق ده.");
            return;
        }
        if (rejected) {
            if (weStatus != null) weStatus.setText(
                    "WE رفض تسجيل الدخول. لو غيّرت كلمة المرور، حدّثها من «بيانات WE المحفوظة» "
                            + "أو سجّل دخولك بنفسك هنا. مش هكرر المحاولة تلقائيًا.");
            return;
        }
        if (login) {
            if (weAutoSubmittedThisLoad && weInspectRetries < 8) {
                weInspectRetries++;
                if (weStatus != null) weStatus.setText(
                        "بعيد تسجيل الدخول تلقائيًا على WE الرسمي، مستني الصفحة تكمل…");
                scheduleWeInspect(3000);
                return;
            }
            if (tryWeAutoLogin(url)) return;
            if (weStatus != null) weStatus.setText(weStore != null && weStore.exists()
                    ? "الجلسة انتهت وإعادة الدخول التلقائية واقفة مؤقتًا عشان الحساب ما يتقفلش. "
                            + "سجّل دخولك بنفسك هنا أو استنى شوية وافتح WE تاني."
                    : "سجّل دخولك بنفسك هنا. لو عايز البرنامج يفضل عامل كونكت، احفظ بياناتك "
                            + "من «بيانات WE المحفوظة» وهتتحفظ مشفرة على هاتفك فقط.");
            return;
        }
        if (userPressed && weStatus != null)
            weStatus.setText("الصفحة دي مش باين فيها باقة بأسماء واضحة. افتح صفحة الباقة/الاستهلاك "
                    + "في WE ودوس «قراءة الباقة» تاني. اتحفظ سجل بنية منقّح (تسميات بس) "
                    + "تقدر تبعته من «تصدير التشخيص».");
    }

    /** One bounded auto-relogin on the exact official host; never after CAPTCHA/rejection. */
    private boolean tryWeAutoLogin(String url) {
        if (weAutoSubmittedThisLoad) return false;
        if (!WePortal.allowedUrl(url) || !WePortal.allowedUrl(weWeb.getUrl())) return false;
        if (prefs == null || !prefs.weKeepSession()) return false;
        if (weStore == null || !weStore.exists()) return false;
        long now = System.currentTimeMillis();
        if (!WePortal.AutoLoginPolicy.mayAttempt(
                prefs.weAutoAttempts(), prefs.weLastAutoAttempt(), now)) {
            AppLog.i("we", "auto-login paused: " + WePortal.AutoLoginPolicy.blockedReason(
                    prefs.weAutoAttempts(), prefs.weLastAutoAttempt(), now));
            return false;
        }
        String[] creds = weStore.load();
        if (creds == null || creds.length < 2 || creds[0] == null || creds[1] == null
                || creds[0].trim().length() == 0 || creds[1].length() == 0) return false;
        weAutoSubmittedThisLoad = true;
        if (weStatus != null) weStatus.setText("الجلسة انتهت؛ بعيد تسجيل الدخول تلقائيًا على WE الرسمي…");
        // The script contains the credentials: evaluate it, never log it.
        weWeb.evaluateJavascript(WePortal.autofillScript(creds[0], creds[1]),
                new ValueCallback<String>() {
                    public void onReceiveValue(String value) {
                        String result = WePortal.decodeJsString(value);
                        AppLog.i("we", "auto-login fill result=" + result);
                        if ("submitted".equals(result)) {
                            // Only a real submission counts against the bounded
                            // policy; a not-yet-rendered form used to burn an
                            // attempt and then block retry for ten minutes.
                            prefs.recordWeAutoAttempt(System.currentTimeMillis());
                            scheduleWeInspect(2500);
                            scheduleWeInspect(6000);
                            scheduleWeInspect(11000);
                        } else if ("selected-service".equals(result)) {
                            // LandLine option clicked; verify it stuck, then fill/submit.
                            // Bounded: a dropdown that never sticks must not loop.
                            weAutoSubmittedThisLoad = false;
                            if (weInspectRetries < 6) {
                                weInspectRetries++;
                                scheduleWeInspect(1500);
                            } else if (weStatus != null) {
                                weStatus.setText("اختيار LandLine في نوع الخدمة ما ثبتش؛ "
                                        + "اختاره بنفسك هنا المرة دي وبعدين دوس دخول.");
                            }
                        } else {
                            weAutoSubmittedThisLoad = false;
                            if (weInspectRetries < 4) {
                                weInspectRetries++;
                                scheduleWeInspect(2000);
                            } else if (weStatus != null) {
                                weStatus.setText("ما لقيتش نموذج دخول واضح في الصفحة؛ "
                                        + "سجّل دخولك بنفسك هنا المرة دي.");
                            }
                        }
                    }
                });
        return true;
    }

    /** Device-credential guard for viewing/editing saved WE data; daily login stays frictionless. */
    private void guardWeCredentialEdit(final Runnable action) {
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isDeviceSecure()) {
                Intent intent = km.createConfirmDeviceCredentialIntent(
                        "تأكيد الهوية", "عشان تعرض أو تعدّل بيانات WE المحفوظة");
                if (intent != null) {
                    pendingWeGuardAction = action;
                    startActivityForResult(intent, REQ_WE_CREDENTIAL_GUARD);
                    return;
                }
            }
        } catch (Exception ignored) { }
        action.run();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_WE_CREDENTIAL_GUARD) {
            Runnable action = pendingWeGuardAction;
            pendingWeGuardAction = null;
            if (resultCode == RESULT_OK && action != null) action.run();
            else Toast.makeText(this, "اتلغى تأكيد الهوية، فبيانات WE ما اتفتحتش.",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void showWeCredentialDialog() { showWeCredentialDialog(false); }

    private void showWeCredentialDialog(boolean defaultKeepOn) {
        final String[] saved = weStore == null ? null : weStore.load();
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        form.setPadding(dp(20), dp(8), dp(20), dp(8));
        TextView explain = new TextView(this);
        explain.setText("اسم المستخدم وكلمة مرور WE بيتحفظوا مشفرين بمفتاح Android Keystore "
                + "على هاتفك فقط، عشان البرنامج يفضل عامل كونكت وما يطلبش الدخول كل شوية. "
                + "مش بيتبعتوا لأي حتة غير صفحة WE الرسمية my.te.eg، ومش بيظهروا في سجل "
                + "أو تصدير التشخيص، ومفيش نسخ احتياطي سحابي. إعادة تثبيت التطبيق بتمسحهم.");
        explain.setTextSize(14);
        explain.setTextColor(col(R.color.text_dim));
        form.addView(explain);
        final EditText user = new EditText(this);
        user.setHint("اسم مستخدم WE / رقم الخدمة");
        user.setSingleLine(true);
        user.setInputType(InputType.TYPE_CLASS_TEXT);
        noAutofill(user);
        if (saved != null && saved.length > 0 && saved[0] != null) user.setText(saved[0]);
        form.addView(user);
        final EditText pass = new EditText(this);
        pass.setHint(saved != null ? "كلمة المرور (سيبها فاضية للإبقاء على المحفوظة)"
                : "كلمة مرور WE");
        pass.setSingleLine(true);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        noAutofill(pass);
        form.addView(pass);
        final Switch keep = new Switch(this);
        keep.setText("خليك عامل كونكت: حفظ الجلسة وإعادة الدخول تلقائيًا عند انتهائها");
        keep.setChecked(defaultKeepOn || prefs == null || prefs.weKeepSession());
        form.addView(keep);
        new AlertDialog.Builder(this)
                .setTitle("بيانات WE المحفوظة")
                .setView(form)
                .setPositiveButton("حفظ مشفر", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        String u = user.getText().toString().trim();
                        String p = pass.getText().toString();
                        if (p.length() == 0 && saved != null && saved.length > 1) p = saved[1];
                        if (u.length() == 0 || p == null || p.length() == 0) {
                            Toast.makeText(MainActivity.this,
                                    "اكتب اسم المستخدم وكلمة المرور الأول.",
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        try {
                            weStore.save(u, p);
                            prefs.setWeKeepSession(keep.isChecked());
                            prefs.resetWeAutoAttempts();
                            discoveryMessage = "اتحفظت بيانات WE مشفرة على هاتفك فقط.";
                            if (weStatus != null) weStatus.setText(discoveryMessage
                                    + (keep.isChecked()
                                            ? " «خليك عامل كونكت» مفعّل: افتح WE وهيعمل كونكت "
                                                    + "تلقائيًا على النطاق الرسمي."
                                            : " «خليك عامل كونكت» مطفأ باختيارك، فهتسجل دخول "
                                                    + "WE بنفسك لما الجلسة تنتهي."));
                            AppLog.i("we", "credentials saved encrypted");
                        } catch (Exception e) {
                            Toast.makeText(MainActivity.this,
                                    "حفظ بيانات WE فشل؛ ما اتحفظش حاجة.",
                                    Toast.LENGTH_SHORT).show();
                            AppLog.e("we", "credential save failed", e);
                        }
                        refreshShellData();
                    }
                })
                .setNeutralButton("حذف المحفوظ", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        confirmDeleteWeData();
                    }
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void confirmDeleteWeData() {
        new AlertDialog.Builder(this)
                .setTitle("حذف بيانات WE المحفوظة؟")
                .setMessage("هيتمسح اسم المستخدم وكلمة المرور المشفرين وجلسة WE المحفوظة "
                        + "من الهاتف. لقطات الباقة وبيانات دخول الراوتر مش هتتأثر، "
                        + "وهتحتاج تسجل دخول WE بنفسك المرة الجاية.")
                .setPositiveButton("حذف", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        deleteWeData();
                    }
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void deleteWeData() {
        weAuthenticated = false;
        if (weStore != null) weStore.forget();
        if (weCookieStore != null) weCookieStore.forget();
        if (prefs != null) {
            prefs.resetWeAutoAttempts();
            prefs.setWeKeepSession(false);
            prefs.setWeLastRefresh(0L);
        }
        try {
            CookieManager.getInstance().removeAllCookies(new ValueCallback<Boolean>() {
                public void onReceiveValue(Boolean value) {
                    CookieManager.getInstance().flush();
                    // Removing all cookies also drops the loopback proxy cookie; the router
                    // start path re-sets it, and discovery uses its own session jar.
                }
            });
            WebStorage.getInstance().deleteOrigin("https://my.te.eg");
            WebStorage.getInstance().deleteOrigin("https://te.eg");
            WebStorage.getInstance().deleteOrigin("https://www.te.eg");
        } catch (Exception ignored) { }
        if (weWeb != null) {
            weWeb.clearCache(true);
            weWeb.clearHistory();
            weWeb.clearFormData();
            weWeb.loadUrl(WePortal.START_URL);
        }
        discoveryMessage = "اتمسحت بيانات WE المحفوظة والجلسة من الهاتف.";
        if (weStatus != null) weStatus.setText(discoveryMessage);
        AppLog.i("we", "saved WE data deleted");
        refreshShellData();
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onBackPressed() {
        if (diagOverlay != null && diagOverlay.getVisibility() == View.VISIBLE) {
            diagOverlay.setVisibility(View.GONE);
            refreshRouterBar();
            return;
        }
        if (logOverlay != null && logOverlay.getVisibility() == View.VISIBLE) {
            logOverlay.setVisibility(View.GONE);
            refreshRouterBar();
            return;
        }
        if (weOpen) {
            if (weWeb != null && weWeb.canGoBack()) { weWeb.goBack(); return; }
            closeWePortal();
            return;
        }
        if (sheetOpen) { closeSheet(); return; }
        if (routerOpen && web != null && routerState.isShown() && web.canGoBack()) {
            web.goBack();
            return;
        }
        if (routerOpen) { closeRouterPage(); return; }
        if (System.currentTimeMillis() - lastRouterCloseAt < 500) return; // double-back must not exit the app
        if (shell != null && shell.state() == ShellUi.State.LOADING) {
            shell.setState(ShellUi.State.CONTENT);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("routerOpen", routerOpen);
        out.putBoolean("weOpen", weOpen);
        out.putBoolean("sheetOpen", sheetOpen);
        out.putBoolean("diagOpen", diagOverlay != null && diagOverlay.getVisibility() == View.VISIBLE);
        out.putBoolean("logOpen", logOverlay != null && logOverlay.getVisibility() == View.VISIBLE);
        out.putBoolean("tlsFailedOnce", tlsFailedOnce);
        out.putInt("autoTries", autoTries);
        out.putString("autoTriedUrl", autoTriedUrl);
        out.putBoolean("autoCapped", autoCapped);
        if (shell != null) out.putInt("shellPage", shell.currentPage().ordinal());
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        current = this;
        scheduleAutoRefresh();
        refreshShellData();
        refreshRouterBar();
        // Self-discovery at app open and on return when stale: saved-login +
        // allowlisted GET reads in the background, no manual page visits.
        if ((autoRefreshPending || lastAutoAttemptAt == 0
                || System.currentTimeMillis() - lastRouterRefreshAt > 60000L)
                && canAutoRefreshRouter()) discoverRouterData(true);
        // Returning from unknown-sources settings or the installer: refresh the card
        // only. Never launch the installer automatically on return.
        if (updateManager != null) updateManager.noteReturnedFromInstaller();
        if (updateManager != null) updateManager.maybeAutoInstall(this);
        if (updateManager != null && shell != null) shell.setUpdateView(updateManager.view());
        maybeSilentWeRefresh();
    }

    @Override
    protected void onPause() {
        foreground = false;
        if (weAuthenticated) saveWeCookieBackup();
        try { CookieManager.getInstance().flush(); } catch (Exception ignored) { }
        autoRefreshHandler.removeCallbacks(autoRefreshTick);
        if (autoRefreshRunning && discoveryBusy) {
            // Pause cancels the in-flight read (foreground-only), but it is
            // pending work, not a user cancel: resume it immediately on return
            // instead of letting the 55s guard age live data (4.5.7 export:
            // cancelled_between_pages after one page).
            autoRefreshPending = true;
            discoveryCancel.set(true);
            if (proxy != null) proxy.cancelDiscovery();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        foreground = false;
        autoRefreshHandler.removeCallbacks(autoRefreshTick);
        if (updateManager != null) updateManager.clearListener(updateListener);
        checkSkipOutcome(); // the first click of a start that never got in says so in the log
        if (current == this) current = null;
        // Recreation (theme/font) keeps the signed-in proxy session; a real finish stops it.
        if (!isChangingConfigurations()) {
            synchronized (PROXY_LOCK) {
                if (proxy != null) { proxy.stop(); proxy = null; }
                startBusy = false;
            }
        }
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
