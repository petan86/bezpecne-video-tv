package cz.petr.youtube;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Read-only client for the official YouTube Data API v3 (public data, API key, no user account).
 * Quota cost: search 100 units, every other call 1 unit; the free daily quota is 10 000 units.
 */
public final class YouTubeDataApi {
    private static final String BASE = "https://www.googleapis.com/youtube/v3/";
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern CHANNEL_ID = Pattern.compile("UC[A-Za-z0-9_-]{22}");

    /** YouTube's own SafeSearch filter applied to search results. */
    public enum SafeSearch { STRICT, MODERATE, NONE }

    private final String key;
    private final Transport transport;
    private final Map<String, String> uploadPlaylists = new ConcurrentHashMap<>();
    private String regionCode = "CZ", language = "cs";
    private SafeSearch safeSearch = SafeSearch.STRICT;

    public YouTubeDataApi(String key, Transport transport) {
        this.key = key == null ? "" : key.trim();
        this.transport = transport;
    }

    /** Region (ISO 3166-1) and language (ISO 639-1) used to rank search results. */
    public YouTubeDataApi locale(String regionCode, String language) {
        this.regionCode = regionCode; this.language = language; return this;
    }

    public YouTubeDataApi safeSearch(SafeSearch level) { this.safeSearch = level; return this; }

    public boolean hasKey() { return !key.isEmpty(); }

    /**
     * Searches public videos that may be played in an embedded player, so every result can be
     * played by the official IFrame player.
     */
    public Page<VideoItem> searchVideos(String query, String pageToken, int maxResults) throws YouTubeException {
        JSONObject response = get("search?part=snippet&type=video&videoEmbeddable=true"
                + "&safeSearch=" + safeSearch.name().toLowerCase(java.util.Locale.ROOT)
                + "&maxResults=" + Math.max(1, Math.min(50, maxResults))
                + "&regionCode=" + Text.encode(regionCode) + "&relevanceLanguage=" + Text.encode(language)
                + "&q=" + Text.encode(query) + token(pageToken)
                + "&fields=" + Text.encode("nextPageToken,items(id/videoId,snippet(title,channelId,channelTitle))"));
        List<VideoItem> videos = new ArrayList<>();
        JSONArray items = response.optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            JSONObject id = item.optJSONObject("id"), snippet = item.optJSONObject("snippet");
            if (id == null || snippet == null) continue;
            String videoId = id.optString("videoId");
            if (!VIDEO_ID.matcher(videoId).matches()) continue;
            String channelId = snippet.optString("channelId");
            videos.add(new VideoItem(videoId, Text.unescape(snippet.optString("title", "Video")),
                    CHANNEL_ID.matcher(channelId).matches() ? channelId : "",
                    Text.unescape(snippet.optString("channelTitle"))));
        }
        return new Page<>(videos, response.optString("nextPageToken"));
    }

    /** Public uploads of a channel, newest first, 50 per page. Items owned by another channel are dropped. */
    public Page<VideoItem> channelUploads(String channelId, String pageToken) throws YouTubeException {
        requireChannelId(channelId);
        String playlist = uploadPlaylists.get(channelId);
        if (playlist == null) {
            JSONObject channel = first(get("channels?part=contentDetails&id=" + Text.encode(channelId)
                    + "&fields=" + Text.encode("items/contentDetails/relatedPlaylists/uploads")), "Channel not found");
            JSONObject details = channel.optJSONObject("contentDetails");
            JSONObject related = details == null ? null : details.optJSONObject("relatedPlaylists");
            playlist = related == null ? "" : related.optString("uploads");
            if (playlist.isEmpty()) throw new YouTubeException(YouTubeException.Reason.NOT_FOUND, "Channel has no uploads");
            uploadPlaylists.put(channelId, playlist);
        }
        JSONObject response = get("playlistItems?part=snippet,status&maxResults=50&playlistId=" + Text.encode(playlist)
                + token(pageToken) + "&fields=" + Text.encode("nextPageToken,items(snippet(title,resourceId/videoId,"
                + "videoOwnerChannelId,videoOwnerChannelTitle),status/privacyStatus)"));
        List<VideoItem> videos = new ArrayList<>();
        JSONArray items = response.optJSONArray("items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            JSONObject snippet = item == null ? null : item.optJSONObject("snippet");
            JSONObject status = item == null ? null : item.optJSONObject("status");
            if (snippet == null || status == null || !"public".equals(status.optString("privacyStatus"))) continue;
            if (!channelId.equals(snippet.optString("videoOwnerChannelId"))) continue;
            JSONObject resource = snippet.optJSONObject("resourceId");
            String videoId = resource == null ? "" : resource.optString("videoId");
            if (!VIDEO_ID.matcher(videoId).matches()) continue;
            videos.add(new VideoItem(videoId, snippet.optString("title", "Video"), channelId,
                    snippet.optString("videoOwnerChannelTitle")));
        }
        return new Page<>(videos, response.optString("nextPageToken"));
    }

    /** Name of a channel given by its UC… id. */
    public ChannelItem channel(String channelId) throws YouTubeException {
        requireChannelId(channelId);
        return channelFrom(get("channels?part=snippet&id=" + Text.encode(channelId) + "&fields=" + Text.encode("items(id,snippet/title)")));
    }

    /** Channel for a handle such as "@CrunchLabs" (with or without the @). */
    public ChannelItem channelByHandle(String handle) throws YouTubeException {
        String clean = handle == null ? "" : handle.trim();
        if (!clean.startsWith("@")) clean = "@" + clean;
        if (clean.length() < 2 || clean.length() > 101) throw new YouTubeException(YouTubeException.Reason.NOT_FOUND, "Invalid handle");
        return channelFrom(get("channels?part=snippet&forHandle=" + Text.encode(clean) + "&fields=" + Text.encode("items(id,snippet/title)")));
    }

    /** Channel for a legacy youtube.com/user/NAME link. */
    public ChannelItem channelByUsername(String username) throws YouTubeException {
        return channelFrom(get("channels?part=snippet&forUsername=" + Text.encode(username) + "&fields=" + Text.encode("items(id,snippet/title)")));
    }

    private ChannelItem channelFrom(JSONObject response) throws YouTubeException {
        JSONObject item = first(response, "Channel not found");
        String id = item.optString("id");
        if (!CHANNEL_ID.matcher(id).matches()) throw new YouTubeException(YouTubeException.Reason.NOT_FOUND, "Channel not found");
        JSONObject snippet = item.optJSONObject("snippet");
        return new ChannelItem(id, snippet == null ? "" : snippet.optString("title"));
    }

    private static JSONObject first(JSONObject response, String missing) throws YouTubeException {
        JSONArray items = response.optJSONArray("items");
        JSONObject item = items == null || items.length() == 0 ? null : items.optJSONObject(0);
        if (item == null) throw new YouTubeException(YouTubeException.Reason.NOT_FOUND, missing);
        return item;
    }

    private static void requireChannelId(String channelId) throws YouTubeException {
        if (channelId == null || !CHANNEL_ID.matcher(channelId).matches())
            throw new YouTubeException(YouTubeException.Reason.NOT_FOUND, "Invalid channel id");
    }

    private static String token(String pageToken) {
        return pageToken == null || pageToken.isEmpty() ? "" : "&pageToken=" + Text.encode(pageToken);
    }

    private JSONObject get(String path) throws YouTubeException {
        if (key.isEmpty()) throw new YouTubeException(YouTubeException.Reason.MISSING_KEY, "YouTube Data API key is missing");
        Transport.Response response;
        try { response = transport.get(BASE + path + "&key=" + Text.encode(key)); }
        catch (IOException error) { throw new YouTubeException(YouTubeException.Reason.UNAVAILABLE, "YouTube is not reachable", error); }
        if (response.status == 200) {
            try { return new JSONObject(response.body); }
            catch (JSONException error) { throw new YouTubeException(YouTubeException.Reason.UNAVAILABLE, "Invalid response", error); }
        }
        throw failure(response);
    }

    static YouTubeException failure(Transport.Response response) {
        String reason = "", message = "HTTP " + response.status;
        try {
            JSONObject error = new JSONObject(response.body).optJSONObject("error");
            if (error != null) {
                message = error.optString("message", message);
                JSONArray errors = error.optJSONArray("errors");
                if (errors != null && errors.length() > 0) reason = errors.optJSONObject(0).optString("reason");
            }
        } catch (JSONException | NullPointerException ignored) { }
        if (reason.contains("quota") || reason.contains("dailyLimit") || reason.contains("rateLimit"))
            return new YouTubeException(YouTubeException.Reason.QUOTA_EXCEEDED, message);
        if (response.status == 404) return new YouTubeException(YouTubeException.Reason.NOT_FOUND, message);
        if (response.status == 400 || response.status == 401 || response.status == 403)
            return new YouTubeException(YouTubeException.Reason.INVALID_KEY, message);
        return new YouTubeException(YouTubeException.Reason.UNAVAILABLE, message);
    }
}
