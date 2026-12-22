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

    VideoStore(Context context) {
        prefs = context.getSharedPreferences("rodicovska_sprava", Context.MODE_PRIVATE);
        if (!prefs.contains("pin_hash")) setPin(DEFAULT_PIN);
        removeChannel(MATYSEK, BLOCKED_BEAST_BUILDERS_CZ);
        removeChannel(FILIPEK, BLOCKED_BEAST_BUILDERS_CZ);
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
        current.add(new Video(id, title.trim().isEmpty() ? "Povolené video" : title.trim()));
        save(profile, current);
        return true;
    }

    synchronized void removeVideo(String profile, String id) {
        List<Video> current = videos(profile);
        current.removeIf(video -> video.id.equals(id));
        save(profile, current);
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
        return true;
    }

    synchronized void unblockVideo(String profile, String id) {
        List<Video> current = blockedVideos(profile);
        if (current.removeIf(video -> video.id.equals(id))) saveBlocked(profile, current);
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
        if (!validProfile(profile) || title == null || title.trim().isEmpty() || title.trim().length() > 60) return null;
        List<Category> current = categories(profile);
        String id = java.util.UUID.randomUUID().toString();
        current.add(new Category(id, title.trim()));
        saveCategories(profile, current);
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
        if (found) save(profile, changed);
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
        if (removed.remove(channelId)) prefs.edit().putStringSet("removed_builtin_" + profile, removed).apply();
        List<Channel> current = channels(profile);
        for (Channel channel : current) if (channel.id.equals(channelId)) return true;
        current.add(new Channel(channelId, title == null || title.trim().isEmpty() ? "Povolený kanál" : title.trim()));
        saveChannels(profile, current);
        return true;
    }

    /** Built-in (code-defined) channels the parent has removed for this profile. */
    boolean isBuiltInRemoved(String profile, String channelId) {
        return prefs.getStringSet("removed_builtin_" + profile, java.util.Collections.emptySet()).contains(channelId);
    }

    void removeBuiltIn(String profile, String channelId) {
        java.util.Set<String> removed = new java.util.HashSet<>(
                prefs.getStringSet("removed_builtin_" + profile, java.util.Collections.emptySet()));
        removed.add(channelId);
        prefs.edit().putStringSet("removed_builtin_" + profile, removed).apply();
    }

    void removeChannel(String profile, String channelId) {
        List<Channel> current = channels(profile);
        current.removeIf(channel -> channel.id.equals(channelId));
        saveChannels(profile, current);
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
