package com.luke.watchnow;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Calendar;

/**
 * The time of day and the time of year, for what the header and the rows lead with: kids' picks in the morning,
 * films at night, Friday movie night, and Christmas or Halloween around their dates.
 *
 * For testing, `am start -n com.luke.watchnow/.MainActivity --es pretend_now 2026-12-04T19:30` makes the app
 * behave as if it were that time for half an hour, then it goes back to the real clock by itself.
 */
final class Moments {
    private static final String TAG = "WatchNow";
    private static final String PREFS = "moments";
    private static final long PRETEND_MS = 30L * 60 * 1000;

    enum Daypart { MORNING, DAY, NIGHT }

    static final String CHRISTMAS = "christmas", HALLOWEEN = "halloween";

    private Moments() {}

    /** Pretends it is this local time ("2026-12-04T19:30") for the next half hour; null or "" stops pretending. */
    static void pretend(Context ctx, String when) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (when == null || when.trim().isEmpty()) {
            p.edit().clear().apply();
            return;
        }
        try {
            long fake = LocalDateTime.parse(when.trim()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            p.edit().putLong("fake", fake).putLong("set", System.currentTimeMillis()).apply();
            Log.i(TAG, "pretending it is " + when + " for 30 minutes");
        } catch (DateTimeParseException e) {
            Log.w(TAG, "pretend_now not understood: " + when);
        }
    }

    /** Now, or the pretend time plus however long has passed since it was set. */
    static Calendar now(Context ctx) {
        Calendar c = Calendar.getInstance();
        if (ctx == null) return c;
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long set = p.getLong("set", 0), since = System.currentTimeMillis() - set;
        if (set > 0 && since >= 0 && since < PRETEND_MS) c.setTimeInMillis(p.getLong("fake", 0) + since);
        return c;
    }

    static Daypart daypart(Calendar c) {
        int h = c.get(Calendar.HOUR_OF_DAY);
        if (h >= 5 && h < 12) return Daypart.MORNING;
        if (h >= 18 || h < 5) return Daypart.NIGHT;
        return Daypart.DAY;
    }

    /** Friday from 5 pm until 10 pm. */
    static boolean movieNight(Calendar c) {
        int h = c.get(Calendar.HOUR_OF_DAY);
        return c.get(Calendar.DAY_OF_WEEK) == Calendar.FRIDAY && h >= 17 && h < 22;
    }

    /** "christmas" from 1 to 26 December, "halloween" from 20 to 31 October, otherwise null. */
    static String season(Calendar c) {
        int m = c.get(Calendar.MONTH), d = c.get(Calendar.DAY_OF_MONTH);
        if (m == Calendar.DECEMBER && d <= 26) return CHRISTMAS;
        if (m == Calendar.OCTOBER && d >= 20) return HALLOWEEN;
        return null;
    }

    /** The row's name and the header's small line for a season. */
    static String seasonRow(String season) {
        return CHRISTMAS.equals(season) ? "Christmas Favourites" : "Halloween Treats";
    }

    static boolean isSeasonRow(String title) {
        return seasonRow(CHRISTMAS).equals(title) || seasonRow(HALLOWEEN).equals(title);
    }

    static String seasonKicker(String season) {
        return CHRISTMAS.equals(season) ? "Christmas favourites" : "Halloween treats";
    }
}
