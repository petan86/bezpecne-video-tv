package cz.petr.youtube;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class YouTubeDataApiTest {
    private static final class Fake implements Transport {
        final List<String> urls = new ArrayList<>();
        final List<Response> answers = new ArrayList<>();
        Fake answer(int status, String body) { answers.add(new Response(status, body)); return this; }
        @Override public Response get(String url) { urls.add(url); return answers.remove(0); }
    }

    @Test public void searchReturnsEmbeddableVideosWithPlainTitles() throws Exception {
        Fake http = new Fake().answer(200, "{\"nextPageToken\":\"NEXT\",\"items\":["
                + "{\"id\":{\"videoId\":\"16LuvR2CARA\"},\"snippet\":{\"title\":\"Tom &amp; Jerry &#39;1&#39;\","
                + "\"channelId\":\"UCzkzjvNIraULEHRBseee5cQ\",\"channelTitle\":\"K&amp;K\"}},"
                + "{\"id\":{\"videoId\":\"<script>\"},\"snippet\":{\"title\":\"bad\"}}]}");
        Page<VideoItem> page = new YouTubeDataApi("KEY", http).searchVideos("tlapková patrola", "", 24);
        assertEquals(1, page.items.size());
        VideoItem video = page.items.get(0);
        assertEquals("16LuvR2CARA", video.id);
        assertEquals("Tom & Jerry '1'", video.title);
        assertEquals("UCzkzjvNIraULEHRBseee5cQ", video.channelId);
        assertEquals("K&K", video.channelTitle);
        assertTrue(page.hasMore());
        String url = http.urls.get(0);
        assertTrue(url.startsWith("https://www.googleapis.com/youtube/v3/search?"));
        assertTrue(url.contains("videoEmbeddable=true"));
        assertTrue(url.contains("type=video"));
        assertTrue(url.contains("safeSearch=strict"));
        assertTrue(url.contains("q=tlapkov%C3%A1+patrola"));
        assertTrue(url.endsWith("&key=KEY"));
    }

    @Test public void nextPageTokenIsSent() throws Exception {
        Fake http = new Fake().answer(200, "{\"items\":[]}");
        Page<VideoItem> page = new YouTubeDataApi("KEY", http).searchVideos("x", "CDIQAA", 24);
        assertTrue(http.urls.get(0).contains("&pageToken=CDIQAA"));
        assertFalse(page.hasMore());
    }

    @Test public void uploadsSkipPrivateAndForeignVideosAndCachePlaylist() throws Exception {
        String channel = "UCzkzjvNIraULEHRBseee5cQ";
        String uploads = "{\"items\":[{\"contentDetails\":{\"relatedPlaylists\":{\"uploads\":\"UUzkzjvNIraULEHRBseee5cQ\"}}}]}";
        String items = "{\"items\":["
                + "{\"snippet\":{\"title\":\"A\",\"resourceId\":{\"videoId\":\"16LuvR2CARA\"},\"videoOwnerChannelId\":\"" + channel + "\"},\"status\":{\"privacyStatus\":\"public\"}},"
                + "{\"snippet\":{\"title\":\"B\",\"resourceId\":{\"videoId\":\"2DGmX8F3cPo\"},\"videoOwnerChannelId\":\"" + channel + "\"},\"status\":{\"privacyStatus\":\"private\"}},"
                + "{\"snippet\":{\"title\":\"C\",\"resourceId\":{\"videoId\":\"aaaaaaaaaaa\"},\"videoOwnerChannelId\":\"UCSVSJ1OCSv5ClFgKFTHIDew\"},\"status\":{\"privacyStatus\":\"public\"}}]}";
        Fake http = new Fake().answer(200, uploads).answer(200, items).answer(200, items);
        YouTubeDataApi api = new YouTubeDataApi("KEY", http);
        assertEquals(1, api.channelUploads(channel, "").items.size());
        api.channelUploads(channel, "");
        assertEquals("channels are looked up once", 3, http.urls.size());
        assertTrue(http.urls.get(2).contains("playlistId=UUzkzjvNIraULEHRBseee5cQ"));
    }

    @Test public void resolvesHandles() throws Exception {
        Fake http = new Fake().answer(200, "{\"items\":[{\"id\":\"UCY1kMZp36IQSyNx_9h4mpCg\",\"snippet\":{\"title\":\"CrunchLabs\"}}]}");
        ChannelItem channel = new YouTubeDataApi("KEY", http).channelByHandle("CrunchLabs");
        assertEquals("UCY1kMZp36IQSyNx_9h4mpCg", channel.id);
        assertEquals("CrunchLabs", channel.title);
        assertTrue(http.urls.get(0).contains("forHandle=%40CrunchLabs"));
    }

    @Test public void unknownChannelIsNotFound() {
        Fake http = new Fake().answer(200, "{\"items\":[]}");
        YouTubeException error = assertThrows(YouTubeException.class,
                () -> new YouTubeDataApi("KEY", http).channelByHandle("@nobody"));
        assertEquals(YouTubeException.Reason.NOT_FOUND, error.reason);
    }

    @Test public void explainsKeyAndQuotaProblems() {
        assertEquals(YouTubeException.Reason.QUOTA_EXCEEDED, reasonFor(403,
                "{\"error\":{\"code\":403,\"message\":\"quota\",\"errors\":[{\"reason\":\"quotaExceeded\"}]}}"));
        assertEquals(YouTubeException.Reason.INVALID_KEY, reasonFor(400,
                "{\"error\":{\"code\":400,\"message\":\"API key not valid\",\"errors\":[{\"reason\":\"badRequest\"}]}}"));
        assertEquals(YouTubeException.Reason.INVALID_KEY, reasonFor(403,
                "{\"error\":{\"errors\":[{\"reason\":\"accessNotConfigured\"}]}}"));
        assertEquals(YouTubeException.Reason.UNAVAILABLE, reasonFor(503, "oops"));
        YouTubeException missing = assertThrows(YouTubeException.class,
                () -> new YouTubeDataApi(" ", new Fake()).searchVideos("x", "", 10));
        assertEquals(YouTubeException.Reason.MISSING_KEY, missing.reason);
    }

    private static YouTubeException.Reason reasonFor(int status, String body) {
        Fake http = new Fake().answer(status, body);
        try { new YouTubeDataApi("KEY", http).searchVideos("x", "", 10); fail(); return null; }
        catch (YouTubeException error) { return error.reason; }
    }

    @Test public void oembedReadsTitleAndRejectsPrivateVideos() throws Exception {
        Fake http = new Fake().answer(200, "{\"title\":\"Název\",\"author_name\":\"Autor\"}").answer(401, "Unauthorized");
        OEmbed.Info info = OEmbed.lookup("16LuvR2CARA", http);
        assertEquals("Název", info.title);
        assertEquals("Autor", info.author);
        assertEquals(YouTubeException.Reason.NOT_FOUND,
                assertThrows(YouTubeException.class, () -> OEmbed.lookup("16LuvR2CARA", http)).reason);
        assertThrows(YouTubeException.class, () -> OEmbed.lookup("http://evil", http));
    }
}
