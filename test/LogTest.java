package com.ahmed.modemlogin;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * Feeds known secrets through the logger and proves they never reach the buffer or the file.
 * Run: java com.ahmed.modemlogin.LogTest
 */
public class LogTest {

    static int fails;

    public static void main(String[] a) throws Exception {
        File dir = Files.createTempDirectory("applog").toFile();
        File f = new File(dir, "modem.log");
        AppLog.init(f);

        String password = "ZzSecretPw-42!";
        String cookieValue = "abcdef123456";
        String token = "zzTOKENzz";

        AppLog.i("test", "login password=" + password + " user=admin");
        AppLog.i("test", "cookie: SESSIONID=" + cookieValue + "; other=1");
        AppLog.i("test", "GET /getpage.gch?pid=1002&nextpage=x.gch&token=" + token + " 200");
        AppLog.i("test", "posted body user=admin&password=" + password);
        AppLog.e("test", "exception while posting password=" + password, new IllegalStateException("boom " + password));
        AppLog.i("test", "<html><body>page body with " + cookieValue + "</body></html>");
        Thread.sleep(500);

        String mem = AppLog.dump();
        String file = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);

        System.out.println("--- buffer ---");
        System.out.println(mem);
        System.out.println("--- file ---");
        System.out.println(file);

        absent("password in buffer", mem, password);
        absent("password in file", file, password);
        absent("cookie value in buffer", mem, cookieValue);
        absent("cookie value in file", file, cookieValue);
        absent("token in buffer", mem, token);
        absent("token in file", file, token);
        absent("query string in buffer", mem, "nextpage=");
        present("cookie name kept", mem, "SESSIONID");
        present("page body dropped", mem, "<page content omitted>");

        // the file can never grow past the cap
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 40; i++) big.append("0123456789");
        for (int i = 0; i < 4000; i++) AppLog.i("bulk", "entry " + i + " " + big);
        Thread.sleep(2500);
        long size = f.length();
        File rotated = new File(dir, "modem.log.1");
        System.out.println("after 4000 entries: buffer " + AppLog.size() + " entries, file " + size
                + " bytes, rotated file exists " + rotated.exists()
                + " (" + (rotated.exists() ? rotated.length() : 0) + " bytes)");
        if (size > AppLog.MAX_BYTES) { fails++; System.out.println("FAIL file larger than " + AppLog.MAX_BYTES); }
        else System.out.println("PASS file capped at " + AppLog.MAX_BYTES + " bytes");
        if (AppLog.size() > AppLog.MAX_ENTRIES) { fails++; System.out.println("FAIL buffer larger than " + AppLog.MAX_ENTRIES); }
        else System.out.println("PASS buffer capped at " + AppLog.MAX_ENTRIES + " entries");

        // an export has to carry the rotated file too, or it loses the start of the run
        String all = AppLog.fullText();
        String cur = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        long rotLen = rotated.exists() ? rotated.length() : 0;
        System.out.println("fullText: " + all.length() + " chars (current file " + cur.length()
                + " chars, rotated " + rotLen + " bytes)");
        if (all.length() < cur.length()) { fails++; System.out.println("FAIL fullText shorter than the current file"); }
        else if (rotLen > 0 && all.length() <= cur.length()) { fails++; System.out.println("FAIL fullText missed the rotated file"); }
        else System.out.println("PASS fullText carries the rotated file and the current file");
        absent("password in fullText", all, password);
        absent("cookie value in fullText", all, cookieValue);
        absent("token in fullText", all, token);

        // clear really clears
        AppLog.clear();
        Thread.sleep(600);
        System.out.println("after clear: buffer " + AppLog.size() + " entries, file exists " + f.exists()
                + ", rotated exists " + rotated.exists());
        if (AppLog.size() != 0 || f.exists() || rotated.exists()) { fails++; System.out.println("FAIL clear left something behind"); }
        else System.out.println("PASS clear emptied buffer and deleted both files");

        System.out.println(fails == 0 ? "ALL LOG TESTS PASSED" : (fails + " FAILURE(S)"));
        if (fails != 0) System.exit(1);
    }

    static void absent(String what, String hay, String needle) {
        if (hay.contains(needle)) { fails++; System.out.println("FAIL " + what); }
        else System.out.println("PASS " + what + " absent");
    }

    static void present(String what, String hay, String needle) {
        if (hay.contains(needle)) System.out.println("PASS " + what);
        else { fails++; System.out.println("FAIL " + what); }
    }
}
