package cz.petr.bezpecnevideo;

import java.util.Locale;

/** Two languages: Czech on a Czech device, English everywhere else. Both texts stay side by side. */
final class L {
    /** Tests may switch the language; the app reads the device language. */
    static volatile Boolean czechOverride;

    private L() { }

    static boolean czech() {
        Boolean forced = czechOverride;
        return forced != null ? forced : "cs".equals(Locale.getDefault().getLanguage());
    }

    static String t(String czech, String english) { return czech() ? czech : english; }
}
