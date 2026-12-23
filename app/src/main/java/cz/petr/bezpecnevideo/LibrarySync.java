package cz.petr.bezpecnevideo;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Keeps a tablet's or phone's profiles and videos the same as the TV's while both are on the home
 * Wi-Fi. Changes made here are queued (VideoStore journal), sent to the TV, and then the TV's state
 * replaces the local copy. Away from home the device keeps working with its copy.
 */
final class LibrarySync {
    /** Told on the main thread after the TV's state changed what this device shows. */
    interface Listener { void libraryChanged(); }

    enum State { NOT_PAIRED, OK, TV_UNREACHABLE, KEY_REJECTED }

    /** Outcome of pairing, for the "Propojit s TV" dialog. */
    enum PairResult { OK, WRONG_PIN, LOCKED, TV_IS_PAIRED, UNREACHABLE }

    /** The server reads at most 8 KiB per request, so changes go in batches below that. */
    private static final int MAX_BATCH_BYTES = 6000;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile Listener listener;
    private static volatile State state = State.NOT_PAIRED;
    private static volatile boolean scheduled;
    private static long lastRediscovery;

    private LibrarySync() { }

    static void setListener(Listener value) { listener = value; }

    static State state() { return state; }

    static boolean paired(Context context) { return !VideoStore.get(context).syncOrigin().isEmpty(); }

    /** Pairs with the TV using its parent PIN; the TV answers with a key only for this device. */
    static void pair(Context context, String origin, String pin, String deviceName, Consumer<PairResult> done) {
        Context app = context.getApplicationContext();
        worker.execute(() -> {
            PairResult result;
            try {
                LanHttp.Response response = LanHttp.post(origin, "/api/sync/pair", null,
                        new JSONObject().put("pin", pin).put("name", deviceName).toString());
                if (response.status == 200) {
                    String key = new JSONObject(response.body).getString("key");
                    VideoStore.get(app).startSync(origin, key);
                    syncNow(app);
                    result = PairResult.OK;
                } else if (response.status == 403) result = PairResult.WRONG_PIN;
                else if (response.status == 429) result = PairResult.LOCKED;
                else if (response.status == 409) result = PairResult.TV_IS_PAIRED;
                else result = PairResult.UNREACHABLE;
            } catch (Exception unreachable) { result = PairResult.UNREACHABLE; }
            PairResult finalResult = result;
            main.post(() -> done.accept(finalResult));
        });
    }

    static void unpair(Context context) {
        VideoStore.get(context).stopSync();
        state = State.NOT_PAIRED;
    }

    /** A local change was just made: sync shortly (changes made in quick succession go together). */
    static void soon(Context context) {
        if (scheduled) return;
        scheduled = true;
        Context app = context.getApplicationContext();
        main.postDelayed(() -> { scheduled = false; request(app); }, 2000);
    }

    static void request(Context context) {
        Context app = context.getApplicationContext();
        if (!paired(app)) { state = State.NOT_PAIRED; return; }
        worker.execute(() -> syncNow(app));
    }

    private static void syncNow(Context context) {
        VideoStore store = VideoStore.get(context);
        String origin = store.syncOrigin(), key = store.syncKey();
        if (origin.isEmpty()) { state = State.NOT_PAIRED; return; }
        try {
            JSONArray pending = store.pendingOps();
            int start = 0;
            while (start < pending.length()) {
                JSONArray batch = new JSONArray();
                int size = 0;
                while (start + batch.length() < pending.length()) {
                    String next = pending.get(start + batch.length()).toString();
                    int bytes = next.getBytes(StandardCharsets.UTF_8).length + 1;
                    if (batch.length() > 0 && size + bytes > MAX_BATCH_BYTES) break;
                    batch.put(pending.get(start + batch.length()));
                    size += bytes;
                }
                check(LanHttp.post(origin, "/api/sync/ops", key, new JSONObject().put("ops", batch).toString()));
                store.dropOps(batch.length());
                start += batch.length();
            }
            LanHttp.Response tv = check(LanHttp.get(origin, "/api/sync/state", key));
            boolean changed = store.importLibrary(new JSONObject(tv.body));
            store.markSynced();
            state = State.OK;
            if (changed) main.post(() -> { Listener current = listener; if (current != null) current.libraryChanged(); });
        } catch (KeyRejected rejected) {
            state = State.KEY_REJECTED;
        } catch (Exception unreachable) {
            state = State.TV_UNREACHABLE;
            rediscover(context, origin);
        }
    }

    private static LanHttp.Response check(LanHttp.Response response) throws IOException {
        if (response.status == 403) throw new KeyRejected();
        if (response.status != 200) throw new IOException("HTTP " + response.status);
        return response;
    }

    /**
     * The TV may have a new IP address after a router restart: look for it as soon as it stops
     * answering, then at most once a minute while it stays unreachable.
     */
    private static final long REDISCOVERY_INTERVAL_MS = 60_000;

    private static void rediscover(Context context, String oldOrigin) {
        long now = System.currentTimeMillis();
        if (lastRediscovery != 0 && now - lastRediscovery < REDISCOVERY_INTERVAL_MS) return;
        lastRediscovery = now;
        main.post(() -> new TvFinder(context).find(found -> {
            if (found.size() != 1 || found.get(0).origin.equals(oldOrigin)) return;
            VideoStore.get(context).updateSyncOrigin(found.get(0).origin);
            request(context);
        }));
    }

    private static final class KeyRejected extends IOException { }
}
