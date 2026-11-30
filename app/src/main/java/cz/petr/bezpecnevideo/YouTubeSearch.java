package cz.petr.bezpecnevideo;

import cz.petr.youtube.VideoItem;
import cz.petr.youtube.YouTubeDataApi;
import cz.petr.youtube.YouTubeException;

import java.util.ArrayList;
import java.util.List;

/** Parent-only video search through the official YouTube Data API; results feed the normal TV gallery. */
final class YouTubeSearch {
    private static final int PAGE_SIZE = 24; // six rows of four tiles

    static final class Page {
        final List<VideoStore.Video> videos;
        final String next;
        Page(List<VideoStore.Video> videos, String next) { this.videos = videos; this.next = next; }
        boolean hasMore() { return !next.isEmpty(); }
    }

    private final YouTubeDataApi api;
    private final String query;

    YouTubeSearch(String key, String query) {
        this.api = OfficialYouTube.api(key);
        this.query = query;
    }

    Page first() throws YouTubeException { return page(api.searchVideos(query, "", PAGE_SIZE)); }

    Page more(Page previous) throws YouTubeException { return page(api.searchVideos(query, previous.next, PAGE_SIZE)); }

    /** The uploader follows the gallery's "  •  " separator; channelId lets the parent allow the whole channel. */
    private static Page page(cz.petr.youtube.Page<VideoItem> result) {
        List<VideoStore.Video> videos = new ArrayList<>();
        for (VideoItem item : result.items) {
            String title = item.title.trim().isEmpty() ? "Video" : item.title.trim();
            videos.add(new VideoStore.Video(item.id, item.channelTitle.isEmpty() ? title : title + "  •  " + item.channelTitle,
                    item.channelId));
        }
        return new Page(videos, result.nextPageToken);
    }
}
