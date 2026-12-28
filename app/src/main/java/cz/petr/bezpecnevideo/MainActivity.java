package cz.petr.bezpecnevideo;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.json.JSONObject;
import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MainActivity extends Activity {
    private static final int NAVY = Color.rgb(20, 33, 61);
    private static final int ORANGE = Color.rgb(252, 163, 17);
    private static final int DARK = Color.rgb(14, 16, 21);
    private static final int SURFACE = Color.rgb(28, 31, 38);
    private static final String SLIVKI_CHANNEL = "UCAugiH1MZcHcsbnWv31JrOg";
    private static final String PAW_PATROL_CZECH_CHANNEL = "UCW1ve7KG4v-MSKkaf0Oq1Mg";
    private static final String CRUNCHLABS_CHANNEL = "UCY1kMZp36IQSyNx_9h4mpCg";
    private static final String EVERY_BRICK_CHANNEL = "UC_F-J5mjvV80iU9NVz32alg";
    private static final String KIDIBLI_CHANNEL = "UCUmv8pEGQInRObxBiB7ZMsg";
    private VideoStore store;
    private WatchHistory history;
    private VideoGallery currentGallery;
    private final Handler playbackHandler = new Handler(Looper.getMainLooper());
    private PlaybackSession playbackSession;
    private NativeYouTubePlayer nativePlayer;
    private long playbackGeneration;
    /** False while the app is in the background: no next video may start then. */
    private boolean inForeground;
    private final Runnable progressPoll = new Runnable() {
        @Override public void run() {
            if (nativePlayer != null && playbackSession != null) {
                nativePlayer.reportProgress(false);
                playbackHandler.postDelayed(this, 5000);
            } else if (webView == retainedPlayer && playbackSession != null) {
                captureProgress(false);
                playbackHandler.postDelayed(this, 5000);
            }
        }
    };
    private String activeProfile;
    private String activeChannelFilter;
    private WebView webView;
    private WebView retainedPlayer;
    private View retainedLibrary;
    private String requestedVideo;
    private final ChannelCatalog catalog = new ChannelCatalog();
    private final ExecutorService channelExecutor = Executors.newFixedThreadPool(3);
    private final Map<String, List<VideoStore.Video>> channelCache = new ConcurrentHashMap<>();
    private final Map<String, Long> channelCacheTime = new ConcurrentHashMap<>();
    private FrameLayout root;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private boolean adminSearch;
    private long searchGeneration;
    private PhoneVideoServer phoneServer;
    private boolean phoneStopped;
    private final Runnable startLan = new Runnable() {
        @Override public void run() {
            if (isDestroyed()) return;
            try { ensurePhoneServer(); }
            catch (Exception error) { playbackHandler.postDelayed(this, 5000); }
        }
    };
    private boolean onProfilePicker;
    private final AppUpdater updater = new AppUpdater(this);
    private android.net.nsd.NsdManager.RegistrationListener announcement;
    /**
     * While the app is open on a paired tablet, fetch the TV's changes every 15 seconds: one small
     * request on the home network, and the screen is redrawn only when something actually changed.
     */
    private static final long SYNC_INTERVAL_MS = 15_000;
    private final Runnable periodicSync = new Runnable() {
        @Override public void run() {
            LibrarySync.request(MainActivity.this);
            playbackHandler.postDelayed(this, SYNC_INTERVAL_MS);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store = VideoStore.get(this);
        LibrarySync.setListener(this::libraryChangedFromTv);
        history = new WatchHistory(this);
        root = new FrameLayout(this);
        setContentView(root);
        warmUpYouTube();
        showProfilePicker();
        playbackHandler.post(startLan);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void warmUpYouTube() {
        WebView warmup = new WebView(this);
        warmup.getSettings().setJavaScriptEnabled(true);
        warmup.getSettings().setDomStorageEnabled(true);
        warmup.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
        warmup.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                view.stopLoading();
                view.destroy();
            }
        });
        warmup.loadUrl("https://www.youtube.com/generate_204");
    }

    private void showProfilePicker() {
        adminSearch = false;
        currentGallery = null;
        activeProfile = null;
        // One tile per profile plus a PIN-protected parent tile. Holding OK on any tile also opens
        // the parent area. Many profiles scroll horizontally.
        LinearLayout tiles = new LinearLayout(this);
        tiles.setOrientation(LinearLayout.HORIZONTAL);
        tiles.setGravity(Gravity.CENTER);
        List<VideoStore.Profile> profiles = store.profiles();
        int width = profiles.size() <= 3 ? 250 : 200, height = profiles.size() <= 3 ? 230 : 200;
        Button first = null;
        for (VideoStore.Profile profile : profiles) {
            Button tile = profileButton(profile.emoji, profile.name, profile.color, profile.id);
            if (first == null) first = tile;
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(width), dp(height));
            size.setMargins(dp(14), 0, dp(14), 0);
            tiles.addView(tile, size);
        }
        Button parent = profileButton("⚙", "Správce", Color.rgb(70, 74, 86), null);
        parent.setTextSize(24);
        parent.setContentDescription("Rodičovská správa – přidat video nebo profil");
        parent.setOnClickListener(v -> requestPin(this::showParentArea));
        LinearLayout.LayoutParams parentSize = new LinearLayout.LayoutParams(dp(150), dp(height));
        parentSize.setMargins(dp(14), 0, dp(14), 0);
        tiles.addView(parent, parentSize);
        android.widget.HorizontalScrollView scroller = new android.widget.HorizontalScrollView(this);
        scroller.setFillViewport(true);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setBackgroundColor(DARK);
        scroller.addView(tiles, new FrameLayout.LayoutParams(-2, -1));
        render(scroller);
        if (first != null) first.requestFocus();
        onProfilePicker = true;
        updater.checkQuietly(() -> onProfilePicker && !isFinishing());
    }

    private Button profileButton(String emoji, String name, int color, String profile) {
        Button button = button(emoji + "\n" + name, color);
        button.setTextSize(name.length() > 9 ? 24 : 34);
        button.setLineSpacing(dp(6), 1f);
        button.setOnClickListener(v -> { activeProfile = profile; activeChannelFilter = null; showLibrary(); });
        button.setOnLongClickListener(v -> { requestPin(this::showParentArea); return true; });
        button.setContentDescription("Otevřít profil " + name);
        button.setMaxLines(3);
        button.setAllCaps(false);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setPadding(dp(20), dp(12), dp(20), dp(12));
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
        button.setFocusable(true);
        button.setOnFocusChangeListener((v, focused) -> {
            v.setForeground(focused ? focusRing(12) : null);
            v.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(120).start();
        });
        return button;
    }

    /** Oranžový obrys vybrané dlaždice: kreslí se přes ni, takže ho nepřekryje barva profilu ani kanálu. */
    private GradientDrawable focusRing(int radiusDp) {
        GradientDrawable ring = new GradientDrawable();
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(5), ORANGE);
        ring.setCornerRadius(dp(radiusDp));
        return ring;
    }

    private void showLibrary() {
        // With the YouTube player chosen, load it in the background now so the first video starts at once.
        if (prefersFallbackPlayer()) ensureFallbackPlayer();
        List<VideoStore.Video> videos = new ArrayList<>();
        if (historyOpen()) videos.addAll(watchedVideos(activeProfile));
        else if (activeChannelFilter == null) videos.addAll(store.videos(activeProfile));
        else if (activeChannelFilter.startsWith("category:")) {
            String categoryId = activeChannelFilter.substring("category:".length());
            for (VideoStore.Video video : store.videos(activeProfile))
                if (categoryId.equals(video.categoryId)) videos.add(video);
        } else if (OTHER_FILTER.equals(activeChannelFilter)) videos.addAll(otherVideos(activeProfile));
        if (builtIn(activeProfile, CRUNCHLABS_CHANNEL)
                && (activeChannelFilter == null || CRUNCHLABS_CHANNEL.equals(activeChannelFilter))) {
            boolean alreadyAdded = false;
            for (VideoStore.Video video : videos) {
                if ("16LuvR2CARA".equals(video.id)) { alreadyAdded = true; break; }
            }
            if (!alreadyAdded) videos.add(new VideoStore.Video("16LuvR2CARA",
                    "Inside Disney’s Secret Engineering Lab  •  CrunchLabs – český dabing", CRUNCHLABS_CHANNEL));
        }
        LinearLayout content = page();
        content.addView(tvHomeHeader());
        content.addView(space(12));
        content.addView(categoryRow());
        content.addView(space(18));
        if (historyOpen() && !videos.isEmpty()) content.addView(restoreAllButton());
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        VideoGallery grid = new VideoGallery(this, content, footer, this::play, this::videoOptions);
        String galleryProfile = activeProfile;
        grid.hideWhen(video -> store.isVideoBlocked(galleryProfile, video.id));
        currentGallery = grid;
        content = footer;
        content.setTag(grid);
        grid.addVideos(videos, 0);
        applyWatched(grid);
        refreshHistory();
        TextView loading = text("Načítám náhledy z povolených kanálů…", 17, Color.LTGRAY);
        loading.setPadding(0, dp(24), 0, dp(24));
        content.addView(loading, wide());
        render(grid);
        Set<String> displayed = new HashSet<>();
        for (VideoStore.Video video : videos) displayed.add(video.id);
        int channelCount = 0;
        if (builtIn(activeProfile, SLIVKI_CHANNEL) && isChannelVisible(SLIVKI_CHANNEL)) {
            channelCount++;
            loadChannelFeed(SLIVKI_CHANNEL, "Toto je Slivki", 0, content, grid, loading, displayed);
        }
        if (builtIn(activeProfile, CRUNCHLABS_CHANNEL) && isChannelVisible(CRUNCHLABS_CHANNEL)) {
            channelCount++;
            loadChannelFeed(CRUNCHLABS_CHANNEL, "CrunchLabs – český dabing", 0, content, grid, loading, displayed);
        }
        if (builtIn(activeProfile, EVERY_BRICK_CHANNEL) && isChannelVisible(EVERY_BRICK_CHANNEL)) {
            channelCount++;
            loadChannelFeed(EVERY_BRICK_CHANNEL, "Every Brick", 1, content, grid, loading, displayed);
        }
        if (builtIn(activeProfile, PAW_PATROL_CZECH_CHANNEL) && isChannelVisible(PAW_PATROL_CZECH_CHANNEL)) {
            channelCount++;
            loadChannelFeed(PAW_PATROL_CZECH_CHANNEL, "Tlapková patrola – česky", 0, content, grid, loading, displayed);
        }
        if (builtIn(activeProfile, KIDIBLI_CHANNEL) && isChannelVisible(KIDIBLI_CHANNEL)) {
            channelCount++;
            loadChannelFeed(KIDIBLI_CHANNEL, "Kidibli", 0, content, grid, loading, displayed);
        }
        for (VideoStore.Channel channel : store.channels(activeProfile)) {
            if (builtIn(activeProfile, channel.id)) continue; // already loaded above as a built-in channel
            if (isChannelVisible(channel.id)) {
                channelCount++;
                loadChannelFeed(channel.id, channel.title, 0, content, grid, loading, displayed);
            }
        }
        if (channelCount == 0) {
            content.removeView(loading);
            if (videos.isEmpty() && !historyOpen()) {
                TextView empty = text("Rodič zatím nepřidal žádné video.", 18, Color.LTGRAY);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(0, dp(70), 0, dp(70));
                content.addView(empty, wide());
            }
        }
    }

    /** True when channelId is a code-defined channel of this profile that the parent has not removed. */
    private boolean builtIn(String profile, String channelId) {
        for (String[] channel : builtInChannels(profile))
            if (channel[0].equals(channelId)) return !store.isBuiltInRemoved(profile, channelId);
        return false;
    }

    /** The History tab: videos watched to the end, hidden from the list until they are restored. */
    private static final String HISTORY_FILTER = "history";

    private boolean historyOpen() { return HISTORY_FILTER.equals(activeChannelFilter); }

    /** Still allowed videos the profile has watched to the end, the latest first. */
    private List<VideoStore.Video> watchedVideos(String profile) {
        Set<String> ids = new HashSet<>(), channels = new HashSet<>();
        for (VideoStore.Video video : store.videos(profile)) ids.add(video.id);
        for (VideoStore.Channel channel : store.channels(profile)) channels.add(channel.id);
        List<VideoStore.Video> result = new ArrayList<>();
        for (WatchHistory.Entry entry : history.entries(profile)) {
            String channel = entry.video.channelId;
            if (entry.watched && (ids.contains(entry.video.id) || channels.contains(channel)
                    || channel != null && builtIn(profile, channel))) result.add(entry.video); // blocked ones: grid.hideWhen
        }
        return result;
    }

    private View restoreAllButton() {
        Button all = button("↺   Obnovit všechna", NAVY);
        all.setLayoutParams(new LinearLayout.LayoutParams(dp(300), dp(56)));
        all.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Obnovit všechna zhlédnutá videa?")
                .setMessage("Historie se vyprázdní a videa budou zase v seznamu.")
                .setPositiveButton("Obnovit", (dialog, which) -> {
                    history.removeWatched(activeProfile);
                    showLibrary();
                })
                .setNegativeButton("Zrušit", null).show());
        return all;
    }

    /** What the gallery lists: only watched videos (History tab), or everything but them. */
    private void applyWatched(VideoGallery grid) {
        if (historyOpen()) {
            grid.listTitle("Historie – už zhlédnutá videa");
            grid.watchedOnly("Zatím tu nic není. Objeví se tu videa, která dokoukáš do konce.",
                    "↺  Obnovit", video -> {
                        history.remove(activeProfile, video.id);
                        refreshHistory();
                        Toast.makeText(this, "✓ Video je zpátky v seznamu", Toast.LENGTH_SHORT).show();
                    });
        } else grid.hideWatched("Všechna videa už jsi viděl(a). Najdeš je v záložce Historie.");
    }

    private boolean isChannelVisible(String channelId) {
        return activeChannelFilter == null || (!activeChannelFilter.startsWith("category:")
                && !OTHER_FILTER.equals(activeChannelFilter) && activeChannelFilter.equals(channelId));
    }

    private boolean isVideoAllowed(String profile, VideoStore.Video video) {
        if (profile == null || store.isVideoBlocked(profile, video.id)) return false;
        for (VideoStore.Video approved : store.videos(profile)) if (approved.id.equals(video.id)) return true;
        String channel = video.channelId;
        if (channel != null && builtIn(profile, channel)) return true;
        for (VideoStore.Channel approved : store.channels(profile)) if (approved.id.equals(channel)) return true;
        return false;
    }

    private void refreshHistory() {
        if (currentGallery == null || activeProfile == null) return;
        List<WatchHistory.Entry> all = history.entries(activeProfile);
        List<WatchHistory.Entry> continuing = new ArrayList<>();
        for (WatchHistory.Entry entry : all) {
            if (!entry.watched && isVideoAllowed(activeProfile, entry.video)
                    && isChannelVisible(entry.video.channelId)) continuing.add(entry);
        }
        currentGallery.history(all, continuing);
    }

    private void videoOptions(VideoStore.Video video) {
        WatchHistory.Entry entry = history.find(activeProfile, video.id);
        String name = video.title.split("  •  ", 2)[0];
        new AlertDialog.Builder(this).setTitle(name)
                .setItems(new String[]{entry != null && !entry.completed ? "Pokračovat od " + VideoGallery.time(entry.position) : "Přehrát",
                        "Přehrát od začátku", "🚫   Skrýt toto video (rodič, PIN)"}, (dialog, which) -> {
                    if (which < 2) play(video, which == 1);
                    else hideVideo(activeProfile, video, name);
                }).show();
    }

    /** Parent hides one video, e.g. a single unwanted video of an allowed channel. Undo on the PC page or in Správce. */
    private void hideVideo(String profile, VideoStore.Video video, String name) {
        if (profile == null) return;
        VideoGallery gallery = currentGallery;
        requestPin(() -> {
            if (!store.blockVideo(profile, video)) {
                Toast.makeText(this, "Video se nepodařilo skrýt.", Toast.LENGTH_LONG).show();
                return;
            }
            if (gallery != null && gallery == currentGallery) gallery.removeVideo(video.id);
            Toast.makeText(this, "„" + name + "“ je skryté. Vrátit ho jde ve Správci nebo na stránce pro PC.",
                    Toast.LENGTH_LONG).show();
        });
    }

    /** Správce: hidden videos of one profile; choosing one allows it again. */
    private void showHiddenVideos() {
        chooseProfile("Skrytá videa – vyberte profil",
                profile -> !store.blockedVideos(profile).isEmpty(),
                profile -> {
                    List<VideoStore.Video> blocked = store.blockedVideos(profile);
                    if (blocked.isEmpty()) {
                        Toast.makeText(this, "Tento profil nemá žádná skrytá videa.", Toast.LENGTH_LONG).show();
                        return;
                    }
                    String[] labels = new String[blocked.size()];
                    for (int i = 0; i < labels.length; i++) labels[i] = "↩   " + blocked.get(i).title.split("  •  ", 2)[0];
                    new AlertDialog.Builder(this).setTitle("Vyberte video, které chcete znovu povolit")
                            .setItems(labels, (dialog, which) -> {
                                store.unblockVideo(profile, blocked.get(which).id);
                                Toast.makeText(this, "Video je znovu povolené.", Toast.LENGTH_SHORT).show();
                            }).setNegativeButton("Zavřít", null).show();
                });
    }

    private View tvHomeHeader() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView playLogo = text("▶", 27, Color.WHITE);
        playLogo.setGravity(Gravity.CENTER);
        GradientDrawable red = new GradientDrawable();
        red.setColor(Color.rgb(230, 33, 23));
        red.setCornerRadius(dp(10));
        playLogo.setBackground(red);
        TextView appName = title("  Bezpečné video", 24);
        TextView profile = text(profileName(), 18, Color.WHITE);
        profile.setGravity(Gravity.CENTER);
        profile.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        profile.setBackgroundResource(R.drawable.tv_button);
        profile.setFocusable(true);
        profile.setOnClickListener(v -> showProfilePicker());
        row.addView(playLogo, new LinearLayout.LayoutParams(dp(62), dp(42)));
        row.addView(appName, new LinearLayout.LayoutParams(0, dp(58), 1));
        profile.setMinWidth(dp(150));
        profile.setPadding(dp(18), 0, dp(18), 0);
        row.addView(profile, new LinearLayout.LayoutParams(-2, dp(48)));
        return row;
    }

    /** Tab with the rest: videos the parent added one by one that are in no category. */
    private static final String OTHER_FILTER = "other";

    private List<VideoStore.Video> otherVideos(String profile) {
        Set<String> categories = new HashSet<>();
        for (VideoStore.Category category : store.categories(profile)) categories.add(category.id);
        List<VideoStore.Video> result = new ArrayList<>();
        for (VideoStore.Video video : store.videos(profile))
            if (video.categoryId == null || !categories.contains(video.categoryId)) result.add(video);
        return result;
    }

    private View categoryRow() {
        // Tabs wrap onto further rows when a profile has more channels than fit across the screen.
        FlowRow row = new FlowRow(this, dp(12));
        TextView all = categoryChip("Vše", activeChannelFilter == null, null);
        row.addView(all);
        for (VideoStore.Category category : store.categories(activeProfile)) {
            String filter = "category:" + category.id;
            row.addView(categoryChip(category.title, filter.equals(activeChannelFilter), filter));
        }
        if (!otherVideos(activeProfile).isEmpty())
            row.addView(categoryChip("Ostatní", OTHER_FILTER.equals(activeChannelFilter), OTHER_FILTER));
        String[][] chips = {{SLIVKI_CHANNEL, "Toto je Slivki"}, {CRUNCHLABS_CHANNEL, "CrunchLabs"},
                {EVERY_BRICK_CHANNEL, "Every Brick"}, {PAW_PATROL_CZECH_CHANNEL, "Tlapková patrola – česky"},
                {KIDIBLI_CHANNEL, "Kidibli"}};
        for (String[] chip : chips)
            if (builtIn(activeProfile, chip[0]))
                row.addView(categoryChip(chip[1], chip[0].equals(activeChannelFilter), chip[0]));
        for (VideoStore.Channel channel : store.channels(activeProfile))
            if (!builtIn(activeProfile, channel.id)) // the same channel added by hand: one tab is enough
                row.addView(categoryChip(channel.title, channel.id.equals(activeChannelFilter), channel.id));
        row.addView(categoryChip("↺ Historie", historyOpen(), HISTORY_FILTER));
        return row;
    }

    private TextView categoryChip(String label, boolean selected, String channelId) {
        TextView chip = text(label, 16, selected ? Color.BLACK : Color.WHITE);
        chip.setGravity(Gravity.CENTER);
        chip.setFocusable(true);
        chip.setClickable(true);
        chip.setOnClickListener(v -> {
            activeChannelFilter = channelId;
            showLibrary();
        });
        chip.setOnFocusChangeListener((v, focused) -> {
            v.setForeground(focused ? focusRing(10) : null);
            v.animate().scaleX(focused ? 1.08f : 1f).scaleY(focused ? 1.08f : 1f).setDuration(100).start();
        });
        GradientDrawable background = new GradientDrawable();
        background.setColor(selected ? Color.WHITE : Color.rgb(48, 50, 57));
        background.setCornerRadius(dp(10));
        chip.setBackground(background);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(42));
        params.setMargins(0, 0, dp(12), 0);
        chip.setPadding(dp(22), 0, dp(22), 0);
        chip.setLayoutParams(params);
        return chip;
    }

    private void loadChannelFeed(String channelId, String channelTitle, int languagePriority, LinearLayout content,
                                 VideoGallery grid, TextView loading, Set<String> displayed) {
        // Celý archiv po stránkách: s API klíčem přes oficiální API, bez klíče přes rozhraní webu YouTube.
        Button more = button("Načítám " + channelTitle + "…", NAVY);
        content.addView(more, wide());
        if (loading.getParent() == content) content.removeView(loading);
        loadCatalogPage(channelId, channelTitle, languagePriority, "", content, grid, displayed, more);
    }

    /** Krátký seznam novinek kanálu (RSS, asi 15 videí): záloha, když archiv bez klíče nejde načíst. */
    private void loadRssFeed(String channelId, String channelTitle, int languagePriority, LinearLayout content,
                             VideoGallery grid, TextView loading, Set<String> displayed) {
        List<VideoStore.Video> cached = channelCache.get(channelId);
        if (cached != null) {
            grid.addVideos(cached, languagePriority);
            for (VideoStore.Video video : cached) displayed.add(video.id);
            if (loading.getParent() == content) content.removeView(loading);
            if (System.currentTimeMillis() - channelCacheTime.getOrDefault(channelId, 0L) < 300000) return;
        }
        channelExecutor.execute(() -> {
            List<VideoStore.Video> found = new ArrayList<>();
            HttpURLConnection connection = null;
            try {
                URL url = new URL("https://www.youtube.com/feeds/videos.xml?channel_id=" + channelId);
                connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(10000);
                connection.setRequestProperty("User-Agent", "BezpecneVideo-TV");
                XmlPullParser parser = Xml.newPullParser();
                parser.setInput(connection.getInputStream(), "UTF-8");
                boolean inEntry = false;
                String videoId = null;
                String videoTitle = null;
                int event;
                while ((event = parser.next()) != XmlPullParser.END_DOCUMENT) {
                    String name = parser.getName();
                    if (event == XmlPullParser.START_TAG && "entry".equals(name)) inEntry = true;
                    else if (event == XmlPullParser.START_TAG && inEntry && "videoId".equals(name)) videoId = parser.nextText();
                    else if (event == XmlPullParser.START_TAG && inEntry && "title".equals(name)) videoTitle = parser.nextText();
                    else if (event == XmlPullParser.END_TAG && "entry".equals(name)) {
                        if (videoId != null) found.add(new VideoStore.Video(videoId,
                                (videoTitle == null ? "Video" : videoTitle) + "  •  " + channelTitle, channelId));
                        inEntry = false; videoId = null; videoTitle = null;
                    }
                }
                channelCache.put(channelId, new ArrayList<>(found));
                channelCacheTime.put(channelId, System.currentTimeMillis());
            } catch (Exception ignored) { }
            finally { if (connection != null) connection.disconnect(); }
            runOnUiThread(() -> {
                if (!isCurrentLibrary(content)) return;
                grid.addVideos(found, languagePriority);
                for (VideoStore.Video video : found) displayed.add(video.id);
                if (loading.getParent() == content) content.removeView(loading);
                if (found.isEmpty() && cached == null)
                    content.addView(text(channelTitle + ": videa se nepodařilo načíst. Zkuste kanál otevřít znovu.", 16, Color.LTGRAY), wide());
            });
        });
    }

    private void loadCatalogPage(String channelId, String title, int priority, String token,
                                 LinearLayout content, VideoGallery grid, Set<String> displayed, Button more) {
        more.setEnabled(false);
        more.setText("Načítám " + title + "…");
        String key = store.apiKey();
        channelExecutor.execute(() -> {
            try {
                ChannelCatalog.Page page = catalog.load(key, channelId, title, token);
                runOnUiThread(() -> {
                    if (!isCurrentLibrary(content)) return;
                    String firstNew = null;
                    for (VideoStore.Video video : page.videos) {
                        if (displayed.add(video.id)) {
                            if (firstNew == null) firstNew = video.id;
                        }
                    }
                    grid.addVideos(page.videos, priority);
                    if (grid.isAttachedToWindow() && !token.isEmpty() && firstNew != null) grid.focusVideo(firstNew);
                    more.setEnabled(true);
                    if (page.next.isEmpty()) {
                        more.setVisibility(View.GONE);
                        if (page.videos.isEmpty() && token.isEmpty())
                            content.addView(text(title + ": žádná veřejná videa.", 16, Color.LTGRAY), wide());
                    } else {
                        more.setText("Načíst další videa – " + title);
                        more.setOnClickListener(v -> loadCatalogPage(channelId, title, priority, page.next,
                                content, grid, displayed, more));
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!isCurrentLibrary(content)) return;
                    if (key.isEmpty() && token.isEmpty()) {
                        // YouTube rozhraní webu změnil nebo nefunguje: aspoň novinky z RSS.
                        content.removeView(more);
                        loadRssFeed(channelId, title, priority, content, grid, new TextView(this), displayed);
                        return;
                    }
                    more.setEnabled(true);
                    more.setText("Zkusit znovu – " + title);
                    more.setOnClickListener(v -> loadCatalogPage(channelId, title, priority, token,
                            content, grid, displayed, more));
                    Toast.makeText(this, error instanceof java.io.IOException || key.isEmpty()
                            ? "Nepodařilo se připojit k YouTube. Zkontrolujte internet."
                            : "Archiv nelze načíst. Zkontrolujte API klíč, zapnutí služby a limit v Google Cloud.", Toast.LENGTH_LONG).show();
                });
            }
        });
    }


    private boolean isCurrentLibrary(View content) {
        return !isDestroyed() && content.getTag() == currentGallery
                && (root.getChildAt(0) == currentGallery || retainedLibrary == currentGallery);
    }


    @SuppressLint("SetJavaScriptEnabled")
    private void play(VideoStore.Video video) {
        play(video, false);
    }

    private void play(VideoStore.Video video, boolean fromBeginning) {
        if (!video.id.matches("[A-Za-z0-9_-]{11}")) return;
        if (!adminSearch && !isVideoAllowed(activeProfile, video)) {
            Toast.makeText(this, "Toto video už není povolené.", Toast.LENGTH_SHORT).show();
            return;
        }
        // The parent's search preview has no profile: nothing is saved to any child's history.
        WatchHistory.Entry saved = activeProfile == null || fromBeginning ? null : history.find(activeProfile, video.id);
        playbackSession = new PlaybackSession(++playbackGeneration, activeProfile, video,
                saved == null ? 0 : saved.resumeAt());
        retainedLibrary = root.getChildAt(0);
        requestedVideo = video.id;
        PlaybackSession captured = playbackSession;
        if (prefersFallbackPlayer()) { showIframeFallback(captured, false); return; }
        nativePlayer = new NativeYouTubePlayer(this, video.id, playbackSession.start,
                new NativeYouTubePlayer.Listener() {
                @Override public void onProgress(double position, double duration, boolean ended) {
                    if (captured.generation == playbackGeneration && isVideoAllowed(captured.profile, captured.video))
                        history.save(captured.profile, captured.video, position, duration, ended);
                }
                @Override public void onError(String detail) {
                    if (captured.generation == playbackGeneration && nativePlayer != null)
                        showIframeFallback(captured, true);
                }
                @Override public void onEnded() {
                    // Not from inside the player's own callback: the player is released here.
                    playbackHandler.post(() -> { if (nativePlayer != null) playNextVideo(captured); });
                }
                });
        render(nativePlayer);
        playbackHandler.removeCallbacks(progressPoll);
        playbackHandler.postDelayed(progressPoll, 1000);
    }

    /** After a video ends, the next allowed video from the same gallery starts at once (either player). */
    private void playNextVideo(PlaybackSession captured) {
        if (!inForeground || captured.generation != playbackGeneration || captured.profile == null
                || !(retainedLibrary instanceof VideoGallery) || !captured.profile.equals(activeProfile)) return;
        VideoGallery gallery = (VideoGallery) retainedLibrary;
        VideoStore.Video next = gallery.nextAfter(captured.video.id);
        while (next != null && !isVideoAllowed(captured.profile, next)) next = gallery.nextAfter(next.id);
        if (next == null) return;
        playbackHandler.removeCallbacks(progressPoll);
        if (nativePlayer != null) {
            nativePlayer.release(); // saves the finished video as watched
            nativePlayer = null;
        } else if (webView != null) {
            // The next video may use the native player again, so put the YouTube one away.
            webView.onPause();
            if (webView.getParent() instanceof ViewGroup) ((ViewGroup) webView.getParent()).removeView(webView);
            webView = null;
        }
        play(next, false);
        retainedLibrary = gallery; // return to the gallery, not to the previous player
        gallery.focusVideo(next.id);
    }

    /** Parent's choice in Správce: always play in the YouTube (IFrame) player instead of the native one. */
    private boolean prefersFallbackPlayer() {
        return getSharedPreferences(PLAYER_PREFS, MODE_PRIVATE).getBoolean(PREFER_FALLBACK, false);
    }

    private static final String PLAYER_PREFS = "player", PREFER_FALLBACK = "preferFallback";

    /**
     * Creates the YouTube (IFrame) player page once and keeps it for the app's lifetime, so the
     * YouTube script and player are already loaded when the next video starts.
     */
    private void ensureFallbackPlayer() {
        if (retainedPlayer != null) return;
        retainedPlayer = configuredWebView();
        retainedPlayer.addJavascriptInterface(new PlayerBridge(), "BVPlayer");
        preferCzechAudio(retainedPlayer);
        retainedPlayer.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) { syncPlayer(); }
            // The player page never leaves: a tap on the YouTube logo, a title or a suggestion
            // must not open youtube.com (search, recommendations) inside the app.
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                return request.isForMainFrame() || !allowedPlayerFrame(request.getUrl());
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (url != null && !url.startsWith(PLAYER_ORIGIN) && !url.startsWith("about:") && !url.startsWith("data:")) {
                    // Safety net: something navigated the page anyway. Stop it and close the player.
                    view.stopLoading();
                    retainedPlayer = null;
                    view.post(() -> {
                        if (webView == view) closePlayer();
                        view.destroy();
                    });
                }
            }
        });
        String html = "<!doctype html><html><head><meta name='referrer' content='strict-origin-when-cross-origin'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<link rel='preconnect' href='https://www.youtube.com'><link rel='preconnect' href='https://i.ytimg.com'>"
                + "<link rel='preconnect' href='https://www.google.com'>"
                + "<style>html,body,#player,iframe{width:100%;height:100%;margin:0;border:0;background:#000;overflow:hidden}"
                + "#wait{position:fixed;inset:0;display:none;align-items:center;justify-content:center;background:#000;"
                + "color:#fff;font:28px sans-serif;pointer-events:none}</style>"
                + "</head><body><div id='player'></div><div id='wait'>Načítám video…</div><script>" + playerScript()
                + "</script><script src='https://www.youtube.com/iframe_api'></script></body></html>";
        retainedPlayer.loadDataWithBaseURL(PLAYER_ORIGIN, html, "text/html", "UTF-8", null);
    }

    private static final String PLAYER_ORIGIN = "https://cz.petr.bezpecnevideo.app/";

    /** Frames inside the player page: only the embedded YouTube player itself (and its helpers). */
    private static boolean allowedPlayerFrame(android.net.Uri url) {
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(java.util.Locale.ROOT);
        String path = url.getPath() == null ? "" : url.getPath();
        if (host.equals("www.youtube-nocookie.com") || host.equals("youtube-nocookie.com")) return path.startsWith("/embed/");
        if (host.equals("www.youtube.com") || host.equals("youtube.com")) return path.startsWith("/embed/");
        // Ads and consent helpers the embed loads in its own frames; never a page with videos.
        return host.endsWith(".doubleclick.net") || host.endsWith(".googlesyndication.com") || host.equals("accounts.google.com")
                || host.endsWith(".google.com") && path.startsWith("/recaptcha");
    }

    private void showIframeFallback(PlaybackSession captured, boolean nativeFailed) {
        playbackHandler.removeCallbacks(progressPoll);
        if (nativePlayer != null) { nativePlayer.release(); nativePlayer = null; }
        requestedVideo = captured.video.id;
        ensureFallbackPlayer();
        webView = retainedPlayer;
        if (webView.getParent() instanceof ViewGroup) ((ViewGroup) webView.getParent()).removeView(webView);
        webView.onResume(); syncPlayer();
        LinearLayout shell = new LinearLayout(this); shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(Color.BLACK); shell.addView(webView, new LinearLayout.LayoutParams(-1, 0, 1));
        // Keep the TV awake while the fallback player is shown (screensaver would stop it after ~5 min).
        shell.setKeepScreenOn(true);
        render(shell); playbackHandler.postDelayed(progressPoll, 1000);
        if (nativeFailed)
            Toast.makeText(this, "Nativní stream nebyl dostupný, používám záložní přehrávač.", Toast.LENGTH_LONG).show();
    }

    /** Left/right hold in the fallback player: when it started (0 = not held) and when it last seeked. */
    private long seekHoldStart, lastSeekAt;

    /**
     * Remote control in the fallback (IFrame) player: OK pauses, left/right skip 10 s (30 s steps
     * after holding for 10 s). The page itself never gets these keys, so they are forwarded to player.js.
     */
    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (nativePlayer == null && retainedPlayer != null && webView == retainedPlayer) {
            String action = null;
            switch (event.getKeyCode()) {
                case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
                case android.view.KeyEvent.KEYCODE_ENTER:
                case android.view.KeyEvent.KEYCODE_NUMPAD_ENTER:
                case android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                case android.view.KeyEvent.KEYCODE_SPACE:
                    action = "togglePlayback()"; break;
                case android.view.KeyEvent.KEYCODE_MEDIA_PLAY:
                    action = "ready&&player.playVideo()"; break;
                case android.view.KeyEvent.KEYCODE_MEDIA_PAUSE:
                    action = "ready&&player.pauseVideo()"; break;
                case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
                case android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    action = "seekBy(10)"; break;
                case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
                case android.view.KeyEvent.KEYCODE_MEDIA_REWIND:
                    action = "seekBy(-10)"; break;
                default: break;
            }
            if (action != null) {
                boolean seek = action.startsWith("seekBy");
                if (event.getAction() == android.view.KeyEvent.ACTION_UP) seekHoldStart = 0;
                if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) return true;
                if (seek && event.getRepeatCount() > 0) {
                    // Holding an arrow keeps seeking, but at most every 300 ms; 30 s steps after 10 s.
                    long now = android.os.SystemClock.uptimeMillis();
                    if (seekHoldStart == 0) seekHoldStart = now;
                    if (now - lastSeekAt < 300) return true;
                    if (now - seekHoldStart >= 10_000) action = action.replace("10", "30");
                } else if (!seek && event.getRepeatCount() > 0) return true;
                if (seek) lastSeekAt = android.os.SystemClock.uptimeMillis();
                retainedPlayer.evaluateJavascript("if(window.togglePlayback){" + action + "}", null);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /** Videos with a Czech sound track play in Czech; the embedded player itself always takes the original. */
    private void preferCzechAudio(WebView view) {
        if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) return;
        androidx.webkit.WebViewCompat.addDocumentStartJavaScript(view, assetScript("czech-audio.js"),
                java.util.Collections.singleton("https://www.youtube.com"));
    }

    private String playerScript() { return assetScript("player.js"); }

    private String assetScript(String file) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(getAssets().open(file), "UTF-8"))) {
            StringBuilder script = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) script.append(line).append('\n');
            return script.toString();
        } catch (java.io.IOException error) { throw new IllegalStateException("Missing player script", error); }
    }

    /** Calls from player.js; they may arrive on any thread and for an old session. */
    private final class PlayerBridge {
        @android.webkit.JavascriptInterface public void ended(long session) {
            runOnUiThread(() -> {
                PlaybackSession captured = playbackSession;
                if (captured != null && captured.generation == session && nativePlayer == null && webView == retainedPlayer)
                    captureProgress(false, () -> playNextVideo(captured)); // first save it as watched
            });
        }
    }

    private void captureProgress(boolean pause) { captureProgress(pause, null); }

    /** Saves the position; {@code after} then runs even if there was nothing to save. */
    private void captureProgress(boolean pause, Runnable after) {
        PlaybackSession captured = playbackSession;
        if (retainedPlayer == null || captured == null) return;
        retainedPlayer.evaluateJavascript("window.playbackSnapshot ? playbackSnapshot(" + pause + ") : null", value -> {
            if (isDestroyed() || captured.generation != playbackGeneration) return;
            saveProgress(captured, value, pause);
            if (after != null) after.run();
        });
    }

    private void saveProgress(PlaybackSession captured, String value, boolean pause) {
        try {
            JSONObject snapshot = new JSONObject(value);
            if (!captured.video.id.equals(snapshot.optString("id"))
                    || snapshot.optLong("session", -1) != captured.generation
                    || !isVideoAllowed(captured.profile, captured.video)) return;
            history.save(captured.profile, captured.video, snapshot.getDouble("position"),
                    snapshot.getDouble("duration"), snapshot.optBoolean("ended"));
            if (pause && captured.profile.equals(activeProfile)) refreshHistory();
        } catch (Exception ignored) { }
    }

    private void closePlayer() {
        if (nativePlayer != null) {
            playbackHandler.removeCallbacks(progressPoll);
            String last = requestedVideo;
            nativePlayer.release(); nativePlayer = null; requestedVideo = null;
            if (retainedLibrary != null) {
                View library = retainedLibrary; retainedLibrary = null; returnToLibrary(library, last); return;
            }
        } else if (webView == retainedPlayer && retainedPlayer != null) {
            playbackHandler.removeCallbacks(progressPoll);
            captureProgress(true);
            String last = requestedVideo;
            requestedVideo = null;
            retainedPlayer.onPause();
            if (retainedPlayer.getParent() instanceof ViewGroup)
                ((ViewGroup) retainedPlayer.getParent()).removeView(retainedPlayer);
            webView = null;
            if (retainedLibrary != null) {
                View library = retainedLibrary;
                retainedLibrary = null;
                returnToLibrary(library, last);
                return;
            }
        } else if (webView != null) { webView.stopLoading(); webView.destroy(); webView = null; }
        if (activeProfile != null) showLibrary(); else if (adminSearch) showParentArea(); else showProfilePicker();
    }

    private void syncPlayer() {
        if (retainedPlayer != null) retainedPlayer.evaluateJavascript("if(window.selectVideo)selectVideo("
                + (requestedVideo == null ? "null" : "'" + requestedVideo + "'") + ","
                + (playbackSession == null ? 0 : playbackSession.start) + "," + playbackGeneration + ");", null);
    }

    @Override protected void onPause() {
        inForeground = false;
        playbackHandler.removeCallbacks(progressPoll);
        playbackHandler.removeCallbacks(periodicSync);
        if (nativePlayer != null) nativePlayer.reportProgress(true);
        if (webView == retainedPlayer) captureProgress(true);
        requestedVideo = null;
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        inForeground = true;
        if (nativePlayer != null) {
            nativePlayer.resumePlayback();
            playbackHandler.removeCallbacks(progressPoll);
            playbackHandler.postDelayed(progressPoll, 1000);
        }
        if (webView != null) webView.onResume();
        if (onProfilePicker) updater.checkQuietly(() -> onProfilePicker && !isFinishing());
        playbackHandler.removeCallbacks(periodicSync);
        if (LibrarySync.paired(this)) playbackHandler.post(periodicSync);
        if (webView == retainedPlayer && playbackSession != null) {
            retainedPlayer.evaluateJavascript("if(window.resumeTracking)resumeTracking();", null);
            playbackHandler.removeCallbacks(progressPoll);
            playbackHandler.postDelayed(progressPoll, 1000);
        }
    }

    @Override protected void onDestroy() {
        stopPhoneSession();
        playbackHandler.removeCallbacks(progressPoll);
        channelExecutor.shutdownNow();
        if (nativePlayer != null) { nativePlayer.release(); nativePlayer = null; }
        if (webView != null && webView != retainedPlayer) webView.destroy();
        if (retainedPlayer != null) retainedPlayer.destroy();
        retainedLibrary = null;
        super.onDestroy();
    }

    private static final class PlaybackSession {
        final long generation;
        final String profile;
        final VideoStore.Video video;
        final double start;
        PlaybackSession(long generation, String profile, VideoStore.Video video, double start) {
            this.generation = generation; this.profile = profile; this.video = video; this.start = start;
        }
    }

    /**
     * The TV's state changed what this tablet shows: redraw the profile tiles or the open profile, but
     * never interrupt a video or a parent's work.
     */
    private void libraryChangedFromTv() {
        if (isDestroyed()) return;
        // A video is playing: redraw the gallery once the player closes, never interrupt the video.
        if (nativePlayer != null || webView != null) { libraryDirty = true; return; }
        if (adminSearch) return;
        if (onProfilePicker) showProfilePicker();
        else if (activeProfile != null && currentGallery != null && root.getChildAt(0) == currentGallery) {
            if (!store.validProfile(activeProfile)) { showProfilePicker(); return; }
            if (!isFilterValid()) activeChannelFilter = null;
            showLibrary();
        }
    }

    /** The library changed while a video was playing: the retained gallery is out of date. */
    private boolean libraryDirty;

    /** The open tab (category or channel) still exists after a change from elsewhere. */
    private boolean isFilterValid() {
        String filter = activeChannelFilter;
        if (filter == null || OTHER_FILTER.equals(filter) || HISTORY_FILTER.equals(filter)) return true;
        if (filter.startsWith("category:")) {
            for (VideoStore.Category category : store.categories(activeProfile))
                if (filter.equals("category:" + category.id)) return true;
            return false;
        }
        if (builtIn(activeProfile, filter)) return true;
        for (VideoStore.Channel channel : store.channels(activeProfile)) if (channel.id.equals(filter)) return true;
        return false;
    }

    /** A change made on the TV from the PC page or a tablet: show it at once on the TV's screen. */
    private void tvLibraryChanged() { runOnUiThread(this::libraryChangedFromTv); }

    /** Back from the player: the retained gallery, or a fresh one when the library changed meanwhile. */
    private void returnToLibrary(View library, String lastVideo) {
        if (libraryDirty && activeProfile != null && store.validProfile(activeProfile) && library instanceof VideoGallery) {
            libraryDirty = false;
            if (!isFilterValid()) activeChannelFilter = null;
            showLibrary();
            if (lastVideo != null && currentGallery != null) currentGallery.focusVideo(lastVideo);
            return;
        }
        render(library);
        refreshHistory();
    }

    /** Správce on a tablet: pair with the TV, or show the pairing and offer to sync now or disconnect. */
    private void syncWithTv() {
        if (LibrarySync.paired(this)) {
            String status;
            switch (LibrarySync.state()) {
                case OK: status = "Naposledy sladěno: " + android.text.format.DateFormat.getTimeFormat(this)
                        .format(new java.util.Date(store.lastSync())); break;
                case TV_UNREACHABLE: status = "TV teď není dostupná (je zapnutá a na stejné Wi-Fi?)."; break;
                case KEY_REJECTED: status = "TV propojení odmítla. Propojte tablet znovu."; break;
                default: status = "Slaďuji…";
            }
            new AlertDialog.Builder(this).setTitle("Propojeno s TV")
                    .setMessage(store.syncOrigin() + "\n" + status)
                    .setPositiveButton("Sladit teď", (d, w) -> {
                        LibrarySync.request(this);
                        Toast.makeText(this, "Slaďuji s TV…", Toast.LENGTH_SHORT).show();
                    })
                    .setNeutralButton("Zrušit propojení", (d, w) -> {
                        LibrarySync.unpair(this);
                        playbackHandler.removeCallbacks(periodicSync);
                        Toast.makeText(this, "Propojení s TV je zrušené. Obsah na tabletu zůstal.", Toast.LENGTH_LONG).show();
                        showParentArea();
                    })
                    .setNegativeButton("Zavřít", null).show();
            return;
        }
        Toast.makeText(this, "Hledám TV v domácí síti…", Toast.LENGTH_SHORT).show();
        PhoneVideoServer server = phoneServer;
        new TvFinder(this).excluding(server == null ? null : server.origin()).find(found -> {
            if (isDestroyed()) return;
            List<String> labels = new ArrayList<>();
            for (TvFinder.Tv tv : found) labels.add("📺   " + tv.name + "   (" + tv.origin.replace("http://", "") + ")");
            labels.add("⌨   Zadat adresu TV ručně");
            new AlertDialog.Builder(this).setTitle(found.isEmpty() ? "TV nenalezena – zadejte adresu" : "Vyberte TV")
                    .setItems(labels.toArray(new String[0]), (d, which) -> {
                        if (which < found.size()) askTvPin(found.get(which).origin);
                        else askTvAddress();
                    }).setNegativeButton("Zrušit", null).show();
        });
    }

    private void askTvAddress() {
        EditText address = input("např. 192.168.1.20:32795");
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this).setTitle("Adresa TV")
                .setMessage("Najdete ji na TV ve Správci dole („Správa obsahu z PC“).")
                .setView(address)
                .setPositiveButton("Další", (d, w) -> {
                    String origin = LanHttp.normaliseOrigin(address.getText().toString());
                    if (origin == null) Toast.makeText(this, "To není adresa v domácí síti.", Toast.LENGTH_LONG).show();
                    else askTvPin(origin);
                }).setNegativeButton("Zrušit", null).show();
    }

    private void askTvPin(String origin) {
        EditText pin = input("PIN rodiče na TV");
        pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle("Rodičovský PIN na TV")
                .setMessage("Obsah tabletu se přidá do TV a pak se bude slaďovat oběma směry.")
                .setView(pin)
                .setPositiveButton("Propojit", (d, w) -> {
                    Toast.makeText(this, "Propojuji s TV…", Toast.LENGTH_SHORT).show();
                    LibrarySync.pair(this, origin, pin.getText().toString(), android.os.Build.MODEL, result -> {
                        if (isDestroyed()) return;
                        String message;
                        switch (result) {
                            case OK: message = "Tablet je propojený s TV. Profily a videa se budou slaďovat samy."; break;
                            case WRONG_PIN: message = "Nesprávný PIN TV."; break;
                            case LOCKED: message = "Příliš mnoho pokusů. Zkuste to za 5 minut."; break;
                            case TV_IS_PAIRED: message = "Tohle zařízení je samo propojené s jinou TV. Vyberte hlavní TV."; break;
                            default: message = "TV neodpovídá. Je zapnutá, s otevřenou aplikací a na stejné Wi-Fi?";
                        }
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
                        if (result == LibrarySync.PairResult.OK) {
                            // A paired tablet is not a TV: stop offering it to other devices.
                            if (announcement != null) { TvFinder.withdraw(this, announcement); announcement = null; }
                            playbackHandler.removeCallbacks(periodicSync);
                            playbackHandler.postDelayed(periodicSync, SYNC_INTERVAL_MS);
                            showParentArea();
                        }
                    });
                }).setNegativeButton("Zrušit", null).show();
    }

    /** Správce on the TV: how many devices sync with it, and a way to disconnect them all. */
    private void manageSyncedDevices() {
        int count = store.syncDeviceCount();
        new AlertDialog.Builder(this).setTitle("Propojená zařízení")
                .setMessage(count == 0 ? "S touto TV zatím není propojený žádný tablet ani telefon.\n\n"
                        + "Na tabletu otevřete Správce → 📺 Propojit s TV."
                        : "Počet propojených zařízení: " + count + "."
                        + "\n\nOdpojená zařízení si nechají svůj obsah, ale přestanou se slaďovat.")
                .setPositiveButton("Zavřít", null)
                .setNeutralButton(count == 0 ? null : "Odpojit všechna", (d, w) -> {
                    store.removeSyncDevices();
                    Toast.makeText(this, "Všechna zařízení jsou odpojená.", Toast.LENGTH_LONG).show();
                }).show();
    }

    /** The parent area: only the three everyday actions. Content is managed from the PC page. */
    private void showParentArea() {
        adminSearch = false;
        currentGallery = null;
        LinearLayout content = page();
        content.addView(header("Správce", "Hotovo", v -> showProfilePicker()));
        content.addView(space(16));
        Button add = bigButton("➕   Přidat nové video", Color.rgb(230, 33, 23));
        add.setOnClickListener(v -> askSearchText());
        Button update = bigButton("⬇   Aktualizovat aplikaci", Color.rgb(42, 106, 72));
        update.setOnClickListener(v -> new AppUpdater(this).checkAndInstall());
        Button newProfile = bigButton("👤   Nový profil", Color.rgb(54, 123, 245));
        newProfile.setOnClickListener(v -> askNewProfile());
        for (Button button : new Button[]{add, update, newProfile}) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, dp(86));
            size.setMargins(dp(60), dp(10), dp(60), dp(10));
            content.addView(button, size);
        }
        LinearLayout smallActions = new LinearLayout(this);
        smallActions.setGravity(Gravity.CENTER_HORIZONTAL);
        Button hidden = button("🚫  Skrytá videa", NAVY);
        hidden.setOnClickListener(v -> showHiddenVideos());
        Button pin = button("🔒  Změnit PIN", NAVY);
        pin.setOnClickListener(v -> changePin());
        boolean paired = LibrarySync.paired(this);
        int devices = store.syncDeviceCount();
        Button sync = button(paired ? "📺  Propojeno s TV" : devices > 0 ? "🔗  Propojená zařízení (" + devices + ")" : "📺  Propojit s TV", NAVY);
        sync.setOnClickListener(v -> { if (!paired && devices > 0) manageSyncedDevices(); else syncWithTv(); });
        if (!paired && devices > 0) sync.setOnLongClickListener(v -> { syncWithTv(); return true; });
        Button playerChoice = button(playerChoiceLabel(), NAVY);
        playerChoice.setOnClickListener(v -> {
            boolean fallback = !prefersFallbackPlayer();
            getSharedPreferences(PLAYER_PREFS, MODE_PRIVATE).edit().putBoolean(PREFER_FALLBACK, fallback).apply();
            playerChoice.setText(playerChoiceLabel());
            Toast.makeText(this, fallback
                    ? "Videa se budou přehrávat v přehrávači YouTube (záložním)."
                    : "Videa se budou přehrávat v nativním přehrávači; při potížích se přepne na záložní.",
                    Toast.LENGTH_LONG).show();
        });
        for (Button small : new Button[]{hidden, sync, pin, playerChoice}) {
            LinearLayout.LayoutParams smallSize = new LinearLayout.LayoutParams(dp(215), dp(52));
            smallSize.setMargins(dp(6), 0, dp(6), 0);
            smallActions.addView(small, smallSize);
        }
        LinearLayout.LayoutParams rowSize = new LinearLayout.LayoutParams(-1, -2);
        rowSize.setMargins(0, dp(14), 0, 0);
        content.addView(smallActions, rowSize);
        PhoneVideoServer server = phoneServer;
        String pc = server != null && server.isOpen() ? "   •   Správa obsahu z PC: " + server.origin() + "/" : "";
        TextView info = text("Verze " + installedVersion() + pc, 14, Color.GRAY);
        info.setGravity(Gravity.CENTER);
        content.addView(space(18));
        content.addView(info, wide());
        render(scroll(content));
        add.requestFocus();
    }

    private String playerChoiceLabel() {
        return prefersFallbackPlayer() ? "▶  Přehrávač: YouTube" : "▶  Přehrávač: nativní";
    }

    /** New parent PIN, typed twice. The parent area is already unlocked by the current PIN. */
    private void changePin() {
        EditText first = input("Nový PIN (4–8 číslic)");
        first.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle("Změnit rodičovský PIN").setView(first)
                .setPositiveButton("Další", (dialog, which) -> {
                    String value = first.getText().toString();
                    if (!value.matches("[0-9]{4,8}")) {
                        Toast.makeText(this, "PIN musí mít 4 až 8 číslic.", Toast.LENGTH_LONG).show();
                        return;
                    }
                    EditText again = input("Zopakujte nový PIN");
                    again.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
                    new AlertDialog.Builder(this).setTitle("Potvrdit nový PIN").setView(again)
                            .setPositiveButton("Uložit", (d, w) -> {
                                if (!value.equals(again.getText().toString())) {
                                    Toast.makeText(this, "PINy se neshodují, PIN zůstal beze změny.", Toast.LENGTH_LONG).show();
                                    return;
                                }
                                store.setPin(value);
                                Toast.makeText(this, "PIN byl změněn.", Toast.LENGTH_LONG).show();
                            }).setNegativeButton("Zrušit", null).show();
                }).setNegativeButton("Zrušit", null).show();
    }

    private Button bigButton(String label, int color) {
        Button button = button(label, color);
        button.setTextSize(24);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return button;
    }

    private void askNewProfile() {
        EditText name = input("Jméno (např. Anička)");
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(30)});
        new AlertDialog.Builder(this).setTitle("Nový profil").setView(name)
                .setPositiveButton("Další", (dialog, which) -> {
                    String value = name.getText().toString().trim();
                    if (value.isEmpty()) { Toast.makeText(this, "Zadejte jméno profilu", Toast.LENGTH_LONG).show(); return; }
                    for (VideoStore.Profile existing : store.profiles())
                        if (existing.name.equalsIgnoreCase(value)) {
                            Toast.makeText(this, "Profil „" + existing.name + "“ už existuje", Toast.LENGTH_LONG).show();
                            return;
                        }
                    askProfileEmoji(value);
                }).setNegativeButton("Zrušit", null).show();
    }

    private void askProfileEmoji(String name) {
        String[] labels = new String[VideoStore.PROFILE_EMOJI.length];
        for (int i = 0; i < labels.length; i++) labels[i] = VideoStore.PROFILE_EMOJI[i] + "   " + name;
        new AlertDialog.Builder(this).setTitle("Vyberte obrázek profilu")
                .setItems(labels, (dialog, which) -> {
                    String id = store.addProfile(name, VideoStore.PROFILE_EMOJI[which]);
                    if (id == null) { Toast.makeText(this, "Profil se nepodařilo vytvořit", Toast.LENGTH_LONG).show(); return; }
                    Toast.makeText(this, "Profil „" + name + "“ je vytvořený. Teď mu přidejte videa.", Toast.LENGTH_LONG).show();
                    showParentArea();
                }).setNegativeButton("Zrušit", null).show();
    }

    /** Lets the parent pick one profile; profiles that already have the item are marked. */
    private void chooseProfile(String title, java.util.function.Predicate<String> already,
                               java.util.function.Consumer<String> chosen) {
        List<VideoStore.Profile> profiles = store.profiles();
        String[] labels = new String[profiles.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = profiles.get(i).emoji + "   " + profiles.get(i).name
                + (already.test(profiles.get(i).id) ? "   ✓ už má" : "");
        new AlertDialog.Builder(this).setTitle(title)
                .setItems(labels, (dialog, which) -> chosen.accept(profiles.get(which).id))
                .setNegativeButton("Zrušit", null)
                .show();
    }

    private String installedVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception ignored) { return "?"; }
    }

    private String readAsset(String name) throws java.io.IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(getAssets().open(name), "UTF-8"))) {
            StringBuilder value = new StringBuilder(); String line;
            while ((line = reader.readLine()) != null) value.append(line).append('\n');
            return value.toString();
        }
    }

    private synchronized PhoneVideoServer ensurePhoneServer() throws java.io.IOException {
        if (phoneStopped) throw new java.io.IOException("Activity stopped");
        java.net.InetAddress address = PhonePairing.address(this);
        if (address == null) throw new java.io.IOException("LAN unavailable");
        if (phoneServer != null && phoneServer.isOpen()) return phoneServer;
        phoneServer = new PhoneVideoServer(address, readAsset("phone.html"), readAsset("phone.js"),
                YouTubePreview::lookup, (profile, id, title) -> {
                    boolean added = store.addVideo(profile, id, title);
                    if (added) tvLibraryChanged();
                    return added;
                },
                new PhoneVideoServer.Administration() {
                    @Override public JSONObject list() { return remoteParentList(); }
                    @Override public boolean remove(String profile, String type, String id) {
                        if ("video".equals(type)) store.removeVideo(profile, id);
                        else if ("blocked".equals(type)) store.unblockVideo(profile, id);
                        else {
                            if (builtIn(profile, id)) store.removeBuiltIn(profile, id);
                            store.removeChannel(profile, id);
                        }
                        tvLibraryChanged();
                        return true;
                    }
                    @Override public boolean blockVideo(String profile, String videoId, String title) {
                        boolean blocked = store.blockVideo(profile, new VideoStore.Video(videoId, title));
                        if (blocked) runOnUiThread(() -> {
                            if (profile.equals(activeProfile) && currentGallery != null) currentGallery.removeVideo(videoId);
                        });
                        return blocked;
                    }
                    @Override public boolean moveChannel(String profile, String target, String channelId) {
                        String title = null;
                        for (String[] builtIn : builtInChannels(profile))
                            if (builtIn[0].equals(channelId) && builtIn(profile, channelId)) title = builtIn[1];
                        for (VideoStore.Channel channel : store.channels(profile))
                            if (channel.id.equals(channelId)) title = channel.title;
                        if (title == null || !store.addChannel(target, channelId, title)) return false;
                        if (builtIn(profile, channelId)) store.removeBuiltIn(profile, channelId);
                        store.removeChannel(profile, channelId);
                        tvLibraryChanged();
                        return true;
                    }
                    @Override public JSONObject channelVideos(String profile, String channelId, String pageToken) throws Exception {
                        String title = null;
                        for (String[] builtIn : builtInChannels(profile))
                            if (builtIn[0].equals(channelId) && builtIn(profile, channelId)) title = builtIn[1];
                        for (VideoStore.Channel channel : store.channels(profile))
                            if (channel.id.equals(channelId)) title = channel.title;
                        if (title == null) return null;
                        ChannelCatalog.Page page = catalog.load(store.apiKey(), channelId, title, pageToken);
                        JSONArray videos = new JSONArray();
                        for (VideoStore.Video video : page.videos)
                            videos.put(new JSONObject().put("id", video.id).put("title", video.title.split("  •  ", 2)[0]));
                        return new JSONObject().put("videos", videos).put("next", page.next);
                    }
                    @Override public String createCategory(String profile, String title) {
                        String id = store.addCategory(profile, title);
                        if (id != null) tvLibraryChanged();
                        return id;
                    }
                    @Override public boolean moveVideo(String profile, String videoId, String categoryId) {
                        boolean moved = store.moveVideo(profile, videoId, categoryId);
                        if (moved) tvLibraryChanged();
                        return moved;
                    }
                    @Override public boolean removeCategory(String profile, String categoryId) {
                        boolean removed = store.removeCategory(profile, categoryId);
                        if (removed) tvLibraryChanged();
                        return removed;
                    }
                    @Override public boolean removeProfile(String profile) {
                        if (!store.removeProfile(profile)) return false;
                        history.clear(profile);
                        runOnUiThread(() -> {
                            if (profile.equals(activeProfile)) {
                                // The deleted profile is open on the TV: leave it for the profile tiles.
                                if (nativePlayer != null || webView != null) closePlayer();
                                showProfilePicker();
                            } else if (onProfilePicker) showProfilePicker();
                        });
                        return true;
                    }
                }, -1, 32795, true)
                .channels(ChannelIdentity::resolve, (profile, id, title) -> {
                    boolean added = store.addChannel(profile, id, title);
                    if (added) tvLibraryChanged();
                    return added;
                })
                .profiles(store::validProfile)
                .sync(new PhoneVideoServer.Sync() {
                    @Override public String pair(String pin, String deviceName) {
                        return store.checkPin(pin) ? store.addSyncDevice(deviceName) : null;
                    }
                    @Override public boolean isPairedElsewhere() { return LibrarySync.paired(MainActivity.this); }
                    @Override public boolean authorized(String key) { return store.isSyncDevice(key); }
                    @Override public JSONObject state() { return store.exportLibrary(); }
                    @Override public void apply(JSONArray ops) {
                        Set<String> profilesBefore = new HashSet<>();
                        for (VideoStore.Profile profile : store.profiles()) profilesBefore.add(profile.id);
                        for (int i = 0; i < ops.length(); i++) store.apply(ops.optJSONObject(i));
                        Set<String> profilesAfter = new HashSet<>();
                        for (VideoStore.Profile profile : store.profiles()) profilesAfter.add(profile.id);
                        for (String removed : profilesBefore) if (!profilesAfter.contains(removed)) history.clear(removed);
                        runOnUiThread(() -> {
                            if (activeProfile != null && !store.validProfile(activeProfile)) {
                                if (nativePlayer != null || webView != null) closePlayer();
                                showProfilePicker();
                            } else libraryChangedFromTv(); // a tablet's change appears on the TV at once
                        });
                    }
                });
        if (announcement == null && !LibrarySync.paired(this)) {
            String ip = phoneServer.origin().replace("http://", "").split(":")[0];
            announcement = TvFinder.announce(this, "Bezpečné video – " + android.os.Build.MODEL, ip, 32795);
        }
        return phoneServer;
    }

    /** Channels allowed directly in code (not removable from the parent page). Keep in sync with showLibrary(). */
    private static String[][] builtInChannels(String profile) {
        if (VideoStore.MATYSEK.equals(profile)) return new String[][]{
                {SLIVKI_CHANNEL, "Toto je Slivki"},
                {CRUNCHLABS_CHANNEL, "CrunchLabs – český dabing"},
                {EVERY_BRICK_CHANNEL, "Every Brick"}};
        if (VideoStore.FILIPEK.equals(profile)) return new String[][]{
                {PAW_PATROL_CZECH_CHANNEL, "Tlapková patrola – česky"},
                {KIDIBLI_CHANNEL, "Kidibli"}};
        return new String[0][];
    }

    private JSONObject remoteParentList() {
        JSONObject result = new JSONObject();
        try {
            JSONArray profiles = new JSONArray();
            for (VideoStore.Profile meta : store.profiles())
                profiles.put(new JSONObject().put("id", meta.id).put("name", meta.name).put("emoji", meta.emoji)
                        .put("dative", meta.dative()).put("custom", meta.custom));
            result.put("profiles", profiles);
            for (VideoStore.Profile meta : store.profiles()) {
                String profile = meta.id;
                JSONArray videos = new JSONArray(), channels = new JSONArray(), blocked = new JSONArray();
                for (VideoStore.Video video : store.blockedVideos(profile))
                    blocked.put(new JSONObject().put("id", video.id).put("title", video.title));
                for (VideoStore.Video video : store.videos(profile))
                    videos.put(new JSONObject().put("id", video.id).put("title", video.title).put("category", video.categoryId));
                JSONArray categories = new JSONArray();
                for (VideoStore.Category category : store.categories(profile))
                    categories.put(new JSONObject().put("id", category.id).put("title", category.title));
                for (String[] builtIn : builtInChannels(profile))
                    if (!store.isBuiltInRemoved(profile, builtIn[0])) channels.put(new JSONObject().put("id", builtIn[0]).put("title", builtIn[1]).put("builtin", true));
                for (VideoStore.Channel channel : store.channels(profile))
                    if (!builtIn(profile, channel.id)) // listed once, as the built-in channel
                        channels.put(new JSONObject().put("id", channel.id).put("title", channel.title));
                result.put(profile, new JSONObject().put("videos", videos).put("channels", channels).put("categories", categories)
                        .put("blocked", blocked));
            }
        } catch (Exception ignored) { }
        return result;
    }

    private synchronized void stopPhoneSession() {
        phoneStopped = true;
        playbackHandler.removeCallbacks(startLan);
        if (phoneServer != null) { phoneServer.close(); phoneServer = null; }
        if (announcement != null) { TvFinder.withdraw(this, announcement); announcement = null; }
    }

    private void askSearchText() {
        EditText query = input("Co chcete na YouTube najít?");
        query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Přidat nové video – hledat na YouTube")
                .setView(query)
                .setPositiveButton("Vyhledat", (d, which) -> showSearchResults(query.getText().toString()))
                .setNegativeButton("Zrušit", null)
                .create();
        query.setOnEditorActionListener((v, action, event) -> {
            dialog.dismiss();
            showSearchResults(query.getText().toString());
            return true;
        });
        dialog.show();
    }

    /**
     * Search results in the same tile gallery the children use. OK plays a preview,
     * holding OK offers "Přidat do profilu" and "Povolit celý kanál".
     */
    private void showSearchResults(String text) {
        String query = text == null ? "" : text.trim();
        if (query.isEmpty()) return;
        adminSearch = true;
        currentGallery = null;
        long generation = ++searchGeneration;
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = title("🔎  " + query, 22);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Button again = button("Hledat jinak", NAVY);
        again.setOnClickListener(v -> askSearchText());
        Button done = button("Hotovo", NAVY);
        done.setOnClickListener(v -> showParentArea());
        bar.addView(label, new LinearLayout.LayoutParams(0, dp(58), 1));
        LinearLayout.LayoutParams againSize = new LinearLayout.LayoutParams(dp(160), dp(48));
        againSize.setMargins(0, 0, dp(10), 0);
        bar.addView(again, againSize);
        bar.addView(done, new LinearLayout.LayoutParams(dp(110), dp(48)));
        top.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        top.addView(text("OK = přehrát ukázku   •   podržet OK = přidat do profilu", 15, Color.LTGRAY));
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        VideoGallery grid = new VideoGallery(this, top, footer, this::previewSearchVideo, this::searchVideoOptions);
        grid.listTitle("Výsledky hledání");
        TextView status = text("Hledám na YouTube…", 17, Color.LTGRAY);
        status.setPadding(0, dp(24), 0, dp(24));
        footer.addView(status, wide());
        Button more = button("Načíst další výsledky", NAVY);
        more.setVisibility(View.GONE);
        footer.addView(more, wide());
        render(grid);
        channelExecutor.execute(() -> {
            try {
                YouTubeSearch search = new YouTubeSearch(query);
                YouTubeSearch.Page first = search.first();
                runOnUiThread(() -> showSearchPage(generation, grid, search, first, status, more, true));
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (generation != searchGeneration || isDestroyed()) return;
                    status.setText("Hledání se nepodařilo. Zkontrolujte internet a zkuste to znovu.");
                });
            }
        });
    }

    private void showSearchPage(long generation, VideoGallery grid, YouTubeSearch search, YouTubeSearch.Page page,
                                TextView status, Button more, boolean first) {
        if (generation != searchGeneration || isDestroyed()) return;
        grid.addVideos(page.videos, 0);
        status.setVisibility(page.videos.isEmpty() && first ? View.VISIBLE : View.GONE);
        if (page.videos.isEmpty() && first) status.setText("Nic nenalezeno. Zkuste jiná slova.");
        if (!page.videos.isEmpty()) grid.focusVideo(page.videos.get(0).id);
        more.setVisibility(page.hasMore() ? View.VISIBLE : View.GONE);
        more.setEnabled(true);
        more.setText("Načíst další výsledky");
        more.setOnClickListener(v -> {
            more.setEnabled(false);
            more.setText("Načítám…");
            channelExecutor.execute(() -> {
                try {
                    YouTubeSearch.Page next = search.more(page);
                    runOnUiThread(() -> showSearchPage(generation, grid, search, next, status, more, false));
                } catch (Exception error) {
                    runOnUiThread(() -> {
                        if (generation != searchGeneration) return;
                        more.setEnabled(true);
                        more.setText("Zkusit znovu načíst další");
                    });
                }
            });
        });
    }

    private void previewSearchVideo(VideoStore.Video video) {
        if (adminSearch) play(video, false);
    }

    private void searchVideoOptions(VideoStore.Video video) {
        String[] parts = video.title.split("  •  ", 2);
        String name = parts[0];
        String channelName = parts.length > 1 ? parts[1] : "";
        boolean channel = video.channelId != null && video.channelId.matches("UC[A-Za-z0-9_-]{22}");
        List<String> items = new ArrayList<>();
        items.add("➕   Přidat do profilu");
        if (channel) items.add("📺   Povolit celý kanál „" + (channelName.isEmpty() ? "autora" : channelName) + "“");
        items.add("▶   Přehrát ukázku");
        new AlertDialog.Builder(this).setTitle(name)
                .setItems(items.toArray(new String[0]), (dialog, which) -> {
                    if (which == 0) chooseProfile("Do jakého profilu přidat „" + name + "“?",
                            profile -> containsVideo(profile, video.id),
                            profile -> saveSearchResult(profile, video.id, name));
                    else if (channel && which == 1) chooseProfile("Komu povolit celý kanál „" + channelName + "“? (i budoucí videa)",
                            profile -> containsChannel(profile, video.channelId),
                            profile -> saveChannel(profile, video.channelId, channelName));
                    else play(video, false);
                }).show();
    }

    private boolean containsVideo(String profile, String id) {
        for (VideoStore.Video video : store.videos(profile)) if (video.id.equals(id)) return true;
        return false;
    }

    private boolean containsChannel(String profile, String id) {
        if (builtIn(profile, id)) return true;
        for (VideoStore.Channel channel : store.channels(profile)) if (channel.id.equals(id)) return true;
        return false;
    }

    private void saveSearchResult(String profile, String videoId, String title) {
        boolean saved = store.addVideo(profile, videoId, title);
        Toast.makeText(this, saved ? "Video bylo přidáno " + profileDative(profile) : "Video se nepodařilo přidat",
                Toast.LENGTH_SHORT).show();
    }

    private void saveChannel(String profile, String channelId, String title) {
        boolean saved = store.addChannel(profile, channelId, title.isEmpty() ? "Povolený kanál" : title);
        Toast.makeText(this, saved ? "Celý kanál byl povolen " + profileDative(profile) : "Tento kanál nelze povolit.",
                Toast.LENGTH_SHORT).show();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private WebView configuredWebView() {
        CookieManager.getInstance().setAcceptCookie(true);
        WebView view = new WebView(this);
        view.getSettings().setJavaScriptEnabled(true);
        view.getSettings().setDomStorageEnabled(true);
        view.getSettings().setDatabaseEnabled(true);
        view.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
        view.getSettings().setMediaPlaybackRequiresUserGesture(false);
        view.getSettings().setOffscreenPreRaster(true);
        // No extra hardware layer: it makes every video frame go through an offscreen copy, which
        // stutters on TV hardware. The window is hardware accelerated already.
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true);
        view.setWebViewClient(new WebViewClient() {
            // Never follow a link away from the page the app loaded.
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) { return true; }
        });
        view.getSettings().setSupportMultipleWindows(false); // target=_blank links go through the check above
        view.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        view.setWebChromeClient(new WebChromeClient() {
            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                customView = view; customViewCallback = callback;
                root.removeAllViews(); root.addView(view, new FrameLayout.LayoutParams(-1, -1));
            }
            @Override public void onHideCustomView() {
                if (customView == null) return;
                customViewCallback.onCustomViewHidden(); customView = null; customViewCallback = null;
                if (webView != null) playRestore();
            }
        });
        return view;
    }

    private void playRestore() {
        View shell = (View) webView.getParent();
        root.removeAllViews();
        if (shell.getParent() instanceof ViewGroup) ((ViewGroup) shell.getParent()).removeView(shell);
        root.addView(shell);
    }

    private void requestPin(Runnable success) {
        EditText pin = input("PIN");
        pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle("Rodičovský PIN").setView(pin)
                .setPositiveButton("Odemknout", (dialog, which) -> {
                    if (store.checkPin(pin.getText().toString())) success.run();
                    else Toast.makeText(this, "Nesprávný PIN", Toast.LENGTH_LONG).show();
                }).setNegativeButton("Zrušit", null).show();
    }

    @Override public void onBackPressed() {
        if (customView != null) {
            customViewCallback.onCustomViewHidden();
            customView = null;
            customViewCallback = null;
            closePlayer();
        }
        else if (nativePlayer != null || webView != null) closePlayer();
        else if (adminSearch) showParentArea();
        else if (activeProfile != null) showProfilePicker();
        else super.onBackPressed();
    }

    private LinearLayout page() { LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); v.setPadding(dp(20), dp(24), dp(20), dp(28)); v.setBackgroundColor(DARK); return v; }
    private ScrollView scroll(View view) { ScrollView s = new ScrollView(this); s.setFillViewport(true); s.addView(view); return s; }
    private void render(View view) { onProfilePicker = false; root.removeAllViews(); root.addView(view, new FrameLayout.LayoutParams(-1, -1)); }
    private View header(String label, String action, View.OnClickListener listener) { LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL); TextView name = title(label, 21); Button b = button(action, NAVY); b.setOnClickListener(listener); row.addView(name, new LinearLayout.LayoutParams(0, dp(64), 1)); row.addView(b, new LinearLayout.LayoutParams(dp(105), dp(48))); return row; }
    private TextView title(String value, int size) { TextView t = text(value, size, Color.WHITE); t.setTypeface(Typeface.DEFAULT, Typeface.BOLD); return t; }
    private TextView text(String value, int size, int color) { TextView t = new TextView(this); t.setText(value); t.setTextSize(size); t.setTextColor(color); t.setPadding(0, dp(5), 0, dp(5)); return t; }
    private Button button(String value, int color) { Button b = new Button(this); b.setText(value); b.setTextColor(Color.WHITE); b.setTextSize(17); b.setAllCaps(false); b.setFocusable(true); b.setBackgroundResource(cz.petr.bezpecnevideo.R.drawable.tv_button); b.setOnFocusChangeListener((v, focused) -> v.animate().scaleX(focused ? 1.04f : 1f).scaleY(focused ? 1.04f : 1f).setDuration(100).start()); return b; }
    private EditText input(String hint) { EditText e = new EditText(this); e.setHint(hint); e.setTextSize(17); e.setSingleLine(true); e.setPadding(dp(12), dp(10), dp(12), dp(10)); return e; }
    private View space(int height) { View v = new View(this); v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(height))); return v; }
    private LinearLayout.LayoutParams wide() { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.setMargins(0, dp(5), 0, dp(5)); return p; }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private String profileName() {
        VideoStore.Profile profile = store.profile(activeProfile);
        return profile == null ? "Profil" : profile.emoji + " " + profile.name;
    }
    private String profileDative(String id) {
        VideoStore.Profile profile = store.profile(id);
        return profile == null ? "" : profile.dative();
    }
}
