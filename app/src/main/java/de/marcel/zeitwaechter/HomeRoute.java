package de.marcel.zeitwaechter;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * „Route nach Hause“ beim automatischen Ausstempeln.
 *
 * Es gibt drei Einstellungen (immer nur eine aktiv):
 *   aus  – nichts passiert, wie bisher
 *   maps – Benachrichtigung, Antippen öffnet Google Maps mit der Route nach Hause (kostenlos)
 *   api  – zusätzlich fragt die App bei Google die Fahrzeit mit aktuellem Verkehr ab und
 *          schreibt sie in die Benachrichtigung (braucht einen eigenen API-Schlüssel)
 *
 * Start der Route ist immer der Arbeitsort, Ziel der Zuhause-Standort aus den Einstellungen.
 */
final class HomeRoute {

    private HomeRoute() {
    }

    static final String MODE_OFF = "aus";
    static final String MODE_MAPS = "maps";
    static final String MODE_API = "api";

    static final String[] TRAVEL_KEYS = {"drive", "transit", "bicycle", "walk"};
    static final String[] TRAVEL_NAMES = {"🚗 Auto", "🚆 Bus & Bahn", "🚲 Fahrrad", "🚶 Zu Fuß"};

    static final int ID_ROUTE = 4;
    /** Regelmäßige Fahrzeit-Meldung („Heimweg jetzt: …“). */
    static final int ID_LIVE = 5;
    static final String CH_LIVE = "heimweg";
    private static final int REQ_LIVE = 4242;
    /** Google schenkt 5.000 Abfragen pro Monat; die App bremst vorher (einstellbar). */
    static final int DEFAULT_LIMIT = 4500;

    // ---------------- Einstellungen ----------------

    static String mode(Context c) {
        return Prefs.sp(c).getString("route_mode", MODE_MAPS);
    }

    static String travel(Context c) {
        return Prefs.sp(c).getString("route_travel", "drive");
    }

    /** Nur anzeigen, wenn du mindestens so lange da warst (Minuten, 0 = immer). */
    static int minMinutes(Context c) {
        return Prefs.sp(c).getInt("route_min_min", 240);
    }

    static String apiKey(Context c) {
        return Prefs.sp(c).getString("route_api_key", "").trim();
    }

    static void save(Context c, String mode, String travel, int minMinutes, String apiKey) {
        Prefs.sp(c).edit()
                .putString("route_mode", mode)
                .putString("route_travel", travel)
                .putInt("route_min_min", Math.max(0, minMinutes))
                .putString("route_api_key", apiKey == null ? "" : apiKey.trim())
                .apply();
    }

    // ---------------- Monatsbremse ----------------

    /** Höchstens so viele Abfragen pro Kalendermonat. */
    static int monthlyLimit(Context c) {
        return Prefs.sp(c).getInt("route_limit", DEFAULT_LIMIT);
    }

    private static String monthKey() {
        return java.time.YearMonth.now().toString(); // z. B. "2026-12"
    }

    /** Abfragen in diesem Monat (zählt ab dem 1. wieder bei 0). */
    static synchronized int usedThisMonth(Context c) {
        if (!monthKey().equals(Prefs.sp(c).getString("route_count_month", ""))) return 0;
        return Prefs.sp(c).getInt("route_count", 0);
    }

    static boolean limitReached(Context c) {
        return usedThisMonth(c) >= monthlyLimit(c);
    }

    /** Zieht eine Abfrage vom Monatskontingent ab. false = Limit erreicht, nicht abfragen! */
    private static synchronized boolean takeQuota(Context c) {
        int used = usedThisMonth(c);
        if (used >= monthlyLimit(c)) return false;
        Prefs.sp(c).edit().putString("route_count_month", monthKey()).putInt("route_count", used + 1).commit();
        return true;
    }

    // ---------------- Regelmäßige Fahrzeit-Meldung ----------------

    static boolean liveEnabled(Context c) {
        return Prefs.sp(c).getBoolean("route_live", false);
    }

    /** Ab dieser Uhrzeit (Minuten nach Mitternacht, Standard 16:00). */
    static int liveFromMin(Context c) {
        return Prefs.sp(c).getInt("route_live_from", 16 * 60);
    }

    /** Alle so viele Minuten (Standard 15). */
    static int liveEveryMin(Context c) {
        return Prefs.sp(c).getInt("route_live_every", 15);
    }

    static void saveLive(Context c, boolean on, int fromMin, int everyMin, int limit) {
        Prefs.sp(c).edit()
                .putBoolean("route_live", on)
                .putInt("route_live_from", fromMin)
                .putInt("route_live_every", Math.max(10, everyMin))
                .putInt("route_limit", Math.max(0, limit))
                .apply();
    }

    /** Darf gerade die regelmäßige Fahrzeit-Meldung laufen? */
    static boolean liveEligible(Context c) {
        return MODE_API.equals(mode(c)) && liveEnabled(c) && Prefs.active(c)
                && !Prefs.PLACE_HOME.equals(Prefs.sessionPlace(c))
                && Prefs.hasHomeLocation(c) && Prefs.hasWorkLocation(c) && !apiKey(c).isEmpty();
    }

    private static PendingIntent livePi(Context c, int flags) {
        Intent i = new Intent(c, RouteReceiver.class);
        return PendingIntent.getBroadcast(c, REQ_LIVE, i, flags | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Plant die nächste Fahrzeit-Abfrage (oder keine, wenn ausgeschaltet/nicht eingestempelt). */
    static void scheduleLive(Context c) {
        cancelLive(c);
        if (!liveEligible(c) || limitReached(c)) return;
        long now = System.currentTimeMillis();
        java.time.ZonedDateTime z = java.time.ZonedDateTime.now();
        long from = z.toLocalDate().atStartOfDay(z.getZone()).plusMinutes(liveFromMin(c)).toInstant().toEpochMilli();
        long every = liveEveryMin(c) * 60_000L;
        long last = Prefs.sp(c).getLong("route_live_last", 0);
        long next;
        if (now < from) next = from;
        else if (last >= from && last + every > now) next = last + every;
        else next = now + 3000; // sofort
        android.app.AlarmManager am = c.getSystemService(android.app.AlarmManager.class);
        PendingIntent pi = livePi(c, PendingIntent.FLAG_UPDATE_CURRENT);
        try {
            if (SessionManager.canExact(c)) am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, next, pi);
            else am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, next, pi);
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, next, pi);
        }
    }

    static void cancelLive(Context c) {
        PendingIntent pi = livePi(c, PendingIntent.FLAG_NO_CREATE);
        if (pi != null) {
            c.getSystemService(android.app.AlarmManager.class).cancel(pi);
            pi.cancel();
        }
    }

    /** Fahrzeit-Meldung wegräumen (beim Ausstempeln). */
    static void clearLive(Context c) {
        cancelLive(c);
        c.getSystemService(NotificationManager.class).cancel(ID_LIVE);
    }

    /** Wird vom Wecker aufgerufen: Fahrzeit abfragen, Meldung aktualisieren, nächste Abfrage planen. */
    static void onLiveTick(Context c) {
        if (!liveEligible(c)) {
            clearLive(c);
            return;
        }
        long now = System.currentTimeMillis();
        java.time.ZonedDateTime z = java.time.ZonedDateTime.now();
        long from = z.toLocalDate().atStartOfDay(z.getZone()).plusMinutes(liveFromMin(c)).toInstant().toEpochMilli();
        if (now < from - 60_000L) { // zu früh geweckt
            scheduleLive(c);
            return;
        }
        Prefs.sp(c).edit().putLong("route_live_last", now).apply();
        Result r = fetch(c);
        long next = now + liveEveryMin(c) * 60_000L;
        if (r.ok) {
            showLive(c, "🏠 " + travelEmoji(travel(c)) + " Heimweg jetzt: " + Result.mins(r.durationSec),
                    r.details() + "\nStand " + Fmt.time(now) + " · nächste Abfrage " + Fmt.time(next));
        } else if (r.limitReached) {
            showLive(c, "🏠 Fahrzeit-Abfrage pausiert",
                    "Monatslimit von " + monthlyLimit(c) + " Abfragen erreicht – ab dem 1. geht es weiter. "
                            + "Antippen öffnet Google Maps.");
            return; // nicht weiter planen
        } else {
            showLive(c, "🏠 Heimweg: Fahrzeit gerade nicht abrufbar",
                    r.error + "\nStand " + Fmt.time(now) + " · nächster Versuch " + Fmt.time(next));
        }
        scheduleLive(c);
    }

    private static void showLive(Context c, String title, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        android.app.NotificationChannel ch = new android.app.NotificationChannel(CH_LIVE,
                "Fahrzeit nach Hause", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Zeigt regelmäßig, wie lange du gerade nach Hause brauchst (ohne Ton).");
        nm.createNotificationChannel(ch);
        PendingIntent pi = PendingIntent.getActivity(c, 42, mapsIntent(c),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CH_LIVE)
                .setSmallIcon(R.drawable.ic_stat_clock)
                .setColor(0xFF1E5AA8)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setOnlyAlertOnce(true)
                .setShowWhen(true)
                .setContentIntent(pi)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_stat_clock),
                        travelEmoji(travel(c)) + " Route starten", pi).build())
                .build();
        nm.notify(ID_LIVE, n);
    }

    static String travelName(String key) {
        for (int i = 0; i < TRAVEL_KEYS.length; i++) if (TRAVEL_KEYS[i].equals(key)) return TRAVEL_NAMES[i];
        return TRAVEL_NAMES[0];
    }

    static String travelEmoji(String key) {
        return travelName(key).substring(0, travelName(key).indexOf(' '));
    }

    /** Kurzbeschreibung für die Liste in den Einstellungen. */
    static String summary(Context c) {
        String m = mode(c);
        if (MODE_OFF.equals(m)) return "Aus";
        String s = (MODE_API.equals(m) ? "Fahrzeit mit Verkehr" : "Google Maps öffnen") + " · " + travelName(travel(c));
        if (!Prefs.hasHomeLocation(c)) s += " · Zuhause fehlt!";
        else if (MODE_API.equals(m) && apiKey(c).isEmpty()) s += " · Schlüssel fehlt!";
        else if (MODE_API.equals(m) && limitReached(c)) s += " · Monatslimit erreicht";
        else if (MODE_API.equals(m) && liveEnabled(c)) s += " · ab " + clock(liveFromMin(c)) + " alle " + liveEveryMin(c) + " Min.";
        return s;
    }

    static String clock(int min) {
        return String.format(Locale.GERMANY, "%02d:%02d", min / 60, min % 60);
    }

    // ---------------- Beim automatischen Ausstempeln ----------------

    /**
     * Wird nach dem automatischen Ausstempeln aufgerufen. Gibt false zurück, wenn keine Routen-Meldung
     * gezeigt wurde (dann zeigt der Aufrufer die normale „Feierabend erkannt“-Meldung).
     * Achtung: Im Modus „api“ wird hier auf das Internet gewartet – nicht im Haupt-Thread aufrufen.
     */
    static boolean onAutoClockOut(Context c, long start, long stampOut) {
        clearLive(c);
        String m = mode(c);
        if (MODE_OFF.equals(m)) return false;
        if (stampOut - start < minMinutes(c) * 60_000L) return false; // z. B. nur kurz in der Mittagspause raus

        String head = "Ausgestempelt ca. " + Fmt.time(stampOut) + " · netto ca. "
                + Fmt.duration(Work.netForGross(stampOut - start, Prefs.rules(c)));
        if (!Prefs.hasHomeLocation(c)) {
            show(c, "Feierabend erkannt", head + "\nFür die Route nach Hause zuerst in den Einstellungen "
                    + "„Zuhause“ festlegen.", false);
            return true;
        }
        // Sofort eine Meldung zeigen – sie funktioniert auch ohne Internet
        show(c, "🏠 Feierabend – Route nach Hause", head + "\nAntippen öffnet Google Maps.", true);
        if (MODE_API.equals(m) && limitReached(c)) {
            // Monatslimit erreicht: wie „Google Maps öffnen“ – nur antippen, keine Abfrage
            show(c, "🏠 Feierabend – Route nach Hause", head + "\nFahrzeit-Abfrage pausiert (Monatslimit "
                    + monthlyLimit(c) + " erreicht). Antippen öffnet Google Maps.", true);
        } else if (MODE_API.equals(m)) {
            Result r = fetch(c);
            show(c, r.ok ? r.title(travel(c)) : "🏠 Feierabend – Route nach Hause",
                    head + "\n" + (r.ok ? r.details() : "Fahrzeit nicht abrufbar: " + r.error)
                            + "\nAntippen öffnet Google Maps.", true);
        }
        return true;
    }

    /** Benachrichtigung zeigen (oder aktualisieren). */
    static void show(Context c, String title, String text, boolean withRoute) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        Notifier.createChannels(c);
        Notification.Builder b = new Notification.Builder(c, Notifier.CH_INFO)
                .setSmallIcon(R.drawable.ic_stat_clock)
                .setColor(0xFF1E5AA8)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setOnlyAlertOnce(true)
                .setAutoCancel(true);
        if (withRoute) {
            PendingIntent pi = PendingIntent.getActivity(c, 40, mapsIntent(c),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.setContentIntent(pi);
            b.addAction(new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_stat_clock),
                    travelEmoji(travel(c)) + " Route starten", pi).build());
        } else {
            Intent open = new Intent(c, MainActivity.class);
            open.putExtra("tab", 2);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            b.setContentIntent(PendingIntent.getActivity(c, 41, open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        }
        nm.notify(ID_ROUTE, b.build());
    }

    /** Öffnet Google Maps mit der Route vom aktuellen Standort nach Hause. */
    static Intent mapsIntent(Context c) {
        String mode;
        switch (travel(c)) {
            case "transit":
                mode = "transit";
                break;
            case "bicycle":
                mode = "bicycling";
                break;
            case "walk":
                mode = "walking";
                break;
            default:
                mode = "driving";
        }
        String url = String.format(Locale.US,
                "https://www.google.com/maps/dir/?api=1&destination=%.6f,%.6f&travelmode=%s",
                Prefs.homeLat(c), Prefs.homeLon(c), mode);
        // Bei Bus & Bahn zeigt Maps die Verbindungen, sonst startet gleich die Navigation
        if (!"transit".equals(mode)) url += "&dir_action=navigate";
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    // ---------------- Fahrzeit bei Google abfragen (Routes API) ----------------

    static final class Result {
        boolean ok;
        String error;
        long durationSec;      // mit aktuellem Verkehr
        long staticSec;        // ohne Verkehr
        long meters;
        String via;            // z. B. "B27"
        long arrival;          // voraussichtliche Ankunft (Millisekunden)
        boolean limitReached;  // Monatslimit erreicht, nicht abgefragt

        String title(String travel) {
            return "🏠 " + travelEmoji(travel) + " " + mins(durationSec) + " nach Hause";
        }

        String details() {
            StringBuilder sb = new StringBuilder();
            sb.append("Ankunft ca. ").append(Fmt.time(arrival));
            if (meters > 0) sb.append(" · ").append(String.format(Locale.GERMANY, "%.0f km", meters / 1000.0));
            if (via != null && !via.isEmpty()) sb.append(" über ").append(via);
            long extra = durationSec - staticSec;
            if (staticSec > 0 && extra >= 120) {
                sb.append("\n⚠️ Verkehr: +").append(mins(extra)).append(" (sonst ").append(mins(staticSec)).append(")");
            } else if (staticSec > 0) {
                sb.append("\n✅ Kaum Verkehr");
            }
            return sb.toString();
        }

        static String mins(long sec) {
            long m = Math.max(1, Math.round(sec / 60.0));
            if (m < 60) return m + " Min.";
            return String.format(Locale.GERMANY, "%d:%02d h", m / 60, m % 60);
        }
    }

    /** Fragt die Route Arbeitsort → Zuhause ab. Läuft synchron, also nie im Haupt-Thread aufrufen. */
    static Result fetch(Context c) {
        Result r = new Result();
        String key = apiKey(c);
        if (key.isEmpty()) {
            r.error = "Kein API-Schlüssel eingetragen.";
            return r;
        }
        if (!Prefs.hasWorkLocation(c) || !Prefs.hasHomeLocation(c)) {
            r.error = "Arbeitsort oder Zuhause fehlt.";
            return r;
        }
        // Monatsbremse: jede gesendete Abfrage zählt, auch fehlgeschlagene (lieber zu vorsichtig)
        if (!takeQuota(c)) {
            r.limitReached = true;
            r.error = "Monatslimit von " + monthlyLimit(c) + " Abfragen erreicht – ab dem 1. geht es weiter.";
            return r;
        }
        HttpURLConnection con = null;
        try {
            String travel = travel(c);
            JSONObject body = new JSONObject();
            body.put("origin", waypoint(Prefs.lat(c), Prefs.lon(c)));
            body.put("destination", waypoint(Prefs.homeLat(c), Prefs.homeLon(c)));
            body.put("travelMode", apiTravelMode(travel));
            // Verkehrslage gibt es nur fürs Auto
            if ("drive".equals(travel)) body.put("routingPreference", "TRAFFIC_AWARE");
            body.put("languageCode", "de-DE");
            body.put("units", "METRIC");

            con = (HttpURLConnection) new URL("https://routes.googleapis.com/directions/v2:computeRoutes").openConnection();
            con.setConnectTimeout(8000);
            con.setReadTimeout(10000);
            con.setRequestMethod("POST");
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            con.setRequestProperty("X-Goog-Api-Key", key);
            con.setRequestProperty("X-Goog-FieldMask",
                    "routes.duration,routes.staticDuration,routes.distanceMeters,routes.description");
            // Damit ein auf diese App beschränkter Schlüssel funktioniert
            con.setRequestProperty("X-Android-Package", c.getPackageName());
            String cert = certSha1(c);
            if (cert != null) con.setRequestProperty("X-Android-Cert", cert);

            try (OutputStream os = con.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = con.getResponseCode();
            String resp = read(code >= 400 ? con.getErrorStream() : con.getInputStream());
            if (code >= 400) {
                r.error = "Google meldet Fehler " + code + explain(resp);
                return r;
            }
            JSONObject json = new JSONObject(resp);
            if (!json.has("routes") || json.getJSONArray("routes").length() == 0) {
                r.error = "Keine Route gefunden.";
                return r;
            }
            JSONObject route = json.getJSONArray("routes").getJSONObject(0);
            r.durationSec = seconds(route.optString("duration", "0s"));
            r.staticSec = seconds(route.optString("staticDuration", "0s"));
            r.meters = route.optLong("distanceMeters", 0);
            r.via = route.optString("description", "");
            r.arrival = System.currentTimeMillis() + r.durationSec * 1000L;
            r.ok = r.durationSec > 0;
            if (!r.ok) r.error = "Keine Fahrzeit erhalten.";
        } catch (java.net.UnknownHostException | java.net.SocketTimeoutException e) {
            r.error = "Kein Internet oder Google antwortet nicht.";
        } catch (Exception e) {
            r.error = e.getClass().getSimpleName() + (e.getMessage() != null ? ": " + e.getMessage() : "");
        } finally {
            if (con != null) con.disconnect();
        }
        return r;
    }

    private static JSONObject waypoint(double lat, double lon) throws JSONException {
        JSONObject ll = new JSONObject();
        ll.put("latitude", lat);
        ll.put("longitude", lon);
        JSONObject loc = new JSONObject();
        loc.put("latLng", ll);
        JSONObject wp = new JSONObject();
        wp.put("location", loc);
        return wp;
    }

    private static String apiTravelMode(String travel) {
        switch (travel) {
            case "transit":
                return "TRANSIT";
            case "bicycle":
                return "BICYCLE";
            case "walk":
                return "WALK";
            default:
                return "DRIVE";
        }
    }

    /** "1234s" → 1234 */
    static long seconds(String s) {
        try {
            return Math.round(Double.parseDouble(s.replace("s", "").trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String read(InputStream in) throws java.io.IOException {
        if (in == null) return "";
        try (InputStream is = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        }
    }

    /** Übersetzt die häufigsten Fehlermeldungen von Google in verständliche Sätze. */
    private static String explain(String resp) {
        String msg = "";
        try {
            msg = new JSONObject(resp).getJSONObject("error").optString("message", "");
        } catch (JSONException ignored) {
            // keine JSON-Antwort
        }
        String m = msg.toLowerCase(Locale.ROOT);
        if (m.contains("api key not valid") || m.contains("api_key_invalid")) return " – der Schlüssel ist ungültig.";
        if (m.contains("has not been used") || m.contains("is disabled") || m.contains("not been enabled")) {
            return " – die „Routes API“ ist im Google-Cloud-Projekt noch nicht aktiviert.";
        }
        if (m.contains("billing")) return " – im Google-Cloud-Projekt ist noch keine Abrechnung (Kreditkarte) hinterlegt.";
        if (m.contains("android client application") || m.contains("blocked")) {
            return " – der Schlüssel ist für diese App gesperrt. Paketname und SHA-1 in der Schlüssel-Beschränkung prüfen.";
        }
        if (m.contains("quota")) return " – Tageslimit erreicht.";
        return msg.isEmpty() ? "." : " – " + msg;
    }

    /** SHA-1-Fingerabdruck des App-Zertifikats, z. B. "7EF429…" (für beschränkte API-Schlüssel). */
    @SuppressWarnings("deprecation")
    static String certSha1(Context c) {
        try {
            PackageManager pm = c.getPackageManager();
            Signature[] sigs;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo pi = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                sigs = pi.signingInfo.getApkContentsSigners();
            } else {
                PackageInfo pi = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
                sigs = pi.signatures;
            }
            if (sigs == null || sigs.length == 0) return null;
            byte[] d = MessageDigest.getInstance("SHA-1").digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format(Locale.ROOT, "%02X", x));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Wie certSha1, aber mit Doppelpunkten – so zeigt es die Google Cloud Console an. */
    static String certSha1Pretty(Context c) {
        String s = certSha1(c);
        if (s == null) return "unbekannt";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i += 2) {
            if (i > 0) sb.append(':');
            sb.append(s, i, i + 2);
        }
        return sb.toString();
    }
}
