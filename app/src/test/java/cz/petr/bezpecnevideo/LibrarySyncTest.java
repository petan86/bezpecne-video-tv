package cz.petr.bezpecnevideo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.net.InetAddress;

/** The TV and a tablet as two stores, synced the way LibrarySync does it. */
public class LibrarySyncTest {
    private static final String VIDEO = "16LuvR2CARA", OTHER = "2DGmX8F3cPo";
    private static final String CHANNEL = "UC_F-J5mjvV80iU9NVz32alg";

    /** One sync round: queued tablet changes go to the TV, then the TV's state replaces the tablet's copy. */
    private static boolean sync(VideoStore tablet, VideoStore tv) throws Exception {
        JSONArray ops = tablet.pendingOps();
        for (int i = 0; i < ops.length(); i++) tv.apply(ops.getJSONObject(i));
        tablet.dropOps(ops.length());
        return tablet.importLibrary(tv.exportLibrary());
    }

    @Test public void changesAreJournaledOnlyOnAPairedDevice() {
        VideoStore tablet = new VideoStore(new MemoryPreferences());
        tablet.addVideo(VideoStore.MATYSEK, VIDEO, "Před propojením");
        assertEquals(0, tablet.pendingOps().length());
        tablet.startSync("http://192.168.1.20:32795", "key");
        // Content from before pairing is queued once, so the first sync merges it into the TV.
        assertEquals(1, tablet.pendingOps().length());
        tablet.addVideo(VideoStore.FILIPEK, OTHER, "Po propojení");
        assertEquals(2, tablet.pendingOps().length());
        tablet.stopSync();
        assertEquals(0, tablet.pendingOps().length());
    }

    @Test public void tabletAndTvEndUpWithTheSameLibrary() throws Exception {
        VideoStore tv = new VideoStore(new MemoryPreferences());
        VideoStore tablet = new VideoStore(new MemoryPreferences());
        tv.addChannel(VideoStore.MATYSEK, CHANNEL, "Every Brick");
        tablet.addVideo(VideoStore.FILIPEK, VIDEO, "Z tabletu");
        String profile = tablet.addProfile("Anička", "🦄");
        String category = tablet.addCategory(profile, "Pohádky");
        tablet.addVideo(profile, OTHER, "Pohádka");
        tablet.moveVideo(profile, OTHER, category);
        tablet.startSync("http://192.168.1.20:32795", "key");

        assertTrue(sync(tablet, tv));
        assertEquals(tv.exportLibrary().toString(), tablet.exportLibrary().toString());
        assertNotNull("profile keeps its id on the TV", tv.profile(profile));
        assertEquals(category, tv.videos(profile).get(0).categoryId);
        assertEquals(CHANNEL, tablet.channels(VideoStore.MATYSEK).get(0).id);
        assertEquals(0, tablet.pendingOps().length());
        assertFalse("nothing new on the second round", sync(tablet, tv));
    }

    @Test public void removalsAndHiddenVideosTravelBothWays() throws Exception {
        VideoStore tv = new VideoStore(new MemoryPreferences());
        VideoStore tablet = new VideoStore(new MemoryPreferences());
        tv.addVideo(VideoStore.MATYSEK, VIDEO, "Video");
        tv.addChannel(VideoStore.MATYSEK, CHANNEL, "Kanál");
        tablet.startSync("http://192.168.1.20:32795", "key");
        sync(tablet, tv);

        // Hidden on the tablet: the TV hides it too.
        tablet.blockVideo(VideoStore.MATYSEK, new VideoStore.Video(OTHER, "Nevhodné", CHANNEL));
        sync(tablet, tv);
        assertTrue(tv.isVideoBlocked(VideoStore.MATYSEK, OTHER));

        // Removed on the TV: the tablet loses it on the next sync.
        tv.removeChannel(VideoStore.MATYSEK, CHANNEL);
        tv.unblockVideo(VideoStore.MATYSEK, OTHER);
        assertTrue(sync(tablet, tv));
        assertTrue(tablet.channels(VideoStore.MATYSEK).isEmpty());
        assertFalse(tablet.isVideoBlocked(VideoStore.MATYSEK, OTHER));

        // Profile deleted on the tablet is deleted on the TV.
        String profile = tv.addProfile("Host", "⭐");
        sync(tablet, tv);
        assertNotNull(tablet.profile(profile));
        tablet.removeProfile(profile);
        sync(tablet, tv);
        assertNull(tv.profile(profile));
    }

    @Test public void changesNotYetSentSurviveTheTvState() throws Exception {
        VideoStore tv = new VideoStore(new MemoryPreferences());
        VideoStore tablet = new VideoStore(new MemoryPreferences());
        tablet.startSync("http://192.168.1.20:32795", "key");
        tablet.addVideo(VideoStore.MATYSEK, VIDEO, "Ještě neodeslané");
        // The TV's state arrives before the queued change was sent (e.g. the upload failed).
        tablet.importLibrary(tv.exportLibrary());
        assertEquals(VIDEO, tablet.videos(VideoStore.MATYSEK).get(0).id);
        assertEquals(1, tablet.pendingOps().length());
    }

    @Test public void tvRejectsBrokenChanges() {
        VideoStore tv = new VideoStore(new MemoryPreferences());
        assertFalse(tv.apply(null));
        assertFalse(tv.apply(new JSONObject()));
        assertFalse(tv.apply(new JSONObjectBuilder().put("op", "addVideo").put("profile", "matysek").put("id", "bad").json));
        assertFalse(tv.apply(new JSONObjectBuilder().put("op", "addVideo").put("profile", "nobody").put("id", VIDEO).json));
        assertFalse(tv.apply(new JSONObjectBuilder().put("op", "addProfile").put("id", "../x").put("name", "X").json));
        assertFalse(tv.apply(new JSONObjectBuilder().put("op", "dropEverything").json));
        assertTrue(tv.videos(VideoStore.MATYSEK).isEmpty());
    }

    @Test public void pairingAndSyncOverTheNetwork() throws Exception {
        VideoStore tv = new VideoStore(new MemoryPreferences()); // default PIN 2468
        tv.addVideo(VideoStore.MATYSEK, VIDEO, "Na TV");
        PhoneVideoServer.Sync hub = new PhoneVideoServer.Sync() {
            @Override public String pair(String pin, String name) { return tv.checkPin(pin) ? tv.addSyncDevice(name) : null; }
            @Override public boolean isPairedElsewhere() { return false; }
            @Override public boolean authorized(String key) { return tv.isSyncDevice(key); }
            @Override public JSONObject state() { return tv.exportLibrary(); }
            @Override public void apply(JSONArray ops) { for (int i = 0; i < ops.length(); i++) tv.apply(ops.optJSONObject(i)); }
        };
        try (PhoneVideoServer server = new PhoneVideoServer(InetAddress.getByName("127.0.0.1"), "", "",
                id -> new JSONObject(), (profile, id, title) -> true, null, -1, 0, false).sync(hub)) {
            String origin = server.origin();
            assertEquals(403, LanHttp.get(origin, "/api/sync/state", null).status);
            assertEquals(403, LanHttp.get(origin, "/api/sync/state", "guessed").status);
            assertEquals(403, LanHttp.post(origin, "/api/sync/pair", null, "{\"pin\":\"1111\",\"name\":\"SM-T220\"}").status);

            LanHttp.Response paired = LanHttp.post(origin, "/api/sync/pair", null, "{\"pin\":\"2468\",\"name\":\"SM-T220\"}");
            assertEquals(200, paired.status);
            String key = new JSONObject(paired.body).getString("key");
            assertEquals(1, tv.syncDeviceCount());

            VideoStore tablet = new VideoStore(new MemoryPreferences());
            tablet.startSync(origin, key);
            tablet.addVideo(VideoStore.FILIPEK, OTHER, "Z tabletu");
            assertEquals(200, LanHttp.post(origin, "/api/sync/ops", key,
                    new JSONObject().put("ops", tablet.pendingOps()).toString()).status);
            tablet.dropOps(tablet.pendingOps().length());
            LanHttp.Response state = LanHttp.get(origin, "/api/sync/state", key);
            assertEquals(200, state.status);
            tablet.importLibrary(new JSONObject(state.body));
            assertEquals(OTHER, tv.videos(VideoStore.FILIPEK).get(0).id);
            assertEquals(VIDEO, tablet.videos(VideoStore.MATYSEK).get(0).id);

            tv.removeSyncDevices();
            assertEquals(403, LanHttp.get(origin, "/api/sync/state", key).status);
        }
    }

    @Test public void wrongPinsLockPairing() throws Exception {
        VideoStore tv = new VideoStore(new MemoryPreferences());
        PhoneVideoServer.Sync hub = new PhoneVideoServer.Sync() {
            @Override public String pair(String pin, String name) { return tv.checkPin(pin) ? tv.addSyncDevice(name) : null; }
            @Override public boolean isPairedElsewhere() { return false; }
            @Override public boolean authorized(String key) { return tv.isSyncDevice(key); }
            @Override public JSONObject state() { return tv.exportLibrary(); }
            @Override public void apply(JSONArray ops) { }
        };
        try (PhoneVideoServer server = new PhoneVideoServer(InetAddress.getByName("127.0.0.1"), "", "",
                id -> new JSONObject(), (profile, id, title) -> true, null, -1, 0, false).sync(hub)) {
            for (int i = 0; i < PhoneVideoServer.PAIR_ATTEMPTS; i++)
                assertEquals(403, LanHttp.post(server.origin(), "/api/sync/pair", null, "{\"pin\":\"0000\"}").status);
            // Locked now, even for the right PIN.
            assertEquals(429, LanHttp.post(server.origin(), "/api/sync/pair", null, "{\"pin\":\"2468\"}").status);
            assertEquals(0, tv.syncDeviceCount());
        }
    }

    @Test public void tabletPairedElsewhereRefusesToBeAHub() throws Exception {
        PhoneVideoServer.Sync client = new PhoneVideoServer.Sync() {
            @Override public String pair(String pin, String name) { return "key"; }
            @Override public boolean isPairedElsewhere() { return true; }
            @Override public boolean authorized(String key) { return false; }
            @Override public JSONObject state() { return new JSONObject(); }
            @Override public void apply(JSONArray ops) { }
        };
        try (PhoneVideoServer server = new PhoneVideoServer(InetAddress.getByName("127.0.0.1"), "", "",
                id -> new JSONObject(), (profile, id, title) -> true, null, -1, 0, false).sync(client)) {
            assertEquals(409, LanHttp.post(server.origin(), "/api/sync/pair", null, "{\"pin\":\"2468\"}").status);
        }
    }

    @Test public void onlyHomeNetworkAddressesAreAccepted() {
        assertEquals("http://192.168.68.20:32795", LanHttp.normaliseOrigin("192.168.68.20"));
        assertEquals("http://10.0.0.5:4000", LanHttp.normaliseOrigin("http://10.0.0.5:4000/"));
        assertNull(LanHttp.normaliseOrigin("8.8.8.8:32795"));
        assertNull(LanHttp.normaliseOrigin("https://192.168.1.2:32795"));
        assertNull(LanHttp.normaliseOrigin("evil.example:32795"));
        assertNull(LanHttp.normaliseOrigin("http://user@192.168.1.2:32795"));
        assertNull(LanHttp.normaliseOrigin(""));
    }

    /** JSONObject.put declares a checked exception; this keeps the test lines short. */
    private static final class JSONObjectBuilder {
        final JSONObject json = new JSONObject();
        JSONObjectBuilder put(String key, String value) {
            try { json.put(key, value); } catch (Exception impossible) { throw new IllegalStateException(impossible); }
            return this;
        }
    }
}
