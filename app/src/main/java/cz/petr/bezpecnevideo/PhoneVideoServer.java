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

/** Ephemeral LAN-only parent session. No account or PIN is exposed to the browser. */
final class PhoneVideoServer implements AutoCloseable {
    interface Lookup { JSONObject find(String id) throws Exception; }
    interface Save { boolean add(String profile, String id, String title); }
    interface Administration {
        JSONObject list() throws Exception;
        boolean remove(String profile, String type, String id);
        default String createCategory(String profile, String title, String emoji, String color) { return null; }
        default boolean editCategory(String profile, String categoryId, String title, String emoji, String color) { return false; }
        default boolean moveVideo(String profile, String videoId, String categoryId) { return false; }
        default boolean removeCategory(String profile, String categoryId) { return false; }
        /** Deletes a profile the parent created on the TV; the original profiles cannot be deleted. */
        default boolean removeProfile(String profile) { return false; }
    }
    /** Household sync with tablets and phones paired with this TV. */
    interface Sync {
        JSONObject state() throws Exception;
        /** Applies changes made on another device; returns how many were applied. */
        int apply(JSONArray changes) throws Exception;
    }
    private volatile Sync sync;
    /** Resolves a channel link (/channel/UC…, /@handle…) to its id and name. */
    interface ChannelLookup { VideoStore.Channel find(String link) throws Exception; }
    interface ChannelSave { boolean add(String profile, String channelId, String title); }
    private volatile ChannelLookup channelLookup;
    private volatile ChannelSave channelSave;
    /** Page opened by the iPhone shortcut: /sdilet?url=… with big profile buttons. */
    private volatile String shareHtml, shareScript;
    private volatile java.util.function.Predicate<String> profileCheck =
            profile -> "matysek".equals(profile) || "filipek".equals(profile) || "hudba".equals(profile);
    private final ServerSocket listener;
    private final String html, script, host;
    /** Session token of browser pages; replaced when the parent issues a new pairing code. */
    private volatile String token;
    /** Pairing code shown in the TV parent area; null = home network is trusted (no code). */
    private volatile java.util.function.Supplier<String> pairingCode;
    private int failedCodes;
    private long codesLockedUntil;
    private static final int MAX_FAILED_CODES = 10;
    private static final long CODE_LOCK_MS = 60_000;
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

    /** Enables allowing whole channels from the browser. */
    PhoneVideoServer channels(ChannelLookup lookup, ChannelSave save) {
        channelLookup = lookup; channelSave = save; return this;
    }

    /**
     * Requires the TV's pairing code: browsers exchange it at /api/pair for the session token, the
     * phone share clients send it in X-Bezpecne-Video. Ten wrong codes lock code checks for a minute.
     */
    PhoneVideoServer pairing(java.util.function.Supplier<String> code) {
        pairingCode = code; return this;
    }

    PhoneVideoServer sync(Sync value) { sync = value; return this; }

    PhoneVideoServer sharePage(String html, String script) {
        shareHtml = html; shareScript = script; return this;
    }

    /** Invalidates all browser sessions, e.g. after a new pairing code was issued. */
    void rotateToken() {
        byte[] bytes = new byte[24]; new SecureRandom().nextBytes(bytes);
        token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private enum CodeCheck { OK, WRONG, LOCKED }

    private synchronized CodeCheck checkCode(String given) {
        long now = System.nanoTime();
        if (codesLockedUntil != 0 && now < codesLockedUntil) return CodeCheck.LOCKED;
        java.util.function.Supplier<String> supplier = pairingCode;
        String expected = supplier == null ? null : supplier.get();
        if (expected != null && given != null && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), given.trim().replace(" ", "").getBytes(StandardCharsets.UTF_8))) {
            failedCodes = 0; codesLockedUntil = 0;
            return CodeCheck.OK;
        }
        if (++failedCodes >= MAX_FAILED_CODES) {
            failedCodes = 0;
            codesLockedUntil = now + TimeUnit.MILLISECONDS.toNanos(CODE_LOCK_MS);
        }
        return CodeCheck.WRONG;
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
                if (!isOpen()) { respond(client, 410, "application/json", error(L.t("Přístup skončil. Otevřete nový QR kód na TV.", "Access has ended. Open the new QR code in the app."))); return; }
                if (!host.equals(request.headers.get("host"))) { respond(client, 403, "text/plain", "Forbidden"); return; }
                if (request.path.startsWith("/api/share/")) { handleShare(client, request); return; }
                if (request.path.startsWith("/api/sync/")) { handleSync(client, request); return; }
                if ("GET".equals(request.method) && "/".equals(request.path)) {
                    respond(client, 200, "text/html", html); return;
                }
                String page = request.path.split("\\?", 2)[0];
                if ("GET".equals(request.method) && "/sdilet".equals(page) && shareHtml != null) {
                    respond(client, 200, "text/html", shareHtml); return;
                }
                if ("GET".equals(request.method) && "/share.js".equals(page) && shareScript != null) {
                    respond(client, 200, "text/javascript", shareScript); return;
                }
                if ("GET".equals(request.method) && "/phone.js".equals(request.path)) {
                    respond(client, 200, "text/javascript", script); return;
                }
                if (!"POST".equals(request.method)) { respond(client, 405, "text/plain", "Method not allowed"); return; }
                if ("/api/pair".equals(request.path)) { pair(client, request); return; }
                String authorization = request.headers.getOrDefault("authorization", "");
                if (!origin().equals(request.headers.get("origin")) || !MessageDigest.isEqual(
                        ("Bearer " + token).getBytes(StandardCharsets.UTF_8), authorization.getBytes(StandardCharsets.UTF_8))) {
                    respond(client, 403, "application/json", error(L.t("Přístup není platný. Naskenujte aktuální QR kód na TV.", "Access is not valid. Scan the current QR code in the app."))); return;
                }
                if (!"application/json".equals(request.headers.getOrDefault("content-type", "").split(";", 2)[0].trim())) {
                    respond(client, 415, "application/json", error(L.t("Neplatný formát požadavku.", "Invalid request format."))); return;
                }
                JSONObject data = new JSONObject(request.body);
                if ("/api/list".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error(L.t("Správa není dostupná.", "Management is not available."))); return; }
                    respond(client, 200, "application/json", administration.list().toString());
                } else if ("/api/remove".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error(L.t("Správa není dostupná.", "Management is not available."))); return; }
                    String profile = data.optString("profile"), type = data.optString("type"), id = data.optString("id");
                    boolean validProfile = validProfile(profile);
                    boolean validId = ("video".equals(type) && id.matches("[A-Za-z0-9_-]{11}"))
                            || ("channel".equals(type) && id.matches("UC[A-Za-z0-9_-]{22}"));
                    if (!validProfile || !validId) { respond(client, 400, "application/json", error(L.t("Neplatná položka.", "Invalid item."))); return; }
                    boolean removed = administration.remove(profile, type, id);
                    respond(client, removed ? 200 : 500, "application/json",
                            removed ? new JSONObject().put("ok", true).toString() : error(L.t("Odebrání se nepodařilo.", "Removing failed.")));
                } else if ("/api/category/create".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error(L.t("Správa není dostupná.", "Management is not available."))); return; }
                    String profile = data.optString("profile"), title = data.optString("title").trim();
                    if (!validProfile(profile) || title.isEmpty() || title.length() > 60) { respond(client, 400, "application/json", error(L.t("Zadejte název kategorie (max. 60 znaků).", "Enter a category name (max. 60 characters)."))); return; }
                    String id = administration.createCategory(profile, title, data.optString("emoji"), data.optString("color"));
                    respond(client, id == null ? 500 : 200, "application/json", id == null ? error(L.t("Kategorii se nepodařilo vytvořit.", "The category could not be created.")) : new JSONObject().put("ok", true).put("id", id).toString());
                } else if ("/api/category/edit".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error(L.t("Správa není dostupná.", "Management is not available."))); return; }
                    String profile = data.optString("profile"), id = data.optString("id"), title = data.optString("title").trim();
                    if (!validProfile(profile) || !id.matches("[0-9a-fA-F-]{36}") || title.isEmpty() || title.length() > 60) { respond(client, 400, "application/json", error(L.t("Zadejte název kategorie (max. 60 znaků).", "Enter a category name (max. 60 characters)."))); return; }
                    boolean edited = administration.editCategory(profile, id, title, data.optString("emoji"), data.optString("color"));
                    respond(client, edited ? 200 : 400, "application/json", edited ? new JSONObject().put("ok", true).toString() : error(L.t("Kategorii se nepodařilo upravit.", "The category could not be changed.")));
                } else if ("/api/category/move".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error(L.t("Správa není dostupná.", "Management is not available."))); return; }
                    String profile = data.optString("profile"), id = data.optString("id"), category = data.optString("category");
                    if (!validProfile(profile) || !id.matches("[A-Za-z0-9_-]{11}") || (!category.isEmpty() && !category.matches("[0-9a-fA-F-]{36}"))) { respond(client, 400, "application/json", error(L.t("Neplatné přesunutí.", "Invalid move."))); return; }
                    boolean moved = administration.moveVideo(profile, id, category);
                    respond(client, moved ? 200 : 400, "application/json", moved ? new JSONObject().put("ok", true).toString() : error(L.t("Video se nepodařilo přesunout.", "The video could not be moved.")));
                } else if ("/api/profile/remove".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error(L.t("Správa není dostupná.", "Management is not available."))); return; }
                    String profile = data.optString("profile");
                    if (!validProfile(profile)) { respond(client, 400, "application/json", error(L.t("Neplatný profil.", "Invalid profile."))); return; }
                    boolean removed = administration.removeProfile(profile);
                    respond(client, removed ? 200 : 400, "application/json", removed ? new JSONObject().put("ok", true).toString()
                            : error(L.t("Tento profil nejde smazat. Smazat jde jen profil vytvořený na TV.", "This profile cannot be deleted.")));
                } else if ("/api/category/remove".equals(request.path)) {
                    if (administration == null) { respond(client, 404, "application/json", error(L.t("Správa není dostupná.", "Management is not available."))); return; }
                    String profile = data.optString("profile"), id = data.optString("id");
                    if (!validProfile(profile) || !id.matches("[0-9a-fA-F-]{36}")) { respond(client, 400, "application/json", error(L.t("Neplatná kategorie.", "Invalid category."))); return; }
                    boolean removed = administration.removeCategory(profile, id);
                    respond(client, removed ? 200 : 400, "application/json", removed ? new JSONObject().put("ok", true).toString() : error(L.t("Kategorii se nepodařilo odebrat.", "The category could not be removed.")));
                } else if ("/api/preview".equals(request.path)) {
                    String link = data.optString("url");
                    String id = VideoStore.extractVideoId(link);
                    ChannelLookup channels = channelLookup;
                    if (id == null && channels != null && ChannelIdentity.channelUrl(link) != null) {
                        VideoStore.Channel channel;
                        try { channel = channels.find(link); }
                        catch (Exception failed) { respond(client, 400, "application/json", error(L.t("Kanál se nepodařilo načíst. Zkuste odkaz ve tvaru youtube.com/channel/UC…, nebo přidejte konkrétní video.", "The channel could not be loaded. Try a youtube.com/channel/UC… link, or add a single video."))); return; }
                        JSONObject result = new JSONObject().put("type", "channel").put("id", channel.id)
                                .put("title", channel.title == null ? "" : channel.title);
                        if (channel.title == null || channel.title.isEmpty())
                            result.put("warning", L.t("Název kanálu se nepodařilo načíst. Můžete ho doplnit ručně.", "The channel name could not be loaded. You can fill it in by hand."));
                        respond(client, 200, "application/json", result.toString()); return;
                    }
                    if (id == null) { respond(client, 400, "application/json", error(channels != null
                            ? "Vložte odkaz na YouTube video nebo kanál." : L.t("Vložte odkaz na konkrétní YouTube video.", "Paste a link to a specific YouTube video."))); return; }
                    JSONObject result;
                    try { result = lookup.find(id); }
                    catch (Exception failed) {
                        if (YouTubePreview.unplayable(failed)) result = new JSONObject().put("title", "").put("unplayable", true)
                                .put("warning", YouTubePreview.unplayableWarning());
                        else result = new JSONObject().put("title", "").put("warning", L.t("Název se nepodařilo načíst. Můžete ho doplnit ručně.", "The title could not be loaded. You can type it in.")); }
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
                                : L.t("Zkontrolujte video, název a vybraný profil.", "Check the video, title and selected profile."))); return;
                    }
                    if (title.isEmpty()) title = channel ? "Povolený kanál" : "YouTube video " + id;
                    boolean success;
                    synchronized (lifecycle) {
                        if (!isOpen()) { respond(client, 410, "application/json", error(L.t("Přístup skončil. Otevřete nový QR kód na TV.", "Access has ended. Open the new QR code in the app."))); return; }
                        String[] targets = "both".equals(profile) ? new String[]{"matysek", "filipek"} : new String[]{profile};
                        success = true;
                        for (String target : targets) {
                            boolean saved = channel ? channels.add(target, id, title) : save.add(target, id, title);
                            success = success && saved;
                        }
                    }
                    respond(client, success ? 200 : 500, "application/json", success
                            ? new JSONObject().put("ok", true).toString() : error(L.t("Uložení se nepodařilo. Zkuste to znovu.", "Saving failed. Try again.")));
                } else respond(client, 404, "application/json", error(L.t("Neznámá akce.", "Unknown action.")));
            } catch (Exception ignored) {
                try { respond(client, 400, "application/json", error(L.t("Neplatný požadavek.", "Invalid request."))); } catch (IOException ignoredAgain) { }
            }
        } catch (IOException ignored) { }
        finally { clients.remove(socket); }
    }

    /** Browser page: exchanges the pairing code shown on the TV for this server's session token. */
    private void pair(Socket client, Request request) throws Exception {
        if (pairingCode == null) { respond(client, 404, "application/json", error(L.t("Párování není zapnuté.", "Pairing is not enabled."))); return; }
        if (!origin().equals(request.headers.get("origin"))
                || !"application/json".equals(request.headers.getOrDefault("content-type", "").split(";", 2)[0].trim())) {
            respond(client, 403, "application/json", error(L.t("Neplatný požadavek.", "Invalid request."))); return;
        }
        CodeCheck check = checkCode(new JSONObject(request.body).optString("code"));
        if (check == CodeCheck.LOCKED) { respond(client, 429, "application/json", error(L.t("Příliš mnoho chybných pokusů. Zkuste to za minutu.", "Too many wrong attempts. Try again in a minute."))); return; }
        if (check == CodeCheck.WRONG) { respond(client, 403, "application/json", error(L.t("Kód nesouhlasí. Najdete ho na TV ve Správci.", "Wrong code. You will find it in the app's Parent area."))); return; }
        respond(client, 200, "application/json", new JSONObject().put("token", token).toString());
    }

    /**
     * Sharing from the YouTube app on a phone (iPhone shortcut or the Android share app). Not a browser,
     * so no session token: writes require the custom header X-Bezpecne-Video: 1, which a web page from
     * another site cannot send here without a CORS preflight this server never allows.
     */
    private void handleShare(Socket client, Request request) throws Exception {
        if (administration == null) { respond(client, 404, "text/plain", L.t("Sdílení není dostupné.", "Sharing is not available.")); return; }
        if (pairingCode != null) {
            CodeCheck check = checkCode(request.headers.get("x-bezpecne-video"));
            if (check == CodeCheck.LOCKED) { respond(client, 429, "text/plain", L.t("Příliš mnoho chybných pokusů. Zkuste to za minutu.", "Too many wrong attempts. Try again in a minute.")); return; }
            if (check == CodeCheck.WRONG) {
                respond(client, 403, "text/plain", L.t("Chybí nebo nesouhlasí kód z TV (Správce). Pošlete ho v hlavičce X-Bezpecne-Video.", "The code from the app (Parent area) is missing or wrong. Send it in the X-Bezpecne-Video header."));
                return;
            }
        }
        JSONArray profiles = administration.list().optJSONArray("profiles");
        if (profiles == null) profiles = new JSONArray();
        if ("GET".equals(request.method) && "/api/share/profiles".equals(request.path)) {
            JSONArray list = new JSONArray();
            for (int i = 0; i < profiles.length(); i++) {
                JSONObject profile = profiles.getJSONObject(i);
                list.put(new JSONObject().put("id", profile.getString("id")).put("name", profile.optString("name"))
                        .put("emoji", profile.optString("emoji")));
            }
            respond(client, 200, "application/json", new JSONObject().put("profiles", list).toString());
            return;
        }
        if ("GET".equals(request.method) && "/api/share/profiles.txt".equals(request.path)) {
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < profiles.length(); i++) names.append(i == 0 ? "" : "\n").append(profiles.getJSONObject(i).optString("name"));
            respond(client, 200, "text/plain", names.toString());
            return;
        }
        if (!"POST".equals(request.method) || !"/api/share/add".equals(request.path)) {
            respond(client, 404, "text/plain", L.t("Neznámá akce.", "Unknown action.")); return;
        }
        if (pairingCode == null && !"1".equals(request.headers.get("x-bezpecne-video"))) {
            respond(client, 403, "text/plain", L.t("Chybí hlavička X-Bezpecne-Video: 1.", "Missing X-Bezpecne-Video: 1 header.")); return;
        }
        if (!"application/json".equals(request.headers.getOrDefault("content-type", "").split(";", 2)[0].trim())) {
            respond(client, 415, "text/plain", L.t("Pošlete požadavek jako JSON.", "Send the request as JSON.")); return;
        }
        JSONObject data = new JSONObject(request.body);
        String profile = matchProfile(profiles, data.optString("profile"));
        if (profile == null) { respond(client, 400, "text/plain", "Profil „" + data.optString("profile") + "“ na TV neexistuje."); return; }
        String profileName = profileName(profiles, profile);
        String link = firstLink(data.optString("url"));
        String typedTitle = data.optString("title").trim();
        if (typedTitle.length() > 180) typedTitle = typedTitle.substring(0, 180);
        String videoId = VideoStore.extractVideoId(link);
        if (videoId != null) {
            String title = typedTitle, warning = "";
            if (title.isEmpty()) {
                try { title = lookup.find(videoId).optString("title"); }
                catch (Exception failed) { if (YouTubePreview.unplayable(failed)) warning = "\n⚠ " + YouTubePreview.unplayableWarning(); }
                if (title.isEmpty()) title = "YouTube video " + videoId;
            }
            boolean saved;
            synchronized (lifecycle) { saved = isOpen() && save.add(profile, videoId, title); }
            respond(client, saved ? 200 : 500, "text/plain", saved ? L.t("✓ Přidáno – ", "✓ Added – ") + profileName + ": " + title + warning
                    : L.t("Video se nepodařilo uložit.", "The video could not be saved."));
            return;
        }
        ChannelLookup channels = channelLookup;
        ChannelSave channelSaver = channelSave;
        if (channels != null && channelSaver != null && ChannelIdentity.channelUrl(link) != null) {
            VideoStore.Channel channel;
            try { channel = channels.find(link); }
            catch (Exception failed) {
                respond(client, 400, "text/plain", L.t("Kanál se nepodařilo načíst. Sdílejte raději konkrétní video.",
                        "The channel could not be loaded. Share a single video instead.")); return;
            }
            String title = !typedTitle.isEmpty() ? typedTitle
                    : channel.title == null || channel.title.isEmpty() ? "Povolený kanál" : channel.title;
            boolean saved;
            synchronized (lifecycle) { saved = isOpen() && channelSaver.add(profile, channel.id, title); }
            respond(client, saved ? 200 : 500, "text/plain", saved ? "✓ Povolen celý kanál – " + profileName + ": " + title
                    : "Kanál se nepodařilo uložit.");
            return;
        }
        respond(client, 400, "text/plain", L.t("Tohle není odkaz na YouTube video ani kanál.", "This is not a link to a YouTube video."));
    }

    /** Tablets and phones paired with the TV: GET the shared library, POST their queued changes. */
    private void handleSync(Socket client, Request request) throws Exception {
        Sync current = sync;
        if (current == null) { respond(client, 404, "application/json", error(L.t("Sladění není dostupné.", "Sync is not available."))); return; }
        if (pairingCode != null) {
            CodeCheck check = checkCode(request.headers.get("x-bezpecne-video"));
            if (check == CodeCheck.LOCKED) { respond(client, 429, "application/json", error(L.t("Příliš mnoho chybných pokusů.", "Too many wrong attempts."))); return; }
            if (check == CodeCheck.WRONG) { respond(client, 403, "application/json", error(L.t("Kód z TV nesouhlasí.", "Wrong code."))); return; }
        } else if (!"1".equals(request.headers.get("x-bezpecne-video"))) {
            respond(client, 403, "application/json", error(L.t("Chybí hlavička X-Bezpecne-Video.", "Missing X-Bezpecne-Video header."))); return;
        }
        if ("GET".equals(request.method) && "/api/sync/state".equals(request.path)) {
            respond(client, 200, "application/json", current.state().toString()); return;
        }
        if ("POST".equals(request.method) && "/api/sync/ops".equals(request.path)) {
            if (!"application/json".equals(request.headers.getOrDefault("content-type", "").split(";", 2)[0].trim())) {
                respond(client, 415, "application/json", error(L.t("Pošlete JSON.", "Send JSON."))); return;
            }
            JSONArray changes = new JSONObject(request.body).optJSONArray("ops");
            if (changes == null || changes.length() > 100) { respond(client, 400, "application/json", error(L.t("Neplatné změny.", "Invalid changes."))); return; }
            int applied;
            synchronized (lifecycle) { applied = current.apply(changes); }
            respond(client, 200, "application/json", new JSONObject().put("ok", true).put("applied", applied).toString());
            return;
        }
        respond(client, 404, "application/json", error(L.t("Neznámá akce.", "Unknown action.")));
    }

    /** Accepts a profile id, its name ("Matýsek"), or name with emoji ("🦊 Matýsek"), ignoring case. */
    static String matchProfile(JSONArray profiles, String value) throws Exception {
        String wanted = value == null ? "" : value.trim();
        if (wanted.isEmpty()) return null;
        for (int i = 0; i < profiles.length(); i++) {
            JSONObject profile = profiles.getJSONObject(i);
            String id = profile.getString("id"), name = profile.optString("name"), emoji = profile.optString("emoji");
            if (wanted.equals(id) || wanted.equalsIgnoreCase(name) || wanted.equalsIgnoreCase((emoji + " " + name).trim()))
                return validProfileStatic(id) ? id : null;
        }
        return null;
    }

    private static boolean validProfileStatic(String id) { return id.matches("[a-z0-9]{1,24}"); }

    private static String profileName(JSONArray profiles, String id) throws Exception {
        for (int i = 0; i < profiles.length(); i++)
            if (id.equals(profiles.getJSONObject(i).getString("id"))) return profiles.getJSONObject(i).optString("name", id);
        return id;
    }

    /** The YouTube app shares "Title https://youtu.be/…"; take the first link in the text. */
    static String firstLink(String text) {
        if (text == null) return "";
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("https?://\\S+").matcher(text);
        return matcher.find() ? matcher.group() : text.trim();
    }

    private static String error(String message) {
        try { return new JSONObject().put("error", message).toString(); }
        catch (Exception impossible) { return "{}"; }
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
            if (length < 0 || length > 65536) throw new IOException("Size");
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
