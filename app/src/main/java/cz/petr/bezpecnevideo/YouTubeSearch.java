package cz.petr.bezpecnevideo;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Parent-only YouTube video search through NewPipe Extractor; results feed the normal TV gallery. */
final class YouTubeSearch {
    static final class Page {
        final List<VideoStore.Video> videos;
        final org.schabi.newpipe.extractor.Page next;
        Page(List<VideoStore.Video> videos, org.schabi.newpipe.extractor.Page next) { this.videos = videos; this.next = next; }
        boolean hasMore() { return org.schabi.newpipe.extractor.Page.isValid(next); }
    }

    private final SearchQueryHandler handler;

    YouTubeSearch(String query) throws Exception {
        NativeYouTubePlayer.initializeExtractor();
        handler = ServiceList.YouTube.getSearchQHFactory().fromQuery(query,
                Collections.singletonList(YoutubeSearchQueryHandlerFactory.VIDEOS), "");
    }

    Page first() throws Exception {
        SearchInfo info = SearchInfo.getInfo(ServiceList.YouTube, handler);
        return page(info.getRelatedItems(), info.getNextPage());
    }

    Page more(Page previous) throws Exception {
        ListExtractor.InfoItemsPage<InfoItem> next = SearchInfo.getMoreItems(ServiceList.YouTube, handler, previous.next);
        return page(next.getItems(), next.getNextPage());
    }

    /**
     * Video title carries the uploader after the gallery's "  •  " separator; channelId is the uploader's
     * UC… id when YouTube gives it, so the parent can allow the whole channel from the result.
     */
    private static Page page(List<InfoItem> items, org.schabi.newpipe.extractor.Page next) {
        List<VideoStore.Video> videos = new ArrayList<>();
        for (InfoItem item : items) {
            if (!(item instanceof StreamInfoItem)) continue;
            StreamInfoItem stream = (StreamInfoItem) item;
            String id = VideoStore.extractVideoId(stream.getUrl());
            if (id == null) continue;
            String name = stream.getName() == null || stream.getName().trim().isEmpty() ? "Video" : stream.getName().trim();
            String uploader = stream.getUploaderName() == null ? "" : stream.getUploaderName().trim();
            String channel = ChannelIdentity.directId(stream.getUploaderUrl());
            videos.add(new VideoStore.Video(id, uploader.isEmpty() ? name : name + "  •  " + uploader,
                    channel == null ? "" : channel));
        }
        return new Page(videos, next);
    }
}
