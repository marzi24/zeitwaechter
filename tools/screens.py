"""
Macht Screenshots der App im Android-Emulator (läuft auf GitHub, siehe .github/workflows/screenshots.yml).
Legt Beispieldaten an (keine echten Arbeitszeiten), öffnet die Bildschirme und speichert PNGs in ./screens.
"""
import json
import os
import re
import subprocess
import time
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo
from xml.sax.saxutils import escape

PKG = "de.marcel.zeitwaechter"
TZ = ZoneInfo("Europe/Berlin")
OUT = "screens"
os.makedirs(OUT, exist_ok=True)


def sh(*cmd, check=True):
    print("$", " ".join(cmd), flush=True)
    return subprocess.run(cmd, check=check, capture_output=True, text=True).stdout


def adb(*a, check=True):
    return sh("adb", *a, check=check)


def ms(dt):
    return int(dt.timestamp() * 1000)


def now():
    return datetime.fromtimestamp(int(adb("shell", "date", "+%s").strip()), TZ).replace(second=0, microsecond=0)


def sample_history(today):
    """Beispiel-Einträge: Rest des Vormonats und dieser Monat bis gestern (Mo–Fr + ein Samstag)."""
    rnd = [7, 31, 12, 45, 3, 22, 50, 14, 38, 9, 27, 41, 18, 55, 33]
    out = []
    start = (today.replace(day=1) - timedelta(days=20)).date()
    d = start
    i = 0
    while d < today.date():
        wd = d.weekday()
        noon = ms(datetime(d.year, d.month, d.day, 12, 0, tzinfo=TZ))
        if wd < 5 and d.day in (22, 23):  # zwei Urlaubstage im Vormonat
            out.append({"s": noon, "e": noon, "q": "urlaub", "p": 0})
        elif wd < 5 and d.month == today.month and d.day == 2:  # FZA am Montag
            out.append({"s": noon, "e": noon, "q": "fza", "p": 0})
        elif wd == 4 and d.month == today.month and d.day <= 7:  # Freitag: halber Tag Flextime + 4 h Arbeit
            out.append({"s": noon, "e": noon, "q": "frei", "p": 50})
            b = datetime(d.year, d.month, d.day, 7, 15, tzinfo=TZ)
            out.append({"s": ms(b), "e": ms(b + timedelta(hours=4)), "q": "automatisch", "p": -1, "o": "b"})
        elif wd < 5 or (wd == 5 and d.day % 14 < 7):
            k = rnd[i % len(rnd)]
            i += 1
            begin = datetime(d.year, d.month, d.day, 7, 0, tzinfo=TZ) + timedelta(minutes=30 + k)
            length = timedelta(hours=8, minutes=45 + (k * 2) % 70) if wd < 5 else timedelta(hours=7, minutes=10)
            place = "h" if (wd in (1, 3) and d.day % 3 == 0) else "b"
            out.append({"s": ms(begin), "e": ms(begin + length), "q": "automatisch" if place == "b" else "manuell",
                        "p": -1, "o": place})
            if wd == 0 and d.day % 2 == 0:  # gemischter Tag: abends noch Homeoffice
                eve = datetime(d.year, d.month, d.day, 19, 30, tzinfo=TZ)
                out.append({"s": ms(eve), "e": ms(eve + timedelta(hours=1, minutes=15)), "q": "manuell", "p": -1, "o": "h"})
        d += timedelta(days=1)
    return out


def prefs(history, active=False, start=None, source="automatisch", latest_out=20 * 60 + 45, ot_start=None, place="b",
          extra=None):
    vals = {
        "string": {"history": json.dumps(history), "session_source": source, "work_lat": "53.471234",
                   "work_lon": "9.701234", "hourly_rate": "25.5", "warn_list": "30, 15, 5",
                   "geofence_status": "Aktiv (Radius 150 m)", "holiday_state": "BW", "extra_holidays": "",
                   "home_lat": "53.481234", "home_lon": "9.698765", "session_place": place},
        "boolean": {"session_active": active, "tracking_enabled": True},
        "long": {"ot_start_epochday": ot_start, "session_start": start or 0},
        "int": {"soll_min_day": 480, "start_balance_min": 35 * 60, "latest_out_min": latest_out, "radius_m": 150},
    }
    for kind, vals_extra in (extra or {}).items():
        vals[kind].update(vals_extra)
    lines = ["<?xml version='1.0' encoding='utf-8' standalone='yes' ?>", "<map>"]
    for k, v in vals["string"].items():
        lines.append(f'    <string name="{k}">{escape(v, {chr(34): "&quot;"})}</string>')
    for k, v in vals["boolean"].items():
        lines.append(f'    <boolean name="{k}" value="{"true" if v else "false"}" />')
    for k, v in vals["long"].items():
        lines.append(f'    <long name="{k}" value="{v}" />')
    for k, v in vals["int"].items():
        lines.append(f'    <int name="{k}" value="{v}" />')
    lines.append("</map>")
    return "\n".join(lines)


def write_prefs(xml):
    adb("shell", "am", "force-stop", PKG)
    with open("z.xml", "w", encoding="utf-8") as f:
        f.write(xml)
    adb("push", "z.xml", "/data/local/tmp/z.xml")
    adb("shell", "chmod", "644", "/data/local/tmp/z.xml")
    adb("shell", f"run-as {PKG} sh -c 'mkdir -p shared_prefs && cat /data/local/tmp/z.xml > shared_prefs/zeitwaechter.xml'")


def launch(tab):
    adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity", "--ei", "tab", str(tab))
    # warten, bis die App wirklich im Vordergrund ist und gezeichnet hat
    for _ in range(30):
        out = adb("shell", "dumpsys", "activity", "activities", check=False)
        if re.search(r"(topResumedActivity|mResumedActivity).*" + re.escape(PKG), out):
            break
        time.sleep(1)
    time.sleep(3)


def shot(name):
    dismiss_anr()
    data = subprocess.run(["adb", "exec-out", "screencap", "-p"], check=True, capture_output=True).stdout
    with open(f"{OUT}/{name}.png", "wb") as f:
        f.write(data)
    print("📸", name, len(data), flush=True)


def dump():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
    return adb("shell", "cat", "/sdcard/ui.xml", check=False)


def dismiss_anr():
    """Schließt „… isn't responding“-Dialoge des Emulators (z. B. vom Launcher) mit „Wait“."""
    for _ in range(3):
        xml = dump()
        if "responding" not in xml:
            return xml
        m = re.search(r'text="Wait"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
        if not m:
            adb("shell", "input", "keyevent", "4")
        else:
            x1, y1, x2, y2 = map(int, m.groups())
            adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
        time.sleep(2)
    return dump()


def tap_text(text):
    xml = dismiss_anr()
    m = re.search(r'text="' + re.escape(text) + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if not m:
        print("nicht gefunden:", text)
        return False
    x1, y1, x2, y2 = map(int, m.groups())
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    time.sleep(2)
    return True


def swipe_up(times=1):
    for _ in range(times):
        adb("shell", "input", "swipe", "540", "1900", "540", "500", "500")
        time.sleep(1)


# Feste Uhrzeit: Dienstag, 3. November 2026, 14:30 Berlin (= 13:30 UTC) – Bilder unabhängig von der Laufzeit
adb("shell", "settings", "put", "global", "auto_time", "0", check=False)
adb("shell", "date", "-u", "110313302026.00", check=False)
n = now()
print("Emulator-Zeit:", n, flush=True)
hist = sample_history(n)
ot_start = (n.replace(day=1) - timedelta(days=20)).replace(day=1).date().toordinal() - datetime(1970, 1, 1).toordinal()

adb("shell", "cmd", "uimode", "night", "no")
# App einmal „aufwärmen“ (erster Start im Emulator dauert länger)
launch(0)
time.sleep(8)
# 1) Heute – noch im Minus
write_prefs(prefs(hist, True, ms(n - timedelta(hours=3, minutes=11)), latest_out=-1, ot_start=ot_start))
launch(0)
shot("1_heute_minus")

# 1b) Heute – Homeoffice
write_prefs(prefs(hist, True, ms(n - timedelta(hours=2, minutes=5)), source="manuell", latest_out=-1,
                  ot_start=ot_start, place="h"))
launch(0)
shot("1b_heute_homeoffice")

# 2) Heute – im Plus
write_prefs(prefs(hist, True, ms(n - timedelta(hours=9, minutes=34)), latest_out=-1, ot_start=ot_start))
launch(0)
shot("2_heute_plus")

# 2b) Heute – Eule nervös (noch 45 Min. bis zur Grenze)
write_prefs(prefs(hist, True, ms(n - timedelta(hours=10)), latest_out=-1, ot_start=ot_start))
launch(0)
shot("2b_heute_nervoes")

# 2c) Name und Symbol in den Android-Einstellungen
adb("shell", "am", "start", "-a", "android.settings.APPLICATION_DETAILS_SETTINGS", "-d", f"package:{PKG}")
time.sleep(4)
shot("2c_app_info")

# 3) Arbeitszeit oben und unten
launch(1)
shot("3_arbeitszeit")
swipe_up(3)
shot("4_arbeitszeit_unten")

# 4) Einstellungen und eine Detailseite
launch(2)
shot("5_einstellungen")
if tap_text("Zuschläge"):
    shot("6_einstellungen_zuschlaege")
launch(2)
adb("shell", "input", "keyevent", "4")  # zurück zur Liste, falls noch Detailseite offen
time.sleep(1)
launch(2)
if tap_text("Zuhause (Homeoffice)"):
    shot("6b_einstellungen_zuhause")

# 5) Dunkel: 2. Einsatz, Grenze in 14 Minuten
adb("shell", "cmd", "uimode", "night", "yes")
time.sleep(2)
earlier = {"s": ms(n - timedelta(hours=8)), "e": ms(n - timedelta(hours=2, minutes=30)),
           "q": "automatisch", "p": -1}
cap = n + timedelta(minutes=14)
write_prefs(prefs(hist + [earlier], True, ms(n - timedelta(hours=1, minutes=19)),
                  latest_out=cap.hour * 60 + cap.minute, ot_start=ot_start))
launch(0)
shot("7_heute_dunkel_grenze")
launch(1)
shot("8_arbeitszeit_dunkel")

# 5b) Heute: ganzer Tag Urlaub
adb("shell", "cmd", "uimode", "night", "no")
time.sleep(2)
noon_today = ms(n.replace(hour=12, minute=0))
write_prefs(prefs(hist + [{"s": noon_today, "e": noon_today, "q": "urlaub", "p": 0}], False, ot_start=ot_start))
launch(0)
shot("10_heute_urlaub")
launch(2)
adb("shell", "input", "keyevent", "4")
time.sleep(1)
launch(2)
swipe_up(1)
if tap_text("Urlaub"):
    shot("11_einstellungen_urlaub")
launch(1)
if tap_text("Eintrag"):
    if tap_text("🌴 Urlaub"):
        shot("12_urlaub_eintragen")
    adb("shell", "input", "keyevent", "4")
    time.sleep(1)

# 5c) Route nach Hause: Fahrzeit-Modus mit absichtlich falschem Schlüssel (prüft Internet + Fehlertext)
write_prefs(prefs(hist, False, ot_start=ot_start, extra={
    "string": {"route_mode": "api", "route_api_key": "AIzaTEST-falscher-Schluessel"},
    "boolean": {"route_live": True},
    "int": {"route_live_from": 16 * 60, "route_live_every": 15, "route_limit": 4500}}))
launch(2)
adb("shell", "input", "keyevent", "4")
time.sleep(1)
launch(2)
swipe_up(1)
if tap_text("Route nach Hause"):
    shot("13_route_einstellungen")
    swipe_up(1)
    shot("13b_route_einstellungen_unten")
    if tap_text("Jetzt testen"):
        time.sleep(2)
        adb("shell", "cmd", "statusbar", "expand-notifications", check=False)
        time.sleep(2)
        shot("14_route_meldung")
        adb("shell", "cmd", "statusbar", "collapse", check=False)
        time.sleep(1)

# 6) Nicht eingestempelt (hell)
adb("shell", "cmd", "uimode", "night", "no")
time.sleep(2)
write_prefs(prefs(hist, False, ot_start=ot_start))
launch(0)
shot("9_heute_nicht_eingestempelt")


def tap_regex(pattern):
    """Wie tap_text, aber mit regulärem Ausdruck (Groß/Kleinschreibung egal, z. B. für Dialog-Knöpfe)."""
    xml = dismiss_anr()
    m = re.search(r'text="(?:' + pattern + r')"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml, re.I)
    if not m:
        print("nicht gefunden:", pattern)
        return False
    x1, y1, x2, y2 = map(int, m.groups())
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    time.sleep(2)
    return True


# 7) Ruhezeit (seit 2.8): Dienstag 21:30 von Hand ausstempeln -> Ruhezeit bis Mittwoch 08:30 (Beginn 06:00)
adb("shell", "date", "-u", "110320302026.00", check=False)  # 21:30 Berlin
n2 = now()
print("Emulator-Zeit Ruhezeit:", n2, flush=True)
write_prefs(prefs(hist, True, ms(n2 - timedelta(hours=9, minutes=5)), latest_out=-1, ot_start=ot_start))
launch(0)
# Ausstempeln wie über den Knopf „Ausgestempelt“ in der Benachrichtigung (der Knopf in der App liegt
# unterhalb des sichtbaren Bereichs). Als root darf die Shell auch nicht exportierte Empfänger ansprechen.
adb("shell", "am", "broadcast", "-n", f"{PKG}/.ActionReceiver", "-a", "de.marcel.zeitwaechter.END", check=False)
time.sleep(3)
launch(0)
shot("15_ruhezeit_kasten")
adb("shell", "cmd", "statusbar", "expand-notifications", check=False)
time.sleep(3)
shot("16_ruhezeit_meldung")
adb("shell", "cmd", "statusbar", "collapse", check=False)
time.sleep(1)
launch(2)
adb("shell", "input", "keyevent", "4")
time.sleep(1)
launch(2)
swipe_up(1)
if tap_text("Ruhezeit (11 h)"):
    shot("17_ruhezeit_einstellungen")
