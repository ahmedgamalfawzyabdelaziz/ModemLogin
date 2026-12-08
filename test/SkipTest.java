package com.ahmed.modemlogin;

/**
 * The learned skip, without a phone. Two refusals in a row make a start click first; a start that
 * skipped and got in keeps the skip; a start that skipped and did not get in puts the app's own
 * login back; clearing the cache does the same. Also checks that nothing else moved: the cap and
 * the first attempt of a normal start.
 */
public class SkipTest {
    static int bad;

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what + " [" + detail + "]");
        if (!ok) bad++;
    }

    public static void main(String[] a) {
        // A first start, with nothing remembered, tries the app's own login.
        LoginPolicy p = new LoginPolicy(0);
        p.beginRun();
        check("first start posts the app's own login", !p.clickMode(1, 2) && !p.skippingRun(), "mode=post");
        p.posted();
        check("one refusal is counted", p.refused() == 1, "streak=" + p.refusals());
        check("the same start cannot count twice", p.refused() == 1, "streak=" + p.refusals());
        check("one refusal is not enough to skip", !p.skipping(), "skipping=" + p.skipping());
        check("the second attempt of that start still clicks", p.clickMode(2, 2), "mode=click");

        // Second start: refused again, which is where skipping begins.
        LoginPolicy p2 = new LoginPolicy(p.refusals());
        p2.beginRun();
        check("second start still posts", !p2.clickMode(1, 2), "mode=post");
        p2.posted();
        check("the second refusal reaches the skip", p2.refused() == LoginPolicy.SKIP_AT, "streak=" + p2.refusals());
        check("the skip is on for later starts", p2.skipping(), "skipping=" + p2.skipping());
        check("the refusal did not change this start's own path", !p2.skippingRun(), "skippingRun=" + p2.skippingRun());

        // Third start, the skip path that lands: the click gets in, and nothing is undone.
        LoginPolicy p3 = new LoginPolicy(p2.refusals());
        p3.beginRun();
        check("a skipping start clicks first", p3.clickMode(1, 2) && p3.skippingRun(), "mode=click");
        check("a skipping start posts nothing", !p3.postedThisRun(), "posted=false");
        check("a skipping start counts no refusal", p3.refused() == LoginPolicy.SKIP_AT, "streak=" + p3.refusals());
        check("the click landing leaves the skip in place",
                p3.accepted() == 0 && p3.skipping(), "skipping=" + p3.skipping());
        LoginPolicy p4 = new LoginPolicy(p3.refusals());
        p4.beginRun();
        check("the start after a landing skip skips again", p4.clickMode(1, 2), "mode=click");

        // A start that skips and does not get in hands the app's own login back.
        LoginPolicy p5 = new LoginPolicy(LoginPolicy.SKIP_AT);
        p5.beginRun();
        check("the failing start clicked first", p5.clickMode(1, 2), "mode=click");
        check("the failed skip drops the streak", p5.skipFailed() && p5.refusals() == 0, "streak=" + p5.refusals());
        check("the failed skip is reported once", !p5.skipFailed(), "second call");
        LoginPolicy p6 = new LoginPolicy(p5.refusals());
        p6.beginRun();
        check("the next start tries the app's own login again", !p6.clickMode(1, 2), "mode=post");

        // Attempt 1 landing clears the streak instead of counting it.
        LoginPolicy p7 = new LoginPolicy(1);
        p7.beginRun();
        p7.posted();
        check("a landing attempt 1 clears the streak",
                p7.accepted() == 1 && p7.refusals() == 0, "streak=" + p7.refusals());
        check("and the next start posts", !new LoginPolicy(0).clickMode(1, 2), "mode=post");

        // Clearing the cache is a way back, and a start that never posted cannot fail a skip.
        LoginPolicy p8 = new LoginPolicy(LoginPolicy.SKIP_AT);
        p8.beginRun();
        p8.reset();
        check("clearing the cache turns the skip off",
                !p8.skipping() && !p8.skipFailed(), "skipping=" + p8.skipping());
        LoginPolicy p9 = new LoginPolicy(0);
        p9.beginRun();
        check("a start with no streak cannot fail a skip", !p9.skipFailed(), "skipFailed=false");

        // Nothing else moved: the cap still clicks, and a normal first attempt still posts.
        LoginPolicy p10 = new LoginPolicy(0);
        p10.beginRun();
        check("the cap still clicks", p10.clickMode(2, 2) && p10.clickMode(3, 2), "tries=2,3");
        check("a normal first attempt still posts", !p10.clickMode(1, 2), "tries=1");

        // A skipping start the modem lets in keeps the skip; one that does not hands it back.
        LoginPolicy p11 = new LoginPolicy(LoginPolicy.SKIP_AT);
        p11.beginRun();
        check("a skipping start clicks first", p11.clickMode(1, 2) && !p11.landedThisRun(), "mode=click");
        p11.landed();
        check("the landing is recorded for this start", p11.landedThisRun(), "landed=true");
        check("a landed skipping start is not a failed one",
                !p11.skipFailed() && p11.refusals() == LoginPolicy.SKIP_AT, "streak=" + p11.refusals());

        // A reconnect starts this start over: the streak stays, what this start has done does not.
        LoginPolicy p12 = new LoginPolicy(1);
        p12.beginRun();
        p12.posted();
        p12.refused();
        p12.restart();
        check("a reconnect forgets this start's own state",
                !p12.postedThisRun() && !p12.landedThisRun() && !p12.skippingRun(), "restart");
        p12.beginRun();
        check("a reconnect keeps the streak", p12.skipping() && p12.skippingRun(), "skipping=true");
        check("and the start after a reconnect clicks first", p12.clickMode(1, 2), "mode=click");

        System.out.println(bad == 0 ? "ALL SKIP TESTS PASSED" : bad + " FAILED");
        if (bad != 0) System.exit(1);
    }
}
