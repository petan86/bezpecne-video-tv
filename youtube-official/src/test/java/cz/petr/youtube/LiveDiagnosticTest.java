package cz.petr.youtube;

import org.junit.Assume;
import org.junit.Test;

import static org.junit.Assert.*;

/** Opt-in check against the real API: YOUTUBE_API_KEY=... gradlew :youtube-official:test */
public class LiveDiagnosticTest {
    @Test public void searchAndUploads() throws Exception {
        String key = System.getenv("YOUTUBE_API_KEY");
        Assume.assumeTrue(key != null && !key.isEmpty());
        YouTubeDataApi api = new YouTubeDataApi(key, new HttpTransport("BezpecneVideo-Test"));
        Page<VideoItem> found = api.searchVideos("tlapková patrola", "", 8);
        for (VideoItem video : found.items) System.out.println(video.id + " | " + video.title + " | " + video.channelTitle);
        assertFalse(found.items.isEmpty());
        assertFalse(api.channelUploads("UCW1ve7KG4v-MSKkaf0Oq1Mg", "").items.isEmpty());
        assertEquals("UCY1kMZp36IQSyNx_9h4mpCg", api.channelByHandle("@CrunchLabs").id);
    }
}
