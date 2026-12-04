package cz.petr.bezpecnevideo.share;

/** One TV running Bezpečné video, reachable at {@code origin} (http://ip:port). */
public final class Tv {
    public final String name, origin;

    public Tv(String name, String origin) { this.name = name; this.origin = origin; }

    /** Accepts "192.168.1.20:32795", "http://192.168.1.20:32795/" or just an IP (stable port). */
    public static String normaliseAddress(String typed) {
        String value = typed == null ? "" : typed.trim();
        if (value.isEmpty()) return null;
        if (!value.startsWith("http://") && !value.startsWith("https://")) value = "http://" + value;
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        try {
            java.net.URI uri = new java.net.URI(value);
            if (uri.getHost() == null || !"http".equals(uri.getScheme())) return null;
            int port = uri.getPort() == -1 ? 32795 : uri.getPort();
            return "http://" + uri.getHost() + ":" + port;
        } catch (Exception invalid) {
            return null;
        }
    }

    /** The YouTube app shares "Title https://youtu.be/…"; the first link is what the TV needs. */
    static String firstLink(String text) {
        if (text == null) return null;
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("https?://\\S+").matcher(text);
        return matcher.find() ? matcher.group() : null;
    }

    @Override public String toString() { return name; }
}
