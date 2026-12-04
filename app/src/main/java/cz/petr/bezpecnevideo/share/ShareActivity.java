package cz.petr.bezpecnevideo.share;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** YouTube → Share → Bezpečné video: pick the TV (if several) and the profile, then send the link. */
public final class ShareActivity extends Activity {
    static final String PREFS = "tv";
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private String link;
    private AlertDialog progress;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        link = Tv.firstLink(intent == null ? null : intent.getStringExtra(Intent.EXTRA_TEXT));
        if (link == null) {
            Toast.makeText(this, "Sdílej odkaz na video z aplikace YouTube.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        chooseLocalProfile();
    }

    /**
     * YouTube → Share → Bezpečné video: save to a profile on this device. Other devices (a phone)
     * can still send the video to the TV with the last item.
     */
    private void chooseLocalProfile() {
        if (!cz.petr.bezpecnevideo.LocalLibrary.understands(link)) {
            Toast.makeText(this, "Sdílej odkaz na video nebo kanál z aplikace YouTube.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        List<cz.petr.bezpecnevideo.LocalLibrary.Profile> profiles = cz.petr.bezpecnevideo.LocalLibrary.profiles(this);
        String[] labels = new String[profiles.size() + 1];
        for (int i = 0; i < profiles.size(); i++) labels[i] = profiles.get(i).label;
        labels[profiles.size()] = "📺   Poslat do televize…";
        dialog().setTitle("Do jakého profilu?")
                .setItems(labels, (d, which) -> {
                    if (which == profiles.size()) {
                        showProgress("Hledám televizi…");
                        new TvFinder(this).find(this::chooseTv);
                    } else saveHere(profiles.get(which));
                })
                .setNegativeButton("Zrušit", (d, which) -> finish())
                .show();
    }

    private void saveHere(cz.petr.bezpecnevideo.LocalLibrary.Profile profile) {
        showProgress("Ukládám…");
        network.execute(() -> {
            String message;
            boolean ok;
            try { message = cz.petr.bezpecnevideo.LocalLibrary.add(this, link, profile.id); ok = true; }
            catch (Exception error) { message = error.getMessage(); ok = false; }
            String shown = message;
            boolean saved = ok;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                hideProgress();
                if (saved) { Toast.makeText(this, shown, Toast.LENGTH_LONG).show(); finish(); }
                else dialog().setTitle("Nepovedlo se").setMessage(shown).setPositiveButton("OK", (d, w) -> finish()).show();
            });
        });
    }

    private void chooseTv(List<Tv> found) {
        if (isFinishing()) return;
        hideProgress();
        String manual = prefs().getString("manual", null);
        if (manual != null) {
            boolean known = false;
            for (Tv tv : found) known |= tv.origin.equals(manual);
            if (!known) found.add(new Tv("TV " + manual.replace("http://", ""), manual));
        }
        if (found.isEmpty()) { askAddress("Televizi jsem v síti nenašel."); return; }
        if (found.size() == 1) { loadProfiles(found.get(0)); return; }
        String[] names = new String[found.size()];
        for (int i = 0; i < names.length; i++) names[i] = found.get(i).name;
        dialog().setTitle("Na kterou televizi?")
                .setItems(names, (d, which) -> loadProfiles(found.get(which)))
                .setNegativeButton("Zrušit", (d, which) -> finish())
                .show();
    }

    private void askAddress(String reason) {
        EditText address = new EditText(this);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("192.168.1.20:32795");
        String saved = prefs().getString("manual", "");
        address.setText(saved.replace("http://", ""));
        dialog().setTitle("Adresa televize")
                .setMessage(reason + " Zadej adresu z TV (Správce, úplně dole) a ověř, že je telefon na stejné Wi-Fi.")
                .setView(address)
                .setPositiveButton("Pokračovat", (d, which) -> {
                    String origin = Tv.normaliseAddress(address.getText().toString());
                    if (origin == null) { askAddress("Adresa není platná."); return; }
                    prefs().edit().putString("manual", origin).apply();
                    loadProfiles(new Tv("TV", origin));
                })
                .setNegativeButton("Zrušit", (d, which) -> finish())
                .show();
    }

    static String code(android.content.Context context, String origin) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getString("code:" + origin, "");
    }

    static void saveCode(android.content.Context context, String origin, String code) {
        context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("code:" + origin, code).apply();
    }

    /** The TV asks for its pairing code (Správce → "Kód pro telefon a PC"); asked once per TV. */
    private void askCode(Tv tv, String reason, Runnable then) {
        EditText code = new EditText(this);
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        code.setHint("123456");
        dialog().setTitle("Kód z TV")
                .setMessage(reason + "\n\nKód najdeš na TV ve Správci, dole „Kód pro telefon a PC“. Zadává se jen jednou.")
                .setView(code)
                .setPositiveButton("Pokračovat", (d, which) -> {
                    saveCode(this, tv.origin, code.getText().toString().replace(" ", ""));
                    then.run();
                })
                .setNegativeButton("Zrušit", (d, which) -> finish())
                .show();
    }

    private void loadProfiles(Tv tv) {
        showProgress("Načítám profily…");
        network.execute(() -> {
            try {
                List<TvClient.Profile> profiles = TvClient.profiles(tv.origin, code(this, tv.origin));
                runOnUiThread(() -> chooseProfile(tv, profiles));
            } catch (TvClient.CodeRejected rejected) {
                runOnUiThread(() -> {
                    hideProgress();
                    String reason = code(this, tv.origin).isEmpty() ? tv.name + " chce kód pro spárování." : rejected.getMessage();
                    askCode(tv, reason, () -> loadProfiles(tv));
                });
            } catch (Exception error) {
                runOnUiThread(() -> { hideProgress(); askAddress(tv.name + " neodpovídá."); });
            }
        });
    }

    private void chooseProfile(Tv tv, List<TvClient.Profile> profiles) {
        if (isFinishing()) return;
        hideProgress();
        String[] labels = new String[profiles.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = profiles.get(i).label;
        dialog().setTitle("Do jakého profilu?")
                .setItems(labels, (d, which) -> send(tv, profiles.get(which)))
                .setNegativeButton("Zrušit", (d, which) -> finish())
                .show();
    }

    private void send(Tv tv, TvClient.Profile profile) {
        showProgress("Posílám do TV…");
        network.execute(() -> {
            TvClient.Result result;
            try { result = TvClient.add(tv.origin, link, profile.id, code(this, tv.origin)); }
            catch (TvClient.CodeRejected rejected) { result = new TvClient.Result(false, rejected.getMessage()); }
            catch (Exception error) { result = new TvClient.Result(false, "TV neodpovídá. Je zapnutá a na stejné Wi-Fi?"); }
            TvClient.Result shown = result;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                hideProgress();
                if (shown.ok) {
                    Toast.makeText(this, shown.message, Toast.LENGTH_LONG).show();
                    finish();
                } else {
                    dialog().setTitle("Nepovedlo se").setMessage(shown.message)
                            .setPositiveButton("OK", (d, which) -> finish()).show();
                }
            });
        });
    }

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setOnCancelListener(d -> finish());
    }

    private void showProgress(String message) {
        hideProgress();
        progress = dialog().setMessage(message).setNegativeButton("Zrušit", (d, which) -> finish()).show();
    }

    private void hideProgress() {
        if (progress != null) { progress.setOnCancelListener(null); progress.dismiss(); progress = null; }
    }

    private SharedPreferences prefs() { return getSharedPreferences(PREFS, MODE_PRIVATE); }

    @Override protected void onDestroy() {
        hideProgress();
        network.shutdownNow();
        super.onDestroy();
    }
}
