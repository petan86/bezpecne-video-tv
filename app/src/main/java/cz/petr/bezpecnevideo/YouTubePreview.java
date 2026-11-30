package cz.petr.bezpecnevideo;

import cz.petr.youtube.OEmbed;
import org.json.JSONObject;

/** Title and author for a pasted video link, through YouTube's public oEmbed endpoint. */
final class YouTubePreview {
    private YouTubePreview() { }

    static JSONObject lookup(String id) throws Exception {
        // Always contact YouTube; never fetch a URL supplied by the phone.
        OEmbed.Info info = OEmbed.lookup(id, OfficialYouTube.TRANSPORT);
        return new JSONObject().put("title", info.title).put("author", info.author);
    }
}
