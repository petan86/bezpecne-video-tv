package cz.petr.youtube;

/** A public YouTube video as returned by the Data API. */
public final class VideoItem {
    public final String id, title, channelId, channelTitle;

    public VideoItem(String id, String title, String channelId, String channelTitle) {
        this.id = id; this.title = title; this.channelId = channelId; this.channelTitle = channelTitle;
    }
}
