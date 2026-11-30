package cz.petr.bezpecnevideo.share;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Talks to the TV's sharing endpoints (/api/share/…). Call from a background thread. */
final class TvClient {
    static final class Profile {
        final String id, label;
        Profile(String id, String label) { this.id = id; this.label = label; }
    }

    static final class Result {
        final boolean ok;
        final String message;
        Result(boolean ok, String message) { this.ok = ok; this.message = message; }
    }

    private TvClient() { }

    static List<Profile> profiles(String origin) throws IOException {
        HttpURLConnection connection = open(origin + "/api/share/profiles");
        try {
            if (connection.getResponseCode() != 200) throw new IOException("HTTP " + connection.getResponseCode());
            JSONArray items = new JSONObject(read(connection.getInputStream())).getJSONArray("profiles");
            List<Profile> profiles = new ArrayList<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                String emoji = item.optString("emoji");
                profiles.add(new Profile(item.getString("id"), (emoji.isEmpty() ? "" : emoji + "   ") + item.optString("name")));
            }
            return profiles;
        } catch (org.json.JSONException invalid) {
            throw new IOException("Neplatná odpověď TV", invalid);
        } finally { connection.disconnect(); }
    }

    static Result add(String origin, String link, String profileId) throws IOException {
        HttpURLConnection connection = open(origin + "/api/share/add");
        try {
            byte[] body;
            try { body = new JSONObject().put("url", link).put("profile", profileId).toString().getBytes(StandardCharsets.UTF_8); }
            catch (org.json.JSONException impossible) { throw new IOException(impossible); }
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("X-Bezpecne-Video", "1");
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream output = connection.getOutputStream()) { output.write(body); }
            int status = connection.getResponseCode();
            InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String message = input == null ? "" : read(input);
            return new Result(status == 200, message.isEmpty() ? "TV odpověděla chybou " + status + "." : message);
        } finally { connection.disconnect(); }
    }

    private static HttpURLConnection open(String address) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(15000);
        connection.setInstanceFollowRedirects(false);
        return connection;
    }

    private static String read(InputStream input) throws IOException {
        try (InputStream source = input; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = source.read(buffer)) >= 0) {
                bytes.write(buffer, 0, count);
                if (bytes.size() > 65536) throw new IOException("Odpověď je příliš velká");
            }
            return bytes.toString(StandardCharsets.UTF_8.name());
        }
    }
}
