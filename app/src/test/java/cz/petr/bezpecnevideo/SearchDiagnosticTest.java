package cz.petr.bezpecnevideo;

import org.junit.Assume;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Opt-in real network diagnostic (VIDEO_NETWORK_DIAGNOSTIC=1) for the parent's YouTube search. */
public class SearchDiagnosticTest {
    @Test public void searchReturnsVideosAndNextPage() throws Exception {
        Assume.assumeTrue("1".equals(System.getenv("VIDEO_NETWORK_DIAGNOSTIC")));
        YouTubeSearch search = new YouTubeSearch("tlapková patrola");
        YouTubeSearch.Page first = search.first();
        for (VideoStore.Video video : first.videos.subList(0, Math.min(5, first.videos.size())))
            System.out.println(video.id + " | " + video.title + " | " + video.channelId);
        assertFalse(first.videos.isEmpty());
        assertTrue(first.videos.stream().anyMatch(video -> video.channelId.startsWith("UC")));
        assertTrue(first.hasMore());
        YouTubeSearch.Page second = search.more(first);
        System.out.println("Second page: " + second.videos.size());
        assertFalse(second.videos.isEmpty());
    }
}
