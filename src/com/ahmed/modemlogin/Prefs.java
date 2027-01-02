package com.ahmed.modemlogin;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The two small facts worth remembering between launches: which TLS combination worked last time, so
 * the next start goes straight to it, and whether the login form should be submitted automatically.
 * No credentials and no account data live here; those stay in {@link CredentialStore}.
 */
final class Prefs {
    private static final String FILE = "modemlogin";
    private static final String KEY_SELECTION = "selection";
    private static final String KEY_AUTO_LOGIN = "auto_login";
    private static final String KEY_ANIM = "connect_anim";
    private static final String KEY_STRIP = "status_strip";
    private static final String KEY_REFUSALS = "post_refusals";
    private static final String KEY_WE_KEEP_SESSION = "we_keep_session";
    private static final String KEY_WE_ATTEMPTS = "we_auto_attempts";
    private static final String KEY_WE_LAST_ATTEMPT = "we_auto_last_attempt";
    private static final String KEY_WE_LAST_REFRESH = "we_last_refresh";
    private static final String KEY_WE_ATTEMPT_GEN = "we_attempt_gen";
    private static final String KEY_ROUTER_KNOWN = "router_known";
    private static final String KEY_WE_SERVICE_TYPE = "we_service_type";

    private final SharedPreferences sp;

    Prefs(Context ctx) {
        sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        // 4.5.2: pre-fix builds counted an auto-login attempt before the form was
        // even found/submitted, so a phone can carry a bogus six-hour pause
        // (trace 2027-01-01: login_page_no_quota, 291 chars, saved data present).
        // Clear that counter once; real submissions count from now on.
        // 4.5.8: attempts could be recorded for a submit whose LandLine type
        // was never confirmed, pausing auto-login for hours. Clear once.
        if (sp.getInt(KEY_WE_ATTEMPT_GEN, 0) < 3) {
            sp.edit().putInt(KEY_WE_ATTEMPT_GEN, 3)
                    .putInt(KEY_WE_ATTEMPTS, 0).putLong(KEY_WE_LAST_ATTEMPT, 0L)
                    .putLong(KEY_WE_LAST_REFRESH, 0L).apply();
        }
    }

    /** Bumped when the probe or the connector order changes: an old hint must not hide a new attempt. */
    static final int PROBE_GEN = 3;

    String selection() {
        String s = sp.getString(KEY_SELECTION, null);
        if (s == null || s.length() == 0) return null;
        if (!s.startsWith(PROBE_GEN + "|")) return null;
        return s.substring(String.valueOf(PROBE_GEN).length() + 1);
    }

    void setSelection(String spec) {
        sp.edit().putString(KEY_SELECTION, spec == null ? "" : PROBE_GEN + "|" + spec).apply();
    }

    boolean autoLogin() {
        return sp.getBoolean(KEY_AUTO_LOGIN, true);
    }

    void setAutoLogin(boolean on) {
        sp.edit().putBoolean(KEY_AUTO_LOGIN, on).apply();
    }

    /** The animated connect screen. */
    boolean connectAnim() { return sp.getBoolean(KEY_ANIM, true); }

    void setConnectAnim(boolean on) { sp.edit().putBoolean(KEY_ANIM, on).apply(); }

    /** The pull-down status strip. */
    boolean statusStrip() { return sp.getBoolean(KEY_STRIP, true); }

    void setStatusStrip(boolean on) { sp.edit().putBoolean(KEY_STRIP, on).apply(); }

    /**
     * How many starts in a row the modem has refused the app's own login. Survives restarts on
     * purpose: it is what lets a later start skip a path this modem keeps refusing.
     */
    int postRefusals() { return sp.getInt(KEY_REFUSALS, 0); }

    void setPostRefusals(int n) { sp.edit().putInt(KEY_REFUSALS, n < 0 ? 0 : n).apply(); }

    // WE portal: only counters/timestamps and the keep-session choice live here. Credentials and
    // cookies live encrypted in CredentialStore files, never in preferences.
    boolean weKeepSession() { return sp.getBoolean(KEY_WE_KEEP_SESSION, true); }
    void setWeKeepSession(boolean on) {
        sp.edit().putBoolean(KEY_WE_KEEP_SESSION, on).apply();
    }
    int weAutoAttempts() { return sp.getInt(KEY_WE_ATTEMPTS, 0); }
    long weLastAutoAttempt() { return sp.getLong(KEY_WE_LAST_ATTEMPT, 0L); }
    void recordWeAutoAttempt(long nowMs) {
        sp.edit().putInt(KEY_WE_ATTEMPTS, weAutoAttempts() + 1)
                .putLong(KEY_WE_LAST_ATTEMPT, nowMs).apply();
    }
    void resetWeAutoAttempts() {
        sp.edit().putInt(KEY_WE_ATTEMPTS, 0).putLong(KEY_WE_LAST_ATTEMPT, 0L).apply();
    }
    String weServiceType() { return sp.getString(KEY_WE_SERVICE_TYPE, "LandLine"); }
    void setWeServiceType(String v) { sp.edit().putString(KEY_WE_SERVICE_TYPE, v).apply(); }
    boolean routerKnown() { return sp.getBoolean(KEY_ROUTER_KNOWN, false); }
    void setRouterKnown(boolean v) { sp.edit().putBoolean(KEY_ROUTER_KNOWN, v).apply(); }
    long weLastRefresh() { return sp.getLong(KEY_WE_LAST_REFRESH, 0L); }
    void setWeLastRefresh(long nowMs) {
        sp.edit().putLong(KEY_WE_LAST_REFRESH, nowMs).apply();
    }
}
