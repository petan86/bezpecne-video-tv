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
 * Keeps the home-network server (PC page, phone sharing) running while the TV shows another app.
 * Google TV freezes background apps, so without a foreground service a phone could not reach the
 * TV unless Bezpečné video was open. Runs only on TVs; started by the app and after the TV boots.
 */
public final class LanService extends Service {
    /** Told on the main thread when the PC page deleted a profile, so an open screen can leave it. */
    interface ProfileListener { void profileRemoved(String profile); }

    private static final String CHANNEL = "lan";
    private static final long NETWORK_CHECK_MS = 60_000, RETRY_MS = 5_000;
    private static volatile PhoneVideoServer server;
    private static volatile ProfileListener profileListener;
    /** Told on the main thread when a paired tablet or phone changed the shared library. */
    private static volatile Runnable libraryListener;

    static void setLibraryListener(Runnable listener) { libraryListener = listener; }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private VideoStore store;
    private WatchHistory history;
    private NsdManager nsd;
    private NsdManager.RegistrationListener registration;
    private final Runnable check = new Runnable() {
        @Override public void run() {
            worker.execute(LanService.this::ensureServer);
        }
    };

    static boolean isTelevision(Context context) {
        android.app.UiModeManager mode = (android.app.UiModeManager) context.getSystemService(UI_MODE_SERVICE);
        return (mode != null && mode.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION)
                || context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK);
    }

    static void start(Context context) {
        if (!isTelevision(context)) return;
        try { context.startForegroundService(new Intent(context, LanService.class)); }
        catch (Exception ignored) { } // e.g. not allowed from the background: the next app start retries
    }

    /** The running server, or null while the TV has no home-network address yet. */
    static PhoneVideoServer server() { return server; }

    static void setProfileListener(ProfileListener listener) { profileListener = listener; }

    @Override public void onCreate() {
        super.onCreate();
        store = VideoStore.get(this);
        history = new WatchHistory(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Notification notification = notification();
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(1, notification);
        main.removeCallbacks(check);
        main.post(check);
        return START_STICKY;
    }

    private Notification notification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                "Příjem videí z telefonu", NotificationManager.IMPORTANCE_MIN));
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(getString(R.string.app_name))
                .setContentText("Přijímá videa sdílená z telefonu a správu z PC.")
                .setOngoing(true)
                .build();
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
                main.post(() -> advertise(started));
            }
        } catch (Exception error) {
            next = RETRY_MS; // port still held by the previous server or network not ready
        }
        main.postDelayed(check, next);
    }

    private PhoneVideoServer create(java.net.InetAddress address) throws Exception {
        return new PhoneVideoServer(address, readAsset("phone.html"), readAsset("phone.js"),
                YouTubePreview::lookup, (profile, id, title) -> store.addVideo(profile, id, title),
                new PhoneVideoServer.Administration() {
                    @Override public JSONObject list() { return parentList(); }
                    @Override public boolean remove(String profile, String type, String id) {
                        if ("video".equals(type)) store.removeVideo(profile, id);
                        else {
                            if (builtIn(profile, id)) store.removeBuiltIn(profile, id);
                            store.removeChannel(profile, id);
                        }
                        return true;
                    }
                    @Override public String createCategory(String profile, String title) { return store.addCategory(profile, title); }
                    @Override public boolean moveVideo(String profile, String videoId, String categoryId) {
                        return store.moveVideo(profile, videoId, categoryId);
                    }
                    @Override public boolean removeCategory(String profile, String categoryId) {
                        return store.removeCategory(profile, categoryId);
                    }
                    @Override public boolean removeProfile(String profile) {
                        if (!store.removeProfile(profile)) return false;
                        history.clear(profile);
                        main.post(() -> { ProfileListener listener = profileListener; if (listener != null) listener.profileRemoved(profile); });
                        return true;
                    }
                }, -1, BuildConfig.LAN_PORT, false)
                .pairing(store::pairingCode)
                .channels(link -> ChannelIdentity.resolve(link, OfficialYouTube.api(store.apiKey())),
                        (profile, id, title) -> store.addChannel(profile, id, title))
                .profiles(store::validProfile)
                .sharePage(readAsset("share.html"), readAsset("share.js"))
                .sync(new PhoneVideoServer.Sync() {
                    @Override public JSONObject state() { return store.exportLibrary(); }
                    @Override public int apply(JSONArray changes) {
                        int applied = 0;
                        for (int i = 0; i < changes.length(); i++) {
                            JSONObject change = changes.optJSONObject(i);
                            if (change == null || !store.apply(change)) continue;
                            applied++;
                            if ("removeProfile".equals(change.optString("op"))) {
                                String removed = change.optString("id");
                                history.clear(removed);
                                main.post(() -> { ProfileListener listener = profileListener; if (listener != null) listener.profileRemoved(removed); });
                            }
                        }
                        if (applied > 0) main.post(() -> { Runnable listener = libraryListener; if (listener != null) listener.run(); });
                        return applied;
                    }
                });
    }

    private boolean builtIn(String profile, String channelId) {
        for (String[] channel : MainActivity.builtInChannels(profile))
            if (channel[0].equals(channelId)) return !store.isBuiltInRemoved(profile, channelId);
        return false;
    }

    private JSONObject parentList() {
        JSONObject result = new JSONObject();
        try {
            JSONArray profiles = new JSONArray();
            for (VideoStore.Profile meta : store.profiles())
                profiles.put(new JSONObject().put("id", meta.id).put("name", meta.name).put("emoji", meta.emoji)
                        .put("dative", meta.dative()).put("custom", meta.custom));
            result.put("profiles", profiles);
            for (VideoStore.Profile meta : store.profiles()) {
                String profile = meta.id;
                JSONArray videos = new JSONArray(), channels = new JSONArray(), categories = new JSONArray();
                for (VideoStore.Video video : store.videos(profile))
                    videos.put(new JSONObject().put("id", video.id).put("title", video.title).put("category", video.categoryId));
                for (VideoStore.Category category : store.categories(profile))
                    categories.put(new JSONObject().put("id", category.id).put("title", category.title));
                for (String[] builtIn : MainActivity.builtInChannels(profile))
                    if (!store.isBuiltInRemoved(profile, builtIn[0]))
                        channels.put(new JSONObject().put("id", builtIn[0]).put("title", builtIn[1]).put("builtin", true));
                for (VideoStore.Channel channel : store.channels(profile))
                    channels.put(new JSONObject().put("id", channel.id).put("title", channel.title));
                result.put(profile, new JSONObject().put("videos", videos).put("channels", channels).put("categories", categories));
            }
        } catch (Exception ignored) { }
        return result;
    }

    /** DNS-SD "_bezpecnevideo._tcp" so the phone finds the TV; TXT "ip" is the address the server uses. */
    private void advertise(PhoneVideoServer running) {
        try {
            if (nsd == null) nsd = (NsdManager) getSystemService(NSD_SERVICE);
            if (nsd == null) return;
            if (registration != null) { try { nsd.unregisterService(registration); } catch (Exception ignored) { } }
            java.net.URI origin = java.net.URI.create(running.origin());
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName(getString(R.string.app_name));
            info.setServiceType("_bezpecnevideo._tcp");
            info.setPort(origin.getPort());
            info.setAttribute("ip", origin.getHost());
            info.setAttribute("channel", BuildConfig.UPDATE_CHANNEL);
            registration = new NsdManager.RegistrationListener() {
                @Override public void onRegistrationFailed(NsdServiceInfo service, int error) { }
                @Override public void onUnregistrationFailed(NsdServiceInfo service, int error) { }
                @Override public void onServiceRegistered(NsdServiceInfo service) { }
                @Override public void onServiceUnregistered(NsdServiceInfo service) { }
            };
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration);
        } catch (Exception ignored) {
            registration = null; // sharing still works with the address typed in by hand
        }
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
        if (nsd != null && registration != null) { try { nsd.unregisterService(registration); } catch (Exception ignored) { } }
        PhoneVideoServer running = server;
        server = null;
        if (running != null) running.close();
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
