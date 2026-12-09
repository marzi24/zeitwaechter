package de.marcel.zeitwaechter;

import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.Switch;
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
    private final Switch swLive;
    private final View liveBox;
    private final EditText etLiveFrom, etLimit;
    private final Spinner spEvery;
    private final TextView tvUsage;
    private static final int[] EVERY = {10, 15, 20, 30};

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
        swLive = a.findViewById(R.id.swRouteLive);
        liveBox = a.findViewById(R.id.routeLiveBox);
        etLiveFrom = a.findViewById(R.id.etRouteLiveFrom);
        etLimit = a.findViewById(R.id.etRouteLimit);
        spEvery = a.findViewById(R.id.spRouteEvery);
        tvUsage = a.findViewById(R.id.tvRouteUsage);
        ArrayAdapter<String> ev = new ArrayAdapter<>(a, android.R.layout.simple_spinner_item,
                new String[]{"10 Minuten", "15 Minuten", "20 Minuten", "30 Minuten"});
        ev.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spEvery.setAdapter(ev);
        swLive.setOnCheckedChangeListener((b, on) -> updateVisibility());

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
        swLive.setChecked(HomeRoute.liveEnabled(a));
        etLiveFrom.setText(HomeRoute.clock(HomeRoute.liveFromMin(a)));
        int ei = 1;
        for (int i = 0; i < EVERY.length; i++) if (EVERY[i] == HomeRoute.liveEveryMin(a)) ei = i;
        spEvery.setSelection(ei);
        etLimit.setText(String.valueOf(HomeRoute.monthlyLimit(a)));
        showUsage();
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
        OvertimeTab.show(liveBox, swLive.isChecked());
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
        int fromMin = parseClock(etLiveFrom.getText().toString());
        if (swLive.isChecked() && fromMin < 0) {
            toast("„Ab Uhrzeit“: bitte so eingeben: 16:00");
            return false;
        }
        int limit;
        try {
            String l = etLimit.getText().toString().trim().replace(".", "");
            limit = l.isEmpty() ? HomeRoute.DEFAULT_LIMIT : Integer.parseInt(l);
        } catch (NumberFormatException e) {
            toast("Monatslimit: bitte eine ganze Zahl eingeben, z. B. 4500.");
            return false;
        }
        if (limit < 0 || limit > 5000) {
            toast("Monatslimit: 0 bis 5.000 – mehr ist bei Google nicht kostenlos.");
            return false;
        }
        int pos = Math.max(0, spTravel.getSelectedItemPosition());
        HomeRoute.save(a, mode, HomeRoute.TRAVEL_KEYS[pos], (int) Math.round(hours * 60), key);
        HomeRoute.saveLive(a, swLive.isChecked(), fromMin < 0 ? HomeRoute.liveFromMin(a) : fromMin,
                EVERY[Math.max(0, spEvery.getSelectedItemPosition())], limit);
        // Wecker neu planen (startet/stoppt die regelmäßige Meldung sofort)
        if (Prefs.active(a)) SessionManager.scheduleAlarms(a);
        else HomeRoute.clearLive(a);
        showUsage();
        return true;
    }

    /** Zeigt den Verbrauch in diesem Monat und eine Schätzung für deine Einstellungen. */
    private void showUsage() {
        int used = HomeRoute.usedThisMonth(a);
        int limit = HomeRoute.monthlyLimit(a);
        StringBuilder sb = new StringBuilder();
        sb.append("Diesen Monat: ").append(used).append(" von ").append(limit).append(" Abfragen");
        if (used >= limit) sb.append(" – Limit erreicht, bis zum Monatsende nur noch „Google Maps öffnen“");
        int perDay = 1; // Feierabend
        if (HomeRoute.liveEnabled(a)) {
            int end = Prefs.rules(a).latestOutMin >= 0 ? Prefs.rules(a).latestOutMin : 22 * 60;
            int span = Math.max(0, end - HomeRoute.liveFromMin(a));
            perDay += span / HomeRoute.liveEveryMin(a) + 1;
        }
        sb.append("\nHöchstens ca. ").append(perDay * 23).append(" pro Monat bei deinen Einstellungen")
                .append(HomeRoute.liveEnabled(a) ? " (wenn du jeden Tag bis zur spätesten Ausstempelzeit bleibst)." : ".")
                .append("\nDie Bremse greift vor den kostenlosen 5.000 – so entstehen keine Kosten. "
                        + "Der Puffer deckt Tests und Zeitverschiebung ab (Google zählt nach US-Zeit).");
        tvUsage.setText(sb.toString());
    }

    /** "16:00", "1600" oder "16" → Minuten nach Mitternacht; -1 bei Unsinn. */
    static int parseClock(String t) {
        t = t.trim().replace('.', ':');
        try {
            int h, m;
            if (t.contains(":")) {
                String[] p = t.split(":");
                h = Integer.parseInt(p[0].trim());
                m = p.length > 1 && !p[1].trim().isEmpty() ? Integer.parseInt(p[1].trim()) : 0;
            } else if (t.length() <= 2) {
                h = Integer.parseInt(t);
                m = 0;
            } else {
                int v = Integer.parseInt(t);
                h = v / 100;
                m = v % 100;
            }
            if (h < 0 || h > 23 || m < 0 || m > 59) return -1;
            return h * 60 + m;
        } catch (NumberFormatException e) {
            return -1;
        }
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
                showUsage();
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
