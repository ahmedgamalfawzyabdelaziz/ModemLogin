package com.ahmed.modemlogin;

/**
 * Android-free state for opening/closing the original router page.
 *
 * <p>The shell can be left and re-entered while the WebView is still working. This state keeps
 * that from becoming either a blank page after a failure or a second load/login attempt while
 * the first one is still in flight.
 */
final class RouterUiState {
    enum OpenAction { START, SHOW_PAGE, SHOW_LOADING, SHOW_ERROR }

    private boolean starting;
    private boolean loading;
    private boolean shown;
    private boolean failed;
    private int errorRes;

    synchronized OpenAction open() {
        if (failed) return OpenAction.SHOW_ERROR;
        if (starting || loading) return OpenAction.SHOW_LOADING;
        if (shown) return OpenAction.SHOW_PAGE;
        return OpenAction.START;
    }

    synchronized void startBegan() {
        starting = true;
        loading = true;
        shown = false;
        failed = false;
        errorRes = 0;
    }

    synchronized void startFinished() {
        starting = false;
    }

    synchronized void pageStarted() {
        loading = true;
        shown = false;
        failed = false;
        errorRes = 0;
    }

    /** Returns true only for the first finish of the current document. */
    synchronized boolean pageFinished() {
        if (failed) return false; // an error page finishing must not erase the retry state
        boolean first = !shown;
        loading = false;
        shown = true;
        return first;
    }

    synchronized void failed(int res) {
        starting = false;
        loading = false;
        shown = false;
        failed = true;
        errorRes = res;
    }

    synchronized void retryBegan() {
        failed = false;
        errorRes = 0;
        shown = false;
    }

    synchronized boolean isStarting() { return starting; }
    synchronized boolean isLoading() { return loading; }
    synchronized boolean isShown() { return shown; }
    synchronized boolean isFailed() { return failed; }
    synchronized int errorRes() { return errorRes; }
}
