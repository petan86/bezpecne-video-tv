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
import android.view.KeyEvent;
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
    private VideoStore store;
    private WatchHistory history;
    private ScreenTime screenTime;
    private VideoGallery currentGallery;
    private final Handler playbackHandler = new Handler(Looper.getMainLooper());
    private PlaybackSession playbackSession;
    private long playbackGeneration;
    private View playerShell;
    /** False while the app is in the background: no next video may start then. */
    private boolean inForeground;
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
    private final ExecutorService channelExecutor = Executors.newFixedThreadPool(3);
    private FrameLayout root;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private boolean adminSearch;
    private boolean onProfilePicker;
    /** TV: PC page, phone sharing to the TV, D-pad. Tablet or phone: videos come from the YouTube app's Share. */
    private boolean television;
    /**
     * Tablet or phone paired with the TV: fetch the TV's changes every 15 seconds while the app is on
     * screen (one small request in the home network; the screen redraws only when something changed).
     */
    private static final long SYNC_INTERVAL_MS = 15_000;
    private final Runnable syncTick = new Runnable() {
        @Override public void run() {
            if (isFinishing() || television || !LibrarySync.paired(MainActivity.this)) return;
            LibrarySync.request(MainActivity.this);
            playbackHandler.postDelayed(this, SYNC_INTERVAL_MS);
        }
    };
    /** The library changed while a video was playing: rebuild the gallery when the player closes. */
    private boolean libraryDirty;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        L.load(this); // before the first text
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
        // Changes from the PC page or a paired tablet (on the TV), or from the TV (on a paired tablet).
        LanService.setLibraryListener(this::refreshAfterChange);
        LibrarySync.setListener(this::refreshAfterChange);
        LanService.start(this);
        // Veřejná verze nemá výchozí PIN: rodič si ho nastaví hned při prvním spuštění.
        if (!store.hasPin()) { if (L.picked(this)) showGuide(0, true); else showLanguagePicker(true); }
        else if (reopenParentTab >= 0) {
            // Language changed in the Parent area: come back to it, already unlocked.
            parentTab = reopenParentTab;
            reopenParentTab = -1;
            showParentArea();
        } else handleShared(getIntent());
    }

    @Override protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (handlePreview(intent)) return;
        handleShared(intent);
    }

    /** Debug builds only: {@code adb shell am start ... --es preview limit|tabs|queue|repeat|help} shows that screen. */
    private boolean handlePreview(android.content.Intent intent) {
        String preview = intent == null ? null : intent.getStringExtra("preview");
        if (!BuildConfig.DEBUG || preview == null) return false;
        intent.removeExtra("preview");
        List<VideoStore.Profile> profiles = store.profiles();
        if (profiles.isEmpty() || !store.hasPin()) return false;
        if (webView != null) closePlayer();
        if ("tabs".equals(preview)) showTabs(profiles.get(0).id);
        else if ("queue".equals(preview)) showQueue(null);
        else if ("repeat".equals(preview)) chooseRepeat(profiles.get(0));
        else if ("repeats".equals(preview)) chooseRepeat();
        else if ("help".equals(preview)) { parentTab = TAB_HELP; showParentArea(); }
        else showLimitReached(profiles.get(0).id);
        return true;
    }

    /** Tablet a telefon: YouTube → Sdílet → Bezpečné video. Rodič odemkne PINem a vybere profil. */
    private void handleShared(android.content.Intent intent) {
        if (intent == null || !android.content.Intent.ACTION_SEND.equals(intent.getAction())) return;
        String text = intent.getStringExtra(android.content.Intent.EXTRA_TEXT);
        intent.setAction(null); // po otočení obrazovky se nepřidává znovu
        String id = VideoStore.findVideoId(text);
        if (id == null) {
            Toast.makeText(this, L.t("Tohle není odkaz na video z YouTube.", "This is not a link to a YouTube video."), Toast.LENGTH_LONG).show();
            return;
        }
        if (!store.hasPin()) return; // první spuštění: nejdřív PIN a profil
        // Into the queue without the PIN: children never see queued videos. The parent gives them
        // to a child later, many at once (Parent area → Videos → Queue).
        int size = store.enqueue(id, "");
        if (size < 0) {
            Toast.makeText(this, L.t("Fronta je plná. Nejdřív ji ve Správci roztřiďte.", "The queue is full. Sort it in the Parent area first."), Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, L.t("✓ Přidáno do fronty (", "✓ Added to the queue (") + size + L.t(")  •  rozdělíte ve Správci", ")  •  sort it in the Parent area"), Toast.LENGTH_SHORT).show();
        channelExecutor.execute(() -> {
            try { store.setQueuedTitle(id, YouTubePreview.lookup(id).optString("title", "")); }
            catch (Exception failed) {
                if (YouTubePreview.unplayable(failed))
                    store.setQueuedTitle(id, L.t("⚠ V aplikaci nepůjde přehrát", "⚠ Will not play in the app"));
            }
        });
        if (onProfilePicker) showProfilePicker(); // the queue count on the parent tile
        // Straight back to YouTube for the next video.
        moveTaskToBack(true);
    }

    /** Vybere profil, zjistí název videa a uloží ho. */
    private void addVideoTo(String id, Runnable done) {
        if (store.profiles().isEmpty()) {
            Toast.makeText(this, L.t("Nejdřív vytvořte profil dítěte.", "Create a child profile first."), Toast.LENGTH_LONG).show();
            askNewProfile();
            return;
        }
        chooseProfile(L.t("Do kterého profilu?", "Which profile?"), profile -> {
            for (VideoStore.Video video : store.videos(profile)) if (video.id.equals(id)) return true;
            return false;
        }, profile -> channelExecutor.execute(() -> {
            String title = "";
            boolean unplayable = false;
            try { title = YouTubePreview.lookup(id).optString("title", ""); }
            catch (Exception failed) { unplayable = YouTubePreview.unplayable(failed); }
            String name = title;
            boolean warn = unplayable;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (!warn) { saveVideo(profile, id, name, done); return; }
                new AlertDialog.Builder(this).setTitle(L.t("Video nepůjde přehrát", "The video will not play"))
                        .setMessage(YouTubePreview.unplayableWarning())
                        .setPositiveButton(L.t("Nepřidávat", "Do not add"), null)
                        .setNegativeButton(L.t("Přesto přidat", "Add anyway"), (dialog, which) -> saveVideo(profile, id, name, done))
                        .show();
            });
        }));
    }

    private void saveVideo(String profile, String id, String name, Runnable done) {
        boolean ok = store.addVideo(profile, id, name);
        Toast.makeText(this, ok ? L.t("✓ Video je povolené", "✓ The video is allowed") + (name.isEmpty() ? "" : ": " + name)
                : L.t("Video se nepodařilo přidat", "The video could not be added"), Toast.LENGTH_LONG).show();
        if (ok && done != null) done.run();
    }

    // ---- Language: chosen on the first start, changed later in Parent area → Linking ----

    /** Big two-button choice, readable in both languages; the first start continues with the guide. */
    /** Set just before recreate() for a language change, so the new activity reopens the Parent area. */
    private static int reopenParentTab = -1;

    private void showLanguagePicker(boolean firstRun) {
        adminSearch = false;
        currentGallery = null;
        LinearLayout screen = page();
        screen.setGravity(Gravity.CENTER);
        ImageView icon = new ImageView(this);
        icon.setImageResource(cz.petr.bezpecnevideo.R.drawable.app_icon);
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(140), dp(140));
        iconSize.gravity = Gravity.CENTER_HORIZONTAL;
        screen.addView(icon, iconSize);
        screen.addView(space(20));
        TextView heading = title("Vyberte jazyk  •  Choose a language", 26);
        heading.setGravity(Gravity.CENTER);
        screen.addView(heading, wide());
        screen.addView(space(20));
        FlowRow choices = new FlowRow(this, dp(16)).centered();
        Button czech = bigButton("🇨🇿   Čeština", NAVY);
        Button english = bigButton("🇬🇧   English", NAVY);
        czech.setOnClickListener(v -> chooseLanguage(L.CZECH, firstRun));
        english.setOnClickListener(v -> chooseLanguage(L.ENGLISH, firstRun));
        for (Button choice : new Button[]{czech, english}) {
            ViewGroup.MarginLayoutParams size = new ViewGroup.MarginLayoutParams(dp(260), dp(84));
            size.setMargins(dp(10), 0, dp(10), 0);
            choices.addView(choice, size);
        }
        screen.addView(choices, new LinearLayout.LayoutParams(-1, -2));
        TextView note = text(firstRun ? "Jazyk můžete později změnit ve Správci.  •  You can change it later in the Parent area."
                : L.t("Platí pro tuto aplikaci v tomto zařízení.", "Applies to the app on this device."), 15, Color.LTGRAY);
        note.setGravity(Gravity.CENTER);
        screen.addView(space(16));
        screen.addView(note, wide());
        render(scroll(screen));
        (L.czech() ? czech : english).requestFocus();
    }

    private void chooseLanguage(String language, boolean firstRun) {
        L.set(this, language);
        if (firstRun) { showGuide(0, true); return; }
        reopenParentTab = TAB_LINK;
        recreate(); // every screen and dialog in the new language; the Parent area stays open
    }

    private String languageLabel() {
        String choice = L.choice(this);
        if (L.CZECH.equals(choice)) return "Čeština";
        if (L.ENGLISH.equals(choice)) return "English";
        return L.t("Podle zařízení (", "Device language (") + (L.czech() ? "čeština" : "English") + ")";
    }

    // ---- Picture guide: shown once after installation, and again from Parent area → Help ----

    private static final int GUIDE_PAGES = 5;
    /** The guide was opened from the start screen: it returns there, not to Parent area → Help. */
    private boolean guideFromHome;

    /** One page of the guide; {@code firstRun} ends it with setting the PIN, otherwise it returns to Help. */
    private void showGuide(int page, boolean firstRun) {
        adminSearch = false;
        currentGallery = null;
        LinearLayout screen = page();
        screen.setGravity(Gravity.CENTER);
        String title, body;
        View picture;
        switch (page) {
            case 1:
                if (television) {
                    picture = guideEmojiRow("💻", "📱", "➜", "📺");
                    title = L.t("Videa posíláte z počítače nebo telefonu", "Send videos from a computer or phone");
                    body = L.t("Ve Správci (záložka Propojení) najdete adresu stránky a QR kód. Na stejné Wi-Fi tam vložíte odkaz z YouTube a video je hned na TV.",
                            "The Parent area (Linking tab) shows a page address and a QR code. On the same Wi-Fi paste a YouTube link there and the video is on the TV at once.");
                } else {
                    picture = guideShareSheet();
                    title = L.t("Video přidáte přes Sdílet", "Add a video with Share");
                    body = L.t("V aplikaci YouTube nebo v prohlížeči klepněte u videa na Sdílet a vyberte Bezpečné video. Video se uloží do fronty a vy ho pak ve Správci přiřadíte dítěti – klidně víc videí naráz.",
                            "In the YouTube app or a browser tap Share on a video and choose Safe Video. It goes to a queue; later in the Parent area you give it to a child – many videos at once if you like.");
                }
                break;
            case 2:
                picture = guideProfiles();
                title = L.t("Každé dítě má svůj profil", "Every child has a profile");
                body = L.t("Profil má vlastní videa, kategorie a denní časový limit. Když čas vyprší, aplikace dítěti řekne, že pro dnešek je hotovo.",
                        "A profile has its own videos, categories and daily time limit. When the time is up, the app tells the child that's all for today.");
                break;
            case 3:
                picture = guideEmojiRow("📱", "⇄", "📺");
                title = L.t("Tablet a TV si rozumí", "Tablet and TV work together");
                body = L.t("Propojte tablet s TV (Správce → Propojení). Co přidáte na jednom, objeví se i na druhém. Jen v domácí síti, bez cloudu a bez účtů.",
                        "Link the tablet with the TV (Parent area → Linking). What you add on one appears on the other. Home network only, no cloud, no accounts.");
                break;
            case 4:
                picture = guidePin();
                title = L.t("Všechno hlídá rodičovský PIN", "The parent PIN guards everything");
                body = firstRun
                        ? L.t("Do Správce (⚙ na úvodní obrazovce) se dostanete jen s PINem. Teď si ho nastavíte. Celý návod najdete ve Správci v záložce Návod.",
                              "The Parent area (⚙ on the start screen) opens only with the PIN. You will set it now. The full help is in the Parent area under Help.")
                        : L.t("Do Správce (⚙ na úvodní obrazovce) se dostanete jen s PINem. Děti ho nemají znát.",
                              "The Parent area (⚙ on the start screen) opens only with the PIN. Children should not know it.");
                break;
            default:
                ImageView icon = new ImageView(this);
                icon.setImageResource(localIcon());
                picture = icon;
                title = L.t("Vítejte v Bezpečném videu", "Welcome to Safe Video");
                body = L.t("Děti tu vidí jen videa, která jim sami povolíte. Žádná doporučená videa, žádné vyhledávání, žádné nekonečné posouvání.",
                        "Children see only the videos you allow. No recommended videos, no search, no endless scrolling.");
        }
        LinearLayout.LayoutParams pictureSize = picture instanceof ImageView
                ? new LinearLayout.LayoutParams(dp(180), dp(180)) : new LinearLayout.LayoutParams(-2, dp(180));
        pictureSize.gravity = Gravity.CENTER_HORIZONTAL;
        screen.addView(picture, pictureSize);
        screen.addView(space(22));
        TextView heading = title(title, 28);
        heading.setGravity(Gravity.CENTER);
        screen.addView(heading, wide());
        TextView text = text(body, 18, Color.LTGRAY);
        text.setGravity(Gravity.CENTER);
        text.setLineSpacing(0, 1.2f);
        int width = Math.min(dp(700), getResources().getDisplayMetrics().widthPixels - dp(40));
        LinearLayout.LayoutParams textSize = new LinearLayout.LayoutParams(width, -2);
        textSize.gravity = Gravity.CENTER_HORIZONTAL;
        screen.addView(text, textSize);
        screen.addView(space(18));

        TextView dots = new TextView(this);
        StringBuilder dotText = new StringBuilder();
        for (int i = 0; i < GUIDE_PAGES; i++) dotText.append(i == page ? "●" : "○").append(i < GUIDE_PAGES - 1 ? "  " : "");
        dots.setText(dotText);
        dots.setTextColor(ORANGE);
        dots.setTextSize(18);
        dots.setGravity(Gravity.CENTER);
        screen.addView(dots, wide());
        screen.addView(space(14));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);
        boolean last = page == GUIDE_PAGES - 1;
        Runnable finish = () -> {
            if (firstRun) askFirstPin();
            else if (guideFromHome) showProfilePicker();
            else { parentTab = TAB_HELP; showParentArea(); }
        };
        if (page > 0) {
            Button back = button(L.t("←  Zpět", "←  Back"), NAVY);
            back.setOnClickListener(v -> showGuide(page - 1, firstRun));
            buttons.addView(back, guideButtonSize());
        } else {
            Button skip = button(L.t("Přeskočit", "Skip"), NAVY);
            skip.setOnClickListener(v -> finish.run());
            buttons.addView(skip, guideButtonSize());
        }
        Button next = button(last ? (firstRun ? L.t("Nastavit PIN  →", "Set the PIN  →") : L.t("Hotovo", "Done"))
                : L.t("Další  →", "Next  →"), NAVY);
        next.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        next.setOnClickListener(v -> { if (last) finish.run(); else showGuide(page + 1, firstRun); });
        buttons.addView(next, guideButtonSize());
        screen.addView(buttons, wide());
        render(scroll(screen));
        next.requestFocus();
    }

    private LinearLayout.LayoutParams guideButtonSize() {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(210), dp(56));
        size.setMargins(dp(10), 0, dp(10), 0);
        return size;
    }

    private android.graphics.drawable.GradientDrawable rounded(int color, int radius) {
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private View guideEmojiRow(String... parts) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        for (String part : parts) {
            boolean arrow = part.equals("➜") || part.equals("⇄");
            TextView item = text(part, arrow ? 48 : 80, arrow ? ORANGE : Color.WHITE);
            item.setPadding(dp(12), 0, dp(12), 0);
            row.addView(item);
        }
        return row;
    }

    /** A drawing of the system Share panel with Safe Video highlighted. */
    private View guideShareSheet() {
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(22), dp(12), dp(22), dp(12));
        sheet.setBackground(rounded(SURFACE, 18));
        TextView label = text(L.t("Sdílet", "Share"), 15, Color.LTGRAY);
        sheet.addView(label);
        LinearLayout apps = new LinearLayout(this);
        apps.setGravity(Gravity.CENTER_VERTICAL);
        String[][] others = {{"📋", L.t("Kopírovat", "Copy")}, {"💬", L.t("Zprávy", "Messages")}};
        for (String[] other : others) apps.addView(guideShareApp(text(other[0], 34, Color.WHITE), other[1], false));
        ImageView ours = new ImageView(this);
        ours.setImageResource(localIcon());
        apps.addView(guideShareApp(ours, L.t("Bezpečné video", "Safe Video"), true));
        apps.addView(guideShareApp(text("✉", 34, Color.WHITE), L.t("E-mail", "Email"), false));
        sheet.addView(apps);
        return sheet;
    }

    private View guideShareApp(View picture, String name, boolean highlighted) {
        LinearLayout app = new LinearLayout(this);
        app.setOrientation(LinearLayout.VERTICAL);
        app.setGravity(Gravity.CENTER);
        app.setPadding(dp(10), dp(8), dp(10), dp(8));
        if (highlighted) {
            android.graphics.drawable.GradientDrawable ring = rounded(Color.rgb(60, 52, 30), 14);
            ring.setStroke(dp(3), ORANGE);
            app.setBackground(ring);
        }
        LinearLayout.LayoutParams pictureSize = new LinearLayout.LayoutParams(dp(64), dp(64));
        app.addView(picture, pictureSize);
        if (picture instanceof TextView) ((TextView) picture).setGravity(Gravity.CENTER);
        TextView label = text(name, 13, highlighted ? Color.WHITE : Color.LTGRAY);
        label.setGravity(Gravity.CENTER);
        app.addView(label);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(110), -2);
        size.setMargins(dp(4), 0, dp(4), 0);
        app.setLayoutParams(size);
        return app;
    }

    /** A drawing of the start screen: two child profiles, the time limit and the parent tile. */
    private View guideProfiles() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        String[][] tiles = {{"🐻", L.t("Anička", "Anna"), "⏱ 45 min"}, {"🚀", L.t("Tomík", "Tom"), "⏱ 30 min"}, {"⚙", L.t("Správce", "Parent"), "🔒"}};
        int[] colors = {0xFFE07A2E, 0xFF2BA8B8, Color.rgb(70, 74, 86)};
        for (int i = 0; i < tiles.length; i++) {
            LinearLayout tile = new LinearLayout(this);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setGravity(Gravity.CENTER);
            tile.setBackground(rounded(colors[i], 18));
            TextView emoji = text(tiles[i][0], 44, Color.WHITE);
            emoji.setGravity(Gravity.CENTER);
            tile.addView(emoji);
            TextView name = title(tiles[i][1], 17);
            name.setGravity(Gravity.CENTER);
            tile.addView(name);
            TextView badge = text(tiles[i][2], 14, Color.WHITE);
            badge.setGravity(Gravity.CENTER);
            tile.addView(badge);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(140), dp(170));
            size.setMargins(dp(10), 0, dp(10), 0);
            row.addView(tile, size);
        }
        return row;
    }

    /** A drawing of the PIN prompt. */
    private View guidePin() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(40), dp(14), dp(40), dp(14));
        box.setBackground(rounded(SURFACE, 18));
        TextView lock = text("🔒", 56, Color.WHITE);
        lock.setGravity(Gravity.CENTER);
        box.addView(lock);
        TextView dots = title("●  ●  ●  ●", 26);
        dots.setTextColor(ORANGE);
        dots.setGravity(Gravity.CENTER);
        box.addView(dots);
        return box;
    }

    /** První spuštění: rodič nastaví PIN a pak založí první profil. */
    private void askFirstPin() {
        pinPad(L.t("Vítejte! Nastavte rodičovský PIN", "Welcome! Set a parent PIN"),
                L.t("4 až 8 číslic. PIN chrání Správce: přidávání videí, profily a časové limity. Děti ho nemají znát.",
                        "4 to 8 digits. The PIN protects the Parent area: adding videos, profiles and time limits. Children should not know it."),
                false, value -> {
                    pinPad(L.t("Potvrďte PIN", "Confirm the PIN"), L.t("Zadejte stejný PIN ještě jednou.", "Enter the same PIN once more."), false, again -> {
                        if (!value.equals(again)) {
                            Toast.makeText(this, L.t("PINy se neshodují, zkuste to znovu.", "The PINs do not match, try again."), Toast.LENGTH_LONG).show();
                            askFirstPin();
                            return null;
                        }
                        store.setPin(value);
                        if (store.profiles().isEmpty()) askNewProfile(); else showProfilePicker();
                        return null;
                    });
                    return null;
                });
    }

    /**
     * PIN entry with its own number pad in the window (no system keyboard): dots, digits, delete, OK.
     * Works with touch, the TV remote's D-pad and number keys. {@code entered} returns an error to show
     * in the window (it then stays open and clears), or null to close it.
     */
    private void pinPad(String title, String message, boolean cancelable, java.util.function.Function<String, String> entered) {
        StringBuilder pin = new StringBuilder();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(20), dp(4), dp(20), dp(8));
        if (message != null) {
            TextView note = text(message, 15, Color.DKGRAY);
            note.setGravity(Gravity.CENTER);
            box.addView(note, wide());
        }
        TextView dots = text("", 30, NAVY);
        dots.setGravity(Gravity.CENTER);
        dots.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        box.addView(dots, wide());
        TextView error = text(" ", 15, Color.rgb(200, 40, 40));
        error.setGravity(Gravity.CENTER);
        box.addView(error, wide());
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(box).setCancelable(cancelable)
                .setNegativeButton(cancelable ? L.t("Zrušit", "Cancel") : null, null).create();
        Button ok = button("✓", NAVY);
        Runnable redraw = () -> {
            StringBuilder shown = new StringBuilder();
            for (int i = 0; i < Math.max(4, pin.length()); i++) shown.append(i < pin.length() ? "●" : "○").append(' ');
            dots.setText(shown.toString().trim());
            ok.setEnabled(pin.length() >= 4);
            ok.setAlpha(pin.length() >= 4 ? 1f : 0.4f);
        };
        java.util.function.IntConsumer digit = d -> {
            if (pin.length() >= 8) return;
            pin.append(d);
            error.setText(" ");
            redraw.run();
        };
        Runnable delete = () -> { if (pin.length() > 0) pin.setLength(pin.length() - 1); redraw.run(); };
        Runnable submit = () -> {
            if (pin.length() < 4) { error.setText(L.t("PIN má 4 až 8 číslic.", "The PIN has 4 to 8 digits.")); return; }
            String value = pin.toString();
            pin.setLength(0);
            redraw.run();
            String problem = entered.apply(value);
            if (problem == null) dialog.dismiss(); else error.setText(problem);
        };
        ok.setOnClickListener(v -> submit.run());
        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓"};
        LinearLayout row = null;
        Button five = null;
        for (int i = 0; i < keys.length; i++) {
            if (i % 3 == 0) {
                row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER);
                box.addView(row, new LinearLayout.LayoutParams(-2, -2));
            }
            String key = keys[i];
            Button b = key.equals("✓") ? ok : button(key, NAVY);
            b.setTextSize(26);
            b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            if (key.equals("⌫")) {
                b.setContentDescription(L.t("Smazat", "Delete"));
                b.setOnClickListener(v -> delete.run());
                b.setOnLongClickListener(v -> { pin.setLength(0); redraw.run(); return true; });
            } else if (!key.equals("✓")) {
                int d = Integer.parseInt(key);
                b.setOnClickListener(v -> digit.accept(d));
            } else b.setContentDescription(L.t("Potvrdit", "Confirm"));
            if (key.equals("5")) five = b;
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(88), dp(62));
            size.setMargins(dp(6), dp(6), dp(6), dp(6));
            row.addView(b, size);
        }
        // Keyboards and TV remotes with number keys.
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) { digit.accept(keyCode - KeyEvent.KEYCODE_0); return true; }
            if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) { digit.accept(keyCode - KeyEvent.KEYCODE_NUMPAD_0); return true; }
            if (keyCode == KeyEvent.KEYCODE_DEL) { delete.run(); return true; }
            if (keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) { submit.run(); return true; }
            return false;
        });
        redraw.run();
        dialog.show();
        if (five != null) five.requestFocus();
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
        // the parent area. Tiles wrap onto more rows when they do not fit (tablet held upright).
        FlowRow tiles = new FlowRow(this, dp(24)).centered();
        List<VideoStore.Profile> profiles = store.profiles();
        int width = profiles.size() <= 3 ? 240 : 200, height = profiles.size() <= 3 ? 220 : 190;
        Button first = null;
        for (VideoStore.Profile profile : profiles) {
            Button tile = profileButton(profile.emoji, profile.name, profile.color, profile.id);
            if (first == null) first = tile;
            ViewGroup.MarginLayoutParams size = new ViewGroup.MarginLayoutParams(dp(width), dp(height));
            size.setMargins(dp(12), 0, dp(12), 0);
            tiles.addView(tile, size);
        }
        int queued = store.queue().size();
        Button parent = profileButton("⚙", L.t("Správce", "Parent area") + (queued > 0 ? "\n📥 " + queued : ""), Color.rgb(70, 74, 86), null);
        parent.setTextSize(24);
        parent.setContentDescription(L.t("Rodičovská správa – přidat video nebo profil", "Parent area – add a video or profile"));
        parent.setOnClickListener(v -> requestPin(this::openParentArea));
        ViewGroup.MarginLayoutParams parentSize = new ViewGroup.MarginLayoutParams(dp(150), dp(height));
        parentSize.setMargins(dp(12), 0, dp(12), 0);
        tiles.addView(parent, parentSize);
        tiles.setPadding(dp(12), dp(24), dp(12), dp(90)); // room for the guide button below
        ScrollView scroller = new ScrollView(this);
        scroller.setFillViewport(true);
        scroller.setVerticalScrollBarEnabled(false);
        FrameLayout centre = new FrameLayout(this);
        centre.addView(tiles, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        scroller.addView(centre, new FrameLayout.LayoutParams(-1, -1));
        // Small, out of the way: go through the picture guide again (it only explains, nothing changes).
        FrameLayout home = new FrameLayout(this);
        home.setBackgroundColor(DARK);
        home.addView(scroller, new FrameLayout.LayoutParams(-1, -1));
        Button guide = button(L.t("❓  Znovu projít průvodce", "❓  Show the guide again"), NAVY);
        guide.setTextSize(15);
        guide.setOnClickListener(v -> { guideFromHome = true; showGuide(0, false); });
        FrameLayout.LayoutParams guideSize = new FrameLayout.LayoutParams(-2, dp(46), Gravity.BOTTOM | Gravity.END);
        guideSize.setMargins(0, 0, dp(24), dp(20));
        guide.setPadding(dp(18), 0, dp(18), 0);
        home.addView(guide, guideSize);
        render(home);
        if (first != null) first.requestFocus();
        onProfilePicker = true;
    }

    private Button profileButton(String emoji, String name, int color, String profile) {
        Button button = button(emoji + "\n" + name, color);
        button.setTextSize(name.length() > 9 ? 24 : 34);
        button.setLineSpacing(dp(6), 1f);
        button.setOnClickListener(v -> {
            if (profile != null && remaining(profile) <= 0) { showLimitReached(profile); return; }
            activeProfile = profile; activeChannelFilter = null; showLibrary();
        });
        button.setOnLongClickListener(v -> { requestPin(this::openParentArea); return true; });
        button.setContentDescription(L.t("Otevřít profil ", "Open profile ") + name);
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
        if (historyOpen()) videos.addAll(watchedVideos(activeProfile));
        else if (activeChannelFilter == null) videos.addAll(store.videos(activeProfile));
        else if (activeChannelFilter.startsWith("category:")) {
            String categoryId = activeChannelFilter.substring("category:".length());
            for (VideoStore.Video video : store.videos(activeProfile))
                if (categoryId.equals(video.categoryId)) videos.add(video);
        }
        // Watched to the end: hidden until restored in the History tab, or (parent's choice) only last and faded.
        java.util.Set<String> faded = java.util.Collections.emptySet();
        if (store.repeatMode(activeProfile) == VideoStore.REPEAT_LAST) {
            faded = history.watchedRecently(activeProfile);
            List<VideoStore.Video> fresh = new ArrayList<>(), seen = new ArrayList<>();
            for (VideoStore.Video video : videos) (faded.contains(video.id) ? seen : fresh).add(video);
            videos = fresh;
            videos.addAll(seen);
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
        currentGallery = grid;
        content = footer;
        content.setTag(grid);
        grid.addVideos(videos, 0);
        grid.faded(faded);
        applyWatched(grid);
        refreshHistory();
        render(grid);
        {
            if (videos.isEmpty() && !historyOpen()) {
                TextView empty = text(L.t("Rodič zatím nepřidal žádné video.", "No videos have been added yet."), 18, Color.LTGRAY);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(0, dp(70), 0, dp(70));
                content.addView(empty, wide());
            }
        }
    }

    /** The History tab: videos watched to the end, hidden from the list until they are restored. */
    private static final String HISTORY_FILTER = "history";

    private boolean historyOpen() { return HISTORY_FILTER.equals(activeChannelFilter); }

    /** Still allowed videos the profile has watched to the end, the latest first. */
    private List<VideoStore.Video> watchedVideos(String profile) {
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (VideoStore.Video video : store.videos(profile)) ids.add(video.id);
        List<VideoStore.Video> result = new ArrayList<>();
        for (WatchHistory.Entry entry : history.entries(profile))
            if (entry.watched && ids.contains(entry.video.id)) result.add(entry.video);
        return result;
    }

    private View restoreAllButton() {
        Button all = button(L.t("↺   Obnovit všechna", "↺   Restore all"), NAVY);
        all.setLayoutParams(new LinearLayout.LayoutParams(dp(300), dp(56)));
        all.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(L.t("Obnovit všechna zhlédnutá videa?", "Restore all watched videos?"))
                .setMessage(L.t("Historie se vyprázdní a videa budou zase v seznamu.", "The history is emptied and the videos are back in the list."))
                .setPositiveButton(L.t("Obnovit", "Restore"), (dialog, which) -> {
                    history.removeWatched(activeProfile);
                    showLibrary();
                })
                .setNegativeButton(L.t("Zrušit", "Cancel"), null).show());
        return all;
    }

    /** What the gallery lists: only watched videos (History tab), or everything but them. */
    private void applyWatched(VideoGallery grid) {
        if (historyOpen()) {
            grid.listTitle(L.t("Historie – už zhlédnutá videa", "History – videos already watched"));
            grid.watchedOnly(L.t("Zatím tu nic není. Objeví se tu videa, která dokoukáš do konce.", "Nothing here yet. Videos you watch to the end will appear here."),
                    L.t("↺  Obnovit", "↺  Restore"), video -> {
                        history.remove(activeProfile, video.id);
                        refreshHistory();
                        Toast.makeText(this, L.t("✓ Video je zpátky v seznamu", "✓ The video is back in the list"), Toast.LENGTH_SHORT).show();
                    });
        } else if (store.repeatMode(activeProfile) == VideoStore.REPEAT_HIDE)
            grid.hideWatched(L.t("Všechna videa už jsi viděl(a). Najdeš je v záložce Historie.", "You have watched every video. Find them in the History tab."));
    }

    private boolean isChannelVisible(String channelId) {
        return activeChannelFilter == null || (!activeChannelFilter.startsWith("category:") && activeChannelFilter.equals(channelId));
    }

    private boolean isVideoAllowed(String profile, VideoStore.Video video) {
        if (profile == null) return false;
        for (VideoStore.Video approved : store.videos(profile)) if (approved.id.equals(video.id)) return true;
        return false;
    }

    private void refreshHistory() {
        if (currentGallery == null || activeProfile == null) return;
        List<WatchHistory.Entry> all = history.entries(activeProfile);
        List<WatchHistory.Entry> continuing = new ArrayList<>();
        boolean hide = store.repeatMode(activeProfile) == VideoStore.REPEAT_HIDE;
        for (WatchHistory.Entry entry : all) {
            if (!entry.completed && !(hide && entry.watched) && isVideoAllowed(activeProfile, entry.video)
                    && isChannelVisible(entry.video.channelId)) continuing.add(entry);
        }
        currentGallery.history(all, continuing);
    }

    private void videoOptions(VideoStore.Video video) {
        WatchHistory.Entry entry = history.find(activeProfile, video.id);
        new AlertDialog.Builder(this).setTitle(video.title.split("  •  ", 2)[0])
                .setItems(new String[]{entry != null && !entry.completed ? L.t("Pokračovat od ", "Continue from ") + VideoGallery.time(entry.position) : L.t("Přehrát", "Play"),
                        L.t("Přehrát od začátku", "Play from the start")}, (dialog, which) -> play(video, which == 1)).show();
    }

    private View tvHomeHeader() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView playLogo = text("▶", 27, Color.WHITE);
        playLogo.setGravity(Gravity.CENTER);
        GradientDrawable red = new GradientDrawable();
        red.setColor(ORANGE); // ne červená: nesmí připomínat logo YouTube
        red.setCornerRadius(dp(10));
        playLogo.setBackground(red);
        TextView appName = title(L.t("  Bezpečné video", "  Safe Video"), 24);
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
            TextView time = text(L.t("⏱ zbývá ", "⏱ ") + Math.max(1, (left + 59) / 60) + L.t(" min  ", " min left  "), 17, Color.rgb(252, 163, 17));
            time.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(time, new LinearLayout.LayoutParams(-2, dp(48)));
        }
        row.addView(profile, new LinearLayout.LayoutParams(-2, dp(48)));
        return row;
    }

    /** Big coloured tabs with a picture, so a child who cannot read finds "the red one with the car". */
    private View categoryRow() {
        List<VideoStore.Category> categories = store.categories(activeProfile);
        FlowRow row = new FlowRow(this, dp(12));
        boolean hide = store.repeatMode(activeProfile) == VideoStore.REPEAT_HIDE;
        if (categories.isEmpty() && !hide) return row;
        row.addView(tabTile("🌈", L.t("Vše", "All"), Color.rgb(70, 74, 86), activeChannelFilter == null, v -> {
            activeChannelFilter = null;
            showLibrary();
        }), tabSize());
        for (VideoStore.Category category : categories) {
            String filter = "category:" + category.id;
            row.addView(tabTile(category.emoji, category.title, category.color, filter.equals(activeChannelFilter), v -> {
                activeChannelFilter = filter;
                showLibrary();
            }), tabSize());
        }
        if (hide) row.addView(tabTile("🕘", L.t("Historie", "History"), Color.rgb(70, 74, 86), historyOpen(), v -> {
            activeChannelFilter = HISTORY_FILTER;
            showLibrary();
        }), tabSize());
        return row;
    }

    private ViewGroup.MarginLayoutParams tabSize() {
        ViewGroup.MarginLayoutParams size = new ViewGroup.MarginLayoutParams(dp(128), dp(100));
        size.setMargins(0, 0, dp(12), 0);
        return size;
    }

    /** One coloured tab: a large picture with the name under it; the open tab has a thick white frame. */
    private LinearLayout tabTile(String emoji, String title, int color, boolean selected, View.OnClickListener listener) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(6), dp(4), dp(6), dp(4));
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(16));
        if (selected) background.setStroke(dp(5), Color.WHITE);
        tile.setBackground(background);
        tile.setAlpha(selected ? 1f : 0.85f);
        TextView picture = text(emoji, 34, Color.WHITE);
        picture.setGravity(Gravity.CENTER);
        picture.setPadding(0, 0, 0, 0);
        tile.addView(picture);
        TextView name = text(title, 14, Color.WHITE);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setPadding(0, 0, 0, 0);
        tile.addView(name, new LinearLayout.LayoutParams(-1, -2));
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setContentDescription(title);
        tile.setOnClickListener(listener);
        tile.setOnFocusChangeListener((v, focused) -> {
            v.setForeground(focused ? focusRing(16) : null);
            v.animate().scaleX(focused ? 1.08f : 1f).scaleY(focused ? 1.08f : 1f).setDuration(100).start();
        });
        return tile;
    }

    // ---- Parent area: coloured tabs and sorting videos into them ----

    private void chooseProfileForTabs() {
        List<VideoStore.Profile> profiles = store.profiles();
        if (profiles.isEmpty()) {
            Toast.makeText(this, L.t("Nejdřív vytvořte profil dítěte.", "Create a child profile first."), Toast.LENGTH_LONG).show();
            return;
        }
        if (profiles.size() == 1) { showTabs(profiles.get(0).id); return; }
        chooseProfile(L.t("Záložky kterého dítěte?", "Whose tabs?"), profile -> false, this::showTabs);
    }

    private void showTabs(String profile) {
        adminSearch = false;
        currentGallery = null;
        VideoStore.Profile meta = store.profile(profile);
        if (meta == null) { showParentArea(); return; }
        LinearLayout content = page();
        content.addView(header(L.t("Záložky – ", "Tabs – ") + meta.emoji + " " + meta.name, L.t("Zpět", "Back"),
                v -> { parentTab = TAB_VIDEOS; showParentArea(); }));
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.addView(sectionTitle(L.t("ZÁLOŽKY  •  klepnutím upravíte", "TABS  •  tap to edit")));
        FlowRow tabs = new FlowRow(this, dp(12));
        List<VideoStore.Category> categories = store.categories(profile);
        for (VideoStore.Category category : categories)
            tabs.addView(tabTile(category.emoji, category.title, category.color, false, v -> editTab(profile, category)), tabSize());
        LinearLayout add = tabTile("➕", L.t("Nová", "New"), NAVY, false, v -> editTab(profile, null));
        tabs.addView(add, tabSize());
        column.addView(tabs, new LinearLayout.LayoutParams(-1, -2));
        column.addView(space(10));

        List<VideoStore.Video> videos = store.videos(profile);
        column.addView(sectionTitle(videos.isEmpty() ? L.t("VIDEA  •  zatím žádná", "VIDEOS  •  none yet")
                : L.t("VIDEA  •  klepnutím přesunete do záložky", "VIDEOS  •  tap to move to a tab")));
        for (VideoStore.Video video : videos) {
            VideoStore.Category in = null;
            for (VideoStore.Category category : categories) if (category.id.equals(video.categoryId)) in = category;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(14), dp(10));
            row.setFocusable(true);
            row.setClickable(true);
            row.setBackground(rowBackground());
            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(rounded(Color.BLACK, 8));
            thumb.setClipToOutline(true);
            ThumbnailLoader.load(thumb, video.id);
            LinearLayout.LayoutParams thumbSize = new LinearLayout.LayoutParams(dp(112), dp(63));
            thumbSize.setMargins(0, 0, dp(14), 0);
            row.addView(thumb, thumbSize);
            TextView name = text(video.title, 16, Color.WHITE);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            TextView badge = text(in == null ? L.t("bez záložky", "no tab") : in.emoji + " " + in.title, 14, Color.WHITE);
            badge.setGravity(Gravity.CENTER);
            badge.setMaxLines(1);
            badge.setPadding(dp(12), dp(4), dp(12), dp(4));
            badge.setBackground(rounded(in == null ? Color.rgb(70, 74, 86) : in.color, 12));
            LinearLayout.LayoutParams badgeSize = new LinearLayout.LayoutParams(-2, -2);
            badgeSize.setMargins(dp(12), 0, 0, 0);
            row.addView(badge, badgeSize);
            row.setOnClickListener(v -> moveToTab(profile, video));
            addRow(column, row);
        }
        int width = Math.min(dp(900), getResources().getDisplayMetrics().widthPixels - dp(40));
        LinearLayout.LayoutParams columnSize = new LinearLayout.LayoutParams(width, -2);
        columnSize.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(column, columnSize);
        render(scroll(content));
        (categories.isEmpty() ? add : tabs.getChildAt(0)).requestFocus();
    }

    /** Picks a tab for one video (or for several, from the queue), then runs {@code done}. */
    private void chooseTab(String profile, String title, java.util.function.Consumer<String> chosen) {
        List<VideoStore.Category> categories = store.categories(profile);
        String[] labels = new String[categories.size() + 1];
        labels[0] = "⬜   " + L.t("Bez záložky", "No tab");
        for (int i = 0; i < categories.size(); i++) labels[i + 1] = categories.get(i).emoji + "   " + categories.get(i).title;
        android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView view = (TextView) super.getView(position, convertView, parent);
                view.setTextSize(19);
                view.setTextColor(Color.WHITE);
                view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                GradientDrawable background = rounded(position == 0 ? Color.rgb(70, 74, 86) : categories.get(position - 1).color, 12);
                view.setBackground(new android.graphics.drawable.InsetDrawable(background, dp(4)));
                view.setPadding(dp(20), dp(14), dp(20), dp(14));
                return view;
            }
        };
        new AlertDialog.Builder(this).setTitle(title)
                .setAdapter(adapter, (dialog, which) -> chosen.accept(which == 0 ? "" : categories.get(which - 1).id))
                .setNegativeButton(L.t("Zrušit", "Cancel"), null).show();
    }

    private void moveToTab(String profile, VideoStore.Video video) {
        if (store.categories(profile).isEmpty()) {
            Toast.makeText(this, L.t("Nejdřív vytvořte záložku (➕ Nová).", "Create a tab first (➕ New)."), Toast.LENGTH_LONG).show();
            return;
        }
        chooseTab(profile, L.t("Do které záložky?", "Which tab?"), categoryId -> {
            store.moveVideo(profile, video.id, categoryId);
            showTabs(profile);
        });
    }

    /** New tab or changes to one: name, picture and colour, chosen by tapping. */
    private void editTab(String profile, VideoStore.Category existing) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(6), dp(20), dp(6));
        EditText name = input(L.t("Název (např. Auta)", "Name (e.g. Cars)"));
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(30)});
        if (existing != null) name.setText(existing.title);
        box.addView(name, wide());
        String[] emoji = {existing == null ? VideoStore.TAB_EMOJI[1] : existing.emoji};
        int[] color = {existing == null ? VideoStore.TAB_COLORS[store.categories(profile).size() % VideoStore.TAB_COLORS.length] : existing.color};
        TextView preview = text("", 40, Color.WHITE);
        preview.setGravity(Gravity.CENTER);
        List<TextView> pictures = new ArrayList<>();
        List<View> swatches = new ArrayList<>();
        Runnable redraw = () -> {
            preview.setText(emoji[0]);
            preview.setBackground(rounded(color[0], 16));
            for (TextView picture : pictures) {
                boolean on = picture.getText().toString().equals(emoji[0]);
                GradientDrawable shape = rounded(on ? color[0] : Color.rgb(235, 235, 240), 10);
                picture.setBackground(shape);
            }
            for (int i = 0; i < swatches.size(); i++) {
                GradientDrawable dot = new GradientDrawable();
                dot.setShape(GradientDrawable.OVAL);
                dot.setColor(VideoStore.TAB_COLORS[i]);
                if (VideoStore.TAB_COLORS[i] == color[0]) dot.setStroke(dp(4), Color.rgb(20, 33, 61));
                swatches.get(i).setBackground(dot);
            }
        };
        LinearLayout.LayoutParams previewSize = new LinearLayout.LayoutParams(dp(96), dp(80));
        previewSize.gravity = Gravity.CENTER_HORIZONTAL;
        previewSize.setMargins(0, dp(6), 0, dp(6));
        box.addView(preview, previewSize);
        box.addView(text(L.t("Barva", "Colour"), 14, Color.DKGRAY));
        FlowRow colors = new FlowRow(this, dp(8));
        for (int value : VideoStore.TAB_COLORS) {
            View swatch = new View(this);
            swatch.setFocusable(true);
            swatch.setClickable(true);
            swatch.setOnClickListener(v -> { color[0] = value; redraw.run(); });
            swatch.setOnFocusChangeListener((v, focused) -> v.animate().scaleX(focused ? 1.2f : 1f).scaleY(focused ? 1.2f : 1f).setDuration(100).start());
            ViewGroup.MarginLayoutParams size = new ViewGroup.MarginLayoutParams(dp(40), dp(40));
            size.setMargins(0, 0, dp(10), 0);
            colors.addView(swatch, size);
            swatches.add(swatch);
        }
        box.addView(colors, new LinearLayout.LayoutParams(-1, -2));
        box.addView(text(L.t("Obrázek", "Picture"), 14, Color.DKGRAY));
        FlowRow grid = new FlowRow(this, dp(6));
        for (String value : VideoStore.TAB_EMOJI) {
            TextView picture = text(value, 26, Color.BLACK);
            picture.setGravity(Gravity.CENTER);
            picture.setPadding(0, 0, 0, 0);
            picture.setFocusable(true);
            picture.setClickable(true);
            picture.setOnClickListener(v -> { emoji[0] = value; redraw.run(); });
            picture.setOnFocusChangeListener((v, focused) -> v.animate().scaleX(focused ? 1.2f : 1f).scaleY(focused ? 1.2f : 1f).setDuration(100).start());
            ViewGroup.MarginLayoutParams size = new ViewGroup.MarginLayoutParams(dp(48), dp(48));
            size.setMargins(0, 0, dp(6), 0);
            grid.addView(picture, size);
            pictures.add(picture);
        }
        box.addView(grid, new LinearLayout.LayoutParams(-1, -2));
        redraw.run();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(existing == null ? L.t("Nová záložka", "New tab") : L.t("Upravit záložku", "Edit tab"))
                .setView(scroll)
                .setPositiveButton(L.t("Uložit", "Save"), (dialog, which) -> {
                    String title = name.getText().toString().trim();
                    if (title.isEmpty()) title = L.t("Záložka", "Tab");
                    if (existing == null) store.addCategory(profile, title, emoji[0], color[0]);
                    else store.editCategory(profile, existing.id, title, emoji[0], color[0]);
                    showTabs(profile);
                })
                .setNegativeButton(L.t("Zrušit", "Cancel"), null);
        if (existing != null) builder.setNeutralButton(L.t("Smazat", "Delete"), (dialog, which) ->
                new AlertDialog.Builder(this).setTitle(L.t("Smazat záložku „", "Delete tab “") + existing.title + L.t("“?", "”?"))
                        .setMessage(L.t("Videa zůstanou povolená, jen budou bez záložky.", "The videos stay allowed, just without a tab."))
                        .setPositiveButton(L.t("Smazat", "Delete"), (d, w) -> { store.removeCategory(profile, existing.id); showTabs(profile); })
                        .setNegativeButton(L.t("Zrušit", "Cancel"), null).show());
        builder.show();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void play(VideoStore.Video video) {
        play(video, false);
    }

    private void play(VideoStore.Video video, boolean fromBeginning) {
        if (!video.id.matches("[A-Za-z0-9_-]{11}")) return;
        if (!adminSearch && !isVideoAllowed(activeProfile, video)) {
            Toast.makeText(this, L.t("Toto video už není povolené.", "This video is no longer allowed."), Toast.LENGTH_SHORT).show();
            return;
        }
        if (activeProfile != null && remaining(activeProfile) <= 0) { showLimitReached(activeProfile); return; }
        // The parent's search preview has no profile: nothing is saved to any child's history.
        WatchHistory.Entry saved = activeProfile == null || fromBeginning ? null : history.find(activeProfile, video.id);
        playbackSession = new PlaybackSession(++playbackGeneration, activeProfile, video,
                saved == null ? 0 : saved.resumeAt());
        View current = root.getChildAt(0);
        if (current != playerShell) retainedLibrary = current;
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
                // The player page never leaves: youtube.com (search, recommendations) never opens inside
                // the app. A tap on the YouTube logo or "Watch on YouTube" asks for the parent PIN and then
                // opens the video outside, in the YouTube app or the browser.
                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                    if (!request.isForMainFrame() && allowedPlayerFrame(request.getUrl())) return false;
                    android.net.Uri outside = youTubeLink(request.getUrl());
                    if (outside != null) v.post(() -> openOnYouTube(outside));
                    return true;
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
                    + "<link rel='preconnect' href='https://www.youtube-nocookie.com'><link rel='preconnect' href='https://i.ytimg.com'>"
                    + "<style>html,body,#player,iframe{width:100%;height:100%;margin:0;border:0;background:#000;overflow:hidden}"
                    + "#wait{position:fixed;inset:0;display:none;align-items:center;justify-content:center;background:#000;"
                    + "color:#fff;font:28px sans-serif;pointer-events:none}</style>"
                    + "</head><body><div id='player'></div><div id='wait'>" + L.t("Načítám video…", "Loading video…") + "</div><script>" + playerScript()
                    + "</script><script src='https://www.youtube.com/iframe_api'></script></body></html>";
            retainedPlayer.loadDataWithBaseURL(PLAYER_ORIGIN, html, "text/html", "UTF-8", null);
        }
        webView = retainedPlayer;
        if (webView.getParent() instanceof ViewGroup) ((ViewGroup) webView.getParent()).removeView(webView);
        webView.onResume(); syncPlayer();
        // A layer over the video for the "time is almost up" notice.
        FrameLayout shell = new FrameLayout(this);
        shell.setBackgroundColor(Color.BLACK); shell.addView(webView, new FrameLayout.LayoutParams(-1, -1));
        // Keep the TV awake while a video is shown (screensaver would stop it after ~5 min).
        shell.setKeepScreenOn(true);
        playerShell = shell;
        render(shell); playbackHandler.postDelayed(progressPoll, 1000);
    }

    private static final String PLAYER_ORIGIN = "https://cz.petr.bezpecnevideo.app/";

    /** A youtube.com or youtu.be address to open outside the app, or null for anything else. */
    static android.net.Uri youTubeLink(android.net.Uri url) {
        if (url == null || !"https".equals(url.getScheme())) return null;
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(java.util.Locale.ROOT);
        String path = url.getPath() == null ? "" : url.getPath();
        boolean nocookie = host.equals("www.youtube-nocookie.com") || host.equals("youtube-nocookie.com");
        if (nocookie || host.equals("www.youtube.com") || host.equals("youtube.com") || host.equals("m.youtube.com")) {
            // The embed's own address becomes the normal video page.
            if (path.startsWith("/embed/") && path.length() > 7)
                return android.net.Uri.parse("https://www.youtube.com/watch?v=" + android.net.Uri.encode(path.substring(7)));
            return nocookie ? null : url;
        }
        return host.equals("youtu.be") ? url : null;
    }

    /** When the PIN for an outside YouTube link was last asked, so one tap asks only once. */
    private long outsideLinkAsked;

    /** YouTube logo / "Watch on YouTube" in the player: pause, ask for the parent PIN, open outside the app. */
    private void openOnYouTube(android.net.Uri link) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - outsideLinkAsked < 2000 || webView == null || !store.hasPin()) return;
        outsideLinkAsked = now;
        webView.evaluateJavascript("try{player.pauseVideo()}catch(e){}", null);
        pinPad(L.t("Otevřít v YouTube?", "Open in YouTube?"),
                L.t("Video se otevře mimo Bezpečné video. Zadejte rodičovský PIN.", "The video opens outside Safe Video. Enter the parent PIN."),
                true, value -> {
                    if (!store.checkPin(value)) return L.t("Nesprávný PIN, zkuste to znovu.", "Wrong PIN, try again.");
                    try {
                        startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, link)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (android.content.ActivityNotFoundException none) {
                        Toast.makeText(this, L.t("Na zařízení není aplikace YouTube ani prohlížeč.", "No YouTube app or browser on this device."), Toast.LENGTH_LONG).show();
                    }
                    return null;
                });
    }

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

    /** Calls from player.js; they may arrive on any thread and for an old session. */
    private final class PlayerBridge {
        @JavascriptInterface public void ended(long session, int ignored) {
            runOnUiThread(() -> {
                PlaybackSession captured = playbackSession;
                if (captured != null && captured.generation == session && root.getChildAt(0) == playerShell) {
                    // First save the finished video (and check today's limit), then go on.
                    captureProgress(false, () -> playNextVideo(captured));
                }
            });
        }

        @JavascriptInterface public void error(long session, int code) {
            runOnUiThread(() -> {
                PlaybackSession captured = playbackSession;
                if (captured == null || captured.generation != session || root.getChildAt(0) != playerShell) return;
                String message = code == 101 || code == 150
                        ? L.t("Autor tohoto videa nepovolil přehrávání mimo YouTube.", "The author of this video does not allow playback outside YouTube.")
                        : code == 100 ? L.t("Video už na YouTube není dostupné.", "This video is no longer available on YouTube.") : L.t("Video se nepodařilo přehrát.", "The video could not be played.");
                closePlayer();
                // It will never play: a parent can remove it right here. Other errors may be temporary.
                if ((code == 100 || code == 101 || code == 150) && captured.profile != null) offerRemoval(captured.profile, captured.video, message);
                else Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
            });
        }
    }

    private void offerRemoval(String profile, VideoStore.Video video, String message) {
        new AlertDialog.Builder(this).setTitle(video.title.split("  •  ", 2)[0]).setMessage(message)
                .setPositiveButton(L.t("Zavřít", "Close"), null)
                .setNegativeButton(L.t("Smazat video (PIN)", "Delete video (PIN)"), (dialog, which) -> requestPin(() -> {
                    store.removeVideo(profile, video.id);
                    Toast.makeText(this, L.t("✓ Video je smazané", "✓ The video was deleted"), Toast.LENGTH_LONG).show();
                    refreshAfterChange();
                })).show();
    }

    /**
     * After a video ends, the next allowed video of the same gallery starts at once. The player never
     * stays on YouTube's end screen (suggestions of other videos): after the last one it closes back
     * to the list of allowed videos.
     */
    private void playNextVideo(PlaybackSession captured) {
        // Closed meanwhile, or today's time is up and the limit screen is shown.
        if (captured.generation != playbackGeneration || playerShell == null || root.getChildAt(0) != playerShell) return;
        if (!inForeground || captured.profile == null || !captured.profile.equals(activeProfile)
                || !(retainedLibrary instanceof VideoGallery)) { closePlayer(); return; }
        VideoGallery gallery = (VideoGallery) retainedLibrary;
        VideoStore.Video next = gallery.nextAfter(captured.video.id);
        while (next != null && !isVideoAllowed(captured.profile, next)) next = gallery.nextAfter(next.id);
        if (next == null) { closePlayer(); return; }
        play(next, false);
        gallery.focusVideo(next.id);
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
            double position = snapshot.getDouble("position");
            history.save(captured.profile, captured.video, position,
                    snapshot.getDouble("duration"), snapshot.optBoolean("ended"));
            if (captured.lastPosition >= 0) screenTime.addWatched(captured.profile, position - captured.lastPosition);
            captured.lastPosition = position;
            if (pause && captured.profile.equals(activeProfile)) refreshHistory();
            long left = remaining(captured.profile);
            if (!pause && left <= 0 && root.getChildAt(0) == playerShell) {
                // Today's time is up: stop the video and say goodbye for today.
                closePlayer();
                showLimitReached(captured.profile);
            }
        } catch (Exception ignored) { }
    }

    private void closePlayer() {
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
                if (libraryDirty && activeProfile != null && store.validProfile(activeProfile) && library instanceof VideoGallery) {
                    // The library changed while the video played: show the current one.
                    libraryDirty = false;
                    if (!isFilterValid()) activeChannelFilter = null;
                    showLibrary();
                    return;
                }
                render(library);
                refreshHistory();
                return;
            }
        } else if (webView != null) { webView.stopLoading(); webView.destroy(); webView = null; }
        if (activeProfile != null) showLibrary(); else if (adminSearch) showParentArea(); else showProfilePicker();
    }

    /**
     * The library changed elsewhere (PC page or a paired tablet on the TV; the TV on a paired tablet):
     * redraw what is on screen at once, but never interrupt a video or the parent's work.
     */
    private void refreshAfterChange() {
        if (store == null || isFinishing() || isDestroyed()) return;
        if (activeProfile != null && !store.validProfile(activeProfile)) {
            if (webView != null) closePlayer();
            showProfilePicker();
            return;
        }
        if (webView != null) { libraryDirty = true; return; }
        if (adminSearch) return;
        if (onProfilePicker) showProfilePicker();
        else if (activeProfile != null && currentGallery != null && root.getChildAt(0) == currentGallery) {
            if (!isFilterValid()) activeChannelFilter = null;
            showLibrary();
        }
    }

    /** The open tab (category) still exists after a change from elsewhere. */
    private boolean isFilterValid() {
        String filter = activeChannelFilter;
        if (HISTORY_FILTER.equals(filter)) return store.repeatMode(activeProfile) == VideoStore.REPEAT_HIDE;
        if (filter == null || !filter.startsWith("category:")) return true;
        for (VideoStore.Category category : store.categories(activeProfile))
            if (filter.equals("category:" + category.id)) return true;
        return false;
    }

    private void syncPlayer() {
        if (retainedPlayer != null) retainedPlayer.evaluateJavascript("if(window.selectVideo)selectVideo("
                + (requestedVideo == null ? "null" : "'" + requestedVideo + "'") + ","
                + (playbackSession == null ? 0 : playbackSession.start) + "," + playbackGeneration + ");", null);
    }

    @Override protected void onPause() {
        inForeground = false;
        playbackHandler.removeCallbacks(progressPoll);
        playbackHandler.removeCallbacks(syncTick);
        if (webView == retainedPlayer) captureProgress(true);
        requestedVideo = null;
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        inForeground = true;
        if (webView != null) webView.onResume();
        LanService.start(this); // server běží, jen když je aplikace na TV zapnutá
        playbackHandler.removeCallbacks(syncTick);
        if (!television && LibrarySync.paired(this)) playbackHandler.post(syncTick);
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
        stopService(new android.content.Intent(this, LanService.class));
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

    /** Parent area tabs: videos and profiles, rules, linking devices, help. */
    private static final int TAB_VIDEOS = 0, TAB_RULES = 1, TAB_LINK = 2, TAB_HELP = 3;
    private int parentTab = TAB_VIDEOS;

    private void openParentArea() {
        parentTab = TAB_VIDEOS;
        showParentArea();
    }

    /** The parent area, split into tabs so nothing has to be searched for in one long page. */
    private void showParentArea() {
        showParentArea(false);
    }

    private void showParentArea(boolean focusTab) {
        adminSearch = false;
        currentGallery = null;
        LinearLayout content = page();
        content.addView(header(L.t("Správce", "Parent area"), L.t("Hotovo", "Done"), v -> showProfilePicker()));

        String[] names = {L.t("🎬  Videa", "🎬  Videos"), L.t("⏱  Pravidla", "⏱  Rules"),
                L.t("🔗  Propojení", "🔗  Linking"), L.t("❓  Návod", "❓  Help")};
        LinearLayout tabs = new LinearLayout(this);
        Button selectedTab = null;
        for (int i = 0; i < names.length; i++) {
            int index = i;
            Button tab = button(names[i], NAVY);
            tab.setTextSize(18);
            boolean selected = i == parentTab;
            tab.setBackground(tabBackground(selected));
            tab.setTextColor(selected ? DARK : Color.WHITE);
            tab.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
            tab.setOnClickListener(v -> { if (parentTab != index) { parentTab = index; showParentArea(true); } });
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(54), 1);
            size.setMargins(i == 0 ? 0 : dp(6), 0, i == names.length - 1 ? 0 : dp(6), 0);
            tabs.addView(tab, size);
            if (selected) selectedTab = tab;
        }
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.addView(tabs, new LinearLayout.LayoutParams(-1, -2));
        column.addView(space(18));

        View first;
        switch (parentTab) {
            case TAB_RULES: first = addRulesTab(column); break;
            case TAB_LINK: first = addLinkTab(column); break;
            case TAB_HELP: first = addHelpTab(column); break;
            default: first = addVideosTab(column);
        }
        // A readable column in the middle of a wide TV or tablet screen.
        int width = Math.min(dp(820), getResources().getDisplayMetrics().widthPixels - dp(40));
        LinearLayout.LayoutParams columnSize = new LinearLayout.LayoutParams(width, -2);
        columnSize.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(space(8));
        content.addView(column, columnSize);
        render(scroll(content));
        if (focusTab && selectedTab != null) selectedTab.requestFocus();
        else if (first != null) first.requestFocus();
    }

    private android.graphics.drawable.Drawable tabBackground(boolean selected) {
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        android.graphics.drawable.GradientDrawable focused = new android.graphics.drawable.GradientDrawable();
        focused.setColor(ORANGE); focused.setStroke(dp(4), Color.WHITE); focused.setCornerRadius(dp(12));
        android.graphics.drawable.GradientDrawable normal = new android.graphics.drawable.GradientDrawable();
        normal.setColor(selected ? ORANGE : SURFACE); normal.setCornerRadius(dp(12));
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{}, normal);
        return states;
    }

    /** One tidy row: icon and title, a short explanation below, the whole row is one button. */
    private LinearLayout settingRow(String title, String subtitle, View.OnClickListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(22), dp(14), dp(22), dp(14));
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(rowBackground());
        TextView name = title(title, 19);
        row.addView(name);
        if (subtitle != null && !subtitle.isEmpty()) row.addView(text(subtitle, 14, Color.LTGRAY));
        row.setOnClickListener(listener);
        row.setOnFocusChangeListener((v, focused) -> v.animate().scaleX(focused ? 1.02f : 1f).scaleY(focused ? 1.02f : 1f).setDuration(100).start());
        return row;
    }

    private android.graphics.drawable.Drawable rowBackground() {
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        android.graphics.drawable.GradientDrawable focused = new android.graphics.drawable.GradientDrawable();
        focused.setColor(Color.rgb(60, 52, 30)); focused.setStroke(dp(3), ORANGE); focused.setCornerRadius(dp(14));
        android.graphics.drawable.GradientDrawable pressed = new android.graphics.drawable.GradientDrawable();
        pressed.setColor(Color.rgb(48, 54, 66)); pressed.setCornerRadius(dp(14));
        android.graphics.drawable.GradientDrawable normal = new android.graphics.drawable.GradientDrawable();
        normal.setColor(SURFACE); normal.setCornerRadius(dp(14));
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{}, normal);
        return states;
    }

    private void addRow(LinearLayout column, View row) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.setMargins(0, 0, 0, dp(12));
        column.addView(row, size);
    }

    private TextView sectionTitle(String value) {
        TextView label = text(value, 15, ORANGE);
        label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        label.setPadding(dp(4), dp(10), 0, dp(6));
        return label;
    }

    private View addVideosTab(LinearLayout column) {
        int queued = store.queue().size();
        LinearLayout queue = null;
        if (queued > 0) {
            queue = settingRow(L.t("📥   Fronta: ", "📥   Queue: ") + queued + L.t(" čeká na rozdělení", " waiting to be sorted"),
                    L.t("Videa poslaná přes Sdílet. Vyberte je a přiřaďte dítěti.", "Videos sent with Share. Select them and give them to a child."), v -> showQueue(null));
            addRow(column, queue);
        }
        LinearLayout add = settingRow(L.t("➕   Přidat nové video", "➕   Add a new video"),
                L.t("Vložte odkaz z YouTube. Když je odkaz ve schránce, vyplní se sám.",
                        "Paste a YouTube link. A link on the clipboard is filled in for you."), v -> askVideoLink());
        addRow(column, add);
        addRow(column, settingRow(L.t("🎨   Barevné záložky", "🎨   Coloured tabs"),
                L.t("Roztřiďte videa do barevných záložek s obrázkem – dítě je pozná i bez čtení.",
                        "Sort videos into coloured tabs with a picture – children find them without reading."), v -> chooseProfileForTabs()));
        addRow(column, settingRow(L.t("👤   Nový profil", "👤   New profile"),
                L.t("Každé dítě může mít vlastní profil s vlastními videi a limitem.",
                        "Each child can have a profile with its own videos and limit."), v -> askNewProfile()));
        TextView tip = text(television
                ? L.t("Tip: videa na TV nejpohodlněji přidáte z počítače nebo telefonu – záložka Propojení.",
                      "Tip: the easiest way to add videos to the TV is from a computer or phone – see Linking.")
                : L.t("Tip: v aplikaci YouTube dejte u videa Sdílet → Bezpečné video. Video čeká ve frontě, dokud ho nepřiřadíte dítěti.",
                      "Tip: in the YouTube app choose Share → Safe Video on a video. It waits in the queue until you give it to a child."), 15, Color.LTGRAY);
        tip.setPadding(dp(4), dp(6), dp(4), 0);
        column.addView(tip, wide());
        return queue != null ? queue : add;
    }

    /** Parent area → Queue: shared videos, select some or all, give them to a child or delete them. */
    private void showQueue(java.util.Set<String> keepSelected) {
        adminSearch = false;
        currentGallery = null;
        List<VideoStore.Video> queue = store.queue();
        if (queue.isEmpty()) { parentTab = TAB_VIDEOS; showParentArea(); return; }
        java.util.Set<String> selected = new java.util.LinkedHashSet<>();
        for (VideoStore.Video video : queue)
            if (keepSelected == null || keepSelected.contains(video.id)) selected.add(video.id);
        LinearLayout content = page();
        content.addView(header(L.t("Fronta videí", "Video queue"), L.t("Zpět", "Back"), v -> { parentTab = TAB_VIDEOS; showParentArea(); }));
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER);
        Button give = button("", NAVY);
        give.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        Button all = button("", NAVY);
        Button delete = button(L.t("🗑  Smazat", "🗑  Delete"), Color.rgb(70, 74, 86));
        List<TextView> marks = new ArrayList<>();
        Runnable redraw = () -> {
            give.setText(L.t("✓  Přiřadit vybrané (", "✓  Give selected (") + selected.size() + ")");
            give.setEnabled(!selected.isEmpty()); give.setAlpha(selected.isEmpty() ? 0.5f : 1f);
            delete.setEnabled(!selected.isEmpty()); delete.setAlpha(selected.isEmpty() ? 0.5f : 1f);
            all.setText(selected.size() == queue.size() ? L.t("☐  Zrušit výběr", "☐  Select none") : L.t("☑  Vybrat vše", "☑  Select all"));
            for (int i = 0; i < marks.size(); i++) marks.get(i).setText(selected.contains(queue.get(i).id) ? "☑" : "☐");
        };
        all.setOnClickListener(v -> {
            if (selected.size() == queue.size()) selected.clear();
            else for (VideoStore.Video video : queue) selected.add(video.id);
            redraw.run();
        });
        give.setOnClickListener(v -> {
            if (selected.isEmpty()) return;
            if (store.profiles().isEmpty()) {
                Toast.makeText(this, L.t("Nejdřív vytvořte profil dítěte.", "Create a child profile first."), Toast.LENGTH_LONG).show();
                askNewProfile();
                return;
            }
            chooseProfile(L.t("Komu dát ", "Give ") + selected.size() + L.t(" videí?", " videos to?"), profile -> false, profile -> {
                java.util.function.Consumer<String> giveTo = categoryId -> {
                    int added = 0;
                    for (VideoStore.Video video : queue)
                        if (selected.contains(video.id) && store.addVideo(profile, video.id, video.title)) {
                            added++;
                            if (!categoryId.isEmpty()) store.moveVideo(profile, video.id, categoryId);
                        }
                    store.removeQueued(new ArrayList<>(selected));
                    VideoStore.Profile meta = store.profile(profile);
                    Toast.makeText(this, "✓ " + added + L.t(" videí přidáno: ", " videos added: ") + (meta == null ? "" : meta.name), Toast.LENGTH_LONG).show();
                    showQueue(java.util.Collections.emptySet());
                };
                if (store.categories(profile).isEmpty()) giveTo.accept("");
                else chooseTab(profile, L.t("Do které záložky?", "Which tab?"), giveTo);
            });
        });
        delete.setOnClickListener(v -> {
            if (selected.isEmpty()) return;
            new AlertDialog.Builder(this).setTitle(L.t("Smazat ", "Delete ") + selected.size() + L.t(" videí z fronty?", " videos from the queue?"))
                    .setMessage(L.t("Dětem se nezobrazí. Kdykoli je můžete poslat znovu přes Sdílet.", "Children won't see them. You can share them again any time."))
                    .setPositiveButton(L.t("Smazat", "Delete"), (d, w) -> {
                        store.removeQueued(new ArrayList<>(selected));
                        showQueue(java.util.Collections.emptySet());
                    })
                    .setNegativeButton(L.t("Zrušit", "Cancel"), null).show();
        });
        LinearLayout.LayoutParams giveSize = new LinearLayout.LayoutParams(0, dp(56), 1.4f);
        LinearLayout.LayoutParams allSize = new LinearLayout.LayoutParams(0, dp(56), 1f);
        LinearLayout.LayoutParams deleteSize = new LinearLayout.LayoutParams(0, dp(56), 0.8f);
        allSize.setMargins(dp(10), 0, dp(10), 0);
        actions.addView(give, giveSize);
        actions.addView(all, allSize);
        actions.addView(delete, deleteSize);
        column.addView(actions, new LinearLayout.LayoutParams(-1, -2));
        column.addView(space(14));

        for (VideoStore.Video video : queue) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(10), dp(18), dp(10));
            row.setFocusable(true);
            row.setClickable(true);
            row.setBackground(rowBackground());
            TextView mark = text("☑", 30, ORANGE);
            marks.add(mark);
            row.addView(mark, new LinearLayout.LayoutParams(dp(48), -2));
            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(rounded(Color.BLACK, 8));
            thumb.setClipToOutline(true);
            ThumbnailLoader.load(thumb, video.id);
            LinearLayout.LayoutParams thumbSize = new LinearLayout.LayoutParams(dp(128), dp(72));
            thumbSize.setMargins(0, 0, dp(16), 0);
            row.addView(thumb, thumbSize);
            TextView name = text(video.title.isEmpty() ? L.t("Video ", "Video ") + video.id : video.title, 17, Color.WHITE);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            row.setOnClickListener(v -> {
                if (!selected.remove(video.id)) selected.add(video.id);
                redraw.run();
            });
            addRow(column, row);
        }
        redraw.run();
        int width = Math.min(dp(900), getResources().getDisplayMetrics().widthPixels - dp(40));
        LinearLayout.LayoutParams columnSize = new LinearLayout.LayoutParams(width, -2);
        columnSize.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(column, columnSize);
        render(scroll(content));
        give.requestFocus();
    }

    private View addRulesTab(LinearLayout column) {
        LinearLayout limits = settingRow(L.t("⏱   Časové limity", "⏱   Time limits"),
                L.t("Kolik minut denně smí každý profil koukat.", "How many minutes a day each profile may watch."), v -> chooseLimits());
        addRow(column, limits);
        addRow(column, settingRow(L.t("🔁   Opakování videí", "🔁   Repeating videos"),
                L.t("Dokoukaná videa: přesunout do Historie, dát na konec, nebo nechat v seznamu.",
                        "Finished videos: move to History, put last, or keep in the list."), v -> chooseRepeat()));
        addRow(column, settingRow(L.t("🔒   Změnit PIN", "🔒   Change PIN"),
                L.t("PIN chrání Správce, přidávání videí a odemknutí limitu.", "The PIN protects the parent area, adding videos and extra time."), v -> changePin()));
        return limits;
    }

    private View addLinkTab(LinearLayout column) {
        View first = null;
        if (!television) {
            column.addView(sectionTitle(L.t("TV V DOMÁCNOSTI", "TV AT HOME")));
            first = addHouseholdSync(column);
        }
        column.addView(sectionTitle(television ? L.t("POČÍTAČ A TELEFON", "COMPUTER AND PHONE") : L.t("TELEFON", "PHONE")));
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(10), dp(18), dp(14));
        android.graphics.drawable.GradientDrawable cardBackground = new android.graphics.drawable.GradientDrawable();
        cardBackground.setColor(SURFACE); cardBackground.setCornerRadius(dp(14));
        card.setBackground(cardBackground);
        View newCode = addPairing(card);
        if (first == null) first = newCode;
        PhoneVideoServer server = LanService.server();
        if (server != null && server.isOpen()) {
            TextView pc = text(L.t("Stránka pro počítač (stejná Wi-Fi): ", "Page for a computer (same Wi-Fi): ") + server.origin() + "/", 15, Color.LTGRAY);
            pc.setGravity(Gravity.CENTER);
            card.addView(pc, wide());
        }
        addRow(column, card);
        column.addView(sectionTitle(L.t("TOTO ZAŘÍZENÍ", "THIS DEVICE")));
        addDeviceMode(column);
        addRow(column, settingRow("🌐   " + L.t("Jazyk: ", "Language: ") + languageLabel(),
                L.t("Čeština nebo angličtina. Stránka pro počítač se řídí jazykem prohlížeče.",
                    "Czech or English. The computer page follows the browser's language."),
                v -> new AlertDialog.Builder(this).setTitle(L.t("Jazyk aplikace", "App language"))
                        .setItems(new String[]{"🇨🇿   Čeština", "🇬🇧   English", L.t("📱   Podle jazyka zařízení", "📱   Device language")}, (dialog, which) -> {
                            String[] values = {L.CZECH, L.ENGLISH, L.AUTOMATIC};
                            if (values[which].equals(L.choice(this)) && L.picked(this)) return;
                            chooseLanguage(values[which], false);
                        }).setNegativeButton(L.t("Zrušit", "Cancel"), null).show()));
        TextView info = text(L.t("Verze ", "Version ") + installedVersion(), 14, Color.GRAY);
        info.setGravity(Gravity.CENTER);
        column.addView(info, wide());
        return first;
    }

    private View addHelpTab(LinearLayout column) {
        LinearLayout guide = settingRow(L.t("🖼   Obrázkový průvodce", "🖼   Picture guide"),
                L.t("Pět obrázků, jak aplikace funguje – stejné jako po instalaci.", "Five pictures of how the app works – the same as after installing."),
                v -> { guideFromHome = false; showGuide(0, false); });
        addRow(column, guide);
        column.addView(sectionTitle(L.t("JAK PŘIDAT VIDEO", "HOW TO ADD A VIDEO")));
        helpCard(column, L.t("📱  Z aplikace YouTube (tablet, telefon)", "📱  From the YouTube app (tablet, phone)"),
                L.t("U videa klepněte na Sdílet → Bezpečné video. Video se uloží do fronty a aplikace vás vrátí do YouTube, takže můžete hned poslat další. "
                        + "Pak Správce → Videa → Fronta: vyberte videa a přiřaďte je dítěti.",
                    "On a video tap Share → Safe Video. It goes to the queue and you are back in YouTube to send the next one. "
                        + "Then Parent area → Videos → Queue: select the videos and give them to a child."));
        helpCard(column, L.t("🌐  Z prohlížeče", "🌐  From a web browser"),
                L.t("Najděte video na youtube.com v Chromu a dejte Sdílet → Bezpečné video. YouTube aplikaci k tomu nepotřebujete.",
                    "Find the video on youtube.com in Chrome and choose Share → Safe Video. The YouTube app is not needed."));
        helpCard(column, L.t("🔗  Vložením odkazu", "🔗  By pasting a link"),
                L.t("Zkopírujte odkaz na video, pak Správce → Videa → Přidat nové video. Odkaz se vyplní sám.",
                    "Copy the video link, then Parent area → Videos → Add a new video. The link is filled in for you."));
        helpCard(column, L.t("💻  Z počítače nebo telefonu", "💻  From a computer or phone"),
                L.t("Na stejné Wi-Fi otevřete stránku ze záložky Propojení (nebo naskenujte QR kód) a zadejte kód. Videa přibudou hned.",
                    "On the same Wi-Fi open the page from the Linking tab (or scan the QR code) and enter the code. Videos appear at once."));
        helpCard(column, L.t("📺  Tablet a TV spolu", "📺  Tablet and TV together"),
                L.t("Na tabletu: Propojení → Propojit s TV a zadat kód z TV. Co přidáte na tabletu, objeví se na TV, a naopak.",
                    "On the tablet: Linking → Link with TV and enter the TV's code. What you add on the tablet appears on the TV, and back."));
        column.addView(sectionTitle(L.t("ABY SE VIDEA NEOPAKOVALA", "SO VIDEOS DON'T REPEAT")));
        helpCard(column, L.t("🔁  Opakování videí", "🔁  Repeating videos"),
                L.t("Správce → Pravidla → Opakování videí, pak vyberte dítě a jeden ze tří režimů:\n"
                        + "🔁 Ukazovat vše – všechna videa jako dosud.\n"
                        + "⬇️ Zhlédnutá na konec – co dítě dnes nebo včera dokoukalo, je až na konci, ztlumené a s ✓.\n"
                        + "🕘 Přesunout do Historie (výchozí) – dokoukaná videa zmizí ze seznamu a jsou v záložce Historie. Tlačítko Obnovit je vrátí zpátky.\n"
                        + "Za zhlédnuté se počítá video dokoukané do konce.",
                    "Parent area → Rules → Repeating videos, then pick a child and one of three modes:\n"
                        + "🔁 Show everything – all videos as before.\n"
                        + "⬇️ Watched ones last – what the child finished today or yesterday goes to the end, faded, with ✓.\n"
                        + "🕘 Move to History (default) – finished videos leave the list and are in the History tab. Restore puts them back.\n"
                        + "A video counts as watched when it was played to the end."));
        return guide;
    }

    /** The app icon with the name in the language chosen in the app (the launcher follows the device). */
    private int localIcon() {
        return L.czech() ? cz.petr.bezpecnevideo.R.drawable.app_icon_cs : cz.petr.bezpecnevideo.R.drawable.app_icon_en;
    }

    private void helpCard(LinearLayout column, String title, String body) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(12), dp(20), dp(14));
        card.setFocusable(true); // D-pad on the TV can scroll through the help
        card.setBackground(rowBackground());
        card.addView(title(title, 18));
        TextView text = text(body, 15, Color.LTGRAY);
        text.setLineSpacing(0, 1.15f);
        card.addView(text);
        addRow(column, card);
    }

    /** Vložení odkazu přímo v aplikaci (tablet, telefon, TV s klávesnicí); schránka se předvyplní. */
    private void askVideoLink() {
        EditText link = input(L.t("Odkaz na video z YouTube", "YouTube video link"));
        link.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        try {
            android.content.ClipboardManager clipboard = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard != null && clipboard.hasPrimaryClip() && clipboard.getPrimaryClip().getItemCount() > 0) {
                CharSequence copied = clipboard.getPrimaryClip().getItemAt(0).getText();
                if (copied != null && VideoStore.findVideoId(copied.toString()) != null) link.setText(copied);
            }
        } catch (Exception ignored) { } // schránka je jen pohodlí navíc
        String tip = television
                ? L.t("Na YouTube zvolte u videa Sdílet → Kopírovat odkaz a vložte ho sem. Pohodlněji to jde z počítače nebo telefonu.",
                      "On YouTube choose Share → Copy link for a video and paste it here. It is easier from a computer or phone.")
                : L.t("Na YouTube zvolte u videa Sdílet → Kopírovat odkaz a vložte ho sem.\nJeště rychlejší: v aplikaci YouTube Sdílet → Bezpečné video.",
                      "On YouTube choose Share → Copy link for a video and paste it here.\nEven quicker: in the YouTube app choose Share → Safe Video.");
        new AlertDialog.Builder(this).setTitle(L.t("Přidat nové video", "Add a new video")).setMessage(tip).setView(link)
                .setPositiveButton(L.t("Další", "Next"), (dialog, which) -> {
                    String id = VideoStore.findVideoId(link.getText().toString().trim());
                    if (id == null) Toast.makeText(this, L.t("Tohle není odkaz na video z YouTube.", "This is not a link to a YouTube video."), Toast.LENGTH_LONG).show();
                    else addVideoTo(id, null);
                })
                .setNeutralButton(L.t("Z počítače / telefonu", "From a computer / phone"), (dialog, which) -> explainAdding())
                .setNegativeButton(L.t("Zrušit", "Cancel"), null).show();
    }

    /** Videa se přidávají odkazem ze stránky v počítači nebo telefonu na stejné Wi-Fi. */
    private void explainAdding() {
        PhoneVideoServer server = LanService.server();
        String address = server != null && server.isOpen() ? server.origin() + "/" : L.t("(adresa se ukáže, až bude TV připojená k Wi-Fi)", "(the address appears once this device is on the home network)");
        new AlertDialog.Builder(this).setTitle(L.t("Přidat nové video", "Add a new video"))
                .setMessage(L.t("1. V počítači nebo telefonu na stejné Wi-Fi otevřete adresu\n      ", "1. On a computer or phone on the same Wi-Fi, open\n      ") + address
                        + L.t("\n   nebo naskenujte QR kód ve Správci.\n", "\n   or scan the QR code in the Parent area.\n")
                        + L.t("2. Zadejte kód pro telefon a PC (je ve Správci dole).\n", "2. Enter the code for phone and PC (at the bottom of the Parent area).\n")
                        + L.t("3. Na YouTube u videa zvolte Sdílet → Kopírovat odkaz a vložte ho na stránku.\n", "3. On YouTube, choose Share → Copy link for a video and paste it on the page.\n")
                        + L.t("4. Vyberte profil. Video se hned objeví na TV.", "4. Choose a profile. The video appears here right away."))
                .setPositiveButton(L.t("Rozumím", "Got it"), null).show();
    }

    /** Parent area: whether this device works as the TV (hub, PC page, D-pad) or as a tablet. */
    private void addDeviceMode(LinearLayout content) {
        String mode = LanService.deviceMode(this);
        String detected = LanService.detectedTelevision(this) ? L.t("TV", "TV") : L.t("tablet", "tablet");
        String label = "tv".equals(mode) ? L.t("TV", "TV") : "tablet".equals(mode) ? L.t("Tablet", "Tablet")
                : L.t("Automaticky (", "Automatic (") + detected + ")";
        addRow(content, settingRow(L.t("🖥   Zařízení: ", "🖥   Device: ") + label,
                L.t("TV je centrum domácnosti a nabízí stránku pro PC; tablet se s TV propojí.",
                    "The TV is the household hub with the PC page; a tablet links with the TV."), v -> chooseDeviceMode()));
    }

    private void chooseDeviceMode() {
        String[] modes = {"", "tv", "tablet"};
        String current = LanService.deviceMode(this);
        int checked = 0;
        for (int i = 0; i < modes.length; i++) if (modes[i].equals(current)) checked = i;
        new AlertDialog.Builder(this).setTitle(L.t("Toto zařízení je", "This device is"))
                .setSingleChoiceItems(new String[]{L.t("Automaticky", "Automatic"),
                        L.t("TV – centrum domácnosti, stránka pro PC", "TV – household hub, PC page"),
                        L.t("Tablet nebo telefon – propojí se s TV", "Tablet or phone – links with the TV")}, checked, (dialog, which) -> {
                    dialog.dismiss();
                    if (modes[which].equals(current)) return;
                    LanService.setDeviceMode(this, modes[which]);
                    // A TV is the hub and never syncs with another TV.
                    if (LanService.isTelevision(this) && LibrarySync.paired(this)) LibrarySync.unpair(this);
                    // Restart the home-network service and the screen in the new role.
                    stopService(new android.content.Intent(this, LanService.class));
                    LanService.start(this);
                    recreate();
                })
                .setNegativeButton(L.t("Zrušit", "Cancel"), null).show();
    }

    /** Tablet or phone: pairing with the TV, which then shares its profiles and videos with this device. */
    private View addHouseholdSync(LinearLayout content) {
        boolean paired = LibrarySync.paired(this);
        String status;
        if (!paired) status = L.t("Tablet a TV pak mají společné profily a videa (jen v domácí síti).",
                "The tablet and TV then share profiles and videos (home network only).");
        else switch (LibrarySync.state()) {
            case CODE_REJECTED: status = L.t("TV nepřijala kód. Propojte znovu s novým kódem z TV.", "The TV did not accept the code. Link again with the TV's new code."); break;
            case TV_UNREACHABLE: status = L.t("TV teď není dostupná. Sladí se, až bude tablet doma na stejné Wi-Fi.", "The TV is not reachable now. It syncs once this device is on the same home Wi-Fi."); break;
            default:
                long last = store.lastSync();
                status = last == 0 ? L.t("Slaďuji s TV…", "Syncing with the TV…") : L.t("Sladěno s TV v ", "Synced with the TV at ")
                        + android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date(last));
        }
        LinearLayout row = settingRow(paired ? L.t("📺   Propojeno s TV", "📺   Linked with TV") : L.t("📺   Propojit s TV", "📺   Link with TV"),
                status, v -> { if (LibrarySync.paired(this)) householdOptions(); else findTvForSync(); });
        addRow(content, row);
        return row;
    }

    private void householdOptions() {
        new AlertDialog.Builder(this).setTitle(L.t("Propojení s TV", "Link with TV"))
                .setItems(new String[]{L.t("Sladit teď", "Sync now"), L.t("Propojit znovu (nový kód nebo jiná TV)", "Link again (new code or another TV)"),
                        L.t("Zrušit propojení", "Unlink")}, (dialog, which) -> {
                    if (which == 0) { LibrarySync.request(this); Toast.makeText(this, L.t("Slaďuji s TV…", "Syncing with the TV…"), Toast.LENGTH_SHORT).show(); }
                    else if (which == 1) findTvForSync();
                    else new AlertDialog.Builder(this).setTitle(L.t("Zrušit propojení s TV?", "Unlink from the TV?"))
                            .setMessage(L.t("Profily a videa zůstanou v tomto zařízení, jen se přestanou slaďovat s TV.",
                                    "Profiles and videos stay on this device; they just stop syncing with the TV."))
                            .setPositiveButton(L.t("Zrušit propojení", "Unlink"), (d, w) -> {
                                LibrarySync.unpair(this);
                                playbackHandler.removeCallbacks(syncTick);
                                showParentArea();
                            })
                            .setNegativeButton(L.t("Ponechat", "Keep"), null).show();
                }).setNegativeButton(L.t("Zavřít", "Close"), null).show();
    }

    private void findTvForSync() {
        Toast.makeText(this, L.t("Hledám TV v domácí síti…", "Looking for the TV in the home network…"), Toast.LENGTH_SHORT).show();
        PhoneVideoServer own = LanService.server();
        new TvFinder(this).excluding(own == null ? null : own.origin()).find(found -> {
            if (isFinishing()) return;
            if (found.isEmpty()) { askTvAddress(); return; }
            if (found.size() == 1) { askSyncCode(found.get(0).origin, found.get(0).name); return; }
            String[] names = new String[found.size()];
            for (int i = 0; i < names.length; i++) names[i] = found.get(i).name;
            new AlertDialog.Builder(this).setTitle(L.t("Se kterou TV propojit?", "Which TV?"))
                    .setItems(names, (dialog, which) -> askSyncCode(found.get(which).origin, found.get(which).name))
                    .setNegativeButton(L.t("Zrušit", "Cancel"), null).show();
        });
    }

    private void askTvAddress() {
        EditText address = input(L.t("Adresa TV, např. 192.168.1.20:", "TV address, e.g. 192.168.1.20:") + BuildConfig.LAN_PORT);
        new AlertDialog.Builder(this).setTitle(L.t("TV jsem nenašel", "TV not found"))
                .setMessage(L.t("Zkontrolujte, že je tablet na stejné Wi-Fi jako TV a že Bezpečné video na TV běží. Adresu najdete na TV ve Správci dole.",
                        "Check that this device is on the same Wi-Fi as the TV and that Bezpečné video is open on the TV. The address is at the bottom of the TV's Parent area."))
                .setView(address)
                .setPositiveButton(L.t("Pokračovat", "Continue"), (dialog, which) -> {
                    String origin = LanHttp.normaliseOrigin(address.getText().toString());
                    if (origin == null) Toast.makeText(this, L.t("Adresa není platná.", "The address is not valid."), Toast.LENGTH_LONG).show();
                    else askSyncCode(origin, "TV");
                })
                .setNegativeButton(L.t("Zrušit", "Cancel"), null).show();
    }

    private void askSyncCode(String origin, String name) {
        EditText code = input(L.t("Kód z TV (Správce, dole)", "Code from the TV (Parent area, bottom)"));
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        new AlertDialog.Builder(this).setTitle(L.t("Propojit s „", "Link with \"") + name + L.t("“", "\""))
                .setMessage(L.t("Zadejte kód z TV: Správce, dole „Kód pro telefon a PC“.", "Enter the code shown on the TV: Parent area, \"Code for phone and PC\"."))
                .setView(code)
                .setPositiveButton(L.t("Propojit", "Link"), (dialog, which) -> {
                    String typed = code.getText().toString().replace(" ", "");
                    channelExecutor.execute(() -> {
                        String message;
                        boolean ok = false;
                        try {
                            ok = LibrarySync.test(origin, typed);
                            message = ok ? L.t("✓ Propojeno s TV. Profily a videa se teď slaďují.", "✓ Linked with the TV. Profiles and videos now sync.")
                                    : L.t("Kód nesouhlasí. Zkuste to znovu.", "Wrong code. Please try again.");
                        } catch (Exception error) {
                            message = L.t("TV neodpovídá. Je zapnutá a na stejné Wi-Fi?", "The TV does not answer. Is it on and on the same Wi-Fi?");
                        }
                        boolean paired = ok;
                        String shown = message;
                        runOnUiThread(() -> {
                            if (isFinishing()) return;
                            if (paired) {
                                LibrarySync.pair(this, origin, typed);
                                playbackHandler.removeCallbacks(syncTick);
                                playbackHandler.postDelayed(syncTick, SYNC_INTERVAL_MS);
                            }
                            Toast.makeText(this, shown, Toast.LENGTH_LONG).show();
                            if (!onProfilePicker && activeProfile == null) showParentArea();
                        });
                    });
                })
                .setNegativeButton(L.t("Zrušit", "Cancel"), null).show();
    }

    /** TV only: pairing code and QR for phones and the PC page, behind the parent PIN. */
    private View addPairing(LinearLayout content) {
        String code = store.pairingCode();
        LinearLayout pairing = new LinearLayout(this);
        pairing.setGravity(Gravity.CENTER);
        TextView codeText = title(L.t("Kód pro telefon a PC:  ", "Code for phone and PC:  ") + code.substring(0, 3) + " " + code.substring(3), 20);
        Button newCode = button(L.t("Nový kód", "New code"), NAVY);
        newCode.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle(L.t("Vytvořit nový kód?", "Create a new code?"))
                .setMessage(L.t("Telefony, zkratky v iPhonu a prohlížeče s dosavadním kódem přestanou fungovat, dokud nezadáte nový kód.", "Phones, iPhone shortcuts and browsers with the current code stop working until you enter the new code."))
                .setPositiveButton(L.t("Nový kód", "New code"), (dialog, which) -> {
                    store.newPairingCode();
                    PhoneVideoServer running = LanService.server();
                    if (running != null) running.rotateToken();
                    showParentArea();
                }).setNegativeButton(L.t("Zrušit", "Cancel"), null).show());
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
                qr.setContentDescription(L.t("QR kód pro spárování iPhonu s televizí", "QR code to pair a phone"));
                qrRow.addView(qr, new LinearLayout.LayoutParams(dp(200), dp(200)));
                TextView qrHelp = text(L.t("Telefon (iPhone i Android): naskenuj QR kód.\nSpáruje se s TV a ukáže,\njak posílat videa ze Sdílet.", "Phone (iPhone or Android): scan the QR code.\nIt pairs with this device and shows\nhow to send videos."), 16, Color.LTGRAY);
                qrHelp.setPadding(dp(24), 0, 0, 0);
                qrRow.addView(qrHelp, new LinearLayout.LayoutParams(-2, -2));
                content.addView(qrRow, wide());
            } catch (Exception ignored) { } // the code above is enough to pair by hand
        }
        return newCode;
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
        View picture = hourglassPicture();
        TextView heading = title(L.t("Pro dnešek je to všechno", "That's all for today"), 30);
        heading.setGravity(Gravity.CENTER);
        TextView message = text((meta == null ? "" : meta.name + ", ") + L.t("dnešní čas na videa vypršel. Zítra zase!", "today's video time is up. See you tomorrow!"), 20, Color.LTGRAY);
        message.setGravity(Gravity.CENTER);
        Button back = bigButton(L.t("Zpět na profily", "Back to profiles"), NAVY);
        back.setOnClickListener(v -> showProfilePicker());
        Button more = button(L.t("Rodič: přidat čas", "Parent: add time"), Color.rgb(70, 74, 86));
        more.setOnClickListener(v -> requestPin(() -> allowMoreTime(profile)));
        LinearLayout.LayoutParams pictureSize = new LinearLayout.LayoutParams(dp(200), dp(220));
        pictureSize.gravity = Gravity.CENTER_HORIZONTAL;
        pictureSize.setMargins(0, 0, 0, dp(20));
        screen.addView(picture, pictureSize);
        screen.addView(heading, wide());
        screen.addView(message, wide());
        LinearLayout.LayoutParams backSize = new LinearLayout.LayoutParams(dp(360), dp(78));
        backSize.setMargins(0, dp(24), 0, dp(10));
        screen.addView(back, backSize);
        screen.addView(more, new LinearLayout.LayoutParams(dp(360), dp(56)));
        render(screen);
        back.requestFocus();
    }

    /** An hourglass whose sand has all run down: today's time is used up. */
    private View hourglassPicture() {
        View view = new View(this) {
            private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            private final android.graphics.Path glass = new android.graphics.Path(), sand = new android.graphics.Path(),
                    stream = new android.graphics.Path();

            @Override protected void onDraw(android.graphics.Canvas canvas) {
                float w = getWidth(), h = getHeight(), cx = w / 2, u = h / 200f; // u: one unit of a 200-high drawing
                float top = 14 * u, bottom = h - 14 * u, cap = 12 * u, half = 50 * u, neck = 6 * u, cy = h / 2;
                float glassTop = top + cap, glassBottom = bottom - cap;
                // glass outline: two bulbs joined at a narrow neck
                glass.reset();
                glass.moveTo(cx - half, glassTop);
                glass.cubicTo(cx - half, cy - 40 * u, cx - neck, cy - 18 * u, cx - neck, cy);
                glass.cubicTo(cx - neck, cy + 18 * u, cx - half, cy + 40 * u, cx - half, glassBottom);
                glass.lineTo(cx + half, glassBottom);
                glass.cubicTo(cx + half, cy + 40 * u, cx + neck, cy + 18 * u, cx + neck, cy);
                glass.cubicTo(cx + neck, cy - 18 * u, cx + half, cy - 40 * u, cx + half, glassTop);
                glass.close();
                paint.setStyle(android.graphics.Paint.Style.FILL);
                paint.setColor(Color.argb(45, 255, 255, 255));
                canvas.drawPath(glass, paint);
                // all the sand lies at the bottom: a mound inside the lower bulb
                canvas.save();
                canvas.clipPath(glass);
                sand.reset();
                sand.moveTo(cx - half - 4 * u, glassBottom + 2 * u);
                sand.lineTo(cx - half - 4 * u, glassBottom - 30 * u);
                sand.quadTo(cx - 20 * u, glassBottom - 34 * u, cx, glassBottom - 56 * u);
                sand.quadTo(cx + 20 * u, glassBottom - 34 * u, cx + half + 4 * u, glassBottom - 30 * u);
                sand.lineTo(cx + half + 4 * u, glassBottom + 2 * u);
                sand.close();
                paint.setColor(Color.WHITE); // opaque: the glass colour above is see-through
                paint.setShader(new android.graphics.LinearGradient(0, glassBottom - 56 * u, 0, glassBottom,
                        Color.rgb(255, 214, 120), Color.rgb(232, 160, 50), android.graphics.Shader.TileMode.CLAMP));
                canvas.drawPath(sand, paint);
                paint.setShader(null);
                // the very last grains
                paint.setColor(Color.rgb(255, 214, 120));
                canvas.drawCircle(cx, cy + 14 * u, 1.6f * u, paint);
                canvas.drawCircle(cx, cy + 24 * u, 1.6f * u, paint);
                canvas.restore();
                // glass rim and a shine
                paint.setStyle(android.graphics.Paint.Style.STROKE);
                paint.setStrokeWidth(3 * u);
                paint.setColor(Color.argb(200, 255, 255, 255));
                canvas.drawPath(glass, paint);
                stream.reset();
                stream.moveTo(cx - half + 12 * u, glassTop + 10 * u);
                stream.quadTo(cx - half + 12 * u, cy - 30 * u, cx - 16 * u, cy - 12 * u);
                paint.setColor(Color.argb(120, 255, 255, 255));
                canvas.drawPath(stream, paint);
                // wooden posts and caps
                paint.setStyle(android.graphics.Paint.Style.FILL);
                paint.setColor(Color.rgb(120, 72, 36));
                float postX = half + 10 * u;
                canvas.drawRoundRect(cx - postX - 4 * u, top, cx - postX + 4 * u, bottom, 3 * u, 3 * u, paint);
                canvas.drawRoundRect(cx + postX - 4 * u, top, cx + postX + 4 * u, bottom, 3 * u, 3 * u, paint);
                paint.setColor(Color.rgb(160, 100, 50));
                float capHalf = postX + 12 * u;
                canvas.drawRoundRect(cx - capHalf, top, cx + capHalf, top + cap, 6 * u, 6 * u, paint);
                canvas.drawRoundRect(cx - capHalf, bottom - cap, cx + capHalf, bottom, 6 * u, 6 * u, paint);
            }
        };
        view.setContentDescription(L.t("Obrázek: přesýpací hodiny, písek už je celý dole", "Picture: an hourglass with all the sand at the bottom"));
        return view;
    }

    private static String repeatLabel(int mode) {
        switch (mode) {
            case VideoStore.REPEAT_LAST: return L.t("zhlédnutá na konec", "watched ones last");
            case VideoStore.REPEAT_HIDE: return L.t("zhlédnutá do Historie", "watched ones to History");
            default: return L.t("ukazovat vše", "show everything");
        }
    }

    /** Parent area → Rules → Repeating videos: one of three modes for each profile. */
    private void chooseRepeat() {
        List<VideoStore.Profile> profiles = store.profiles();
        if (profiles.isEmpty()) { Toast.makeText(this, L.t("Nejdřív vytvořte profil dítěte.", "Create a child profile first."), Toast.LENGTH_LONG).show(); return; }
        String[] labels = new String[profiles.size()];
        for (int i = 0; i < labels.length; i++)
            labels[i] = profiles.get(i).emoji + "   " + profiles.get(i).name + "  –  " + repeatLabel(store.repeatMode(profiles.get(i).id));
        new AlertDialog.Builder(this).setTitle(L.t("Opakování videí", "Repeating videos"))
                .setItems(labels, (dialog, which) -> chooseRepeat(profiles.get(which)))
                .setNegativeButton(L.t("Zavřít", "Close"), null).show();
    }

    private void chooseRepeat(VideoStore.Profile profile) {
        String[] options = {
                L.t("🔁  Ukazovat vše\nVšechna videa jako dosud.", "🔁  Show everything\nAll videos as before."),
                L.t("⬇️  Zhlédnutá na konec\nDnes a včera dokoukaná videa jsou až na konci, ztlumená a s ✓.",
                        "⬇️  Watched ones last\nVideos finished today or yesterday go to the end, faded, with ✓."),
                L.t("🕘  Přesunout do Historie\nDokoukaná videa zmizí ze seznamu. Jsou v záložce Historie, kde je jde obnovit.",
                        "🕘  Move to History\nFinished videos leave the list. They are in the History tab, where they can be restored.")};
        new AlertDialog.Builder(this).setTitle(profile.emoji + "  " + profile.name)
                .setSingleChoiceItems(options, store.repeatMode(profile.id), (dialog, which) -> {
                    store.setRepeatMode(profile.id, which);
                    dialog.dismiss();
                    Toast.makeText(this, profile.name + ": " + repeatLabel(which), Toast.LENGTH_SHORT).show();
                    chooseRepeat();
                })
                .setNegativeButton(L.t("Zrušit", "Cancel"), null).show();
    }

    private void allowMoreTime(String profile) {
        int[] minutes = {15, 30, 60};
        new AlertDialog.Builder(this).setTitle(L.t("Přidat čas jen pro dnešek", "Add time for today only"))
                .setItems(new String[]{L.t("+ 15 minut", "+ 15 minutes"), L.t("+ 30 minut", "+ 30 minutes"), L.t("+ 1 hodina", "+ 1 hour")}, (dialog, which) -> {
                    screenTime.allowMore(profile, minutes[which]);
                    activeProfile = profile;
                    activeChannelFilter = null;
                    showLibrary();
                }).setNegativeButton(L.t("Zrušit", "Cancel"), null).show();
    }

    private static String limitLabel(int minutes) {
        if (minutes <= 0) return L.t("bez limitu", "no limit");
        return minutes % 60 == 0 ? (minutes / 60) + L.t(" h denně", " h a day") : minutes + L.t(" min denně", " min a day");
    }

    /** Správce: daily limit for each profile. */
    private void chooseLimits() {
        List<VideoStore.Profile> profiles = store.profiles();
        String[] labels = new String[profiles.size()];
        for (int i = 0; i < labels.length; i++)
            labels[i] = profiles.get(i).emoji + "   " + profiles.get(i).name + "  –  " + limitLabel(store.dailyLimit(profiles.get(i).id));
        new AlertDialog.Builder(this).setTitle(L.t("Časové limity", "Time limits"))
                .setItems(labels, (dialog, which) -> chooseLimit(profiles.get(which)))
                .setNegativeButton(L.t("Hotovo", "Done"), null).show();
    }

    private void chooseLimit(VideoStore.Profile profile) {
        int[] options = {0, 30, 45, 60, 90, 120};
        String[] labels = new String[options.length];
        int current = store.dailyLimit(profile.id), checked = -1;
        for (int i = 0; i < options.length; i++) {
            labels[i] = options[i] == 0 ? L.t("Bez limitu", "No limit") : limitLabel(options[i]);
            if (options[i] == current) checked = i;
        }
        new AlertDialog.Builder(this).setTitle(L.t("Denní limit – ", "Daily limit – ") + profile.name)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    store.setDailyLimit(profile.id, options[which]);
                    dialog.dismiss();
                    chooseLimits();
                }).setNegativeButton(L.t("Zrušit", "Cancel"), null).show();
    }

    /** New parent PIN, typed twice. The parent area is already unlocked by the current PIN. */
    private void changePin() {
        pinPad(L.t("Nový rodičovský PIN", "New parent PIN"), L.t("4 až 8 číslic.", "4 to 8 digits."), true, value -> {
            pinPad(L.t("Potvrďte nový PIN", "Confirm the new PIN"), L.t("Zadejte stejný PIN ještě jednou.", "Enter the same PIN once more."), true, again -> {
                if (!value.equals(again)) {
                    Toast.makeText(this, L.t("PINy se neshodují, PIN zůstal beze změny.", "The PINs do not match, the PIN was not changed."), Toast.LENGTH_LONG).show();
                    return null;
                }
                store.setPin(value);
                Toast.makeText(this, L.t("PIN byl změněn.", "The PIN has been changed."), Toast.LENGTH_LONG).show();
                return null;
            });
            return null;
        });
    }

    private Button bigButton(String label, int color) {
        Button button = button(label, color);
        button.setTextSize(24);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return button;
    }

    private void askNewProfile() {
        EditText name = input(L.t("Jméno (např. Anička)", "Name (e.g. Anna)"));
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(30)});
        new AlertDialog.Builder(this).setTitle(L.t("Nový profil", "New profile")).setView(name)
                .setPositiveButton(L.t("Další", "Next"), (dialog, which) -> {
                    String value = name.getText().toString().trim();
                    if (value.isEmpty()) { Toast.makeText(this, L.t("Zadejte jméno profilu", "Enter a profile name"), Toast.LENGTH_LONG).show(); return; }
                    for (VideoStore.Profile existing : store.profiles())
                        if (existing.name.equalsIgnoreCase(value)) {
                            Toast.makeText(this, L.t("Profil „", "Profile “") + existing.name + L.t("“ už existuje", "” already exists"), Toast.LENGTH_LONG).show();
                            return;
                        }
                    askProfileEmoji(value);
                }).setNegativeButton(L.t("Zrušit", "Cancel"), null).show();
    }

    private void askProfileEmoji(String name) {
        String[] labels = new String[VideoStore.PROFILE_EMOJI.length];
        for (int i = 0; i < labels.length; i++) labels[i] = VideoStore.PROFILE_EMOJI[i] + "   " + name;
        new AlertDialog.Builder(this).setTitle(L.t("Vyberte obrázek profilu", "Choose a profile picture"))
                .setItems(labels, (dialog, which) -> {
                    String id = store.addProfile(name, VideoStore.PROFILE_EMOJI[which]);
                    if (id == null) { Toast.makeText(this, L.t("Profil se nepodařilo vytvořit", "The profile could not be created"), Toast.LENGTH_LONG).show(); return; }
                    Toast.makeText(this, L.t("Profil „", "Profile “") + name + L.t("“ je vytvořený. Teď mu přidejte videa.", "” is ready. Now add videos to it."), Toast.LENGTH_LONG).show();
                    showParentArea();
                }).setNegativeButton(L.t("Zrušit", "Cancel"), null).show();
    }

    /** Lets the parent pick one profile; profiles that already have the item are marked. */
    private void chooseProfile(String title, java.util.function.Predicate<String> already,
                               java.util.function.Consumer<String> chosen) {
        List<VideoStore.Profile> profiles = store.profiles();
        String[] labels = new String[profiles.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = profiles.get(i).emoji + "   " + profiles.get(i).name
                + (already.test(profiles.get(i).id) ? L.t("   ✓ už má", "   ✓ already added") : "");
        new AlertDialog.Builder(this).setTitle(title)
                .setItems(labels, (dialog, which) -> chosen.accept(profiles.get(which).id))
                .setNegativeButton(L.t("Zrušit", "Cancel"), null)
                .show();
    }

    private String installedVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception ignored) { return "?"; }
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
        if (!store.hasPin()) { askFirstPin(); return; }
        pinPad(L.t("Rodičovský PIN", "Parent PIN"), null, true, value -> {
            if (!store.checkPin(value)) return L.t("Nesprávný PIN, zkuste to znovu.", "Wrong PIN, try again.");
            success.run();
            return null;
        });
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
