package cz.petr.bezpecnevideo;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

final class WatchHistory {
    /** Watched videos stay hidden from the list, so the history must remember plenty of them. */
    static final int LIMIT = 500;
    private final SharedPreferences prefs;
    WatchHistory(Context context) { prefs = context.getSharedPreferences("watch_history", Context.MODE_PRIVATE); }
    WatchHistory(SharedPreferences prefs) { this.prefs = prefs; }

    List<Entry> entries(String profile) { return decode(prefs.getString(profile, "[]")); }

    Entry find(String profile, String id) {
        for (Entry entry : entries(profile)) if (entry.video.id.equals(id)) return entry;
        return null;
    }

    void save(String profile, VideoStore.Video video, double position, double duration, boolean ended) {
        if (profile == null || !Double.isFinite(position) || !Double.isFinite(duration)
                || position < 0 || duration <= 0 || position > duration + 2) return;
        boolean completed = completed(position, duration, ended);
        if (!completed && position < 3) return;
        List<Entry> current = entries(profile);
        boolean watched = completed;
        for (Entry entry : current) if (entry.video.id.equals(video.id)) watched |= entry.watched;
        current.removeIf(entry -> entry.video.id.equals(video.id));
        current.add(0, new Entry(video, Math.min(position, duration), duration, completed, watched));
        write(profile, current);
        if (completed) markWatched(profile, video.id, day(0));
    }

    // ---- Which day a video was watched to the end, for "watched videos last / hidden" ----

    /** "2026-12-23" for today ({@code offset} 0) or yesterday (-1). */
    static String day(int offset) {
        java.util.Calendar calendar = java.util.Calendar.getInstance();
        calendar.add(java.util.Calendar.DAY_OF_YEAR, offset);
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(calendar.getTime());
    }

    void markWatched(String profile, String id, String today) {
        JSONObject days;
        try { days = new JSONObject(prefs.getString("days_" + profile, "{}")); } catch (Exception broken) { days = new JSONObject(); }
        JSONObject kept = new JSONObject();
        java.util.Iterator<String> keys = days.keys();
        // keep only recent days so the list stays small
        String oldest = day(-3);
        while (keys.hasNext()) {
            String key = keys.next(), value = days.optString(key);
            if (value.compareTo(oldest) >= 0) try { kept.put(key, value); } catch (Exception ignored) { }
        }
        try { kept.put(id, today); } catch (Exception ignored) { }
        prefs.edit().putString("days_" + profile, kept.toString()).apply();
    }

    /** Videos the profile watched to the end today or yesterday. */
    java.util.Set<String> watchedRecently(String profile) { return watchedOn(profile, day(0), day(-1)); }

    java.util.Set<String> watchedOn(String profile, String today, String yesterday) {
        java.util.Set<String> result = new java.util.HashSet<>();
        try {
            JSONObject days = new JSONObject(prefs.getString("days_" + profile, "{}"));
            java.util.Iterator<String> keys = days.keys();
            while (keys.hasNext()) {
                String key = keys.next(), value = days.optString(key);
                if (value.equals(today) || value.equals(yesterday)) result.add(key);
            }
        } catch (Exception ignored) { }
        return result;
    }

    void remove(String profile, String id) {
        List<Entry> current = entries(profile);
        current.removeIf(entry -> entry.video.id.equals(id));
        write(profile, current);
    }

    /** "Restore all": forgets every video that was watched to the end; the unfinished ones stay. */
    void removeWatched(String profile) {
        List<Entry> current = entries(profile);
        current.removeIf(entry -> entry.watched);
        write(profile, current);
    }

    void clear(String profile) { prefs.edit().remove(profile).remove("days_" + profile).apply(); }

    private void write(String profile, List<Entry> entries) {
        prefs.edit().putString(profile, encode(entries)).apply();
    }

    static boolean completed(double position, double duration, boolean ended) {
        return ended || (duration > 0 && position >= duration * 0.95);
    }

    static String encode(List<Entry> entries) {
        JSONArray result = new JSONArray();
        for (Entry entry : entries.subList(0, Math.min(LIMIT, entries.size()))) {
            try {
                JSONObject value = new JSONObject();
                value.put("id", entry.video.id);
                value.put("title", entry.video.title);
                value.put("channel", entry.video.channelId);
                value.put("position", entry.position);
                value.put("duration", entry.duration);
                value.put("completed", entry.completed);
                value.put("watched", entry.watched);
                result.put(value);
            } catch (Exception ignored) { }
        }
        return result.toString();
    }

    static List<Entry> decode(String value) {
        List<Entry> result = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(value);
            for (int i = 0; i < Math.min(LIMIT, array.length()); i++) {
                try {
                    JSONObject item = array.getJSONObject(i);
                    String id = item.getString("id");
                    double position = item.getDouble("position"), duration = item.getDouble("duration");
                    if (!id.matches("[A-Za-z0-9_-]{11}") || !Double.isFinite(position)
                            || !Double.isFinite(duration) || position < 0 || duration <= 0 || position > duration) continue;
                    result.add(new Entry(new VideoStore.Video(id, item.getString("title"), item.optString("channel")),
                            position, duration, item.optBoolean("completed"),
                            item.optBoolean("watched", item.optBoolean("completed"))));
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        return result;
    }

    static final class Entry {
        final VideoStore.Video video;
        final double position, duration;
        final boolean completed;
        /** Watched to the end at least once; playing it again does not clear this, only "Restore" does. */
        final boolean watched;
        Entry(VideoStore.Video video, double position, double duration, boolean completed, boolean watched) {
            this.watched = watched;
            this.video = video; this.position = position; this.duration = duration; this.completed = completed;
        }
        double resumeAt() { return completed ? 0 : Math.max(0, position - 2); }
    }
}
