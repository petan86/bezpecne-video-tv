package cz.petr.bezpecnevideo;

import cz.petr.youtube.OEmbed;
import org.json.JSONObject;

/** Title and author for a pasted video link, through YouTube's public oEmbed endpoint. */
final class YouTubePreview {
    private static final cz.petr.youtube.Transport TRANSPORT = new cz.petr.youtube.HttpTransport("BezpecneVideo-TV");

    private YouTubePreview() { }

    static JSONObject lookup(String id) throws Exception {
        // Always contact YouTube; never fetch a URL supplied by the phone.
        OEmbed.Info info = OEmbed.lookup(id, TRANSPORT);
        return new JSONObject().put("title", info.title).put("author", info.author);
    }
}
