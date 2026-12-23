package cz.petr.bezpecnevideo;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The home-network server (PC and phone page) while the app is open. The Google Play version has no
 * foreground service: adding videos works while Bezpečné video is on screen (TV, tablet or phone).
 */
public final class LanService extends Service {
    /** Told on the main thread when the PC page deleted a profile, so an open screen can leave it. */
    interface ProfileListener { void profileRemoved(String profile); }
    /** Told on the main thread when the PC page or a paired tablet changed the library. */
    interface LibraryListener { void libraryChanged(); }

    private static final String CHANNEL = "lan";
    private static final long NETWORK_CHECK_MS = 60_000, RETRY_MS = 5_000;
    private static volatile PhoneVideoServer server;
    private static volatile ProfileListener profileListener;
    private static volatile LibraryListener libraryListener;
    /** This TV's announcement in the home network, so tablets can find it for syncing. */
    private NsdManager.RegistrationListener announcement;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private VideoStore store;
    private WatchHistory history;
    private final Runnable check = new Runnable() {
        @Override public void run() {
            worker.execute(LanService.this::ensureServer);
        }
    };

    /** Parent's choice in the Parent area: "tv", "tablet", or automatic detection when empty. */
    static final String DEVICE_PREFS = "device", DEVICE_MODE = "mode";

    static String deviceMode(Context context) {
        return context.getSharedPreferences(DEVICE_PREFS, MODE_PRIVATE).getString(DEVICE_MODE, "");
    }

    static void setDeviceMode(Context context, String mode) {
        context.getSharedPreferences(DEVICE_PREFS, MODE_PRIVATE).edit().putString(DEVICE_MODE, mode).commit();
    }

    static boolean isTelevision(Context context) {
        String mode = deviceMode(context);
        if ("tv".equals(mode)) return true;
        if ("tablet".equals(mode)) return false;
        return detectedTelevision(context);
    }

    static boolean detectedTelevision(Context context) {
        android.app.UiModeManager mode = (android.app.UiModeManager) context.getSystemService(UI_MODE_SERVICE);
        return (mode != null && mode.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION)
                || context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK);
    }

    static void start(Context context) {
        try { context.startService(new Intent(context, LanService.class)); }
        catch (Exception ignored) { } // not allowed from the background: the next onResume retries
    }

    /** The running server, or null while the TV has no home-network address yet. */
    static PhoneVideoServer server() { return server; }

    static void setProfileListener(ProfileListener listener) { profileListener = listener; }

    static void setLibraryListener(LibraryListener listener) { libraryListener = listener; }

    private void libraryChanged() {
        main.post(() -> { LibraryListener listener = libraryListener; if (listener != null) listener.libraryChanged(); });
    }

    @Override public void onCreate() {
        super.onCreate();
        L.load(this);
        store = VideoStore.get(this);
        history = new WatchHistory(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        main.removeCallbacks(check);
        main.post(check);
        return START_NOT_STICKY;
    }

    /** Starts the server, and restarts it when the TV got a different home-network address. */
    private void ensureServer() {
        long next = NETWORK_CHECK_MS;
        try {
            java.net.InetAddress address = PhonePairing.address(this);
            PhoneVideoServer current = server;
            if (address == null) next = RETRY_MS;
            else if (current == null || !current.isOpen()
                    || !address.getHostAddress().equals(java.net.URI.create(current.origin()).getHost())) {
                if (current != null) current.close();
                PhoneVideoServer started = create(address);
                server = started;
                announce(address.getHostAddress());
            }
        } catch (Exception error) {
            next = RETRY_MS; // port still held by the previous server or network not ready
        }
        main.postDelayed(check, next);
    }

    private PhoneVideoServer create(java.net.InetAddress address) throws Exception {
        PhoneVideoServer created = new PhoneVideoServer(address, readAsset("phone.html"), readAsset("phone.js"),
                YouTubePreview::lookup, (profile, id, title) -> {
                    boolean added = store.addVideo(profile, id, title);
                    if (added) libraryChanged();
                    return added;
                },
                new PhoneVideoServer.Administration() {
                    @Override public JSONObject list() { return parentList(); }
                    @Override public boolean remove(String profile, String type, String id) {
                        if ("video".equals(type)) store.removeVideo(profile, id);
                        libraryChanged();
                        return true;
                    }
                    @Override public String createCategory(String profile, String title, String emoji, String color) {
                        int value = tabColor(color);
                        String created = value == -1 && emoji.isEmpty() ? store.addCategory(profile, title)
                                : store.addCategory(profile, title, emoji, value == -1 ? VideoStore.TAB_COLORS[store.categories(profile).size() % VideoStore.TAB_COLORS.length] : value);
                        if (created != null) libraryChanged();
                        return created;
                    }
                    @Override public boolean moveVideo(String profile, String videoId, String categoryId) {
                        boolean moved = store.moveVideo(profile, videoId, categoryId);
                        if (moved) libraryChanged();
                        return moved;
                    }
                    @Override public boolean editCategory(String profile, String categoryId, String title, String emoji, String color) {
                        int value = tabColor(color);
                        if (value == -1) return false;
                        boolean edited = store.editCategory(profile, categoryId, title, emoji, value);
                        if (edited) libraryChanged();
                        return edited;
                    }
                    @Override public boolean removeCategory(String profile, String categoryId) {
                        boolean removed = store.removeCategory(profile, categoryId);
                        if (removed) libraryChanged();
                        return removed;
                    }
                    @Override public boolean removeProfile(String profile) {
                        if (!store.removeProfile(profile)) return false;
                        history.clear(profile);
                        main.post(() -> { ProfileListener listener = profileListener; if (listener != null) listener.profileRemoved(profile); });
                        return true;
                    }
                }, -1, BuildConfig.LAN_PORT, false)
                .pairing(store::pairingCode)
                .profiles(store::validProfile)
                .sharePage(readAsset("share.html"), readAsset("share.js"));
        // The TV is the hub for paired tablets and phones (a device that is itself paired is not).
        if (isTelevision(this) && !LibrarySync.paired(this)) created.sync(new PhoneVideoServer.Sync() {
            @Override public JSONObject state() { return store.exportLibrary(); }
            @Override public int apply(JSONArray changes) {
                int applied = 0;
                for (int i = 0; i < changes.length(); i++) {
                    JSONObject change = changes.optJSONObject(i);
                    if (change != null && store.apply(change)) applied++;
                }
                if (applied > 0) libraryChanged(); // a tablet's change appears on the TV at once
                return applied;
            }
        });
        return created;
    }

    /** Announces this TV in the home network (tablets find it under "Propojit s TV"). */
    private void announce(String ip) {
        main.post(() -> {
            if (announcement != null) { TvFinder.withdraw(this, announcement); announcement = null; }
            if (!isTelevision(this) || LibrarySync.paired(this)) return;
            announcement = TvFinder.announce(this, "Bezpečné video – " + android.os.Build.MODEL, ip, BuildConfig.LAN_PORT);
        });
    }

    private JSONObject parentList() {
        JSONObject result = new JSONObject();
        try {
            JSONArray profiles = new JSONArray();
            for (VideoStore.Profile meta : store.profiles())
                profiles.put(new JSONObject().put("id", meta.id).put("name", meta.name).put("emoji", meta.emoji)
                        .put("dative", meta.dative()).put("custom", meta.custom));
            result.put("profiles", profiles);
            // Colours and pictures a tab may have, so the PC page offers the same as the app.
            JSONArray colors = new JSONArray(), pictures = new JSONArray();
            for (int color : VideoStore.TAB_COLORS) colors.put(hex(color));
            for (String picture : VideoStore.TAB_EMOJI) pictures.put(picture);
            result.put("tabColors", colors).put("tabEmoji", pictures);
            for (VideoStore.Profile meta : store.profiles()) {
                String profile = meta.id;
                JSONArray videos = new JSONArray(), channels = new JSONArray(), categories = new JSONArray();
                for (VideoStore.Video video : store.videos(profile))
                    videos.put(new JSONObject().put("id", video.id).put("title", video.title).put("category", video.categoryId));
                for (VideoStore.Category category : store.categories(profile))
                    categories.put(new JSONObject().put("id", category.id).put("title", category.title)
                            .put("emoji", category.emoji).put("color", hex(category.color)));
                result.put(profile, new JSONObject().put("videos", videos).put("channels", channels).put("categories", categories));
            }
        } catch (Exception ignored) { }
        return result;
    }

    private static String hex(int color) { return String.format(java.util.Locale.ROOT, "#%06X", color & 0xFFFFFF); }

    /** "#1E88E5" from the PC page back to a tab colour; -1 when it is not one of the tab colours. */
    static int tabColor(String hex) {
        for (int color : VideoStore.TAB_COLORS) if (String.format(java.util.Locale.ROOT, "#%06X", color & 0xFFFFFF).equalsIgnoreCase(hex)) return color;
        return -1;
    }

    private String readAsset(String name) throws java.io.IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(getAssets().open(name), "UTF-8"))) {
            StringBuilder value = new StringBuilder(); String line;
            while ((line = reader.readLine()) != null) value.append(line).append('\n');
            return value.toString();
        }
    }

    @Override public void onDestroy() {
        main.removeCallbacks(check);
        if (announcement != null) { TvFinder.withdraw(this, announcement); announcement = null; }
        PhoneVideoServer running = server;
        server = null;
        if (running != null) running.close();
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
