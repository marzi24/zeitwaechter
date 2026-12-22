package de.marcel.zeitwaechter;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;

import java.time.ZonedDateTime;

/**
 * Das Maskottchen von ClockOwl.
 *
 * Jede Stimmung besteht aus zwei Bildern: alles hinter der Uhr und alles davor.
 * Die Uhr dazwischen wird hier live gezeichnet – sie zeigt die echte Uhrzeit, und ihr Ring
 * füllt sich genauso wie der große Ring auf „Heute“.
 */
final class Eule {

    private Eule() {
    }

    enum Stimmung {
        /** Noch nicht eingestempelt. */
        WARTET(R.drawable.eule_wartet_hinten, R.drawable.eule_wartet_vorn, 0xFFF2A33A,
                "Die Eule wartet auf dich"),
        /** Eingestempelt, noch viel Zeit – oder frei. */
        ENTSPANNT(R.drawable.eule_entspannt_hinten, R.drawable.eule_entspannt_vorn, 0xFF1E9E5A,
                "Die Eule ist entspannt"),
        /** Die Grenze rückt näher. */
        NERVOES(R.drawable.eule_nervoes_hinten, R.drawable.eule_nervoes_vorn, 0xFFE8920C,
                "Die Eule wird nervös, die Grenze rückt näher"),
        /** Gleich oder schon über der Grenze. */
        ALARM(R.drawable.eule_alarm_hinten, R.drawable.eule_alarm_vorn, 0xFFE5383B,
                "Die Eule schlägt Alarm: ausstempeln"),
        /** Feierabend, Ruhezeit oder Nacht (hat einen Mond statt der Uhr). */
        SCHLAEFT(R.drawable.eule_schlaeft, 0, 0,
                "Die Eule schläft");

        final int hinten;
        final int vorn;
        final int farbe;
        final String beschreibung;

        Stimmung(int hinten, int vorn, int farbe, String beschreibung) {
            this.hinten = hinten;
            this.vorn = vorn;
            this.farbe = farbe;
            this.beschreibung = beschreibung;
        }
    }

    /** Ab so vielen Minuten vor der Grenze schlägt die Eule Alarm (wie der rote Kasten auf „Heute“). */
    static final int ALARM_MIN = 15;
    /** Ab so vielen Minuten vor der Grenze wird sie nervös. */
    static final int NERVOES_MIN = 60;

    /** Größe der Bilder in ihrem eigenen Raster (siehe viewportWidth/-Height). */
    private static final float BREITE = 560f;
    private static final float HOEHE = 600f;
    private static final float UHR_X = 280f;
    private static final float UHR_Y = 484f;

    /** Welche Stimmung passt gerade? */
    static Stimmung stimmung(Work.Today t, boolean active, boolean ruhezeit, long now) {
        if (active) {
            if (t.left <= ALARM_MIN * Work.MIN) return Stimmung.ALARM;
            if (t.left <= NERVOES_MIN * Work.MIN) return Stimmung.NERVOES;
            return Stimmung.ENTSPANNT;
        }
        int stunde = Fmt.zoned(now).getHour();
        if (ruhezeit || t.hasWork || stunde >= 22 || stunde < 5) return Stimmung.SCHLAEFT;
        if (t.absence != null && !t.absence.isHalfDay()) return Stimmung.ENTSPANNT;
        return Stimmung.WARTET;
    }

    /** Zeichnet die Eule in die angegebene Fläche (Seitenverhältnis bleibt, unten ausgerichtet). */
    static void zeichne(Context c, Canvas canvas, int breite, int hoehe, Stimmung s, float fortschritt, long now) {
        float k = Math.min(breite / BREITE, hoehe / HOEHE);
        int w = Math.round(BREITE * k);
        int h = Math.round(HOEHE * k);
        canvas.save();
        canvas.translate((breite - w) / 2f, hoehe - h);
        bild(c, canvas, s.hinten, w, h);
        if (s.vorn != 0) {
            uhr(canvas, k, s.farbe, fortschritt, now);
            bild(c, canvas, s.vorn, w, h);
        }
        canvas.restore();
    }

    private static void bild(Context c, Canvas canvas, int id, int w, int h) {
        Drawable d = c.getDrawable(id);
        if (d == null) return;
        d.setBounds(0, 0, w, h);
        d.draw(canvas);
    }

    private static void uhr(Canvas canvas, float k, int farbe, float fortschritt, long now) {
        float x = UHR_X * k;
        float y = UHR_Y * k;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF3D5AFE);
        canvas.drawCircle(x, y, 86 * k, p);
        p.setColor(0xFFFFFFFF);
        canvas.drawCircle(x, y, 74 * k, p);

        // Ring: füllt sich bis zur spätesten Ausstempelzeit
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(15 * k);
        p.setColor(0xFFE6EAFF);
        canvas.drawCircle(x, y, 60 * k, p);
        float f = Math.max(0f, Math.min(1f, fortschritt));
        if (f > 0.002f) {
            p.setColor(farbe);
            p.setStrokeCap(Paint.Cap.ROUND);
            float r = 60 * k;
            canvas.drawArc(x - r, y - r, x + r, y + r, -90, 360 * f, false, p);
        }

        // Zeiger mit der echten Uhrzeit
        ZonedDateTime z = Fmt.zoned(now);
        float min = z.getMinute();
        float std = (z.getHour() % 12) + min / 60f;
        p.setColor(0xFF12151C);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(11 * k);
        zeiger(canvas, p, x, y, 26 * k, std / 12f);
        zeiger(canvas, p, x, y, 38 * k, min / 60f);
    }

    private static void zeiger(Canvas canvas, Paint p, float x, float y, float laenge, float anteil) {
        double a = anteil * 2 * Math.PI;
        canvas.drawLine(x, y, x + (float) (laenge * Math.sin(a)), y - (float) (laenge * Math.cos(a)), p);
    }

    /** Eule als kleines Bild für Benachrichtigungen. */
    static Bitmap bitmap(Context c, Stimmung s, float fortschritt) {
        int kante = 256;
        Bitmap b = Bitmap.createBitmap(kante, kante, Bitmap.Config.ARGB_8888);
        zeichne(c, new Canvas(b), kante, kante, s, fortschritt, System.currentTimeMillis());
        return b;
    }
}
