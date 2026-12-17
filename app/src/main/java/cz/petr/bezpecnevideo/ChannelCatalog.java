package cz.petr.bezpecnevideo;

import cz.petr.youtube.VideoItem;
import cz.petr.youtube.YouTubeDataApi;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Public uploads of parent-approved channels through the official YouTube Data API, with a short cache. */
final class ChannelCatalog {
    private final Map<String, YouTubeDataApi> clients = new ConcurrentHashMap<>();
    private final Map<String, Page> firstPages = new ConcurrentHashMap<>();

    void clear() { clients.clear(); firstPages.clear(); }

    Page load(String key, String channel, String title, String token) throws Exception {
        String cacheKey = key + ":" + channel;
        Page cached = firstPages.get(cacheKey);
        if (token.isEmpty() && cached != null && System.currentTimeMillis() - cached.loaded < 300000) return cached;
        if (key.isEmpty()) {
            // Bez API klíče: celý archiv přes rozhraní webu YouTube (asi 30 videí na stránku).
            ChannelBrowse.Result result = ChannelBrowse.load(channel, token);
            List<VideoStore.Video> videos = new ArrayList<>();
            for (String[] video : result.videos) videos.add(new VideoStore.Video(video[0], video[1] + "  •  " + title, channel));
            Page page = new Page(videos, result.next);
            if (token.isEmpty()) firstPages.put(cacheKey, page);
            return page;
        }
        YouTubeDataApi api = clients.computeIfAbsent(key, OfficialYouTube::api);
        cz.petr.youtube.Page<VideoItem> result = api.channelUploads(channel, token);
        List<VideoStore.Video> videos = new ArrayList<>();
        for (VideoItem item : result.items) videos.add(new VideoStore.Video(item.id, item.title + "  •  " + title, channel));
        Page page = new Page(videos, result.nextPageToken);
        if (token.isEmpty()) firstPages.put(cacheKey, page);
        return page;
    }

    static final class Page {
        final List<VideoStore.Video> videos;
        final String next;
        final long loaded = System.currentTimeMillis();
        Page(List<VideoStore.Video> videos, String next) { this.videos = videos; this.next = next; }
    }
}
