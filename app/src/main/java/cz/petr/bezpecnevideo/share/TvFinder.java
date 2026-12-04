package cz.petr.bezpecnevideo.share;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.function.Consumer;

/** Finds TVs that announce "_bezpecnevideo._tcp" in the home network (a few seconds, then reports). */
public final class TvFinder {
    private static final String TYPE = "_bezpecnevideo._tcp";
    private static final long SEARCH_MS = 3500;

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Tv> found = new ArrayList<>();
    private final Queue<NsdServiceInfo> toResolve = new ArrayDeque<>();
    private boolean resolving, finished;
    private NsdManager nsd;
    private NsdManager.DiscoveryListener listener;
    private WifiManager.MulticastLock lock;

    public TvFinder(Context context) { this.context = context.getApplicationContext(); }

    public void find(Consumer<List<Tv>> done) {
        nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        if (wifi != null) {
            lock = wifi.createMulticastLock("bezpecne-video");
            lock.setReferenceCounted(false);
            lock.acquire();
        }
        if (nsd == null) { finish(done); return; }
        listener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) { }
            @Override public void onDiscoveryStopped(String type) { }
            @Override public void onStartDiscoveryFailed(String type, int error) { main.post(() -> finish(done)); }
            @Override public void onStopDiscoveryFailed(String type, int error) { }
            @Override public void onServiceLost(NsdServiceInfo service) { }
            @Override public void onServiceFound(NsdServiceInfo service) {
                main.post(() -> { toResolve.add(service); resolveNext(); });
            }
        };
        try { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener); }
        catch (Exception error) { finish(done); return; }
        main.postDelayed(() -> finish(done), SEARCH_MS);
    }

    /** NsdManager resolves one service at a time on older Android versions. */
    @SuppressWarnings("deprecation")
    private void resolveNext() {
        if (resolving || finished || toResolve.isEmpty()) return;
        resolving = true;
        nsd.resolveService(toResolve.poll(), new NsdManager.ResolveListener() {
            @Override public void onResolveFailed(NsdServiceInfo service, int error) {
                main.post(() -> { resolving = false; resolveNext(); });
            }
            @Override public void onServiceResolved(NsdServiceInfo service) {
                main.post(() -> {
                    resolving = false;
                    String ip = attribute(service.getAttributes(), "ip");
                    if (ip == null && service.getHost() != null) ip = service.getHost().getHostAddress();
                    String origin = ip == null ? null : Tv.normaliseAddress(ip + ":" + service.getPort());
                    if (origin != null) {
                        boolean known = false;
                        for (Tv tv : found) known |= tv.origin.equals(origin);
                        if (!known) found.add(new Tv(service.getServiceName(), origin));
                    }
                    resolveNext();
                });
            }
        });
    }

    private static String attribute(Map<String, byte[]> attributes, String key) {
        byte[] value = attributes == null ? null : attributes.get(key);
        return value == null || value.length == 0 ? null : new String(value, StandardCharsets.UTF_8);
    }

    private void finish(Consumer<List<Tv>> done) {
        if (finished) return;
        finished = true;
        if (nsd != null && listener != null) {
            try { nsd.stopServiceDiscovery(listener); } catch (Exception ignored) { }
        }
        if (lock != null && lock.isHeld()) lock.release();
        done.accept(new ArrayList<>(found));
    }
}
