package cz.petr.bezpecnevideo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The whole public "Videos" tab of a channel without an API key, page by page (about 30 videos),
 * through the same internal interface the YouTube web page uses while scrolling.
 * Not an official API: when YouTube changes it, callers fall back to the short RSS list.
 */
final class ChannelBrowse {
    private static final String URL_BROWSE = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false";
    private static final String CLIENT_VERSION = "2.20251201.01.00";
    /** Selects the channel's "Videos" tab (newest first). */
    private static final String VIDEOS_TAB = "EgZ2aWRlb3PyBgQKAjoA";
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern CHANNEL_ID = Pattern.compile("UC[A-Za-z0-9_-]{22}");

    private ChannelBrowse() { }

    static final class Result {
        final List<String[]> videos; // {id, title}
        final String next;
        Result(List<String[]> videos, String next) { this.videos = videos; this.next = next == null ? "" : next; }
    }

    /** First page for an empty token, otherwise the page after it. */
    static Result load(String channelId, String token) throws IOException, JSONException {
        if (!CHANNEL_ID.matcher(channelId).matches()) throw new IOException("Neplatný kanál");
        JSONObject client = new JSONObject().put("clientName", "WEB").put("clientVersion", CLIENT_VERSION)
                .put("hl", "cs").put("gl", "CZ");
        JSONObject body = new JSONObject().put("context", new JSONObject().put("client", client));
        if (token.isEmpty()) body.put("browseId", channelId).put("params", VIDEOS_TAB);
        else body.put("continuation", token);
        return parse(new JSONObject(post(body.toString())));
    }

    /** Videos and the next-page token from a browse response (first page or continuation). */
    static Result parse(JSONObject response) {
        List<String[]> videos = new ArrayList<>();
        String[] next = {""};
        // Only the grid itself: side panels carry their own, unrelated continuation tokens.
        walk(response.opt("contents"), videos, next);
        walk(response.opt("onResponseReceivedActions"), videos, next);
        return new Result(videos, next[0]);
    }

    private static void walk(Object node, List<String[]> videos, String[] next) {
        if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) walk(array.opt(i), videos, next);
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject object = (JSONObject) node;
        JSONObject lockup = object.optJSONObject("lockupViewModel");
        if (lockup != null && "LOCKUP_CONTENT_TYPE_VIDEO".equals(lockup.optString("contentType"))) {
            String id = lockup.optString("contentId");
            JSONObject meta = lockup.optJSONObject("metadata");
            JSONObject inner = meta == null ? null : meta.optJSONObject("lockupMetadataViewModel");
            JSONObject title = inner == null ? null : inner.optJSONObject("title");
            add(videos, id, title == null ? "" : title.optString("content"));
            return;
        }
        JSONObject renderer = object.optJSONObject("videoRenderer");
        if (renderer != null) {
            add(videos, renderer.optString("videoId"), text(renderer.optJSONObject("title")));
            return;
        }
        JSONObject more = object.optJSONObject("continuationItemRenderer");
        if (more != null) {
            JSONObject endpoint = more.optJSONObject("continuationEndpoint");
            JSONObject command = endpoint == null ? null : endpoint.optJSONObject("continuationCommand");
            if (command != null && !command.optString("token").isEmpty()) next[0] = command.optString("token");
            return;
        }
        for (java.util.Iterator<String> keys = object.keys(); keys.hasNext(); ) walk(object.opt(keys.next()), videos, next);
    }

    private static void add(List<String[]> videos, String id, String title) {
        if (!VIDEO_ID.matcher(id).matches()) return;
        for (String[] video : videos) if (video[0].equals(id)) return;
        videos.add(new String[]{id, title == null || title.isEmpty() ? "Video" : title});
    }

    private static String text(JSONObject title) {
        if (title == null) return "";
        if (title.has("simpleText")) return title.optString("simpleText");
        JSONArray runs = title.optJSONArray("runs");
        StringBuilder out = new StringBuilder();
        for (int i = 0; runs != null && i < runs.length(); i++) {
            JSONObject run = runs.optJSONObject(i);
            if (run != null) out.append(run.optString("text"));
        }
        return out.toString();
    }

    private static String post(String json) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(URL_BROWSE).openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(20000);
        connection.setInstanceFollowRedirects(false);
        connection.setDoOutput(true);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("User-Agent", "Mozilla/5.0");
        connection.setRequestProperty("Accept-Language", "cs");
        try {
            try (OutputStream out = connection.getOutputStream()) { out.write(json.getBytes(StandardCharsets.UTF_8)); }
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("YouTube " + status);
            try (InputStream source = connection.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[16384];
                int count;
                while ((count = source.read(buffer)) >= 0) {
                    bytes.write(buffer, 0, count);
                    if (bytes.size() > MAX_BYTES) throw new IOException("Odpověď je příliš velká");
                }
                return bytes.toString(StandardCharsets.UTF_8.name());
            }
        } finally {
            connection.disconnect();
        }
    }
}
