package cz.petr.bezpecnevideo;

import cz.petr.youtube.OEmbed;
import org.json.JSONObject;

/** Title and author for a pasted video link, through YouTube's public oEmbed endpoint. */
final class YouTubePreview {
    private static final cz.petr.youtube.Transport TRANSPORT = new cz.petr.youtube.HttpTransport("BezpecneVideo-TV");

    private YouTubePreview() { }

    /** YouTube answered that this video cannot be played in other apps (unlike a network problem). */
    static boolean unplayable(Exception error) {
        return error instanceof cz.petr.youtube.YouTubeException
                && ((cz.petr.youtube.YouTubeException) error).reason == cz.petr.youtube.YouTubeException.Reason.NOT_FOUND;
    }

    static String unplayableWarning() {
        return L.t("Tohle video v aplikaci nepůjde přehrát. Autor zakázal přehrávání mimo YouTube, nebo je video soukromé či smazané.",
                "This video will not play in the app. Its author does not allow playback outside YouTube, or it is private or deleted.");
    }

    static JSONObject lookup(String id) throws Exception {
        // Always contact YouTube; never fetch a URL supplied by the phone.
        OEmbed.Info info = OEmbed.lookup(id, TRANSPORT);
        return new JSONObject().put("title", info.title).put("author", info.author);
    }
}
