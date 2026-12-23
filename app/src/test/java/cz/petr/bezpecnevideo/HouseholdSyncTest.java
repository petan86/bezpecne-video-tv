package cz.petr.bezpecnevideo;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/** TV is the hub; a tablet queues its changes, sends them, then takes the TV's state. */
public class HouseholdSyncTest {
    static SharedPreferences memoryPrefs() {
        Map<String, Object> values = new HashMap<>();
        Map<String, Object> pending = new HashMap<>();
        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                HouseholdSyncTest.class.getClassLoader(), new Class[]{SharedPreferences.Editor.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "putString": case "putLong": case "putStringSet": case "putBoolean": case "putInt":
                            pending.put((String) args[0], args[1]); return proxy;
                        case "remove": pending.put((String) args[0], null); return proxy;
                        case "apply": case "commit":
                            for (Map.Entry<String, Object> entry : pending.entrySet()) {
                                if (entry.getValue() == null) values.remove(entry.getKey()); else values.put(entry.getKey(), entry.getValue());
                            }
                            pending.clear();
                            return "commit".equals(method.getName()) ? Boolean.TRUE : null;
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
        return (SharedPreferences) Proxy.newProxyInstance(HouseholdSyncTest.class.getClassLoader(),
                new Class[]{SharedPreferences.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getString": case "getStringSet": case "getLong": case "getBoolean": case "getInt":
                            return values.containsKey(args[0]) ? values.get(args[0]) : args[1];
                        case "contains": return values.containsKey(args[0]);
                        case "edit": return editor;
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    /** What LibrarySync does over the network, without the network. */
    private static void sync(VideoStore tablet, VideoStore tv) throws Exception {
        JSONArray ops = tablet.pendingOps();
        for (int i = 0; i < ops.length(); i++) tv.apply(ops.getJSONObject(i));
        tablet.dropOps(ops.length());
        tablet.importLibrary(tv.exportLibrary());
    }

    private static boolean has(VideoStore store, String profile, String videoId) {
        for (VideoStore.Video video : store.videos(profile)) if (video.id.equals(videoId)) return true;
        return false;
    }

    private static String profileId(VideoStore store, String name) {
        for (VideoStore.Profile profile : store.profiles()) if (profile.name.equals(name)) return profile.id;
        return null;
    }

    /** A TV with one profile created by the parent and a tablet paired with it (the Play edition has no built-in profiles). */
    private static String pairedProfile(VideoStore tv, VideoStore tablet) throws Exception {
        String kids = tv.addProfile("Děti", "🐻");
        tablet.startSync("http://tv:32797", "759993");
        sync(tablet, tv);
        assertNotNull("the tablet gets the TV's profile", tablet.profile(kids));
        return kids;
    }

    @Test public void firstPairingMergesTheTabletIntoTheTv() throws Exception {
        VideoStore tv = new VideoStore(memoryPrefs()), tablet = new VideoStore(memoryPrefs());
        String kids = tv.addProfile("Děti", "🐻");
        tv.addVideo(kids, "2DGmX8F3cPo", "Na TV");
        String anicka = tablet.addProfile("Anička", "🦄");
        tablet.addVideo(anicka, "16LuvR2CARA", "Z tabletu");
        assertEquals("before pairing nothing is queued", 0, tablet.pendingOps().length());

        tablet.startSync("http://192.168.68.108:32797", "759993");
        sync(tablet, tv);

        assertEquals(anicka, profileId(tv, "Anička"));
        assertTrue(has(tv, anicka, "16LuvR2CARA"));
        assertTrue("the tablet keeps its profile and gets the TV's videos", has(tablet, anicka, "16LuvR2CARA"));
        assertTrue(has(tablet, kids, "2DGmX8F3cPo"));
        assertEquals(0, tablet.pendingOps().length());
        assertEquals("the TV never queues its own changes", 0, tv.pendingOps().length());
    }

    @Test public void changesTravelBothWaysIncludingRemovals() throws Exception {
        VideoStore tv = new VideoStore(memoryPrefs()), tablet = new VideoStore(memoryPrefs());
        String kids = pairedProfile(tv, tablet);
        String music = tv.addProfile("Hudba", "⭐");

        tv.addVideo(kids, "2DGmX8F3cPo", "Z TV");
        sync(tablet, tv);
        assertTrue(has(tablet, kids, "2DGmX8F3cPo"));

        // Away from home: the tablet removes one video and adds another while the TV adds its own.
        tablet.removeVideo(kids, "2DGmX8F3cPo");
        tablet.addVideo(kids, "16LuvR2CARA", "V autě");
        tv.addVideo(music, "aaaaaaaaaaa", "Písnička");
        assertEquals(2, tablet.pendingOps().length());
        sync(tablet, tv);

        assertFalse(has(tv, kids, "2DGmX8F3cPo"));
        assertTrue(has(tv, kids, "16LuvR2CARA"));
        assertTrue(has(tablet, music, "aaaaaaaaaaa"));
        assertFalse(has(tablet, kids, "2DGmX8F3cPo"));
    }

    @Test public void profileDeletedOnTheTvDisappearsFromTheTablet() throws Exception {
        VideoStore tv = new VideoStore(memoryPrefs()), tablet = new VideoStore(memoryPrefs());
        tablet.startSync("http://tv:32797", "759993");
        String anicka = tablet.addProfile("Anička", "🦄");
        tablet.addCategory(anicka, "Pohádky");
        sync(tablet, tv);
        assertEquals(1, tv.categories(anicka).size());

        tv.removeProfile(anicka);
        sync(tablet, tv);
        assertNull(tablet.profile(anicka));
        assertTrue(tablet.videos(anicka).isEmpty());
    }

    @Test public void changeMadeWhileSyncingIsNotLost() throws Exception {
        VideoStore tv = new VideoStore(memoryPrefs()), tablet = new VideoStore(memoryPrefs());
        String kids = pairedProfile(tv, tablet);
        // The TV's state arrives before this change was sent: it must stay visible and queued.
        tablet.addVideo(kids, "16LuvR2CARA", "Právě přidané");
        tablet.importLibrary(tv.exportLibrary());
        assertTrue(has(tablet, kids, "16LuvR2CARA"));
        assertEquals(1, tablet.pendingOps().length());
        sync(tablet, tv);
        assertTrue(has(tv, kids, "16LuvR2CARA"));
    }

    @Test public void channelRemovalAndCategoriesAreShared() throws Exception {
        VideoStore tv = new VideoStore(memoryPrefs()), tablet = new VideoStore(memoryPrefs());
        String kids = pairedProfile(tv, tablet);
        tv.addChannel(kids, "UCAugiH1MZcHcsbnWv31JrOg", "Kanál");
        sync(tablet, tv);
        tablet.removeChannel(kids, "UCAugiH1MZcHcsbnWv31JrOg");
        tablet.addVideo(kids, "16LuvR2CARA", "Video");
        String category = tablet.addCategory(kids, "Lego");
        tablet.moveVideo(kids, "16LuvR2CARA", category);
        sync(tablet, tv);
        assertTrue(tv.channels(kids).isEmpty());
        List<VideoStore.Video> videos = tv.videos(kids);
        assertEquals(category, videos.get(0).categoryId);
    }

    @Test public void colouredTabsTravelWithTheirPicture() throws Exception {
        VideoStore tv = new VideoStore(memoryPrefs()), tablet = new VideoStore(memoryPrefs());
        String kids = pairedProfile(tv, tablet);
        String tab = tablet.addCategory(kids, "Auta", "🚗", VideoStore.TAB_COLORS[4]);
        sync(tablet, tv);
        VideoStore.Category onTv = tv.categories(kids).get(0);
        assertEquals("🚗", onTv.emoji);
        assertEquals(VideoStore.TAB_COLORS[4], onTv.color);
        tv.editCategory(kids, tab, "Autíčka", "🚜", VideoStore.TAB_COLORS[0]);
        tablet.editCategory(kids, tab, "Auta", "🦕", VideoStore.TAB_COLORS[3]);
        sync(tablet, tv);
        assertEquals("the tablet's later change wins", "🦕", tv.categories(kids).get(0).emoji);
        assertEquals(VideoStore.TAB_COLORS[3], tablet.categories(kids).get(0).color);
        assertFalse("unknown pictures are refused", "💣".equals(tv.categories(kids).get(0).emoji));
    }

    @Test public void dailyLimitsAreSharedWithTheTv() throws Exception {
        VideoStore tv = new VideoStore(memoryPrefs()), tablet = new VideoStore(memoryPrefs());
        String anicka = tablet.addProfile("Anička", "🦄");
        tablet.setDailyLimit(anicka, 45);
        tablet.startSync("http://tv:32797", "759993");
        sync(tablet, tv);
        assertEquals("a limit set before pairing reaches the TV", 45, tv.dailyLimit(anicka));
        String kids = tv.addProfile("Děti", "🐻");
        tv.setDailyLimit(kids, 60);
        tablet.setDailyLimit(anicka, 30);
        sync(tablet, tv);
        assertEquals(30, tv.dailyLimit(anicka));
        assertEquals(60, tablet.dailyLimit(kids));
        assertFalse(tv.setDailyLimit(anicka, 5000));
    }

    @Test public void repeatModeIsSharedWithTheTv() throws Exception {
        VideoStore tv = new VideoStore(memoryPrefs()), tablet = new VideoStore(memoryPrefs());
        String anicka = tablet.addProfile("Anička", "🦄");
        tablet.setRepeatMode(anicka, VideoStore.REPEAT_HIDE);
        tablet.startSync("http://tv:32797", "759993");
        sync(tablet, tv);
        assertEquals("a mode set before pairing reaches the TV", VideoStore.REPEAT_HIDE, tv.repeatMode(anicka));
        tv.setRepeatMode(anicka, VideoStore.REPEAT_LAST);
        sync(tablet, tv);
        assertEquals(VideoStore.REPEAT_LAST, tablet.repeatMode(anicka));
        assertFalse(tv.setRepeatMode(anicka, 7));
        assertFalse(tv.apply(new org.json.JSONObject().put("op", "setRepeat").put("profile", anicka).put("mode", "x")));
        assertEquals(VideoStore.REPEAT_LAST, tv.repeatMode(anicka));
    }

    @Test public void invalidChangesFromTheNetworkAreIgnored() throws Exception {
        VideoStore tv = new VideoStore(memoryPrefs());
        assertFalse(tv.apply(new org.json.JSONObject().put("op", "addVideo").put("profile", tv.addProfile("Děti", "🐻")).put("id", "<script>")));
        assertFalse(tv.apply(new org.json.JSONObject().put("op", "addProfile").put("id", "../hack").put("name", "X")));
        assertFalse(tv.apply(new org.json.JSONObject().put("op", "dropEverything")));
        assertTrue(tv.videos(profileId(tv, "Děti")).isEmpty());
    }
}
