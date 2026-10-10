# So funktioniert es

Die Technik hinter MeshUp: Schlüssel und Verschlüsselung, Transporte, Mesh-Weiterleitung und die
Wege, auf denen eine Nachricht ankommt. Was die App damit anfängt, steht unter
[Funktionen](funktionen.md); zurück zur [README](../README.md).

**Inhalt:** [Zustellwege](#zustellwege) · [Schlüssel und Verschlüsselung](#schlüssel-und-verschlüsselung) ·
[Transporte](#transporte) · [Mesh-Weiterleitung](#mesh-weiterleitung) ·
[Verzeichnis und Push](#verzeichnis-und-push) · [Funkgerät und Notruf](#funkgerät-und-notruf) ·
[Mehrere Geräte](#mehrere-geräte) · [Abwärtskompatibilität](#abwärtskompatibilität)

## Zustellwege

Es gibt keinen Server, der Nachrichten annimmt. Eine Nachricht erreicht ihren Empfänger auf einem
dieser Wege:

- **direkt über WLAN** – Geräte im selben Netz finden sich per mDNS und verbinden sich über TCP
- **direkt über Bluetooth LE** – auch ganz ohne Netz
- **über andere MeshUp-Geräte** (Mesh, Store-and-forward) – sie bewahren verschlüsselte Umschläge auf
  und reichen sie weiter, bis der Empfänger sie quittiert
- **über feste Adressen** (host:port), etwa in einem VPN
- **über einen Mesh-Node** im Internet (auch über verschiedene: die App geht bei Bedarf als Gast an den
  Node des anderen) – er vermittelt nur einen Tunnel zwischen zwei Geräten, die
  gerade online sind, und bewahrt nichts auf

Auf jedem Weg laufen dieselbe Noise-Verbindung und dieselben Ende-zu-Ende-verschlüsselten Umschläge.
Schläft das Gerät des Empfängers, weckt es ein inhaltsloser Push
([Push und Hintergrund](push-und-hintergrund.md)). Welcher Weg genommen wurde, zeigt die
Nachrichteninfo, warum eine Nachricht noch unterwegs ist, die Uhr an der Blase
(siehe [Netz](funktionen.md#netz)).

## Schlüssel und Verschlüsselung

| Schicht | Umsetzung |
|---|---|
| Identität | X25519-Schlüsselpaar, privater Schlüssel per Android-Keystore (AES-GCM) verschlüsselt |
| Verbindung | Noise_XX_25519_ChaChaPoly_SHA256 über jeden Bytestrom; beide Seiten authentifiziert |
| Nachrichten | Umschläge mit Noise_X an den Empfängerschlüssel; Weiterleitende sehen nur ID, Empfänger-Tag, Quittungs-Hash, Ablaufzeit; Inhalt auf 128 Byte aufgefüllt |
| Zustellung | Quittungsgeheimnis (aus dem DH des Umschlags) beweist Zustellung; Weiterleitende verwerfen den Umschlag erst nach gültiger Quittung |
| Dateien | ChaCha20-Poly1305 je Block, SHA-256 je verschlüsseltem Block im Manifest; Manifest geht per Umschlag |
| Backup | Argon2id (64 MiB, 3 Durchläufe, Salz je Passwort) → X25519-Backup-Schlüssel; je Datei ephemerer X25519-Schlüssel, HKDF-SHA256 → Kopf- und Datenschlüssel; Kopf mit HMAC-SHA256, Inhalt (ZIP) in Stücken zu 64 KiB mit ChaCha20-Poly1305, Zähler-Nonce, letztes Stück markiert – falsches Passwort, Manipulation, Vertauschen und Abschneiden fallen auf. Format in `backup/BackupFormat.kt` |

Die Noise-Implementierung ist gegen die offiziellen
[cacophony](https://github.com/haskell-cryptography/cacophony)-Testvektoren geprüft.

## Transporte

| Schicht | Umsetzung |
|---|---|
| WLAN | mDNS/DNS-SD `_meshup._tcp` + TCP (Port 47474) |
| Bluetooth | BLE-Advertising (Service-UUID + Kurz-ID + PSM) und unsichere L2CAP-Kanäle (ab Android 10) |
| Mesh-Node | Steuerverbindung mit Noise_XX (Port 47480); Erreichbarkeit nur bei gegenseitigem Beobachten; Tunnel per Einmal-Token, darin die normale Geräteverbindung |
| Verschiedene Nodes | Nodes kennen einander nicht – die Apps tauschen ihre aus: Kontaktkarte (`meshup://add?…&r=<Nodes>`), Profil (`nodes`), Hinweis an Kontakte bei Änderung (`Payload.Nodes`, ohne Weckruf), Gruppenstand (`GroupMember.nodes`, nie für anonyme Mitglieder); höchstens 3 je Gegenüber. Teilt die App keinen Node mit einem Gegenüber, das gerade gebraucht wird (Anruf, offener Chat, wartende Nachricht, frisch geweckt), verbindet sie sich als Gast mit seinem und beobachtet dort nur diese Schlüssel; ohne Bedarf endet die Gastverbindung nach 90 s (`mesh/NodeHints.kt`) |

## Mesh-Weiterleitung

| Schicht | Umsetzung |
|---|---|
| Mesh | Inventar-Abgleich (INV/WANT/ENV), Quittungen (DONE) laufen durchs Netz zurück; Umschläge 14 Tage gültig, max. 12 Sprünge, Weiterleitungs-Speicher begrenzt; kam ein Umschlag weitergereicht an, meldet der Empfänger den Weg (Inhalt `route`: Umschlag-ID, letzte Strecke, Sprünge im Kopf) – der Absender zieht den zufälligen Startwert ab |

Umschlag-IDs sind aus dem Inhalt abgeleitet (Empfänger-Tag, Quittungs-Hash, Zeiten,
Ephemeral-Schlüssel); Weiterleitende verwerfen Umschläge mit falscher ID. So kann niemand
einen fremden Umschlag mit gleicher ID vorwegnehmen und per eigener Quittung zensieren.
Eigene Umschläge starten mit zufälligem Hop-Zähler, Quittungen für Pseudonyme gehen
verzögert raus. Jede Verbindung hat eine begrenzte Warteschlange; große Inhalte werden
erst beim Senden geladen.

## Verzeichnis und Push

| Schicht | Umsetzung |
|---|---|
| Verzeichnis | Nummer (E.164) bzw. E-Mail als Argon2id-Prüfsumme (8 MiB, 2 Durchläufe, festes Salz `MeshUp-directory/v1`), an den angemeldeten Schlüssel gebunden; wer zuerst einträgt, behält die Kennung, solange er erneuert (30 Tage); der Node speichert nur HMACs mit eigenem Geheimnis und begrenzt Abfragen je Schlüssel und Adresse |
| Push | Adresse (UnifiedPush bzw. `https://mesh-node1.3xd.eu/fcm/<FCM-Token>`) nur im verschlüsselten Profil an Kontakte; Weckruf ohne Inhalt und Absender (bei FCM eine Daten-Nachricht `{t:"wake"}` über den Mesh-Node); danach Verbindung über WLAN, Bluetooth oder Mesh-Node |

Mehr zum Verzeichnis in [relay/README.md](../relay/README.md#verzeichnis-kontakte-finden), zu Push unter
[Push und Hintergrund](push-und-hintergrund.md).

## Funkgerät und Notruf

| Schicht | Umsetzung |
|---|---|
| Funkgerät | Frames RADIO_SIGNAL (TALK/END, Vorrang wie Anruf-Signale) und RADIO_AUDIO (`txId \| seq \| ADPCM`, Vorrang wie Anrufton) über direkte Verbindungen; danach die Aufnahme als Opus-Sprachnachricht mit Funk-Kennzeichen |
| Notruf | An Notfallkontakte als Inhalt `sos` im Umschlag; an Geräte in der Nähe als Frame SOS: Stand mit ID und Zähler, mit dem Identitätsschlüssel per XEdDSA signiert (nur die Hop-Zahl nicht), höchstens 8 Sprünge, je Verbindung und je Absender begrenzt |

## Mehrere Geräte

Konto und Geräteliste, Koppeln, Abgleich zwischen den eigenen Geräten und Anrufe auf mehreren
Geräten (Vorschau) beschreibt [Mehrere Geräte](mehrgeraete.md).

## Abwärtskompatibilität

Neue Frame-Typen und Inhalte sind abwärtskompatibel: Ältere Versionen ignorieren unbekannte
Frames, ohne die Verbindung zu trennen, und verwerfen unbekannte Inhalte (der Umschlag wird
trotzdem quittiert); neue Felder haben Standardwerte und werden von älteren Versionen überlesen.
