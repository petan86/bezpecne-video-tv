package cz.petr.bezpecnevideo;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Ephemeral LAN-only parent session. No account, PIN or API key is exposed to the browser. */
final class PhoneVideoServer implements AutoCloseable {
    interface Lookup { JSONObject find(String id) throws Exception; }
    interface Save { boolean add(String profile, String id, String title); }
    interface Administration {
        JSONObject list() throws Exception;
        boolean remove(String profile, String type, String id);
        default String createCategory(String profile, String title) { return null; }
        default boolean moveVideo(String profile, String videoId, String categoryId) { return false; }
        default boolean removeCategory(String profile, String categoryId) { return false; }
        /** Deletes a profile the parent created on the TV; the original profiles cannot be deleted. */
        default boolean removeProfile(String profile) { return false; }
        /** Hides one video from a profile, even when its whole channel is allowed. */
        default boolean blockVideo(String profile, String videoId, String title) { return false; }
        /**
         * One page of an allowed channel's public videos: {"videos": [{"id", "title"}], "next": token}.
         * Null when the channel is not allowed for the profile.
         */
        default JSONObject channelVideos(String profile, String channelId, String pageToken) throws Exception { return null; }
        /** Moves an allowed channel from one profile to another. */
        default boolean moveChannel(String profile, String target, String channelId) { return false; }
    }
    /** Resolves a channel link (/channel/UC…, /@handle…) to its id and name. */
    interface ChannelLookup { VideoStore.Channel find(String link) throws Exception; }
    interface ChannelSave { boolean add(String profile, String channelId, String title); }
    /** The TV side of syncing with paired tablets and phones (see LibrarySync). */
    interface Sync {
        /** The parent PIN of this TV opens pairing; returns the new device's key, or null for a wrong PIN. */
        String pair(String pin, String deviceName);
        /** True when this device is itself paired with another TV and so cannot be a hub. */
        boolean isPairedElsewhere();
        boolean authorized(String key);
        JSONObject state();
        void apply(JSONArray ops);
    }
    /** After this many wrong PINs pairing is locked for PAIR_LOCK_MS. */
    static final int PAIR_ATTEMPTS = 5;
    static final long PAIR_LOCK_MS = TimeUnit.MINUTES.toMillis(5);
    private volatile Sync sync;
    private int pairFailures;
    private long pairLockedUntil;
    private volatile ChannelLookup channelLookup;
    private volatile ChannelSave channelSave;
    private volatile java.util.function.Predicate<String> profileCheck =
            profile -> "matysek".equals(profile) || "filipek".equals(profile) || "hudba".equals(profile);
    private final ServerSocket listener;
    private final String html, script, token, host;
    private final Lookup lookup;
    private final Save save;
    private final Administration administration;
    private final long expiresAt;
    private final Object lifecycle = new Object();
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), runnable -> { Thread thread = new Thread(runnable, "phone-request"); thread.setDaemon(true); return thread; });

    PhoneVideoServer(InetAddress address, String html, String script, Lookup lookup, Save save) throws IOException {
        this(address, html, script, lookup, save, null, TimeUnit.MINUTES.toMillis(10));
    }

    PhoneVideoServer(InetAddress address, String html, String script, Lookup lookup, Save save, long durationMs) throws IOException {
        this(address, html, script, lookup, save, null, durationMs);
    }

    PhoneVideoServer(InetAddress address, String html, String script, Lookup lookup, Save save,
                     Administration administration, long durationMs) throws IOException {
        this(address, html, script, lookup, save, administration, durationMs, 0, false);
    }

    PhoneVideoServer(InetAddress address, String html, String script, Lookup lookup, Save save,
                     Administration administration, long durationMs, int port, boolean directAccess) throws IOException {
        this.html = html; this.lookup = lookup; this.save = save;
        this.administration = administration;
        byte[] bytes = new byte[24]; new SecureRandom().nextBytes(bytes);
        token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        this.script = script.replace("__LAN_SESSION_TOKEN__", directAccess ? token : "");
        listener = new ServerSocket();
        listener.setReuseAddress(true);
        listener.bind(new java.net.InetSocketAddress(address, port), 8);
        listener.setSoTimeout(1000);
        host = address.getHostAddress() + ":" + listener.getLocalPort();
        expiresAt = durationMs < 0 ? Long.MAX_VALUE
                : System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(durationMs);
        Thread thread = new Thread(this::accept, "phone-session");
        thread.setDaemon(true);
        thread.start();
    }

    /** Enables syncing with paired tablets and phones. */
    PhoneVideoServer sync(Sync value) { sync = value; return this; }

    /** Enables allowing whole channels from the browser. */
    PhoneVideoServer channels(ChannelLookup lookup, ChannelSave save) {
        channelLookup = lookup; channelSave = save; return this;
    }

    /** Accepts profiles the parent created on the TV (default: the three original profiles). */
    PhoneVideoServer profiles(java.util.function.Predicate<String> check) {
        profileCheck = check; return this;
    }

    String origin() { return "http://" + host; }
    String link() { return origin() + "/#" + token; }
    boolean isOpen() { return !closed && System.nanoTime() < expiresAt; }

    private void accept() {
        try {
            while (isOpen()) {
                try {
                    Socket socket = listener.accept();
                    socket.setSoTimeout(2000);
                    clients.add(socket);
                    try { workers.execute(() -> handle(socket)); }
                    catch (java.util.concurrent.RejectedExecutionException ignored) { clients.remove(socket); socket.close(); }
                } catch (SocketTimeoutException ignored) { }
            }
        } catch (IOException ignored) { }
        finally { close(); }
    }

    private void handle(Socket socket) {
        try (Socket client = socket) {
            try {
                Request request = Request.read(client.getInputStream());
                if (!isOpen()) { respond(client, 410, "application/json", error("Přístup skončil. Otevřete nový QR kód na TV.")); return; }
                if (!host.equals(request.headers.get("host"))) { respond(client, 403, "text/plain", "Forbidden"); return; }
                if ("GET".equals(request.method) && "/".equals(request.path)) {
                    respond(client, 200, "text/html", html); return;
                }
                if ("GET".equals(request.method) && "/phone.js".equals(request.path)) {
                    respond(client, 200, "text/javascript", script); return;
                }
                if (request.path.startsWith("/api/sync/")) { handleSync(client, request); return; }
                if (!"POST".equals(request.method)) { respond(client, 405, "text/plain", "Method not allowed"); return; }
                String authorization = request.headers.getOrDefault("authorization", "");
                if (!origin().equals(request.headers.get("origin")) || !MessageDigest.isEqual(
                        ("Bearer " + token).getBytes(StandardCharsets.UTF_8), authorization.getBytes(StandardCharsets.UTF_8))) {
                    respond(client, 403, "application/json", error("Přístup není platný. Naskenujte aktuální QR kód na TV.")); return;
                }
                if (!"application/json".equals(request.headers.getOrDefault("content-type", "").split(";", 2)[0].trim())) {
                    respond(client, 415, "application/json", error("Neplatný formát požadavku.")); return;
                }
                JSONObject data = new JSONObject(request.body);
                if ("/api/list".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error("Správa není dostupná.")); return; }
                    respond(client, 200, "application/json", administration.list().toString());
                } else if ("/api/remove".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error("Správa není dostupná.")); return; }
                    String profile = data.optString("profile"), type = data.optString("type"), id = data.optString("id");
                    boolean validProfile = validProfile(profile);
                    boolean validId = (("video".equals(type) || "blocked".equals(type)) && id.matches("[A-Za-z0-9_-]{11}"))
                            || ("channel".equals(type) && id.matches("UC[A-Za-z0-9_-]{22}"));
                    if (!validProfile || !validId) { respond(client, 400, "application/json", error("Neplatná položka.")); return; }
                    boolean removed = administration.remove(profile, type, id);
                    respond(client, removed ? 200 : 500, "application/json",
                            removed ? new JSONObject().put("ok", true).toString() : error("Odebrání se nepodařilo."));
                } else if ("/api/block".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error("Správa není dostupná.")); return; }
                    String profile = data.optString("profile"), id = data.optString("id"), title = data.optString("title").trim();
                    if (!validProfile(profile) || !id.matches("[A-Za-z0-9_-]{11}") || title.length() > 180) {
                        respond(client, 400, "application/json", error("Zkontrolujte video a vybraný profil.")); return;
                    }
                    boolean blocked;
                    synchronized (lifecycle) {
                        if (!isOpen()) { respond(client, 410, "application/json", error("Přístup skončil. Otevřete nový QR kód na TV.")); return; }
                        blocked = administration.blockVideo(profile, id, title.isEmpty() ? "YouTube video " + id : title);
                    }
                    respond(client, blocked ? 200 : 500, "application/json",
                            blocked ? new JSONObject().put("ok", true).toString() : error("Video se nepodařilo skrýt."));
                } else if ("/api/channel/videos".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error("Správa není dostupná.")); return; }
                    String profile = data.optString("profile"), channel = data.optString("channel"), page = data.optString("token");
                    if (!validProfile(profile) || !channel.matches("UC[A-Za-z0-9_-]{22}") || page.length() > 4096) {
                        respond(client, 400, "application/json", error("Neplatný kanál.")); return;
                    }
                    JSONObject videos;
                    try { videos = administration.channelVideos(profile, channel, page); }
                    catch (Exception failed) { respond(client, 502, "application/json", error("Videa kanálu se nepodařilo načíst z YouTube. Zkuste to znovu.")); return; }
                    respond(client, videos == null ? 404 : 200, "application/json",
                            videos == null ? error("Kanál není pro tento profil povolený.") : videos.toString());
                } else if ("/api/channel/move".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error("Správa není dostupná.")); return; }
                    String profile = data.optString("profile"), target = data.optString("target"), channel = data.optString("channel");
                    if (!validProfile(profile) || !validProfile(target) || profile.equals(target) || !channel.matches("UC[A-Za-z0-9_-]{22}")) {
                        respond(client, 400, "application/json", error("Neplatné přesunutí kanálu.")); return;
                    }
                    boolean moved;
                    synchronized (lifecycle) {
                        if (!isOpen()) { respond(client, 410, "application/json", error("Přístup skončil. Otevřete nový QR kód na TV.")); return; }
                        moved = administration.moveChannel(profile, target, channel);
                    }
                    respond(client, moved ? 200 : 400, "application/json",
                            moved ? new JSONObject().put("ok", true).toString() : error("Kanál se nepodařilo přesunout."));
                } else if ("/api/category/create".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error("Správa není dostupná.")); return; }
                    String profile = data.optString("profile"), title = data.optString("title").trim();
                    if (!validProfile(profile) || title.isEmpty() || title.length() > 60) { respond(client, 400, "application/json", error("Zadejte název kategorie (max. 60 znaků).")); return; }
                    String id = administration.createCategory(profile, title);
                    respond(client, id == null ? 500 : 200, "application/json", id == null ? error("Kategorii se nepodařilo vytvořit.") : new JSONObject().put("ok", true).put("id", id).toString());
                } else if ("/api/category/move".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error("Správa není dostupná.")); return; }
                    String profile = data.optString("profile"), id = data.optString("id"), category = data.optString("category");
                    if (!validProfile(profile) || !id.matches("[A-Za-z0-9_-]{11}") || (!category.isEmpty() && !category.matches("[0-9a-fA-F-]{36}"))) { respond(client, 400, "application/json", error("Neplatné přesunutí.")); return; }
                    boolean moved = administration.moveVideo(profile, id, category);
                    respond(client, moved ? 200 : 400, "application/json", moved ? new JSONObject().put("ok", true).toString() : error("Video se nepodařilo přesunout."));
                } else if ("/api/profile/remove".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error("Správa není dostupná.")); return; }
                    String profile = data.optString("profile");
                    if (!validProfile(profile)) { respond(client, 400, "application/json", error("Neplatný profil.")); return; }
                    boolean removed = administration.removeProfile(profile);
                    respond(client, removed ? 200 : 400, "application/json", removed ? new JSONObject().put("ok", true).toString()
                            : error("Tento profil nejde smazat. Smazat jde jen profil vytvořený na TV."));
                } else if ("/api/category/remove".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error("Správa není dostupná.")); return; }
                    String profile = data.optString("profile"), id = data.optString("id");
                    if (!validProfile(profile) || !id.matches("[0-9a-fA-F-]{36}")) { respond(client, 400, "application/json", error("Neplatná kategorie.")); return; }
                    boolean removed = administration.removeCategory(profile, id);
                    respond(client, removed ? 200 : 400, "application/json", removed ? new JSONObject().put("ok", true).toString() : error("Kategorii se nepodařilo odebrat."));
                } else if ("/api/preview".equals(request.path)) {
                    String link = data.optString("url");
                    String id = VideoStore.extractVideoId(link);
                    ChannelLookup channels = channelLookup;
                    if (id == null && channels != null && ChannelIdentity.channelUrl(link) != null) {
                        VideoStore.Channel channel;
                        try { channel = channels.find(link); }
                        catch (Exception failed) { respond(client, 400, "application/json", error("Kanál se nepodařilo načíst. Zkontrolujte odkaz a zkuste to znovu.")); return; }
                        JSONObject result = new JSONObject().put("type", "channel").put("id", channel.id)
                                .put("title", channel.title == null ? "" : channel.title);
                        if (channel.title == null || channel.title.isEmpty())
                            result.put("warning", "Název kanálu se nepodařilo načíst. Můžete ho doplnit ručně.");
                        respond(client, 200, "application/json", result.toString()); return;
                    }
                    if (id == null) { respond(client, 400, "application/json", error(channels != null
                            ? "Vložte odkaz na YouTube video nebo kanál." : "Vložte odkaz na konkrétní YouTube video.")); return; }
                    JSONObject result;
                    try { result = lookup.find(id); }
                    catch (Exception ignored) { result = new JSONObject().put("title", "").put("warning", "Název se nepodařilo načíst. Můžete ho doplnit ručně."); }
                    result.put("id", id);
                    respond(client, 200, "application/json", result.toString());
                } else if ("/api/add".equals(request.path)) {
                    String id = data.optString("id"), title = data.optString("title").trim(), profile = data.optString("profile");
                    boolean channel = "channel".equals(data.optString("type", "video"));
                    ChannelSave channels = channelSave;
                    boolean validId = channel ? channels != null && id.matches("UC[A-Za-z0-9_-]{22}") : id.matches("[A-Za-z0-9_-]{11}");
                    if (!validId || title.length() > 180
                            || !(validProfile(profile) || "both".equals(profile))) {
                        respond(client, 400, "application/json", error(channel ? "Zkontrolujte kanál, název a vybraný profil."
                                : "Zkontrolujte video, název a vybraný profil.")); return;
                    }
                    if (title.isEmpty()) title = channel ? "Povolený kanál" : "YouTube video " + id;
                    boolean success;
                    synchronized (lifecycle) {
                        if (!isOpen()) { respond(client, 410, "application/json", error("Přístup skončil. Otevřete nový QR kód na TV.")); return; }
                        String[] targets = "both".equals(profile) ? new String[]{"matysek", "filipek"} : new String[]{profile};
                        success = true;
                        for (String target : targets) {
                            boolean saved = channel ? channels.add(target, id, title) : save.add(target, id, title);
                            success = success && saved;
                        }
                    }
                    respond(client, success ? 200 : 500, "application/json", success
                            ? new JSONObject().put("ok", true).toString() : error("Uložení se nepodařilo. Zkuste to znovu."));
                } else respond(client, 404, "application/json", error("Neznámá akce."));
            } catch (Exception ignored) {
                try { respond(client, 400, "application/json", error("Neplatný požadavek.")); } catch (IOException ignoredAgain) { }
            }
        } catch (IOException ignored) { }
        finally { clients.remove(socket); }
    }

    private static String error(String message) {
        try { return new JSONObject().put("error", message).toString(); }
        catch (Exception impossible) { return "{}"; }
    }

    /**
     * Sync requests come from the app on a paired device, not from a browser: they carry the device's
     * key in X-Sync-Key instead of the browser session. Pairing itself needs the parent PIN.
     */
    private void handleSync(Socket client, Request request) throws Exception {
        Sync current = sync;
        if (current == null) { respond(client, 404, "application/json", error("Slaďování není dostupné.")); return; }
        if ("/api/sync/pair".equals(request.path) && "POST".equals(request.method)) {
            if (current.isPairedElsewhere()) {
                respond(client, 409, "application/json", error("Toto zařízení je samo propojené s jinou TV.")); return;
            }
            JSONObject data = new JSONObject(request.body);
            String pin = data.optString("pin"), name = data.optString("name");
            String key;
            synchronized (this) {
                long now = System.nanoTime() / 1_000_000;
                if (now < pairLockedUntil) { respond(client, 429, "application/json", error("Příliš mnoho pokusů. Zkuste to za pár minut.")); return; }
                key = pin.matches("[0-9]{4,8}") ? current.pair(pin, name.length() > 60 ? name.substring(0, 60) : name) : null;
                if (key == null) {
                    if (++pairFailures >= PAIR_ATTEMPTS) { pairFailures = 0; pairLockedUntil = now + PAIR_LOCK_MS; }
                    respond(client, 403, "application/json", error("Nesprávný PIN.")); return;
                }
                pairFailures = 0;
            }
            respond(client, 200, "application/json", new JSONObject().put("key", key).toString());
            return;
        }
        if (!current.authorized(request.headers.get("x-sync-key"))) {
            respond(client, 403, "application/json", error("Zařízení není propojené.")); return;
        }
        if ("/api/sync/state".equals(request.path) && "GET".equals(request.method)) {
            respond(client, 200, "application/json", current.state().toString());
        } else if ("/api/sync/ops".equals(request.path) && "POST".equals(request.method)) {
            JSONArray ops = new JSONObject(request.body).optJSONArray("ops");
            if (ops == null) { respond(client, 400, "application/json", error("Neplatné změny.")); return; }
            current.apply(ops);
            respond(client, 200, "application/json", new JSONObject().put("ok", true).toString());
        } else respond(client, 404, "application/json", error("Neznámá akce."));
    }

    private boolean validProfile(String profile) {
        return profile != null && !profile.isEmpty() && profileCheck.test(profile);
    }

    private void respond(Socket socket, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + status + " Response\r\nContent-Type: " + type + "; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\nConnection: close\r\nCache-Control: no-store\r\n"
                + "X-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\n"
                + "Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; "
                + "img-src https://i.ytimg.com data:; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'\r\n\r\n";
        OutputStream output = socket.getOutputStream();
        output.write(headers.getBytes(StandardCharsets.US_ASCII)); output.write(bytes); output.flush();
    }

    @Override public void close() {
        synchronized (lifecycle) { if (closed) return; closed = true; }
        try { listener.close(); } catch (IOException ignored) { }
        for (Socket client : clients) try { client.close(); } catch (IOException ignored) { }
        workers.shutdownNow();
    }

    static final class Request {
        String method, path, body;
        final Map<String, String> headers = new HashMap<>();
        static Request read(InputStream input) throws IOException {
            Request request = new Request();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            int[] remaining = {8192};
            String[] first = line(input, remaining, deadline).split(" ");
            if (first.length != 3 || !"HTTP/1.1".equals(first[2])) throw new IOException("Protocol");
            request.method = first[0]; request.path = first[1];
            String line;
            while (!(line = line(input, remaining, deadline)).isEmpty()) {
                int colon = line.indexOf(':');
                if (colon <= 0) throw new IOException("Header");
                String name = line.substring(0, colon).toLowerCase(Locale.ROOT);
                if (request.headers.put(name, line.substring(colon + 1).trim()) != null) throw new IOException("Duplicate header");
            }
            if (request.headers.containsKey("transfer-encoding")) throw new IOException("Unsupported encoding");
            int length;
            try { length = Integer.parseInt(request.headers.getOrDefault("content-length", "0")); }
            catch (NumberFormatException invalid) { throw new IOException("Length"); }
            if (length < 0 || length > 8192) throw new IOException("Size");
            byte[] bytes = new byte[length];
            for (int offset = 0; offset < length;) {
                if (System.nanoTime() > deadline) throw new IOException("Timeout");
                int count = input.read(bytes, offset, length - offset);
                if (count < 0) throw new IOException("Incomplete body");
                offset += count;
            }
            request.body = new String(bytes, StandardCharsets.UTF_8);
            return request;
        }
        private static String line(InputStream input, int[] remaining, long deadline) throws IOException {
            ByteArrayOutputStream value = new ByteArrayOutputStream();
            int previous = -1;
            while (--remaining[0] >= 0 && System.nanoTime() <= deadline) {
                int next = input.read();
                if (next < 0) throw new IOException("Incomplete headers");
                if (next == '\n') {
                    if (previous != '\r') throw new IOException("Line ending");
                    byte[] bytes = value.toByteArray();
                    return new String(bytes, 0, bytes.length - 1, StandardCharsets.US_ASCII);
                }
                value.write(next); previous = next;
            }
            throw new IOException("Headers too large or slow");
        }
    }
}
