package com.ahmed.modemlogin;

/**
 * Whether this start still tries the app's own login. That login is the fast path, but this firmware
 * refuses it: when it has come back as the login page twice in a row, the next start goes straight to
 * clicking the page's own control, and a start that skipped it and still did not get in puts it back.
 * All the state is one small number, so every decision here can be tested without a phone. Nothing in
 * this class touches the network, the page or the disk; the caller stores the number.
 */
final class LoginPolicy {

    /** Refusals in a row before a start stops trying the app's own login. */
    static final int SKIP_AT = 2;

    private int refusals;
    private boolean began;
    private boolean skippingRun;
    private boolean posted;
    private boolean counted;
    private boolean landed;

    LoginPolicy(int refusals) {
        this.refusals = refusals < 0 ? 0 : refusals;
    }

    int refusals() {
        return refusals;
    }

    /** Enough refusals in a row that the next start skips the app's own login. */
    boolean skipping() {
        return refusals >= SKIP_AT;
    }

    /** Fixes this start's path once, so a refusal counted during it cannot change it under our feet. */
    void beginRun() {
        if (began) return;
        began = true;
        skippingRun = skipping();
    }

    boolean skippingRun() {
        return skippingRun;
    }

    /** This start handed its first attempt to the app's own login. */
    void posted() {
        posted = true;
    }

    boolean postedThisRun() {
        return posted;
    }

    /**
     * The modem served this start a page with no login form, so the session is live. A page the app
     * served itself from its own cache proves nothing and must never be reported here.
     */
    void landed() {
        landed = true;
    }

    boolean landedThisRun() {
        return landed;
    }

    /** A reconnect starts this start over. The streak is kept; what this start has done is not. */
    void restart() {
        began = false;
        skippingRun = false;
        posted = false;
        counted = false;
        landed = false;
    }

    /**
     * Which way an attempt goes: the click when the cap is reached, or on the first attempt of a start
     * that has stopped trying the app's own login.
     */
    boolean clickMode(int tries, int maxAttempts) {
        return tries >= maxAttempts || (tries == 1 && skippingRun);
    }

    /** That login came back as the form again. The streak moves at most once per start. */
    int refused() {
        if (!posted || counted) return refusals;
        counted = true;
        return ++refusals;
    }

    /** The login went through without the modem refusing it, so the streak is over. Returns what it was. */
    int accepted() {
        if (!posted || counted) return 0;
        int was = refusals;
        refusals = 0;
        return was;
    }

    /**
     * A start that skipped the app's own login did not get in. Drops the streak so the next start tries
     * it again: the worst case is one slow start, never a build that cannot log in.
     */
    boolean skipFailed() {
        if (!began || !skippingRun || landed || refusals == 0) return false;
        refusals = 0;
        return true;
    }

    /** Only a confirmed login form consumes an automatic attempt; dashboard pages never do. */
    static boolean mayAutoLogin(int confirmedAttempts, int maxAttempts) {
        return confirmedAttempts < maxAttempts;
    }

    static int afterConfirmedForm(int confirmedAttempts) {
        return confirmedAttempts + 1;
    }

    /** An attempt exists only when a login POST actually reached the router. */
    static int afterActualPost(int attempts) {
        return attempts + 1;
    }

    /** A landed login ends the episode, so a later session expiry gets a fresh bounded retry. */
    static int afterLanded() {
        return 0;
    }

    /** Back to the known-good path, which is what clearing the cache means. */
    void reset() {
        refusals = 0;
    }
}
