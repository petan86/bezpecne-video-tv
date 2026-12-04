package cz.petr.bezpecnevideo;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/** Saves a link shared from the YouTube app into a profile on this device (tablet, phone or TV). */
public final class LocalLibrary {
    public static final class Profile {
        public final String id, label;
        Profile(String id, String label) { this.id = id; this.label = label; }
    }

    private LocalLibrary() { }

    public static List<Profile> profiles(Context context) {
        List<Profile> result = new ArrayList<>();
        for (VideoStore.Profile profile : new VideoStore(context).profiles())
            result.add(new Profile(profile.id, profile.emoji + "   " + profile.name));
        return result;
    }

    /** Whether the shared text holds a YouTube video or channel link this app can save. */
    public static boolean understands(String link) {
        return VideoStore.extractVideoId(link) != null || ChannelIdentity.channelUrl(link) != null;
    }

    /**
     * Adds the video (title from YouTube's public oEmbed) or the whole channel to the profile.
     * Call from a background thread. Returns the message to show; throws with a Czech message.
     */
    public static String add(Context context, String link, String profileId) throws Exception {
        VideoStore store = new VideoStore(context);
        VideoStore.Profile profile = store.profile(profileId);
        if (profile == null) throw new Exception("Profil už neexistuje.");
        String videoId = VideoStore.extractVideoId(link);
        if (videoId != null) {
            String title = "";
            try { title = YouTubePreview.lookup(videoId).optString("title"); } catch (Exception ignored) { }
            if (title.isEmpty()) title = "YouTube video";
            if (!store.addVideo(profileId, videoId, title)) throw new Exception("Video se nepodařilo uložit.");
            return "✓ Přidáno – " + profile.name + ": " + title;
        }
        if (ChannelIdentity.channelUrl(link) == null) throw new Exception("Tohle není odkaz na YouTube video ani kanál.");
        VideoStore.Channel channel;
        try {
            channel = ChannelIdentity.resolve(link, OfficialYouTube.api(store.apiKey()));
        } catch (cz.petr.youtube.YouTubeException error) {
            if (error.reason == cz.petr.youtube.YouTubeException.Reason.MISSING_KEY)
                throw new Exception("Celý kanál se z tohoto odkazu přidat nedá. Sdílej jednotlivá videa z kanálu.");
            throw new Exception("Kanál se nepodařilo načíst. Zkus to znovu.");
        }
        String title = channel.title == null || channel.title.isEmpty() ? "Povolený kanál" : channel.title;
        if (!store.addChannel(profileId, channel.id, title)) throw new Exception("Tento kanál nelze povolit.");
        return "✓ Povolen celý kanál – " + profile.name + ": " + title;
    }
}
