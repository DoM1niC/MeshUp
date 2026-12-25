# Bauen und testen

Wie man die Android-App baut, signiert und testet, wie die Nightly entsteht und wie die
Bildschirmfotos für die Landingpage gemacht werden. Zurück zur [README](../README.md); den
Desktop-Client baut man nach [desktop/README.md](../desktop/README.md), den Mesh-Node nach
[meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md).

**Inhalt:** [Voraussetzungen und Befehle](#voraussetzungen-und-befehle) · [Varianten](#varianten) ·
[Versionsnummer](#versionsnummer) · [Signatur](#signatur) · [Nightly (Gitea Actions)](#nightly-gitea-actions) ·
[Abhängigkeiten](#abhängigkeiten) · [Push über FCM](#push-über-fcm) · [Tests](#tests) ·
[Testen mit zwei Instanzen](#testen-mit-zwei-instanzen) · [Demodaten und Bildschirmfotos](#demodaten-und-bildschirmfotos)

## Voraussetzungen und Befehle

Voraussetzungen: JDK 21, Android SDK mit Plattform 37.

```bash
./gradlew :app:assembleDebug        # APK: app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest    # Unit-Tests (Noise-Vektoren, Protokoll, NFC-Tag, ADPCM, Videostufen, Backup-Format, Funk, Notruf …)
./gradlew :app:assemblePeer         # zweite Instanz „MeshUp B" (eigene Paket-ID) für Tests auf einem Gerät
./gradlew :app:assembleRelease      # Release mit R8: app/build/outputs/apk/release/
```

## Varianten

| Variante | Befehl | Paket-ID | Name | Wofür |
|---|---|---|---|---|
| debug | `./gradlew :app:assembleDebug` | `eu.threedns.meshup.debug` | MeshUp Debug | Entwickeln und Testen, läuft neben der Nightly; Debug-Key, kein Update in der App (außer mit `MESHUP_UPDATE_URL`, siehe [Versionsnummer](#versionsnummer)), Demodaten für Bildschirmfotos |
| peer | `./gradlew :app:assemblePeer` | `eu.threedns.meshup.peer` | MeshUp B | zweite Instanz mit eigener Identität auf demselben Gerät |
| peer2 | `./gradlew :app:assemblePeer2` | `eu.threedns.meshup.peer2` | MeshUp C | dritte Instanz, etwa als Gegenüber zu einem Konto auf debug und peer (Mehrgeräte) |
| release | `./gradlew :app:assembleRelease` | `eu.threedns.meshup` | MeshUp | mit R8 verkleinert, mit dem Release-Keystore signiert (ohne ihn mit dem Debug-Key und ohne Update in der App); so baut die Nightly |

peer und peer2 bauen auf debug auf. Debug hat eine eigene Paket-ID (`.debug`) und überschreibt die
Nightly nicht; beide lassen sich nebeneinander installieren, jede mit eigener Identität und eigenen Daten.
Klassen und Intent-Aktionen heißen in allen Varianten `eu.threedns.meshup.…`, bei `am start -n` also
`<Paket-ID>/eu.threedns.meshup.MainActivity` angeben (nicht `/.MainActivity`).

## Versionsnummer

Die Nightly-CI setzt `MESHUP_VERSION_CODE` auf die Bauzeit (Minuten seit
1.1.2024 UTC) und `MESHUP_VERSION_NAME` auf `nightly-JJJJMMTT-HHMM`; lokal gilt die Anzahl der
Commits (`git rev-list --count HEAD`) mit dem Namen `dev-<Anzahl>`. Debug-Builds bieten kein Update
an (andere Signatur); zum Testen lässt es sich mit eigener Adresse einschalten, z. B.
`MESHUP_UPDATE_URL=http://10.0.2.2:8765/meshup-nightly.json ./gradlew :app:assembleDebug`
(Emulator → Rechner; Debug-Builds erlauben dafür Klartext-HTTP zu 10.0.2.2 und localhost).

## Signatur

Für eine eigene Release-Signatur `keystore.properties` anlegen (NICHT committen),
Vorlage: [keystore.properties.example](../keystore.properties.example). Alternativ
`RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` und
`RELEASE_KEY_PASSWORD` in `local.properties` — so macht es die CI. Ohne beides wird der
Release-Build mit dem Debug-Key signiert.

## Nightly (Gitea Actions)

Getrennte Workflows bauen die Android-App und den Computer, jeder für sich: Android baut nach jedem Push auf `main`, der
`app/` oder die Gradle-Dateien betrifft, der Computer nach jedem, der `desktop/` betrifft (Linux und Windows zusammen, macOS
für sich auf dem Mac-Runner); von Hand gehen alle (Actions → „Android Nightly“, „Desktop Nightly“ bzw. „Desktop Nightly macOS“
→ „Run workflow“). iPhone-App und Mesh-Node bauen in ihren eigenen Repos
([meshup_ios](https://git.3dns.eu/dom1nic/meshup_ios), [meshup_node](https://git.3dns.eu/dom1nic/meshup_node)). Alle hängen ihre Dateien an dasselbe Release `nightly`, ohne die der anderen
anzufassen ([.gitea/scripts/nightly-release.sh](../.gitea/scripts/nightly-release.sh): Release anlegen, falls es
fehlt, eigene Dateien ersetzen, eigenen Abschnitt im Release-Text aktualisieren).

- **[Android Nightly](../.gitea/workflows/android.yml)** – signierte Release-APK (ohne Unit-Tests, die laufen vor dem Push lokal). Dafür braucht das Repo
  die Secrets `RELEASE_KEYSTORE_BASE64` (`base64 -w0 keystore.jks`), `RELEASE_STORE_PASSWORD`,
  `RELEASE_KEY_ALIAS` und `RELEASE_KEY_PASSWORD`; optional `GITEA_TOKEN`, sonst nimmt der Workflow das
  automatische Token. Angehängt werden `meshup-nightly.apk` (fester Link) und `meshup-nightly.json` für das Update
  in der App: versionCode, versionName, Commit, APK-Name, Größe, SHA-256, Signaturzertifikat und Datum. Dazu
  `meshup-nightly.apk.gz` (gzip, `gz` in der JSON mit Größe und SHA-256 – die App lädt sie bevorzugt und prüft danach
  die SHA-256 der APK) und, wenn AGP sie erzeugt, die Dex-Metadaten des Baseline-Profils je Android-Bereich
  (`meshup-nightly-apiNN.dm`, Liste `dm`; die App gibt sie als `meshup.dm` mit in die Installation). Ältere Apps
  übergehen beide Felder. `mapping.txt` bleibt als Artefakt des Laufs (90 Tage).
- **[Desktop Nightly](../.gitea/workflows/desktop.yml)** – `npm ci`, `npm test`,
  Wine aus den Ubuntu-Paketen für den Windows-Installer; angehängt werden AppImage, Windows-Installer und die
  Update-Metadaten (`latest-linux.yml`, `latest.yml`, Blockmap). Weitere Secrets braucht er nicht, siehe
  [desktop/README.md](../desktop/README.md#automatische-updates).

## Abhängigkeiten

Alle Abhängigkeiten stehen in `gradle/libs.versions.toml` auf dem neuesten stabilen Stand
(Stand Ende November 2026), u. a. AGP 9.5, Kotlin 2.4, Compose BOM 2026.11 (Compose 1.13, Material 3 1.5
mit den M3-Expressive-Komponenten – seither stabil und ohne eigene Version aus der BOM), Navigation 3,
Room 3, Media3 1.11, BouncyCastle 1.87. Bewusst zurückgehalten ist nur LiteRT (1.x-Linie, siehe Kommentar
im Version Catalog).

## Push über FCM

Für den Build ist kein Firebase-Projekt nötig. Liegt `app/google-services.json` im Repo, bekommen
die darin eingetragenen Varianten FCM. Einrichten, die Datei für Tests austauschen
(`MESHUP_GOOGLE_SERVICES_JSON`) und FCM per adb nachstellen:
[Push und Hintergrund](push-und-hintergrund.md#fcm-einrichten-eigenes-firebase-projekt).

## Tests

- **App:** `./gradlew :app:testDebugUnitTest` – Unit-Tests (Noise-Vektoren, Protokoll, NFC-Tag,
  ADPCM, Videostufen, Backup-Format, Funk, Notruf …)
- **Desktop:** `cd desktop && npm ci && npm test`, siehe
  [desktop/README.md](../desktop/README.md#tests-und-werkzeuge)
- **Mesh-Node:** Einige Tests der App und des Computers sprechen mit einem echten Node. `tools/mesh-node.sh` holt dafür den
  Nightly-Build nach `build/mesh-node`; liegt das gebaute Repo meshup_node daneben, nehmen sie das. Ohne Node überspringt die
  App den Test, am Computer schlägt er fehl. Eigene Tests des Nodes und des Gateways:
  [meshup_node](https://git.3dns.eu/dom1nic/meshup_node)
- **Gemeinsame Vektoren:** `vectors/` hält fest, wie die App ihre Formate schreibt; Gateway und iOS-Kern prüfen dagegen. Hat sich
  ein Format gewollt geändert: `vectors/write.sh`, dann die Dateien dort übernehmen (`meshup_node/gateway/test/vectors`,
  in meshup_ios `tools/shared.sh`)
- **Landingpage:** eigenes Repo, siehe
  [meshup_landing](https://git.3dns.eu/dom1nic/meshup_landing/src/branch/main/README.md#ansehen-und-prüfen)

Die Nightly der App baut ohne Unit-Tests (schneller) – sie laufen vor jedem Push lokal. Der Desktop-Client
baut nur, wenn seine Tests durchlaufen (dauert wenige Sekunden).

## Testen mit zwei Instanzen

`app-debug.apk` und `app-peer.apk` lassen sich auf demselben Gerät/Emulator
installieren. Beide finden sich per mDNS im selben Netz und verbinden sich automatisch.
Für eine dritte Instanz – etwa ein Gegenüber zu einem Konto auf debug und peer (Mehrgeräte) –
gibt es die Testvariante `peer2` (`app-peer2.apk`, „MeshUp C“, `eu.threedns.meshup.peer2`).
Debug-Builds schreiben die eigene Kontaktkarte ins Log (`adb logcat -s MeshUp`), z. B.
zum Hinzufügen per `adb shell am start -d "meshup://add?…"`.

„Kontakte finden“ lässt sich mit einem lokalen Mesh-Node ausprobieren:
`tools/mesh-node.sh && build/mesh-node/meshup-node --port 47581 --data /tmp/meshup-node`, dann in beiden Instanzen unter
Einstellungen > Verbindungen `10.0.2.2:47581` als Mesh-Node eintragen (Emulator → Rechner). Die
SIM des Emulators hat die Nummer `+1 555 521 <Konsolen-Port>`; Adressbuch-Einträge lassen sich
mit der Kontakte-App oder per `adb shell content insert --uri content://com.android.contacts/…`
anlegen. `adb logcat -s Discovery` zeigt, wie lange die Prüfsummen gedauert haben.

Teilen an MeshUp lässt sich ohne andere App ausprobieren, etwa mit
`adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "Hallo"`
oder mit einem Bild aus dem Medienspeicher (`--eu android.intent.extra.STREAM content://media/…`
und `-t image/jpeg`). Die App-Shortcuts zeigt `adb shell cmd shortcut get-shortcuts --user 0 eu.threedns.meshup.debug`.

## Demodaten und Bildschirmfotos

Debug-Builds (nicht Release/Nightly) legen auf Wunsch Demodaten für Bildschirmfotos an – erfundene Kontakte mit
zufällig aussehenden, aber festen Schlüsseln, Gruppen, Verläufe über mehrere Tage (zugestellt/gelesen samt
Zustellweg), selbst gemalte Fotos und Profilbilder, Sprachnachrichten, Reaktionen, Umfrage, Visitenkarte, Standorte,
Status (auch ein Video mit Ton) und Anrufliste, auf Deutsch oder Englisch. Alles geht über die DAOs der App, gesendet
wird nichts; ein neuer Lauf ersetzt die Demodaten des letzten, andere Chats bleiben
(`app/src/debug/java/eu/threedns/meshup/demo/`):

```bash
D="-a eu.threedns.meshup.DEBUG_DEMO -p eu.threedns.meshup.debug -f 0x20"
adb shell am broadcast $D --es lang de --es theme dark   # bzw. lang en, theme light/system
adb shell am broadcast $D --es cmd format --es lang de   # dazu eine Nachricht mit allen Formaten bei Lena
adb shell am broadcast $D --es cmd voice --es lang de    # dazu Sprachnachrichten in allen Zuständen (abspielbar)
adb shell am broadcast $D --es cmd stories-light --es lang de  # dazu Status auf Hellem (weißes Foto und Video, Textstatus auf Weiß/Gelb/Hellgrau, eigene mit Aufrufen)
adb shell am broadcast $D --es cmd clear                 # Demodaten entfernen
```

Die Bildschirmfotos für die Landingpage (meshup_landing, `assets/screens/`) entstehen mit drei Werkzeugen:
`tools/screens-android.sh -s emulator-5660 -o <ordner>` stellt einen laufenden Emulator ein (1080×2340, 420 dpi,
Uhr 09:41, Demo-Modus der Statusleiste, keine Animationen), installiert `app-debug.apk` und `app-peer.apk` und
fotografiert alle Szenen in beiden Sprachen – im Videoanruf ist die zweite Instanz auf einem zweiten Display das
Gegenüber, mit der virtuellen Szene der Rückkamera (Emulator mit `-camera-back virtualscene` starten); danach setzt
es den Emulator zurück. `node desktop/tools/screens.js --out <ordner>` macht dasselbe für MeshUp am Computer
(unsichtbar, eigener Datenordner, simuliertes Handy mit denselben Demodaten, 1440×900 bei doppelter Pixeldichte).
`tools/screens-pack.py <ordner>` macht aus den PNGs WebP-Dateien unter 250 KB und schreibt `screens.json`
(Datei, Gerät, Szene, Design, Sprache, Größe, Alternativtexte, Quellen).
