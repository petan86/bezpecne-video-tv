package cz.petr.youtube;

/** A failed YouTube request, with a reason the app can explain to the parent. */
public final class YouTubeException extends Exception {
    public enum Reason {
        /** No API key was supplied. */
        MISSING_KEY,
        /** The key is wrong, restricted, or the YouTube Data API is not enabled for it. */
        INVALID_KEY,
        /** The daily quota of the key is used up. */
        QUOTA_EXCEEDED,
        /** The requested video or channel does not exist or is not public. */
        NOT_FOUND,
        /** Network error, timeout or a temporary YouTube problem. */
        UNAVAILABLE
    }

    public final Reason reason;

    public YouTubeException(Reason reason, String message) { super(message); this.reason = reason; }
    public YouTubeException(Reason reason, String message, Throwable cause) { super(message, cause); this.reason = reason; }
}
