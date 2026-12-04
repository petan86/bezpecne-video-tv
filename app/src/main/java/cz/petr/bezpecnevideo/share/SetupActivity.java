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
    private EditText address, code;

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
                + "Televizi najdu sám. Při prvním sdílení se zeptám na kód z TV (Správce, dole „Kód pro telefon a PC“). "
                + "Kdyby se televize nenašla, zadej níže její adresu a kód.", 16);
        Button find = new Button(this);
        find.setText("Najít televize v síti");
        find.setOnClickListener(v -> findTvs());
        status = text("", 16);
        address = new EditText(this);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("Adresa TV, např. 192.168.1.20:32795");
        address.setText(getSharedPreferences(ShareActivity.PREFS, MODE_PRIVATE).getString("manual", "").replace("http://", ""));
        code = new EditText(this);
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        code.setHint("Kód z TV (Správce, dole), např. 123456");
        Button save = new Button(this);
        save.setText("Uložit a vyzkoušet adresu");
        save.setOnClickListener(v -> saveAddress());
        Button update = new Button(this);
        update.setText("Zkontrolovat aktualizaci aplikace");
        update.setOnClickListener(v -> new cz.petr.bezpecnevideo.AppUpdater(this).checkAndInstall());
        TextView version = text("Verze " + version(), 13);
        for (android.view.View view : new android.view.View[]{title, help, find, status, address, code, save, update, version})
            content.addView(view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        setContentView(scroll);
        pairFromLink(getIntent());
    }

    @Override protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        pairFromLink(intent);
    }

    /** bezpecnevideo://pair?tv=http://192.168.1.20:32796&code=123456 from the page behind the TV's QR code. */
    private void pairFromLink(android.content.Intent intent) {
        android.net.Uri data = intent == null ? null : intent.getData();
        if (data == null || !"bezpecnevideo".equals(data.getScheme())) return;
        String origin = Tv.normaliseAddress(data.getQueryParameter("tv"));
        String pairing = data.getQueryParameter("code");
        if (origin == null || pairing == null || !pairing.matches("[0-9]{6}")) {
            status.setText("Odkaz pro spárování není platný. Naskenuj QR kód na TV znovu.");
            return;
        }
        getSharedPreferences(ShareActivity.PREFS, MODE_PRIVATE).edit().putString("manual", origin).apply();
        ShareActivity.saveCode(this, origin, pairing);
        cz.petr.bezpecnevideo.LibrarySync.pair(this, origin, pairing); // shared profiles and videos with the TV
        address.setText(origin.replace("http://", ""));
        code.setText(pairing);
        saveAddress(); // checks the TV right away and lists its profiles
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
        String typedCode = code.getText().toString().replace(" ", "");
        if (!typedCode.isEmpty()) ShareActivity.saveCode(this, origin, typedCode);
        String usedCode = ShareActivity.code(this, origin);
        status.setText("Zkouším " + origin + "…");
        Executors.newSingleThreadExecutor().execute(() -> {
            String result;
            try {
                StringBuilder names = new StringBuilder();
                for (TvClient.Profile profile : TvClient.profiles(origin, usedCode)) names.append(names.length() == 0 ? "" : ", ").append(profile.label.trim());
                result = "✓ TV odpovídá. Profily: " + names;
            } catch (TvClient.CodeRejected rejected) {
                result = "TV odpovídá, ale chce kód z TV: " + rejected.getMessage();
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
