package cz.petr.bezpecnevideo;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.Executors;

/** Updates from GitHub releases; used on the TV and in the phone sharing screen. */
public final class AppUpdater {
    private static final String REPOSITORY = "https://api.github.com/repos/petan86/bezpecne-video-tv/releases";
    /** The stable app follows normal releases; the DEV app only GitHub pre-releases tagged "-dev". */
    private static final boolean DEV = "dev".equals(BuildConfig.UPDATE_CHANNEL);
    private final Activity activity;
    private long downloadId = -1;
    private BroadcastReceiver receiver;
    private volatile boolean installerOpened;
    private static final String PREFS = "app_updater";
    private static final long CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000;
    private static final long SNOOZE_MS = 24L * 60 * 60 * 1000;
    private boolean quietCheckRunning;
    /** Per process: reset whenever the app is started again. */
    private static boolean checkedSinceLaunch;

    public AppUpdater(Activity activity) {
        this.activity = activity;
    }

    public void checkAndInstall() {
        Toast.makeText(activity, "Kontroluji aktualizace…", Toast.LENGTH_SHORT).show();
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                Release release = loadLatestRelease();
                activity.runOnUiThread(() -> showResult(release));
            } catch (Exception exception) {
                activity.runOnUiThread(() -> Toast.makeText(activity,
                        "Aktualizaci se nepodařilo ověřit. Zkontrolujte internet.", Toast.LENGTH_LONG).show());
            }
        });
    }

    /**
     * Background check used on the start screen: at most once per CHECK_INTERVAL_MS, silent when
     * offline or up to date, and offers the update only when a newer release exists. "Teď ne"
     * postpones the same version for SNOOZE_MS. The dialog is shown only if {@code stillAllowed}
     * still holds when the answer arrives (e.g. the user has not started a video meanwhile).
     */
    void checkQuietly(java.util.function.BooleanSupplier stillAllowed) {
        android.content.SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        // The first start screen after the app is launched always checks; afterwards at most every 6 h.
        if (quietCheckRunning || (checkedSinceLaunch && now - prefs.getLong("lastCheck", 0) < CHECK_INTERVAL_MS)) return;
        quietCheckRunning = true;
        Executors.newSingleThreadExecutor().execute(() -> {
            Release release = null;
            try { release = loadLatestRelease(); } catch (Exception ignored) { }
            Release found = release;
            activity.runOnUiThread(() -> {
                quietCheckRunning = false;
                if (found == null) return; // offline: try again next time the start screen appears
                checkedSinceLaunch = true;
                prefs.edit().putLong("lastCheck", System.currentTimeMillis()).apply();
                String latest = found.tag.replaceFirst("^v", "");
                if (compareVersions(latest, currentVersion()) <= 0) return;
                if (latest.equals(prefs.getString("snoozedVersion", ""))
                        && System.currentTimeMillis() < prefs.getLong("snoozedUntil", 0)) return;
                if (activity.isFinishing() || activity.isDestroyed() || !stillAllowed.getAsBoolean()) {
                    prefs.edit().putLong("lastCheck", 0).apply(); // offer it on the next start screen
                    return;
                }
                new AlertDialog.Builder(activity)
                        .setTitle("Je dostupná nová verze " + latest)
                        .setMessage("Používáte verzi " + currentVersion() + ". Chcete aktualizaci stáhnout a nainstalovat?")
                        .setPositiveButton("Aktualizovat", (dialog, which) -> prepareDownload(found))
                        .setNegativeButton("Teď ne", (dialog, which) -> prefs.edit()
                                .putString("snoozedVersion", latest)
                                .putLong("snoozedUntil", System.currentTimeMillis() + SNOOZE_MS).apply())
                        .show();
            });
        });
    }

    private Release loadLatestRelease() throws Exception {
        String body = download(DEV ? REPOSITORY + "?per_page=30" : REPOSITORY + "/latest");
        if (!DEV) return release(new JSONObject(body));
        JSONArray releases = new JSONArray(body);
        for (int i = 0; i < releases.length(); i++) {
            JSONObject candidate = releases.getJSONObject(i);
            if (candidate.optBoolean("prerelease") && !candidate.optBoolean("draft")
                    && candidate.getString("tag_name").contains("-dev")) return release(candidate);
        }
        throw new IllegalStateException("Žádná vývojová verze");
    }

    private static String download(String address) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(10000);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        connection.setRequestProperty("User-Agent", "BezpecneVideo-TV");
        if (connection.getResponseCode() != 200) throw new IllegalStateException("GitHub " + connection.getResponseCode());
        StringBuilder json = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), "UTF-8"))) {
            String line;
            while ((line = reader.readLine()) != null) json.append(line);
        } finally { connection.disconnect(); }
        return json.toString();
    }

    /** The APK of this channel: DEV takes the "-dev" APK, stable any other APK. */
    private static Release release(JSONObject root) throws Exception {
        String tag = root.getString("tag_name");
        JSONArray assets = root.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            String name = asset.getString("name");
            if (name.endsWith(".apk") && name.contains("-dev") == DEV)
                return new Release(tag, asset.getString("browser_download_url"), name);
        }
        throw new IllegalStateException("Release neobsahuje APK");
    }

    private void showResult(Release release) {
        String current = currentVersion();
        String latest = release.tag.replaceFirst("^v", "");
        if (compareVersions(latest, current) <= 0) {
            new AlertDialog.Builder(activity)
                    .setTitle("Aplikace je aktuální")
                    .setMessage("Používáte nejnovější verzi " + current + ".")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        new AlertDialog.Builder(activity)
                .setTitle("Je dostupná verze " + latest)
                .setMessage("Chcete ji stáhnout a nainstalovat?")
                .setPositiveButton("Aktualizovat", (dialog, which) -> prepareDownload(release))
                .setNegativeButton("Teď ne", null)
                .show();
    }

    private void prepareDownload(Release release) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.getPackageManager().canRequestPackageInstalls()) {
            // Re-offer the update as soon as the user comes back from the settings screen.
            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("lastCheck", 0).apply();
            new AlertDialog.Builder(activity)
                    .setTitle("Povolit aktualizace")
                    .setMessage("Teď se otevře nastavení. Povolte instalaci aplikací pro Bezpečné video a potom se vraťte zpět – aktualizace se nabídne znovu.")
                    .setPositiveButton("Otevřít nastavení", (dialog, which) -> {
                        Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.getPackageName()));
                        activity.startActivity(settings);
                    })
                    .setNegativeButton("Zrušit", null)
                    .show();
            return;
        }
        startDownload(release);
    }

    // The legacy overload is used only before Android 13; newer versions explicitly set EXPORTED.
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void startDownload(Release release) {
        DownloadManager manager = (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
        DownloadManager.Request request = new DownloadManager.Request(Uri.parse(release.url));
        request.setTitle("Bezpečné video " + release.tag);
        request.setDescription("Stahuji aktualizaci…");
        request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        request.setMimeType("application/vnd.android.package-archive");
        request.setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS, release.fileName);
        installerOpened = false;
        downloadId = manager.enqueue(request);
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                long completed = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (completed != downloadId) return;
                openInstaller(manager);
            }
        };
        IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) activity.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        else activity.registerReceiver(receiver, filter);
        watchDownload(manager);
        Toast.makeText(activity, "Aktualizace se stahuje…", Toast.LENGTH_LONG).show();
    }

    private void watchDownload(DownloadManager manager) {
        Executors.newSingleThreadExecutor().execute(() -> {
            for (int attempt = 0; attempt < 180 && !installerOpened; attempt++) {
                try { Thread.sleep(1000); } catch (InterruptedException ignored) { return; }
                DownloadManager.Query query = new DownloadManager.Query().setFilterById(downloadId);
                try (Cursor cursor = manager.query(query)) {
                    if (!cursor.moveToFirst()) continue;
                    int status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    if (status == DownloadManager.STATUS_SUCCESSFUL) {
                        activity.runOnUiThread(() -> openInstaller(manager));
                        return;
                    }
                    if (status == DownloadManager.STATUS_FAILED) {
                        activity.runOnUiThread(() -> Toast.makeText(activity,
                                "Stažení aktualizace se nezdařilo.", Toast.LENGTH_LONG).show());
                        return;
                    }
                } catch (Exception ignored) { }
            }
        });
    }

    private synchronized void openInstaller(DownloadManager manager) {
        if (installerOpened) return;
        Uri apk = manager.getUriForDownloadedFile(downloadId);
        if (apk == null) {
            Toast.makeText(activity, "Stažený instalační soubor nelze otevřít.", Toast.LENGTH_LONG).show();
            return;
        }
        installerOpened = true;
        try { activity.unregisterReceiver(receiver); } catch (Exception ignored) { }
        Intent install = new Intent(Intent.ACTION_VIEW);
        install.setDataAndType(apk, "application/vnd.android.package-archive");
        install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            activity.startActivity(install);
        } catch (Exception exception) {
            installerOpened = false;
            Toast.makeText(activity, "Zařízení nemůže otevřít instalátor APK.", Toast.LENGTH_LONG).show();
        }
    }

    private String currentVersion() {
        try {
            PackageInfo info = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
            return info.versionName == null ? "0" : info.versionName;
        } catch (Exception ignored) { return "0"; }
    }

    private int compareVersions(String first, String second) {
        String[] a = first.split("\\.");
        String[] b = second.split("\\.");
        int length = Math.max(a.length, b.length);
        for (int i = 0; i < length; i++) {
            int av = i < a.length ? number(a[i]) : 0;
            int bv = i < b.length ? number(b[i]) : 0;
            if (av != bv) return Integer.compare(av, bv);
        }
        return 0;
    }

    private int number(String value) {
        try { return Integer.parseInt(value.replaceAll("[^0-9].*$", "")); }
        catch (Exception ignored) { return 0; }
    }

    private static final class Release {
        final String tag;
        final String url;
        final String fileName;
        Release(String tag, String url, String fileName) {
            this.tag = tag; this.url = url; this.fileName = fileName;
        }
    }
}
