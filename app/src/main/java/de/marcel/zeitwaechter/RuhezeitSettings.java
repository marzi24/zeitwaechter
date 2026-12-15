package de.marcel.zeitwaechter;

import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Einstellungsseite „Ruhezeit (11 h)“: Schalter, Arbeitsbeginn am nächsten Morgen
 * und die Tage, an denen du morgens anfängst.
 */
final class RuhezeitSettings {

    private final MainActivity a;
    private final Switch swOn;
    private final EditText etStart;
    private final CheckBox[] cbDays;
    private final TextView tvExample;

    RuhezeitSettings(MainActivity a) {
        this.a = a;
        swOn = a.findViewById(R.id.swRest);
        etStart = a.findViewById(R.id.etRestStart);
        tvExample = a.findViewById(R.id.tvRestExample);
        cbDays = new CheckBox[]{
                a.findViewById(R.id.cbRestMo), a.findViewById(R.id.cbRestDi), a.findViewById(R.id.cbRestMi),
                a.findViewById(R.id.cbRestDo), a.findViewById(R.id.cbRestFr), a.findViewById(R.id.cbRestSa),
                a.findViewById(R.id.cbRestSo)};
        a.findViewById(R.id.btnRestSave).setOnClickListener(v -> {
            if (save()) {
                Toast.makeText(a, "Gespeichert ✔", Toast.LENGTH_SHORT).show();
                fill();
                a.refreshAll();
            }
        });
    }

    /** Gespeicherte Werte in die Felder schreiben. */
    void fill() {
        swOn.setChecked(Ruhezeit.enabled(a));
        int start = Ruhezeit.startMin(a);
        etStart.setText(Ruhezeit.clock(start));
        int days = Ruhezeit.days(a);
        for (int i = 0; i < 7; i++) cbDays[i].setChecked((days & (1 << i)) != 0);
        // Beispiel: späteste Ausstempelzeit am Vorabend
        int latest = ((start - 11 * 60) % (24 * 60) + 24 * 60) % (24 * 60);
        tvExample.setText("Bei Arbeitsbeginn " + Ruhezeit.clock(start) + " Uhr solltest du am Vorabend spätestens um "
                + Ruhezeit.clock(latest) + " Uhr ausstempeln. Stempelst du später aus, wirst du gewarnt.");
    }

    /** Speichert; false bei ungültiger Eingabe. */
    private boolean save() {
        int start = RouteSettings.parseClock(etStart.getText().toString());
        if (start < 0) {
            Toast.makeText(a, "Arbeitsbeginn: bitte eine Uhrzeit wie 06:00 eingeben.", Toast.LENGTH_LONG).show();
            return false;
        }
        int days = 0;
        for (int i = 0; i < 7; i++) if (cbDays[i].isChecked()) days |= 1 << i;
        Ruhezeit.save(a, swOn.isChecked(), start, days);
        return true;
    }
}
