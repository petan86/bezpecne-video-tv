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

    /** Emoji offered when a parent creates a new profile on the TV. */
    static final String[] PROFILE_EMOJI = {"🐻", "🐱", "🦄", "🐶", "🐼", "🚀", "⚽", "🌸", "🦖", "⭐"};
    private static final int[] PROFILE_COLORS = {
            0xFFE07A2E, 0xFFD94A8C, 0xFF2BA8B8, 0xFF8A6D3B, 0xFF5C6BC0, 0xFFC0392B, 0xFF27AE60, 0xFF7F8C8D};

    private static VideoStore instance;
    private final Context appContext;
    /** True while the TV's state or a paired device's change is applied: such changes are not journaled. */
    private boolean replaying;

    /** The one store of this process, so every screen, the PC page and sync see the same data. */
    static synchronized VideoStore get(Context context) {
        if (instance == null) instance = new VideoStore(context.getApplicationContext());
        return instance;
    }

    private VideoStore(Context context) {
        this(context, context.getSharedPreferences("rodicovska_sprava", Context.MODE_PRIVATE));
    }

    /** Plain JVM tests: a store over in-memory preferences, without Android (no automatic sync). */
    VideoStore(SharedPreferences preferences) { this(null, preferences); }

    private VideoStore(Context context, SharedPreferences preferences) {
        appContext = context;
        prefs = preferences;
        if (!prefs.contains("pin_hash")) setPin(DEFAULT_PIN);
        replaying = true;
        try {
            removeChannel(MATYSEK, BLOCKED_BEAST_BUILDERS_CZ);
            removeChannel(FILIPEK, BLOCKED_BEAST_BUILDERS_CZ);
        } finally { replaying = false; }
    }

    List<Video> videos(String profile) {
        List<Video> result = new ArrayList<>();
        try {
            JSONArray values = new JSONArray(prefs.getString("videos_" + profile, "[]"));
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.getJSONObject(i);
                result.add(new Video(item.getString("id"), item.optString("title", "Povolené video"), "",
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

    /** All profiles in display order: the three original ones first, then profiles the parent created. */
    List<Profile> profiles() {
        List<Profile> result = new ArrayList<>();
        result.add(new Profile(MATYSEK, "Matýsek", "🦊", 0xFF367BF5, false));
        result.add(new Profile(FILIPEK, "Filípek", "🐸", 0xFF22A06B, false));
        result.add(new Profile(HUDBA, "Hudba", "🎵", 0xFF8E44D2, false));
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
            Profile created = profile(id.toString());
            journal(op("addProfile").put("id", created.id).put("name", created.name)
                    .put("emoji", created.emoji).put("color", created.color));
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
                .remove("removed_builtin_" + id).remove("blocked_videos_" + id).apply();
        journal("removeProfile", "id", id);
        return true;
    }

    synchronized boolean addVideo(String profile, String url, String title) {
        if (!validProfile(profile)) return false;
        String id = extractVideoId(url);
        if (id == null) return false;
        // Allowing a video explicitly undoes an earlier hiding.
        unblockVideo(profile, id);
        List<Video> current = videos(profile);
        for (Video video : current) if (video.id.equals(id)) return true;
        String clean = title.trim().isEmpty() ? "Povolené video" : title.trim();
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

    /** Videos the parent hid for this profile, e.g. one unwanted video of an otherwise allowed channel. */
    List<Video> blockedVideos(String profile) {
        List<Video> result = new ArrayList<>();
        try {
            JSONArray values = new JSONArray(prefs.getString("blocked_videos_" + profile, "[]"));
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.getJSONObject(i);
                result.add(new Video(item.getString("id"), item.optString("title", "Skryté video"), item.optString("channel", "")));
            }
        } catch (JSONException ignored) { }
        return result;
    }

    boolean isVideoBlocked(String profile, String id) {
        if (profile == null || id == null) return false;
        for (Video video : blockedVideos(profile)) if (video.id.equals(id)) return true;
        return false;
    }

    /** Hides one video from the profile; it is also removed from the profile's individually allowed videos. */
    synchronized boolean blockVideo(String profile, Video video) {
        if (!validProfile(profile) || video == null || !video.id.matches("[A-Za-z0-9_-]{11}")) return false;
        removeVideo(profile, video.id);
        List<Video> current = blockedVideos(profile);
        for (Video blocked : current) if (blocked.id.equals(video.id)) return true;
        current.add(video);
        saveBlocked(profile, current);
        journal("blockVideo", "profile", profile, "id", video.id, "title", video.title,
                "channel", video.channelId == null ? "" : video.channelId);
        return true;
    }

    synchronized void unblockVideo(String profile, String id) {
        List<Video> current = blockedVideos(profile);
        if (!current.removeIf(video -> video.id.equals(id))) return;
        saveBlocked(profile, current);
        journal("unblockVideo", "profile", profile, "id", id);
    }

    private void saveBlocked(String profile, List<Video> videos) {
        JSONArray values = new JSONArray();
        for (Video video : videos) {
            try {
                JSONObject item = new JSONObject().put("id", video.id).put("title", video.title);
                if (video.channelId != null && !video.channelId.isEmpty()) item.put("channel", video.channelId);
                values.put(item);
            } catch (JSONException ignored) { }
        }
        prefs.edit().putString("blocked_videos_" + profile, values.toString()).apply();
    }

    List<Category> categories(String profile) {
        List<Category> result = new ArrayList<>();
        try {
            JSONArray values = new JSONArray(prefs.getString("categories_" + profile, "[]"));
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.getJSONObject(i);
                result.add(new Category(item.getString("id"), item.getString("title")));
            }
        } catch (JSONException ignored) { }
        return result;
    }

    synchronized String addCategory(String profile, String title) {
        return addCategory(profile, java.util.UUID.randomUUID().toString(), title);
    }

    /** With the id given, so a category created on one device keeps its id on the others. */
    private String addCategory(String profile, String id, String title) {
        if (!validProfile(profile) || title == null || title.trim().isEmpty() || title.trim().length() > 60) return null;
        if (id == null || !id.matches("[0-9a-fA-F-]{36}")) return null;
        List<Category> current = categories(profile);
        for (Category category : current) if (category.id.equals(id)) return id;
        current.add(new Category(id, title.trim()));
        saveCategories(profile, current);
        journal("addCategory", "profile", profile, "id", id, "title", title.trim());
        return id;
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
        journal("removeCategory", "profile", profile, "id", categoryId);
        List<Video> videos = videos(profile);
        List<Video> changed = new ArrayList<>();
        for (Video video : videos) changed.add(categoryId.equals(video.categoryId)
                ? new Video(video.id, video.title, video.channelId, "") : video);
        save(profile, changed);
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
        String clean = title == null || title.trim().isEmpty() ? "Povolený kanál" : title.trim();
        if (removed.remove(channelId)) {
            prefs.edit().putStringSet("removed_builtin_" + profile, removed).apply();
            journal("addChannel", "profile", profile, "id", channelId, "title", clean);
        }
        List<Channel> current = channels(profile);
        for (Channel channel : current) if (channel.id.equals(channelId)) return true;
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

    synchronized boolean checkPin(String pin) {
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
            try { values.put(new JSONObject().put("id", category.id).put("title", category.title)); }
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


    // ---- Sync between devices: the TV is the hub, paired tablets and phones keep a copy. ----

    /** TV address (http://ip:port) this device syncs with, or "" when it is not paired. */
    synchronized String syncOrigin() { return prefs.getString("sync_origin", ""); }

    synchronized String syncKey() { return prefs.getString("sync_key", ""); }

    synchronized long lastSync() { return prefs.getLong("sync_last", 0); }

    synchronized void markSynced() { prefs.edit().putLong("sync_last", System.currentTimeMillis()).apply(); }

    synchronized void updateSyncOrigin(String origin) { prefs.edit().putString("sync_origin", origin).apply(); }

    /**
     * Pairs this device with the TV. Everything already here is queued once, so the first sync merges
     * this device's profiles and videos into the TV instead of losing them.
     */
    synchronized void startSync(String origin, String key) {
        boolean first = syncOrigin().isEmpty();
        prefs.edit().putString("sync_origin", origin).putString("sync_key", key).apply();
        if (!first) return;
        JSONArray ops = new JSONArray();
        try {
            for (Profile profile : profiles()) {
                if (profile.custom) ops.put(op("addProfile").put("id", profile.id).put("name", profile.name)
                        .put("emoji", profile.emoji).put("color", profile.color));
                for (Category category : categories(profile.id))
                    ops.put(op("addCategory").put("profile", profile.id).put("id", category.id).put("title", category.title));
                for (Video video : videos(profile.id)) {
                    ops.put(op("addVideo").put("profile", profile.id).put("id", video.id).put("title", video.title));
                    if (!video.categoryId.isEmpty())
                        ops.put(op("moveVideo").put("profile", profile.id).put("id", video.id).put("category", video.categoryId));
                }
                for (Channel channel : channels(profile.id))
                    ops.put(op("addChannel").put("profile", profile.id).put("id", channel.id).put("title", channel.title));
                for (String removed : prefs.getStringSet("removed_builtin_" + profile.id, java.util.Collections.emptySet()))
                    ops.put(op("removeBuiltIn").put("profile", profile.id).put("id", removed));
                for (Video video : blockedVideos(profile.id))
                    ops.put(op("blockVideo").put("profile", profile.id).put("id", video.id).put("title", video.title)
                            .put("channel", video.channelId == null ? "" : video.channelId));
            }
        } catch (JSONException impossible) { return; }
        prefs.edit().putString("sync_ops", ops.toString()).apply();
    }

    synchronized void stopSync() {
        prefs.edit().remove("sync_origin").remove("sync_key").remove("sync_ops").remove("sync_last").apply();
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

    /** Everything shared between devices: custom profiles and each profile's videos, channels, categories. */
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
                        .put("blocked", new JSONArray(prefs.getString("blocked_videos_" + profile.id, "[]")))
                        .put("removedBuiltin", new JSONArray(new java.util.TreeSet<>(prefs.getStringSet(
                                "removed_builtin_" + profile.id, java.util.Collections.emptySet())))));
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
            if (!id.matches("p[0-9a-f]{12}") || !keep.add(id)) continue;
            profilesOut.put(new JSONObject().put("id", id).put("name", limit(profile.optString("name", "Profil"), 30))
                    .put("emoji", limit(profile.optString("emoji", "⭐"), 8)).put("color", profile.optInt("color", PROFILE_COLORS[0])));
        }
        SharedPreferences.Editor edit = prefs.edit();
        for (Profile profile : profiles())
            if (profile.custom && !keep.contains(profile.id))
                edit.remove("videos_" + profile.id).remove("channels_" + profile.id).remove("categories_" + profile.id)
                        .remove("removed_builtin_" + profile.id).remove("blocked_videos_" + profile.id);
        edit.putString("custom_profiles", profilesOut.toString());
        List<String> ids = new ArrayList<>(keep);
        ids.add(MATYSEK); ids.add(FILIPEK); ids.add(HUDBA);
        for (String id : ids) {
            JSONObject data = library.optJSONObject(id);
            if (data == null) data = new JSONObject();
            edit.putString("videos_" + id, array(data, "videos"));
            edit.putString("channels_" + id, array(data, "channels"));
            edit.putString("categories_" + id, array(data, "categories"));
            edit.putString("blocked_videos_" + id, array(data, "blocked"));
            java.util.Set<String> removed = new java.util.HashSet<>();
            JSONArray removedJson = data.optJSONArray("removedBuiltin");
            for (int i = 0; removedJson != null && i < removedJson.length(); i++) removed.add(removedJson.getString(i));
            edit.putStringSet("removed_builtin_" + id, removed);
        }
        edit.commit();
        JSONArray local = pendingOps();
        replaying = true;
        try { for (int i = 0; i < local.length(); i++) apply(local.optJSONObject(i)); }
        finally { replaying = false; }
        return !before.equals(exportLibrary().toString());
    }

    private static String array(JSONObject data, String key) {
        JSONArray value = data.optJSONArray(key);
        return value == null ? "[]" : value.toString();
    }

    private static String limit(String value, int max) { return value.length() > max ? value.substring(0, max) : value; }

    /** Applies one change from a paired device (on the TV) or replays a local one. Unknown changes are ignored. */
    synchronized boolean apply(JSONObject change) {
        if (change == null) return false;
        String profile = change.optString("profile"), id = change.optString("id"), title = limit(change.optString("title"), 180);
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
            case "addVideo": return id.matches("[A-Za-z0-9_-]{11}") && addVideo(profile, id, title);
            case "removeVideo": removeVideo(profile, id); return true;
            case "addChannel": return addChannel(profile, id, title);
            case "removeChannel": removeChannel(profile, id); return true;
            case "removeBuiltIn":
                if (!validProfile(profile) || !id.matches("UC[A-Za-z0-9_-]{22}")) return false;
                removeBuiltIn(profile, id); return true;
            case "addCategory": return addCategory(profile, id, title) != null;
            case "moveVideo": return moveVideo(profile, id, change.optString("category"));
            case "removeCategory": removeCategory(profile, id); return true;
            case "blockVideo": {
                String channel = change.optString("channel");
                return blockVideo(profile, new Video(id, title.isEmpty() ? "Skryté video" : title,
                        channel.matches("UC[A-Za-z0-9_-]{22}") ? channel : ""));
            }
            case "unblockVideo": unblockVideo(profile, id); return true;
            default: return false;
        }
    }

    // ---- On the TV: devices paired with it, each with its own key. ----

    /** Creates a key for a newly paired device (the parent PIN was checked by the caller). */
    synchronized String addSyncDevice(String name) {
        byte[] random = new byte[24];
        new SecureRandom().nextBytes(random);
        String key = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        try {
            JSONArray devices = new JSONArray(prefs.getString("sync_devices", "[]"));
            devices.put(new JSONObject().put("key", key).put("name", limit(name == null ? "" : name.trim(), 60))
                    .put("since", System.currentTimeMillis()));
            prefs.edit().putString("sync_devices", devices.toString()).apply();
        } catch (JSONException impossible) { return null; }
        return key;
    }

    synchronized boolean isSyncDevice(String key) {
        if (key == null || key.isEmpty()) return false;
        byte[] given = key.getBytes(StandardCharsets.UTF_8);
        boolean found = false;
        try {
            JSONArray devices = new JSONArray(prefs.getString("sync_devices", "[]"));
            for (int i = 0; i < devices.length(); i++)
                found |= MessageDigest.isEqual(given, devices.getJSONObject(i).optString("key").getBytes(StandardCharsets.UTF_8));
        } catch (JSONException ignored) { }
        return found;
    }

    synchronized int syncDeviceCount() {
        try { return new JSONArray(prefs.getString("sync_devices", "[]")).length(); }
        catch (JSONException broken) { return 0; }
    }

    /** Disconnects every paired device; they have to pair again with the PIN. */
    synchronized void removeSyncDevices() { prefs.edit().remove("sync_devices").apply(); }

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
            if (MATYSEK.equals(id)) return "Matýskovi";
            if (FILIPEK.equals(id)) return "Filípkovi";
            if (HUDBA.equals(id)) return "do Hudby";
            return "do profilu " + name;
        }
        JSONObject toJson() throws JSONException {
            return new JSONObject().put("id", id).put("name", name).put("emoji", emoji).put("color", color);
        }
    }

    static final class Category {
        final String id, title;
        Category(String id, String title) { this.id = id; this.title = title; }
    }

    static final class Channel {
        final String id;
        final String title;
        Channel(String id, String title) { this.id = id; this.title = title; }
        String uploadsPlaylist() { return "UU" + id.substring(2); }
    }
}
