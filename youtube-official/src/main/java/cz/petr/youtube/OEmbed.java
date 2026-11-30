package cz.petr.youtube;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.regex.Pattern;

/** Title and author of one video through YouTube's public oEmbed endpoint (no API key needed). */
public final class OEmbed {
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");

    public static final class Info {
        public final String title, author;
        Info(String title, String author) { this.title = title; this.author = author; }
    }

    private OEmbed() { }

    public static Info lookup(String videoId, Transport transport) throws YouTubeException {
        if (videoId == null || !VIDEO_ID.matcher(videoId).matches())
            throw new YouTubeException(YouTubeException.Reason.NOT_FOUND, "Invalid video id");
        Transport.Response response;
        try {
            response = transport.get("https://www.youtube.com/oembed?format=json&url="
                    + Text.encode("https://www.youtube.com/watch?v=" + videoId));
        } catch (IOException error) {
            throw new YouTubeException(YouTubeException.Reason.UNAVAILABLE, "YouTube is not reachable", error);
        }
        if (response.status == 401 || response.status == 403 || response.status == 404)
            throw new YouTubeException(YouTubeException.Reason.NOT_FOUND, "Video is private, removed or not embeddable");
        if (response.status != 200) throw new YouTubeException(YouTubeException.Reason.UNAVAILABLE, "HTTP " + response.status);
        try {
            JSONObject data = new JSONObject(response.body);
            return new Info(limit(data.getString("title")), limit(data.optString("author_name")));
        } catch (JSONException error) {
            throw new YouTubeException(YouTubeException.Reason.UNAVAILABLE, "Invalid response", error);
        }
    }

    private static String limit(String value) { return value.length() > 180 ? value.substring(0, 180) : value; }
}
