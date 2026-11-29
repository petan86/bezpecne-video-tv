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
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ImageView;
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
    private boolean searchChoiceOpen;
    private PhoneVideoServer phoneServer;
    private boolean phoneStopped;
    private final Runnable startLan = new Runnable() {
        @Override public void run() {
            if (isDestroyed()) return;
            try { ensurePhoneServer(); }
            catch (Exception error) { playbackHandler.postDelayed(this, 5000); }
        }
    };
    private boolean phoneScreen;
    private boolean onProfilePicker;
    private final AppUpdater updater = new AppUpdater(this);
    private Object phoneRequest;
    private TextView phoneReceived;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store = new VideoStore(this);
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
        currentGallery = null;
        activeProfile = null;
        // Profile tiles only. Parent settings are managed from a PC; the TV parent area stays
        // reachable by holding OK on any tile (still protected by the PIN).
        LinearLayout tiles = new LinearLayout(this);
        tiles.setOrientation(LinearLayout.HORIZONTAL);
        tiles.setGravity(Gravity.CENTER);
        tiles.setBackgroundColor(DARK);
        Button matysek = profileButton("🦊", "Matýsek", Color.rgb(54, 123, 245), VideoStore.MATYSEK);
        Button filipek = profileButton("🐸", "Filípek", Color.rgb(34, 160, 107), VideoStore.FILIPEK);
        Button hudba = profileButton("🎵", "Hudba", Color.rgb(142, 68, 210), VideoStore.HUDBA);
        for (Button tile : new Button[]{matysek, filipek, hudba}) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(250), dp(230));
            size.setMargins(dp(18), 0, dp(18), 0);
            tiles.addView(tile, size);
        }
        render(tiles);
        matysek.requestFocus();
        onProfilePicker = true;
        updater.checkQuietly(() -> onProfilePicker && !isFinishing());
    }

    private Button profileButton(String emoji, String name, int color, String profile) {
        Button button = button(emoji + "\n" + name, color);
        button.setTextSize(34);
        button.setLineSpacing(dp(6), 1f);
        button.setOnClickListener(v -> { activeProfile = profile; activeChannelFilter = null; showLibrary(); });
        button.setOnLongClickListener(v -> { requestPin(this::showParentArea); return true; });
        button.setContentDescription("Otevřít profil " + name);
        button.setAllCaps(false);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setPadding(dp(20), dp(12), dp(20), dp(12));
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
        button.setFocusable(true);
        button.setOnFocusChangeListener((v, focused) -> v.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(120).start());
        return button;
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
        row.addView(profile, new LinearLayout.LayoutParams(dp(150), dp(48)));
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
        chip.setOnFocusChangeListener((v, focused) -> v.animate()
                .scaleX(focused ? 1.08f : 1f).scaleY(focused ? 1.08f : 1f).setDuration(100).start());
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
        if (!store.apiKey().isEmpty()) {
            Button more = button("Načítám " + channelTitle + "…", NAVY);
            content.addView(more, wide());
            if (loading.getParent() == content) content.removeView(loading);
            loadCatalogPage(channelId, channelTitle, languagePriority, "", content, grid, displayed, more);
            return;
        }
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
                    more.setEnabled(true);
                    more.setText("Zkusit znovu – " + title);
                    more.setOnClickListener(v -> loadCatalogPage(channelId, title, priority, token,
                            content, grid, displayed, more));
                    Toast.makeText(this, error instanceof java.io.IOException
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
        if (!isVideoAllowed(activeProfile, video)) {
            Toast.makeText(this, "Toto video už není povolené.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (fromBeginning) history.remove(activeProfile, video.id);
        WatchHistory.Entry saved = history.find(activeProfile, video.id);
        playbackSession = new PlaybackSession(++playbackGeneration, activeProfile, video,
                saved == null ? 0 : saved.resumeAt());
        retainedLibrary = root.getChildAt(0);
        requestedVideo = video.id;
        PlaybackSession captured = playbackSession;
        nativePlayer = new NativeYouTubePlayer(this, video.id, playbackSession.start,
                new NativeYouTubePlayer.Listener() {
                @Override public void onProgress(double position, double duration, boolean ended) {
                    if (captured.generation == playbackGeneration && isVideoAllowed(captured.profile, captured.video))
                        history.save(captured.profile, captured.video, position, duration, ended);
                }
                @Override public void onError(String detail) {
                    if (captured.generation == playbackGeneration && nativePlayer != null)
                        showIframeFallback(captured);
                }
                @Override public void onEnded() {
                    if (captured.generation == playbackGeneration && nativePlayer != null) offerNextVideo(captured);
                }
                });
        render(nativePlayer);
        playbackHandler.removeCallbacks(progressPoll);
        playbackHandler.postDelayed(progressPoll, 1000);
    }

    /** After a video ends, count down and continue with the next allowed video from the same gallery. */
    private void offerNextVideo(PlaybackSession captured) {
        if (!(retainedLibrary instanceof VideoGallery) || !captured.profile.equals(activeProfile)) return;
        VideoGallery gallery = (VideoGallery) retainedLibrary;
        VideoStore.Video next = gallery.nextAfter(captured.video.id);
        while (next != null && !isVideoAllowed(captured.profile, next)) next = gallery.nextAfter(next.id);
        if (next == null) return;
        VideoStore.Video chosen = next;
        String[] title = chosen.title.split("  •  ", 2);
        nativePlayer.showUpNext(title[0], () -> {
            if (captured.generation != playbackGeneration || nativePlayer == null) return;
            View library = retainedLibrary;
            playbackHandler.removeCallbacks(progressPoll);
            nativePlayer.release(); // saves the finished video as watched
            nativePlayer = null;
            play(chosen, false);
            retainedLibrary = library; // return to the gallery, not to the previous player
            if (library instanceof VideoGallery) ((VideoGallery) library).focusVideo(chosen.id);
        });
    }

    private void showIframeFallback(PlaybackSession captured) {
        playbackHandler.removeCallbacks(progressPoll);
        if (nativePlayer != null) { nativePlayer.release(); nativePlayer = null; }
        requestedVideo = captured.video.id;
        if (retainedPlayer == null) {
            retainedPlayer = configuredWebView();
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
        // Keep the TV awake while the fallback player is shown (screensaver would stop it after ~5 min).
        shell.setKeepScreenOn(true);
        render(shell); playbackHandler.postDelayed(progressPoll, 1000);
        Toast.makeText(this, "Nativní stream nebyl dostupný, používám záložní přehrávač.", Toast.LENGTH_LONG).show();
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
                history.save(captured.profile, captured.video, snapshot.getDouble("position"),
                        snapshot.getDouble("duration"), snapshot.optBoolean("ended"));
                if (pause && captured.profile.equals(activeProfile)) refreshHistory();
            } catch (Exception ignored) { }
        });
    }

    private void closePlayer() {
        if (nativePlayer != null) {
            playbackHandler.removeCallbacks(progressPoll);
            nativePlayer.release(); nativePlayer = null; requestedVideo = null;
            if (retainedLibrary != null) {
                View library = retainedLibrary; retainedLibrary = null; render(library); refreshHistory(); return;
            }
        } else if (webView == retainedPlayer && retainedPlayer != null) {
            playbackHandler.removeCallbacks(progressPoll);
            captureProgress(true);
            requestedVideo = null;
            retainedPlayer.onPause();
            if (retainedPlayer.getParent() instanceof ViewGroup)
                ((ViewGroup) retainedPlayer.getParent()).removeView(retainedPlayer);
            webView = null;
            if (retainedLibrary != null) {
                View library = retainedLibrary;
                retainedLibrary = null;
                render(library);
                return;
            }
        } else if (webView != null) { webView.stopLoading(); webView.destroy(); webView = null; }
        if (activeProfile != null) showLibrary(); else showProfilePicker();
    }

    private void syncPlayer() {
        if (retainedPlayer != null) retainedPlayer.evaluateJavascript("if(window.selectVideo)selectVideo("
                + (requestedVideo == null ? "null" : "'" + requestedVideo + "'") + ","
                + (playbackSession == null ? 0 : playbackSession.start) + "," + playbackGeneration + ");", null);
    }

    @Override protected void onPause() {
        if (phoneScreen) closePhoneAdd();
        playbackHandler.removeCallbacks(progressPoll);
        if (nativePlayer != null) { nativePlayer.cancelUpNext(); nativePlayer.reportProgress(true); }
        if (webView == retainedPlayer) captureProgress(true);
        requestedVideo = null;
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (nativePlayer != null) {
            nativePlayer.resumePlayback();
            playbackHandler.removeCallbacks(progressPoll);
            playbackHandler.postDelayed(progressPoll, 1000);
        }
        if (webView != null) webView.onResume();
        if (onProfilePicker) updater.checkQuietly(() -> onProfilePicker && !isFinishing());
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

    private void showParentArea() {
        LinearLayout content = page();
        content.addView(header("Rodičovská správa", "Hotovo", v -> showProfilePicker()));
        // Kept at the top so it is reachable without scrolling on the TV.
        Button update = button("⬇  Zkontrolovat a nainstalovat aktualizaci", Color.rgb(42, 106, 72));
        update.setOnClickListener(v -> new AppUpdater(this).checkAndInstall());
        content.addView(update, wide());
        content.addView(text("Nainstalovaná verze " + installedVersion()
                + " • aktualizace se stahují z projektu petan86/bezpecne-video-tv na GitHubu.", 13, Color.GRAY));
        content.addView(space(12));
        Button phone = button("Správa z PC nebo mobilu – IP adresa / QR", Color.rgb(230, 33, 23));
        phone.setOnClickListener(v -> showPhoneAdd());
        content.addView(phone, wide());
        content.addView(text("V prohlížeči na stejné síti lze videa přidávat, prohlížet a odebírat.", 15, Color.LTGRAY));
        content.addView(space(16));
        content.addView(title("Přidat povolené video", 25));
        content.addView(text("Vložte odkaz na YouTube video nebo celý kanál a vyberte, komu se zobrazí.", 16, Color.LTGRAY));
        content.addView(space(12));
        Button search = button("🔎  Vyhledat video přímo na YouTube", Color.rgb(230, 33, 23));
        search.setOnClickListener(v -> askSearchText());
        content.addView(search, wide());
        content.addView(text("Stačí napsat název videa; odkaz není potřeba opisovat.", 13, Color.GRAY));
        content.addView(space(14));
        EditText url = input("Odkaz na YouTube video nebo kanál");
        EditText videoTitle = input("Název pro dítě");
        content.addView(url, wide());
        content.addView(videoTitle, wide());
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button addMatysek = button("Přidat Matýskovi", Color.rgb(54, 123, 245));
        Button addFilipek = button("Přidat Filípkovi", Color.rgb(34, 160, 107));
        Button addHudba = button("Přidat do Hudby", Color.rgb(142, 68, 210));
        View.OnClickListener add = v -> {
            String profile = v == addMatysek ? VideoStore.MATYSEK : v == addFilipek ? VideoStore.FILIPEK : VideoStore.HUDBA;
            String link = url.getText().toString();
            if (store.addVideo(profile, link, videoTitle.getText().toString())) {
                Toast.makeText(this, "Video bylo povoleno", Toast.LENGTH_SHORT).show();
                showParentArea();
            } else if (ChannelIdentity.channelUrl(link) != null) {
                addChannelFromLink(profile, link, videoTitle.getText().toString());
            } else Toast.makeText(this, "Vložte odkaz na YouTube video nebo kanál", Toast.LENGTH_LONG).show();
        };
        addMatysek.setOnClickListener(add); addFilipek.setOnClickListener(add); addHudba.setOnClickListener(add);
        actions.addView(addMatysek, new LinearLayout.LayoutParams(0, dp(58), 1));
        actions.addView(addFilipek, new LinearLayout.LayoutParams(0, dp(58), 1));
        actions.addView(addHudba, new LinearLayout.LayoutParams(0, dp(58), 1));
        content.addView(actions, wide());
        content.addView(space(28));
        Button archive = button("Celý archiv kanálů – nastavit API klíč", NAVY);
        archive.setOnClickListener(v -> configureCatalog());
        content.addView(archive, wide());
        content.addView(text(store.apiKey().isEmpty() ? "Zobrazuje se pouze krátký seznam nejnovějších videí."
                : "Archiv je zapnutý: 50 videí na stránku a tlačítko Načíst další.", 13, Color.GRAY));
        Button premium = button("YouTube Premium – přihlášení a kontrola", Color.rgb(190, 30, 45));
        premium.setOnClickListener(v -> showPremiumLogin());
        content.addView(premium, wide());
        content.addView(text("Přihlášení probíhá přímo na stránce YouTube. Aplikace heslo neukládá.", 13, Color.GRAY));
        content.addView(space(26));
        content.addView(title("Povolený obsah", 24));
        addManagementList(content, VideoStore.MATYSEK, "Matýsek");
        addManagementList(content, VideoStore.FILIPEK, "Filípek");
        addManagementList(content, VideoStore.HUDBA, "Hudba");
        content.addView(space(18));
        Button pin = button("Změnit rodičovský PIN", NAVY);
        pin.setOnClickListener(v -> changePin());
        content.addView(pin, wide());
        render(scroll(content));
    }

    private String installedVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception ignored) { return "?"; }
    }

    private void askSearchText() {
        EditText query = input("Co chcete na YouTube najít?");
        new AlertDialog.Builder(this)
                .setTitle("Vyhledat video")
                .setView(query)
                .setPositiveButton("Vyhledat", (dialog, which) -> {
                    String value = query.getText().toString().trim();
                    if (!value.isEmpty()) showYouTubeSearch(value);
                })
                .setNegativeButton("Zrušit", null)
                .show();
    }

    private void showPhoneAdd() {
        phoneScreen = true;
        Object request = new Object();
        phoneRequest = request;
        LinearLayout content = page();
        content.setKeepScreenOn(true);
        content.addView(header("Přidat video z mobilu", "Hotovo", v -> closePhoneAdd()));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView qr = new ImageView(this);
        qr.setContentDescription("QR kód pro jednorázové přidávání videí z mobilu");
        row.addView(qr, new LinearLayout.LayoutParams(dp(250), dp(250)));
        LinearLayout instructions = new LinearLayout(this);
        instructions.setOrientation(LinearLayout.VERTICAL);
        instructions.setPadding(dp(28), 0, 0, 0);
        instructions.addView(title("Naskenuj QR kód fotoaparátem mobilu", 24));
        instructions.addView(text("1. Mobil připoj ke stejné domácí Wi-Fi jako TV.\n2. Na YouTube: Sdílet → Kopírovat odkaz.\n3. V otevřené stránce vlož odkaz a vyber dítě.", 18, Color.WHITE));
        instructions.addView(text("Přístup nemá časový limit a pokračuje i po stisku Hotovo. Ukončí se až s aplikací. Používej jen na své domácí síti.", 15, Color.LTGRAY));
        TextView connection = text("Připravuji připojení…", 15, Color.LTGRAY);
        instructions.addView(connection);
        TextView received = text("", 16, Color.rgb(129, 228, 168));
        phoneReceived = received;
        received.setMaxLines(2);
        instructions.addView(received);
        row.addView(instructions, new LinearLayout.LayoutParams(0, -2, 1));
        content.addView(row, wide());
        render(scroll(content));
        channelExecutor.execute(() -> {
            PhoneVideoServer started = null;
            try {
                started = ensurePhoneServer();
                android.graphics.Bitmap bitmap = PhonePairing.qr(started.origin() + "/");
                PhoneVideoServer server = started;
                runOnUiThread(() -> {
                    if (!phoneScreen || phoneRequest != request || isDestroyed()) return;
                    qr.setImageBitmap(bitmap);
                    connection.setText("Na PC otevřete: " + server.origin() + "/\nStálý port 32795. QR kód ani přístupový klíč nejsou potřeba. Přístup mají zařízení v domácí síti.");
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!phoneScreen || phoneRequest != request || isDestroyed()) return;
                    connection.setText("Připojení se nepodařilo připravit. Připoj TV k domácí Wi-Fi nebo kabelem, pak zkus QR kód znovu. Je potřeba místní IPv4 adresa.");
                });
            }
        });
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
                    boolean saved = store.addVideo(profile, id, title);
                    if (saved) runOnUiThread(() -> {
                        if (phoneReceived != null) phoneReceived.setText("Povoleno "
                                + profileDative(profile) + ": " + title);
                    });
                    return saved;
                },
                new PhoneVideoServer.Administration() {
                    @Override public JSONObject list() { return remoteParentList(); }
                    @Override public boolean remove(String profile, String type, String id) {
                        if ("video".equals(type)) store.removeVideo(profile, id);
                        else {
                            if (builtIn(profile, id)) store.removeBuiltIn(profile, id);
                            store.removeChannel(profile, id);
                        }
                        return true;
                    }
                    @Override public String createCategory(String profile, String title) {
                        return store.addCategory(profile, title);
                    }
                    @Override public boolean moveVideo(String profile, String videoId, String categoryId) {
                        return store.moveVideo(profile, videoId, categoryId);
                    }
                    @Override public boolean removeCategory(String profile, String categoryId) {
                        return store.removeCategory(profile, categoryId);
                    }
                }, -1, 32795, true)
                .channels(ChannelIdentity::resolve, (profile, id, title) -> {
                    boolean saved = store.addChannel(profile, id, title);
                    if (saved) runOnUiThread(() -> {
                        if (phoneReceived != null) phoneReceived.setText("Povolen kanál "
                                + profileDative(profile) + ": " + title);
                    });
                    return saved;
                });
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
            for (String profile : new String[]{VideoStore.MATYSEK, VideoStore.FILIPEK, VideoStore.HUDBA}) {
                JSONArray videos = new JSONArray(), channels = new JSONArray();
                for (VideoStore.Video video : store.videos(profile))
                    videos.put(new JSONObject().put("id", video.id).put("title", video.title).put("category", video.categoryId));
                JSONArray categories = new JSONArray();
                for (VideoStore.Category category : store.categories(profile))
                    categories.put(new JSONObject().put("id", category.id).put("title", category.title));
                for (String[] builtIn : builtInChannels(profile))
                    if (!store.isBuiltInRemoved(profile, builtIn[0])) channels.put(new JSONObject().put("id", builtIn[0]).put("title", builtIn[1]).put("builtin", true));
                for (VideoStore.Channel channel : store.channels(profile))
                    channels.put(new JSONObject().put("id", channel.id).put("title", channel.title));
                result.put(profile, new JSONObject().put("videos", videos).put("channels", channels).put("categories", categories));
            }
        } catch (Exception ignored) { }
        return result;
    }

    private synchronized void stopPhoneSession() {
        phoneStopped = true;
        playbackHandler.removeCallbacks(startLan);
        phoneScreen = false;
        phoneRequest = null;
        phoneReceived = null;
        if (phoneServer != null) { phoneServer.close(); phoneServer = null; }
    }

    private void closePhoneAdd() {
        phoneScreen = false;
        phoneRequest = null;
        phoneReceived = null;
        showParentArea();
    }

    private void configureCatalog() {
        EditText key = input("YouTube Data API klíč");
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setText(store.apiKey());
        new AlertDialog.Builder(this).setTitle("Celý archiv kanálů")
                .setMessage("V Google Cloud zapněte YouTube Data API v3 a vytvořte API klíč. Klíč se uloží jen do této aplikace. Prázdné pole zapne původní seznam novinek.")
                .setView(key).setPositiveButton("Uložit", (dialog, which) -> {
                    store.setApiKey(key.getText().toString());
                    catalog.clear();
                    showParentArea();
                }).setNegativeButton("Zrušit", null).show();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void showYouTubeSearch(String query) {
        searchChoiceOpen = false;
        webView = configuredWebView();
        webView.addJavascriptInterface(new ParentSearchBridge(), "BezpecneVideo");
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleSearchNavigation(request.getUrl().toString(), view.getTitle());
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (handleSearchNavigation(url, view.getTitle())) view.stopLoading();
            }
            @Override public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                handleSearchNavigation(url, view.getTitle());
            }
            @Override public void onPageFinished(WebView view, String url) {
                injectTvSelection(view);
            }
        });
        String encoded = Uri.encode(query);
        webView.loadUrl("https://m.youtube.com/results?search_query=" + encoded);
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(Color.WHITE);
        shell.addView(header("Šipkami označte video a stiskněte OK", "Zpět", v -> closeSearch()), new LinearLayout.LayoutParams(-1, dp(64)));
        shell.addView(webView, new LinearLayout.LayoutParams(-1, 0, 1));
        render(shell);
        webView.requestFocus();
    }

    private void injectTvSelection(WebView view) {
        String script = "(function(){" +
                "if(window.__bezpecneVideoInstalled)return;window.__bezpecneVideoInstalled=true;" +
                "var style=document.createElement('style');" +
                "style.textContent='a[data-bv-selectable=true]{display:block!important} a[data-bv-selectable=true]:focus{outline:7px solid #FCA311!important;outline-offset:3px!important;background:#FFF0C7!important;border-radius:8px!important}';" +
                "document.head.appendChild(style);" +
                "function label(a){var n=a.querySelector(\"#video-title,yt-formatted-string,h3,[aria-label]\");return ((n&&(n.textContent||n.getAttribute('aria-label')))||a.textContent||'Povolené video').trim().substring(0,180);}" +
                "function bind(){document.querySelectorAll('a[href]').forEach(function(a){" +
                "var h=a.getAttribute('href')||'';var video=h.indexOf('/watch')>=0&&h.indexOf('v=')>=0;var channel=h.indexOf('/channel/UC')>=0||h.indexOf('/@')===0;" +
                "if((!video&&!channel)||a.dataset.bvBound)return;a.dataset.bvBound='1';a.dataset.bvSelectable='true';a.tabIndex=0;" +
                "a.addEventListener('click',function(e){var u=new URL(a.href,location.href);" +
                "if(video){var id=u.searchParams.get('v');if(id){e.preventDefault();e.stopImmediatePropagation();BezpecneVideo.video(id,label(a));}}" +
                "else{e.preventDefault();e.stopImmediatePropagation();BezpecneVideo.channel(u.href,label(a));}},true);" +
                "});}" +
                "bind();new MutationObserver(bind).observe(document.documentElement,{childList:true,subtree:true});" +
                "setTimeout(function(){var first=document.querySelector('a[data-bv-selectable=true]');if(first)first.focus();},900);" +
                "})();";
        view.evaluateJavascript(script, null);
    }

    private final class ParentSearchBridge {
        @JavascriptInterface public void video(String videoId, String title) {
            runOnUiThread(() -> {
                if (searchChoiceOpen) return;
                searchChoiceOpen = true;
                approveSearchResult(videoId, cleanYouTubeTitle(title));
            });
        }

        @JavascriptInterface public void channel(String url, String title) {
            runOnUiThread(() -> {
                if (searchChoiceOpen) return;
                searchChoiceOpen = true;
                resolveAndApproveChannel(url, cleanYouTubeTitle(title));
            });
        }
    }

    private boolean handleSearchNavigation(String url, String pageTitle) {
        if (url == null || searchChoiceOpen) return false;
        String videoId = VideoStore.extractVideoId(url);
        if (videoId != null) {
            searchChoiceOpen = true;
            approveSearchResult(videoId, cleanYouTubeTitle(pageTitle));
            return true;
        }
        if (url.contains("youtube.com/channel/UC") || url.contains("youtube.com/@")) {
            searchChoiceOpen = true;
            resolveAndApproveChannel(url, cleanYouTubeTitle(pageTitle));
            return true;
        }
        return false;
    }

    private void approveSearchResult(String videoId, String title) {
        String safeTitle = title == null || title.isEmpty() ? "Povolené video" : title;
        new AlertDialog.Builder(this)
                .setTitle("Komu povolit video? – " + safeTitle)
                .setItems(PROFILE_CHOICES, (dialog, which) -> saveSearchResult(PROFILE_IDS[which], videoId, safeTitle))
                .setNegativeButton("Zrušit", (dialog, which) -> searchChoiceOpen = false)
                .setOnCancelListener(dialog -> searchChoiceOpen = false)
                .show();
    }

    private void saveSearchResult(String profile, String videoId, String title) {
        store.addVideo(profile, videoId, title);
        Toast.makeText(this, "Video bylo povoleno", Toast.LENGTH_SHORT).show();
        searchChoiceOpen = false;
    }

    private void resolveAndApproveChannel(String channelUrl, String visibleTitle) {
        Toast.makeText(this, "Načítám kanál…", Toast.LENGTH_SHORT).show();
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                String channelId = ChannelIdentity.directId(channelUrl);
                String channelTitle = visibleTitle;
                if (channelId == null) {
                    VideoStore.Channel resolved = ChannelIdentity.resolve(channelUrl);
                    channelId = resolved.id;
                    channelTitle = resolved.title;
                }
                if (channelId == null) throw new IllegalStateException("ID kanálu nebylo nalezeno");
                String finalId = channelId;
                String finalTitle = channelTitle == null || channelTitle.isEmpty() ? "Povolený kanál" : channelTitle;
                runOnUiThread(() -> approveChannel(finalId, finalTitle));
            } catch (Exception exception) {
                runOnUiThread(() -> {
                    searchChoiceOpen = false;
                    Toast.makeText(this, "Kanál se nepodařilo načíst.", Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void approveChannel(String channelId, String title) {
        new AlertDialog.Builder(this)
                .setTitle("Komu povolit celý kanál „" + title + "“? (i budoucí videa)")
                .setItems(PROFILE_CHOICES, (dialog, which) -> saveChannel(PROFILE_IDS[which], channelId, title))
                .setNegativeButton("Zrušit", (dialog, which) -> searchChoiceOpen = false)
                .setOnCancelListener(dialog -> searchChoiceOpen = false)
                .show();
    }

    private void saveChannel(String profile, String channelId, String title) {
        store.addChannel(profile, channelId, title);
        searchChoiceOpen = false;
        Toast.makeText(this, "Celý kanál byl povolen", Toast.LENGTH_SHORT).show();
    }

    /** TV parent area: a channel link pasted into the link field allows the whole channel for {@code profile}. */
    private void addChannelFromLink(String profile, String link, String typedTitle) {
        Toast.makeText(this, "Načítám kanál…", Toast.LENGTH_SHORT).show();
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                VideoStore.Channel channel = ChannelIdentity.resolve(link);
                String title = !typedTitle.trim().isEmpty() ? typedTitle.trim()
                        : channel.title == null || channel.title.isEmpty() ? "Povolený kanál" : channel.title;
                boolean saved = store.addChannel(profile, channel.id, title);
                runOnUiThread(() -> {
                    Toast.makeText(this, saved ? "Celý kanál „" + title + "“ byl povolen " + profileDative(profile)
                            : "Tento kanál nelze povolit.", Toast.LENGTH_LONG).show();
                    if (saved) showParentArea();
                });
            } catch (Exception exception) {
                runOnUiThread(() -> Toast.makeText(this, "Kanál se nepodařilo načíst.", Toast.LENGTH_LONG).show());
            }
        });
    }

    private String cleanYouTubeTitle(String title) {
        if (title == null) return "Povolené video";
        return title.replace(" - YouTube", "").trim();
    }

    private void closeSearch() {
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
        showParentArea();
    }

    private void addManagementList(LinearLayout content, String profile, String name) {
        content.addView(title(name, 20));
        List<VideoStore.Video> videos = store.videos(profile);
        if (videos.isEmpty()) content.addView(text("Zatím bez videí", 15, Color.GRAY));
        for (VideoStore.Video video : videos) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = text(video.title, 16, Color.WHITE);
            Button remove = button("Odebrat", Color.rgb(180, 48, 48));
            remove.setOnClickListener(v -> { store.removeVideo(profile, video.id); showParentArea(); });
            row.addView(label, new LinearLayout.LayoutParams(0, dp(56), 1));
            row.addView(remove, new LinearLayout.LayoutParams(dp(110), dp(48)));
            content.addView(row, wide());
        }
        for (VideoStore.Channel channel : store.channels(profile)) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = text("Kanál: " + channel.title, 16, Color.WHITE);
            Button remove = button("Odebrat", Color.rgb(180, 48, 48));
            remove.setOnClickListener(v -> { store.removeChannel(profile, channel.id); showParentArea(); });
            row.addView(label, new LinearLayout.LayoutParams(0, dp(56), 1));
            row.addView(remove, new LinearLayout.LayoutParams(dp(110), dp(48)));
            content.addView(row, wide());
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void showPremiumLogin() {
        webView = configuredWebView();
        webView.loadUrl("https://m.youtube.com/paid_memberships");
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.addView(header("YouTube Premium", "Zpět", v -> { webView.stopLoading(); webView.destroy(); webView = null; showParentArea(); }), new LinearLayout.LayoutParams(-1, dp(64)));
        shell.addView(webView, new LinearLayout.LayoutParams(-1, 0, 1));
        render(shell);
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

    private void changePin() {
        EditText pin = input("Nový PIN (4–8 číslic)");
        pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle("Změnit PIN").setView(pin)
                .setPositiveButton("Uložit", (dialog, which) -> {
                    String value = pin.getText().toString();
                    if (value.matches("[0-9]{4,8}")) { store.setPin(value); Toast.makeText(this, "PIN změněn", Toast.LENGTH_SHORT).show(); }
                    else Toast.makeText(this, "PIN musí mít 4 až 8 číslic", Toast.LENGTH_LONG).show();
                }).setNegativeButton("Zrušit", null).show();
    }

    @Override public void onBackPressed() {
        if (phoneScreen) { closePhoneAdd(); return; }
        if (customView != null) {
            customViewCallback.onCustomViewHidden();
            customView = null;
            customViewCallback = null;
            closePlayer();
        }
        else if (nativePlayer != null || webView != null) closePlayer();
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
    private static final String[] PROFILE_CHOICES = {"🦊  Matýskovi", "🐸  Filípkovi", "🎵  Do Hudby"};
    private static final String[] PROFILE_IDS = {VideoStore.MATYSEK, VideoStore.FILIPEK, VideoStore.HUDBA};
    private String profileName() {
        if (VideoStore.MATYSEK.equals(activeProfile)) return "Matýsek";
        if (VideoStore.FILIPEK.equals(activeProfile)) return "Filípek";
        return "Hudba";
    }
    private static String profileDative(String profile) {
        if (VideoStore.MATYSEK.equals(profile)) return "Matýskovi";
        if (VideoStore.FILIPEK.equals(profile)) return "Filípkovi";
        return "do Hudby";
    }
}
