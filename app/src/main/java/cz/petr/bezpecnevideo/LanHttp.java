package cz.petr.bezpecnevideo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Minimal HTTP/1.1 client for the TV in the home network. The app forbids cleartext traffic for
 * everything else, so plain HTTP is only spoken here, and only to private (LAN) addresses.
 */
final class LanHttp {
    static final int MAX_RESPONSE = 4 * 1024 * 1024;

    static final class Response {
        final int status;
        final String body;
        Response(int status, String body) { this.status = status; this.body = body; }
    }

    private LanHttp() { }

    /** "http://192.168.1.20:32797" for a private IPv4 address and a port, otherwise null. */
    static String normaliseOrigin(String value) {
        if (value == null) return null;
        String text = value.trim();
        if (!text.contains("://")) text = "http://" + text;
        try {
            URI uri = new URI(text);
            if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) return null;
            String host = uri.getHost();
            if (!host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return null;
            if (!isPrivate(InetAddress.getByName(host))) return null;
            int port = uri.getPort() == -1 ? BuildConfig.LAN_PORT : uri.getPort();
            if (port < 1 || port > 65535) return null;
            return "http://" + host + ":" + port;
        } catch (Exception invalid) { return null; }
    }

    static boolean isPrivate(InetAddress address) {
        return address.isSiteLocalAddress() || address.isLinkLocalAddress() || address.isLoopbackAddress();
    }

    /** {@code code} is the TV's pairing code (sent as X-Bezpecne-Video). */
    static Response get(String origin, String path, String code) throws IOException {
        return send(origin, "GET", path, code, null);
    }

    static Response post(String origin, String path, String code, String json) throws IOException {
        return send(origin, "POST", path, code, json.getBytes(StandardCharsets.UTF_8));
    }

    private static Response send(String origin, String method, String path, String code, byte[] body) throws IOException {
        String checked = normaliseOrigin(origin);
        if (checked == null) throw new IOException("Not a home network address");
        URI uri = URI.create(checked);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(uri.getHost(), uri.getPort()), 5000);
            socket.setSoTimeout(15000);
            StringBuilder head = new StringBuilder()
                    .append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                    .append("Host: ").append(uri.getHost()).append(':').append(uri.getPort()).append("\r\n")
                    .append("Connection: close\r\n");
            head.append("X-Bezpecne-Video: ").append(code == null || code.isEmpty() ? "1" : code).append("\r\n");
            if (body != null) head.append("Content-Type: application/json\r\nContent-Length: ").append(body.length).append("\r\n");
            head.append("\r\n");
            OutputStream output = socket.getOutputStream();
            output.write(head.toString().getBytes(StandardCharsets.US_ASCII));
            if (body != null) output.write(body);
            output.flush();
            return read(socket.getInputStream());
        }
    }

    static Response read(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) >= 0) {
            bytes.write(buffer, 0, count);
            if (bytes.size() > MAX_RESPONSE) throw new IOException("Response too large");
        }
        byte[] all = bytes.toByteArray();
        int split = -1;
        for (int i = 0; i + 3 < all.length; i++)
            if (all[i] == '\r' && all[i + 1] == '\n' && all[i + 2] == '\r' && all[i + 3] == '\n') { split = i; break; }
        if (split < 0) throw new IOException("Malformed response");
        String head = new String(all, 0, split, StandardCharsets.US_ASCII);
        String[] status = head.split("\r\n", 2)[0].split(" ");
        if (status.length < 2 || !status[0].toUpperCase(Locale.ROOT).startsWith("HTTP/")) throw new IOException("Malformed response");
        int code;
        try { code = Integer.parseInt(status[1]); } catch (NumberFormatException invalid) { throw new IOException("Malformed status"); }
        return new Response(code, new String(all, split + 4, all.length - split - 4, StandardCharsets.UTF_8));
    }
}
