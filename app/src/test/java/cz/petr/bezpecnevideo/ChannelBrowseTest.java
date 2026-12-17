package cz.petr.bezpecnevideo;

import static org.junit.Assert.assertEquals;

import org.json.JSONObject;
import org.junit.Test;

public class ChannelBrowseTest {
    private static String lockup(String id, String title) {
        return "{\"richItemRenderer\":{\"content\":{\"lockupViewModel\":{\"contentType\":\"LOCKUP_CONTENT_TYPE_VIDEO\",\"contentId\":\"" + id
                + "\",\"metadata\":{\"lockupMetadataViewModel\":{\"title\":{\"content\":\"" + title + "\"}}}}}}}";
    }

    private static String more(String token) {
        return "{\"continuationItemRenderer\":{\"continuationEndpoint\":{\"continuationCommand\":{\"token\":\"" + token + "\"}}}}";
    }

    @Test public void firstPageReadsGridAndIgnoresSidePanels() throws Exception {
        JSONObject response = new JSONObject("{\"contents\":{\"twoColumnBrowseResultsRenderer\":{\"tabs\":[{\"tabRenderer\":{\"content\":"
                + "{\"richGridRenderer\":{\"contents\":[" + lockup("VJIvNtTBSI0", "Dominoes") + ","
                + "{\"richItemRenderer\":{\"content\":{\"videoRenderer\":{\"videoId\":\"IXMUm6h4juA\",\"title\":{\"runs\":[{\"text\":\"Old \"},{\"text\":\"style\"}]}}}}},"
                + lockup("VJIvNtTBSI0", "Duplicate") + "," + lockup("bad", "Invalid id") + "," + more("GRID") + "]}}}}]}},"
                + "\"engagementPanels\":[" + more("PANEL") + "]}");
        ChannelBrowse.Result result = ChannelBrowse.parse(response);
        assertEquals(2, result.videos.size());
        assertEquals("VJIvNtTBSI0", result.videos.get(0)[0]);
        assertEquals("Dominoes", result.videos.get(0)[1]);
        assertEquals("Old style", result.videos.get(1)[1]);
        assertEquals("GRID", result.next);
    }

    @Test public void continuationPageAndLastPage() throws Exception {
        JSONObject page = new JSONObject("{\"onResponseReceivedActions\":[{\"appendContinuationItemsAction\":{\"continuationItems\":["
                + lockup("0CuoL6mXUfI", "Next") + "," + more("NEXT") + "]}}]}");
        ChannelBrowse.Result result = ChannelBrowse.parse(page);
        assertEquals(1, result.videos.size());
        assertEquals("NEXT", result.next);
        JSONObject last = new JSONObject("{\"onResponseReceivedActions\":[{\"appendContinuationItemsAction\":{\"continuationItems\":["
                + lockup("ToSV5JCtUFk", "Last") + "]}}]}");
        assertEquals("", ChannelBrowse.parse(last).next);
    }
}
