package cz.petr.youtube;

import java.io.IOException;

/** Minimal HTTP GET used by the library; replaceable in tests. */
public interface Transport {
    Response get(String url) throws IOException;

    final class Response {
        public final int status;
        public final String body;
        public Response(int status, String body) { this.status = status; this.body = body == null ? "" : body; }
    }
}
