# So funktioniert es

Die Technik hinter MeshUp: Schlüssel und Verschlüsselung, Transporte, Mesh-Weiterleitung und die
Wege, auf denen eine Nachricht ankommt. Was die App damit anfängt, steht unter
[Funktionen](funktionen.md); zurück zur [README](../README.md).

**Inhalt:** [Zustellwege](#zustellwege) · [Schlüssel und Verschlüsselung](#schlüssel-und-verschlüsselung) ·
[Transporte](#transporte) · [Mesh-Weiterleitung](#mesh-weiterleitung) ·
[Postfach auf dem Mesh-Node](#postfach-auf-dem-mesh-node) ·
[Verzeichnis und Push](#verzeichnis-und-push) · [Funkgerät und Notruf](#funkgerät-und-notruf) ·
[Gruppenstand](#gruppenstand) · [Mehrere Geräte](#mehrere-geräte) · [Abwärtskompatibilität](#abwärtskompatibilität)

## Zustellwege

Es gibt keinen Server, der Nachrichten annimmt. Eine Nachricht erreicht ihren Empfänger auf einem
dieser Wege:

- **direkt über WLAN** – Geräte im selben Netz finden sich per mDNS und verbinden sich über TCP
- **direkt über Bluetooth LE** – auch ganz ohne Netz
- **über andere MeshUp-Geräte** (Mesh, Store-and-forward) – sie bewahren verschlüsselte Umschläge auf
  und reichen sie weiter, bis der Empfänger sie quittiert
- **über feste Adressen** (host:port), etwa in einem VPN
- **über einen Mesh-Node** im Internet (auch über verschiedene: die App geht bei Bedarf als Gast an den
  Node des anderen) – er vermittelt einen Tunnel zwischen zwei Geräten, die gerade online sind
- **über das Postfach eines Mesh-Nodes** – ist der Empfänger nicht erreichbar, legt der Absender den
  verschlüsselten Umschlag beim Node des Empfängers ab, und der holt ihn beim nächsten Verbinden ab
  ([Postfach auf dem Mesh-Node](#postfach-auf-dem-mesh-node))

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
| Mesh-Node | Steuerverbindung mit Noise_XX (Port 47480); Erreichbarkeit nur bei gegenseitigem Beobachten; Tunnel per Einmal-Token, darin die normale Geräteverbindung. Mit „gate“ meldet der Node einen Tunnel erst, wenn das Ziel zusagt (seine Datenverbindung öffnet) – lehnt es ab (blockiert) oder schweigt es, hört der Anfragende „unavailable“ wie für ein Gerät, das nicht da ist, zeitlich nicht zu unterscheiden |
| Verschiedene Nodes | Nodes kennen einander nicht – die Apps tauschen ihre aus: Kontaktkarte (`meshup://add?…&r=<Nodes>`), Profil (`nodes`), Hinweis an Kontakte bei Änderung (`Payload.Nodes`, ohne Weckruf), Gruppenstand (`GroupMember.nodes`, nie für anonyme Mitglieder); höchstens 3 je Gegenüber. Teilt die App keinen Node mit einem Gegenüber, das gerade gebraucht wird (Anruf, offener Chat, wartende Nachricht, frisch geweckt), verbindet sie sich als Gast mit seinem und beobachtet dort nur diese Schlüssel; ohne Bedarf endet die Gastverbindung nach 90 s (`mesh/NodeHints.kt`) |

## Mesh-Weiterleitung

| Schicht | Umsetzung |
|---|---|
| Mesh | Inventar-Abgleich (INV/WANT/ENV), Quittungen (DONE) laufen durchs Netz zurück; Umschläge 14 Tage gültig, max. 12 Sprünge, Weiterleitungs-Speicher begrenzt; kam ein Umschlag weitergereicht an, meldet der Empfänger den Weg (Inhalt `route`: Umschlag-ID, letzte Strecke, Sprünge im Kopf) – der Absender zieht den zufälligen Startwert ab |
| Über den Mesh-Node | Tunnel tragen nur, was das Gegenüber öffnen kann: An das Gerät Adressiertes direkt, im Inventar nur eigene Umschläge an Pseudonyme (an eigene Geräte alles Eigene) – sonst wüchse es bei Gruppennachrichten mit N² (`mesh/InventoryRules.kt`). Wer Pseudonyme hat, holt zur Tarnung alles Angebotene an Pseudonyme, nach einer einheitlichen Regel: Größen nennt der Anbietende vorher (Frame `INVENTORY_SIZES`), im Mobilfunk nur bis 16 KB (ohne Größe höchstens 4 zufällige), je Tag höchstens 4 MB fremde Daten im Mobilfunk bzw. 64 MB im WLAN (`mesh/CoverRules.kt`); in der Nähe wie bisher alles |

Umschlag-IDs sind aus dem Inhalt abgeleitet (Empfänger-Tag, Quittungs-Hash, Zeiten,
Ephemeral-Schlüssel); Weiterleitende verwerfen Umschläge mit falscher ID. So kann niemand
einen fremden Umschlag mit gleicher ID vorwegnehmen und per eigener Quittung zensieren.
Eigene Umschläge starten mit zufälligem Hop-Zähler, Quittungen für Pseudonyme gehen
verzögert raus. Jede Verbindung hat eine begrenzte Warteschlange; große Inhalte werden
erst beim Senden geladen.

## Postfach auf dem Mesh-Node

Ohne Postfach wartet eine Nachricht an ein schlafendes oder ausgeschaltetes Handy beim Absender, bis
beide zugleich erreichbar sind. Mit Postfach (in der App Standard, auf dem Node Sache des Betreibers,
`--mailbox on`) legt der Absender Umschläge, die er nicht zustellen kann, beim Node des Empfängers ab
(`mesh/Mailbox.kt`, `meshup_node/internal/mailbox`):

| Schicht | Umsetzung |
|---|---|
| Einrichten | Jedes Gerät richtet beim Verbinden mit einem eigenen Node, der `mbox` anbietet, ein Postfach ein: Kennung und Postfach-Schlüssel per HMAC-SHA256 aus einem Geheimnis des Geräts und dem Schlüssel des Nodes (je Node verschieden, ohne Bezug zum eigenen Schlüssel), dazu die eigene Push-Adresse (nur, wenn der Node dorthin wecken darf) und die Labels blockierter Kontakte |
| Ablage-Token | Kontakte bekommen im Profil bzw. Node-Hinweis (`Payload.Profile.mailboxes`, `Payload.Nodes.mailboxes`, nur Ende-zu-Ende-verschlüsselt) je Postfach Node, Kennung, ein Label nur für sie und das Token HMAC(Postfach-Schlüssel, Label); der Node prüft es, ohne die Kontakte zu kennen. Blockieren sperrt das Label, ein neuer Schlüssel alle |
| Ablegen | Eigene Umschläge an ein nicht verbundenes Gerät, eine Sekunde nach dem Absenden (Bestätigungen: drei Minuten), und alles Wartende, bevor die App einschläft – an einem verbundenen Node (eigener oder Gast-Node), der das Postfach des Geräts hat. Je Gerät des Empfängerkontos ein Umschlag (wie der Fan-out sonst auch), nie Status, nie von Pseudonymen, jeder höchstens einmal (`envelopes.mailbox`). Abgelegt = ✓, Zustellweg „im Postfach des Mesh-Nodes abgelegt“ |
| Sammel-Ablage | Geht derselbe Inhalt an mehrere Geräte (Gruppe, Ankündigung, Gruppen- und Community-Stand) und kann der Node es (`fan`), legt die App für alle nicht verbundenen Geräte, deren Postfach-Hinweis es erlaubt (`MailboxHint.shared`), **eine** Ablage je Node ab – sofort: den Inhalt einmal als Blob (ChaCha20-Poly1305, Schlüssel nur für diese Nachricht, ID = SHA-256 des Blobs) und je Gerät einen kleinen gewöhnlichen Umschlag mit `Payload.Shared` (Blob-ID, Schlüssel, Größe, ID und Quittungsgeheimnis des gewöhnlichen Umschlags, der im Postausgang bleibt). Der Empfänger prüft und öffnet den Blob, verarbeitet den Inhalt wie vom Absender und meldet den gewöhnlichen Umschlag als zugestellt (Zustellweg samt Quittung). Danach geht der gewöhnliche 10 min nicht über Tunnel. Ältere Apps und Nodes: einzeln wie bisher. Mitglieder nennen den Admins ihrer Gruppen einmal ihr Postfach (`Payload.Nodes`). Mehr im [Plan](plan-sender-keys.md#umsetzung-stand-2026-11-09) |
| Wecken | Der Node weckt den Empfänger über dessen Push-Adresse (sofort, dann mit wachsenden Abständen); die App des Absenders weckt danach nicht mehr und bleibt dafür nicht wach. Kann der Node nicht wecken, sagt er das – dann weckt der Absender wie bisher |
| Abholen | Beim Verbinden mit dem eigenen Node, wenn der Node „neu“ meldet, und nach einem Weckruf: in Runden abholen, wie direkt empfangene Umschläge öffnen und verarbeiten, bestätigen – der Node löscht sofort. Doppeltes (auch direkt angekommen) verwirft der Empfänger über die Umschlag-ID; bei einer Sammel-Ablage kommt der Blob mit dem Eintrag |
| Quittung | Der Empfänger meldet den Zustellweg (`Payload.Route`, Weg „Postfach“) samt Quittungsgeheimnis zurück; der Absender verwirft den Umschlag damit wie nach DONE (✓✓) – die Meldung reist wie jede Bestätigung, notfalls über sein Postfach |
| Zuletzt online | Direkt geht „zuletzt online“ nur über eine Verbindung (zu Beginn jeder Verbindung, `PresenceSignal`). Schlafen beide Apps (Push), verbinden sie sich aber erst, wenn eine Nachricht wartet. Deshalb legt die App beim Schließen einen kleinen Hinweis (`Payload.LastSeen`, `data/SeenNotes.kt`) in die Postfächer der gespeicherten Kontakte und der Gegenüber der letzten Einzelchats (höchstens 50, die ihn sehen dürfen, frühestens alle 2 Minuten; Nachrichten werden vorher abgelegt) – ohne Weckruf, ohne Tunnel, mit Platz `seen`: Am Node ersetzt der neue den alten. Der Empfänger übernimmt ihn beim nächsten Öffnen (die App holt ihr Postfach bei jedem Verbinden mit dem Node ab), nur nach vorn. Wer es nicht mehr sehen darf, bekommt einmal „nicht mehr sichtbar“ |

Ältere Apps kennen die Felder nicht und überlesen sie; sie legen nichts ab und bekommen nichts ins
Postfach. Ältere Nodes nennen `mbox` nicht – dann tut die App dort nichts. Ein neues Hello-Bit braucht es
nicht: Wer Postfach-Hinweise schickt, kann sie auch nutzen.

## Verzeichnis und Push

| Schicht | Umsetzung |
|---|---|
| Verzeichnis | Nummer (E.164) bzw. E-Mail als Argon2id-Prüfsumme (8 MiB, 2 Durchläufe, festes Salz `MeshUp-directory/v1`), an den angemeldeten Schlüssel gebunden; wer zuerst einträgt, behält die Kennung, solange er erneuert (30 Tage); der Node speichert nur HMACs mit eigenem Geheimnis und begrenzt Abfragen je Schlüssel und Adresse |
| Push | Adresse (UnifiedPush bzw. `https://mesh-node1.3xd.eu/fcm/<FCM-Token>`) nur im verschlüsselten Profil an Kontakte; Weckruf ohne Inhalt und Absender (bei FCM eine Daten-Nachricht `{t:"wake"}` über den Mesh-Node); danach Verbindung über WLAN, Bluetooth oder Mesh-Node |

Mehr zum Verzeichnis in [meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md#verzeichnis-kontakte-finden), zu Push unter
[Push und Hintergrund](push-und-hintergrund.md).

## Funkgerät und Notruf

| Schicht | Umsetzung |
|---|---|
| Funkgerät | Frames RADIO_SIGNAL (TALK/END, Vorrang wie Anruf-Signale) und RADIO_AUDIO (`txId \| seq \| ADPCM`, Vorrang wie Anrufton) über direkte Verbindungen; danach die Aufnahme als Opus-Sprachnachricht mit Funk-Kennzeichen |
| Notruf | An Notfallkontakte als Inhalt `sos` im Umschlag; an Geräte in der Nähe als Frame SOS: Stand mit ID und Zähler, mit dem Identitätsschlüssel per XEdDSA signiert (nur die Hop-Zahl nicht), höchstens 8 Sprünge, je Verbindung und je Absender begrenzt |

## Gruppenstand

Eine Gruppe hat keinen Server: Jeder Admin schickt den vollständigen Stand (Name, Bild, Mitglieder,
Admins, Sperren, Version) an alle Mitglieder. Damit niemand außer Admins ihn fälschen kann – auch
nicht gegenüber jemandem, der die Gruppe noch gar nicht kennt –, sind Stände neuer Gruppen signiert
(`groups/GroupAuth.kt`, Format in `mesh/protocol/GroupState.kt`):

| Schicht | Umsetzung |
|---|---|
| Gruppen-ID | bindet den Gründer: SHA-256(`MeshUp-group-id/1` ‖ Konto des Gründers ‖ 16 Byte Zufall), die ersten 16 Byte als UUID Version 8 – für ältere Versionen eine gewöhnliche UUID; ältere Gruppen (Version 4) bleiben unsigniert |
| Stand | XEdDSA des Admins über `MeshUp-group-state/1` ‖ kanonisches CBOR des Stands samt Admin (Listen nach Schlüssel sortiert, ohne Einladungsgeheimnis und Bild-Bytes – die Bilder über ihre Prüfsumme) |
| Admin-Nachweis | Ernennungen XEdDSA(`MeshUp-group-admin/1` ‖ ID ‖ Admin ‖ Ernennender), eine Kette bis zum Gründer; jeder Stand bringt sie für alle seine Admins mit, fehlt einem eine, ernennt ihn der Signierende |
| Mehrere Geräte | ein Zweitgerät signiert mit seinem Geräteschlüssel und legt die vom Konto signierte Geräteliste bei (hier als widerrufen bekannte Geräte zählen nicht); das Hauptgerät ersetzt solche Ernennungen später durch eigene. Pseudonyme signieren mit ihrem eigenen Schlüssel, ohne Geräteliste |
| Format 2 | Beschreibung, „nur Admins senden“ und Community der Gruppe: zweite Signatur über `MeshUp-group-state/2` ‖ Stand samt der neuen Felder; die erste (Format 1) bleibt, damit ältere Versionen den Stand weiter annehmen |
| Format 3 | Gruppenanrufe ein/aus (`calls`): dritte Signatur über `MeshUp-group-state/3` ‖ Stand samt aller Felder; die ersten beiden bleiben, damit ältere Versionen den Stand weiter annehmen |
| Communitys | eigener signierter Stand (`MeshUp-community-state/1`, Ernennungen `MeshUp-community-admin/1`, ID aus `MeshUp-community-id/1`) mit Ankündigungsgruppe und Gruppen – [MeshUp-Communitys](communities-meshup.md) |

Angenommen wird ein Stand in einer neuen Gruppe nur mit gültiger Signatur des Admins, der ihn auch
selbst zugestellt hat und darin Admin ist; wer die Gruppe noch nicht kennt, verlangt die Kette bis
zum Gründer, wer sie kennt, wie bisher, dass der Absender laut eigenem Stand Admin ist und die
Version neuer. Unsignierte Stände gelten dort nie. Schließt ein neuerer Stand den bisherigen aus
(jeder nennt einen Admin, den der andere nicht als Admin führt), bleibt die App beim bisherigen
und weist einmal darauf hin. Grenzen unter [Grenzen](grenzen.md).

## Mehrere Geräte

Konto und Geräteliste, Koppeln, Abgleich zwischen den eigenen Geräten und Anrufe auf mehreren
Geräten beschreibt [Mehrere Geräte](mehrgeraete.md).

## Abwärtskompatibilität

Neue Frame-Typen und Inhalte sind abwärtskompatibel: Ältere Versionen ignorieren unbekannte
Frames, ohne die Verbindung zu trennen, und verwerfen unbekannte Inhalte (der Umschlag wird
trotzdem quittiert); neue Felder haben Standardwerte und werden von älteren Versionen überlesen.
So auch die Signatur des Gruppenstands (`auth`): Ältere Versionen bleiben Mitglied neuer Gruppen,
ihre Änderungen als Admin übernehmen neuere dort aber nicht; dass ein Gerät signiert, sagt es im
Hello (`FEATURE_GROUP_SIGNATURES`). Communitys (`FEATURE_COMMUNITIES`): Ältere Versionen sehen
Ankündigungsgruppe und Gruppen einer Community als gewöhnliche Gruppen (Einzelheiten unter
[MeshUp-Communitys](communities-meshup.md#ältere-versionen)).
