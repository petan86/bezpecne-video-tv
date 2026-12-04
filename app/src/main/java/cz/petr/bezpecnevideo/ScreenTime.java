package cz.petr.bezpecnevideo;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.function.Supplier;

/**
 * Today's watched time per profile on this device, plus extra minutes a parent allowed today.
 * Only real playback counts (the player position moving forward), not pauses or seeking.
 */
final class ScreenTime {
    /** Longest step between two progress checks that still counts as watching (checks run every 5 s). */
    static final double MAX_STEP_SECONDS = 10;
    private final SharedPreferences prefs;
    private final Supplier<String> today;

    ScreenTime(Context context) {
        this(context.getSharedPreferences("screen_time", Context.MODE_PRIVATE),
                () -> new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(new java.util.Date()));
    }

    ScreenTime(SharedPreferences prefs, Supplier<String> today) { this.prefs = prefs; this.today = today; }

    private JSONObject day(String profile) {
        try {
            JSONObject value = new JSONObject(prefs.getString(profile, "{}"));
            if (today.get().equals(value.optString("day"))) return value;
        } catch (Exception ignored) { }
        try { return new JSONObject().put("day", today.get()).put("seconds", 0d).put("bonus", 0); }
        catch (Exception impossible) { return new JSONObject(); }
    }

    synchronized double watchedSeconds(String profile) { return day(profile).optDouble("seconds", 0); }

    /** Adds watched time from a progress step; steps that look like seeking are ignored. */
    synchronized void addWatched(String profile, double seconds) {
        if (profile == null || !(seconds > 0) || seconds > MAX_STEP_SECONDS) return;
        JSONObject value = day(profile);
        try { value.put("seconds", value.optDouble("seconds", 0) + seconds); } catch (Exception ignored) { return; }
        prefs.edit().putString(profile, value.toString()).apply();
    }

    /** Parent allowed extra minutes for today only. */
    synchronized void allowMore(String profile, int minutes) {
        JSONObject value = day(profile);
        try { value.put("bonus", value.optInt("bonus", 0) + minutes); } catch (Exception ignored) { return; }
        prefs.edit().putString(profile, value.toString()).apply();
    }

    /** Seconds left today, or {@link Long#MAX_VALUE} when the profile has no limit. */
    synchronized long remainingSeconds(String profile, int dailyLimitMinutes) {
        if (dailyLimitMinutes <= 0) return Long.MAX_VALUE;
        JSONObject value = day(profile);
        double allowed = (dailyLimitMinutes + value.optInt("bonus", 0)) * 60d;
        return Math.max(0, (long) Math.floor(allowed - value.optDouble("seconds", 0)));
    }
}
