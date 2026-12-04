package cz.petr.bezpecnevideo;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps a tablet's or phone's profiles and videos the same as the TV's, while both are on the home
 * Wi-Fi. Changes made here are queued (VideoStore journal), sent to the TV, and then the TV's state
 * replaces the local copy. Away from home the device keeps working with its copy.
 */
public final class LibrarySync {
    /** Told on the main thread after the TV's state changed what this device shows. */
    public interface Listener { void libraryChanged(); }

    /** Result of a sync attempt, for the parent area. */
    public enum State { NOT_PAIRED, OK, TV_UNREACHABLE, CODE_REJECTED }

    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final int BATCH = 40;
    private static volatile Listener listener;
    private static volatile State state = State.NOT_PAIRED;
    private static volatile boolean scheduled;
    private static long lastRediscovery;

    private LibrarySync() { }

    public static void setListener(Listener value) { listener = value; }

    public static State state() { return state; }

    public static boolean paired(Context context) { return !VideoStore.get(context).syncOrigin().isEmpty(); }

    /** Pairs with the TV and merges this device's library into it on the first sync. */
    public static void pair(Context context, String origin, String code) {
        if (LanService.isTelevision(context)) return; // the TV is the hub, it does not sync with itself
        VideoStore.get(context).startSync(origin, code);
        request(context);
    }

    public static void unpair(Context context) {
        VideoStore.get(context).stopSync();
        state = State.NOT_PAIRED;
    }

    /** Checks the TV address and code without changing anything (for the "Propojit s TV" dialog). */
    public static boolean test(String origin, String code) throws IOException {
        HttpURLConnection connection = open(origin + "/api/sync/state", code);
        try {
            int status = connection.getResponseCode();
            if (status == 403 || status == 429) return false;
            if (status != 200) throw new IOException("HTTP " + status);
            return true;
        } finally { connection.disconnect(); }
    }

    /** A local change was just made: sync shortly (changes made in quick succession go together). */
    static void soon(Context context) {
        if (scheduled) return;
        scheduled = true;
        Context app = context.getApplicationContext();
        main.postDelayed(() -> { scheduled = false; request(app); }, 2000);
    }

    public static void request(Context context) {
        Context app = context.getApplicationContext();
        worker.execute(() -> syncNow(app));
    }

    private static void syncNow(Context context) {
        VideoStore store = VideoStore.get(context);
        String origin = store.syncOrigin(), code = store.syncCode();
        if (origin.isEmpty()) { state = State.NOT_PAIRED; return; }
        try {
            JSONArray pending = store.pendingOps();
            for (int start = 0; start < pending.length(); start += BATCH) {
                JSONArray batch = new JSONArray();
                for (int i = start; i < Math.min(pending.length(), start + BATCH); i++) batch.put(pending.get(i));
                post(origin + "/api/sync/ops", code, new JSONObject().put("ops", batch));
                store.dropOps(batch.length());
            }
            JSONObject tv = new JSONObject(get(origin + "/api/sync/state", code));
            boolean changed = store.importLibrary(tv);
            store.markSynced();
            state = State.OK;
            if (changed) main.post(() -> { Listener current = listener; if (current != null) current.libraryChanged(); });
        } catch (CodeRejected rejected) {
            state = State.CODE_REJECTED;
        } catch (Exception unreachable) {
            state = State.TV_UNREACHABLE;
            rediscover(context, origin);
        }
    }

    /** The TV may have a new IP address after a router restart: look for it, at most every 10 minutes. */
    private static void rediscover(Context context, String oldOrigin) {
        long now = System.currentTimeMillis();
        if (now - lastRediscovery < 600_000) return;
        lastRediscovery = now;
        main.post(() -> new cz.petr.bezpecnevideo.share.TvFinder(context).find(found -> {
            if (found.size() != 1 || found.get(0).origin.equals(oldOrigin)) return;
            VideoStore.get(context).updateSyncOrigin(found.get(0).origin);
            request(context);
        }));
    }

    private static final class CodeRejected extends IOException { }

    private static String get(String address, String code) throws IOException {
        HttpURLConnection connection = open(address, code);
        try {
            int status = connection.getResponseCode();
            if (status == 403 || status == 429) throw new CodeRejected();
            if (status != 200) throw new IOException("HTTP " + status);
            return read(connection.getInputStream());
        } finally { connection.disconnect(); }
    }

    private static void post(String address, String code, JSONObject body) throws IOException {
        HttpURLConnection connection = open(address, code);
        try {
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
            int status = connection.getResponseCode();
            if (status == 403 || status == 429) throw new CodeRejected();
            if (status != 200) throw new IOException("HTTP " + status);
        } finally { connection.disconnect(); }
    }

    private static HttpURLConnection open(String address, String code) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(15000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("X-Bezpecne-Video", code == null || code.isEmpty() ? "1" : code);
        return connection;
    }

    private static String read(InputStream input) throws IOException {
        try (InputStream source = input; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = source.read(buffer)) >= 0) {
                bytes.write(buffer, 0, count);
                if (bytes.size() > 4 * 1024 * 1024) throw new IOException("Library too large");
            }
            return bytes.toString(StandardCharsets.UTF_8.name());
        }
    }
}
