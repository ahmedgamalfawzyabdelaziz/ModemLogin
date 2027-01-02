package com.ahmed.modemlogin;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.UnknownHostException;
import java.util.Locale;

import javax.net.ssl.SSLException;

/**
 * In-app updater state machine. Process-static on purpose: recreation (theme/font) and
 * page navigation must not lose a check or a download, and the shell is only a mirror of
 * this state. Nothing here installs silently: downloading needs an explicit tap; after
 * download + SHA-256/signature verification the system installer opens automatically
 * (user request, 4.5.7) and Android's own confirmation is always required.
 */
final class UpdateManager {

    enum State { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, PAUSED, VERIFYING, READY, ERROR }

    interface Listener {
        void onUpdateStateChanged(View view);
    }

    /** Immutable snapshot the shell renders. Percent -1 = indeterminate, -2 = hidden. */
    static final class View {
        final String currentVersion;
        final State state;
        final String status;
        final String detail;
        final int percent;
        final long downloaded;
        final long total;
        final long speed;
        final String primaryLabel;   // null hides the button
        final boolean primaryEnabled;
        final String secondaryLabel;

        View(String currentVersion, State state, String status, String detail, int percent,
             long downloaded, long total, long speed, String primaryLabel,
             boolean primaryEnabled, String secondaryLabel) {
            this.currentVersion = currentVersion;
            this.state = state;
            this.status = status;
            this.detail = detail;
            this.percent = percent;
            this.downloaded = downloaded;
            this.total = total;
            this.speed = speed;
            this.primaryLabel = primaryLabel;
            this.primaryEnabled = primaryEnabled;
            this.secondaryLabel = secondaryLabel;
        }
    }

    private static final String PREFS = "modemlogin-update";
    private static final long AUTO_CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000;
    private static final long MANUAL_DEBOUNCE_MS = 10L * 1000;
    static final String EXPECTED_CERT_SHA256 =
            "a86e45c2a0c0df666e284d44ba49fdbe2ae9ee50fb5930536c33787e364c8705";
    static final String EXPECTED_PACKAGE = "com.ahmed.modemlogin";

    private static final Object LOCK = new Object();
    private static UpdateManager instance;

    private final Context appContext;
    private final SharedPreferences prefs;
    private final File updateDir;
    private final String currentVersion;
    private final long currentCode;

    private Listener listener;
    private State state = State.IDLE;
    private String status = "لسه ما اتفحصش عن تحديثات.";
    private String detail = "الفحص بيقرأ إصدارات GitHub العامة بس، من غير توكن ومن غير تنزيل تلقائي.";
    private UpdaterCore.Release release;
    private String expectedSha;
    private long downloaded;
    private long total = -1;
    private long speed;
    private boolean cancelRequested;
    private boolean installing;
    private boolean autoInstallPending; // verified, waiting only for install permission
    private int generation;
    private long lastManualCheckAt;
    private final HttpURLConnection[] active = new HttpURLConnection[1];

    private UpdateManager(Context context) {
        appContext = context.getApplicationContext();
        prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        updateDir = new File(appContext.getFilesDir(), UpdateFileProvider.DIR);
        currentVersion = installedVersionName();
        currentCode = installedVersionCode();
        restore();
    }

    static UpdateManager get(Context context) {
        synchronized (LOCK) {
            if (instance == null) instance = new UpdateManager(context);
            return instance;
        }
    }

    void setListener(Listener newListener) {
        synchronized (LOCK) { listener = newListener; }
        notifyListener();
    }

    void clearListener(Listener old) {
        synchronized (LOCK) {
            if (listener == old) listener = null;
        }
    }

    View view() {
        synchronized (LOCK) {
            return viewLocked();
        }
    }

    private View viewLocked() {
        int percent = -2;
        if (state == State.DOWNLOADING || state == State.PAUSED || state == State.VERIFYING) {
            percent = total > 0 ? (int) Math.min(100, downloaded * 100L / total) : -1;
        } else if (state == State.READY) {
            percent = 100;
        }
        String primary = null;
        boolean primaryEnabled = true;
        String secondary = null;
        switch (state) {
            case IDLE:
            case UP_TO_DATE:
            case ERROR:
                primary = "التحقق من التحديثات";
                break;
            case CHECKING:
                primary = "جارٍ الفحص…";
                primaryEnabled = false;
                break;
            case AVAILABLE:
                primary = "تنزيل التحديث " + release.version;
                secondary = "التحقق من جديد";
                break;
            case DOWNLOADING:
                primary = "جارٍ التنزيل…";
                primaryEnabled = false;
                secondary = "إلغاء التنزيل";
                break;
            case PAUSED:
                primary = "استئناف التنزيل";
                secondary = "التحقق من جديد";
                break;
            case VERIFYING:
                primary = "جارٍ التحقق…";
                primaryEnabled = false;
                break;
            case READY:
                primary = installing ? "جارٍ التثبيت…" : "تثبيت التحديث " + release.version;
                primaryEnabled = !installing;
                secondary = "التحقق من جديد";
                break;
        }
        return new View(currentVersion, state, status, detail, percent, downloaded, total,
                speed, primary, primaryEnabled, secondary);
    }

    private void notifyListener() {
        Listener target;
        View snapshot;
        synchronized (LOCK) {
            target = listener;
            snapshot = viewLocked();
        }
        if (target != null) target.onUpdateStateChanged(snapshot);
    }

    private void setState(State newState, String newStatus, String newDetail) {
        synchronized (LOCK) {
            state = newState;
            status = newStatus;
            detail = newDetail;
        }
        notifyListener();
    }

    // ------------------------------------------------------------ restore

    private void restore() {
        release = releaseFromPrefs();
        expectedSha = prefs.getString("expectedSha", null);
        if (expectedSha == null && release != null) expectedSha = release.apkDigest;
        if (release == null) return;
        if (UpdaterCore.compareVersions(release.version, currentVersion) <= 0) {
            // Already installed (or superseded): clean the leftovers, say nothing alarming.
            deleteQuietly(apkFile(release));
            deleteQuietly(partFile(release));
            clearReleasePrefs();
            release = null;
            expectedSha = null;
            status = "أنت على أحدث إصدار معروف (" + currentVersion + ").";
            state = State.UP_TO_DATE;
            return;
        }
        File apk = apkFile(release);
        File part = partFile(release);
        total = release.apkSize;
        if (apk.exists() && apk.length() > 0
                && (release.apkSize < 0 || apk.length() == release.apkSize)) {
            downloaded = apk.length();
            state = State.READY;
            status = "التحديث " + release.version + " جاهز للتثبيت.";
            detail = "اتنزّل واتحقق منه قبل كده، وهيتعاد التحقق لحظة التثبيت.";
        } else if (part.exists() && part.length() > 0) {
            downloaded = part.length();
            state = State.PAUSED;
            status = "تنزيل التحديث " + release.version + " متوقف.";
            detail = "الجزء المنزّل محفوظ على الهاتف؛ الاستئناف بيكمل من مكانه لو السيرفر وافق.";
        } else {
            state = State.AVAILABLE;
            status = "يوجد تحديث " + release.version + ".";
            detail = sizeDetail(release);
        }
    }

    private String sizeDetail(UpdaterCore.Release r) {
        String size = r.apkSize >= 0 ? "حجم التنزيل " + humanBytes(r.apkSize) + " وهيتحسب من باقتك. " : "";
        return size + "التنزيل مش بيبدأ إلا بضغطتك، والتثبيت بعد تحقق SHA والتوقيع.";
    }

    private File apkFile(UpdaterCore.Release r) {
        return new File(updateDir, r.apkName);
    }

    private File partFile(UpdaterCore.Release r) {
        return new File(updateDir, r.apkName + ".part");
    }

    private UpdaterCore.Release releaseFromPrefs() {
        String version = prefs.getString("version", null);
        String apkName = prefs.getString("apkName", null);
        String apkUrl = prefs.getString("apkUrl", null);
        if (version == null || apkName == null || apkUrl == null) return null;
        if (!UpdateFileProvider.validName(apkName)) return null;
        UpdaterCore.Release r = new UpdaterCore.Release();
        r.version = version;
        r.tag = "v" + version;
        r.apkName = apkName;
        r.apkUrl = apkUrl;
        r.apkSize = prefs.getLong("apkSize", -1);
        r.apkDigest = prefs.getString("apkDigest", null);
        r.shaName = prefs.getString("shaName", null);
        r.shaUrl = prefs.getString("shaUrl", null);
        r.shaSize = prefs.getLong("shaSize", -1);
        return r;
    }

    private void saveReleasePrefs(UpdaterCore.Release r) {
        prefs.edit()
                .putString("version", r.version)
                .putString("apkName", r.apkName)
                .putString("apkUrl", r.apkUrl)
                .putLong("apkSize", r.apkSize)
                .putString("apkDigest", r.apkDigest)
                .putString("shaName", r.shaName)
                .putString("shaUrl", r.shaUrl)
                .putLong("shaSize", r.shaSize)
                .apply();
    }

    private void clearReleasePrefs() {
        prefs.edit().remove("version").remove("apkName").remove("apkUrl")
                .remove("apkSize").remove("apkDigest").remove("shaName")
                .remove("shaUrl").remove("shaSize").remove("expectedSha").apply();
    }

    // ------------------------------------------------------------ check

    void maybeAutoCheck() {
        long last = prefs.getLong("lastCheckAt", 0);
        synchronized (LOCK) {
            if (state == State.CHECKING || state == State.DOWNLOADING
                    || state == State.VERIFYING) return;
            if (System.currentTimeMillis() - last < AUTO_CHECK_INTERVAL_MS) return;
        }
        check(false);
    }

    void checkManually() {
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            if (state == State.CHECKING || state == State.DOWNLOADING
                    || state == State.VERIFYING) return;
            if (now - lastManualCheckAt < MANUAL_DEBOUNCE_MS && lastManualCheckAt > 0) {
                detail = "لسه فاحص من ثواني؛ استنى شوية قبل فحص جديد عشان حد GitHub.";
                notifyListener();
                return;
            }
            lastManualCheckAt = now;
        }
        check(true);
    }

    private void check(final boolean manual) {
        final int gen;
        synchronized (LOCK) {
            if (state == State.CHECKING || state == State.DOWNLOADING
                    || state == State.VERIFYING) return;
            gen = ++generation;
            state = State.CHECKING;
            status = "جارٍ الفحص عن تحديثات…";
            detail = "بيقرأ إصدارات GitHub العامة للمستودع، من غير توكن.";
        }
        notifyListener();
        new Thread(new Runnable() {
            public void run() {
                try {
                    String etag = prefs.getString("etag", null);
                    UpdaterCore.CheckResult result =
                            UpdaterCore.check(currentVersion, etag, UpdaterCore.DEFAULT_FACTORY);
                    prefs.edit().putLong("lastCheckAt", System.currentTimeMillis())
                            .putString("etag", result.etag).apply();
                    synchronized (LOCK) {
                        if (gen != generation) return;
                    }
                    if (result.notModified) {
                        restoreAfterNotModified();
                        return;
                    }
                    if (result.update == null) {
                        String latest = result.latestStable == null
                                ? "مفيش إصدارات مستقرة منشورة لسه."
                                : "أحدث إصدار مستقر هو " + result.latestStable.version + ".";
                        setState(State.UP_TO_DATE,
                                "أنت على أحدث إصدار (" + currentVersion + ").", latest);
                        return;
                    }
                    UpdaterCore.Release found = result.update;
                    if (!found.hasApk()) {
                        setState(State.ERROR,
                                "يوجد إصدار " + found.version + " لكن ملف التحديث ناقص.",
                                "الإصدار المنشور مفيهوش APK ‏no-pagepack صالح، فمش هننزّل حاجة. جرّب الفحص لاحقًا.");
                        return;
                    }
                    adoptRelease(found);
                } catch (UpdaterCore.HttpFailure e) {
                    failCheck(e, manual);
                } catch (UnknownHostException e) {
                    failCheckMessage("تعذر الوصول لـGitHub.",
                            "شكله مفيش إنترنت أو DNS واقف. وصّل بالإنترنت وجرّب الفحص تاني.");
                } catch (SSLException e) {
                    failCheckMessage("الاتصال الآمن بـGitHub ما كملش.",
                            "مفيش حاجة اتنزّلت. جرّب تاني، ولو اتكررت راجع وقت وتاريخ الهاتف.");
                } catch (IOException e) {
                    failCheckMessage("الفحص ما كملش.",
                            "الرد كان ناقص أو الاتصال انقطع. مفيش حاجة اتنزّلت؛ جرّب تاني.");
                } catch (Exception e) {
                    failCheckMessage("الفحص ما كملش.",
                            "حصل خطأ غير متوقع ومفيش حاجة اتنزّلت؛ جرّب تاني.");
                }
            }
        }, "modemlogin-update-check").start();
    }

    private void restoreAfterNotModified() {
        synchronized (LOCK) {
            if (release != null
                    && UpdaterCore.compareVersions(release.version, currentVersion) > 0) {
                // Keep whatever AVAILABLE/PAUSED/READY restore() established.
                if (state == State.CHECKING) {
                    File apk = apkFile(release);
                    File part = partFile(release);
                    if (apk.exists() && apk.length() > 0) state = State.READY;
                    else if (part.exists() && part.length() > 0) state = State.PAUSED;
                    else state = State.AVAILABLE;
                    status = "يوجد تحديث " + release.version + ".";
                    detail = sizeDetail(release);
                }
            } else {
                state = State.UP_TO_DATE;
                status = "أنت على أحدث إصدار (" + currentVersion + ").";
                detail = "GitHub أكد إن مفيش إصدار أحدث من آخر فحص.";
            }
        }
        notifyListener();
    }

    private void adoptRelease(UpdaterCore.Release found) {
        synchronized (LOCK) {
            if (release != null && !release.apkName.equals(found.apkName)) {
                deleteQuietly(apkFile(release));
                deleteQuietly(partFile(release));
                expectedSha = null;
                prefs.edit().remove("expectedSha").apply();
            }
            release = found;
            total = found.apkSize;
            File apk = apkFile(found);
            File part = partFile(found);
            if (apk.exists() && apk.length() > 0
                    && (found.apkSize < 0 || apk.length() == found.apkSize)) {
                downloaded = apk.length();
                state = State.READY;
                status = "التحديث " + found.version + " جاهز للتثبيت.";
                detail = "اتنزّل قبل كده، وهيتعاد التحقق لحظة التثبيت.";
            } else if (part.exists() && part.length() > 0
                    && (found.apkSize < 0 || part.length() < found.apkSize)) {
                downloaded = part.length();
                state = State.PAUSED;
                status = "يوجد تحديث " + found.version + " وتنزيله متوقف.";
                detail = "الجزء المنزّل محفوظ؛ الاستئناف بيكمل من مكانه لو السيرفر وافق.";
            } else {
                downloaded = 0;
                state = State.AVAILABLE;
                status = "يوجد تحديث " + found.version + ".";
                detail = sizeDetail(found);
            }
        }
        saveReleasePrefs(found);
        notifyListener();
    }

    private void failCheck(UpdaterCore.HttpFailure e, boolean manual) {
        if (e.code == 403 || e.code == 429) {
            String wait = e.retryAfterSeconds > 0
                    ? " جرّب بعد حوالي " + Math.max(1, (e.retryAfterSeconds + 59) / 60) + " دقيقة."
                    : " جرّب بعد شوية.";
            failCheckMessage("GitHub وصل لحد الفحوصات المؤقت.",
                    "ده حد عام من GitHub ومش غلطة عندك." + wait);
        } else if (e.code == 404) {
            failCheckMessage("مستودع الإصدارات مش ظاهر.",
                    "GitHub رد إنه مش لاقي الإصدارات؛ جرّب لاحقًا.");
        } else if (e.code >= 500) {
            failCheckMessage("GitHub عنده مشكلة مؤقتة.",
                    "مفيش حاجة اتنزّلت؛ جرّب الفحص لاحقًا.");
        } else {
            failCheckMessage("الفحص اترفض من GitHub.",
                    "مفيش حاجة اتنزّلت؛ جرّب تاني لاحقًا.");
        }
    }

    private void failCheckMessage(String statusText, String detailText) {
        prefs.edit().putLong("lastCheckAt", System.currentTimeMillis()).apply();
        synchronized (LOCK) {
            // A failed re-check must not erase a known update: restore its resting
            // state from the files on disk instead of trapping the user in ERROR.
            if (release != null
                    && UpdaterCore.compareVersions(release.version, currentVersion) > 0) {
                File apk = apkFile(release);
                File part = partFile(release);
                if (apk.exists() && apk.length() > 0) {
                    state = State.READY;
                    status = "التحديث " + release.version + " جاهز للتثبيت.";
                } else if (part.exists() && part.length() > 0) {
                    state = State.PAUSED;
                    downloaded = part.length();
                    status = "تنزيل التحديث " + release.version + " متوقف.";
                } else {
                    state = State.AVAILABLE;
                    status = "يوجد تحديث " + release.version + ".";
                }
                detail = detailText;
                notifyListener();
                return;
            }
            state = State.ERROR;
            status = statusText;
            detail = detailText;
        }
        notifyListener();
    }

    // ------------------------------------------------------------ download

    void primaryAction(Activity activity) {
        State current;
        synchronized (LOCK) { current = state; }
        switch (current) {
            case AVAILABLE:
            case PAUSED:
                download(activity);
                break;
            case READY:
                if ("permission".equals(install(activity))) {
                    setState(State.READY, "لسه محتاج سماح التثبيت.",
                            "اسمح لـModemLogin بتثبيت التطبيقات من إعدادات النظام، وبعدين دوس تثبيت تاني.");
                }
                break;
            case IDLE:
            case UP_TO_DATE:
            case ERROR:
                checkManually();
                break;
            default:
                break; // busy states ignore taps; the state machine is the guard
        }
    }

    void secondaryAction() {
        State current;
        synchronized (LOCK) { current = state; }
        if (current == State.DOWNLOADING) cancelDownload();
        else if (current == State.AVAILABLE || current == State.PAUSED
                || current == State.READY) checkManually();
    }

    private void download(final Activity activity) {
        final UpdaterCore.Release target;
        final int gen;
        synchronized (LOCK) {
            if (state != State.AVAILABLE && state != State.PAUSED) return;
            if (release == null || !release.hasApk()) return;
            target = release;
            gen = ++generation;
            cancelRequested = false;
            state = State.DOWNLOADING;
            status = "جارٍ تنزيل التحديث " + target.version + "…";
            detail = "لو الاتصال قطع، الجزء المنزّل هيتحفظ وتقدر تستأنف.";
            speed = 0;
        }
        notifyListener();
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (!updateDir.exists() && !updateDir.mkdirs()) {
                        throw new IOException("update dir");
                    }
                    String shaFromFile = null;
                    if (target.hasSha()) {
                        shaFromFile = UpdaterCore.fetchSha(target, UpdaterCore.DEFAULT_FACTORY);
                        if (shaFromFile == null) {
                            throw new SecurityException("sha file unreadable");
                        }
                    }
                    if (target.apkDigest != null && shaFromFile != null
                            && !target.apkDigest.equals(shaFromFile)) {
                        throw new SecurityException("sha sources disagree");
                    }
                    String expected = shaFromFile != null ? shaFromFile : target.apkDigest;
                    if (expected == null) {
                        throw new SecurityException("no sha source");
                    }
                    synchronized (LOCK) {
                        if (gen != generation) return;
                        expectedSha = expected;
                    }
                    prefs.edit().putString("expectedSha", expected).apply();

                    long needed = target.apkSize >= 0
                            ? Math.max(0, target.apkSize - partFile(target).length()) : 0;
                    if (needed > 0 && updateDir.getUsableSpace() < needed + 1024 * 1024) {
                        throw new IOException("no space");
                    }

                    UpdaterCore.download(target, partFile(target), new UpdaterCore.Progress() {
                        public void onProgress(long done, long tot, long bytesPerSecond) {
                            synchronized (LOCK) {
                                if (gen != generation) return;
                                downloaded = done;
                                if (tot >= 0) total = tot;
                                speed = bytesPerSecond;
                            }
                            notifyListener();
                        }
                        public boolean isCancelled() {
                            synchronized (LOCK) { return cancelRequested || gen != generation; }
                        }
                    }, UpdaterCore.DEFAULT_FACTORY, active);

                    synchronized (LOCK) {
                        if (gen != generation) return;
                        state = State.VERIFYING;
                        status = "جارٍ التحقق من التحديث " + target.version + "…";
                        detail = "بنطابق SHA-256 وتوقيع التطبيق والحزمة ورقم الإصدار قبل أي تثبيت.";
                        speed = 0;
                    }
                    notifyListener();

                    String problem = verifyApk(partFile(target), target, expected);
                    if (problem != null) {
                        deleteQuietly(partFile(target));
                        deleteQuietly(apkFile(target));
                        synchronized (LOCK) {
                            if (gen != generation) return;
                            downloaded = 0;
                            state = State.ERROR;
                            status = "التحديث اترفض ومش هيتثبت.";
                            detail = problem;
                        }
                        notifyListener();
                        return;
                    }
                    File apk = apkFile(target);
                    deleteQuietly(apk);
                    if (!partFile(target).renameTo(apk)) {
                        throw new IOException("rename failed");
                    }
                    synchronized (LOCK) {
                        if (gen != generation) return;
                        downloaded = apk.length();
                        total = apk.length();
                        state = State.READY;
                        status = "التحديث " + target.version + " جاهز للتثبيت.";
                        detail = "التحقق نجح (SHA-256 والتوقيع). هنفتح مثبّت النظام "
                                + "دلوقتي، وتأكيد التثبيت نفسه من شاشة النظام.";
                    }
                    notifyListener();
                    // Open the system installer automatically after verification.
                    // Android still requires the user's confirmation there; this
                    // is never a silent install. Once only: a cancelled install
                    // is not relaunched (installing guard + no retry loop).
                    if (activity != null && !activity.isFinishing()
                            && !activity.isDestroyed()) {
                        if (canInstall()) {
                            install(activity);
                        } else {
                            synchronized (LOCK) { autoInstallPending = true; }
                            setState(State.READY,
                                    "التحديث " + target.version + " جاهز، ولسه محتاج سماح التثبيت.",
                                    "Android محتاج تسمح لـModemLogin بتثبيت التطبيقات مرة واحدة. "
                                            + "دوس الزر وهنفتح إعدادات النظام، وبعد ما ترجع "
                                            + "هنفتح مثبّت النظام تلقائيًا.");
                        }
                    }
                } catch (SecurityException e) {
                    synchronized (LOCK) {
                        if (gen != generation) return;
                        state = State.ERROR;
                        status = "التحديث اترفض ومش هيتثبت.";
                        detail = "مصدر بصمة SHA-256 ناقص أو متعارض، فمش هننزّل ملف من غير تحقق. جرّب الفحص لاحقًا.";
                    }
                    notifyListener();
                } catch (IOException e) {
                    boolean cancelled;
                    synchronized (LOCK) { cancelled = cancelRequested; }
                    File part = partFile(target);
                    synchronized (LOCK) {
                        if (gen != generation) return;
                        downloaded = part.exists() ? part.length() : 0;
                        speed = 0;
                        if (cancelled) {
                            state = downloaded > 0 ? State.PAUSED : State.AVAILABLE;
                            status = downloaded > 0
                                    ? "التنزيل اتوقف والجزء المنزّل محفوظ."
                                    : "التنزيل اتلغى قبل ما يبدأ فعليًا.";
                            detail = downloaded > 0
                                    ? "تقدر تستأنف من مكانك، أو تتحقق من جديد."
                                    : sizeDetail(target);
                        } else if ("no space".equals(e.getMessage())) {
                            state = downloaded > 0 ? State.PAUSED : State.AVAILABLE;
                            status = "مساحة الهاتف مش كفاية للتنزيل.";
                            detail = "فضّي مساحة وبعدين استأنف أو نزّل من جديد.";
                        } else {
                            state = downloaded > 0 ? State.PAUSED : State.AVAILABLE;
                            status = "التنزيل انقطع.";
                            detail = downloaded > 0
                                    ? "الجزء المنزّل محفوظ؛ الاستئناف بيكمل من مكانه لو السيرفر وافق."
                                    : "مفيش جزء اتحفظ؛ جرّب التنزيل تاني على اتصال ثابت.";
                        }
                    }
                    notifyListener();
                }
            }
        }, "modemlogin-update-download").start();
    }

    private void cancelDownload() {
        synchronized (LOCK) {
            if (state != State.DOWNLOADING) return;
            cancelRequested = true;
            status = "جارٍ إيقاف التنزيل…";
            detail = "الجزء المنزّل هيتحفظ للاستئناف.";
        }
        UpdaterCore.disconnectQuietly(active[0]);
        notifyListener();
    }

    // ------------------------------------------------------------ verify + install

    /** Returns an Arabic refusal reason, or null when the APK may be offered for install. */
    String verifyApk(File apk, UpdaterCore.Release target, String expectedSha) {
        try {
            if (expectedSha == null || !UpdaterCore.isSha256Hex(expectedSha)) {
                return "مفيش بصمة SHA-256 موثوقة للملف، فمش هيتثبت.";
            }
            String actual = UpdaterCore.sha256Hex(apk);
            if (!expectedSha.equals(actual)) {
                return "بصمة SHA-256 للملف المنزّل مش مطابقة للإصدار المنشور، فاتحذف ومش هيتثبت.";
            }
            PackageManager pm = appContext.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo archive = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
            if (archive == null) {
                return "ملف التحديث تالف أو ناقص، فمش هيتثبت.";
            }
            if (!EXPECTED_PACKAGE.equals(archive.packageName)) {
                return "حزمة الملف المنزّل مختلفة عن التطبيق، فمش هيتثبت.";
            }
            long archiveCode = Build.VERSION.SDK_INT >= 28
                    ? archive.getLongVersionCode() : archive.versionCode;
            if (archiveCode <= currentCode) {
                return "رقم إصدار الملف مش أحدث من المثبّت، فمش هيتثبت.";
            }
            String wantName = target.version + "-no-pagepack";
            if (!wantName.equals(archive.versionName)) {
                return "اسم إصدار الملف مش مطابق للإصدار المعلن، فمش هيتثبت.";
            }
            if (archive.applicationInfo != null
                    && archive.applicationInfo.minSdkVersion > Build.VERSION.SDK_INT) {
                return "التحديث محتاج نسخة Android أحدث من اللي على الهاتف.";
            }
            String archiveCert = signerSha256(archive);
            if (archiveCert == null || !EXPECTED_CERT_SHA256.equals(archiveCert)) {
                return "توقيع ملف التحديث مختلف عن توقيع التطبيق، فاترفض لأسباب أمنية ومش هيتثبت.";
            }
            PackageInfo installed = pm.getPackageInfo(EXPECTED_PACKAGE, flags);
            String installedCert = signerSha256(installed);
            if (!EXPECTED_CERT_SHA256.equals(installedCert)) {
                return "توقيع التطبيق المثبّت نفسه مش مطابق للمتوقع، فمش هنثبّت تحديث فوقه.";
            }
            return null;
        } catch (Exception e) {
            return "التحقق من ملف التحديث ما كملش، فمش هيتثبت. جرّب التنزيل من جديد.";
        }
    }

    /** Exactly one current signer, hashed; rotation history alone never counts. */
    private String signerSha256(PackageInfo info) {
        try {
            Signature[] signatures;
            if (Build.VERSION.SDK_INT >= 28) {
                if (info.signingInfo == null) return null;
                if (info.signingInfo.hasMultipleSigners()) return null;
                signatures = info.signingInfo.getApkContentsSigners();
            } else {
                signatures = info.signatures;
            }
            if (signatures == null || signatures.length != 1) return null;
            return UpdaterCore.sha256Hex(signatures[0].toByteArray());
        } catch (Exception e) {
            return null;
        }
    }

    boolean canInstall() {
        return Build.VERSION.SDK_INT < 26
                || appContext.getPackageManager().canRequestPackageInstalls();
    }

    /**
     * Opens the system installer after re-verifying the file at tap time.
     * Returns null on launch, "permission" when unknown-sources approval is needed,
     * or an Arabic refusal that has already been shown in the state.
     */
    String install(Activity activity) {
        final UpdaterCore.Release target;
        final String expected;
        synchronized (LOCK) {
            if (state != State.READY || release == null) return "not-ready";
            target = release;
            expected = expectedSha != null ? expectedSha : release.apkDigest;
        }
        File apk = apkFile(target);
        String problem = verifyApk(apk, target, expected);
        if (problem != null) {
            deleteQuietly(apk);
            setState(State.ERROR, "التحديث اترفض ومش هيتثبت.", problem);
            return "refused";
        }
        if (!canInstall()) return "permission";
        synchronized (LOCK) {
            if (installing) return "busy";
            installing = true;
            autoInstallPending = false;
        }
        notifyListener();
        // Record the attempt before handing the APK to the system, so a return
        // on the old version is a visible failure, never a silent no-op.
        prefs.edit().putString("installAttemptVersion", target.version)
                .putLong("installAttemptAt", System.currentTimeMillis())
                .remove("installFailure").commit();
        // PackageInstaller session: the APK bytes go to the system directly and
        // the result comes back to InstallResultReceiver. The old ACTION_VIEW
        // content-URI path could download fine yet never install on HyperOS
        // with no result at all, which is exactly what the user reported.
        PackageInstaller.Session session = null;
        try {
            PackageInstaller installer =
                    appContext.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(EXPECTED_PACKAGE);
            params.setSize(apk.length());
            if (Build.VERSION.SDK_INT >= 31) {
                params.setRequireUserAction(
                        PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
            }
            // Abandon our own stale sessions so failures cannot leak quota/disk.
            for (PackageInstaller.SessionInfo old : installer.getMySessions()) {
                try { installer.abandonSession(old.getSessionId()); } catch (Exception ignored) { }
            }
            int sessionId = installer.createSession(params);
            prefs.edit().putInt("installSessionId", sessionId).commit();
            session = installer.openSession(sessionId);
            OutputStream out = session.openWrite(target.apkName, 0, apk.length());
            try {
                InputStream in = new FileInputStream(apk);
                try {
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
                } finally {
                    in.close();
                }
                session.fsync(out);
            } finally {
                out.close();
            }
            Intent resultIntent = new Intent(appContext, InstallResultReceiver.class);
            resultIntent.setAction(InstallResultReceiver.ACTION);
            resultIntent.putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId);
            PendingIntent pending = PendingIntent.getBroadcast(appContext, sessionId,
                    resultIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(pending.getIntentSender());
            session = null; // committed; the system owns it now
            setState(State.READY, "جارٍ تثبيت إصدار " + target.version + "…",
                    "أكّد التثبيت في شاشة النظام لو ظهرت. لو لغيت ورجعت، "
                            + "الملف لسه جاهز وتقدر تثبّت تاني من غير إعادة تنزيل.");
            return null;
        } catch (Exception e) {
            if (session != null) {
                try { session.abandon(); } catch (Exception ignored) { }
            }
            // Fallback: the verified file through the narrow provider, with the
            // read grant on the intent and its ClipData.
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW);
                Uri uri = UpdateFileProvider.uriFor(target.apkName);
                intent.setDataAndType(uri, UpdateFileProvider.MIME);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                intent.setClipData(android.content.ClipData.newRawUri("ModemLogin update", uri));
                activity.startActivity(intent);
                synchronized (LOCK) { installing = false; }
                setState(State.READY, "المثبّت اتفتح لإصدار " + target.version + ".",
                        "لو لغيت التثبيت ورجعت، الملف لسه جاهز وتقدر تثبّت تاني.");
                return null;
            } catch (Exception fallbackFailure) {
                synchronized (LOCK) { installing = false; }
                prefs.edit().putString("installFailure",
                        "session+view failed: " + e.getClass().getSimpleName()
                                + "/" + fallbackFailure.getClass().getSimpleName()).apply();
                setState(State.READY, "تعذر فتح مثبّت Android.",
                        "الملف المتحقق منه لسه موجود ومش هيتنزّل تاني؛ "
                                + "جرّب زر التثبيت تاني، ولو اتكررت صدّر التشخيص من الحساب.");
                return "installer-failed";
            }
        }
    }

    /** Real PackageInstaller result, delivered by InstallResultReceiver. */
    void onInstallResult(int sessionId, int status, String message) {
        int expectedSession = prefs.getInt("installSessionId", -1);
        if (sessionId >= 0 && expectedSession >= 0 && sessionId != expectedSession) return;
        synchronized (LOCK) { installing = false; }
        String attempted = prefs.getString("installAttemptVersion", null);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            prefs.edit().remove("installAttemptVersion").remove("installAttemptAt")
                    .remove("installFailure").apply();
            setState(State.UP_TO_DATE, "التثبيت نجح.",
                    "الإصدار الجديد هيشتغل بعد إعادة فتح التطبيق.");
            return;
        }
        String reason = arabicInstallFailure(status, message);
        prefs.edit().putString("installFailure", "status " + status + ": " + reason).apply();
        synchronized (LOCK) {
            if (release == null) return;
        }
        setState(State.READY,
                "التثبيت ما كملش" + (attempted == null ? "." : " لإصدار " + attempted + "."),
                reason + " الملف المتحقق منه لسه موجود ومش هيتنزّل تاني؛ "
                        + "دوس تثبيت تاني، ولو اتكررت صدّر التشخيص من الحساب.");
    }

    private static String arabicInstallFailure(int status, String message) {
        String base;
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                base = "التثبيت اتلغى قبل ما يكمل."; break;
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                base = "النظام أو حماية الهاتف حظرت التثبيت."; break;
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                base = "فيه تعارض مع النسخة المثبّتة."; break;
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                base = "الملف غير متوافق مع الهاتف."; break;
            case PackageInstaller.STATUS_FAILURE_INVALID:
                base = "ملف التحديث غير صالح للتثبيت."; break;
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                base = "مساحة الهاتف مش كفاية للتثبيت."; break;
            default:
                base = "النظام رفض التثبيت (status " + status + ")."; break;
        }
        if (message != null && !message.trim().isEmpty()) {
            String clean = message.trim().replaceAll("/[^\\s]+", "[path]");
            if (clean.length() > 160) clean = clean.substring(0, 160);
            base += " (" + clean + ")";
        }
        return base;
    }

    /**
     * On return to the app: if an install attempt was recorded and we are still
     * running the old version with the verified file ready, say so plainly.
     * Never relaunch the installer automatically.
     */
    void noteReturnedFromInstaller() {
        String attempted = prefs.getString("installAttemptVersion", null);
        if (attempted == null) return;
        long attemptAt = prefs.getLong("installAttemptAt", 0);
        if (System.currentTimeMillis() - attemptAt < 10000L) return; // installer may still be open
        int sessionId = prefs.getInt("installSessionId", -1);
        if (sessionId >= 0) {
            try {
                PackageInstaller.SessionInfo info = appContext.getPackageManager()
                        .getPackageInstaller().getSessionInfo(sessionId);
                if (info != null && info.isActive()) return;
            } catch (Exception ignored) { }
        }
        synchronized (LOCK) { installing = false; }
        synchronized (LOCK) {
            if (state != State.READY || release == null
                    || !attempted.equals(release.version)) return;
        }
        String failure = prefs.getString("installFailure", null);
        setState(State.READY, "لسه على إصدار " + currentVersion + ".",
                (failure == null
                        ? "التثبيت ما كملش أو اتلغى. "
                        : "آخر محاولة تثبيت فشلت: " + failure + " ")
                        + "الملف المتحقق منه جاهز ومش هيتنزّل تاني؛ دوس تثبيت تاني.");
    }

    /**
     * On return from the unknown-sources settings: if a verified update was
     * waiting only for that permission and it is now granted, open the system
     * installer. Never relaunches after a cancelled/failed install.
     */
    void maybeAutoInstall(Activity activity) {
        synchronized (LOCK) {
            if (!autoInstallPending || installing || state != State.READY) return;
            autoInstallPending = false;
        }
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (canInstall()) install(activity);
        else synchronized (LOCK) { autoInstallPending = true; }
    }

    void openInstallPermissionSettings(Activity activity) {
        if (Build.VERSION.SDK_INT < 26) return;
        Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + EXPECTED_PACKAGE));
        try {
            activity.startActivity(intent);
        } catch (Exception e) {
            setState(State.READY, "تعذر فتح إعدادات التثبيت.",
                    "افتح إعدادات الهاتف واسمح لـModemLogin بتثبيت التطبيقات، وبعدين ارجع ودوس تثبيت.");
        }
    }

    // ------------------------------------------------------------ helpers

    private String installedVersionName() {
        try {
            String name = appContext.getPackageManager()
                    .getPackageInfo(EXPECTED_PACKAGE, 0).versionName;
            String numeric = UpdaterCore.versionText(name);
            return numeric == null ? name : numeric;
        } catch (Exception e) {
            return "?";
        }
    }

    private long installedVersionCode() {
        try {
            PackageInfo info = appContext.getPackageManager()
                    .getPackageInfo(EXPECTED_PACKAGE, 0);
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        } catch (Exception e) {
            return -1;
        }
    }

    static String humanBytes(long bytes) {
        if (bytes < 0) return "غير معروف";
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            // Best effort; a leftover partial is revalidated before any resume/install.
            file.delete();
        }
    }
}
