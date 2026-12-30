package com.ahmed.modemlogin;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Display-only 12-hour Arabic times; stored epoch milliseconds never change. */
final class TimeText {
    private TimeText() { }

    static String dateTime(long atMs) {
        return dateTime(atMs, TimeZone.getDefault());
    }

    static String dateTime(long atMs, TimeZone zone) {
        SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        date.setTimeZone(zone);
        return date.format(new Date(atMs)) + " " + time(atMs, zone);
    }

    static String time(long atMs) {
        return time(atMs, TimeZone.getDefault());
    }

    static String time(long atMs, TimeZone zone) {
        Calendar c = Calendar.getInstance(zone, Locale.US);
        c.setTimeInMillis(atMs);
        int hour24 = c.get(Calendar.HOUR_OF_DAY);
        int hour12 = hour24 % 12;
        if (hour12 == 0) hour12 = 12;
        return String.format(Locale.US, "%d:%02d %s", hour12, c.get(Calendar.MINUTE),
                hour24 < 12 ? "ص" : "م");
    }

    static String fileStamp(long atMs) {
        Calendar c = Calendar.getInstance(Locale.US);
        c.setTimeInMillis(atMs);
        int hour24 = c.get(Calendar.HOUR_OF_DAY);
        int hour12 = hour24 % 12;
        if (hour12 == 0) hour12 = 12;
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(atMs))
                + String.format(Locale.US, "-%02d%02d%02d-%s", hour12,
                        c.get(Calendar.MINUTE), c.get(Calendar.SECOND),
                        hour24 < 12 ? "ص" : "م");
    }

    static String dateTimeSeconds(long atMs) {
        Calendar c = Calendar.getInstance(Locale.US);
        c.setTimeInMillis(atMs);
        int hour24 = c.get(Calendar.HOUR_OF_DAY);
        int hour12 = hour24 % 12;
        if (hour12 == 0) hour12 = 12;
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(atMs))
                + String.format(Locale.US, " %d:%02d:%02d %s", hour12,
                        c.get(Calendar.MINUTE), c.get(Calendar.SECOND),
                        hour24 < 12 ? "ص" : "م");
    }
}
