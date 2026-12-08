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

    private final SharedPreferences sp;

    Prefs(Context ctx) {
        sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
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
}
