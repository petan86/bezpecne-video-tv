package cz.petr.youtube;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** HttpURLConnection transport with timeouts and a response size cap. */
public final class HttpTransport implements Transport {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private final String userAgent;

    public HttpTransport(String userAgent) { this.userAgent = userAgent; }

    @Override public Response get(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", userAgent);
        connection.setRequestProperty("Accept", "application/json");
        try {
            int status = connection.getResponseCode();
            InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (input == null) return new Response(status, "");
            try (InputStream source = input; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = source.read(buffer)) >= 0) {
                    bytes.write(buffer, 0, count);
                    if (bytes.size() > MAX_BYTES) throw new IOException("Response too large");
                }
                return new Response(status, bytes.toString(StandardCharsets.UTF_8.name()));
            }
        } finally {
            connection.disconnect();
        }
    }
}
