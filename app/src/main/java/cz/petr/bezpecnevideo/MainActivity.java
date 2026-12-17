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
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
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
    private ScreenTime screenTime;
    private VideoGallery currentGallery;
    private final Handler playbackHandler = new Handler(Looper.getMainLooper());
    private PlaybackSession playbackSession;
    private long playbackGeneration;
    private View playerShell;
    private View upNextScreen;
    private Runnable upNextCountdown;
    /** Left/right hold on the player: when it started (0 = not held) and when it last seeked. */
    private long seekHoldStart, lastSeekAt;
    private final Runnable progressPoll = new Runnable() {
        @Override public void run() {
            if (webView == retainedPlayer && playbackSession != null) {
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
    private boolean onProfilePicker;
    /** TV: PC page, phone sharing to the TV, D-pad. Tablet or phone: videos come from the YouTube app's Share. */
    private boolean television;
    private final AppUpdater updater = new AppUpdater(this);

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        television = LanService.isTelevision(this);
        store = VideoStore.get(this);
        history = new WatchHistory(this);
        screenTime = new ScreenTime(this);
        root = new FrameLayout(this);
        setContentView(root);
        warmUpYouTube();
        showProfilePicker();
        // The home-network server (PC page, phone sharing) runs in a foreground service, so Google TV
        // does not freeze it while another app is on screen.
        LanService.setProfileListener(profile -> {
            if (profile.equals(activeProfile)) {
                // The deleted profile is open on the TV: leave it for the profile tiles.
                if (webView != null) closePlayer();
                showProfilePicker();
            } else if (onProfilePicker) showProfilePicker();
        });
        LanService.start(this);
        LanService.setLibraryListener(this::refreshAfterSync);
        LibrarySync.setListener(this::refreshAfterSync);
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
        button.setOnClickListener(v -> {
            if (profile != null && remaining(profile) <= 0) { showLimitReached(profile); return; }
            activeProfile = profile; activeChannelFilter = null; showLibrary();
        });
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
        List<VideoStore.Video> videos = new ArrayList<>();
        if (activeChannelFilter == null) videos.addAll(store.videos(activeProfile));
        else if (activeChannelFilter.startsWith("category:")) {
            String categoryId = activeChannelFilter.substring("category:".length());
            for (VideoStore.Video video : store.videos(activeProfile))
                if (categoryId.equals(video.categoryId)) videos.add(video);
        }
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
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        VideoGallery grid = new VideoGallery(this, content, footer, this::play, this::videoOptions);
        currentGallery = grid;
        content = footer;
        content.setTag(grid);
        grid.addVideos(videos, 0);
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
            if (isChannelVisible(channel.id)) {
                channelCount++;
                loadChannelFeed(channel.id, channel.title, 0, content, grid, loading, displayed);
            }
        }
        if (channelCount == 0) {
            content.removeView(loading);
            if (videos.isEmpty()) {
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

    private boolean isChannelVisible(String channelId) {
        return activeChannelFilter == null || (!activeChannelFilter.startsWith("category:") && activeChannelFilter.equals(channelId));
    }

    private boolean isVideoAllowed(String profile, VideoStore.Video video) {
        if (profile == null) return false;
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
            if (!entry.completed && isVideoAllowed(activeProfile, entry.video)
                    && isChannelVisible(entry.video.channelId)) continuing.add(entry);
        }
        currentGallery.history(all, continuing);
    }

    private void videoOptions(VideoStore.Video video) {
        WatchHistory.Entry entry = history.find(activeProfile, video.id);
        new AlertDialog.Builder(this).setTitle(video.title.split("  •  ", 2)[0])
                .setItems(new String[]{entry != null && !entry.completed ? "Pokračovat od " + VideoGallery.time(entry.position) : "Přehrát",
                        "Přehrát od začátku"}, (dialog, which) -> play(video, which == 1)).show();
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
        long left = remaining(activeProfile);
        if (left != Long.MAX_VALUE) {
            TextView time = text("⏱ zbývá " + Math.max(1, (left + 59) / 60) + " min  ", 17, Color.rgb(252, 163, 17));
            time.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(time, new LinearLayout.LayoutParams(-2, dp(48)));
        }
        row.addView(profile, new LinearLayout.LayoutParams(-2, dp(48)));
        return row;
    }

    private View categoryRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView all = categoryChip("Vše", activeChannelFilter == null, null);
        row.addView(all);
        for (VideoStore.Category category : store.categories(activeProfile)) {
            String filter = "category:" + category.id;
            row.addView(categoryChip(category.title, filter.equals(activeChannelFilter), filter));
        }
        String[][] chips = {{SLIVKI_CHANNEL, "Toto je Slivki"}, {CRUNCHLABS_CHANNEL, "CrunchLabs"},
                {EVERY_BRICK_CHANNEL, "Every Brick"}, {PAW_PATROL_CZECH_CHANNEL, "Tlapková patrola – česky"},
                {KIDIBLI_CHANNEL, "Kidibli"}};
        for (String[] chip : chips)
            if (builtIn(activeProfile, chip[0]))
                row.addView(categoryChip(chip[1], chip[0].equals(activeChannelFilter), chip[0]));
        for (VideoStore.Channel channel : store.channels(activeProfile))
            row.addView(categoryChip(channel.title, channel.id.equals(activeChannelFilter), channel.id));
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
                    Toast.makeText(this, key.isEmpty() ? "Nepodařilo se připojit k YouTube. Zkontrolujte internet."
                            : OfficialYouTube.explain(error), Toast.LENGTH_LONG).show();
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
        if (activeProfile != null && remaining(activeProfile) <= 0) { showLimitReached(activeProfile); return; }
        if (fromBeginning && activeProfile != null) history.remove(activeProfile, video.id);
        // The parent's search preview has no profile: nothing is saved to any child's history.
        WatchHistory.Entry saved = activeProfile == null ? null : history.find(activeProfile, video.id);
        cancelUpNext();
        playbackSession = new PlaybackSession(++playbackGeneration, activeProfile, video,
                saved == null ? 0 : saved.resumeAt());
        View current = root.getChildAt(0);
        if (current != playerShell && current != upNextScreen) retainedLibrary = current;
        requestedVideo = video.id;
        showPlayer();
    }

    /**
     * The official YouTube IFrame player, full screen and never covered by the app. The remote is
     * forwarded to it in {@link #dispatchKeyEvent}.
     */
    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void showPlayer() {
        playbackHandler.removeCallbacks(progressPoll);
        if (retainedPlayer == null) {
            retainedPlayer = configuredWebView();
            retainedPlayer.setFocusable(false); // keys go to the activity, which forwards them to the player
            retainedPlayer.addJavascriptInterface(new PlayerBridge(), "BVPlayer");
            retainedPlayer.setWebViewClient(new WebViewClient() {
                @Override public void onPageFinished(WebView view, String url) { syncPlayer(); }
            });
            String html = "<!doctype html><html><head><meta name='referrer' content='strict-origin-when-cross-origin'>"
                    + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                    + "<style>html,body,#player,iframe{width:100%;height:100%;margin:0;border:0;background:#000;overflow:hidden}</style>"
                    + "</head><body><div id='player'></div><script>" + playerScript()
                    + "</script><script src='https://www.youtube.com/iframe_api'></script></body></html>";
            retainedPlayer.loadDataWithBaseURL("https://cz.petr.bezpecnevideo.app/", html, "text/html", "UTF-8", null);
        }
        webView = retainedPlayer;
        if (webView.getParent() instanceof ViewGroup) ((ViewGroup) webView.getParent()).removeView(webView);
        webView.onResume(); syncPlayer();
        LinearLayout shell = new LinearLayout(this); shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(Color.BLACK); shell.addView(webView, new LinearLayout.LayoutParams(-1, 0, 1));
        // Keep the TV awake while a video is shown (screensaver would stop it after ~5 min).
        shell.setKeepScreenOn(true);
        playerShell = shell;
        render(shell); playbackHandler.postDelayed(progressPoll, 1000);
    }

    /** Calls from player.js; they may arrive on any thread and for an old session. */
    private final class PlayerBridge {
        @JavascriptInterface public void ended(long session, int ignored) {
            runOnUiThread(() -> {
                PlaybackSession captured = playbackSession;
                if (captured != null && captured.generation == session && root.getChildAt(0) == playerShell) {
                    captureProgress(false);
                    offerNextVideo(captured);
                }
            });
        }

        @JavascriptInterface public void error(long session, int code) {
            runOnUiThread(() -> {
                PlaybackSession captured = playbackSession;
                if (captured == null || captured.generation != session || root.getChildAt(0) != playerShell) return;
                String message = code == 101 || code == 150
                        ? "Autor tohoto videa nepovolil přehrávání mimo YouTube."
                        : code == 100 ? "Video už na YouTube není dostupné." : "Video se nepodařilo přehrát.";
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                closePlayer();
            });
        }
    }

    /**
     * After a video ends, show (instead of the player, never over it) the next allowed video of the
     * same gallery and start it after a short countdown.
     */
    private void offerNextVideo(PlaybackSession captured) {
        if (captured.profile == null || !(retainedLibrary instanceof VideoGallery) || !captured.profile.equals(activeProfile)) return;
        VideoGallery gallery = (VideoGallery) retainedLibrary;
        VideoStore.Video next = gallery.nextAfter(captured.video.id);
        while (next != null && !isVideoAllowed(captured.profile, next)) next = gallery.nextAfter(next.id);
        if (next == null) return;
        VideoStore.Video chosen = next;
        LinearLayout screen = page();
        screen.setGravity(Gravity.CENTER);
        screen.setKeepScreenOn(true);
        TextView heading = title("Další video", 30);
        heading.setGravity(Gravity.CENTER);
        TextView name = text(chosen.title.split("  •  ", 2)[0], 24, Color.WHITE);
        name.setGravity(Gravity.CENTER);
        TextView countdown = text("", 18, Color.LTGRAY);
        countdown.setGravity(Gravity.CENTER);
        Button now = bigButton("▶   Přehrát hned", Color.rgb(230, 33, 23));
        Button back = button("Zpět na videa", NAVY);
        screen.addView(heading, wide());
        screen.addView(name, wide());
        screen.addView(countdown, wide());
        LinearLayout.LayoutParams nowSize = new LinearLayout.LayoutParams(dp(360), dp(78));
        nowSize.setMargins(0, dp(18), 0, dp(10));
        screen.addView(now, nowSize);
        screen.addView(back, new LinearLayout.LayoutParams(dp(360), dp(58)));
        Runnable start = () -> {
            if (captured.generation != playbackGeneration || root.getChildAt(0) != upNextScreen) return;
            View library = retainedLibrary;
            play(chosen, false);
            if (library instanceof VideoGallery) ((VideoGallery) library).focusVideo(chosen.id);
        };
        now.setOnClickListener(v -> start.run());
        back.setOnClickListener(v -> closePlayer());
        int[] seconds = {8};
        upNextCountdown = new Runnable() {
            @Override public void run() {
                if (root.getChildAt(0) != upNextScreen) return;
                if (seconds[0] <= 0) { start.run(); return; }
                countdown.setText("Spustí se za " + seconds[0] + " s");
                seconds[0]--;
                playbackHandler.postDelayed(this, 1000);
            }
        };
        playbackHandler.removeCallbacks(progressPoll);
        upNextScreen = screen;
        render(screen);
        now.requestFocus();
        playbackHandler.post(upNextCountdown);
    }

    private void cancelUpNext() {
        if (upNextCountdown != null) playbackHandler.removeCallbacks(upNextCountdown);
        upNextCountdown = null;
        upNextScreen = null;
    }

    /** Remote control while the player is on screen: OK pauses, arrows skip 10 s. */
    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (retainedPlayer != null && playerShell != null && root.getChildAt(0) == playerShell) {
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

    private String playerScript() {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(getAssets().open("player.js"), "UTF-8"))) {
            StringBuilder script = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) script.append(line).append('\n');
            return script.toString();
        } catch (java.io.IOException error) { throw new IllegalStateException("Missing player script", error); }
    }

    private void captureProgress(boolean pause) {
        PlaybackSession captured = playbackSession;
        if (retainedPlayer == null || captured == null) return;
        retainedPlayer.evaluateJavascript("window.playbackSnapshot ? playbackSnapshot(" + pause + ") : null", value -> {
            if (isDestroyed() || captured.generation != playbackGeneration) return;
            try {
                JSONObject snapshot = new JSONObject(value);
                if (!captured.video.id.equals(snapshot.optString("id"))
                        || snapshot.optLong("session", -1) != captured.generation
                        || !isVideoAllowed(captured.profile, captured.video)) return;
                double position = snapshot.getDouble("position");
                history.save(captured.profile, captured.video, position,
                        snapshot.getDouble("duration"), snapshot.optBoolean("ended"));
                if (captured.lastPosition >= 0) screenTime.addWatched(captured.profile, position - captured.lastPosition);
                captured.lastPosition = position;
                if (pause && captured.profile.equals(activeProfile)) refreshHistory();
                if (!pause && remaining(captured.profile) <= 0 && root.getChildAt(0) == playerShell) {
                    // Today's time is up: stop the video and say goodbye for today.
                    closePlayer();
                    showLimitReached(captured.profile);
                }
            } catch (Exception ignored) { }
        });
    }

    private void closePlayer() {
        cancelUpNext();
        if (webView == retainedPlayer && retainedPlayer != null) {
            playbackHandler.removeCallbacks(progressPoll);
            captureProgress(true);
            requestedVideo = null;
            retainedPlayer.onPause();
            if (retainedPlayer.getParent() instanceof ViewGroup)
                ((ViewGroup) retainedPlayer.getParent()).removeView(retainedPlayer);
            webView = null;
            playerShell = null;
            if (retainedLibrary != null) {
                View library = retainedLibrary;
                retainedLibrary = null;
                render(library);
                refreshHistory();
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

    /** Tablet or phone paired with the TV: sync when opened and every minute while on screen. */
    private final Runnable syncTick = new Runnable() {
        @Override public void run() {
            if (isFinishing() || television || !LibrarySync.paired(MainActivity.this)) return;
            LibrarySync.request(MainActivity.this);
            playbackHandler.postDelayed(this, 60_000);
        }
    };

    @Override protected void onPause() {
        playbackHandler.removeCallbacks(syncTick);
        playbackHandler.removeCallbacks(progressPoll);
        if (upNextCountdown != null) playbackHandler.removeCallbacks(upNextCountdown);
        if (webView == retainedPlayer) captureProgress(true);
        requestedVideo = null;
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
        playbackHandler.removeCallbacks(syncTick);
        playbackHandler.post(syncTick);
        // Tablet/phone: coming back from the YouTube app after sharing, show the newly added video.
        if (!television && store != null && activeProfile != null && currentGallery != null
                && root.getChildAt(0) == currentGallery) showLibrary();
        if (onProfilePicker) updater.checkQuietly(() -> onProfilePicker && !isFinishing());
        if (webView == retainedPlayer && playbackSession != null) {
            retainedPlayer.evaluateJavascript("if(window.resumeTracking)resumeTracking();", null);
            playbackHandler.removeCallbacks(progressPoll);
            playbackHandler.postDelayed(progressPoll, 1000);
        }
    }

    @Override protected void onDestroy() {
        LanService.setProfileListener(null);
        LanService.setLibraryListener(null);
        LibrarySync.setListener(null);
        playbackHandler.removeCallbacks(syncTick);
        playbackHandler.removeCallbacks(progressPoll);
        channelExecutor.shutdownNow();
        cancelUpNext();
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
        /** Last player position seen, to count only real watching towards the daily limit. */
        double lastPosition = -1;
        PlaybackSession(long generation, String profile, VideoStore.Video video, double start) {
            this.generation = generation; this.profile = profile; this.video = video; this.start = start;
        }
    }

    /** The parent area: only the three everyday actions. Content is managed from the PC page. */
    private void showParentArea() {
        adminSearch = false;
        currentGallery = null;
        LinearLayout content = page();
        content.addView(header("Správce", "Hotovo", v -> showProfilePicker()));
        content.addView(space(16));
        Button add = bigButton("➕   Přidat nové video", Color.rgb(230, 33, 23));
        add.setOnClickListener(v -> { if (television) askSearchText(); else explainSharing(); });
        Button update = bigButton("⬇   Aktualizovat aplikaci", Color.rgb(42, 106, 72));
        update.setOnClickListener(v -> new AppUpdater(this).checkAndInstall());
        Button newProfile = bigButton("👤   Nový profil", Color.rgb(54, 123, 245));
        newProfile.setOnClickListener(v -> askNewProfile());
        for (Button button : new Button[]{add, update, newProfile}) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, dp(86));
            size.setMargins(dp(60), dp(10), dp(60), dp(10));
            content.addView(button, size);
        }
        LinearLayout small = new LinearLayout(this);
        small.setGravity(Gravity.CENTER);
        Button limits = button("⏱  Časové limity", NAVY);
        limits.setOnClickListener(v -> chooseLimits());
        Button pin = button("🔒  Změnit PIN", NAVY);
        pin.setOnClickListener(v -> changePin());
        LinearLayout.LayoutParams limitsSize = new LinearLayout.LayoutParams(dp(260), dp(52));
        limitsSize.setMargins(0, 0, dp(16), 0);
        small.addView(limits, limitsSize);
        small.addView(pin, new LinearLayout.LayoutParams(dp(260), dp(52)));
        LinearLayout.LayoutParams smallSize = new LinearLayout.LayoutParams(-1, -2);
        smallSize.setMargins(0, dp(14), 0, 0);
        content.addView(small, smallSize);
        if (television) addPairing(content);
        else addHouseholdSync(content);
        PhoneVideoServer server = LanService.server();
        String pc = server != null && server.isOpen() ? "   •   Správa obsahu z PC: " + server.origin() + "/" : "";
        TextView info = text("Verze " + installedVersion() + pc, 14, Color.GRAY);
        info.setGravity(Gravity.CENTER);
        content.addView(space(18));
        content.addView(info, wide());
        render(scroll(content));
        add.requestFocus();
    }

    /** Tablet or phone: pairing with the TV that shares its profiles and videos with this device. */
    private void addHouseholdSync(LinearLayout content) {
        boolean paired = LibrarySync.paired(this);
        Button link = button(paired ? "📺  Propojeno s TV" : "📺  Propojit s TV", NAVY);
        link.setOnClickListener(v -> { if (LibrarySync.paired(this)) householdOptions(); else findTvForSync(); });
        LinearLayout.LayoutParams linkSize = new LinearLayout.LayoutParams(dp(300), dp(52));
        linkSize.gravity = Gravity.CENTER_HORIZONTAL;
        linkSize.setMargins(0, dp(10), 0, 0);
        content.addView(link, linkSize);
        String status;
        if (!paired) status = "Propojený tablet a TV mají společné profily a videa.";
        else switch (LibrarySync.state()) {
            case CODE_REJECTED: status = "TV nepřijala kód. Propoj znovu s novým kódem z TV."; break;
            case TV_UNREACHABLE: status = "TV teď není dostupná. Sladí se, až budeš doma na Wi-Fi."; break;
            default:
                long last = store.lastSync();
                status = last == 0 ? "Slaďuji s TV…" : "Sladěno s TV v " + new java.text.SimpleDateFormat("H:mm",
                        java.util.Locale.ROOT).format(new java.util.Date(last));
        }
        TextView note = text(status, 14, Color.GRAY);
        note.setGravity(Gravity.CENTER);
        content.addView(note, wide());
    }

    private void householdOptions() {
        new AlertDialog.Builder(this).setTitle("Propojení s TV")
                .setItems(new String[]{"Sladit teď", "Propojit znovu (nový kód nebo jiná TV)", "Zrušit propojení"}, (dialog, which) -> {
                    if (which == 0) { LibrarySync.request(this); Toast.makeText(this, "Slaďuji s TV…", Toast.LENGTH_SHORT).show(); }
                    else if (which == 1) findTvForSync();
                    else new AlertDialog.Builder(this).setTitle("Zrušit propojení s TV?")
                            .setMessage("Profily a videa zůstanou v tomto zařízení, jen se přestanou slaďovat s TV.")
                            .setPositiveButton("Zrušit propojení", (d, w) -> { LibrarySync.unpair(this); showParentArea(); })
                            .setNegativeButton("Ponechat", null).show();
                }).setNegativeButton("Zavřít", null).show();
    }

    private void findTvForSync() {
        Toast.makeText(this, "Hledám TV v domácí síti…", Toast.LENGTH_SHORT).show();
        new cz.petr.bezpecnevideo.share.TvFinder(this).find(found -> {
            if (isFinishing()) return;
            if (found.isEmpty()) { askTvAddress(); return; }
            if (found.size() == 1) { askSyncCode(found.get(0).origin, found.get(0).name); return; }
            String[] names = new String[found.size()];
            for (int i = 0; i < names.length; i++) names[i] = found.get(i).name;
            new AlertDialog.Builder(this).setTitle("Se kterou TV propojit?")
                    .setItems(names, (dialog, which) -> askSyncCode(found.get(which).origin, found.get(which).name))
                    .setNegativeButton("Zrušit", null).show();
        });
    }

    private void askTvAddress() {
        EditText address = input("Adresa TV, např. 192.168.1.20:32796");
        new AlertDialog.Builder(this).setTitle("TV jsem nenašel")
                .setMessage("Zkontroluj, že je tablet na stejné Wi-Fi jako TV a že Bezpečné video na TV běží. "
                        + "Adresu najdeš na TV ve Správci dole.")
                .setView(address)
                .setPositiveButton("Pokračovat", (dialog, which) -> {
                    String origin = cz.petr.bezpecnevideo.share.Tv.normaliseAddress(address.getText().toString());
                    if (origin == null) Toast.makeText(this, "Adresa není platná.", Toast.LENGTH_LONG).show();
                    else askSyncCode(origin, "TV");
                })
                .setNegativeButton("Zrušit", null).show();
    }

    private void askSyncCode(String origin, String name) {
        EditText code = input("Kód z TV (Správce, dole)");
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        new AlertDialog.Builder(this).setTitle("Propojit s „" + name + "“")
                .setMessage("Zadej kód z TV: Správce, dole „Kód pro telefon a PC“.")
                .setView(code)
                .setPositiveButton("Propojit", (dialog, which) -> {
                    String typed = code.getText().toString().replace(" ", "");
                    channelExecutor.execute(() -> {
                        String message;
                        boolean ok = false;
                        try {
                            ok = LibrarySync.test(origin, typed);
                            message = ok ? "✓ Propojeno s TV. Profily a videa se teď slaďují." : "Kód nesouhlasí. Zkus to znovu.";
                        } catch (Exception error) {
                            message = "TV neodpovídá. Je zapnutá a na stejné Wi-Fi?";
                        }
                        boolean paired = ok;
                        String shown = message;
                        runOnUiThread(() -> {
                            if (isFinishing()) return;
                            if (paired) LibrarySync.pair(this, origin, typed);
                            Toast.makeText(this, shown, Toast.LENGTH_LONG).show();
                            if (!onProfilePicker && activeProfile == null) showParentArea();
                        });
                    });
                })
                .setNegativeButton("Zrušit", null).show();
    }

    /** After the TV's state arrived (or a paired device changed the TV): show the current profiles and videos. */
    private void refreshAfterSync() {
        if (store == null || isFinishing()) return;
        if (activeProfile != null && store.profile(activeProfile) == null) {
            if (webView != null) closePlayer();
            showProfilePicker();
            return;
        }
        if (onProfilePicker) showProfilePicker();
        else if (activeProfile != null && currentGallery != null && root.getChildAt(0) == currentGallery) showLibrary();
    }

    /** Tablet or phone: videos are added from the YouTube app on this device. */
    private void explainSharing() {
        new AlertDialog.Builder(this).setTitle("Přidat nové video")
                .setMessage("1. Otevři aplikaci YouTube.\n2. U videa nebo kanálu klepni na Sdílet.\n"
                        + "3. Vyber Bezpečné video a profil.\n\nVideo se hned objeví v tom profilu.")
                .setPositiveButton("Otevřít YouTube", (dialog, which) -> {
                    android.content.Intent youtube = getPackageManager().getLaunchIntentForPackage("com.google.android.youtube");
                    if (youtube == null) youtube = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("https://m.youtube.com/"));
                    try { startActivity(youtube); }
                    catch (Exception error) { Toast.makeText(this, "YouTube se nepodařilo otevřít.", Toast.LENGTH_LONG).show(); }
                })
                .setNegativeButton("Zavřít", null).show();
    }

    /** TV only: pairing code and QR for phones and the PC page, behind the parent PIN. */
    private void addPairing(LinearLayout content) {
        String code = store.pairingCode();
        LinearLayout pairing = new LinearLayout(this);
        pairing.setGravity(Gravity.CENTER);
        TextView codeText = title("Kód pro telefon a PC:  " + code.substring(0, 3) + " " + code.substring(3), 20);
        Button newCode = button("Nový kód", NAVY);
        newCode.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("Vytvořit nový kód?")
                .setMessage("Telefony, zkratky v iPhonu a prohlížeče s dosavadním kódem přestanou fungovat, dokud nezadáte nový kód.")
                .setPositiveButton("Nový kód", (dialog, which) -> {
                    store.newPairingCode();
                    PhoneVideoServer running = LanService.server();
                    if (running != null) running.rotateToken();
                    showParentArea();
                }).setNegativeButton("Zrušit", null).show());
        pairing.addView(codeText, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams newCodeSize = new LinearLayout.LayoutParams(dp(150), dp(48));
        newCodeSize.setMargins(dp(18), 0, 0, 0);
        pairing.addView(newCode, newCodeSize);
        content.addView(space(10));
        content.addView(pairing, wide());
        // QR for the iPhone camera: opens the TV's page, pairs Safari and shows the one-action shortcut.
        PhoneVideoServer lan = LanService.server();
        if (lan != null) {
            try {
                LinearLayout qrRow = new LinearLayout(this);
                qrRow.setGravity(Gravity.CENTER);
                ImageView qr = new ImageView(this);
                qr.setImageBitmap(PhonePairing.qr(lan.origin() + "/sdilet#kod=" + code));
                qr.setContentDescription("QR kód pro spárování iPhonu s televizí");
                qrRow.addView(qr, new LinearLayout.LayoutParams(dp(200), dp(200)));
                TextView qrHelp = text("Telefon (iPhone i Android): naskenuj QR kód.\nSpáruje se s TV a ukáže,\njak posílat videa ze Sdílet.", 16, Color.LTGRAY);
                qrHelp.setPadding(dp(24), 0, 0, 0);
                qrRow.addView(qrHelp, new LinearLayout.LayoutParams(-2, -2));
                content.addView(qrRow, wide());
            } catch (Exception ignored) { } // the code above is enough to pair by hand
        }
    }

    // ---- Daily screen-time limits per profile ----

    /** Seconds the profile may still watch today on this device ({@link Long#MAX_VALUE} = no limit). */
    private long remaining(String profile) {
        return profile == null ? Long.MAX_VALUE : screenTime.remainingSeconds(profile, store.dailyLimit(profile));
    }

    /** Shown instead of the profile when today's time is used up; a parent can allow more with the PIN. */
    private void showLimitReached(String profile) {
        currentGallery = null;
        activeProfile = profile; // Back returns to the profile tiles
        VideoStore.Profile meta = store.profile(profile);
        LinearLayout screen = page();
        screen.setGravity(Gravity.CENTER);
        TextView moon = text("🌙", 64, Color.WHITE);
        moon.setGravity(Gravity.CENTER);
        TextView heading = title("Pro dnešek je to všechno", 30);
        heading.setGravity(Gravity.CENTER);
        TextView message = text((meta == null ? "" : meta.name + ", ") + "dnešní čas na videa vypršel. Zítra zase!", 20, Color.LTGRAY);
        message.setGravity(Gravity.CENTER);
        Button back = bigButton("Zpět na profily", NAVY);
        back.setOnClickListener(v -> showProfilePicker());
        Button more = button("Rodič: přidat čas", Color.rgb(70, 74, 86));
        more.setOnClickListener(v -> requestPin(() -> allowMoreTime(profile)));
        screen.addView(moon, wide());
        screen.addView(heading, wide());
        screen.addView(message, wide());
        LinearLayout.LayoutParams backSize = new LinearLayout.LayoutParams(dp(360), dp(78));
        backSize.setMargins(0, dp(24), 0, dp(10));
        screen.addView(back, backSize);
        screen.addView(more, new LinearLayout.LayoutParams(dp(360), dp(56)));
        render(screen);
        back.requestFocus();
    }

    private void allowMoreTime(String profile) {
        int[] minutes = {15, 30, 60};
        new AlertDialog.Builder(this).setTitle("Přidat čas jen pro dnešek")
                .setItems(new String[]{"+ 15 minut", "+ 30 minut", "+ 1 hodina"}, (dialog, which) -> {
                    screenTime.allowMore(profile, minutes[which]);
                    activeProfile = profile;
                    activeChannelFilter = null;
                    showLibrary();
                }).setNegativeButton("Zrušit", null).show();
    }

    private static String limitLabel(int minutes) {
        if (minutes <= 0) return "bez limitu";
        return minutes % 60 == 0 ? (minutes / 60) + " h denně" : minutes + " min denně";
    }

    /** Správce: daily limit for each profile. */
    private void chooseLimits() {
        List<VideoStore.Profile> profiles = store.profiles();
        String[] labels = new String[profiles.size()];
        for (int i = 0; i < labels.length; i++)
            labels[i] = profiles.get(i).emoji + "   " + profiles.get(i).name + "  –  " + limitLabel(store.dailyLimit(profiles.get(i).id));
        new AlertDialog.Builder(this).setTitle("Časové limity")
                .setItems(labels, (dialog, which) -> chooseLimit(profiles.get(which)))
                .setNegativeButton("Hotovo", null).show();
    }

    private void chooseLimit(VideoStore.Profile profile) {
        int[] options = {0, 30, 45, 60, 90, 120};
        String[] labels = new String[options.length];
        int current = store.dailyLimit(profile.id), checked = -1;
        for (int i = 0; i < options.length; i++) {
            labels[i] = options[i] == 0 ? "Bez limitu" : limitLabel(options[i]);
            if (options[i] == current) checked = i;
        }
        new AlertDialog.Builder(this).setTitle("Denní limit – " + profile.name)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    store.setDailyLimit(profile.id, options[which]);
                    dialog.dismiss();
                    chooseLimits();
                }).setNegativeButton("Zrušit", null).show();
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

    /** Channels allowed directly in code (not removable from the parent page). Keep in sync with showLibrary(). */
    static String[][] builtInChannels(String profile) {
        if (VideoStore.MATYSEK.equals(profile)) return new String[][]{
                {SLIVKI_CHANNEL, "Toto je Slivki"},
                {CRUNCHLABS_CHANNEL, "CrunchLabs – český dabing"},
                {EVERY_BRICK_CHANNEL, "Every Brick"}};
        if (VideoStore.FILIPEK.equals(profile)) return new String[][]{
                {PAW_PATROL_CZECH_CHANNEL, "Tlapková patrola – česky"},
                {KIDIBLI_CHANNEL, "Kidibli"}};
        return new String[0][];
    }

    private void askSearchText() {
        if (store.apiKey().isEmpty()) { askApiKey(this::askSearchText); return; }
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
        grid.listTitle("Výsledky z YouTube");
        TextView status = text("Hledám na YouTube…", 17, Color.LTGRAY);
        status.setPadding(0, dp(24), 0, dp(24));
        footer.addView(status, wide());
        Button more = button("Načíst další výsledky", NAVY);
        more.setVisibility(View.GONE);
        footer.addView(more, wide());
        render(grid);
        channelExecutor.execute(() -> {
            try {
                YouTubeSearch search = new YouTubeSearch(store.apiKey(), query);
                YouTubeSearch.Page first = search.first();
                runOnUiThread(() -> showSearchPage(generation, grid, search, first, status, more, true));
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (generation != searchGeneration || isDestroyed()) return;
                    status.setText(OfficialYouTube.explain(error));
                    if (OfficialYouTube.keyProblem(error)) {
                        more.setText("Zadat YouTube API klíč");
                        more.setVisibility(View.VISIBLE);
                        more.setOnClickListener(v -> askApiKey(() -> showSearchResults(query)));
                        more.requestFocus();
                    }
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

    /** Search uses the official YouTube Data API, which needs the parent's own free API key. */
    private void askApiKey(Runnable then) {
        EditText key = input("YouTube Data API klíč");
        key.setText(store.apiKey());
        new AlertDialog.Builder(this).setTitle("YouTube API klíč")
                .setMessage("Vyhledávání používá oficiální YouTube Data API. V Google Cloud Console založte projekt, "
                        + "zapněte „YouTube Data API v3“ a vytvořte API klíč (zdarma, asi 100 hledání denně). "
                        + "Klíč se uloží jen do této TV.")
                .setView(key)
                .setPositiveButton("Uložit", (dialog, which) -> {
                    String value = key.getText().toString().trim();
                    if (value.isEmpty()) return;
                    store.setApiKey(value);
                    catalog.clear();
                    then.run();
                }).setNegativeButton("Zrušit", null).show();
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
        view.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true);
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) { return false; }
        });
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
        else if (webView != null) closePlayer();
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
