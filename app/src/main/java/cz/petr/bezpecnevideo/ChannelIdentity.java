package cz.petr.bezpecnevideo;

import cz.petr.youtube.ChannelItem;
import cz.petr.youtube.YouTubeDataApi;
import cz.petr.youtube.YouTubeException;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ChannelIdentity {
    private static final Pattern DIRECT_ID = Pattern.compile("^/channel/(UC[A-Za-z0-9_-]{22})(?:/|$)");
    private static final Pattern NAMED = Pattern.compile("^/(@[^/?#]{1,100}|c/[^/?#]{1,100}|user/[^/?#]{1,100})(?:/|$)");

    /**
     * Normalises a YouTube channel link (/channel/UC…, /@handle, /c/…, /user/…, also with /videos etc.)
     * to its https://www.youtube.com page, or returns null when the text is not a channel link.
     */
    static String channelUrl(String text) {
        if (text == null) return null;
        String value = text.trim();
        if (value.isEmpty()) return null;
        if (!value.contains("://")) value = "https://" + value;
        try {
            URI uri = new URI(value);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!("youtube.com".equals(host) || "www.youtube.com".equals(host) || "m.youtube.com".equals(host))) return null;
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            Matcher direct = DIRECT_ID.matcher(path);
            if (direct.find()) return "https://www.youtube.com/channel/" + direct.group(1);
            Matcher named = NAMED.matcher(path);
            if (named.find()) return "https://www.youtube.com/" + named.group(1);
        } catch (Exception ignored) { }
        return null;
    }

    /** The UC… id written directly in a channel link, or null. */
    static String directId(String channelUrl) {
        if (channelUrl == null) return null;
        Matcher matcher = Pattern.compile("/channel/(UC[A-Za-z0-9_-]{22})").matcher(channelUrl);
        return matcher.find() ? matcher.group(1) : null;
    }

    /**
     * Finds the channel id and name for a channel link through the official Data API. A link with the
     * UC… id in it works even without an API key (the name is then empty); @handle and /user/ links
     * need the key. Old /c/ links cannot be resolved by the API.
     */
    static VideoStore.Channel resolve(String link, YouTubeDataApi api) throws Exception {
        String url = channelUrl(link);
        if (url == null) throw new IllegalArgumentException("Not a channel link");
        String direct = directId(url);
        boolean keyed = api != null && api.hasKey();
        if (direct != null) {
            if (!keyed) return new VideoStore.Channel(direct, "");
            try {
                ChannelItem channel = api.channel(direct);
                return new VideoStore.Channel(channel.id, channel.title);
            } catch (YouTubeException error) {
                if (error.reason == YouTubeException.Reason.NOT_FOUND) throw error;
                return new VideoStore.Channel(direct, "");
            }
        }
        if (!keyed) throw new YouTubeException(YouTubeException.Reason.MISSING_KEY, "A handle needs the API key");
        String path = url.substring("https://www.youtube.com/".length());
        ChannelItem channel;
        if (path.startsWith("@")) channel = api.channelByHandle(java.net.URLDecoder.decode(path, "UTF-8"));
        else if (path.startsWith("user/")) channel = api.channelByUsername(java.net.URLDecoder.decode(path.substring(5), "UTF-8"));
        else throw new YouTubeException(YouTubeException.Reason.NOT_FOUND, "Custom /c/ links are not supported by the API");
        return new VideoStore.Channel(channel.id, channel.title);
    }
}
