# MeshUp Mesh-Node

Verbindet MeshUp-Geräte über Netzgrenzen hinweg (Internet, Mobilfunk), wenn sie sich nicht
direkt per WLAN oder Bluetooth finden. Der Node vermittelt verschlüsselte Tunnel zwischen zwei
Geräten; darin läuft die normale Ende-zu-Ende-Verbindung der App. Nachrichten, Kontakte oder
Gerätelisten legt er nicht ab.

**Was er speichert:** seinen eigenen Schlüssel (`identity.json`) und – nur wenn Nutzer es in der
App einschalten – das freiwillige [Verzeichnis](#verzeichnis-kontakte-finden) (`directory.json`):
Prüfsummen von Telefonnummern bzw. E-Mail-Adressen mit dem MeshUp-Schlüssel dazu, damit andere
ihre Kontakte aus dem Adressbuch finden. Wer das als Betreiber nicht möchte, startet den Node mit
`--directory off`; dann speichert er außer seinem Schlüssel nichts.

Standard-Node der App: `mesh-node1.3xd.eu:47480`.

## Betrieb

```bash
node src/index.js --port 47480 --host :: --name mesh-node1 --data ./data --status-port 47481
node src/index.js … --directory off   # ohne Verzeichnis
./deploy/install.sh router            # nach /opt/meshup_relay, systemd-Dienst meshup-relay
curl -s http://127.0.0.1:47481        # {"name":"mesh-node1","clients":…,"tunnels":…,"pending":…,"directory":…}
```

Keine Abhängigkeiten, Node.js ≥ 22. Tests: `npm test` (der Abgleich der Argon2id-Vektoren mit
OpenSSL läuft ab Node.js 24.7, darunter wird er übersprungen).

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

Die `dir-*`-Nachrichten schickt die App nur an Nodes mit `"dir"` in `features`; ältere Nodes
und solche mit `--directory off` ignorieren sie. Ältere Apps kennen sie nicht und merken nichts.

**Datenverbindung**: `MSHR` 0x02 + 16 Byte Token. Kommen beide Seiten mit demselben Token (binnen
20 s), reicht der Node die Bytes durch. Der Anfragende ist der Noise-Initiator der App-Verbindung.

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
