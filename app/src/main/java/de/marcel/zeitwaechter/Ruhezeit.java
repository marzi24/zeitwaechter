package de.marcel.zeitwaechter;

import android.content.Context;
import android.content.SharedPreferences;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;

/**
 * Gesetzliche Ruhezeit (11 Stunden zwischen Ausstempeln und dem nächsten Arbeitsbeginn).
 *
 * Beim Ausstempeln prüft die App: Reicht die Ruhezeit bis zum eingestellten Arbeitsbeginn
 * am nächsten Morgen (Standard 06:00)? Wenn nicht, gibt es eine Benachrichtigung und oben auf
 * „Heute“ einen roten Kasten, bis die Ruhezeit vorbei ist (oder du vorher wieder einstempelst).
 *
 * Geprüft wird nur, wenn du an dem nächsten Morgen laut Einstellung anfängst (Tage Mo–So wählbar,
 * Standard Mo–Sa) und dort kein Feiertag und kein ganzer Tag Urlaub/Flextime/FZA eingetragen ist.
 *
 * „Abends“ heißt: Ausstempeln ab 12:00 mittags bis kurz vor dem Arbeitsbeginn am nächsten Morgen.
 * Wer vormittags ausstempelt (z. B. nach einer Nachtschicht), bekommt keine Warnung.
 */
final class Ruhezeit {

    private Ruhezeit() {
    }

    /** Gesetzliche Mindest-Ruhezeit. */
    static final long REST_MS = 11 * 60 * Work.MIN;

    private static final String K_ON = "rest_on";
    private static final String K_START = "rest_start_min";
    private static final String K_DAYS = "rest_days";

    /** Bit 0 = Montag … Bit 6 = Sonntag. Standard: Montag bis Samstag. */
    static final int DEFAULT_DAYS = 0b0111111;
    static final int DEFAULT_START_MIN = 6 * 60;
    static final String[] DAY_SHORT = {"Mo", "Di", "Mi", "Do", "Fr", "Sa", "So"};

    // ---------------- Einstellungen ----------------

    private static SharedPreferences sp(Context c) {
        return Prefs.sp(c);
    }

    static boolean enabled(Context c) {
        return sp(c).getBoolean(K_ON, true);
    }

    /** Arbeitsbeginn am nächsten Tag in Minuten nach Mitternacht (Standard 360 = 06:00). */
    static int startMin(Context c) {
        return sp(c).getInt(K_START, DEFAULT_START_MIN);
    }

    /** Tage, an denen du morgens anfängst (Bitmaske, Bit 0 = Montag). */
    static int days(Context c) {
        return sp(c).getInt(K_DAYS, DEFAULT_DAYS);
    }

    static void save(Context c, boolean on, int startMin, int days) {
        sp(c).edit().putBoolean(K_ON, on).putInt(K_START, startMin).putInt(K_DAYS, days).apply();
    }

    static boolean dayChecked(int days, DayOfWeek d) {
        return (days & (1 << (d.getValue() - 1))) != 0;
    }

    /** z. B. "Mo–Sa" oder "Mo, Mi, Fr". */
    static String daysText(int days) {
        if (days == 0) return "keine Tage";
        if (days == 0b1111111) return "jeden Tag";
        // zusammenhängender Bereich?
        int first = -1, last = -1;
        boolean gap = false;
        for (int i = 0; i < 7; i++) {
            if ((days & (1 << i)) != 0) {
                if (first < 0) first = i;
                else if (last != i - 1) gap = true;
                last = i;
            }
        }
        if (!gap && last > first + 1) return DAY_SHORT[first] + "–" + DAY_SHORT[last];
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            if ((days & (1 << i)) != 0) sb.append(sb.length() > 0 ? ", " : "").append(DAY_SHORT[i]);
        }
        return sb.toString();
    }

    static String clock(int min) {
        return String.format(java.util.Locale.GERMANY, "%02d:%02d", min / 60, min % 60);
    }

    /** Kurztext für die Einstellungsliste. */
    static String summary(Context c) {
        if (!enabled(c)) return "Aus";
        return "11 h · Beginn " + clock(startMin(c)) + " Uhr · " + daysText(days(c));
    }

    // ---------------- Berechnung ----------------

    /** Ergebnis: Ruhezeit reicht nicht bis zum Arbeitsbeginn. */
    static final class Info {
        /** Zeitpunkt des Ausstempelns. */
        final long out;
        /** Ende der Ruhezeit = Ausstempeln + 11 h. */
        final long restEnd;
        /** Geplanter Arbeitsbeginn am nächsten Morgen. */
        final long nextStart;

        Info(long out, long restEnd, long nextStart) {
            this.out = out;
            this.restEnd = restEnd;
            this.nextStart = nextStart;
        }

        /** So viel Ruhezeit fehlt bis zum geplanten Arbeitsbeginn. */
        long missing() {
            return restEnd - nextStart;
        }
    }

    /**
     * Prüft ein Ausstempeln. Gibt null zurück, wenn alles passt (oder die Prüfung aus ist).
     */
    static Info check(Context c, long out) {
        if (!enabled(c)) return null;
        ZonedDateTime z = Fmt.zoned(out);
        int outMin = z.getHour() * 60 + z.getMinute();
        int startMin = startMin(c);
        // Nur abends (ab 12:00) oder nach Mitternacht bis vor dem Arbeitsbeginn prüfen
        if (outMin < 12 * 60 && outMin >= startMin) return null;

        LocalDate startDay = outMin >= 12 * 60 ? z.toLocalDate().plusDays(1) : z.toLocalDate();
        if (!dayChecked(days(c), startDay.getDayOfWeek())) return null;

        Work.Rules r = Prefs.rules(c);
        if (Holidays.isHoliday(startDay, r.state, r.extraHolidays)) return null;
        Prefs.Entry abs = Work.absenceOn(Prefs.history(c), startDay);
        if (abs != null && !abs.isHalfDay()) return null;

        long nextStart = startDay.atStartOfDay(z.getZone()).plusMinutes(startMin).toInstant().toEpochMilli();
        long restEnd = out + REST_MS;
        if (restEnd <= nextStart) return null;
        return new Info(out, restEnd, nextStart);
    }

    /**
     * Für den roten Kasten auf „Heute“: Ist gerade eine zu kurze Ruhezeit am Laufen?
     * Grundlage ist der zuletzt beendete Arbeitseinsatz im Verlauf (so passt es auch,
     * wenn du die Gehen-Zeit nachträglich korrigierst).
     */
    static Info current(Context c, long now) {
        if (!enabled(c) || Prefs.active(c)) return null;
        long lastOut = lastOut(Prefs.history(c));
        if (lastOut <= 0 || lastOut > now) return null;
        Info i = check(c, lastOut);
        if (i == null || now >= i.restEnd) return null;
        return i;
    }

    /** Ende des zuletzt beendeten Arbeitseinsatzes (keine Urlaubs-/Freitage), 0 wenn keiner. */
    static long lastOut(List<Prefs.Entry> hist) {
        long best = 0;
        for (Prefs.Entry e : hist) {
            if (e.isFreeDay()) continue;
            if (e.end > best) best = e.end;
        }
        return best;
    }

    /** "08:30 Uhr", "morgen 08:30 Uhr" oder "Mi. 04.11. 08:30 Uhr". */
    static String when(long ms) {
        LocalDate d = Work.day(ms);
        LocalDate today = LocalDate.now();
        String time = Fmt.time(ms) + " Uhr";
        if (d.equals(today)) return time;
        if (d.equals(today.plusDays(1))) return "morgen " + time;
        return Fmt.day(ms) + " " + time;
    }

    /** Text für Benachrichtigung und Kasten, z. B. "Bis 06:00 fehlen 1:15 h Ruhe". */
    static String missingText(Info i) {
        return "Bis " + Fmt.time(i.nextStart) + " Uhr fehlen " + Fmt.duration(i.missing()) + " Ruhe";
    }
}
