package cz.petr.youtube;

/** A YouTube channel id (UC…) with its public name. */
public final class ChannelItem {
    public final String id, title;

    public ChannelItem(String id, String title) { this.id = id; this.title = title; }
}
