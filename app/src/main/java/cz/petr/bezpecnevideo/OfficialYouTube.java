package cz.petr.bezpecnevideo;

import cz.petr.youtube.HttpTransport;
import cz.petr.youtube.Transport;
import cz.petr.youtube.YouTubeDataApi;
import cz.petr.youtube.YouTubeException;

/** The app's single entry point to the official YouTube interfaces, with Czech error messages. */
final class OfficialYouTube {
    static final Transport TRANSPORT = new HttpTransport("BezpecneVideo-TV");

    private OfficialYouTube() { }

    static YouTubeDataApi api(String key) { return new YouTubeDataApi(key, TRANSPORT); }

    static boolean keyProblem(Exception error) {
        return error instanceof YouTubeException && (((YouTubeException) error).reason == YouTubeException.Reason.MISSING_KEY
                || ((YouTubeException) error).reason == YouTubeException.Reason.INVALID_KEY);
    }

    static String explain(Exception error) {
        if (!(error instanceof YouTubeException)) return "Nepodařilo se spojit s YouTube. Zkontrolujte internet.";
        switch (((YouTubeException) error).reason) {
            case MISSING_KEY: return "Chybí YouTube API klíč. Bez něj nejde vyhledávat.";
            case INVALID_KEY: return "YouTube API klíč nefunguje. Zkontrolujte ho a zapnutí YouTube Data API v3 v Google Cloud.";
            case QUOTA_EXCEEDED: return "Dnešní limit YouTube API je vyčerpaný. Zkuste to zítra.";
            case NOT_FOUND: return "Na YouTube nebylo nic nalezeno.";
            default: return "Nepodařilo se spojit s YouTube. Zkontrolujte internet.";
        }
    }
}
