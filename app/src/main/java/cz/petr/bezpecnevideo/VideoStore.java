package cz.petr.bezpecnevideo;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

final class VideoStore {
    static final String MATYSEK = "matysek";
    static final String FILIPEK = "filipek";
    static final String HUDBA = "hudba";
    private static final String DEFAULT_PIN = "2468";
    private static final String BLOCKED_BEAST_BUILDERS_CZ = "UC5YN3TtZQJ8HMMT3PuJydnA";
    private final SharedPreferences prefs;
    private final Context appContext;

    /** Emoji offered when a parent creates a new profile on the TV. */
    static final String[] PROFILE_EMOJI = {"🐻", "🐱", "🦄", "🐶", "🐼", "🚀", "⚽", "🌸", "🦖", "⭐"};
    private static final int[] PROFILE_COLORS = {
            0xFFE07A2E, 0xFFD94A8C, 0xFF2BA8B8, 0xFF8A6D3B, 0xFF5C6BC0, 0xFFC0392B, 0xFF27AE60, 0xFF7F8C8D};

    /** Plain JVM tests: a store over in-memory preferences, without Android (no automatic sync). */
    VideoStore(SharedPreferences prefs) {
        appContext = null;
        this.prefs = prefs;
        if (!prefs.contains("pin_hash")) setPin(DEFAULT_PIN);
    }

    /** Use {@link #get(Context)}; tests may construct their own store. */
    VideoStore(Context context) {
        appContext = context.getApplicationContext() == null ? context : context.getApplicationContext();
        prefs = context.getSharedPreferences("rodicovska_sprava", Context.MODE_PRIVATE);
        // Veřejná verze: žádný výchozí PIN, rodič si ho nastaví při prvním spuštění.
    }

    boolean hasPin() { return !prefs.getString("pin_hash", "").isEmpty(); }

    List<Video> videos(String profile) {
        List<Video> result = new ArrayList<>();
        try {
            JSONArray values = new JSONArray(prefs.getString("videos_" + profile, "[]"));
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.getJSONObject(i);
                result.add(new Video(item.getString("id"), item.optString("title", L.t("Povolené video", "Allowed video")), "",
                        item.optString("category", "")));
            }
        } catch (JSONException ignored) { }
        return result;
    }

    String apiKey() { return prefs.getString("youtube_api_key", ""); }

    void setApiKey(String key) { prefs.edit().putString("youtube_api_key", key.trim()).apply(); }

    List<Channel> channels(String profile) {
        List<Channel> result = new ArrayList<>();
        try {
            JSONArray values = new JSONArray(prefs.getString("channels_" + profile, "[]"));
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.getJSONObject(i);
                result.add(new Channel(item.getString("id"), item.optString("title", "Povolený kanál")));
            }
        } catch (JSONException ignored) { }
        return result;
    }

    /** Profiles the parent created, in order. The public version has no preset profiles. */
    List<Profile> profiles() {
        List<Profile> result = new ArrayList<>();
        try {
            JSONArray values = new JSONArray(prefs.getString("custom_profiles", "[]"));
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.getJSONObject(i);
                result.add(new Profile(item.getString("id"), item.getString("name"),
                        item.optString("emoji", "⭐"), item.optInt("color", PROFILE_COLORS[0]), true));
            }
        } catch (JSONException ignored) { }
        return result;
    }

    Profile profile(String id) {
        if (id == null) return null;
        for (Profile profile : profiles()) if (profile.id.equals(id)) return profile;
        return null;
    }

    /** Creates a profile and returns its id, or null when the name is empty, too long or already used. */
    synchronized String addProfile(String name, String emoji) {
        String clean = name == null ? "" : name.trim().replaceAll("\\s+", " ");
        if (clean.isEmpty() || clean.length() > 30) return null;
        List<Profile> current = profiles();
        for (Profile profile : current) if (profile.name.equalsIgnoreCase(clean)) return null;
        byte[] random = new byte[6];
        new SecureRandom().nextBytes(random);
        StringBuilder id = new StringBuilder("p");
        for (byte value : random) id.append(String.format(java.util.Locale.ROOT, "%02x", value));
        int custom = 0;
        for (Profile profile : current) if (profile.custom) custom++;
        JSONArray values = new JSONArray();
        try {
            for (Profile profile : current) if (profile.custom) values.put(profile.toJson());
            values.put(new Profile(id.toString(), clean, emoji == null || emoji.isEmpty() ? "⭐" : emoji,
                    PROFILE_COLORS[custom % PROFILE_COLORS.length], true).toJson());
        } catch (JSONException impossible) { return null; }
        prefs.edit().putString("custom_profiles", values.toString()).apply();
        try {
            journal(op("addProfile").put("id", id.toString()).put("name", clean)
                    .put("emoji", emoji == null || emoji.isEmpty() ? "⭐" : emoji).put("color", PROFILE_COLORS[custom % PROFILE_COLORS.length]));
        } catch (JSONException ignored) { }
        return id.toString();
    }

    /** Deletes a profile the parent created, together with its allowed videos, channels and categories. */
    synchronized boolean removeProfile(String id) {
        Profile target = profile(id);
        if (target == null || !target.custom) return false;
        JSONArray values = new JSONArray();
        try {
            for (Profile profile : profiles()) if (profile.custom && !profile.id.equals(id)) values.put(profile.toJson());
        } catch (JSONException impossible) { return false; }
        prefs.edit().putString("custom_profiles", values.toString())
                .remove("videos_" + id).remove("channels_" + id).remove("categories_" + id)
                .remove("removed_builtin_" + id).remove("limit_" + id).remove("repeat_" + id).apply();
        journal("removeProfile", "id", id);
        return true;
    }

    // ---- Queue: videos shared from YouTube that a parent has not given to a child yet ----
    // Only on this device (never synced); children never see queued videos.

    static final int QUEUE_LIMIT = 200;

    synchronized List<Video> queue() {
        List<Video> result = new ArrayList<>();
        try {
            JSONArray values = new JSONArray(prefs.getString("queue", "[]"));
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.getJSONObject(i);
                result.add(new Video(item.getString("id"), item.optString("title", ""), "", ""));
            }
        } catch (JSONException ignored) { }
        return result;
    }

    private void saveQueue(List<Video> queue) {
        JSONArray values = new JSONArray();
        try { for (Video video : queue) values.put(new JSONObject().put("id", video.id).put("title", video.title)); }
        catch (JSONException impossible) { return; }
        prefs.edit().putString("queue", values.toString()).apply();
    }

    /** Adds a video to the end of the queue; returns the queue size, or -1 for an invalid id or a full queue. */
    synchronized int enqueue(String url, String title) {
        String id = extractVideoId(url);
        if (id == null) return -1;
        List<Video> queue = queue();
        for (Video video : queue) if (video.id.equals(id)) return queue.size();
        if (queue.size() >= QUEUE_LIMIT) return -1;
        queue.add(new Video(id, title == null ? "" : title.trim(), "", ""));
        saveQueue(queue);
        return queue.size();
    }

    /** The title arrives from YouTube a moment after sharing. */
    synchronized void setQueuedTitle(String id, String title) {
        if (title == null || title.trim().isEmpty()) return;
        List<Video> queue = queue(), changed = new ArrayList<>();
        for (Video video : queue) changed.add(video.id.equals(id) ? new Video(video.id, title.trim(), "", "") : video);
        saveQueue(changed);
    }

    synchronized void removeQueued(java.util.Collection<String> ids) {
        List<Video> rest = new ArrayList<>();
        for (Video video : queue()) if (!ids.contains(video.id)) rest.add(video);
        saveQueue(rest);
    }

    synchronized boolean addVideo(String profile, String url, String title) {
        if (!validProfile(profile)) return false;
        String id = extractVideoId(url);
        if (id == null) return false;
        List<Video> current = videos(profile);
        for (Video video : current) if (video.id.equals(id)) return true;
        String clean = title.trim().isEmpty() ? L.t("Povolené video", "Allowed video") : title.trim();
        current.add(new Video(id, clean));
        save(profile, current);
        journal("addVideo", "profile", profile, "id", id, "title", clean);
        return true;
    }

    synchronized void removeVideo(String profile, String id) {
        List<Video> current = videos(profile);
        if (!current.removeIf(video -> video.id.equals(id))) return;
        save(profile, current);
        journal("removeVideo", "profile", profile, "id", id);
    }

    List<Category> categories(String profile) {
        List<Category> result = new ArrayList<>();
        try {
            JSONArray values = new JSONArray(prefs.getString("categories_" + profile, "[]"));
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.getJSONObject(i);
                String id = item.getString("id");
                int color = item.has("color") ? item.optInt("color") : TAB_COLORS[Math.floorMod(id.hashCode(), TAB_COLORS.length)];
                result.add(new Category(id, item.getString("title"), validColor(color), validTabEmoji(item.optString("emoji", "⭐"))));
            }
        } catch (JSONException ignored) { }
        return result;
    }

    /** Colours a child can tell apart without reading; white text stays readable on each. */
    static final int[] TAB_COLORS = {0xFFE53935, 0xFFFB8C00, 0xFFF9A825, 0xFF43A047, 0xFF1E88E5, 0xFF8E24AA, 0xFFD81B60, 0xFF6D4C41};
    /** Pictures for tabs, for children who cannot read yet. */
    static final String[] TAB_EMOJI = {"⭐", "🚗", "🦕", "🐶", "🐱", "🎵", "🧸", "🚀", "🏰", "⚽", "🌈", "🐟", "🦄", "🎨", "🚜", "📚", "🌙", "🍎"};

    private static int validColor(int color) {
        for (int allowed : TAB_COLORS) if (allowed == color) return color;
        return TAB_COLORS[0];
    }

    private static String validTabEmoji(String emoji) {
        for (String allowed : TAB_EMOJI) if (allowed.equals(emoji)) return emoji;
        return TAB_EMOJI[0];
    }

    synchronized String addCategory(String profile, String title) {
        List<Category> current = categories(profile);
        return addCategory(profile, title, TAB_EMOJI[0], TAB_COLORS[current.size() % TAB_COLORS.length]);
    }

    synchronized String addCategory(String profile, String title, String emoji, int color) {
        if (!validProfile(profile) || title == null || title.trim().isEmpty() || title.trim().length() > 60) return null;
        List<Category> current = categories(profile);
        String id = java.util.UUID.randomUUID().toString();
        current.add(new Category(id, title.trim(), validColor(color), validTabEmoji(emoji)));
        saveCategories(profile, current);
        try {
            journal(op("addCategory").put("profile", profile).put("id", id).put("title", title.trim())
                    .put("emoji", validTabEmoji(emoji)).put("color", validColor(color)));
        } catch (JSONException ignored) { }
        return id;
    }

    /** Renames a tab or changes its picture or colour. */
    synchronized boolean editCategory(String profile, String id, String title, String emoji, int color) {
        if (!validProfile(profile) || title == null || title.trim().isEmpty() || title.trim().length() > 60) return false;
        List<Category> current = categories(profile), changed = new ArrayList<>();
        boolean found = false;
        for (Category category : current) {
            if (category.id.equals(id)) { changed.add(new Category(id, title.trim(), validColor(color), validTabEmoji(emoji))); found = true; }
            else changed.add(category);
        }
        if (!found) return false;
        saveCategories(profile, changed);
        try {
            journal(op("editCategory").put("profile", profile).put("id", id).put("title", title.trim())
                    .put("emoji", validTabEmoji(emoji)).put("color", validColor(color)));
        } catch (JSONException ignored) { }
        return true;
    }

    synchronized boolean moveVideo(String profile, String videoId, String categoryId) {
        if (!validProfile(profile)) return false;
        if (!categoryId.isEmpty() && categories(profile).stream().noneMatch(value -> value.id.equals(categoryId))) return false;
        List<Video> current = videos(profile);
        boolean found = false;
        List<Video> changed = new ArrayList<>();
        for (Video video : current) {
            if (video.id.equals(videoId)) { changed.add(new Video(video.id, video.title, video.channelId, categoryId)); found = true; }
            else changed.add(video);
        }
        if (found) {
            save(profile, changed);
            journal("moveVideo", "profile", profile, "id", videoId, "category", categoryId);
        }
        return found;
    }

    synchronized boolean removeCategory(String profile, String categoryId) {
        List<Category> current = categories(profile);
        boolean removed = current.removeIf(category -> category.id.equals(categoryId));
        if (!removed) return false;
        saveCategories(profile, current);
        List<Video> videos = videos(profile);
        List<Video> changed = new ArrayList<>();
        for (Video video : videos) changed.add(categoryId.equals(video.categoryId)
                ? new Video(video.id, video.title, video.channelId, "") : video);
        save(profile, changed);
        journal("removeCategory", "profile", profile, "id", categoryId);
        return true;
    }

    boolean validProfile(String profile) {
        return profile(profile) != null;
    }

    synchronized boolean addChannel(String profile, String channelId, String title) {
        if (!validProfile(profile)) return false;
        if (channelId == null || !channelId.matches("UC[A-Za-z0-9_-]{22}")) return false;
        if (BLOCKED_BEAST_BUILDERS_CZ.equals(channelId)) return false;
        // Allowing a built-in channel again undoes its earlier removal.
        java.util.Set<String> removed = new java.util.HashSet<>(
                prefs.getStringSet("removed_builtin_" + profile, java.util.Collections.emptySet()));
        boolean restored = removed.remove(channelId);
        if (restored) prefs.edit().putStringSet("removed_builtin_" + profile, removed).apply();
        String clean = title == null || title.trim().isEmpty() ? "Povolený kanál" : title.trim();
        List<Channel> current = channels(profile);
        for (Channel channel : current) if (channel.id.equals(channelId)) {
            if (restored) journal("addChannel", "profile", profile, "id", channelId, "title", clean);
            return true;
        }
        current.add(new Channel(channelId, clean));
        saveChannels(profile, current);
        journal("addChannel", "profile", profile, "id", channelId, "title", clean);
        return true;
    }

    /** Built-in (code-defined) channels the parent has removed for this profile. */
    boolean isBuiltInRemoved(String profile, String channelId) {
        return prefs.getStringSet("removed_builtin_" + profile, java.util.Collections.emptySet()).contains(channelId);
    }

    synchronized void removeBuiltIn(String profile, String channelId) {
        java.util.Set<String> removed = new java.util.HashSet<>(
                prefs.getStringSet("removed_builtin_" + profile, java.util.Collections.emptySet()));
        if (!removed.add(channelId)) return;
        prefs.edit().putStringSet("removed_builtin_" + profile, removed).apply();
        journal("removeBuiltIn", "profile", profile, "id", channelId);
    }

    synchronized void removeChannel(String profile, String channelId) {
        List<Channel> current = channels(profile);
        if (!current.removeIf(channel -> channel.id.equals(channelId))) return;
        saveChannels(profile, current);
        journal("removeChannel", "profile", profile, "id", channelId);
    }

    /** Daily screen-time limit of a profile in minutes; 0 means no limit. Shared with paired devices. */
    synchronized int dailyLimit(String profile) { return prefs.getInt("limit_" + profile, 0); }

    /** How watched videos show for a profile: everything, watched ones last, or watched ones hidden. */
    static final int REPEAT_ALL = 0, REPEAT_LAST = 1, REPEAT_HIDE = 2;

    synchronized int repeatMode(String profile) {
        int mode = prefs.getInt("repeat_" + profile, REPEAT_ALL);
        return mode < REPEAT_ALL || mode > REPEAT_HIDE ? REPEAT_ALL : mode;
    }

    synchronized boolean setRepeatMode(String profile, int mode) {
        if (!validProfile(profile) || mode < REPEAT_ALL || mode > REPEAT_HIDE) return false;
        if (repeatMode(profile) == mode) return true;
        prefs.edit().putInt("repeat_" + profile, mode).apply();
        journal("setRepeat", "profile", profile, "mode", Integer.toString(mode));
        return true;
    }

    synchronized boolean setDailyLimit(String profile, int minutes) {
        if (!validProfile(profile) || minutes < 0 || minutes > 600) return false;
        if (dailyLimit(profile) == minutes) return true;
        prefs.edit().putInt("limit_" + profile, minutes).apply();
        journal("setLimit", "profile", profile, "minutes", Integer.toString(minutes));
        return true;
    }

    /** Six-digit code that pairs browsers and phones with this TV; created on first use. */
    synchronized String pairingCode() {
        String code = prefs.getString("pairing_code", "");
        if (code.matches("[0-9]{6}")) return code;
        return newPairingCode();
    }

    /** Issues a new pairing code; devices paired with the old one must enter the new one. */
    synchronized String newPairingCode() {
        String code = String.format(java.util.Locale.ROOT, "%06d", new SecureRandom().nextInt(1_000_000));
        prefs.edit().putString("pairing_code", code).apply();
        return code;
    }

    boolean checkPin(String pin) {
        String salt = prefs.getString("pin_salt", "");
        return prefs.getString("pin_hash", "").equals(hash(pin, salt));
    }

    void setPin(String pin) {
        byte[] saltBytes = new byte[16];
        new SecureRandom().nextBytes(saltBytes);
        String salt = Base64.getEncoder().encodeToString(saltBytes);
        prefs.edit().putString("pin_salt", salt).putString("pin_hash", hash(pin, salt)).apply();
    }

    private void save(String profile, List<Video> videos) {
        JSONArray values = new JSONArray();
        for (Video video : videos) {
            JSONObject item = new JSONObject();
            try {
                item.put("id", video.id);
                item.put("title", video.title);
                if (!video.categoryId.isEmpty()) item.put("category", video.categoryId);
                values.put(item);
            } catch (JSONException ignored) { }
        }
        prefs.edit().putString("videos_" + profile, values.toString()).apply();
    }

    private void saveCategories(String profile, List<Category> categories) {
        JSONArray values = new JSONArray();
        for (Category category : categories) {
            try { values.put(new JSONObject().put("id", category.id).put("title", category.title)
                    .put("color", category.color).put("emoji", category.emoji)); }
            catch (JSONException ignored) { }
        }
        prefs.edit().putString("categories_" + profile, values.toString()).apply();
    }

    private void saveChannels(String profile, List<Channel> channels) {
        JSONArray values = new JSONArray();
        for (Channel channel : channels) {
            JSONObject item = new JSONObject();
            try {
                item.put("id", channel.id);
                item.put("title", channel.title);
                values.put(item);
            } catch (JSONException ignored) { }
        }
        prefs.edit().putString("channels_" + profile, values.toString()).apply();
    }


    // ---- Household sync: the TV is the hub, tablets and phones paired with it keep a copy. ----

    private static VideoStore instance;
    private boolean replaying;

    /** The one store of this process, so every screen, the share dialog and sync see the same data. */
    static synchronized VideoStore get(Context context) {
        if (instance == null) instance = new VideoStore(context.getApplicationContext());
        return instance;
    }

    /** TV address (http://ip:port) this device syncs with, or "" when it is not paired (and on the TV). */
    synchronized String syncOrigin() { return prefs.getString("sync_origin", ""); }

    synchronized String syncCode() { return prefs.getString("sync_code", ""); }

    synchronized long lastSync() { return prefs.getLong("sync_last", 0); }

    synchronized void markSynced() { prefs.edit().putLong("sync_last", System.currentTimeMillis()).apply(); }

    /**
     * Pairs this device with the TV. Everything already here is queued once, so the first sync merges
     * this device's profiles and videos into the TV instead of losing them.
     */
    synchronized void startSync(String origin, String code) {
        boolean first = syncOrigin().isEmpty();
        prefs.edit().putString("sync_origin", origin).putString("sync_code", code).apply();
        if (first) {
            JSONArray ops = new JSONArray();
            try {
                for (Profile profile : profiles()) {
                    if (profile.custom) ops.put(op("addProfile").put("id", profile.id).put("name", profile.name)
                            .put("emoji", profile.emoji).put("color", profile.color));
                    for (Category category : categories(profile.id))
                        ops.put(op("addCategory").put("profile", profile.id).put("id", category.id).put("title", category.title)
                                .put("emoji", category.emoji).put("color", category.color));
                    for (Video video : videos(profile.id)) {
                        ops.put(op("addVideo").put("profile", profile.id).put("id", video.id).put("title", video.title));
                        if (!video.categoryId.isEmpty())
                            ops.put(op("moveVideo").put("profile", profile.id).put("id", video.id).put("category", video.categoryId));
                    }
                    for (Channel channel : channels(profile.id))
                        ops.put(op("addChannel").put("profile", profile.id).put("id", channel.id).put("title", channel.title));
                    if (dailyLimit(profile.id) > 0)
                        ops.put(op("setLimit").put("profile", profile.id).put("minutes", Integer.toString(dailyLimit(profile.id))));
                    if (repeatMode(profile.id) != REPEAT_ALL)
                        ops.put(op("setRepeat").put("profile", profile.id).put("mode", Integer.toString(repeatMode(profile.id))));
                    for (String removed : prefs.getStringSet("removed_builtin_" + profile.id, java.util.Collections.emptySet()))
                        ops.put(op("removeBuiltIn").put("profile", profile.id).put("id", removed));
                }
            } catch (JSONException impossible) { return; }
            prefs.edit().putString("sync_ops", ops.toString()).apply();
        }
    }

    synchronized void updateSyncOrigin(String origin) { prefs.edit().putString("sync_origin", origin).apply(); }

    synchronized void stopSync() {
        prefs.edit().remove("sync_origin").remove("sync_code").remove("sync_ops").remove("sync_last").apply();
    }

    /** Changes made on this device that the TV has not received yet. */
    synchronized JSONArray pendingOps() {
        try { return new JSONArray(prefs.getString("sync_ops", "[]")); }
        catch (JSONException broken) { return new JSONArray(); }
    }

    /** Forgets the first {@code count} queued changes after the TV accepted them. */
    synchronized void dropOps(int count) {
        JSONArray all = pendingOps(), rest = new JSONArray();
        for (int i = count; i < all.length(); i++) rest.put(all.opt(i));
        prefs.edit().putString("sync_ops", rest.toString()).apply();
    }

    private static JSONObject op(String name) throws JSONException { return new JSONObject().put("op", name); }

    /** Records a local change for the TV (only on a paired device, never while applying the TV's state). */
    private void journal(JSONObject change) {
        if (replaying || prefs.getString("sync_origin", "").isEmpty()) return;
        JSONArray ops = pendingOps();
        ops.put(change);
        prefs.edit().putString("sync_ops", ops.toString()).apply();
        if (appContext != null) LibrarySync.soon(appContext);
    }

    private void journal(String name, String... keyValues) {
        try {
            JSONObject change = op(name);
            for (int i = 0; i + 1 < keyValues.length; i += 2) change.put(keyValues[i], keyValues[i + 1]);
            journal(change);
        } catch (JSONException ignored) { }
    }

    /** Everything that is shared between devices: profiles, videos, channels, categories. */
    synchronized JSONObject exportLibrary() {
        JSONObject result = new JSONObject();
        try {
            JSONArray custom = new JSONArray();
            JSONObject library = new JSONObject();
            for (Profile profile : profiles()) {
                if (profile.custom) custom.put(profile.toJson());
                library.put(profile.id, new JSONObject()
                        .put("videos", new JSONArray(prefs.getString("videos_" + profile.id, "[]")))
                        .put("channels", new JSONArray(prefs.getString("channels_" + profile.id, "[]")))
                        .put("categories", new JSONArray(prefs.getString("categories_" + profile.id, "[]")))
                        .put("removedBuiltin", new JSONArray(prefs.getStringSet("removed_builtin_" + profile.id,
                                java.util.Collections.emptySet())))
                        .put("limit", prefs.getInt("limit_" + profile.id, 0))
                        .put("repeat", repeatMode(profile.id)));
            }
            result.put("profiles", custom).put("library", library);
        } catch (JSONException ignored) { }
        return result;
    }

    /**
     * Replaces the shared data with the TV's state, then re-applies changes made here meanwhile (they
     * are still queued and reach the TV on the next sync). Returns whether anything visible changed.
     */
    synchronized boolean importLibrary(JSONObject state) throws JSONException {
        String before = exportLibrary().toString();
        JSONArray custom = state.getJSONArray("profiles");
        JSONObject library = state.getJSONObject("library");
        java.util.Set<String> keep = new java.util.HashSet<>();
        JSONArray profilesOut = new JSONArray();
        for (int i = 0; i < custom.length(); i++) {
            JSONObject profile = custom.getJSONObject(i);
            String id = profile.getString("id");
            if (!id.matches("p[0-9a-f]{12}")) continue;
            keep.add(id);
            profilesOut.put(new JSONObject().put("id", id).put("name", limit(profile.optString("name", "Profil"), 30))
                    .put("emoji", limit(profile.optString("emoji", "⭐"), 8)).put("color", profile.optInt("color", PROFILE_COLORS[0])));
        }
        SharedPreferences.Editor edit = prefs.edit();
        for (Profile profile : profiles())
            if (profile.custom && !keep.contains(profile.id))
                edit.remove("videos_" + profile.id).remove("channels_" + profile.id)
                        .remove("categories_" + profile.id).remove("removed_builtin_" + profile.id).remove("limit_" + profile.id)
                        .remove("repeat_" + profile.id);
        edit.putString("custom_profiles", profilesOut.toString());
        java.util.List<String> ids = new ArrayList<>(keep);
        ids.add(MATYSEK); ids.add(FILIPEK); ids.add(HUDBA);
        for (String id : ids) {
            JSONObject data = library.optJSONObject(id);
            if (data == null) data = new JSONObject();
            edit.putString("videos_" + id, data.optJSONArray("videos") == null ? "[]" : data.getJSONArray("videos").toString());
            edit.putString("channels_" + id, data.optJSONArray("channels") == null ? "[]" : data.getJSONArray("channels").toString());
            edit.putString("categories_" + id, data.optJSONArray("categories") == null ? "[]" : data.getJSONArray("categories").toString());
            java.util.Set<String> removed = new java.util.HashSet<>();
            JSONArray removedJson = data.optJSONArray("removedBuiltin");
            for (int i = 0; removedJson != null && i < removedJson.length(); i++) removed.add(removedJson.getString(i));
            edit.putStringSet("removed_builtin_" + id, removed);
            int limit = data.optInt("limit", 0);
            edit.putInt("limit_" + id, limit < 0 || limit > 600 ? 0 : limit);
            int repeat = data.optInt("repeat", REPEAT_ALL);
            edit.putInt("repeat_" + id, repeat < REPEAT_ALL || repeat > REPEAT_HIDE ? REPEAT_ALL : repeat);
        }
        edit.commit();
        JSONArray local = pendingOps();
        replaying = true;
        try { for (int i = 0; i < local.length(); i++) apply(local.optJSONObject(i)); }
        finally { replaying = false; }
        return !before.equals(exportLibrary().toString());
    }

    private static String limit(String value, int max) { return value.length() > max ? value.substring(0, max) : value; }

    /** Applies one change sent by a paired device (on the TV) or replayed locally. Unknown changes are ignored. */
    synchronized boolean apply(JSONObject change) {
        if (change == null) return false;
        String profile = change.optString("profile"), id = change.optString("id"), title = change.optString("title");
        switch (change.optString("op")) {
            case "addProfile": {
                String name = change.optString("name").trim();
                if (!id.matches("p[0-9a-f]{12}") || name.isEmpty() || name.length() > 30) return false;
                if (profile(id) != null) return true;
                JSONArray values = new JSONArray();
                try {
                    for (Profile existing : profiles()) if (existing.custom) values.put(existing.toJson());
                    values.put(new Profile(id, name, limit(change.optString("emoji", "⭐"), 8),
                            change.optInt("color", PROFILE_COLORS[0]), true).toJson());
                } catch (JSONException impossible) { return false; }
                prefs.edit().putString("custom_profiles", values.toString()).apply();
                return true;
            }
            case "removeProfile": return removeProfile(id);
            case "addVideo": return id.matches("[A-Za-z0-9_-]{11}") && addVideo(profile, id, limit(title, 180));
            case "removeVideo": removeVideo(profile, id); return true;
            case "addChannel": return addChannel(profile, id, limit(title, 180));
            case "removeChannel": removeChannel(profile, id); return true;
            case "removeBuiltIn":
                if (!validProfile(profile) || !id.matches("UC[A-Za-z0-9_-]{22}")) return false;
                removeBuiltIn(profile, id); return true;
            case "addCategory": {
                if (!validProfile(profile) || !id.matches("[0-9a-fA-F-]{36}") || title.trim().isEmpty()) return false;
                List<Category> current = categories(profile);
                for (Category category : current) if (category.id.equals(id)) return true;
                current.add(new Category(id, limit(title.trim(), 60), validColor(change.optInt("color", TAB_COLORS[current.size() % TAB_COLORS.length])),
                        validTabEmoji(change.optString("emoji", TAB_EMOJI[0]))));
                saveCategories(profile, current);
                return true;
            }
            case "moveVideo": return moveVideo(profile, id, change.optString("category"));
            case "editCategory":
                return editCategory(profile, id, limit(title, 60), change.optString("emoji", TAB_EMOJI[0]), change.optInt("color", TAB_COLORS[0]));
            case "setRepeat": {
                int mode;
                try { mode = Integer.parseInt(change.optString("mode")); } catch (NumberFormatException invalid) { return false; }
                return setRepeatMode(profile, mode);
            }
            case "setLimit": {
                int minutes;
                try { minutes = Integer.parseInt(change.optString("minutes")); } catch (NumberFormatException invalid) { return false; }
                return setDailyLimit(profile, minutes);
            }
            case "removeCategory": return removeCategory(profile, change.optString("id"));
            default: return false;
        }
    }

    /** První odkaz na video v textu ze Sdílet nebo schránky („Podívej… https://youtu.be/…“). */
    static String findVideoId(String text) {
        if (text == null) return null;
        for (String word : text.trim().split("\\s+")) {
            String id = extractVideoId(word);
            if (id != null && (word.length() == 11 || word.toLowerCase(java.util.Locale.ROOT).contains("youtu"))) return id;
        }
        return null;
    }

    static String extractVideoId(String value) {
        if (value == null) return null;
        String text = value.trim();
        if (text.matches("[A-Za-z0-9_-]{11}")) return text;
        try {
            if (!text.contains("://")) text = "https://" + text;
            java.net.URI uri = new java.net.URI(text);
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getUserInfo() != null || uri.getPort() != -1) return null;
            String host = uri.getHost();
            if (host == null) return null;
            host = host.toLowerCase(java.util.Locale.ROOT);
            String path = uri.getPath(), id = null;
            if ("youtu.be".equals(host) || "www.youtu.be".equals(host)) {
                id = path.startsWith("/") ? path.substring(1) : path;
            } else if ("youtube.com".equals(host) || "www.youtube.com".equals(host)
                    || "m.youtube.com".equals(host) || "music.youtube.com".equals(host)) {
                if ("/watch".equals(path) && uri.getRawQuery() != null) {
                    for (String parameter : uri.getRawQuery().split("&")) {
                        String[] parts = parameter.split("=", 2);
                        if (parts.length == 2 && "v".equals(parts[0])) {
                            id = java.net.URLDecoder.decode(parts[1], "UTF-8"); break;
                        }
                    }
                } else {
                    for (String prefix : new String[]{"/shorts/", "/embed/", "/live/"})
                        if (path.startsWith(prefix)) id = path.substring(prefix.length());
                }
            }
            return id != null && id.matches("[A-Za-z0-9_-]{11}") ? id : null;
        } catch (Exception ignored) { return null; }
    }

    private static String hash(String pin, String salt) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest((salt + pin).getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(bytes);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    static final class Video {
        final String id;
        final String title;
        final String channelId;
        final String categoryId;
        Video(String id, String title) { this(id, title, ""); }
        Video(String id, String title, String channelId) {
            this(id, title, channelId, "");
        }
        Video(String id, String title, String channelId, String categoryId) {
            this.id = id; this.title = title; this.channelId = channelId; this.categoryId = categoryId;
        }
    }

    static final class Profile {
        final String id, name, emoji;
        final int color;
        final boolean custom;
        Profile(String id, String name, String emoji, int color, boolean custom) {
            this.id = id; this.name = name; this.emoji = emoji; this.color = color; this.custom = custom;
        }
        /** Czech dative for messages such as "Video bylo povoleno Matýskovi". */
        String dative() {
            return L.t("do profilu ", "to profile ") + name;
        }
        JSONObject toJson() throws JSONException {
            return new JSONObject().put("id", id).put("name", name).put("emoji", emoji).put("color", color);
        }
    }

    static final class Category {
        final String id, title, emoji;
        final int color;
        Category(String id, String title, int color, String emoji) { this.id = id; this.title = title; this.color = color; this.emoji = emoji; }
    }

    static final class Channel {
        final String id;
        final String title;
        Channel(String id, String title) { this.id = id; this.title = title; }
        String uploadsPlaylist() { return "UU" + id.substring(2); }
    }
}
