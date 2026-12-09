package de.marcel.zeitwaechter;

import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Arrays;
import java.util.Locale;

/**
 * Einstellungsseite „Route nach Hause“.
 * Die drei Möglichkeiten (Aus / Google Maps / Fahrzeit) sind Auswahlknöpfe in einer Gruppe –
 * dadurch kann immer nur eine davon gleichzeitig aktiv sein.
 */
final class RouteSettings {

    private final MainActivity a;
    private final RadioGroup rgMode;
    private final Spinner spTravel;
    private final EditText etMinHours, etKey;
    private final View apiBox;
    private final TextView tvHome, tvKeyHelp;
    private final Button btnTest;

    RouteSettings(MainActivity a) {
        this.a = a;
        rgMode = a.findViewById(R.id.rgRouteMode);
        spTravel = a.findViewById(R.id.spTravel);
        etMinHours = a.findViewById(R.id.etRouteMinHours);
        etKey = a.findViewById(R.id.etRouteKey);
        apiBox = a.findViewById(R.id.routeApiBox);
        tvHome = a.findViewById(R.id.tvRouteHome);
        tvKeyHelp = a.findViewById(R.id.tvRouteKeyHelp);
        btnTest = a.findViewById(R.id.btnRouteTest);

        ArrayAdapter<String> ad = new ArrayAdapter<>(a, android.R.layout.simple_spinner_item, HomeRoute.TRAVEL_NAMES);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spTravel.setAdapter(ad);

        rgMode.setOnCheckedChangeListener((g, id) -> updateVisibility());
        a.findViewById(R.id.btnRouteSave).setOnClickListener(v -> {
            if (save()) toast("Gespeichert ✔");
        });
        btnTest.setOnClickListener(v -> test());
    }

    /** Gespeicherte Werte in die Felder schreiben. */
    void fill() {
        String m = HomeRoute.mode(a);
        rgMode.check(HomeRoute.MODE_OFF.equals(m) ? R.id.rbRouteOff
                : HomeRoute.MODE_API.equals(m) ? R.id.rbRouteApi : R.id.rbRouteMaps);
        int idx = Arrays.asList(HomeRoute.TRAVEL_KEYS).indexOf(HomeRoute.travel(a));
        spTravel.setSelection(Math.max(0, idx));
        int min = HomeRoute.minMinutes(a);
        etMinHours.setText(min % 60 == 0 ? String.valueOf(min / 60)
                : String.format(Locale.GERMANY, "%.2f", min / 60.0));
        etKey.setText(HomeRoute.apiKey(a));
        tvHome.setText(Prefs.hasHomeLocation(a)
                ? "Ziel: dein Zuhause (unter „Zuhause (Homeoffice)“ gespeichert)."
                : "⚠️ Noch kein Zuhause gespeichert – bitte zuerst unter „Zuhause (Homeoffice)“ festlegen.");
        tvKeyHelp.setText("Den Schlüssel bekommst du in der Google Cloud Console (Schritte in der Anleitung). "
                + "Er bleibt nur auf diesem Handy.\n\nBeim Beschränken des Schlüssels auf Android-Apps eintragen:\n"
                + "Paketname: " + a.getPackageName() + "\nSHA-1: " + HomeRoute.certSha1Pretty(a)
                + "\n\nKosten: Pro Feierabend 1 Abfrage, Google schenkt 5.000 pro Monat – also normalerweise 0 €.");
        updateVisibility();
    }

    private String selectedMode() {
        int id = rgMode.getCheckedRadioButtonId();
        if (id == R.id.rbRouteOff) return HomeRoute.MODE_OFF;
        if (id == R.id.rbRouteApi) return HomeRoute.MODE_API;
        return HomeRoute.MODE_MAPS;
    }

    private void updateVisibility() {
        OvertimeTab.show(apiBox, HomeRoute.MODE_API.equals(selectedMode()));
        btnTest.setEnabled(!HomeRoute.MODE_OFF.equals(selectedMode()));
    }

    /** Speichert; false bei ungültiger Eingabe. */
    private boolean save() {
        double hours;
        String t = etMinHours.getText().toString().trim().replace(',', '.');
        try {
            hours = t.isEmpty() ? 0 : Double.parseDouble(t);
        } catch (NumberFormatException e) {
            toast("„Mindestens da“: bitte eine Zahl in Stunden eingeben, z. B. 4.");
            return false;
        }
        if (hours < 0 || hours > 16) {
            toast("„Mindestens da“: 0 bis 16 Stunden.");
            return false;
        }
        String mode = selectedMode();
        String key = etKey.getText().toString().trim();
        if (HomeRoute.MODE_API.equals(mode) && key.isEmpty()) {
            toast("Für die Fahrzeit-Abfrage brauchst du einen API-Schlüssel. Ohne Schlüssel: „Google Maps öffnen“ wählen.");
            return false;
        }
        int pos = Math.max(0, spTravel.getSelectedItemPosition());
        HomeRoute.save(a, mode, HomeRoute.TRAVEL_KEYS[pos], (int) Math.round(hours * 60), key);
        return true;
    }

    /** Speichert und zeigt sofort eine Probe-Meldung (wie beim Feierabend). */
    private void test() {
        if (!save()) return;
        if (!Prefs.hasHomeLocation(a)) {
            toast("Bitte zuerst unter „Zuhause (Homeoffice)“ dein Zuhause festlegen.");
            return;
        }
        if (HomeRoute.MODE_MAPS.equals(HomeRoute.mode(a))) {
            HomeRoute.show(a, "🏠 Test: Route nach Hause", "So sieht die Meldung beim Feierabend aus.\n"
                    + "Antippen öffnet Google Maps.", true);
            toast("Probe-Meldung gezeigt – schau in deine Benachrichtigungen.");
            return;
        }
        if (!Prefs.hasWorkLocation(a)) {
            toast("Bitte zuerst den Arbeitsort festlegen – dort startet die Route.");
            return;
        }
        btnTest.setEnabled(false);
        btnTest.setText("Frage Google …");
        new Thread(() -> {
            HomeRoute.Result r = HomeRoute.fetch(a);
            a.runOnUiThread(() -> {
                btnTest.setEnabled(true);
                btnTest.setText("Jetzt testen");
                if (r.ok) {
                    HomeRoute.show(a, "Test: " + r.title(HomeRoute.travel(a)),
                            r.details() + "\nAntippen öffnet Google Maps.", true);
                    toast("Funktioniert ✔ " + HomeRoute.Result.mins(r.durationSec) + " vom Arbeitsort nach Hause.");
                } else {
                    new android.app.AlertDialog.Builder(a)
                            .setTitle("Fahrzeit nicht abrufbar")
                            .setMessage(r.error)
                            .setPositiveButton("OK", null)
                            .show();
                }
            });
        }, "Routentest").start();
    }

    private void toast(String text) {
        Toast.makeText(a, text, Toast.LENGTH_LONG).show();
    }
}
