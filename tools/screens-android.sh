#!/bin/bash
# Bildschirmfotos der App für die Landingpage (meshup_landing, assets/screens), auf einem laufenden Emulator mit den Demodaten aus
# app/src/debug/…/demo/DemoData.kt. Ergebnis: unverkleinerte PNGs android-<szene>-<theme>-<sprache>.png im Zielordner;
# tools/screens-pack.py macht daraus die WebP-Dateien und screens.json.
#
#   tools/screens-android.sh -s emulator-5660 -o /pfad/zu/screens-raw [-l "de en"] [--scenes "chats chat call"]
#
# Szenen: chats chat group (auch hell), offline status location security devices call (nur dunkel).
#
# Voraussetzungen:
#  - Emulator läuft (API 36, AVD ohne Google-Dienste; für den Videoanruf mit `-camera-back virtualscene`), z. B.
#    `/mnt/1TB_SSD/android/meshup-tools/emu.sh start 5660 -camera-back virtualscene -camera-front emulated`;
#  - app-debug.apk und app-peer.apk sind gebaut (die zweite Instanz „MeshUp B“ ist im Videoanruf „Jonas“);
#  - für „devices“: desktop/node_modules (npm ci) – der Computer läuft dafür unsichtbar mit eigenem Datenordner.
#
# Was das Skript am Emulator verstellt (Auflösung 1080×2340 bei 420 dpi, Animationen, Uhr 09:41, Demo-Modus der
# Statusleiste, zweites Display für den Anruf), setzt es am Ende zurück. Nur Emulatoren – nie echte Handys.
set -u
SERIAL=""; OUT=""; LANGS="de en"; SCENES="chats chat group offline status location security devices call"
while [ $# -gt 0 ]; do
  case "$1" in
    -s) SERIAL=$2; shift ;;
    -o) OUT=$2; shift ;;
    -l) LANGS=$2; shift ;;
    --scenes) SCENES=$2; shift ;;
    *) echo "Unbekannt: $1"; exit 2 ;;
  esac
  shift
done
case "$SERIAL" in emulator-*) ;; *) echo "Nur Emulatoren (-s emulator-…)"; exit 2 ;; esac
[ -n "$OUT" ] || { echo "Zielordner fehlt (-o)"; exit 2; }
mkdir -p "$OUT"
want() { [[ " $SCENES " == *" $1 "* ]]; }
ROOT=$(cd "$(dirname "$0")/.." && pwd)
SDK=${ANDROID_SDK_ROOT:-/mnt/1TB_SSD/android/sdk}
ADB="$SDK/platform-tools/adb -s $SERIAL"
PKG=eu.threedns.meshup.debug
# Namensraum der Klassen und Intent-Aktionen (unabhängig von der Paket-ID der Variante).
NS=eu.threedns.meshup
PEER=eu.threedns.meshup.peer
# Datenordner des Computers für „devices“ – je Lauf frisch (neuer Schlüssel, der frische Emulator kennt ihn nicht).
DESK="$ROOT/desktop/build-test/screens-link"
rm -rf "$DESK"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

adb() { $ADB "$@"; }
log() { echo "[screens] $*"; }

# ------------------------------------------------------------------ Bedienung über uiautomator

cat > "$WORK/find.py" <<'EOF'
import re, sys
# find.py "<Text>" [n] < ui.xml → Mitte des n-ten Elements mit diesem Text bzw. dieser Beschreibung ("~" = enthält)
text = sys.argv[1]; n = int(sys.argv[2]) if len(sys.argv) > 2 else 1
hits = []
for m in re.finditer(r'<node [^>]*>', sys.stdin.read()):
    node = m.group(0)
    t = re.search(r' text="([^"]*)"', node).group(1)
    d = re.search(r'content-desc="([^"]*)"', node).group(1)
    if text in (t, d) or (text.startswith('~') and (text[1:] in t or text[1:] in d)):
        x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
        hits.append(((x1 + x2) // 2, (y1 + y2) // 2))
if len(hits) >= n:
    print(*hits[n - 1])
EOF

find_el() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml | python3 "$WORK/find.py" "$1" "${2:-1}"; }
# tap "<Text>" [long] – wartet bis zu TAP_WAIT Sekunden auf das Element.
tap() {
  local p="" until=$((SECONDS + ${TAP_WAIT:-6}))
  while [ -z "$p" ] && [ $SECONDS -le $until ]; do p=$(find_el "$1"); [ -z "$p" ] && sleep 0.5; done
  [ -n "$p" ] || { log "nicht gefunden: $1"; return 1; }
  set -- "$1" "${2:-}" $p
  if [ "$2" = long ]; then adb shell input swipe $3 $4 $3 $4 900; else adb shell input tap $3 $4; fi
  sleep 1.5
}
shot() { adb exec-out screencap -p > "$OUT/android-$1.png"; log "android-$1.png"; }
restart() { adb shell am force-stop $PKG; adb shell am start -n $PKG/$NS.MainActivity >/dev/null; sleep 5; }
open_chat() { adb shell am start -n $PKG/$NS.MainActivity -a $NS.OPEN_CHAT --es conversation "$1" >/dev/null 2>&1; sleep "${2:-3}"; }
back() { adb shell input keyevent KEYCODE_BACK; sleep 1; }
# Im Anruf: Steuerleiste einblenden, bis das Element da ist; mit „tap“ auch antippen.
call_el() {
  local p
  for _ in 1 2 3 4 5; do
    p=$(find_el "$1")
    if [ -n "$p" ]; then [ "${2:-}" = tap ] && adb shell input tap $p; return 0; fi
    adb shell input tap 540 1400; sleep 0.5
  done
  log "nicht gefunden: $1"; return 1
}

# Demodaten: seed <lang> <theme> [peer-karte]
declare -A IDS
seed() {
  adb logcat -c
  local extra=()
  [ -n "${3:-}" ] && extra=(--es peer "'$3'")
  adb shell am broadcast -a $NS.DEBUG_DEMO -p $PKG -f 0x20 --es lang "$1" --es theme "$2" "${extra[@]}" >/dev/null
  local line=""
  for _ in $(seq 1 60); do
    line=$(adb logcat -d -s MeshUpDemo:I | grep "Demo-IDs" | tail -1)
    [ -n "$line" ] && break
    sleep 1
  done
  [ -n "$line" ] || { log "Demodaten nicht angelegt"; adb logcat -d -s MeshUpDemo:* AndroidRuntime:E | tail -20; exit 1; }
  for kv in ${line#*Demo-IDs: }; do IDS[${kv%%=*}]=${kv#*=}; done
}

# Eigene Kontaktkarte einer App aus ihrem Log (Debug-Builds schreiben sie beim Start).
card_of() {
  adb logcat -c; adb shell am force-stop "$1"; adb shell am start -n "$1"/eu.threedns.meshup.MainActivity >/dev/null; sleep 5
  adb logcat -d -s MeshUp:I | grep -o 'Kontaktkarte: meshup://add?[^ ]*' | tail -1 | sed 's/^Kontaktkarte: //'
}

clock_real() { adb shell "date $(date +%m%d%H%M%Y.%S)" >/dev/null; }
clock_0941() { adb shell "date $(date +%m%d)0941$(date +%Y).20" >/dev/null; }

# ------------------------------------------------------------------ Vorbereitung

log "Vorbereiten"
adb root >/dev/null; sleep 2; adb wait-for-device
adb shell wm size 1080x2340
adb shell wm density 420
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 0; done
adb shell settings put global auto_time 0
adb shell settings put global auto_time_zone 0
adb shell setprop persist.sys.timezone Europe/Berlin
adb install -r -g "$ROOT/app/build/outputs/apk/debug/app-debug.apk" >/dev/null
adb install -r -g "$ROOT/app/build/outputs/apk/peer/app-peer.apk" >/dev/null
for p in $PKG $PEER; do
  for perm in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS BLUETOOTH_SCAN BLUETOOTH_ADVERTISE BLUETOOTH_CONNECT RECORD_AUDIO CAMERA NEARBY_WIFI_DEVICES; do
    adb shell pm grant $p android.permission.$perm 2>/dev/null
  done
  # Ohne Akku-Optimierung: keine Nachfrage dazu beim Start.
  adb shell dumpsys deviceidle whitelist +$p >/dev/null
done
# Keine Datenschutz-Anzeige (Standort/Kamera) in der Statusleiste.
adb shell device_config put privacy camera_mic_icons_enabled false default >/dev/null 2>&1
adb shell device_config put privacy location_indicators_enabled false default >/dev/null 2>&1

# Statusleiste: Uhr 09:41, volles WLAN, voller Akku, keine Symbole von Benachrichtigungen.
adb shell settings put global sysui_demo_allowed 1
demo() { adb shell am broadcast -a com.android.systemui.demo -e command "$@" >/dev/null; }
demo enter
demo clock -e hhmm 0941
demo network -e wifi show -e level 4 -e fully true
demo network -e mobile hide
demo network -e airplane hide
demo network -e nosim hide
demo battery -e level 100 -e plugged false -e powersave false
demo notifications -e visible false
demo status -e volume hide -e bluetooth hide -e location hide -e alarm hide -e sync hide -e mute hide -e speakerphone hide
# Der Demo-Modus blendet Benachrichtigungssymbole nicht überall aus – Hinweise des Systems zurückstellen.
quiet() {
  adb shell dumpsys notification --noredact | grep -o 'key=0|android|[^ ]*' | sed 's/^key=//;s/:$//' | sort -u | while read -r key; do
    adb shell "cmd notification snooze --for 86400000 '$key'" >/dev/null 2>&1
  done
}
quiet

# Zweite Instanz einrichten (Name „Jonas“), falls noch nicht geschehen – ihre Oberfläche ist englisch (System).
PEER_CARD=""
if want call; then
  adb shell am start -n $PEER/$NS.MainActivity >/dev/null
  if TAP_WAIT=10 tap "Let's go"; then
    log "Zweite Instanz einrichten"
    TAP_WAIT=10 tap "Your name" && adb shell input text "Jonas" && sleep 1
    TAP_WAIT=10 tap "Next"
    # Telefonnummer verknüpfen (seit dem Verzeichnis): überspringen.
    TAP_WAIT=10 tap "Skip"
    TAP_WAIT=10 tap "Allow and start"
    sleep 3
  fi
  PEER_CARD=$(card_of $PEER)
  adb shell am force-stop $PEER
  log "Zweite Instanz: $PEER_CARD"
  case "$PEER_CARD" in *"&n=") log "Zweite Instanz ohne Namen – eingerichtet?" ;; esac
fi

# ------------------------------------------------------------------ Szenen je Sprache

for L in $LANGS; do
  if [ "$L" = de ]; then
    T_MENU="Menü"; T_MORE="Mehr"; T_UPDATES="Aktuelles"; T_LINKED="Verknüpfte Geräte"; T_ENC="Verschlüsselung"
    T_LINK="Verknüpfen"; T_CAM_OFF="Kamera ausschalten"; T_HANGUP="Auflegen"; T_MINE="~Ich bin dabei! Bringe"
    LENA="Lena Hoffmann"; DEVICE="Annas Handy"; LAPTOP="Laptop"; GEO="11.6010 48.1612"
  else
    T_MENU="Menu"; T_MORE="More"; T_UPDATES="Updates"; T_LINKED="Linked devices"; T_ENC="Encryption"
    T_LINK="Link"; T_CAM_OFF="Turn camera off"; T_HANGUP="End call"; T_MINE="~Count me in"
    LENA="Emma Clarke"; DEVICE="Sarah's phone"; LAPTOP="Laptop"; GEO="-0.1531 51.5291"
  fi
  log "Sprache $L"
  adb shell cmd locale set-app-locales $PKG --locales "$([ "$L" = de ] && echo de-DE || echo en-US)"
  adb shell settings put global device_name "\"$DEVICE\""
  adb emu geo fix $GEO >/dev/null

  # Dunkel. Uhrzeiten der Demodaten beziehen sich auf heute 09:41.
  clock_0941
  seed "$L" dark
  restart; quiet
  want chats && shot "chats-dark-$L"
  if want chat; then open_chat "${IDS[lena]}"; shot "chat-dark-$L"; fi
  if want group || want offline; then
    # Gruppe zweimal öffnen: beim zweiten Mal ohne Trenner „ungelesene Nachrichten“.
    open_chat "${IDS[hiking]}"; back; open_chat "${IDS[hiking]}"
    want group && shot "group-dark-$L"
    # Nachrichteninfo der eigenen Gruppennachricht: Zustellwege je Mitglied (Bluetooth, WLAN, weitergereicht).
    if want offline && tap "$T_MINE" long && tap "$T_MORE" && tap "Info"; then shot "offline-dark-$L"; fi
  fi
  if want status; then restart; tap "$T_UPDATES" && tap "$LENA" && sleep 1.2 && shot "status-dark-$L"; fi
  if want location; then
    # Karte mit echter Uhr – mit verstellter Uhr scheitert TLS beim Laden der Kacheln (die Statusleiste zeigt 09:41).
    # Neu angelegt, damit der Live-Standort nach dieser Uhr noch läuft.
    clock_real
    seed "$L" dark
    open_chat "${IDS[sophie]}" 5
    tap "LIVE" && sleep 10 && shot "location-dark-$L"
    clock_0941
  fi
  if want security; then
    open_chat "${IDS[lena]}"
    adb shell input tap 380 130; sleep 2
    # Nur so weit scrollen, dass „Verschlüsselung“ zu sehen ist – dahinter bleibt das Profil.
    adb shell input swipe 540 1700 540 1150 600; sleep 1
    tap "$T_ENC" && shot "security-dark-$L"
  fi
  if want devices; then
    # Echter Computer: MeshUp Desktop unsichtbar mit eigenem Datenordner, gekoppelt über den Link aus dem QR-Code.
    rm -f "$WORK/desk.log"
    node "$ROOT/desktop/tools/screens.js" --serve-link --dir "$DESK" --port 47597 --extra 10.0.2.2:47597 > "$WORK/desk.log" 2>&1 &
    DESK_PID=$!
    for _ in $(seq 1 30); do grep -q "PAIRING" "$WORK/desk.log" 2>/dev/null && break; sleep 1; done
    LINK=$(grep -o 'meshup://link[^ ]*' "$WORK/desk.log" | tail -1)
    if [ -n "$LINK" ]; then
      adb shell am start -n $PKG/$NS.MainActivity -a android.intent.action.VIEW -d "'$LINK'" >/dev/null; sleep 3
      # Schon gekoppelt (zweite Sprache): dann fragt die App nicht mehr.
      TAP_WAIT=3 tap "$T_LINK"; sleep 6
      adb shell am broadcast -a $NS.DEBUG_DEMO -p $PKG --es cmd desktop-name --es name "'$LAPTOP'" >/dev/null; sleep 2
    fi
    restart; tap "$T_MENU" && tap "$T_LINKED" && sleep 3 && shot "devices-dark-$L"
    kill $DESK_PID 2>/dev/null; wait $DESK_PID 2>/dev/null
  fi

  # Hell: Chatliste, Chat und Gruppe (neue Demodaten stellen die ungelesenen wieder her).
  if want chats || want chat || want group; then
    seed "$L" light
    restart
    want chats && shot "chats-light-$L"
    if want chat; then open_chat "${IDS[lena]}"; shot "chat-light-$L"; fi
    if want group; then open_chat "${IDS[hiking]}"; back; open_chat "${IDS[hiking]}"; shot "group-light-$L"; fi
  fi

  if want call && [ -n "$PEER_CARD" ]; then
    # Videoanruf: „Jonas“ ist die zweite Instanz auf einem zweiten Display (beide Apps sichtbar, beide Kameras an);
    # sie ruft an und zeigt die virtuelle Szene der Rückkamera, hier ist die eigene Kamera aus.
    seed "$L" dark "$PEER_CARD"
    MY_CARD=$(card_of $PKG)
    MY_KEY=$(python3 -c "import base64,sys,urllib.parse as u; q=u.parse_qs(u.urlparse(sys.argv[1]).query); print(base64.urlsafe_b64decode(q['k'][0]+'=').hex())" "$MY_CARD")
    # Nur eine Anruf-Benachrichtigung in der Statusleiste: die der zweiten Instanz aus.
    adb shell pm revoke $PEER android.permission.POST_NOTIFICATIONS 2>/dev/null
    adb shell am start -n $PEER/$NS.MainActivity -a android.intent.action.VIEW -d "'$MY_CARD'" >/dev/null
    TAP_WAIT=5 tap "Add"
    adb shell am force-stop $PEER
    adb emu multidisplay add 1 720 1280 320 0 >/dev/null; sleep 3
    D2=$(adb shell dumpsys display | grep -o 'Display [0-9]*:' | grep -v 'Display 0:' | head -1 | grep -o '[0-9]*')
    adb shell am start --display "$D2" -n $PEER/$NS.MainActivity -a $NS.OPEN_CHAT --es conversation "$MY_KEY" >/dev/null
    sleep 8
    # Positionen auf dem zweiten Display (720×1280 bei 320 dpi): Videoanruf, „Anrufen“ in der Rückfrage („… anrufen?“),
    # dann Kamera wechseln (zweiter Knopf der Leiste) auf die Rückkamera mit der virtuellen Szene.
    adb shell input -d "$D2" tap 472 112; sleep 3
    adb shell input -d "$D2" tap 534 731; sleep 4
    adb shell input -d "$D2" tap 230 1100; sleep 2
    # Annehmen über den Knopf „Video“ der Heads-up-Benachrichtigung (uiautomator sieht sie nicht, daher die Position).
    adb shell input tap 772 328; sleep 4
    call_el "$T_CAM_OFF" tap
    sleep 25
    call_el "$T_HANGUP" && shot "call-dark-$L"
    call_el "$T_HANGUP" tap
    sleep 2
    adb shell am force-stop $PEER
    adb shell pm grant $PEER android.permission.POST_NOTIFICATIONS 2>/dev/null
    adb emu multidisplay del 1 >/dev/null
  fi
done

# ------------------------------------------------------------------ Zurücksetzen

log "Zurücksetzen"
demo exit
adb shell wm size reset
adb shell wm density reset
for s in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $s 1; done
adb shell settings put global auto_time 1
adb shell settings put global auto_time_zone 1
adb shell cmd locale set-app-locales $PKG --locales ""
adb shell device_config delete privacy camera_mic_icons_enabled >/dev/null 2>&1
adb shell device_config delete privacy location_indicators_enabled >/dev/null 2>&1
log "Fertig: $OUT"
