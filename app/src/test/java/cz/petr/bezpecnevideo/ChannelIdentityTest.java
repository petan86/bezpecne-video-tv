package cz.petr.bezpecnevideo;

import org.junit.Test;
import static org.junit.Assert.*;

public class ChannelIdentityTest {
    private static cz.petr.youtube.YouTubeDataApi api(java.util.List<String> urls, String body) {
        return new cz.petr.youtube.YouTubeDataApi("KEY", url -> { urls.add(url); return new cz.petr.youtube.Transport.Response(200, body); });
    }
    @Test public void resolvesHandleThroughOfficialApi() throws Exception {
        java.util.List<String> urls = new java.util.ArrayList<>();
        VideoStore.Channel channel = ChannelIdentity.resolve("https://youtube.com/@CrunchLabs/featured",
                api(urls, "{\"items\":[{\"id\":\"UCY1kMZp36IQSyNx_9h4mpCg\",\"snippet\":{\"title\":\"CrunchLabs\"}}]}"));
        assertEquals("UCY1kMZp36IQSyNx_9h4mpCg", channel.id);
        assertEquals("CrunchLabs", channel.title);
        assertTrue(urls.get(0).startsWith("https://www.googleapis.com/youtube/v3/channels?"));
    }
    @Test public void directChannelLinkWorksWithoutKey() throws Exception {
        VideoStore.Channel channel = ChannelIdentity.resolve("https://www.youtube.com/channel/UCzkzjvNIraULEHRBseee5cQ", null);
        assertEquals("UCzkzjvNIraULEHRBseee5cQ", channel.id);
        assertEquals("", channel.title);
    }
    @Test public void handleWithoutKeyIsRefusedAndNothingIsDownloaded() {
        assertThrows(cz.petr.youtube.YouTubeException.class, () -> ChannelIdentity.resolve("https://www.youtube.com/@CrunchLabs", null));
        assertThrows(cz.petr.youtube.YouTubeException.class, () -> ChannelIdentity.resolve("https://www.youtube.com/c/Name",
                api(new java.util.ArrayList<>(), "{}")));
    }
    @Test public void recognisesChannelLinks() {
        assertEquals("https://www.youtube.com/channel/UCzkzjvNIraULEHRBseee5cQ",
                ChannelIdentity.channelUrl("https://www.youtube.com/channel/UCzkzjvNIraULEHRBseee5cQ"));
        assertEquals("https://www.youtube.com/channel/UCzkzjvNIraULEHRBseee5cQ",
                ChannelIdentity.channelUrl(" m.youtube.com/channel/UCzkzjvNIraULEHRBseee5cQ/videos?view=0 "));
        assertEquals("https://www.youtube.com/@CrunchLabs", ChannelIdentity.channelUrl("https://youtube.com/@CrunchLabs/featured"));
        assertEquals("https://www.youtube.com/c/Name", ChannelIdentity.channelUrl("https://www.youtube.com/c/Name"));
        assertEquals("https://www.youtube.com/user/Name", ChannelIdentity.channelUrl("https://www.youtube.com/user/Name"));
        assertEquals("UCzkzjvNIraULEHRBseee5cQ",
                ChannelIdentity.directId(ChannelIdentity.channelUrl("https://www.youtube.com/channel/UCzkzjvNIraULEHRBseee5cQ")));
    }
    @Test public void rejectsNonChannelLinks() {
        assertNull(ChannelIdentity.channelUrl("https://www.youtube.com/watch?v=16LuvR2CARA"));
        assertNull(ChannelIdentity.channelUrl("https://youtu.be/16LuvR2CARA"));
        assertNull(ChannelIdentity.channelUrl("https://evil.example/channel/UCzkzjvNIraULEHRBseee5cQ"));
        assertNull(ChannelIdentity.channelUrl("https://www.youtube.com/channel/UCshort"));
        assertNull(ChannelIdentity.channelUrl(""));
        assertNull(ChannelIdentity.channelUrl(null));
    }
}
