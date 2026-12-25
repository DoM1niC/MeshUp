# MeshUp Mesh-Node

🇩🇪 Deutsch · [🇬🇧 English](README.en.md)

Verbindet MeshUp-Geräte über Netzgrenzen hinweg (Internet, Mobilfunk), wenn sie sich nicht
direkt per WLAN oder Bluetooth finden. Der Node vermittelt verschlüsselte Tunnel zwischen zwei
Geräten; darin läuft die normale Ende-zu-Ende-Verbindung der App. Kontakte oder Gerätelisten legt er
nicht ab, Nachrichten nur mit dem [Postfach](#postfach) – Ende-zu-Ende-verschlüsselt, bis zur Abholung.

**Was er speichert:** seinen eigenen Schlüssel (`identity.json`) und – nur wenn Nutzer es in der
App einschalten – das freiwillige [Verzeichnis](#verzeichnis-kontakte-finden) (`directory.json`):
Prüfsummen von Telefonnummern bzw. E-Mail-Adressen mit dem MeshUp-Schlüssel dazu, damit andere
ihre Kontakte aus dem Adressbuch finden. Wer das als Betreiber nicht möchte, startet den Node mit
`--directory off`; dann speichert er außer seinem Schlüssel nichts. Mit `--stats-port` kommt die
[öffentliche Statistik](#öffentliche-statistik) dazu (`stats.json`: nur Zähler), mit `--mailbox on` das
[Postfach](#postfach) (`mailbox/`: verschlüsselte Umschläge für gerade nicht erreichbare Empfänger, höchstens
einige Tage).

Standard-Node der App: `mesh-node1.3xd.eu:47480`.

Optional nimmt der Node außerdem [Weckrufe per Firebase Cloud Messaging](#fcm-weckrufe) an – für
Handys ohne UnifiedPush-Verteiler (ntfy). Dafür braucht er den Dienstkonto-Schlüssel eines eigenen
Firebase-Projekts; ohne ihn antwortet dieser Endpunkt 503, alles andere läuft wie gehabt.

Ebenfalls optional: ein [WebSocket-Zugang](#websocket-meshup-im-browser) für MeshUp im Browser
(`https://meshup.3xd.eu/web/`) samt [Weckrufen im Auftrag des Browsers](#weckrufe-für-den-browser).

## Betrieb

```bash
node src/index.js --port 47480 --host :: --name mesh-node1 --data ./data --status-port 47481
node src/index.js … --directory off   # ohne Verzeichnis
node src/index.js … --fcm-port 47482  # FCM-Weckrufe auf 127.0.0.1:47482 (siehe unten)
node src/index.js … --ws-port 47483 --fcm-hosts mesh-node1.3xd.eu --wake-hosts 3dns.eu,push-gateway.messenger.3dns.eu,ntfy.sh
                                      # WebSocket für den Browser auf 127.0.0.1:47483, Weckrufe für ihn
node src/index.js … --stats-port 47484 # öffentliche Statistik auf 127.0.0.1:47484 (/stats, /stats.json)
node src/index.js … --mailbox on      # Postfach (data/mailbox), Grenzen siehe „Postfach“
node src/index.js … --apns-port 47485 --apns-hosts mesh-node1.3xd.eu --apns-team … --apns-key-id …
                                      # APNs-Weckrufe fürs iPhone (siehe „APNs-Weckrufe“), Schlüssel als .p8
node src/index.js … --exempt-addresses 127.0.0.1,10.0.0.8   # ohne Grenzen je Adresse (siehe „Mandanten“) für diese
                                      # Absender – ein Gateway mit Mandanten; Standard keine
node src/index.js … --proxy socks5://127.0.0.1:9050  # ausgehend über einen Proxy, siehe „Proxy“
./deploy/install.sh messenger         # nach /opt/meshup_relay (Daten: /opt/meshup_relay/data), Dienst meshup-relay
curl -s http://127.0.0.1:47481        # {"name":"mesh-node1","clients":…,"tunnels":…,"pending":…,"ws":…,"wake":{…},"mailbox":{…},"directory":…,"fcm":{…}}
```

Keine Abhängigkeiten, Node.js ≥ 22. Tests: `npm test` (der Abgleich der Argon2id-Vektoren mit
OpenSSL läuft ab Node.js 24.7, darunter wird er übersprungen).

### Proxy (ausgehend)

Node und Gateway können ihre ausgehenden Verbindungen über einen Proxy aufbauen ([src/proxy.js](src/proxy.js)) –
etwa über Tor, ein VPN-Gateway oder einen Proxy beim Betreiber:

```bash
node src/index.js … --proxy socks5://127.0.0.1:9050                # Node: Weckrufe an Push-Server, FCM bei Google
node src/index.js --gateway run … --proxy http://nutzer:pw@proxy:3128  # Gateway: Verbindungen zum Node, Weckrufe
```

- **Angabe:** `socks5://[user[:pass]@]host:port` (SOCKS5 nach RFC 1928/1929, `socks5h://` ist dasselbe) oder
  `http://[user[:pass]@]host:port` (HTTP-Proxy, alles per `CONNECT`, Anmeldung per Basic). Nutzername und Passwort
  URL-kodiert, der Port ist Pflicht; `off` heißt direkt. Statt `--proxy` geht `MESHUP_RELAY_PROXY` (Node) bzw.
  `MESHUP_GATEWAY_PROXY` (Gateway, auch in `/etc/meshup-gateway.env`) oder für beide `MESHUP_PROXY`.
- **Kein DNS-Leck:** Das Ziel geht als Name an den Proxy (SOCKS5 Adressart 3, `CONNECT host:port`), aufgelöst wird erst
  dort – `.onion`-Adressen für `--node` gehen also über Tor.
- **Fail-closed:** Mit Proxy gibt es keinen Rückfall auf direkte Verbindungen; ist er weg, scheitern die Verbindungen
  (und werden wie sonst wiederholt). Eine falsche Angabe beendet den Start.
- **Was nicht darüber geht:** eingehende Verbindungen (Geräte, WebSocket, Caddy), `--listen` des Gateways (LAN) und die
  lokalen Unix-Sockets (Bridge-Link, Call-Link, Steuerung, Provision). Den Weg der Bridges zu ihren Netzen (WhatsApp,
  Signal …) stellt deren eigene Config ein (`proxy:` in meshup-bridge), nicht das Gateway.
- **Anzeige:** Der Start meldet den Proxy (Passwort als `***`), `meshup-gateway status` nennt ihn unter `proxy`.

MeshUp am Computer nutzt dieselbe Datei als Kopie (`desktop/src/main/proxy.js`, ein Test hält beide gleich).

### Betrieb auf messenger

Seit 2026-10-11 läuft `mesh-node1` auf `messenger` (10.0.0.8), nicht mehr auf dem Router:

- **Code und Daten:** `/opt/meshup_relay` (root), Daten in `/opt/meshup_relay/data` (Systembenutzer `meshup-relay`,
  0700): `identity.json` (Schlüssel des Nodes – mit ihm bleibt der Node derselbe), `directory.json`, `stats.json`,
  `mailbox/`. Unit: [deploy/meshup-relay.service](deploy/meshup-relay.service), FCM-Dienstkonto in
  `/etc/credstore/meshup-fcm.json` und APNs-Schlüssel in `/etc/credstore/meshup-apns.p8` auf messenger. Aktualisieren: `./deploy/install.sh` (Standard-Host messenger).
- **TCP 47480:** Der Router leitet per DNAT weiter, IPv4 und IPv6 (`/etc/nftables/nat/v4.conf` bzw. `v6.conf`, neben
  „Messenger (UDP)“): `ip daddr $BINDIP_EXTERNv4 tcp dport { 47480 } dnat to 10.0.0.8` bzw.
  `ip6 daddr $BINDIP_EXTERNv6 tcp dport { 47480 } dnat to 2002:dc3::8`. Die Forward-Kette lässt DNAT durch; Geräte im
  eigenen Netz (und das Gateway auf messenger selbst) erreichen den Node über das Masquerade des Routers unter
  derselben Adresse. Live nachtragen ohne Neuladen des ganzen Regelwerks: `nft add rule ip nat prerouting …`.
- **HTTP:** Caddy bleibt auf dem Router ([deploy/meshup-fcm.caddy](deploy/meshup-fcm.caddy)) und reicht `/fcm`, `/ws`,
  `/stats` und `/apns` an `10.0.0.8:47482–47485` weiter (`--fcm-host`, `--ws-host`, `--stats-host`, `--apns-host 10.0.0.8`). X-Real-IP gilt nur
  von den Adressen in `--trusted-proxies` – so kommt der Router bei messenger an (`10.0.254.254`, `2002:dc3::254`; nachsehen
  mit `ip route get 10.0.0.8` auf dem Router). Der Status (47481) bleibt auf localhost: `ssh messenger curl -s 127.0.0.1:47481`.
- **Vor einem Neustart** auf offene Tunnel prüfen (Status, `tunnels`); ein Tunnel ohne Datenverkehr ist eine ruhende
  Verbindung, kein Anruf.

## Öffentliche Statistik

Mit `--stats-port` (Standard-Host `127.0.0.1`, sonst `--stats-host`) zählt der Node mit und zeigt eine
Seite für alle: **https://mesh-node1.3xd.eu/stats** (Caddy, siehe [deploy/meshup-fcm.caddy](deploy/meshup-fcm.caddy);
`/` leitet dorthin um), maschinenlesbar unter `/stats.json` (CORS offen). Die Seite kommt ohne Skripte aus
(Diagramme als SVG, Sprache nach `Accept-Language` bzw. `?lang=de|en`, hell/dunkel nach System).

- **Gezeigt:** gerade verbundene Geräte (davon im Browser) und offene Tunnel, verschiedene Geräte, Höchststand,
  Tunnel und weitergereichte Daten heute; die letzten 24 Stunden (Höchststand verbundener Geräte, aufgebaute
  Tunnel je Stunde) und 30 Tage (verschiedene Geräte, Daten je Tag); Summen seit Beginn der Zählung
  (Anmeldungen, Tunnel, Daten, Verzeichnis-Abfragen, Weckrufe, Rekord gleichzeitig); Laufzeit,
  Arbeitsspeicher, Einträge im Verzeichnis und was der Node anbietet. Mit Postfach: Umschläge darin und belegter
  Platz (Höchststand der Viertelstunde), heute und insgesamt abgelegt bzw. abgeholt – nur Gesamtwerte, keine
  Kennungen, keine Größen einzelner Postfächer.
- **Nicht gezeigt und nicht gespeichert:** IP-Adressen, Schlüssel, Kontakte, Push-Adressen, Inhalte. Verschiedene
  Geräte je Tag zählt der Node über eine Kurzform des Schlüssels (HMAC mit einem täglich neuen Zufallswert, nur im
  Arbeitsspeicher); in `stats.json` landet nur die Anzahl. Nach einem Neustart zählt sie daher für den Rest des
  Tages eher zu wenig als zu viel.
- **Grob statt minutengenau:** Die öffentlichen Werte entstehen höchstens einmal je Viertelstunde, „gerade
  verbunden“ ist der Höchststand der letzten vollen Viertelstunde, Verläufe gibt es je Stunde. So lässt sich an
  der Seite nicht ablesen, wann genau ein bestimmtes Gerät kommt oder geht.
- **Gespeichert** in `<data>/stats.json` (0600): Summen, Rekord, 48 Stunden und 90 Tage – wenige Kilobyte,
  geschrieben je Viertelstunde und beim Beenden. Ohne die Datei beginnt die Zählung neu.

## Protokoll

**Steuerverbindung** (TCP): `MSHR` 0x01, dann Noise_XX_25519_ChaChaPoly_SHA256 mit Prolog
`MeshUp-relay/1` (je Nachricht `u16-Länge | Bytes`). Nachricht 2 trägt
`{name, version, features}` (`features` z. B. `["dir"]`, fehlt bei älteren Nodes), Nachricht 3
`{version}`. Der statische Schlüssel des Geräts ist sein MeshUp-Schlüssel. Danach JSON in
verschlüsselten Stücken wie in der App (`u16-Länge | Chiffretext`, Klartext
`Flag | ≤ 60000 Byte`).

| Gerät → Node | Node → Gerät |
|---|---|
| `{t:"watch", keys:[hex…]}` – Kontakte, deren Erreichbarkeit interessiert | `{t:"online", keys}` – davon gerade verbunden |
| `{t:"connect", key, ref}` – Tunnel anfragen | `{t:"presence", key, online}` – Änderung |
| `{t:"ping"}` / `{t:"pong"}` | `{t:"ready", ref, token}` / `{t:"incoming", from, token}` / `{t:"unavailable", ref}` |
| `{t:"dir-register", ids:[hex…], ttl?, ref}` – eigene Kennungen eintragen (ersetzt die bisherigen) | `{t:"dir-registered", ref, ids, taken, expires, full?, limited?, retryAfter?}` |
| `{t:"dir-remove", ids?, ref}` – genannte bzw. alle eigenen Kennungen entfernen | `{t:"dir-removed", ref, removed}` |
| `{t:"dir-lookup", ids:[hex…], ref}` – Kennungen nachschlagen | `{t:"dir-result", ref, matches:[{id, key}], limited?, retryAfter?}` |

Erreichbarkeit meldet der Node nur, wenn beide Geräte einander beobachten (Kontakte). Tunnel
kann jedes Gerät anfragen (z. B. erste Kontaktaufnahme) – begrenzt auf 120 Anfragen pro Minute;
die App des Gegenübers entscheidet, ob sie annimmt (blockierte Kontakte nicht).

**Mehrere Nodes:** Nodes kennen einander nicht und reichen nichts untereinander weiter. Nutzen zwei
Kontakte verschiedene Nodes, verbindet sich die App bei Bedarf als Gast mit dem Node des anderen –
mit demselben Protokoll wie zum eigenen Node, sie beobachtet dort aber nur die Schlüssel, derentwegen
sie da ist, und meldet sich nicht im Verzeichnis an. Welche Nodes jemand nutzt, erfahren seine
Kontakte von ihm selbst (Kontaktkarte, Profil, Gruppenstand; siehe
[docs/so-funktioniert-es.md](../docs/so-funktioniert-es.md#transporte)). Ein Node braucht dafür nichts
Besonderes – jeder Node nimmt Gäste an wie andere Geräte auch.

Die `dir-*`-Nachrichten schickt die App nur an Nodes mit `"dir"` in `features`; ältere Nodes
und solche mit `--directory off` ignorieren sie. Ältere Apps kennen sie nicht und merken nichts.

**Datenverbindung**: `MSHR` 0x02 + 16 Byte Token. Kommen beide Seiten mit demselben Token (binnen
20 s), reicht der Node die Bytes durch. Der Anfragende ist der Noise-Initiator der App-Verbindung.

**Weckrufe** (nur mit `"wake"` in `features`; Nachricht 2 nennt dann auch `wake: {hosts: […]}`):
`{t:"wake", push, ref}` → `{t:"woken", ref, status, retryAfter?}`, siehe
[Weckrufe für den Browser](#weckrufe-für-den-browser). Ältere Nodes ignorieren die Nachricht.

**Postfach** (nur mit `"mbox"` in `features`; Nachricht 2 nennt dann `mbox: {v, max, days, wake, slots, fan}`):
`mbox-open`, `mbox-close`, `mbox-fetch`, `mbox-ack`, `mbox-put` und – mit `fan` – `mbox-fan`, siehe [Postfach](#postfach).
Ältere Nodes ignorieren die Nachrichten, ältere Apps schicken sie nie.

## WebSocket (MeshUp im Browser)

Browser können kein TCP. Mit `--ws-port` nimmt der Node Verbindungen zusätzlich per WebSocket an
(RFC 6455, `src/ws.js`, ohne Abhängigkeiten); ein Browser ist für ihn damit ein gewöhnlicher Teilnehmer:
**Binär-Nachrichten tragen genau den Bytestrom, der sonst über TCP liefe** – `MSHR` 0x01 + Noise für
die Steuerverbindung, `MSHR` 0x02 + Token für einen Datentunnel. Wie die Bytes auf Nachrichten verteilt
sind, spielt keine Rolle. Tunnel gehen auch zwischen WebSocket und TCP (Browser ↔ Handy); der Node sieht
darin wie immer nur Chiffretext (Ende-zu-Ende Noise zwischen Browser und Handy, siehe
[desktop/README.md](../desktop/README.md#meshup-im-browser)).

- Der Listener hört nur auf `127.0.0.1` (`--ws-host`); TLS macht Caddy:
  `wss://mesh-node1.3xd.eu/ws` → `127.0.0.1:47483` ([deploy/meshup-fcm.caddy](deploy/meshup-fcm.caddy)).
  Pfade `/ws` und `/`, andere Anfragen bekommen 404 bzw. 426.
- **Herkunft** (Origin): erlaubt sind nur Seiten aus `--ws-origins` (Komma-Liste, Standard
  `https://meshup.3xd.eu`, `http://localhost`, `http://127.0.0.1`, `http://[::1]` – ohne Port passt jeder
  Port; `*` erlaubt alles, auch ohne Origin-Kopf). Sonst 403. Das hält fremde Webseiten davon ab, den
  Node über die Browser ihrer Besucher zu nutzen; eigene Programme könnten ohnehin TCP.
- **Grenzen** wie bei TCP (die gleichen Kontingente, Zeitlimits und Lebenszeichen des Protokolls), dazu:
  höchstens 64 gleichzeitige WebSocket-Verbindungen je Absenderadresse (hinter Caddy aus `X-Real-IP`),
  20 000 insgesamt; Rahmen höchstens 4 MiB (sie werden gestreamt, nicht gepuffert); nur Binär-Rahmen
  (Text → Close 1003), Client-Rahmen müssen maskiert sein (sonst 1002), keine Erweiterungen.
- **Lebenszeichen:** Nach 30 s Stille pingt der Node (der Browser antwortet von selbst mit Pong), nach
  75 s ohne jedes Lebenszeichen trennt er. Das Leerlauf-Zeitlimit der Tunnel zählt nur Daten, nicht diese
  Pings – ein verlassener Tunnel läuft also weiterhin ab.
- `curl -s http://127.0.0.1:47481` zeigt `"ws": <Anzahl>`.

## Weckrufe für den Browser

Schläft das Handy im Push-Modus, weckt der Computer es per POST an seine Push-Adresse (wie die App
ihre Kontakte). Ein Browser kann das nicht: Die Seite darf nach ihrer Content-Security-Policy nur mit dem
Mesh-Node sprechen, und Push-Server antworten selten mit CORS. Darum bittet er den Node über seine
Steuerverbindung: `{t: "wake", push, ref}`. Der Node (`src/wake.js`) schickt dann denselben Weckruf wie die
App – POST mit Inhalt `wake`, `TTL: 60`, `Urgency: high`, ohne Weiterleitungen – und antwortet mit
`{t: "woken", ref, status}`:

| status | Bedeutung |
|---|---|
| `sent` | zugestellt bzw. an FCM übergeben |
| `pending` | der Push-Server antwortet nicht binnen 5 s, der Weckruf läuft weiter |
| `gone` | Adresse ungültig oder abgemeldet (404/410) – der Browser vergisst sie |
| `limited` | zu viele Weckrufe, mit `retryAfter` (s) |
| `not-allowed` | Rechner nicht freigegeben |
| `invalid` | keine gültige https-Adresse (Zugangsdaten in der Adresse gelten als ungültig) |
| `failed` | sonstiger Fehler |

**Kein offener Weiterleiter:** Geweckt wird nur an Push-Adressen auf den Rechnern aus `--wake-hosts`
(Komma-Liste, z. B. `push-gateway.messenger.3dns.eu,ntfy.sh`) und an die eigenen FCM-Adressen
`https://<--fcm-hosts>/fcm/<Token>` – die gehen direkt an das FCM-Gateway im selben Prozess (braucht
`--fcm-port`), ohne Umweg über Caddy. Ohne beide Schalter bietet der Node keine Weckrufe an. Begrenzt (nur
im Speicher): je Teilnehmer 12 und je Push-Adresse 6 Weckrufe pro Minute, 600 insgesamt; dieselbe Adresse
binnen 3 s noch einmal (zweiter Tab) bekommt das Ergebnis des ersten. Der Node sieht dabei die Push-Adresse
des Handys (wie bei FCM ohnehin das Token), speichert und protokolliert aber nichts davon.

## Postfach

Bisher wartete eine Nachricht an ein schlafendes oder ausgeschaltetes Handy im Postausgang des Absenders, bis beide
zugleich erreichbar waren – ging der Absender vorher offline, kam nichts an. Mit `--mailbox on` legt der Absender, was er
nicht zustellen kann, im **Postfach des Nodes ab, an dem der Empfänger hängt** (dessen eigener Node, sonst als Gast);
der Node weckt den Empfänger, der holt beim Verbinden ab, bestätigt, und der Node löscht sofort (`src/mailbox.js`).
Danach laufen Quittung und Lesebestätigungen wie gewohnt. Was die App dazu tut: [Funktionen](../docs/funktionen.md#netz),
[So funktioniert es](../docs/so-funktioniert-es.md#postfach-auf-dem-mesh-node).

**Abgelegt werden nur Umschläge der App** – Text, Fotos, Sprachnachrichten und Steuernachrichten, wie sie ohnehin durchs
Mesh reisen (höchstens 768 KiB, Ende-zu-Ende-verschlüsselt mit Noise_X an den Empfängerschlüssel, der Absender steckt
verschlüsselt darin), keine Status. Große Dateien laufen weiter direkt zwischen den Geräten.

### Protokoll

| Gerät → Node | Node → Gerät |
|---|---|
| `{t:"mbox-open", id, key, push?, revoked?, ref}` – Postfach einrichten bzw. erneuern (bei jedem Verbinden) | `{t:"mbox-opened", ref, ok, count, bytes, wake, expires}` bzw. `{ok:false, error:"taken"\|"full"\|"invalid"}` |
| `{t:"mbox-close", ref}` – eigenes Postfach samt Inhalt löschen | `{t:"mbox-closed", ref, removed}` |
| `{t:"mbox-fetch", after?, afterAt?, ref}` – abholen, weiter nach dem zuletzt gelieferten | `{t:"mbox-item", ref, id, at, env, blob?}` … `{t:"mbox-fetched", ref, count, more, busy?, retryAfter?}` |
| `{t:"mbox-ack", ids, ref}` – verarbeitet, sofort löschen | `{t:"mbox-acked", ref, removed}` |
| `{t:"mbox-put", id, label, token, env, wake?, slot?, ref}` – Umschlag (Base64) ablegen | `{t:"mbox-stored", ref, status, wake?, retryAfter?}` |
| `{t:"mbox-fan", blob?\|blobId?, items:[{id, label, token, env, wake?}], ref}` – Sammel-Ablage (siehe unten) | `{t:"mbox-fanned", ref, blob, status:[…], wake:[…], retryAfter?}` |
| | `{t:"mbox-new", count}` – an den verbundenen Besitzer, sobald etwas abgelegt wurde |

`status`: `stored`, `duplicate` (dieselbe Umschlag-ID liegt schon da), `denied` (Token falsch oder gesperrt), `gone`
(Postfach unbekannt), `full` (ein Kontingent erschöpft), `too-large`, `invalid` (kein gültiger Umschlag: Version,
Größe, ID passt nicht zum Inhalt, abgelaufen), `limited` (zu viele, mit `retryAfter` in s). `wake` sagt dem Absender,
ob der Node den Empfänger weckt – sonst weckt der Absender weiter selbst. Ein Umschlag bis 768 KiB passt als Base64 in
eine Nachricht der Steuerverbindung (höchstens 1,25 MiB); abgeholt wird in Runden zu höchstens 16 Umschlägen bzw.
1,5 MiB.

**Plätze** (`slots: true` in `mbox`): Ein Umschlag mit `slot` (1–16 Kleinbuchstaben) ersetzt beim Ablegen den bisherigen
desselben Absender-Labels mit demselben Platz – für Hinweise, von denen nur der neueste zählt. Die App nutzt den Platz
`seen` für „zuletzt online“ (beim Schließen an die Kontakte der letzten Einzelchats, ohne Weckruf); so füllen die Hinweise
das Postfach nicht. Was ersetzt wird, zählt für die Kontingente nicht mit. Ein ungültiger Platz heißt `invalid`; Nodes
ohne `slots` bekommen solche Umschläge von der App nicht.

**Sammel-Ablage** (`fan: {v, items, blob, env, message}` in `mbox`, [Plan](../docs/plan-sender-keys.md) Etappe 1): Geht
derselbe Inhalt an viele Geräte (Ankündigung in einer Community, Gruppenstand nach einem Beitritt), verschlüsselt die App
ihn **einmal** mit einem Schlüssel nur für diese Nachricht (der „Blob“, ChaCha20-Poly1305) und lädt ihn **einmal** hoch.
Je Empfänger-Gerät kommt nur ein kleiner, gewöhnlicher Umschlag mit (Noise_X wie immer, ~0,5 KB), darin Schlüssel und
Prüfsumme des Blobs – der Node kann ihn weder lesen noch tauschen. Der Node prüft jeden Eintrag wie `mbox-put` (Token,
Sperren, Kontingente, Größe bis `env` = 16 KiB) und legt ihn in sein Postfach; den Blob liefert er beim Abholen gleich
mit (`blob` in `mbox-item`). Die Blob-ID ist SHA-256(Blob)[0..16) – vom Node gerechnet; weitere Anfragen derselben
Nachricht (mehr Einträge, als in eine Nachricht passen) nennen nur `blobId` (`missing`, wenn er nicht mehr da ist).
`blob` in der Antwort: `stored`, `duplicate` (schon da), `unused` (kein Eintrag angenommen, nichts gespeichert),
`missing`, `too-large`, `invalid`, `full`, `limited`; `status` und `wake` je Eintrag wie bei `mbox-put`. Höchstens
`items` = 1024 Einträge und eine Nachricht von 2 MiB.

- **Speicher:** Der Blob liegt einmal unter `blobs/` und wird mit dem letzten Eintrag gelöscht, der ihn nennt (abgeholt,
  abgelaufen, Postfach geschlossen). Für das Tageskontingent der Adresse und den Gesamtspeicher zählt er **einmal**,
  für jedes Postfach (und jeden Absender darin) aber mit – der Besitzer lädt ihn ja; ebenso beim Abholen in Runden
  (1,5 MiB). Für die Ratenbremse zählt eine Sammel-Ablage wie eine Ablage je angefangene 32 Einträge.
- **Was der Node mehr sieht:** in einer Anfrage, in welche Postfächer (Kennungen, Labels) eine Nachricht geht – nicht,
  wem sie gehören; bei einzelnen Ablagen ließ sich das aus Zeit und Größe ebenso ableiten. Die App nutzt die
  Sammel-Ablage nur mit eingeschaltetem Postfach und nur für Geräte, deren Postfach-Hinweis sie erlaubt (`shared`).
- **Zahlen** (Foto 250 KB an 255 Mitglieder): bisher 255 Ablagen mit je dem ganzen Foto (~52 MB im Postfach, das
  Tageskontingent fast voll), jetzt eine Anfrage mit ~0,6 MB, im Postfach ~0,4 MB (`test/mailbox-fan.test.js`).
- **Ältere Nodes** nennen `fan` nicht – dort legt die App wie bisher einzeln ab; ältere Apps sehen nie einen Eintrag mit
  Blob (die App legt nur für Geräte ab, deren Hinweis `shared` nennt).

### Postfach-Kennung und Ablage-Token

- **Kennung statt Schlüssel:** Der Empfänger meldet sich mit seinem Schlüssel an (wie immer) und richtet ein Postfach
  mit einer Kennung `id` (16 Byte) und einem Postfach-Schlüssel `key` (32 Byte) ein. Beides leitet die App aus einem
  eigenen Geheimnis und dem Schlüssel des Nodes ab (HMAC-SHA256, `MeshUp-mailbox-id/1` bzw. `MeshUp-mailbox-key/1`) –
  je Node verschieden, ohne Bezug zum eigenen Schlüssel. Abgelegt wird an die Kennung; wem das Postfach gehört, merkt
  sich der Node nur als HMAC mit eigenem Geheimnis (`owner`), damit nur der Besitzer abholt, bestätigt und schließt.
- **Token je Kontakt:** Die App gibt jedem Kontakt – nur Ende-zu-Ende-verschlüsselt, im Profil und im Node-Hinweis
  (`Payload.Nodes`) – Kennung, ein Label (16 Byte, HMAC aus dem Geheimnis, dem Node und dem Kontakt) und das Token
  `HMAC-SHA256(key, "MeshUp-mailbox-token/1" ‖ label)` (16 Byte). Der Node prüft es mit `key`, ohne die Kontakte zu
  kennen: Er sieht beim Ablegen nur ein Label, keinen Namen und keinen Schlüssel des Absenders im Postfach.
- **Sperren:** Blockiert der Empfänger einen Kontakt, nennt die App beim nächsten Einrichten dessen Label in `revoked`
  – ab dann `denied`. Ein neuer Postfach-Schlüssel (neues Geheimnis, etwa nach einer Neuinstallation) macht alle Token
  ungültig; die Kontakte bekommen mit dem nächsten Hinweis neue. Wechselt nur die Kennung desselben Besitzers, zieht der
  Inhalt mit um.
- **Warum so:** Fremde ohne Token können nichts ablegen (der Node nimmt nur gültige Token an), ein einzelner Kontakt
  füllt höchstens sein eigenes Kontingent, und Sperren geht je Kontakt, ohne dass der Node die Kontaktliste, ihre Größe
  oder Namen erfährt; die Token entstehen in der App ohne Rückfrage beim Node. Gemeinsamer Testvektor:
  `test/mailbox.test.js` und `app/src/test/…/mesh/MailboxKeysTest.kt`.

### Grenzen (Kommandozeile, Standard)

| Schalter | Standard | |
|---|---|---|
| `--mailbox on\|off` | **aus** | im Code aus, im systemd-Beispiel an (siehe unten) |
| `--mailbox-days` | 7 | Aufbewahrung höchstens (danach gelöscht; ein Umschlag läuft ohnehin nach 14 Tagen ab) |
| `--mailbox-mb` | 200 | alle Postfächer zusammen |
| `--mailbox-box-mb`, `--mailbox-box-items` | 20, 300 | je Postfach |
| `--mailbox-sender-mb`, `--mailbox-sender-items` | 8, 100 | je Absender-Label in einem Postfach – ein Kontakt kann es nicht allein füllen |
| `--mailbox-envelope-kb` | 768 | ein Umschlag (höchstens 768) |
| `--mailbox-boxes` | 10 000 | Postfächer |

Dazu (in `src/mailbox.js`, nur im Speicher): 60 Ablagen und 60 Abholungen je Verbindung und Minute, 64 MB abgelegt und
200 neue Postfächer je Adresse (IPv6 je /64) und Tag, höchstens 16 MB gleichzeitig abgeholt, aber noch nicht ans Netz
übergeben (je Adresse 4 MB, je Verbindung eine Abholung; nimmt der Empfänger 2 Minuten nichts ab, endet sie);
Sammel-Ablagen höchstens 1024 Einträge, ein Blob bis 768 KiB, ein Eintrag darin bis 16 KiB. Mit der Sammel-Ablage
müssen die Grenzen nicht steigen: Ein Foto an 255 Mitglieder belegt ~0,4 MB statt ~52 MB. Ist etwas
voll, antwortet der Node `full` und verdrängt nichts – der Umschlag bleibt beim Absender und geht direkt, sobald es geht.
Postfächer ohne Erneuerung verfallen nach 30 Tagen samt Inhalt.

**Warum im Code aus:** Mit dem Postfach bewahrt ein Node erstmals Nachrichten auf (verschlüsselt, bis zur Abholung).
Das soll jeder Betreiber bewusst einschalten – es gehört in seine Datenschutzerklärung, und der Platz muss da sein. Auf
`mesh-node1.3xd.eu` ist es an (`deploy/meshup-relay.service`).

### Wecken

Nennt der Besitzer beim Einrichten seine Push-Adresse und darf der Node dorthin wecken ([Weckrufe für den
Browser](#weckrufe-für-den-browser): `--wake-hosts`, eigene FCM-Adressen über `--fcm-hosts`), weckt der Node ihn nach
einer Ablage – sofort (höchstens alle 30 s), dann nach 2, 10 und 30 Minuten, 2, 6 und alle 12 Stunden, solange Weckendes
wartet und er nicht verbunden ist; abgeholt fängt der Plan von vorn an. Bestätigungen (`wake: false`) wecken nie. Ist
der Besitzer gerade verbunden, bekommt er statt eines Weckrufs `mbox-new`. 404/410 vom Push-Dienst: Adresse vergessen,
bis er eine neue nennt. Weckt der Node nicht (keine erlaubte Adresse), sagt er das dem Absender (`wake: false`) – dann
weckt der wie bisher selbst.

### Gespeichert

Unter `<data>/mailbox/` (auf messenger: `/opt/meshup_relay/data/mailbox`, Verzeichnisse 0700, Dateien 0600, atomar: temporäre
Datei, fsync, umbenennen):

| Datei | Inhalt |
|---|---|
| `boxes.json` | je Postfach: Kennung, `owner` (HMAC des Schlüssels), Postfach-Schlüssel und Push-Adresse versiegelt (XOR bzw. ChaCha20-Poly1305 mit einem Schlüssel aus dem privaten Schlüssel des Nodes – die Datei allein verrät sie nicht), gesperrte Labels, Ablauf (auf Tage gerundet) |
| `<Kennung>/<Umschlag-ID>.mbx` | ein Umschlag: `MBX1` ‖ u16 Länge ‖ Kopf als JSON (`at` Ablage, `exp` Löschung, `from` = HMAC des Labels, 8 Byte, nur für die Kontingente, `wake`, bei einer Sammel-Ablage `blob` = Blob-ID) ‖ der Umschlag, wie die App ihn schickte |
| `blobs/<Blob-ID>.blob` | Blob einer Sammel-Ablage (Ende-zu-Ende-verschlüsselt), einmal für alle Einträge, die ihn nennen; weg mit dem letzten |

Beim Start fallen Abgelaufenes, halb Geschriebenes (`.tmp`), Kaputtes, Verzeichnisse ohne Postfach, Einträge ohne ihren
Blob und Blobs ohne Eintrag weg; eine
unlesbare `boxes.json` wird beiseitegelegt (ihre Umschläge sind dann verwaist). Andere Dateien im Ordner bleiben
unberührt. Plattenbedarf höchstens `--mailbox-mb` plus wenige Kilobyte.

### Datenschutz – was der Node sieht

- **Gespeichert:** je Umschlag dessen Kopf (Umschlag-ID, Empfänger-Tag, Quittungs-Hash, Zeiten – aus dem Tag lässt sich
  mit dem öffentlichen Schlüssel prüfen, wem er gilt), Größe, Zeitpunkt der Ablage und eine Kurzform des
  Absender-Labels; je Postfach die Kennung, der Besitzer als HMAC und, falls genannt, die Push-Adresse. Keine Inhalte,
  keine Absenderschlüssel, keine IP-Adressen. Nach der Abholung wird sofort gelöscht, sonst nach `--mailbox-days`.
- **Im Betrieb (wie bei Tunneln):** welcher angemeldete Schlüssel ablegt und abholt – also, dass zwei Geräte einander
  schreiben, was der Node bei Tunneln ohnehin sieht – und die IP-Adressen der Verbindungen. Protokolliert wird davon
  nichts (keine Kennungen, Labels, Schlüssel oder Adressen; nur Anzahlen beim Start und Fehler ohne Bezug).
- **Statistik und Status:** öffentlich nur Gesamtwerte (Umschläge im Postfach, belegter Platz, abgelegt/abgeholt);
  `curl -s http://127.0.0.1:47481` zeigt unter `mailbox` Postfächer, Umschläge, Bytes und Zähler.

### Einrichten

Die Unit im Repo startet mit `--mailbox on --mailbox-days 7 --mailbox-mb 200`; der Node legt `mailbox/` im
Datenverzeichnis an. Vor dem Einspielen prüfen, dass dort 200 MB frei sind (`df -h /opt`). Danach im Log „Postfach an
(… Postfächer, … Umschläge …)“, im Status `"mailbox":{…}`. Abschalten: `--mailbox off` – der Ordner bleibt dann liegen und
kann gelöscht werden (`rm -r /opt/meshup_relay/data/mailbox`).

## Verzeichnis (Kontakte finden)

Freiwillig: In der App lässt sich die eigene Telefonnummer (vorausgefüllt von der SIM) und/oder
E-Mail-Adresse verknüpfen. Wer jemanden davon im Adressbuch hat, findet ihn so und kann eine
Kontaktanfrage schicken – die Gegenseite entscheidet wie bei jeder Anfrage von Unbekannten mit
„Hinzufügen/Blockieren“.

**Kennungen** bildet die App, nicht der Node; Klartext verlässt das Gerät nie:

- Telefonnummer im E.164-Format (`+4915123456789`, Länderkennung aus SIM, Netz oder Sprache),
  E-Mail-Adresse ohne Leerraum und klein geschrieben
- Eingabe `tel:+4915123456789` bzw. `mail:max@example.org` (UTF-8)
- **Argon2id** (v1.3), Salz `MeshUp-directory/v1` (fest, mit Version), 8 MiB Speicher,
  2 Durchläufe, Parallelität 1, 32 Byte → 64 Hex-Zeichen
- Test-Vektor: `tel:+4915123456789` → `8352cc0250e64575405d96cc0018ed12af3dbb325e8d7cb06d5a6d7faf7780ef`

Die Kosten sind so gewählt, dass ein Handy die rund 500 Einträge eines Adressbuchs in wenigen
Sekunden prüft (mehrere Kerne parallel), jede einzelne Prüfsumme aber Speicher und Zeit kostet.
Gemessen im Emulator (4 Kerne, 2 GB, Release-Build, zweite App-Instanz läuft mit): 603 Kennungen
in 5,5–6,3 s mit drei Rechenwerken; ART schafft dort ohne Debug-Modus rund 16 ms je Prüfsumme und
Kern, Debug-Builds sind etwa dreimal langsamer.

**Gespeichert** wird je Eintrag nur (siehe `src/directory.js`):

| Feld | Inhalt |
|---|---|
| `slot` | HMAC-SHA256(Geheimnis, `id` ‖ Kennung) |
| `owner` | HMAC-SHA256(Geheimnis, `owner` ‖ Schlüssel), 16 Byte – wem der Eintrag gehört |
| `sealed` | Schlüssel XOR HMAC-SHA256(Geheimnis, `key` ‖ Kennung) – nur mit der Kennung lesbar |
| `expires` | Ablauf, auf ganze Tage (UTC) gerundet |

Das Geheimnis leitet der Node aus seinem privaten Schlüssel ab. Die Datei allein verrät damit
weder Kennungen noch, welche Geräte eingetragen sind; sie wird atomar geschrieben (temporäre
Datei, fsync, umbenennen), abgelaufene Einträge fallen beim Aufräumen (jede Minute) und beim
Laden weg. Anfragen und Treffer protokolliert der Node nicht.

**Regeln**

- Eingetragen wird immer für den Schlüssel, mit dem sich die Steuerverbindung angemeldet hat –
  fremde Einträge kann niemand ändern oder entfernen.
- Wer eine Kennung zuerst einträgt, behält sie, solange er erneuert (die App tut das bei jeder
  Verbindung). Gültigkeit höchstens 30 Tage; danach – oder nach dem Entfernen – kann ein anderer
  Schlüssel sie eintragen. Eine Eintragung nennt alle Kennungen des Geräts (höchstens 4),
  fehlende werden entfernt (z. B. nach einem Nummernwechsel).
- Begrenzungen (Standard, `limits` in `src/relay.js`): je Verbindung 20 Verzeichnis-Anfragen
  pro Minute; je Anfrage 1000 Kennungen; nachschlagen 5000 Kennungen je Schlüssel und Tag sowie
  10 000 je Adresse und Tag (IPv6 je /64 – neue Schlüssel kosten nichts, Adressen schon);
  50 neu belegte Kennungen je Adresse und Tag (Erneuern zählt nicht); höchstens 200 000 Einträge.
  Die Zähler liegen nur im Speicher.

**Grenzen – ehrlich**

- **Keine Bestätigung der Nummer:** Es gibt keinen SMS-Dienst. Der Node kann nicht prüfen, ob
  jemand die eingetragene Nummer oder Adresse wirklich besitzt. Gegenmaßnahmen: Wer zuerst
  einträgt und erneuert, behält die Kennung; die App schlägt Treffer nur vor (nichts geschieht
  automatisch), zeigt sie als unverifiziert, und die Gegenseite muss die Anfrage annehmen. Die
  Sicherheitsnummer bleibt der Weg, einen Kontakt zu prüfen. Die App trägt eine von Hand
  eingegebene Nummer, die nicht zur SIM passt, nur nach einem Hinweis ein (lokale Prüfung, die
  ein veränderter Client umgehen könnte).
- **Durchprobieren:** Telefonnummern haben wenige Möglichkeiten. Wer den Node betreibt (bzw.
  seinen privaten Schlüssel und die Datei hat), könnte mit viel Rechenzeit alle Nummern eines
  Landes durch Argon2id schicken und so eingetragene Nummern zurückrechnen; die Kosten bremsen
  das, verhindern es aber nicht. Grob: Ein Kern schafft rund 150 Prüfsummen pro Sekunde, ein
  Rechner mit 16 Kernen also etwa 2 500 – eine Milliarde Nummern (etwa alle Mobilnummern eines
  großen Landes) dauert damit einige Tage, mit Grafikkarten weniger. Von außen begrenzen die
  Kontingente das Abfragen.
- **Was der Node im Betrieb sieht:** beim Eintragen den Schlüssel und die Prüfsummen, beim
  Nachschlagen die Prüfsummen aus dem Adressbuch des Fragenden. Er speichert davon nur das
  Verzeichnis oben; ein veränderter Node könnte mehr mitschreiben.
- Gefunden wird nur, wer beim selben Node eingetragen ist. Beim Abschalten trägt die App bei
  verbundenen Nodes sofort aus, bei den übrigen eingetragenen beim nächsten Verbinden; aus der
  Liste entfernte Nodes vergessen den Eintrag spätestens nach 30 Tagen.

## FCM-Weckrufe

Im Hintergrund schläft MeshUp und lässt sich per Push wecken. Erste Wahl ist UnifiedPush (z. B. ntfy);
wer keinen Verteiler installiert hat, kann in der App Firebase Cloud Messaging (FCM) einschalten. Die
App meldet dann als Push-Adresse

```
https://mesh-node1.3xd.eu/fcm/<FCM-Token>
```

– die Adresse geht wie jede Push-Adresse nur im verschlüsselten Profil an Kontakte. Wer weckt, POSTet
wie bei UnifiedPush an die Adresse (Inhalt egal, `TTL`- und `Urgency`-Kopfzeile wie bei Web Push). Caddy
reicht `/fcm/*` an den Node weiter (HTTP nur auf `127.0.0.1`, `--fcm-port`), der schickt über
[FCM HTTP v1](https://firebase.google.com/docs/reference/fcm/rest/v1/projects.messages/send) eine reine
Daten-Nachricht `{t: "wake"}` mit `android.priority` HIGH (bei `Urgency: high` oder ohne Angabe, sonst
NORMAL), `ttl` = `TTL` (höchstens 1 h) und `collapse_key` „wake“ – ohne notification-Teil. Google sieht
das Token und dass geweckt wird, keine Inhalte und keine Absender. Der Node speichert nichts.

**Anmeldung bei Google:** JWT (RS256, `node:crypto`) mit dem Dienstkonto-Schlüssel, Token-Endpunkt aus
der JSON (`token_uri`), Bereich `firebase.messaging`; das Zugriffstoken (1 h) wird bis 5 Minuten vor
Ablauf wiederverwendet. Keine npm-Abhängigkeiten.

| Antwort | Bedeutung |
|---|---|
| 200 | an FCM übergeben (bzw. ging an dasselbe Token eben erst einer raus – binnen 3 s nicht doppelt) |
| 202 | Google antwortet nicht binnen 4 s; der Weckruf läuft weiter |
| 404 | Token ungültig (Zeichen/Länge, `INVALID_ARGUMENT`, `SENDER_ID_MISMATCH`) – der Absender vergisst die Adresse |
| 410 | Token abgemeldet (`UNREGISTERED`) – ebenso; der Node merkt sich das eine Stunde |
| 429 | zu viele Weckrufe oder FCM-Kontingent erschöpft, mit `Retry-After` |
| 502 | anderer Fehler bei Google |
| 503 | kein Dienstkonto hinterlegt |

**Begrenzungen** (`limits` in `src/fcm.js`, nur im Speicher): 30 Weckrufe je Token und Minute,
120 Anfragen je Absenderadresse und Minute (IPv6 je /64; hinter Caddy aus `X-Real-IP`), 1200 je Minute
insgesamt. Tokens: `[A-Za-z0-9_:.-]`, 20–1024 Zeichen.

**Dienstkonto** – der Node sucht in dieser Reihenfolge:

1. `--fcm-credentials <datei>` bzw. `MESHUP_RELAY_FCM_CREDENTIALS`
2. `$CREDENTIALS_DIRECTORY/meshup-fcm.json` (systemd, `ImportCredential=meshup-fcm.json` in
   [deploy/meshup-relay.service](deploy/meshup-relay.service))
3. `<data>/firebase-service-account.json`

Fehlt die Datei, meldet das Log das einmal, der Endpunkt antwortet 503, der Node läuft normal weiter;
eine nachträglich abgelegte Datei nutzt er spätestens nach einer Minute (mit systemd: Dienst neu starten).

### Einrichten (Node auf messenger, Caddy auf dem Router)

1. Firebase-Konsole → Projekteinstellungen → Dienstkonten → „Neuen privaten Schlüssel generieren“.
2. Die JSON auf messenger als systemd-Zugangsdatum ablegen – der Dienst bekommt sie unter
   `$CREDENTIALS_DIRECTORY`, die Datei selbst bleibt root vorbehalten:
   ```bash
   install -m 600 -o root -g root firebase-service-account.json /etc/credstore/meshup-fcm.json
   ```
3. Node aktualisieren (`./deploy/install.sh` – die Unit startet mit `--fcm-port 47482` und
   `ImportCredential=meshup-fcm.json`); im Log steht dann „FCM: Dienstkonto für Projekt … geladen“.
4. Caddy (auf dem Router): [deploy/meshup-fcm.caddy](deploy/meshup-fcm.caddy) nach
   `/etc/caddy/conf.d/services/messenger/` kopieren (Zertifikat: Wildcard `*.3xd.eu`), dann
   `caddy validate --config /etc/caddy/Caddyfile && systemctl reload caddy`. Die Datei enthält auch die
   Route `/ws` für den WebSocket-Zugang (`stream_close_delay` braucht Caddy ≥ 2.6 – bei älterem die Zeile
   weglassen).
5. Prüfen: `curl -si -X POST https://mesh-node1.3xd.eu/fcm/ungueltig` → 404;
   `ssh messenger curl -s http://127.0.0.1:47481` zeigt `"fcm":{"ready":true,…}`.
6. WebSocket prüfen (die Unit startet mit `--ws-port 47483`):
   `curl -si https://mesh-node1.3xd.eu/ws` → 426; mit fremder Herkunft
   `curl -si -H 'Connection: Upgrade' -H 'Upgrade: websocket' -H 'Sec-WebSocket-Version: 13' -H 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==' -H 'Origin: https://evil.example' https://mesh-node1.3xd.eu/ws`
   → 403, mit `Origin: https://meshup.3xd.eu` → 101. Eine Firewall-Regel braucht es nicht (nur localhost).


## APNs-Weckrufe (iPhone)

MeshUp für iOS ([ios/README.md](../ios/README.md)) läuft im Hintergrund nicht dauerhaft; wecken kann es nur Apples Push-Dienst
(APNs), und dorthin darf nur, wer einen Schlüssel des Apple-Entwicklerkontos hat. Wie bei FCM übernimmt das der Node
(`src/apns.js`): Die App meldet als Push-Adresse

```
https://mesh-node1.3xd.eu/apns/<Geräte-Token in Hex>
```

– nur im verschlüsselten Profil an Kontakte und beim Einrichten des [Postfachs](#postfach). Wer weckt, POSTet wie bei UnifiedPush
an die Adresse (Inhalt egal, `TTL`, `Urgency`); Caddy reicht `/apns/*` an den Node weiter (HTTP nur auf `127.0.0.1`,
`--apns-port`), Weckrufe des Postfachs gehen im selben Prozess direkt ans Gateway (`--apns-hosts`). Der Node schickt über
HTTP/2 an APNs eine sichtbare Benachrichtigung **ohne Inhalt und ohne Absender** (`apns-push-type: alert`, Titel und Text als
`loc-key` aus der App, `mutable-content`, `apns-collapse-id: wake`), Priorität 10 bei `Urgency: high` bzw. ohne Angabe, sonst 5,
Ablauf nach `TTL` (höchstens 1 h). Apple sieht das Token und dass geweckt wird, keine Inhalte. Gespeichert wird nichts.

Anmeldung bei Apple mit einem Token (JWT, ES256, `node:crypto`) aus dem `.p8`-Schlüssel, der Key-ID und der Team-ID; das Token
wird 50 Minuten wiederverwendet. Antworten an den Absender wie beim FCM-Gateway: 200 übergeben, 202 Apple antwortet noch,
404 Token ungültig (`BadDeviceToken`, `DeviceTokenNotForTopic`), 410 abgemeldet (`Unregistered`) – beides merkt sich der Node
eine Stunde –, 429 zu viele (je Token 30, je Adresse 120, insgesamt 1200 je Minute), 502 sonstiger Fehler, 503 kein Schlüssel.
Die Handshake-Nachricht 2 nennt die Namen unter `wake.apns`, daraus bildet die App ihre Adresse.

```bash
node src/index.js … --apns-port 47485 --apns-hosts mesh-node1.3xd.eu \
  --apns-key /etc/credstore/meshup-apns.p8 --apns-team ABCDE12345 --apns-key-id KEY1234567 \
  [--apns-topic eu.threedns.meshup.ios] [--apns-sandbox on]
```

Ebenso über die Umgebung (`MESHUP_APNS_KEY`, `MESHUP_APNS_TEAM_ID`, `MESHUP_APNS_KEY_ID`, `MESHUP_APNS_TOPIC`,
`MESHUP_APNS_SANDBOX`); ohne `--apns-key` sucht der Node den Schlüssel als systemd-Zugangsdatum `meshup-apns.p8` bzw. als
`<data>/apns-key.p8` (wird er später abgelegt, findet ihn der Node binnen einer Minute). `--apns-sandbox on` für Builds aus Xcode
(Entwicklungs-Token), ohne für TestFlight und App Store – ein Node bedient eine der beiden Umgebungen.

**Einrichten (Betreiber):** Im Apple-Entwicklerkonto unter „Certificates, Identifiers & Profiles → Keys“ einen Schlüssel mit
„Apple Push Notifications service (APNs)“ anlegen, die `.p8`-Datei laden (gibt es nur einmal), Key-ID und Team-ID notieren; die
App-ID `eu.threedns.meshup.ios` braucht die Fähigkeit „Push Notifications“. Datei nach `/etc/credstore/meshup-apns.p8`
(0600), Unit um `--apns-port 47485 --apns-hosts mesh-node1.3xd.eu --apns-team … --apns-key-id …` und
`ImportCredential=meshup-apns.p8` ergänzen, in Caddy `/apns/*` wie `/fcm/*` an `127.0.0.1:47485` weiterreichen. Läuft Caddy auf
einem anderen Rechner, dazu `--apns-host <Adresse>`. `mesh-node1` ist seit 2026-12-25 so eingerichtet
([deploy/meshup-relay.service](deploy/meshup-relay.service), [deploy/meshup-fcm.caddy](deploy/meshup-fcm.caddy)), mit dem
Team-Schlüssel von 3DNS Meet. Prüfen: Status (`127.0.0.1:47481`) mit `apns.ready: true`. Tests:
`node --test test/apns.test.js` (HTTP/2-Ersatz für Apple, frischer P-256-Schlüssel).

**VoIP-Push für Anrufe** (`src/callwake.js`): Ein Anruf soll ein iPhone auch dann klingeln lassen, wenn die App nicht läuft –
dafür gibt es bei Apple nur PushKit. Die App nennt beim Einrichten des Postfachs zusätzlich ihr VoIP-Token (`mbox-open` mit
`voip`, im Postfach versiegelt wie das APNs-Token). Einen Anruf erkennt der Node an seiner Spur: Wer anruft, fragt alle 5–6 s
einen Tunnel zum Angerufenen an (sonst höchstens alle 30 s). Bleiben zwei solche Anfragen desselben Anrufers an dasselbe Ziel
binnen 15 s (mindestens 2 s auseinander) ohne Ergebnis – das iPhone ist nicht verbunden bzw. antwortet nicht auf einen Ping –,
schickt der Node einen VoIP-Push (`apns-push-type: voip`, Topic `<topic>.voip`, Priorität 10, Ablauf 30 s, Inhalt
`{"t":"call"}`, ohne Absender). Grenzen: je Paar ein Push pro Minute, je Ziel drei in zehn Minuten, je Token sechs pro Minute;
404/410 löscht das VoIP-Token. Derselbe `.p8`-Schlüssel genügt. Einschränkung: Der Anrufer muss über denselben Node gehen, bei
dem das iPhone sein Postfach hat (`connect` wird nicht zwischen Nodes weitergereicht). Tests: `node --test test/callwake.test.js`.

## Gateway (optional)

Derselbe Code kann statt des Nodes ein **Bridge-Gateway** starten: einen eigenen MeshUp-Teilnehmer mit
Schlüssel B, der eine selbst betriebene Bridge (`meshup-bridge`, eigenes Repo, Go, AGPL – zunächst
WhatsApp) mit **einem** MeshUp-Konto verbindet. Der Node selbst bleibt unverändert; das Gateway ist ein
eigener Prozess, der sich wie eine App am Node anmeldet. Hintergrund und Plan: Plan „MeshUp-Bridges“
§5.1, §5.9, §7, §10 P2.

```
meshup-bridge ──(Unix-Socket, CBOR, seq/ack)── Gateway ──(Mesh-Node-Tunnel/LAN, Noise)── Geräte von Konto A
```

**Warum im Mesh-Node-Code:** Das Gateway braucht dieselben Bausteine wie der Node und die Tests – Noise,
den Relay-Client (`src/client.js`), die Rahmen des Steuerkanals – und dazu den MeshUp-Protokollkern in
JavaScript (`src/mesh/`). Ein Paket, keine Abhängigkeiten, ein Testlauf (`npm test`); gestartet wird es
über denselben Einstieg mit `--gateway` (`src/gateway/main.js`), läuft aber als eigener Dienst auf einem
anderen Rechner (Bridge-Host `messenger`) und öffnet keinen Port des Nodes. `deploy/install.sh` für den
Node kopiert `src/gateway/` und `src/mesh/` nicht mit.

```bash
node src/index.js --gateway run --data ./data-gateway --node mesh-node1.3xd.eu:47480 \
     --bridge-socket /run/meshup-bridge/link.sock --name MeshUp-Bridge [--listen 0.0.0.0:47591] [--compat on]
node src/index.js --gateway pair [--replace]        # Kopplungslink und QR-Code (qrencode), 10 Minuten gültig
node src/index.js --gateway status                  # Zustand als JSON (über den Steuer-Socket)
node src/index.js --gateway notify "Wartung um 22 Uhr"   # Text an alle Geräte des Besitzers (weckt)
node src/index.js --gateway reserve                 # Mandant: Link/QR für ein weiteres Konto (siehe „Mandanten“)
node src/index.js --gateway tenants                 # Mandanten als JSON; tenant-delete <id>, open on|off
```

Weitere Schalter im Kopf von `src/gateway/main.js` (auch als `MESHUP_GATEWAY_<NAME>`, z. B.
`MESHUP_GATEWAY_BRIDGE_TOKEN`). Mehrere Bridges (je Bridge-Instanz ein Netz): siehe „Mehrere Bridges“ unten.

### Kopplung und Berechtigung

- `pair` erzeugt ein Einmalgeheimnis (16 Byte; gespeichert wird nur seine Prüfsumme) und gibt aus:
  `meshup://bridge?k=<B>&s=<Geheimnis>&a=<Adressen>&n=<Name>&v=1` für Apps mit Bridge-Unterstützung (die
  schicken `NetPair`), und – Übergang – die gewöhnliche Kontaktkarte `meshup://add?k=<B>&n=<Name>` samt dem
  Code `/pair <Geheimnis>`, den man dem neuen Kontakt als erste Nachricht schickt.
- Wer zuerst ein gültiges Geheimnis schickt, wird **Besitzer** (Konto A). Fünf Fehlversuche oder 10 Minuten
  verbrauchen die Kopplung; eine neue mit schon gebundenem Besitzer nur mit `--replace`.
- Danach nimmt das Gateway nur von A selbst und den Geräten der **gültig signierten Geräteliste** von A an
  (XEdDSA, Versionen, Zustimmung jedes Geräts, Widerrufe wie `DeviceListRules`). Widerrufene – auch aus der
  Liste verschwundene – werden dauerhaft abgewiesen. Die Liste kommt wie bei jedem Kontakt: als Payload, als
  Frame `DEVICES` oder in der Absender-Hülle (`mdd`) eines Zweitgeräts.
- Die Bridge ist für A ein **Kontakt, kein Gerät** (Plan §4.4): Sie steht nicht in der Geräteliste von A –
  sonst versiegelten alle Kontakte von A auch für sie –, bekommt die Liste aber wie jeder Kontakt.

### Erreichbarkeit und Zustellung

- **Mesh-Node** (ausgehend, keine eingehenden Ports): Steuerverbindung mit Schlüssel B, `watch` auf die
  Geräte von A; ist eins da, baut das Gateway einen Tunnel auf (wie die App: kleinerer Schlüssel zuerst,
  sonst nach 4 s; je Gerät höchstens alle 30 s). Tunnel, um die ein Gerät bittet, nimmt es immer an.
  **LAN** optional mit `--listen`: In der App unter „In der Nähe → Mit Adresse verbinden“ eintragen;
  mDNS-Werbung macht das Gateway nicht. Doppelte Verbindungen löst es nach der Regel der App auf.
- **Fan-out:** jedes Ereignis als eigener Umschlag an jedes wirksame Gerät von A (Mehrgeräte-Hülle `md` mit
  der Listenversion; ohne Liste genau ein Umschlag an A), Noise X, Auffüllen, Quittung (`DONE`).
- **Warteschlange je Gerät** in `queue/`, verschlüsselt (ChaCha20-Poly1305, Schlüssel aus B abgeleitet),
  bis zur Quittung bzw. 14 Tage; höchstens 20 000 Umschläge bzw. 512 MB je Gerät, zuerst fallen stille.
  Kommt ein Gerät zurück, gehen sie direkt über die neue Verbindung; die Umschläge der anderen eigenen
  Geräte stehen im Inventar (Geräte mit Weiterleitung nehmen sie mit).
- **Weckruf:** Schläft ein Gerät und wartet etwas Weckendes, POSTet das Gateway an seine Push-Adresse
  (aus Profil, Absender-Hülle oder Linkprofil – ntfy/UnifiedPush oder die FCM-Adresse des Nodes, für das
  Gateway gleich; es braucht keine Google-Dienste): Inhalt `wake`, `TTL: 60`, `Urgency: high`, höchstens
  alle 30 s je Gerät. Stumme Chats, Status, Verlauf, Chat- und Kontaktstände wecken nie. 404/410 vergisst
  die Adresse. Nur https (`--wake-insecure` für lokale Tests), optional nur an `--wake-hosts`. Hat das
  Gerät einen Umschlag schon bekommen, aber nicht quittiert (es schlief gleich wieder ein, oder die App kann
  ihn nicht verarbeiten), weckt das Gateway seinetwegen nur noch nach 1, 5, 15 und 60 Minuten, dann nicht
  mehr – vorher weckte die Abfrage jede Minute, bis der Umschlag nach 14 Tagen ablief. Neues Weckendes weckt
  wie immer, eine Quittung fängt die Zählung von vorn an.

### Bridge-Link und Payloads

- Client des Bridge-Links (`src/gateway/bridgelink.js`, Protokoll: `docs/bridge-link.md` der Bridge):
  `MSHB` 0x01, Rahmen mit CBOR (kerndeterministisch), `hello` mit Instanz und letzter `seq`. Dauerhafte
  Nachrichten werden erst in die Warteschlangen übernommen, dann bestätigt (`ack`); nach Abbrüchen
  wiederholt die Bridge ab `lastSeq`, bei neuer Instanz oder Lücke holt das Gateway einen Schnappschuss.
  Medien eines Ereignisses holt das Gateway schon beim Eintreffen (höchstens sechs Nachrichten voraus, je Ereignis
  gleichzeitig), zugestellt wird trotzdem in der Reihenfolge der Bridge. `media.get` trägt `max` (Bytes): Eine Bridge, die
  es kennt, antwortet bei Überschreitung mit `too_large`; einer älteren hört das Gateway ab der Grenze nicht mehr zu.
  Sendungen sind über `txn` (= Nachrichten-ID) idempotent und überstehen einen Neustart (`hot.json`).
- Geräte mit `Hello.FEATURE_NETWORKS` (32, die App nennt es seit der Bridge-Unterstützung, P3) bekommen die
  neuen Payloads `NetHello` (mit `owner`, der Besitzer-ID der Bridge), `NetState`, `NetChat`, `NetGhost`,
  `NetEvent` (Inhalt = vorhandener Payload, ID = Ereignis-ID), `NetReceipt`, `NetAck`, `NetBackfill`,
  `NetLoginStep`, `NetResult` und Tippen als Frame `NET_SIGNAL` (0x32), neue Geräte einen Schnappschuss; die
  Kopplung bestätigt ihnen `NetResult("net-pair")` statt der Begrüßung als Text; zurück kommen `NetSend`, `NetRead` (gespiegelt an die
  anderen eigenen Geräte), `NetLogin*`, `NetCommand`, `NetPair`, `NetUnpair` (Schema: `Payload.kt`).
  Ältere Apps kennen die Typen nicht, verwerfen sie still und quittieren trotzdem – sie bekommen sie
  ohnehin nicht (zum Prüfen: `--net-devices all`).
- **Medien (P5, `src/gateway/media.js`):** Bilder, Sticker und Sprachnachrichten bis 600 KiB holt das Gateway
  sofort (`media.get` mit `noRequest`) und legt sie in die Nachricht – als CBOR-Byte-String, den alle Apps mit
  Net*-Payloads lesen. Größere Medien und alles im Verlauf werden ein **Datei-Angebot auf Abruf**: eigener
  Schlüssel, ohne Block-Prüfsummen (die App prüft über den AEAD-Tag), mit Vorschaubild aus `media.thumb`. Erst wenn
  ein Gerät per `FILE_QUERY` danach fragt (Einstellung „Medien sofort laden“ bzw. Antippen), holt das Gateway das
  Medium von der Bridge, verschlüsselt es blockweise wie `FileTransfers` in seinen Speicher und bedient
  `FILE_HAVE/REQUEST/CHUNK` – für alle eigenen Geräte nur einmal. Hat das Netz es nicht mehr, erfährt das fragende
  Gerät es als `NetResult("file:<id>")` (`media_expired`); `NetCommand media_request` fordert es beim Handy nach
  (`media.get` mit `request`). Antwortet das Handy nicht gleich (WhatsApp: oft erst, wenn die App dort offen ist; die
  Bridge wartet nur 30 s), lautet die Antwort `state: "waiting"`: Das Gateway wartet bis zu 24 h weiter, fragt in
  Abständen nach (1, 2, 5, dann alle 15 min, bei offenem Chat jede Minute) und meldet das Medium allen eigenen Geräten
  (`NetResult("file:<id>")` ok), sobald es da ist; danach wieder `media_expired`. Seit Herbst 2026 verschlüsselt das
  WhatsApp-Handy neu hochgeladene alte Medien mit einem neuen Schlüssel, den kein verknüpftes Gerät erfährt – sie passen
  nicht mehr zur Nachricht. Die Geräte erfahren deshalb statt `media_expired` (dafür zeigt die App „Beim Handy
  nachfordern“) `media_phone_only` mit dem Text „nur noch in WhatsApp auf dem Handy …“; mit `mediaPhoneReupload` gilt
  wieder das Nachfordern. Angebote, die 30 Tage niemand abgerufen hat, wandern aus dem Index in eine Ablage
  (`media/archive.jsonl`) und kommen von dort zurück, sobald ein Gerät doch noch fragt; für Angebote aus der Zeit davor
  (bis Dezember 2026 gingen sie verloren, alte Bilder blieben bei 0 %) stellt `NetCommand media_restore` das Angebot
  wieder her – das Gerät nennt Datei-ID, Schlüssel und Nachricht, die Bridge die Adresse (`media_locate`, Bridge-Link
  1.31, bisher WhatsApp). Medien der Geräte: Foto und Sprachnachricht aus der Nachricht, Datei-Angebote (Video,
  Dokument, lange Sprachnachricht) lädt das Gateway wie ein Empfänger vom Gerät; dann `media.put`/`media.chunk` und
  `net.send` mit der URI. GIF, WebM und QuickTime gehen nur als Video, wenn die Bridge ffmpeg meldet, sonst als Datei.
  Das Echo an die anderen eigenen Geräte trägt das Original (dieselbe Datei). Profil- und Gruppenbilder holt die App
  mit `NetCommand avatar` (Antwort mit Base64), das Gateway hält sie ebenfalls im Speicher.
  **Sticker** (Bridge-Link 1.1 `NetContent.sticker`/`media.kind: sticker`, seit 1.16 `sticker.v1` mit `stickerMeta` und
  Lottie) kommen als `Payload.Message.sticker` (`StickerInfo`) an: WebP, bei Discord auch PNG/APNG und GIF, wie Bilder
  inline, ohne Text, mit `id` = SHA-256 der Bytes, Emoji, Beschreibung (`label`) und Paket aus `stickerMeta` und
  `animated` aus `stickerMeta`, sonst am Bild erkannt (WebP-VP8X Bit 0x02, APNG `acTL`, GIF mit Schleife); `w`/`h` wie von
  der Bridge (oft eine Anzeigegröße). Zu groß bzw. im Verlauf als Angebot mit `sticker` (`id` nur, wenn das Gateway die
  Bytes schon hatte). Lottie (`application/x-lottie+json`, entpackt, ohne `size`) holt das Gateway gleich ganz (Grenze
  2 MiB beim Holen) und bietet es als „sticker.json“ an, mit dem Standbild aus `media.thumb`, falls vorhanden, und Text
  „Sticker“ für ältere Apps; im Verlauf ohne Größe, zu groß und in alten Formaten (`video/lottie+json`,
  `application/was`, gzip) bleibt die Beschreibung „😀 Sticker“. Gelesen wird tolerant (`sticker` auch als Objekt,
  `emojis` als Liste, `pack {id, name}`, Zahlen-IDs). Sticker der Geräte (WebP in `image` bzw. als Angebot) gehen als
  `sticker: true` mit `media.kind: sticker`, 512 × 512, ohne Text, mit `sticker.v1` samt `stickerMeta` (Emoji, `label`,
  Paket, Ersteller, animiert); Lottie lehnt das Gateway ab. Das Echo trägt den Sticker, wie das Gerät ihn schickte – auch
  wenn die Bridge ein Bild sendete. Ob der Chat Sticker
  nimmt, entscheidet die Bridge (`caps.stickerSend`, das Gateway reicht die Fähigkeiten unverändert an die App).
- **Threads** (Bridge-Link 1.17, `thread.v1`, wie Matrix `m.thread`): `Payload.Message.thread` (ID der Wurzel, im Netz
  deren Ereignis-ID) und `replyFallback` (`replyTo` ist nur der Rückfall für Geräte ohne Threads, Matrix
  `is_falling_back`) ⇄ `NetContent.thread`/`replyFallback` – an Text, Medien, Karten, Stickern und Umfragen. Beides reicht
  das Gateway nur mit `thread.v1` weiter: Ohne geht aus MeshUp nur `replyTo` (die Rückfall-Antwort, die die App setzt;
  fehlt sie, die Wurzel), und `thread` aus dem Netz bleibt beim Gateway (die App sieht eine gewöhnliche Antwort). Eine
  Thread-Nachricht aus dem Netz ohne `replyTo` bekommt die Wurzel als Rückfall. Ob ein Chat Threads kann, steht in
  `caps.thread` (unverändert an die App); der Kompatibilitätsmodus kennt keine Threads (Rückfall-Antwort).
- **Verlauf:** `net.backfill` still und in Umschläge geteilt; nichts darin wird sofort geholt. Den Fortschritt
  („12 von 40 Chats“) bekommen verbundene Geräte als `NetSync`, nach 20 s ohne neuen Verlauf mit `active: false`.
- **Status (P6, Bridge-Link 1.2):** Status der Kontakte kommen im Status-Chat (`NetChat` mit `kind: status`) als
  `NetEvent` mit `Payload.Story` – Text mit Hintergrund (ARGB als Kotlin-Int) und Schrift (0 normal, 1 Serifen,
  2 Schreibschrift), Bild bis 600 KiB im Status, größere Bilder und Videos als Datei-Angebot auf Abruf mit
  Vorschaubild. Sie **wecken nie** (still, wie MeshUp-Status) und kommen beim nächsten Kontakt mit; der Umschlag lebt
  nur so lange wie der Status (24 h ab der Zeit des Netzes), abgelaufene stellt das Gateway gar nicht erst zu.
  Gelöschte Status kommen als `Delete`, Aufrufe eigener Status als `NetReceipt` mit dem Ghost als Leser. Eigene Status
  schicken die Geräte als `NetSend` mit `Payload.Story` in den Status-Chat (Foto bzw. Video vorher hochgeladen wie bei
  Nachrichten); Antworten auf einen Status sind gewöhnliche Nachrichten mit `replyTo` = Status, „gesehen“ ist
  `NetRead` im Status-Chat (an die anderen eigenen Geräte gespiegelt).
- **Online-Status (Bridge-Link 1.4, `presence.v1`):** Geräte melden mit Frame `NET_WATCH` (0x34, `NetWatch`), dass
  gerade jemand in einen Netz-Chat schaut (alle 30 s wiederholt, sonst nach 75 s vergessen; endet mit der Verbindung).
  Über alle Geräte zusammengefasst geht daraus `net.cmd presence {chatId, active}` an die Bridge – beim ersten Gerät an,
  alle 30 s aufgefrischt, beim letzten aus; nach einer Neuverbindung der Bridge gleich wieder an. Ihr `net.presence`
  geht als Frame `NET_PRESENCE` (0x33, `NetPresence`) **nur an verbundene Geräte**: weckt nie, nichts wird für
  schlafende Geräte aufgehoben. Ein Gerät, das einen schon beobachteten Chat öffnet, bekommt den zuletzt gemeldeten
  Stand (höchstens 10 min alt, nur im Speicher). Ohne `presence.v1` bei der Bridge schickt das Gateway nichts davon.
- **Linkvorschau (Bridge-Link 1.7, `preview.v1`):** `NetContent.preview` ⇄ `Payload.Message.link` (`LinkPreviewInfo`).
  Bei WhatsApp schickt der Absender die Vorschau mit; Empfänger erzeugen keine. Aus dem Netz holt das Gateway das
  Vorschaubild per `media.get` (bis 160 KiB, die App verkleinert es) und legt es in die Nachricht, im Verlauf ohne Bild.
  Aus MeshUp lädt es das Vorschaubild vorher per `media.put` hoch und setzt `preview.image` auf die URI; scheitert das,
  geht die Vorschau ohne Bild. Nur an reinen Textnachrichten, nur wenn der Link im Text steht, nur an eine Bridge mit
  `preview.v1`.
- **Linkvorschau an Text-Status (Bridge-Link 1.10, `statuspreview.v1`):** dasselbe im Status-Chat – `NetContent.preview`
  am Inhalt „story“ ⇄ `Payload.Story.link`, nur an Text-Status (nicht an Fotos und Videos), Bild per `media.get` bzw.
  vorher per `media.put`. Das Gateway nennt `statuspreview.v1` im hello; aus MeshUp geht die Vorschau nur an eine Bridge,
  die es ebenfalls nennt.
- **Alben (Bridge-Link 1.8, `album.v1`):** `NetContent.album` (`id`, `index`, `count`, `videos`) ⇄ `Payload.Message.album`
  (`AlbumInfo`), nur an Fotos und Videos. Aus dem Netz tragen die Teile eines Albums dieselbe ID (die App zeigt sie als
  Raster, auch wenn Teile später kommen); an Beschreibungen ohne Medium kommt kein Album. Aus MeshUp geht `album` nur an
  eine Bridge mit `album.v1`, samt `count`/`videos` aus der App – die Bridge kündigt das Album damit im Netz vor dem ersten
  Teil an. Das Gateway hält spätere Teile eines Albums zurück, bis die früheren an die Bridge gegangen sind (höchstens
  5 min), damit die Reihenfolge im Netz stimmt. Dokumente gehören nie zu einem Album.
- **Anrufe (Bridge-Link 1.9, `call.v1`):** Die Bridge meldet jeden Zustand eines Anrufs als `net.event` mit
  `NetContent.type: call` (`NetCall`: `id`, `state` ringing/accepted_elsewhere/rejected/missed/ended/failed, `video`, `group`,
  `startedAt`, `durationMs`, `elsewhere`). Das Gateway gibt ihn als `NetEvent.call` an die Geräte (ungültige verwirft es);
  ältere Apps überlesen das Feld, für sie hängt es an das **erste** Ereignis eines Anrufs einen Hinweis (`NetNotice`
  „call“, lesbare Zeile wie „Eingehender Sprachanruf“; welche Anrufe schon einen hatten, merkt es sich im Speicher). Nur
  „verpasst“ kommt ohne `silent` und weckt; der Kompatibilitätsmodus zeigt verpasste Anrufe als Zeile „📞 Verpasster
  Sprachanruf“. Das Gateway nennt `call.v1` im hello – erst dann verwirft die Bridge ihren englischen Hinweis.
- **Anrufe in MeshUp führen (Bridge-Link 1.15, `call.v2`, Call-Link 1.0 – [docs/call-link.md](../docs/call-link.md)):**
  Die Bridge spricht selbst das Anrufprotokoll der App (`CallSignal`, `CALL_AUDIO`). Nennt ihr hello `calls {socket, …}`,
  verbindet sich das Gateway zusätzlich mit diesem **Call-Link** (eigener Unix-Socket je Bridge, `MSHC` 0x01, Rahmen
  `u32 len | kind | body`) und reicht Frames `CALL_SIGNAL`/`CALL_AUDIO` zwischen den Geräten (nur Besitzergeräte mit
  Hello-Bit 64) und der Bridge des Chats durch; Chat-IDs übersetzt es bei Kollisionen zweier Bridges. Ohne passende Bridge
  lehnt es selbst ab (`REASON_NET_UNAVAILABLE` bzw. bei älteren Apps `REASON_DECLINED`, statt 45 s ins Leere zu klingeln).
  Es meldet der Bridge die Geräte (verbunden, Fähigkeiten, weckbar), weckt auf ihren Wunsch dringend (5 s Sperre, TTL 30,
  Tunnel sofort) und hält, solange ein Gerät telefoniert, Massenverkehr zu ihm zurück (Umschläge ≤ 32 KiB/s, große und
  `FILE_REQUEST` erst danach, seltener speichern); die Verzögerung der Ereignisschleife steht dann im Log und unter
  `status.calls`. `NetCall.here` (in MeshUp geführt) reicht es durch. Schalter `--call-socket auto|off|<pfad>` je Bridge
  (Standard `auto`: Pfad aus dem hello).
- **Befehle** (`NetCommand`, an die Bridge durchgereicht): `contacts`, `resolve_identifier`, `create_dm`,
  `backfill`, `ghost_info`, `mute`, `pin`, `archive`, `mark_unread`, `status_chat`, `block`, `search_users`; selbst
  beantwortet: `avatar`, `media_request`, `media_restore`.
- Schalter: `--media-max <MiB>` (Standard 2048), `--media-ttl <Tage>` (Standard 14; danach wird ein Medium bei
  Bedarf erneut von der Bridge geholt).
- **Cookie-Login (Bridge-Link 1.11, `cookielogin.v1`):** Das Gateway nennt `cookielogin.v1` im hello und reicht die
  neuen Angaben eines `net.login`-Schritts 1:1 als `NetLoginStep` weiter: `userAgent`, `waitForUrl` (Regex), `extractJs`,
  `hidden` und je Feld `required` und `sources` (`type` cookie/local_storage/request_header/request_body/special, `name`,
  `cookieDomain`, `requestUrlRegex`). Zurück kommen die Werte als `NetLoginSubmit.cookies` (Schlüssel = Feld-ID). Ohne die
  Angaben (ältere Bridge) ist die Kodierung genau wie vorher.
- **Mitglieder verwalten (Bridge-Link 1.14, `member.v1`):** `NetCommand member` mit `args {chatId, member, action,
  reason?}` (`member` = Ghost-ID aus `NetChat.members`, `action` = `kick`, `ban`, `unban` oder `invite`) geht
  unverändert an die Bridge des Chats; die Antwort ist `{chatId}`, der neue Stand kommt als `NetChat` (Gebannte mit
  `membership: ban`). Was das Netz erlaubt, steht in `caps.member_actions`. Eine Bridge ohne `member.v1` bekommt den
  Befehl nicht – das Gateway antwortet selbst mit `unsupported`.
- **Blockieren (Bridge-Link 1.21, `block.v1`):** `NetCommand block` mit `args {chatId, block, reportSpam?}` (`chatId` =
  Einzelchat) geht unverändert an die Bridge des Chats, die Antwort `{chatId, blocked}` zurück; der neue Stand kommt als
  `NetChat.blocked` (aus `net.chat` `blocked: true`, fehlt = false – ohne das Feld sind die Bytes wie vorher). Ob ein Netz es
  kann, steht in `networks[].caps.block` bzw. `blockSpam` („Auch melden“), `no_unblock` in den Chat-Fähigkeiten. Frist 60 s.
- **Nutzersuche (Bridge-Link 1.21, `search.v1`):** `NetCommand search_users` mit `args {network, login?, query}` geht an die
  Bridge des Netzes, die Antwort `{results: [{ghostId, remoteId, name, identifiers, avatar?, isBot?, chatId?}]}` (höchstens
  50, wie `contacts`) zurück; `chatId` eines schon bestehenden Einzelchats übersetzt das Gateway wie jede Chat-ID. Netze mit
  `networks[].caps.search`. Frist 60 s. Ohne `block.v1` bzw. `search.v1` bei der Bridge antwortet das Gateway selbst mit
  `unsupported`.
- **Bridge-Link 1.22 bis 1.29** (das Gateway spricht 1.29, `MINOR` in `src/gateway/bridgelink.js`): 1.22 `editmedia.v1`
  (HD-Fassung bzw. neues Medium per Bearbeitung), 1.23 `community.v1` (Communitys verwalten; Befehle ohne Chat gehen an eine
  Bridge, deren Netz sie laut `caps.communityCmds` kann – [docs/communities.md](../docs/communities.md)), 1.24
  `viewoncesend.v1` („Einmal ansehen“ senden – [docs/viewonce-send.md](../docs/viewonce-send.md)), 1.25 `readonly.v1`
  (Schreibrechte), 1.26 `communitymembers.v1` (Mitglieder einer Community sehen und einladen), 1.27 `spaceinvite.v1`
  (Einladungen in Spaces als Anfrage), 1.28 `groupinvite.v1`, `viewonceunavailable.v1` und `threadreplies.v1` (WhatsApp:
  Einladungen in Gruppen als Karte mit `join_invite`, Einmal-Ansicht nur am Handy, Kommentare in Ankündigungsgruppen), 1.29
  ohne eigenes Feature (`remove` in `caps.communityCmds`, Bilder nicht beigetretener Gruppen in `community_groups`). Befehle,
  deren Feature die Bridge des Chats nicht nennt, beantwortet das Gateway
  selbst mit `unsupported` (Tabelle in `src/gateway/bridges.js`); Einzelheiten in [docs/netze.md](../docs/netze.md) und
  [docs/communities.md](../docs/communities.md).
- Die App-Seite (Verbundene Netze, Login-Renderer, Netz-Chats, Weiche für `x:`-IDs) beschreibt
  [docs/netze.md](../docs/netze.md).

### Mehrere Bridges (z. B. WhatsApp und Snapchat)

Der Bridge-Link ist netzneutral, eine Bridge-Instanz bedient aber ein Netz. Für ein zweites Netz läuft eine zweite
Instanz mit eigenem Socket, Token, `seq` und Instanz; das Gateway verbindet sich mit beiden
(`src/gateway/bridges.js`) und zeigt den Geräten trotzdem **eine** Bridge.

```bash
# wie bisher: eine Bridge („main“) am Standard-Socket, Token aus MESHUP_GATEWAY_BRIDGE_TOKEN
node src/index.js --gateway run …
# zwei: die bisherige vorn und ohne Namen, die zweite mit Namen
node src/index.js --gateway run … --bridge-socket /run/meshup-bridge/link.sock,snapchat=/run/meshup-bridge-snapchat/link.sock
MESHUP_GATEWAY_BRIDGE_TOKEN=…            # Token der ersten Bridge (wie bisher)
MESHUP_GATEWAY_BRIDGE_TOKEN_SNAPCHAT=…   # Token der Bridge „snapchat“ (Name in Großbuchstaben, „-“ → „_“)
--bridge-token-file snapchat=/pfad       # oder aus einer Datei (systemd LoadCredential); ohne Namen: die erste
```

- **Name:** a–z, 0–9, „-“, „_“; ein Eintrag ohne Namen heißt `main`. Der Name ist der Schlüssel des Zustands der Bridge in
  `state.json` (`bridges.<name>`: Socket, Instanz, `lastSeq`, letztes hello). Wird eine Bridge umbenannt, findet ihr
  Zustand sie über den gleichen Socket wieder. Die erste Bridge bekommt Anfragen ohne Hinweis auf ein Netz (ältere Apps).
- **Umstellung ohne neues Koppeln:** Beim ersten Start mit dem neuen Code wandert der Zustand der einen Bridge (`link`,
  `bridge` in `state.json`) unter die Bridge, die vorher die einzige war (`main` bzw. die, deren Name ihr Netz ist, sonst
  die am Standard-Socket); alle Chats, Logins und offenen Sendungen gehören ihr. Instanz und `lastSeq` bleiben – die
  Bridge wiederholt nur, was noch nicht bestätigt war, ein Schnappschuss ist nicht nötig. `owners.json`, Warteschlangen und
  Medien bleiben unberührt. Im Protokoll: „Zustand der bisherigen Bridge übernommen als Bridge „main““.
- **Für die Geräte eine Bridge:** ein `NetHello` mit den Netzen aller Bridges (auch einer gerade getrennten, aus ihrem
  letzten hello), `features` = was mindestens eine nennt, `connected` = mindestens eine verbunden, `upstream` zusammen.
  Logins, Chats und Ghosts kommen in einem Spiegel; `origin` in `state.json` merkt sich, welche Bridge einen Chat bzw.
  Login meldet.
- **Routing:** Sendungen, Lesen, Tippen, Online-Status und Chat-Befehle gehen an die Bridge des Chats, `net-logout` und
  Befehle mit `login` an die des Logins, `net-login-start` an die Bridge mit dem genannten `network` (ohne Netz: die mit
  dem Ablauf), `net-login-submit`/`-cancel` an die Bridge des Vorgangs, Ghost-Befehle an die des Ghost-Netzes, Medien und
  Profilbilder an die Bridge, die die URI ausgegeben hat. `contacts` ohne Netz fragt alle verbundenen Bridges und gibt die
  Kontakte zusammen zurück. Ohne Hinweis: die erste. Ein unbekannter Chat ergibt `no_such_chat`, ein fremdes Netz
  `bad_request`.
- **Features je Bridge:** Was eine Bridge nicht im hello genannt hat, geht nicht an sie – Befehle (`cmd.chat`,
  `ghost.info`, `favorites.v1`, `presence.v1`, `status.v1` …) enden mit `unsupported` und dem Netz im Text („Das kann die
  Bridge für Snapchat nicht (cmd.chat)“), Status ohne `status.v1`, Umfragen und Stimmen ohne `rich.v1` und Medien ohne
  `media.v1` lehnt das Gateway gleich ab; Linkvorschau und Alben gehen ohne das Feature einfach ohne.
- **Netzeigenes nur für sein Netz:** Sprachnachrichten werden nur für WhatsApp zu sauberem Ogg Opus umgepackt, „jedes
  Ogg-Audio ist eine Sprachnachricht“ gilt nur für WhatsApp, `ffmpeg` (GIF/WebM als Video) nach den `caps` des Netzes des
  Chats.
- **Ausfall einer Bridge:** Die anderen laufen weiter. Anfragen an die fehlende enden mit `network_error` „Bridge für
  Snapchat nicht verbunden“, Sendungen warten in der Ausgangsliste. Ist sie 30 s weg, bekommen die Geräte ihre Logins als
  `BRIDGE_UNREACHABLE` (die App zeigt „unterbrochen“), danach wieder den letzten Stand.
- **Chat-IDs:** Die Bridge leitet sie aus Portal-ID und Empfänger ab, ohne das Netz – netzübergreifend gleich sind sie
  praktisch nie, ausgeschlossen ist es nicht. Meldet eine Bridge eine ID, die einer anderen gehört, und ist es ein Chat eines
  anderen Netzes, bekommt er im Gateway eine eigene, feste ID (`aliases` in `state.json`, im Protokoll „Chat-ID … gibt es
  schon bei Bridge …“); die Bridge bekommt in Anfragen weiter ihre eigene. Bestehende Chats behalten ihre ID.
- `meshup-gateway status` zeigt unter `bridges` jede Bridge (verbunden, Netze, Features, Instanz, `lastSeq`, Logins,
  Chats, Aliase), `bridge` bleibt die erste. Der Kompatibilitätsmodus schreibt `[WA]` bzw. `[Snapchat]` vor die Zeilen.
- Weitere MeshUp-Konten: siehe „Mandanten“ – je Mandant ein eigenes Gateway mit eigenem Datenordner und allen Bridges,
  die Mandanten können (je Netz ein Kindprozess der Bridge, sobald er sich dort anmeldet).

### Mandanten (weitere MeshUp-Konten, je Konto alle Netze – Bridge-Link 1.18 `tenant.v1`)

Eine Bridge-Instanz mit `tenants.enabled: true` (Bridge-Repo, `docs/mandanten.md`) startet für jedes weitere MeshUp-Konto
(„Mandant“) einen eigenen Kindprozess mit eigener Datenbank und eigenem Link-Socket. **Ein Mandant ist ein MeshUp-Konto über
alle Netze** – wie beim Besitzer: eine Kopplung, ein Schlüssel B_i, eine Bridge in der App; unter „Verbundene Netze“ stehen
alle Netze, der Nutzer meldet sich bei denen an, die er will. Das Gateway hält je Mandant eine **eigene Gateway-Instanz im
selben Prozess** (`src/gateway/tenants.js`, `TenantManager`): eigener Schlüssel, eigener Datenordner `<data>/tenants/<id>/`,
kein Steuer-Socket, und darin jede Bridge des Haupt-Gateways, die `tenant.v1` nennt – zunächst **schlafend**: kein
Kindprozess, kein Link, ihr hello ist eine Vorlage aus dem der Besitzer-Bridge (Netze, Login-Abläufe, caps, Features ohne
Anrufe). Den Kindprozess eines Netzes legt die Bridge erst an, wenn sich der Mandant dort anmeldet; Netze, die er nie nutzt,
kosten nichts. Alle Bridges nehmen dieselbe Mandanten-ID. Der **Besitzer** – das bisherige eine Konto – bleibt völlig
unverändert (kein neues Koppeln, gleiche Dateien). Die App braucht nichts Neues: Der Kopplungslink ist derselbe
(`meshup://bridge?k=B_i&s=…&a=…&n=…&v=1`), die Mandanten-Bridge ist für sie eine weitere Bridge.

```
Seite /bridge ──provision.sock──┐                       ┌─ Besitzer-Links: tenant.create/delete/list ──► Bridges (Besitzer)
meshup-gateway reserve ─control─┴─► TenantManager ──────┤
                                    je Mandant Gateway  └─ Mandanten-Links (eigene Token) ◄── Kindprozesse „-tenant <id>“
                                    (alle Netze, schlafend           (nur Netze, bei denen er sich angemeldet hat)
                                     bis zum Login)
```

- **Bridge-Link 1.18:** Das Gateway nennt `tenant.v1` immer; nennt es auch die Bridge, trägt ihr hello `tenants {max,
  used}`, und es gibt die Anfragen `tenant.create {id}` → `{id, socket, token}` (Fehler `capacity`), `tenant.delete {id,
  logout}` → `{}` (mit `logout` bis ~75 s, das Gateway wartet bis 90 s) und `tenant.list` → `{max, tenants: [{id,
  createdAt, running, restarts}]}`. `tenant.v1` gilt nur zwischen Gateway und Bridge; die Geräte sehen es nicht. Ohne
  `tenant.v1` bei den Bridges ist alles wie bisher.
- **Plätze:** `--tenant-max <n>` (Standard 15) begrenzt die Mandanten (Konten) am Gateway; löschende zählen nicht mehr.
  `tenants.max` einer Bridge begrenzt nur, wie viele davon gleichzeitig bei ihrem Netz angemeldet sind (eigene Zählung der
  Mandanten mit einem Kindprozess dort, geprüft beim Aufwecken; die Bridge hat mit `capacity` das letzte Wort).
- **Reservieren:** `meshup-gateway reserve [--ttl <min>]` (Betreiber; druckt Link und Terminal-QR wie `pair`; ein
  Bridge-Name dahinter wird ignoriert) bzw. die Seite über `provision.sock`. Voraussetzung: mindestens eine Bridge mit
  `tenant.v1` verbunden, ein Platz unter `--tenant-max` frei. Für die Seite zusätzlich `open` (Notschalter `meshup-gateway
  open on|off`, gespeichert), höchstens 10 offene Reservierungen und 30 Reservierungen je Stunde – der Betreiber ist daran
  nicht gebunden. Dann: ID (16 Hex) → Instanz mit allen Bridges schlafend → Kopplung (Standard 30 min). Bei den Bridges
  entsteht dabei noch nichts. Name in der App: `--tenant-name` (Standard „MeshUp-Bridge“; ein `{network}` aus v1 wird zu
  „MeshUp“).
- **Koppeln:** wie beim Besitzer. Nach gültigem Geheimnis fragt die Instanz den Haken `accountAllowed`: nicht der Besitzer
  des Haupt-Gateways und kein anderer gebundener Mandant mit demselben Konto – sonst `NetResult` `net-pair` mit Fehlercode
  `taken` (die App zeigt die Meldung), die Kopplung bleibt für ein anderes Konto offen. In `tenants.json` steht nur die
  SHA-256 des Kontos. Das NetHello nennt alle Netze; schlafende Bridges gelten als erreichbar, solange der Besitzer-Link zu
  ihnen steht (`connected`).
- **Aufwecken:** `net-login-start` für ein Netz einer schlafenden Bridge → `tenant.create {id}` am Besitzer-Link dieser
  Bridge → Socket und Token in `tenants.json` → die Instanz startet den Link zum Kindprozess, wartet höchstens 30 s auf die
  Verbindung und reicht den Login-Start weiter. Fehler gehen als `net-result` an das Gerät: alle Plätze des Netzes belegt →
  Code `capacity`, „Für <Netz> sind gerade alle Plätze belegt – bitte später noch einmal“; Bridge nicht erreichbar →
  `network_error` wie sonst. Andere Anfragen an eine schlafende Bridge wecken sie nicht: Befehle bekommen `not_logged_in`,
  Kontakte eine leere Liste. Nach einem Neustart laufen geweckte Bridges normal, die übrigen schlafen weiter.
- **Fristen** (jede Minute geprüft, über alle Netze): Reservierung abgelaufen → löschen (ohne Abmelden). Gebunden, aber
  **6 h** bei keinem Netz angemeldet, **7 Tage** bei allen abgemeldet (`LOGGED_OUT`/`BAD_CREDENTIALS`; Vorwarnung einen Tag
  vorher; ein einziger Login genügt) bzw. **30 Tage** kein Lebenszeichen eines Geräts (Vorwarnung an Tag 23; jede Verbindung
  eines Geräts zählt) → Hinweis an die Geräte (weckt), gelöscht wird nach der Zustellung bzw. spätestens 10 min danach – mit
  Abmelden in allen Netzen (WhatsApp: das verknüpfte Gerät verschwindet am Handy). Wird es in der Zeit wieder gut (Login,
  Lebenszeichen), entfällt das Löschen. „Kopplung aufheben“ in der App (`net-unpair`) löscht sofort (nach der Quittung)
  samt Abmelden.
- **Löschen:** `deleting` (gespeichert) → Instanz stoppen → `tenant.delete` an jede geweckte Bridge (jede, die es bestätigt,
  fällt aus `bridges`; die übrigen wiederholt, bis sie es bestätigen – ein Besitzer-Link kann gerade weg sein) → Datenordner
  weg → Eintrag weg. Betreiber: `meshup-gateway tenant-delete <id> [--keep-login]`.
- **Abgleich** nach jedem Verbinden eines Besitzer-Links: Mandanten, die nur die Bridge kennt bzw. die dort laut
  `tenants.json` gar nicht angelegt sind (Absturz zwischen `tenant.create` und dem Speichern), löscht das Gateway dort (mit
  Abmelden); Einträge, die der Bridge fehlen, legt es neu an (leerer Kindprozess, neuer Token – die Instanz verbindet sich neu,
  die Logins dieses Netzes gelten als abgemeldet, der Nutzer bekommt einen Hinweis und meldet sich neu an; im Protokoll „fehlt
  bei der Bridge“). Dazu bekommen schlafende Bridges die frische Vorlage (geänderte Netze bzw. Abläufe → neues NetHello);
  nennt eine Bridge `tenant.v1` erst jetzt, starten laufende Instanzen mit ihr neu.
- **`tenants.json` Version 2:** je Mandant `bridges: {<name>: {socket, token, createdAt}}` (die geweckten Bridges) statt
  `bridge` und `link` aus Version 1. Einträge der Version 1 schreibt das Gateway beim Laden um (`bridges = {[bridge]:
  link}`, Name und Netz fallen weg – alle Mandanten heißen nach `--tenant-name`); eine Reservierung ohne Link (Absturz in
  v1) wird gelöscht, auch bei ihrer Bridge.
- **`meshup-gateway tenants`:** JSON mit `free`/`max` und je Mandant ID, Zustand, Name, Schlüssel-Anfang, Zeiten, Login
  ja/nein, die angelegten Netze (`networks`, `bridges` mit verbunden ja/nein), Zahl der Geräte – ohne Konten und Token.
  `status` nennt unter `tenants` die Zahlen, `free`/`max` und die Netze mit ihren freien Plätzen; `status` einer Instanz
  kennzeichnet schlafende Bridges mit `sleeping`.
- **`provision.sock`** (`--provision <pfad>`, Standard aus; `--provision-group`, Modus 0660) – nur für den Server der
  Seite, eine JSON-Zeile hin, eine zurück:
  `{"cmd":"capacity"}` → `{"ok":true,"open":true,"free":12,"max":15,"networks":[{"network":"whatsapp","name":"WhatsApp","free":5,"max":5},…]}`
  (`free`/`max`: Mandanten am Gateway, `free` 0, solange keine Bridge mit `tenant.v1` verbunden ist; `networks`: die Netze
  der verbundenen Bridges mit `tenant.v1`, je Netz die freien Plätze laut `tenants.max` minus der dort angelegten);
  `{"cmd":"reserve"}` (ein Feld `bridge` wird ignoriert) → `{"ok":true,"link":"meshup://bridge?…","expiresAt":<ms>,"name":"MeshUp-Bridge"}`
  bzw. `{"ok":false,"error":"full"|"closed"|"busy"|"rate"|"unknown"}` (`unknown` = keine Bridge mit `tenant.v1`); eine
  unlesbare oder andere Anfrage → `{"ok":false,"error":"bad_request"}`. Keine IDs, Konten oder Token; mehr als 1 KiB ohne
  Zeilenende schließt die Verbindung. Mit `--tenants off`: `capacity` mit `open: false`, `free`/`max` 0 und ohne Netze,
  `reserve` → `closed`.
- **Schalter:** `--tenants on|off` (Standard on – tut nichts ohne `tenant.v1`; off: Instanzen starten nicht, `tenants.json`
  bleibt), `--tenant-max <n>` (Standard 15), `--tenant-media-max <MiB>` (Medien je Mandant, Standard 256),
  `--tenant-name <Name>`, `--provision`, `--provision-group`.
- **Betrieb:** Drop-in [deploy/gateway/tenants.conf](deploy/gateway/tenants.conf) (`install.sh messenger tenants`):
  Heap über `NODE_OPTIONS` (Faustregel 128 MiB + 16 MiB je angemeldetem Netz eines Mandanten, dort 704 MiB für bis zu 35;
  MemoryHigh/Max 1152M/1600M), `SupplementaryGroups=meshup-provision`, ein zweiter Laufzeitordner
  `RuntimeDirectory=meshup-gateway-provision` und `MESHUP_GATEWAY_PROVISION=/run/meshup-gateway-provision/provision.sock`
  samt `…_PROVISION_GROUP=meshup-provision`. systemd legt den Ordner 0700 an (wie `/run/meshup-gateway` mit
  `control.sock`, der so bleibt); das Gateway gibt dem eigenen Ordner des Sockets beim Start die Gruppe `meshup-provision`
  und 0750, dem Socket 0660 – einen geteilten Ordner fasst es nicht an. Die Seite liest den Pfad aus `BRIDGE_PROVISION`. Die
  Gruppe `meshup-provision` legt `install.sh` an; Mitglied ist nur der Dienst der Seite. Die Sockets der Kindprozesse liegen
  im Socket-Ordner der jeweiligen Bridge (`/run/meshup-bridge/tenants/<id>/link.sock`, Gruppe meshup-link) –
  `ReadWritePaths` der Unit deckt das ab.
- **Rückweg:** `meshup-gateway open off`, Mandanten mit `tenant-delete` sauber abmelden, dann `--tenants off` bzw. Code
  zurück – der Besitzer merkt davon nichts. Ein älteres Gateway (v1) versteht `tenants.json` Version 2 nicht – vorher alle
  Mandanten löschen.

**Grenzen der Mesh-Node** – alle Instanzen kommen von derselben Adresse (geprüft 2026-10-22):

| Grenze | Wo | Trifft das Gateway? |
|---|---|---|
| `pendingPerIp` 64 offene Tunnel-Token je Adresse | `src/relay.js` | **ja, bei vielen Mandanten:** jede Instanz fragt Tunnel zu ihren Geräten an; ein Token bleibt bis zu 20 s offen, wenn das Gerät nicht antwortet (Handy schläft, Steuerverbindung noch nicht als tot erkannt). Nach einem Neustart von Node oder Gateway fragen alle Instanzen zugleich – ab grob 30 Mandanten mit mehreren Geräten kann das 64 erreichen; dann `unavailable` und neuer Versuch nach 30 s (heilt sich, verzögert aber) |
| `perIp` 120 Weckrufe je Adresse und Minute | `src/fcm.js` (`/fcm/<Token>`) | **ja, bei vielen FCM-Geräten:** jede Instanz weckt ihre Geräte (höchstens alle 30 s je Gerät, Anrufe alle 5 s); hinter Caddy zählt `X-Real-IP` = die Adresse von messenger. 429 heißt: der nächste Versuch kommt mit der nächsten Runde (jede Minute) |
| `clientsPerIp` 256 Steuerverbindungen, `watchPerIp` 100 000 beobachtete Schlüssel je Adresse | `src/relay.js` | **erst bei Hunderten Mandanten:** jede Instanz hält eine Steuerverbindung |
| `perAddress` 120 Weckrufe je Adresse und Minute über den Node | `src/wake.js` | nein – das Gateway weckt seine Geräte selbst (FCM: siehe oben) |
| `connectsPerMinute`, `maxTunnelsPerClient` | `src/relay.js` | nein – je Verbindung bzw. Schlüssel, jede Instanz hat ihren eigenen |
| `dirClaimsPerIpPerDay`, `dirLookupsPerIpPerDay` | `src/relay.js` | nein – das Gateway nutzt das Verzeichnis nicht |
| `bytesPerIpPerDay` (Postfach) | `src/mailbox.js` | nein – das Gateway legt nichts im Postfach ab |
| `perAddress` 64 (WebSocket) | `src/ws.js` | nein – das Gateway verbindet sich per TCP |

Darum der Node-Schalter `--exempt-addresses <a,…>` (IPv6 je /64): Für diese Absender gelten `pendingPerIp`, `clientsPerIp`,
`watchPerIp`, die Weckruf-Grenzen je Adresse (FCM, APNs, Node) und die Postfach-Grenzen `boxesPerIpPerDay` und
`inFlightPerIp` nicht; Grenzen je Verbindung, Schlüssel bzw. Token und insgesamt bleiben. Standard: keine. Auf messenger passt am
genauesten: Gateway mit `--node 127.0.0.1:47480 --advertise mesh-node1.3xd.eu:47480` (Node auf demselben Rechner) und am
Node `--exempt-addresses 127.0.0.1,10.0.0.8,2002:dc3::8` (für FCM zählt die Adresse, mit der messenger beim Router-Caddy
ankommt – vermutlich 10.0.0.8 bzw. 2002:dc3::8; vor dem Einschalten mit einem Weckruf prüfen).
Läuft das Gateway weiter über `mesh-node1.3xd.eu:47480`, sieht der Node die Adresse des Router-Masquerade – die teilen sich
alle Geräte im eigenen Netz, die Ausnahme gälte dann auch für sie. Außerhalb des Codes: ntfy (`push-gateway…`) begrenzt
Anfragen je Absender ebenfalls (Standard 60 auf einmal, dann eine je 5 s); bei vielen Mandanten mit ntfy-Geräten dort
`visitor-request-limit-exempt-hosts` um die Adresse von messenger ergänzen (Matrix-Stack des Nutzers – nur mit Absprache).

### Kompatibilitätsmodus (Übergang bis zur App mit Bridge-Unterstützung)

Standard **aus** (`--compat on` bzw. `/kompat an` im Chat mit der Bridge). Dann bekommen Geräte ohne
`FEATURE_NETWORKS` die Netz-Nachrichten als Text des Bridge-Kontakts: `[WA] Name: Text`, in Gruppen
`[WA] Gruppe › Name: Text`, auf dem Handy selbst Geschriebenes `[WA] Ich → Name: Text`. Die ID ist die
Ereignis-ID – so passen Bearbeiten, Löschen und Reaktionen aus dem Netz auf genau diese Nachricht.
Schreiben: `@Name Text` (Name, Teil davon, Nummer aus `/chats`, Telefonnummer; `@"Name mit Leerzeichen"`),
ohne `@` an den zuletzt benutzten Chat, Antworten und Reaktionen auf eine `[WA]`-Nachricht an deren Chat.
Zustand eigener Nachrichten: ✓ beim Gateway, ✓✓ vom Netz angenommen (die Quittung hält das Gateway bis
`net.ack` zurück), blau im Netz gelesen; Fehler kommen als Hinweis. Befehle: `/hilfe`, `/status`,
`/chats`, `/an`, `/kompat an|aus`, `/entkoppeln ja`. Ohne Kompatibilitätsmodus antwortet das Gateway auf
Text nur mit einem Hinweis.

### Dateien (`--data`, auf messenger: `/opt/meshup-gateway/data`, Systembenutzer `meshup-gateway`, 0700)

| Datei | Inhalt |
|---|---|
| `identity-b.json` | Schlüssel B – wer ihn hat, ist die Bridge |
| `owners.json` | Konto A, zuletzt geprüfte Geräteliste, Widerrufe, je Gerät Push-Adresse und Fähigkeiten |
| `pairing.json` | laufende Kopplung: Prüfsumme des Geheimnisses, Ablauf, Fehlversuche |
| `state.json` | Spiegel der Chats, Ghosts und Logins aller Bridges mit Herkunft (`origin`) und eigenen Chat-IDs bei Kollisionen (`aliases`), je Bridge (`bridges.<name>`) Socket und letztes hello – geschrieben nur, wenn sich der Spiegel ändert. Trägt zusätzlich eine Kopie von `hot.json` und `links.json` (Stand beim Schreiben, beim Beenden aktuell): Ein älteres Gateway liest die Datei nach dem Zurückrollen wie früher |
| `hot.json` | offene Sendungen (je mit Bridge), zurückgehaltene Quittungen, Umfragen, Zuordnungen des Kompatibilitätsmodus – gilt beim Laden, wenn sie mindestens so neu ist wie `state.json` |
| `links.json` | je Bridge Instanz und `lastSeq`, vor jeder Bestätigung an die Bridge geschrieben; bei gleicher Instanz gilt beim Laden die höhere `seq` aus beiden Dateien |
| `seen.json` | an B zugestellte Umschläge (ID → Quittungsgeheimnis), 14 Tage; gebündelt geschrieben (höchstens alle 2 s) |
| `queue/` | verschlüsselte Warteschlange je Gerät |
| `media/` | Medien-Speicher: `media.json` (Angebote, Bitfelder, Zustände; „zuletzt benutzt“ nur alle zehn Minuten gesichert, Angebote ohne Blob 30 Tage nach der letzten Nutzung gelöscht), `blobs/<Datei-ID>.bin` (verschlüsselte Blöcke), Profilbilder. Uploads der Geräte gehen blockweise entschlüsselt direkt zur Bridge, ohne Klartext auf der Platte (ein altes `plain/` löscht der Start) |
| `control.sock` | Steuer-Socket für `pair`, `status`, `notify`, `unpair`, `reserve`, `tenants`, `tenant-delete`, `open` (0600; systemd: `/run/meshup-gateway/`) |
| `tenants.json` | Mandanten (nur mit `tenant.v1`, Version 2): je ID Zustand (`reserved`, `bound`, `deleting`), Zeiten und Fristen, SHA-256 des Kontos, je geweckter Bridge Socket und Token des Kindprozesses (`bridges`); dazu `open` (Notschalter der Seite) |
| `tenants/<id>/` | Datenordner eines Mandanten (0700) – darin dieselben Dateien wie hier, mit eigenem Schlüssel B_i (in `state.json` auch die schlafenden Bridges mit ihrer Vorlage) |
| `provision.sock` | nur mit `--provision` (systemd: `/run/meshup-gateway-provision/provision.sock`, Ordner 0750 und Socket 0660 mit Gruppe `meshup-provision`): `capacity` und `reserve` für die Seite |

Inhalte protokolliert das Gateway nicht – nur Kurzkennungen, Typen und Zustände.

### Betrieb auf `messenger` (Entwurf, nicht installiert)

[deploy/gateway/meshup-gateway.service](deploy/gateway/meshup-gateway.service) (`DynamicUser`,
`StateDirectory`, gemeinsame Gruppe `meshup-link` mit dem Bridge-Socket, Härtung wie beim Node),
[deploy/gateway/install.sh](deploy/gateway/install.sh) (`./deploy/gateway/install.sh messenger`) und das
Hilfsskript `meshup-gateway` (`pair`, `status`, `notify` als root über den Steuer-Socket). Das Token des
Bridge-Links gehört nach `/etc/meshup-gateway.env` (`MESHUP_GATEWAY_BRIDGE_TOKEN=…`, 0600, Vorlage
[deploy/gateway/meshup-gateway.env.example](deploy/gateway/meshup-gateway.env.example)).

**Gateway-Code aktualisieren:** [deploy/gateway/deploy-src.sh](deploy/gateway/deploy-src.sh) spielt nur geänderte und
neue Dateien aus `relay/src` ein – statt alles per `install.sh` zu kopieren:

```bash
relay/deploy/gateway/deploy-src.sh messenger --dry-run   # nur vergleichen und den Plan zeigen
relay/deploy/gateway/deploy-src.sh messenger
```

1. Lokal muss `relay/src` committet sein (die Sicherung heißt nach dem Commit).
2. sha256 aller Dateien unter `relay/src` und `/opt/meshup-gateway/src`; Sicherungsdateien auf dem Server (`*.bak*`,
   `*.vor-*`) zählen nicht. Angezeigt werden geänderte, neue und Dateien, die nur auf dem Server liegen (bleiben liegen).
   Die geänderten `.js`-Dateien prüft `node --check` lokal.
3. Hochladen in einen Ordner unter `/root`, dort `node --check` mit dem Node des Servers – scheitert das, ändert sich nichts.
4. Sicherung `/root/meshup-gateway.vor-<commit>-<zeit>.tar.gz` (ganzes `src`, 0600).
5. Einspielen mit Eigentümer und Rechten der vorhandenen Datei (auf messenger `matrix:matrix 644`; neue wie
   `src/index.js`), je Datei über eine temporäre Datei und Umbenennen.
6. `systemctl restart meshup-gateway`, dann `is-active`, Fehlerzeilen (`journalctl -p err`) seit dem Neustart und bis zu
   60 s warten, bis so viele „Bridge-Link … verbunden“ im Journal stehen, wie `MESHUP_GATEWAY_BRIDGE_SOCKET` in
   `/etc/meshup-gateway.env` Sockets nennt. Scheitert eine Prüfung, endet das Skript mit 1 und nennt den Rückweg
   (`tar -C /opt/meshup-gateway -xzf <Sicherung> && systemctl restart meshup-gateway`). Ist alles in Ordnung, löscht es die
   älteren Sicherungen aus Schritt 4, nur die neue bleibt.

Umgebung: `MESHUP_SSH`, `MESHUP_GATEWAY_BASE`, `MESHUP_GATEWAY_UNIT`, `MESHUP_BACKUP_DIR`, `MESHUP_WAIT` (Standardwerte
im Kopf des Skripts). `package.json`, die Unit und `meshup-gateway` aktualisiert weiter `install.sh`.

Zweite Bridge (Snapchat) auf `messenger` – nur Gateway-Seite, die Bridge-Instanz selbst kommt aus dem Bridge-Repo:

1. Snapchat-Instanz der Bridge mit eigenem Socket `/run/meshup-bridge-snapchat/link.sock` (Modus 0660, Gruppe
   `meshup-link` wie die WhatsApp-Bridge, sonst deren Gruppe in `SupplementaryGroups=` ergänzen) und eigenem `link.token`.
2. In `/etc/meshup-gateway.env`:
   `MESHUP_GATEWAY_BRIDGE_SOCKET=/run/meshup-bridge/link.sock,snapchat=/run/meshup-bridge-snapchat/link.sock` und
   `MESHUP_GATEWAY_BRIDGE_TOKEN_SNAPCHAT=…` (`MESHUP_GATEWAY_BRIDGE_TOKEN` bleibt das der WhatsApp-Bridge). Die Unit im
   Repo nennt `--bridge-socket` nicht mehr (ein Schalter ginge der Umgebung vor) und gibt `/run/meshup-bridge-snapchat`
   frei (`ReadWritePaths=… -/run/meshup-bridge-snapchat`); mit der älteren Unit stattdessen den Schalter dort erweitern.
3. `systemctl restart meshup-gateway`; im Protokoll „Zustand der bisherigen Bridge übernommen als Bridge „main““ (nur beim
   ersten Start), dann beide Bridge-Links verbunden; `meshup-gateway status` zeigt beide unter `bridges`. Neu koppeln ist
   nicht nötig, die Apps bekommen ein NetHello mit Snapchat dazu. Zurück: die Zeile entfernen – der Zustand der zweiten
   Bridge bleibt in `state.json`, ihre Chats erscheinen nicht mehr in neuen Schnappschüssen.

### Tests

`test/vectors.test.js` prüft den Protokoll-Nachbau gegen Vektoren aus den Kotlin-Quellen der App
(`test/vectors/kotlin.json`, erzeugt von `app/src/test/…/mesh/GatewayVectorsTest.kt`: Noise X, Umschläge,
Payloads Byte für Byte, Hello, Gerätelisten, XEdDSA, SecureLink) und das CBOR des Bridge-Links gegen die
Vektoren der Bridge. `test/gateway.test.js` spielt Kopplung, Fan-out, Widerruf, Warteschlange über einen
Neustart, Weckrufe, Bridge-Link und Kompatibilitätsmodus mit echtem Node, simulierter Bridge
(`test/fake-bridge.js`) und simulierten Geräten (`test/sim-device.js`) durch; `test/gateway-media.test.js`
Medien in beide Richtungen, Abruf erst auf Anfrage, „abgelaufen“ und Nachfordern, Verlauf mit `NetSync` und
Profilbilder – die Geräte sprechen dort das Datei-Protokoll der App (`test/sim-files.js`); `test/gateway-status.test.js`
Status in beide Richtungen (Text mit Farbe, Bild, Video auf Abruf, Restlaufzeit, Status wecken nicht, Löschen,
Antwort, gesehen). `test/gateway-multi.test.js` spielt zwei Bridges (WhatsApp und Snapchat) durch: Konfiguration,
NetHello, Routing, Features je Bridge, Ausfall, gleiche Chat-IDs, Umstellung eines Zustands mit einer Bridge und
`cookielogin.v1`. `test/gateway-tenants.test.js` spielt Mandanten mit zwei Bridges (WhatsApp, Signal) durch (die
FakeBridge startet je Mandant eine weitere als „Kindprozess“ mit eigenem Token): Koppeln → NetHello mit allen Netzen
(schlafend) → `net-login-start` weckt nur die Bridge des Netzes, der Login-Schritt kommt an; `capacity` beim Wecken;
Anfragen, die nicht wecken; Erreichbarkeit schlafender Bridges; Neustart; später eingeschaltetes `tenant.v1`; Haken
`taken`; `--tenant-max`, `closed`/`busy`/`rate`/`unknown`; Fristen über alle Netze mit Fake-Uhr; Löschen an allen geweckten
Bridges; Abgleich mit `tenant.list`; Migration von `tenants.json` Version 1; `provision.sock`, `control.sock` und das
unveränderte Verhalten ohne `tenant.v1`.
