package cz.petr.bezpecnevideo;

import android.content.Context;

import java.util.Locale;

/**
 * Two languages, Czech and English; both texts stay side by side. The parent picks the language on
 * the first start (and later in the Parent area); "automatic" follows the device language.
 */
final class L {
    /** Tests may switch the language. */
    static volatile Boolean czechOverride;
    /** The parent's choice: true Czech, false English, null automatic. */
    private static volatile Boolean chosen;

    private static final String PREFS = "language", KEY = "language";
    static final String CZECH = "cs", ENGLISH = "en", AUTOMATIC = "";

    private L() { }

    static boolean czech() {
        Boolean forced = czechOverride;
        if (forced != null) return forced;
        Boolean picked = chosen;
        return picked != null ? picked : "cs".equals(Locale.getDefault().getLanguage());
    }

    static String t(String czech, String english) { return czech() ? czech : english; }

    /** Reads the saved choice; call before the first text is shown. */
    static void load(Context context) {
        chosen = toChoice(choice(context));
    }

    /** "cs", "en" or "" (automatic). */
    static String choice(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, AUTOMATIC);
    }

    /** Whether the parent has picked a language yet (the first start asks). */
    static boolean picked(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(KEY);
    }

    static void set(Context context, String language) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, language).commit();
        chosen = toChoice(language);
    }

    private static Boolean toChoice(String language) {
        if (CZECH.equals(language)) return Boolean.TRUE;
        if (ENGLISH.equals(language)) return Boolean.FALSE;
        return null;
    }
}
