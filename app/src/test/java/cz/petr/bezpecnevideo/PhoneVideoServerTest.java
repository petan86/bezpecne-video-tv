package cz.petr.bezpecnevideo;

import org.json.JSONObject;
import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class PhoneVideoServerTest {
    @Test public void directAccessWorksAtSamePortAfterRestart() throws Exception {
        List<String> saved = new ArrayList<>();
        for (int attempt = 0; attempt < 2; attempt++) {
            try (PhoneVideoServer server = new PhoneVideoServer(InetAddress.getByName("127.0.0.1"), "page",
                    "const localSession = '__LAN_SESSION_TOKEN__';", id -> new JSONObject(),
                    (profile, id, title) -> { saved.add(id); return true; }, null, -1, 32795, true)) {
                assertEquals("http://127.0.0.1:32795", server.origin());
                String host = URI.create(server.origin()).getAuthority();
                String script = request(server, "GET", "/phone.js", "", "", "", host);
                java.util.regex.Matcher token = java.util.regex.Pattern.compile("localSession = '([A-Za-z0-9_-]{32})'").matcher(script);
                assertTrue(token.find());
                String body = "{\"id\":\"16LuvR2CARA\",\"profile\":\"matysek\"}";
                assertTrue(request(server, "POST", "/api/add", body, "Bearer " + token.group(1), server.origin(), host).startsWith("HTTP/1.1 200"));
                assertTrue(request(server, "POST", "/api/add", body, "Bearer " + token.group(1), "https://other.invalid", host).startsWith("HTTP/1.1 403"));
            }
        }
        assertEquals(2, saved.size());
    }
    private PhoneVideoServer server(List<String> saved) throws Exception {
        return new PhoneVideoServer(InetAddress.getByName("127.0.0.1"), "<html>phone</html>", "// phone UI",
                id -> new JSONObject().put("title", "Test video"),
                (profile, id, title) -> { saved.add(profile + ":" + id + ":" + title); return true; });
    }
    private String request(PhoneVideoServer server, String method, String path, String body,
                           String authorization, String origin, String host) throws Exception {
        URI uri = URI.create(server.origin());
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String headers = method + " " + path + " HTTP/1.1\r\nHost: " + host + "\r\nContent-Type: application/json\r\n"
                + "Authorization: " + authorization + "\r\nOrigin: " + origin + "\r\nContent-Length: " + bytes.length + "\r\n\r\n";
        try (Socket socket = new Socket(uri.getHost(), uri.getPort())) {
            socket.setSoTimeout(3000);
            socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(bytes);
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096]; int length;
            while ((length = socket.getInputStream().read(buffer)) >= 0) result.write(buffer, 0, length);
            return result.toString("UTF-8");
        }
    }
    private String post(PhoneVideoServer server, String path, String body) throws Exception {
        return request(server, "POST", path, body, "Bearer " + URI.create(server.link()).getFragment(),
                server.origin(), URI.create(server.origin()).getAuthority());
    }
    /** Like the iPhone shortcut / Android share app: no token, no Origin, optional custom header. */
    private String share(PhoneVideoServer server, String method, String path, String body, boolean header) throws Exception {
        URI uri = URI.create(server.origin());
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String headers = method + " " + path + " HTTP/1.1\r\nHost: " + uri.getAuthority() + "\r\nContent-Type: application/json\r\n"
                + (header ? "X-Bezpecne-Video: 1\r\n" : "") + "Content-Length: " + bytes.length + "\r\n\r\n";
        try (Socket socket = new Socket(uri.getHost(), uri.getPort())) {
            socket.setSoTimeout(3000);
            socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(bytes);
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096]; int length;
            while ((length = socket.getInputStream().read(buffer)) >= 0) result.write(buffer, 0, length);
            return result.toString("UTF-8");
        }
    }
    private PhoneVideoServer shareServer(List<String> saved) throws Exception {
        PhoneVideoServer.Administration administration = new PhoneVideoServer.Administration() {
            @Override public JSONObject list() throws Exception {
                return new JSONObject().put("profiles", new org.json.JSONArray()
                        .put(new JSONObject().put("id", "matysek").put("name", "Matýsek").put("emoji", "🦊"))
                        .put(new JSONObject().put("id", "p0a1b2c3d4e5f").put("name", "Anička").put("emoji", "🦄")));
            }
            @Override public boolean remove(String profile, String type, String id) { return false; }
        };
        return new PhoneVideoServer(InetAddress.getByName("127.0.0.1"), "<html>phone</html>", "// phone UI",
                id -> new JSONObject().put("title", "Test video"),
                (profile, id, title) -> { saved.add(profile + ":" + id + ":" + title); return true; },
                administration, -1, 0, true)
                .channels(link -> new VideoStore.Channel("UCzkzjvNIraULEHRBseee5cQ", "Kanál"),
                        (profile, id, title) -> { saved.add(profile + ":" + id + ":" + title); return true; });
    }
    @Test public void sharingFromPhoneListsProfilesAndAddsVideos() throws Exception {
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        try (PhoneVideoServer server = shareServer(saved)) {
            String names = share(server, "GET", "/api/share/profiles.txt", "", false);
            assertTrue(names.startsWith("HTTP/1.1 200"));
            assertTrue(names.endsWith("\r\n\r\nMatýsek\nAnička"));
            assertTrue(share(server, "GET", "/api/share/profiles", "", false).contains("\"id\":\"p0a1b2c3d4e5f\""));
            String added = share(server, "POST", "/api/share/add",
                    "{\"url\":\"Podívej se https://youtu.be/16LuvR2CARA?si=abc\",\"profile\":\"anička\"}", true);
            assertTrue(added, added.startsWith("HTTP/1.1 200"));
            assertTrue(added.endsWith("✓ Přidáno – Anička: Test video"));
            assertTrue(share(server, "POST", "/api/share/add",
                    "{\"url\":\"https://www.youtube.com/channel/UCzkzjvNIraULEHRBseee5cQ\",\"profile\":\"🦊 Matýsek\"}", true)
                    .startsWith("HTTP/1.1 200"));
            assertEquals(java.util.Arrays.asList("p0a1b2c3d4e5f:16LuvR2CARA:Test video",
                    "matysek:UCzkzjvNIraULEHRBseee5cQ:Kanál"), saved);
        }
    }
    private String shareWithCode(PhoneVideoServer server, String method, String path, String body, String code) throws Exception {
        URI uri = URI.create(server.origin());
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String headers = method + " " + path + " HTTP/1.1\r\nHost: " + uri.getAuthority() + "\r\nContent-Type: application/json\r\n"
                + "X-Bezpecne-Video: " + code + "\r\nContent-Length: " + bytes.length + "\r\n\r\n";
        try (Socket socket = new Socket(uri.getHost(), uri.getPort())) {
            socket.setSoTimeout(3000);
            socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(bytes);
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096]; int length;
            while ((length = socket.getInputStream().read(buffer)) >= 0) result.write(buffer, 0, length);
            return result.toString("UTF-8");
        }
    }
    @Test public void pairingCodeGuardsSharingAndBrowserSessions() throws Exception {
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        try (PhoneVideoServer server = shareServer(saved).pairing(() -> "123456")) {
            String host = URI.create(server.origin()).getAuthority();
            assertTrue(share(server, "GET", "/api/share/profiles.txt", "", true).startsWith("HTTP/1.1 403"));
            assertTrue(shareWithCode(server, "GET", "/api/share/profiles.txt", "", "123456").startsWith("HTTP/1.1 200"));
            assertTrue(shareWithCode(server, "POST", "/api/share/add",
                    "{\"url\":\"https://youtu.be/16LuvR2CARA\",\"profile\":\"Matýsek\"}", "123 456").startsWith("HTTP/1.1 200"));
            assertEquals(1, saved.size());
            String wrong = request(server, "POST", "/api/pair", "{\"code\":\"000000\"}", "", server.origin(), host);
            assertTrue(wrong.startsWith("HTTP/1.1 403"));
            String paired = request(server, "POST", "/api/pair", "{\"code\":\"123456\"}", "", server.origin(), host);
            assertTrue(paired.startsWith("HTTP/1.1 200"));
            String token = new JSONObject(paired.substring(paired.indexOf("\r\n\r\n") + 4)).getString("token");
            assertTrue(request(server, "POST", "/api/list", "{}", "Bearer " + token, server.origin(), host).startsWith("HTTP/1.1 200"));
            assertTrue("pairing needs the page's own origin", request(server, "POST", "/api/pair", "{\"code\":\"123456\"}", "",
                    "https://attacker.invalid", host).startsWith("HTTP/1.1 403"));
            server.rotateToken();
            assertTrue("a new code ends old sessions",
                    request(server, "POST", "/api/list", "{}", "Bearer " + token, server.origin(), host).startsWith("HTTP/1.1 403"));
        }
    }
    @Test public void servesTheShortcutPageWithTheSharedLinkInTheQuery() throws Exception {
        try (PhoneVideoServer server = shareServer(new ArrayList<>()).sharePage("<html>share</html>", "// share")) {
            String host = URI.create(server.origin()).getAuthority();
            String page = request(server, "GET", "/sdilet?url=https://youtu.be/16LuvR2CARA?si=x", "", "", "", host);
            assertTrue(page.startsWith("HTTP/1.1 200"));
            assertTrue(page.endsWith("<html>share</html>"));
            assertTrue(request(server, "GET", "/share.js", "", "", "", host).endsWith("// share"));
        }
    }
    @Test public void pairedDevicesSyncTheLibraryWithTheCode() throws Exception {
        List<String> applied = Collections.synchronizedList(new ArrayList<>());
        try (PhoneVideoServer server = shareServer(new ArrayList<>()).pairing(() -> "123456").sync(new PhoneVideoServer.Sync() {
                @Override public JSONObject state() throws Exception { return new JSONObject().put("profiles", new org.json.JSONArray()); }
                @Override public int apply(org.json.JSONArray changes) {
                    for (int i = 0; i < changes.length(); i++) applied.add(changes.optJSONObject(i).optString("op"));
                    return changes.length();
                }
            })) {
            assertTrue(shareWithCode(server, "GET", "/api/sync/state", "", "000000").startsWith("HTTP/1.1 403"));
            String state = shareWithCode(server, "GET", "/api/sync/state", "", "123456");
            assertTrue(state.startsWith("HTTP/1.1 200"));
            assertTrue(state.endsWith("{\"profiles\":[]}"));
            assertTrue(shareWithCode(server, "POST", "/api/sync/ops",
                    "{\"ops\":[{\"op\":\"addVideo\"},{\"op\":\"removeVideo\"}]}", "123456").startsWith("HTTP/1.1 200"));
            assertEquals(java.util.Arrays.asList("addVideo", "removeVideo"), applied);
            StringBuilder tooMany = new StringBuilder("{\"ops\":[");
            for (int i = 0; i < 101; i++) tooMany.append(i == 0 ? "" : ",").append("{}");
            assertTrue(shareWithCode(server, "POST", "/api/sync/ops", tooMany.append("]}").toString(), "123456")
                    .startsWith("HTTP/1.1 400"));
        }
    }
    @Test public void tenWrongCodesLockCodeChecksForAMinute() throws Exception {
        try (PhoneVideoServer server = shareServer(new ArrayList<>()).pairing(() -> "123456")) {
            for (int i = 0; i < 10; i++)
                assertTrue(shareWithCode(server, "GET", "/api/share/profiles", "", String.format("%06d", i)).startsWith("HTTP/1.1 403"));
            assertTrue("even the right code waits after ten wrong ones",
                    shareWithCode(server, "GET", "/api/share/profiles", "", "123456").startsWith("HTTP/1.1 429"));
        }
    }
    @Test public void sharingRejectsMissingHeaderUnknownProfileAndForeignLinks() throws Exception {
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        try (PhoneVideoServer server = shareServer(saved)) {
            assertTrue(share(server, "POST", "/api/share/add",
                    "{\"url\":\"https://youtu.be/16LuvR2CARA\",\"profile\":\"matysek\"}", false).startsWith("HTTP/1.1 403"));
            assertTrue(share(server, "POST", "/api/share/add",
                    "{\"url\":\"https://youtu.be/16LuvR2CARA\",\"profile\":\"Pepa\"}", true).startsWith("HTTP/1.1 400"));
            assertTrue(share(server, "POST", "/api/share/add",
                    "{\"url\":\"https://evil.example/watch?v=16LuvR2CARA\",\"profile\":\"matysek\"}", true).startsWith("HTTP/1.1 400"));
            assertTrue(saved.isEmpty());
        }
    }
    @Test public void htmlDoesNotDiscloseTokenAndWrongHostIsRejected() throws Exception {
        try (PhoneVideoServer server = server(new ArrayList<>())) {
            String page = request(server, "GET", "/", "", "", "", URI.create(server.origin()).getAuthority());
            assertTrue(page.startsWith("HTTP/1.1 200"));
            assertFalse(page.contains(URI.create(server.link()).getFragment()));
            assertTrue(page.contains("Cache-Control: no-store"));
            assertTrue(request(server, "GET", "/", "", "", "", "attacker.invalid").startsWith("HTTP/1.1 403"));
        }
    }
    @Test public void previewDoesNotSaveAndSelectedProfileDoes() throws Exception {
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        try (PhoneVideoServer server = server(saved)) {
            assertTrue(post(server, "/api/preview", "{\"url\":\"https://youtu.be/16LuvR2CARA?si=test\"}").contains("Test video"));
            assertTrue(saved.isEmpty());
            assertTrue(post(server, "/api/add", "{\"id\":\"16LuvR2CARA\",\"profile\":\"filipek\",\"title\":\"Český název\"}").startsWith("HTTP/1.1 200"));
            assertEquals(Collections.singletonList("filipek:16LuvR2CARA:Český název"), saved);
        }
    }
    @Test public void channelLinkPreviewsAndAddsWholeChannel() throws Exception {
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        List<String> channels = Collections.synchronizedList(new ArrayList<>());
        try (PhoneVideoServer server = server(saved).channels(
                link -> new VideoStore.Channel("UCzkzjvNIraULEHRBseee5cQ", "Testovací kanál"),
                (profile, id, title) -> { channels.add(profile + ":" + id + ":" + title); return true; })) {
            String preview = post(server, "/api/preview", "{\"url\":\"https://www.youtube.com/channel/UCzkzjvNIraULEHRBseee5cQ\"}");
            assertTrue(preview.startsWith("HTTP/1.1 200"));
            assertTrue(preview.contains("\"type\":\"channel\"")); assertTrue(preview.contains("Testovací kanál"));
            assertTrue(post(server, "/api/add", "{\"id\":\"UCzkzjvNIraULEHRBseee5cQ\",\"type\":\"channel\",\"profile\":\"hudba\",\"title\":\"Kanál\"}")
                    .startsWith("HTTP/1.1 200"));
            assertTrue(post(server, "/api/add", "{\"id\":\"UCzkzjvNIraULEHRBseee5cQ\",\"type\":\"channel\",\"profile\":\"both\",\"title\":\"\"}")
                    .startsWith("HTTP/1.1 200"));
            assertTrue(post(server, "/api/add", "{\"id\":\"16LuvR2CARA\",\"type\":\"channel\",\"profile\":\"hudba\"}").startsWith("HTTP/1.1 400"));
            assertEquals(java.util.Arrays.asList("hudba:UCzkzjvNIraULEHRBseee5cQ:Kanál",
                    "matysek:UCzkzjvNIraULEHRBseee5cQ:Povolený kanál", "filipek:UCzkzjvNIraULEHRBseee5cQ:Povolený kanál"), channels);
            assertTrue(saved.isEmpty());
        }
    }
    @Test public void channelsAreRejectedWhenNotEnabled() throws Exception {
        try (PhoneVideoServer server = server(new ArrayList<>())) {
            assertTrue(post(server, "/api/preview", "{\"url\":\"https://www.youtube.com/@Kanal\"}").startsWith("HTTP/1.1 400"));
            assertTrue(post(server, "/api/add", "{\"id\":\"UCzkzjvNIraULEHRBseee5cQ\",\"type\":\"channel\",\"profile\":\"hudba\"}")
                    .startsWith("HTTP/1.1 400"));
        }
    }
    @Test public void bothProfilesRequireExplicitSelection() throws Exception {
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        try (PhoneVideoServer server = server(saved)) {
            assertTrue(post(server, "/api/add", "{\"id\":\"16LuvR2CARA\",\"profile\":\"both\",\"title\":\"Test\"}").startsWith("HTTP/1.1 200"));
            assertEquals(2, saved.size());
            assertTrue(saved.get(0).startsWith("matysek:")); assertTrue(saved.get(1).startsWith("filipek:"));
        }
    }
    @Test public void badTokenAndCrossOriginCannotWrite() throws Exception {
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        try (PhoneVideoServer server = server(saved)) {
            String body = "{\"id\":\"16LuvR2CARA\",\"profile\":\"matysek\"}";
            String host = URI.create(server.origin()).getAuthority();
            assertTrue(request(server, "POST", "/api/add", body, "Bearer invalid", server.origin(), host).startsWith("HTTP/1.1 403"));
            assertTrue(request(server, "POST", "/api/add", body, "Bearer " + URI.create(server.link()).getFragment(),
                    "https://attacker.invalid", host).startsWith("HTTP/1.1 403"));
            assertTrue(saved.isEmpty());
        }
    }
    @Test public void malformedVideoAndProfileCannotWrite() throws Exception {
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        try (PhoneVideoServer server = server(saved)) {
            assertTrue(post(server, "/api/add", "{\"id\":\"16LuvR2CARA\",\"profile\":\"unknown\"}").startsWith("HTTP/1.1 400"));
            assertTrue(post(server, "/api/add", "{\"id\":\"<script>\",\"profile\":\"matysek\"}").startsWith("HTTP/1.1 400"));
            assertTrue(post(server, "/api/preview", "{\"url\":\"http://127.0.0.1/secret\"}").startsWith("HTTP/1.1 400"));
            assertTrue(saved.isEmpty());
        }
    }
    @Test public void profilesCreatedOnTvAreAccepted() throws Exception {
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        try (PhoneVideoServer server = server(saved).profiles(profile -> "matysek".equals(profile) || "p0a1b2c3d4e5f".equals(profile))) {
            assertTrue(post(server, "/api/add", "{\"id\":\"16LuvR2CARA\",\"profile\":\"p0a1b2c3d4e5f\",\"title\":\"Test\"}").startsWith("HTTP/1.1 200"));
            assertTrue(post(server, "/api/add", "{\"id\":\"16LuvR2CARA\",\"profile\":\"hudba\",\"title\":\"Test\"}").startsWith("HTTP/1.1 400"));
            assertEquals(Collections.singletonList("p0a1b2c3d4e5f:16LuvR2CARA:Test"), saved);
        }
    }
    @Test public void onlyCustomProfilesCanBeRemovedFromThePcPage() throws Exception {
        List<String> removed = Collections.synchronizedList(new ArrayList<>());
        PhoneVideoServer.Administration administration = new PhoneVideoServer.Administration() {
            @Override public JSONObject list() { return new JSONObject(); }
            @Override public boolean remove(String profile, String type, String id) { return false; }
            @Override public boolean removeProfile(String profile) { removed.add(profile); return profile.startsWith("p"); }
        };
        try (PhoneVideoServer server = new PhoneVideoServer(InetAddress.getByName("127.0.0.1"), "<html>phone</html>", "// phone UI",
                id -> new JSONObject(), (profile, id, title) -> true, administration, -1, 0, true)
                .profiles(profile -> "matysek".equals(profile) || "p0a1b2c3d4e5f".equals(profile))) {
            assertTrue(post(server, "/api/profile/remove", "{\"profile\":\"p0a1b2c3d4e5f\"}").startsWith("HTTP/1.1 200"));
            assertTrue(post(server, "/api/profile/remove", "{\"profile\":\"matysek\"}").startsWith("HTTP/1.1 400"));
            assertTrue(post(server, "/api/profile/remove", "{\"profile\":\"unknown\"}").startsWith("HTTP/1.1 400"));
            assertEquals(java.util.Arrays.asList("p0a1b2c3d4e5f", "matysek"), removed);
        }
    }
    @Test public void closingSessionRevokesAccess() throws Exception {
        PhoneVideoServer server = server(new ArrayList<>());
        server.close();
        assertFalse(server.isOpen());
        assertThrows(IOException.class, () -> post(server, "/api/add", "{}"));
    }
    @Test public void expiredSessionCannotSave() throws Exception {
        List<String> saved = Collections.synchronizedList(new ArrayList<>());
        try (PhoneVideoServer server = new PhoneVideoServer(InetAddress.getByName("127.0.0.1"), "", "",
                id -> new JSONObject(), (profile, id, title) -> { saved.add(id); return true; }, 0)) {
            assertFalse(server.isOpen());
            try { assertFalse(post(server, "/api/add", "{}").startsWith("HTTP/1.1 200")); }
            catch (IOException expected) { }
            assertTrue(saved.isEmpty());
        }
    }
    @Test public void metadataFailureOffersManualTitle() throws Exception {
        try (PhoneVideoServer server = new PhoneVideoServer(InetAddress.getByName("127.0.0.1"), "", "",
                id -> { throw new IOException(); }, (profile, id, title) -> true)) {
            String response = post(server, "/api/preview", "{\"url\":\"16LuvR2CARA\"}");
            assertTrue(response.startsWith("HTTP/1.1 200"));
            assertTrue(response.contains("warning")); assertTrue(response.contains("16LuvR2CARA"));
        }
    }
    @Test public void unplayableVideoIsMarkedInThePreview() throws Exception {
        try (PhoneVideoServer server = new PhoneVideoServer(InetAddress.getByName("127.0.0.1"), "", "",
                id -> { throw new cz.petr.youtube.YouTubeException(cz.petr.youtube.YouTubeException.Reason.NOT_FOUND, "401"); },
                (profile, id, title) -> true)) {
            String response = post(server, "/api/preview", "{\"url\":\"16LuvR2CARA\"}");
            assertTrue(response.startsWith("HTTP/1.1 200"));
            assertTrue(response.contains("\"unplayable\":true")); assertTrue(response.contains("warning"));
        }
    }
    @Test public void authenticatedParentCanListAndRemoveAllowedContent() throws Exception {
        List<String> removed = new ArrayList<>();
        PhoneVideoServer.Administration administration = new PhoneVideoServer.Administration() {
            @Override public JSONObject list() throws Exception {
                return new JSONObject().put("matysek", new JSONObject().put("videos", "listed"));
            }
            @Override public boolean remove(String profile, String type, String id) {
                removed.add(profile + ":" + type + ":" + id); return true;
            }
        };
        try (PhoneVideoServer server = new PhoneVideoServer(InetAddress.getByName("127.0.0.1"), "", "",
                id -> new JSONObject(), (profile, id, title) -> true, administration, 60000)) {
            assertTrue(post(server, "/api/list", "{}").contains("listed"));
            assertTrue(post(server, "/api/remove", "{\"profile\":\"matysek\",\"type\":\"video\",\"id\":\"16LuvR2CARA\"}")
                    .startsWith("HTTP/1.1 200"));
            assertEquals(Collections.singletonList("matysek:video:16LuvR2CARA"), removed);
            assertTrue(post(server, "/api/remove", "{\"profile\":\"matysek\",\"type\":\"video\",\"id\":\"bad\"}")
                    .startsWith("HTTP/1.1 400"));
        }
    }
    @Test public void parserRejectsOversizedTruncatedAndAmbiguousRequests() {
        for (String headers : new String[]{"Content-Length: 9000\r\n", "Content-Length: 4\r\n",
                "Content-Length: 0\r\nContent-Length: 1\r\n", "Transfer-Encoding: chunked\r\n"}) {
            byte[] bytes = ("POST / HTTP/1.1\r\n" + headers + "\r\n").getBytes(StandardCharsets.US_ASCII);
            assertThrows(IOException.class, () -> PhoneVideoServer.Request.read(new ByteArrayInputStream(bytes)));
        }
    }
}
