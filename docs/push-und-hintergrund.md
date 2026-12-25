# Push und Hintergrund

Wie MeshUp im Hintergrund erreichbar bleibt, ohne dauernd zu laufen: Weckruf per UnifiedPush oder
Firebase Cloud Messaging (FCM), der Vordergrunddienst als Rückfall und was die Akku-Optimierung damit
zu tun hat – dazu, wie man FCM mit einem eigenen Firebase-Projekt einrichtet. Zurück zur
[README](../README.md).

**Inhalt:** [So bleibt MeshUp erreichbar](#so-bleibt-meshup-erreichbar) ·
[Der Weckruf technisch](#der-weckruf-technisch) ·
[FCM einrichten (eigenes Firebase-Projekt)](#fcm-einrichten-eigenes-firebase-projekt) · [Grenzen](#grenzen)

## So bleibt MeshUp erreichbar

- **Push statt Dauer-Dienst** (UnifiedPush, z. B. mit der App ntfy und dem Server
  `https://push-gateway.messenger.3dns.eu`): Im Hintergrund schläft MeshUp; wer einem
  schlafenden Kontakt schreibt oder ihn anruft, schickt an dessen Push-Adresse einen
  inhaltslosen Weckruf, das Gerät verbindet sich kurz und holt alles ab. Ohne ntfy auf Wunsch
  über **Firebase Cloud Messaging** (Einwilligung in der Einrichtung bzw. per Karte in der
  Chatliste, abschaltbar; nur mit Google-Play-Diensten oder microG – ohne läuft MeshUp wie
  bisher). Ohne Internet oder Mesh-Node weckt kein Push: dann läuft der Vordergrunddienst ganz
  normal weiter, bis beides 45 s stabil da ist. Ganz ohne Push läuft wie bisher ein
  Vordergrunddienst; Anrufe und Live-Standort behalten ihren eigenen Dienst
  ([Einrichtung FCM](#fcm-einrichten-eigenes-firebase-projekt))
- **Zwei unabhängige Schalter** (Einstellungen > Verbindungen): „Dauerhaft verbunden“ ist der
  Vordergrunddienst (ohne Push immer, mit Push nur ohne Internet bzw. Mesh-Node), „Per Push
  wecken“ verteilt die Push-Adresse und weckt auch ohne ihn – dann gibt es ohne Netz keinen
  Dauer-Dienst, nur einen Hinweis. Beides aus: im Hintergrund nichts
- **Dienst-Benachrichtigung ab Android 13 unnötig:** Android zeigt den laufenden Dienst unter
  „Aktive Apps“ in den Schnelleinstellungen; die Benachrichtigung ist ruhig, wegwischbar und
  mit einem Tipp ausschaltbar („Ausblenden“ bzw. Einstellungen > Verbindungen) – von selbst
  ausblenden darf eine App sie nicht. Ist „Dauerhaft verbunden“ an, aber die Akku-Optimierung
  wieder aktiv, sagt die Benachrichtigung das (eigener Kanal, „Akku-Optimierung ausschalten“),
  und beim nächsten Öffnen fragt MeshUp einmal nach: ausschalten (System-Dialog), stattdessen
  Push oder später
- **Warum ist MeshUp gerade wach?** Einstellungen > Verbindungen > „Im Hintergrund wach“ nennt den
  Grund im Klartext, mit Restzeit – etwa „Wartet auf deinen Computer „Linux“ (noch 12 min)“,
  „Schonfrist nach Weckruf (noch 40 s)“, „Wartet, dass Anna die Nachricht abholt“ oder „Kein
  Internet“. Unter „Details“ stehen die letzten zehn Wach-Phasen mit Uhrzeit, Auslöser (Weckruf per
  Push, Computer, Neustart durch Android, Wecker, Prüfung im Schlaf, App geöffnet …), Dauer und dem,
  was am längsten wach hielt – nur auf dem Handy gespeichert, ohne Inhalte
- **Kurz wach nach dem Wecken eines Kontakts:** Ohne Postfach wartet MeshUp nach einem Weckruf an
  einen Kontakt 90 s, bis er abgeholt hat. Nur für Inhalte: Wartet bloß eine Lese- oder
  Zustellbestätigung (auch „Abgespielt“), weckt MeshUp niemanden und bleibt nicht wach – sie geht
  beim nächsten Kontakt mit
- **Postfach auf dem Mesh-Node:** Kommt der Kontakt nicht binnen einer Minute (oder schläft MeshUp
  gleich ein), legt MeshUp die Nachricht verschlüsselt im Postfach seines Mesh-Nodes ab. Ab dann
  weckt **der Node** ihn – sofort, dann nach 2, 10 und 30 Minuten, 2, 6 und alle 12 Stunden, bis er
  abgeholt hat –, und die eigene App weckt nicht mehr und bleibt nicht wach. Dafür bekommt der
  eigene Node die eigene Push-Adresse (nur, wenn er dorthin wecken darf, etwa ntfy auf
  `push-gateway.messenger.3dns.eu` oder FCM über den Node). Umgekehrt holt MeshUp nach jedem Weckruf
  und beim Verbinden mit dem eigenen Node ab, was dort liegt. Einzelheiten unter
  [So funktioniert es](so-funktioniert-es.md#postfach-auf-dem-mesh-node)

## Der Weckruf technisch

Die Push-Adresse bekommen nur Kontakte, im verschlüsselten Profil; der Weckruf trägt weder Inhalt
noch Absender. Danach verbindet sich das Gerät ganz normal über WLAN, Bluetooth oder einen Mesh-Node
und holt ab, was wartet. Die Einzelheiten stehen in der Zeile „Push“ unter
[So funktioniert es](so-funktioniert-es.md#verzeichnis-und-push); einen Weckruf per FCM reicht der
Mesh-Node an Google weiter ([meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md#fcm-weckrufe)).

Wie das Handy die Verbindung zu MeshUp am Computer hält – mit und ohne Push –, steht unter
[Am Computer](funktionen.md#am-computer-meshup-desktop).

## FCM einrichten (eigenes Firebase-Projekt)

Für Geräte ohne ntfy weckt MeshUp auf Wunsch über FCM. Den Weckruf an Google schickt der eigene
Mesh-Node (`mesh-node1.3xd.eu`, siehe [meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md#fcm-weckrufe)); die App
meldet dafür die Adresse `https://mesh-node1.3xd.eu/fcm/<FCM-Token>`. Einrichten:

1. In der [Firebase-Konsole](https://console.firebase.google.com) ein Projekt anlegen (Analytics
   nicht nötig) und Android-Apps hinzufügen: **`eu.threedns.meshup`** (Release, Nightly),
   **`eu.threedns.meshup.debug`** (Debug) und **`eu.threedns.meshup.peer`** (Test-Instanz „MeshUp B“).
   Fehlt eine davon, hat diese Variante kein FCM. Unter Projekteinstellungen >
   Cloud Messaging muss die „Firebase Cloud Messaging API (V1)“ aktiv sein (bei neuen Projekten
   Standard).
2. `google-services.json` herunterladen (nachdem alle Apps angelegt sind, enthält sie alle) und
   als **`app/google-services.json`** ablegen und committen – sie ist kein Geheimnis: Firebase
   beschreibt die Werte als öffentliche Kennungen, sie stehen ohnehin in jeder APK, und die
   Nightly-CI baut so ohne weiteres Secret. Optional den API-Schlüssel in der Google-Cloud-Konsole
   auf die beiden Paketnamen und die Signaturzertifikate beschränken.
3. Projekteinstellungen > Dienstkonten > „Neuen privaten Schlüssel generieren“: Diese JSON ist
   geheim – **nie committen**. Auf dem Host des Mesh-Nodes (messenger) als `/etc/credstore/meshup-fcm.json`
   (root, 0600) ablegen, den Node aktualisieren und auf dem Router die Caddy-Route einrichten
   ([Schritte](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md#einrichten-node-auf-messenger-caddy-auf-dem-router)).
4. Ohne diese Dateien: Der Build läuft für alle Varianten (das Google-Services-Plugin wird nicht
   genutzt; die App liest die JSON selbst). Fehlt die Datei oder darin der Paketname einer Variante,
   gibt es dort kein FCM – keine Frage, kein Schalter; der Node antwortet mit 503. Ohne
   Google-Play-Dienste fragt die App ebenfalls nicht und zeigt den Schalter ausgegraut.

Zum Testen geht auch eine andere Datei: `MESHUP_GOOGLE_SERVICES_JSON=<pfad> ./gradlew assembleDebug`.
Debug-Builds stellen FCM ohne Firebase-Projekt per adb nach (Token, Weckruf), siehe
`app/src/debug/java/eu/threedns/meshup/push/FcmDebugReceiver.kt`.

## Grenzen

Was Mesh-Node und Push-Dienst dabei sehen und warum MeshUp im Schlaf ein wegfallendes Netz erst
verzögert bemerkt, steht unter [Grenzen und Hinweise](grenzen.md) („Mesh-Nodes und Push“, „Push im
Schlaf ohne Netz“).
