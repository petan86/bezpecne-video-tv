package cz.petr.bezpecnevideo.share;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.concurrent.Executors;

/** The launcher screen: explains sharing and lets the parent find or type in the TV address. */
public final class SetupActivity extends Activity {
    private TextView status;
    private EditText address;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        content.setPadding(pad, pad, pad, pad);
        TextView title = text(getString(cz.petr.bezpecnevideo.R.string.app_name) + " – sdílení", 24);
        TextView help = text("Jak přidat video do televize:\n\n"
                + "1. V aplikaci YouTube najdi video.\n"
                + "2. Klepni na Sdílet → Bezpečné video.\n"
                + "3. Vyber profil. Video se hned objeví v TV.\n\n"
                + "Na TV i v telefonu je stejná aplikace. Telefon musí být na stejné Wi-Fi jako televize "
                + "a aplikace Bezpečné video musí na TV běžet. "
                + "Televizi najdu sám. Kdyby ne, zadej níže adresu z TV (Správce, úplně dole).", 16);
        Button find = new Button(this);
        find.setText("Najít televize v síti");
        find.setOnClickListener(v -> findTvs());
        status = text("", 16);
        address = new EditText(this);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("Adresa TV, např. 192.168.1.20:32795");
        address.setText(getSharedPreferences(ShareActivity.PREFS, MODE_PRIVATE).getString("manual", "").replace("http://", ""));
        Button save = new Button(this);
        save.setText("Uložit a vyzkoušet adresu");
        save.setOnClickListener(v -> saveAddress());
        Button update = new Button(this);
        update.setText("Zkontrolovat aktualizaci aplikace");
        update.setOnClickListener(v -> new cz.petr.bezpecnevideo.AppUpdater(this).checkAndInstall());
        TextView version = text("Verze " + version(), 13);
        for (android.view.View view : new android.view.View[]{title, help, find, status, address, save, update, version})
            content.addView(view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        setContentView(scroll);
    }

    private void findTvs() {
        status.setText("Hledám…");
        new TvFinder(this).find(this::showFound);
    }

    private void showFound(List<Tv> found) {
        if (found.isEmpty()) { status.setText("V síti jsem žádnou televizi nenašel. Zadej adresu ručně."); return; }
        StringBuilder text = new StringBuilder("Nalezeno:\n");
        for (Tv tv : found) text.append("• ").append(tv.name).append(" – ").append(tv.origin.replace("http://", "")).append('\n');
        status.setText(text.toString().trim());
    }

    private void saveAddress() {
        String origin = Tv.normaliseAddress(address.getText().toString());
        if (origin == null) {
            getSharedPreferences(ShareActivity.PREFS, MODE_PRIVATE).edit().remove("manual").apply();
            status.setText(address.getText().toString().trim().isEmpty() ? "Ruční adresa smazána." : "Adresa není platná.");
            return;
        }
        getSharedPreferences(ShareActivity.PREFS, MODE_PRIVATE).edit().putString("manual", origin).apply();
        status.setText("Zkouším " + origin + "…");
        Executors.newSingleThreadExecutor().execute(() -> {
            String result;
            try {
                StringBuilder names = new StringBuilder();
                for (TvClient.Profile profile : TvClient.profiles(origin)) names.append(names.length() == 0 ? "" : ", ").append(profile.label.trim());
                result = "✓ TV odpovídá. Profily: " + names;
            } catch (Exception error) {
                result = "TV na této adrese neodpovídá. Je zapnutá a na stejné Wi-Fi?";
            }
            String shown = result;
            runOnUiThread(() -> { if (!isFinishing()) status.setText(shown); });
        });
    }

    private String version() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception ignored) { return "?"; }
    }

    private TextView text(String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setPadding(0, dp(8), 0, dp(8));
        return view;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
