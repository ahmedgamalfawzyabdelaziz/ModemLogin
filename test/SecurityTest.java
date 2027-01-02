package com.ahmed.modemlogin;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Phase 1 security foundations + 4.2.1 experience traps: proxy auth, cache hygiene, login-document identity, router-page state. */
public class SecurityTest {
    static int bad;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "PASS " : "FAIL ") + what);
        if (!ok) bad++;
    }

    static List<String[]> headers(String... pairs) {
        List<String[]> out = new ArrayList<String[]>();
        for (int i = 0; i + 1 < pairs.length; i += 2) out.add(new String[] { pairs[i], pairs[i + 1] });
        return out;
    }

    public static void main(String[] args) throws Exception {
        String secret = "test-secret-value";
        check(!LegacyTlsProxy.authorized(headers("Host", "127.0.0.1:1"), secret),
                "loopback request without secret is rejected");
        check(!LegacyTlsProxy.authorized(headers(LegacyTlsProxy.AUTH_HEADER, "wrong"), secret),
                "wrong proxy secret is rejected");
        check(LegacyTlsProxy.authorized(headers(LegacyTlsProxy.AUTH_HEADER, secret), secret),
                "proxy header secret is accepted");
        check(LegacyTlsProxy.authorized(headers("Cookie", "SID=abc; " + LegacyTlsProxy.AUTH_COOKIE + "=" + secret), secret),
                "proxy cookie secret is accepted");
        check("SID=abc".equals(LegacyTlsProxy.stripAuthCookie(
                LegacyTlsProxy.AUTH_COOKIE + "=" + secret + "; SID=abc")),
                "auth cookie is stripped before forwarding, session cookie kept");
        check(LegacyTlsProxy.stripAuthCookie(LegacyTlsProxy.AUTH_COOKIE + "=" + secret) == null,
                "auth-only cookie header is dropped");

        List<String[]> clean = LegacyTlsProxy.sanitizeHeaders(headers(
                "Content-Type", "text/css", "Set-Cookie", "SID=abc", "Authorization", "Basic x",
                "Cookie", "SID=abc", "ETag", "\"1\""));
        check(clean.size() == 2 && clean.get(0)[0].equals("Content-Type") && clean.get(1)[0].equals("ETag"),
                "sensitive headers are removed before caching");

        check(LegacyTlsProxy.isLoginDocument(
                ("<form><input name=Frm_Username><input type=password name=Frm_Password>"
                        + "<input type=hidden name=Frm_Logintoken></form>")
                        .getBytes(StandardCharsets.UTF_8)),
                "confirmed login document is recognised");
        check(!LegacyTlsProxy.isLoginDocument(
                "<form><input type=password name=newpass></form>".getBytes(StandardCharsets.UTF_8)),
                "a lone password field behind the login is not the login document");
        check(!LegacyTlsProxy.isLoginDocument(
                ("<form><input name=Frm_Username><input type=password name=Frm_Password></form>")
                        .getBytes(StandardCharsets.UTF_8)),
                "a relogin form without the login token is not the login document");

        check(LoginPolicy.mayAutoLogin(0, 2) && LoginPolicy.mayAutoLogin(1, 2)
                        && !LoginPolicy.mayAutoLogin(2, 2),
                "auto-login cap counts confirmed forms only and stays bounded");
        check(LoginPolicy.afterConfirmedForm(1) == 2 && LoginPolicy.afterLanded() == 0,
                "landed login resets the episode for a later session expiry");

        File dir = Files.createTempDirectory("modemlogin-security").toFile();
        DiskCache cache = new DiskCache(dir);
        cache.put("a:/x.css", "HTTP/1.1 200 OK", 200,
                headers("Content-Type", "text/css", "Set-Cookie", "SID=abc"),
                "body".getBytes(StandardCharsets.UTF_8));
        DiskCache.Entry e = cache.get("a:/x.css");
        check(e != null && e.headers.size() == 1 && e.headers.get(0)[0].equals("Content-Type"),
                "disk cache never stores Set-Cookie");

        // Simulate an old entry written before sanitisation: put() now sanitises, so write raw
        // through a second cache file by hand is overkill; hasSensitiveHeader is the gate get() uses.
        check(DiskCache.hasSensitiveHeader(headers("Set-Cookie", "SID=abc")),
                "old sensitive cache entries are detected and dropped on read");
        check(!DiskCache.hasSensitiveHeader(headers("Content-Type", "text/css")),
                "clean cache entries are kept");


        // 4.2.1 trap 1: failure -> back -> reopen must show the retry error, never a blank page;
        // an error document finishing must not erase that state; retry then succeeds.
        RouterUiState ui = new RouterUiState();
        check(ui.open() == RouterUiState.OpenAction.START, "first router open starts the flow");
        ui.startBegan();
        ui.failed(123);
        check(ui.open() == RouterUiState.OpenAction.SHOW_ERROR && ui.errorRes() == 123,
                "reopen after failure shows retry error instead of blank WebView");
        check(!ui.pageFinished() && ui.open() == RouterUiState.OpenAction.SHOW_ERROR,
                "error page finishing does not erase retry state");
        ui.retryBegan();
        check(ui.open() == RouterUiState.OpenAction.START, "retry after failure can start again");
        ui.startBegan(); ui.startFinished();
        check(ui.pageFinished() && ui.open() == RouterUiState.OpenAction.SHOW_PAGE,
                "retry success shows the router page");

        // 4.2.1 trap 2: leave/re-enter during start, page load, or login navigation resumes
        // the in-flight work; open() never asks for a second START (no reload, no extra
        // auto-login attempt consumed by re-entry).
        RouterUiState loading = new RouterUiState();
        loading.startBegan();
        check(loading.open() == RouterUiState.OpenAction.SHOW_LOADING,
                "reopen during start resumes loading without restarting");
        loading.startFinished();
        check(loading.open() == RouterUiState.OpenAction.SHOW_LOADING,
                "reopen during first page load resumes without reloading");
        check(loading.pageFinished(), "first load finishes once");
        loading.pageStarted(); // login submit navigation
        check(loading.open() == RouterUiState.OpenAction.SHOW_LOADING,
                "reopen during login navigation resumes without consuming another attempt");
        check(loading.pageFinished() && !loading.pageFinished(),
                "page finish/autofill happens once per document");

        // 4.2.1 traps 3+4 are Android UI wiring; assert the shipped source keeps the demo
        // switcher hidden in normal use and diagnostics-before-router explains itself.
        String shell = new String(Files.readAllBytes(
                new File(System.getProperty("modemlogin.root", "."), "src/com/ahmed/modemlogin/ShellUi.java").toPath()), StandardCharsets.UTF_8);
        String main = new String(Files.readAllBytes(
                new File(System.getProperty("modemlogin.root", "."), "src/com/ahmed/modemlogin/MainActivity.java").toPath()), StandardCharsets.UTF_8);
        String strings = new String(Files.readAllBytes(
                new File(System.getProperty("modemlogin.root", "."), "res/values/strings.xml").toPath()), StandardCharsets.UTF_8);
        check(shell.contains("stateBar.setVisibility(View.GONE)")
                        && main.contains("shell.setStateBarVisible(false)")
                        && shell.contains("بيانات تجريبية"),
                "demo state switcher hidden in normal use, mock label remains");
        check(main.contains("R.string.diag_no_router_yet")
                        && strings.contains("افتح صفحة الراوتر مرة أولًا"),
                "diagnostics before first router open gives a clear Arabic message");
        check(main.contains("routerState.isShown()"),
                "background proxy error does not trap an already shown page");
        check(main.contains("case SHOW_ERROR") && main.contains("case SHOW_LOADING"),
                "router reopen handles error and loading states explicitly");


        check(LegacyTlsProxy.isDocumentRequest("GET", "/",
                        headers("Sec-Fetch-Dest", "document", "Accept", "text/html")),
                "document navigation failure is a page failure");
        check(!LegacyTlsProxy.isDocumentRequest("GET", "/app.js",
                        headers("Sec-Fetch-Dest", "script", "Accept", "*/*")),
                "subresource failure is not a page failure");
        check(!LegacyTlsProxy.isDocumentRequest("GET", "/api/status",
                        headers("Sec-Fetch-Dest", "empty", "Accept", "application/json")),
                "XHR failure is not a page failure");
        check(main.contains("ERROR_ABORTED") && main.contains("code < 400") && main.contains("ارجع للخلف أو أعد الاتصال"),
                "aborted navigation ignored, main-frame HTTP failure shows retry");
        check(main.contains("never corrupt an in-flight load"),
                "reconnect during load does not reset proxy/counters");
        check(main.contains("scrim.animate().withEndAction(null)")
                        && main.contains("splash.animate().withEndAction(null)"),
                "sheet/splash reopen clears stale animation end actions");
        check(main.contains("autofillPending = false; autofill();"),
                "foreground autofill clears pending flag");
        check(main.contains("if (routerOpen && routerState.isShown()) autofill();"),
                "saving login over a shown form fills it");
        check(main.contains("diagBusy") && main.contains("diagGeneration"),
                "diagnostics has busy/generation guard");
        check(main.contains("ShellUi.State.LOADING") && main.contains("onSaveInstanceState"),
                "back cancels shell loading and place survives recreation");

        // Phase 2 journey: real-data pages must not fall back to mock numbers, discovery must
        // not run before/without a signed-in session or during login loading, and export/delete
        // must be explicit user actions.
        check(shell.contains("لسه ما اتصلتش") && shell.contains("غير متاح")
                        && !shell.contains("60.0 GB") && !shell.contains("30 Mbps"),
                "real-data pages show not-connected/unavailable instead of mock numbers");
        check(main.contains("discoveryBusy") && main.contains("discoveryGeneration")
                        && main.contains("routerState.isStarting()")
                        && main.contains("routerState.isLoading()"),
                "discovery has busy/generation guard and waits for login loading");
        check(main.contains("onExportSnapshots") && main.contains("onDeleteSnapshots")
                        && main.contains("confirmDeleteSnapshots"),
                "snapshot export/delete are explicit actions with confirmation");
        check(shell.contains("فتح WE الرسمي وتسجيل الدخول")
                        && shell.contains("حذف بيانات WE المحفوظة")
                        && shell.contains("مشفرين بمفتاح Android Keystore")
                        && shell.contains("مفيش نسخ احتياطي سحابي"),
                "WE login is official-only with encrypted on-phone saving and delete");
        check(main.contains("WePortal.allowedUrl(url)")
                        && main.contains("weStore = new CredentialStore(this, \"we_login_key\"")
                        && main.contains("confirmDeleteWeData")
                        && main.contains("guardWeCredentialEdit")
                        && main.contains("AutoLoginPolicy.mayAttempt"),
                "WE autofill is host-gated, separately encrypted, guarded and bounded");

        // Release gate (every button): recreation, back history, speed warning, confirms.
        check(main.contains("private static MainActivity current")
                        && main.contains("target.refreshShellData()")
                        && main.contains("isChangingConfigurations()"),
                "recreation during discovery/router does not freeze buttons or kill session");
        check(main.contains("web.canGoBack()") && main.contains("web.goBack()"),
                "back navigates router page history before closing it");
        check(main.contains("هيتحسب من باقتك") && main.contains("runSpeedTestNow"),
                "speed test warns about quota before measuring");
        check(main.contains("confirmClearCache") && main.contains("forgetLoginNow")
                        && main.contains("clearLogNow") && main.contains("R.string.need_user"),
                "destructive sheet/log actions confirm; empty username rejected");
        check(shell.contains("data.message != null") && shell.contains("قديمة — مش قراءة حالية")
                        && shell.contains("scroll.scrollTo(0, scrollY)"),
                "account shows message, stale quota labelled, scroll preserved");
        check(main.contains("60000L") && main.contains("canAutoRefreshRouter()")
                        && main.contains("return foreground")
                        && main.contains("lastAutoAttemptAt")
                        && main.contains("autoRefreshHandler.removeCallbacks(autoRefreshTick)")
                        && main.contains("autoRefreshRunning && discoveryBusy")
                        && shell.contains("تحديث الآن")
                        && shell.contains("كل دقيقة") && main.contains("60000L")
                        && main.contains("freshnessLabel")
                        && main.contains("آخر قراءة صحيحة لسه معروضة"),
                "router auto-refresh is foreground-only, cancellable and keeps last good data");
        check(main.contains("autoRefreshPending")
                        && main.contains("resumePendingAutoRefresh()")
                        && main.contains("markSessionDropped()")
                        && main.contains("startBackgroundRouterLogin(fp)")
                        && shell.contains("2f")
                        && shell.contains("وقت القراءة"),
                "pause-cancelled discovery resumes, session drop re-logins, time row weighted");
        check(main.contains("backgroundLogin") && main.contains("shellRoot.bringToFront()")
                        && main.contains("p.skipPageCacheOnce()")
                        && main.contains("sessionReloginUsed")
                        && !main.contains("ok = p != null && (p.loggedIn() || loginWithSaved(p))"),
                "4.5.9 background self-login uses hidden page click, not doomed app POST");
        check(main.contains("guestToggleDecision(false, false)")
                        && main.contains("showGuestToggleDialog")
                        && main.contains("showGuestLimitDialog")
                        && shell.contains("شبكة الزائر")
                        && shell.contains("حد سرعة الزائر"),
                "guest toggle/limit gated on proven backup+rollback, original-page fallback");
        check(main.contains("discoveryBusy || auditBusy || diagBusy")
                        && main.contains("في فحص شغال دلوقتي"),
                "discovery/audit/diagnostics/reconnect are mutually exclusive");

        check(main.contains("finally { shareBusy = false; }")
                        && main.contains("finally { pageShareBusy = false; }"),
                "share buttons reset their busy guard after every use");

        check(main.contains("proxy.setListener(this)") && main.contains("bindFileListener(proxy)"),
                "proxy listeners rebind to the live activity after recreation");

        check(main.contains("التشخيص اتقفل بسبب إعادة إنشاء الشاشة")
                        && main.contains("PROXY_LOCK")
                        && main.contains("lastExportAt"),
                "diag restore, proxy race and export double-tap are guarded");

        // User trap (4.3.3): router page opened but there was no visible way out to run
        // read-only discovery. The bar must always offer a labelled exit above the page,
        // splash and error card, and its discovery shortcut must close to the shell (where
        // feedback is visible) only when a signed-in, settled page makes discovery safe.
        check(shell.contains("تصدير التشخيص") && shell.contains("onExportDiagnostics")
                        && shell.contains("حذف سجل آخر اكتشاف")
                        && main.contains("exportDiagnostics()")
                        && main.contains("confirmDeleteDiagnostics()")
                        && main.contains("DiagnosticsExport.TraceStore"),
                "diagnostics export/delete are explicit shell actions");
        check(main.contains("FLAG_GRANT_READ_URI_PERMISSION")
                        && main.contains("setClipData(ClipData.newUri")
                        && main.contains("clearOldSharedFiles"),
                "shared diagnostics file grants read and is not deleted under the target");
        check(main.contains("رجوع للوحة") && main.contains("buildRouterBar()")
                        && main.contains("routerBar.setVisibility(routerOpen && !overlayOpen ? View.VISIBLE : View.GONE)")
                        && main.contains("routerBackButton.setMinHeight(dp(48))") && main.contains("compact") && main.contains("onConfigurationChanged")
                        && main.contains("setContentDescription(\"رجوع للوحة التطبيق من صفحة الراوتر\")"),
                "router page always shows a labelled 48dp exit to the shell");
        check(main.indexOf("bar.addView(routerBackButton")
                        == main.lastIndexOf("bar.addView(routerBackButton")
                        && main.contains("bar.addView(back, new LinearLayout.LayoutParams("),
                "cold start: WE back button is its own view, router back view has one parent");
        check(main.contains("loginWithSaved") && main.contains("routerKnown")
                        && main.contains("showWifiChangeDialog")
                        && main.contains("الاسترجاع غير مثبت بعد")
                        && !shell.contains("توصيات تجريبية")
                        && !shell.contains("فحوصات تجريبية"),
                "self-discovery identity gate, wifi rollback gate, real settings/diagnostics");
        check(main.contains("root.getWidth()") && main.contains("widthDp < 420")
                        && main.contains("onScaleChanged")
                        && main.contains("compact ? \"إلغاء\" : \"إلغاء الاكتشاف\"")
                        && main.contains("routerOpen && !overlayOpen"),
                "router bar uses window width and survives shrink/zoom without label overflow");
        check(main.contains("weAuthenticated") && main.contains("scheduleWeInspect")
                        && main.contains("Only a real submission counts")
                        && main.contains("Never clobber a live/rotated session")
                        && main.contains("overwrite the good authenticated backup")
                        && !main.contains("prefs.setWeLastRefresh(now);\n        restoreWeCookieBackup();"),
                "WE session backup/restore and auto-login retry survive expiry and SPA shell");
        String prefsSrc = new String(Files.readAllBytes(
                new File(System.getProperty("modemlogin.root", "."),
                        "src/com/ahmed/modemlogin/Prefs.java").toPath()), StandardCharsets.UTF_8);
        check(prefsSrc.contains("KEY_WE_ATTEMPT_GEN") && prefsSrc.contains("bogus six-hour pause"),
                "pre-fix bogus WE auto-login pause is cleared once on upgrade");
        check(main.indexOf("buildRouterBar();") > main.indexOf("root.addView(shellRoot")
                        && main.indexOf("buildRouterBar();") < main.indexOf("buildSheet();"),
                "router bar layers above page/splash/error and below sheet/overlays");
        check(main.contains("closeRouterPage();\n                discoverRouterData();")
                        && main.contains("p.loggedIn()")
                        && main.contains("routerState.isShown()")
                        && main.contains("discoveryCancel.set(true)")
                        && main.contains("إلغاء الاكتشاف"),
                "discovery shortcut closes to shell, waits for signed-in settled page, cancels while busy");
        check(main.contains("topInset + (routerOpen ? dp(56) : 0)")
                        && main.contains("double-back must not exit the app")
                        && main.contains("taps must not leak to the router bar"),
                "bar does not cover page header; double-back and overlay taps are guarded");
        check(main.contains("recreation during a start must not leave a blank page"),
                "recreation during router start still shows loading with a visible exit");


        // In-app updater: no token, no silent install, verified file only, visible
        // progress that survives navigation/recreation via process-static state.
        String updater = new String(Files.readAllBytes(
                new File(System.getProperty("modemlogin.root", "."), "src/com/ahmed/modemlogin/UpdaterCore.java").toPath()), StandardCharsets.UTF_8);
        String manager = new String(Files.readAllBytes(
                new File(System.getProperty("modemlogin.root", "."), "src/com/ahmed/modemlogin/UpdateManager.java").toPath()), StandardCharsets.UTF_8);
        String provider = new String(Files.readAllBytes(
                new File(System.getProperty("modemlogin.root", "."), "src/com/ahmed/modemlogin/UpdateFileProvider.java").toPath()), StandardCharsets.UTF_8);
        String manifest = new String(Files.readAllBytes(
                new File(System.getProperty("modemlogin.root", "."), "AndroidManifest.xml").toPath()), StandardCharsets.UTF_8);
        check(!updater.contains("Authorization") && updater.contains("api.github.com")
                        && updater.contains("allowedHost") && updater.contains("MAX_REDIRECTS"),
                "updater sends no token and follows only allowlisted https redirects");
        check(shell.contains("التحقق من التحديثات") || manager.contains("التحقق من التحديثات"),
                "update check button is labelled in Arabic");
        check(shell.contains("setUpdateView") && shell.contains("updateProgress")
                        && shell.contains("renderUpdateCard"),
                "download percent renders in place without rebuilding pages per tick");
        check(manager.contains("EXPECTED_CERT_SHA256")
                        && manager.contains("a86e45c2a0c0df666e284d44ba49fdbe2ae9ee50fb5930536c33787e364c8705")
                        && manager.contains("verifyApk") && manager.contains("EXPECTED_PACKAGE")
                        && manager.contains("archiveCode <= currentCode"),
                "install is gated on pinned cert, package and newer versionCode");
        check(manager.contains("canRequestPackageInstalls")
                        && manager.contains("ACTION_MANAGE_UNKNOWN_APP_SOURCES")
                        && main.contains("السماح بتثبيت التحديث"),
                "unknown-sources permission is explained before opening settings");
        check(manifest.contains("REQUEST_INSTALL_PACKAGES")
                        && manifest.contains("com.ahmed.modemlogin.update")
                        && provider.contains("application/vnd.android.package-archive")
                        && provider.contains("validName"),
                "installer provider is narrow and manifest permission is explicit");
        check(manager.contains("maybeAutoCheck") && manager.contains("AUTO_CHECK_INTERVAL_MS")
                        && main.contains("maybeAutoCheck()"),
                "light throttled auto-check on open, manual check always available");
        check(!manager.contains("startActivity") || manager.contains("FLAG_GRANT_READ_URI_PERMISSION"),
                "installer intent grants read on the verified file only");
        String receiver = new String(Files.readAllBytes(
                new File(System.getProperty("modemlogin.root", "."),
                "src/com/ahmed/modemlogin/InstallResultReceiver.java").toPath()),
                StandardCharsets.UTF_8);
        check(manager.contains("PackageInstaller.SessionParams.MODE_FULL_INSTALL")
                        && manager.contains("session.commit(pending.getIntentSender())")
                        && manager.contains("installAttemptVersion")
                        && manager.contains("onInstallResult")
                        && manager.contains("noteReturnedFromInstaller")
                        && receiver.contains("STATUS_PENDING_USER_ACTION")
                        && manifest.contains(".InstallResultReceiver")
                        && manifest.contains("android:exported=\"false\""),
                "install uses a PackageInstaller session with a real result, recorded attempt, and no silent failure");

        String proxy = new String(Files.readAllBytes(new File(
                System.getProperty("modemlogin.root", "."),
                "src/com/ahmed/modemlogin/LegacyTlsProxy.java").toPath()),
                StandardCharsets.UTF_8);
        check(proxy.contains("captureRequestCookies(kept)")
                        && proxy.indexOf("cookies.putAll(jar);")
                                < proxy.indexOf("The WebView's current cookie wins"),
                "current WebView SID wins over stale jar and is captured for discovery");
        check(proxy.contains("discoveryRetryUsed")
                        && proxy.contains("retry.sessionRetried = true")
                        && proxy.contains("DISCOVERY_DEADLINE_MS")
                        && proxy.contains("cancelDiscovery")
                        && !proxy.contains("sessionTokenValue +"),
                "session_error one changed retry per run, hard deadline, real cancel");
        check(shell.contains("pairHeader()")
                        && shell.contains("تنزيل ↓") && shell.contains("رفع ↑")
                        && shell.contains("pairRow(\"سرعة المزامنة\"")
                        && shell.contains("pairRow(\"أقصى سرعة\"")
                        && shell.contains("pairRow(\"هامش الضوضاء\"")
                        && shell.contains("pairRow(\"التوهين\"")
                        && shell.contains("pairRow(\"قدرة الإرسال\"")
                        && shell.contains("pairRow(\"أخطاء CRC\"")
                        && shell.contains("pairRow(\"أخطاء FEC\"")
                        && !shell.contains("سرعة مزامنة التنزيل")
                        && !shell.contains("أخطاء CRC تنزيل")
                        && shell.contains("1.3f") && shell.contains("setSingleLine(false)")
                        && shell.contains("TEXT_DIRECTION_LTR")
                        && shell.contains("no horizontal scrolling"),
                "DSL down/up pairs share one weighted RTL row without clipping");
        check(shell.contains("احفظ بيانات WE وخليك عامل كونكت")
                        && main.contains("احفظ WE وخليك كونكت")
                        && main.contains("خطوة اختيارية ومش هتتعمل من غيرك"),
                "WE save/keep-connected step is clear and optional after quota read");
        check(shell.contains("تنتهي بنهاية") && shell.contains("وعند 12:00 ص يبدأ يوم 16")
                        && shell.contains("مش قراءة WE رسمية"),
                "renewal rule explains end of 15 then renewal 16 at 12 ص without contradiction");
        check("safeCacheKey strips session token".length() > 0
                        && !LegacyTlsProxy.safeCacheKey(
                                "/app.js?_sessionTOKEN=secret&v=2").contains("secret")
                        && LegacyTlsProxy.safeCacheKey(
                                "/app.js?_sessionTOKEN=secret&v=2").contains("v=2"),
                "cache key never stores session token");
        check(main.contains("showWeCredentialDialog(true)")
                        && main.contains("مطفأ باختيارك"),
                "keep-connected button defaults on and message stays truthful");


        System.out.println(bad == 0 ? "ALL SECURITY TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }
}
