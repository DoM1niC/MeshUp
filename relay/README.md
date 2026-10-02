# MeshUp Mesh-Node

Verbindet MeshUp-Geräte über Netzgrenzen hinweg (Internet, Mobilfunk), wenn sie sich nicht
direkt per WLAN oder Bluetooth finden. Der Node **speichert keine Daten**: Er vermittelt nur
verschlüsselte Tunnel zwischen zwei Geräten; darin läuft die normale Ende-zu-Ende-Verbindung der
App. Nachrichten, Kontakte oder Gerätelisten legt er nicht ab – nur seinen eigenen Schlüssel.

Standard-Node der App: `mesh-node1.3xd.eu:47480`.

## Betrieb

```bash
node src/index.js --port 47480 --host :: --name mesh-node1 --data ./data --status-port 47481
./deploy/install.sh router        # nach /opt/meshup_relay, systemd-Dienst meshup-relay
curl -s http://127.0.0.1:47481    # {"name":"mesh-node1","clients":…,"tunnels":…,"pending":…}
```

Keine Abhängigkeiten, Node.js ≥ 22. Tests: `npm test`.

## Protokoll

**Steuerverbindung** (TCP): `MSHR` 0x01, dann Noise_XX_25519_ChaChaPoly_SHA256 mit Prolog
`MeshUp-relay/1` (je Nachricht `u16-Länge | Bytes`). Nachricht 2 trägt `{name, version}`,
Nachricht 3 `{version}`. Der statische Schlüssel des Geräts ist sein MeshUp-Schlüssel. Danach
JSON in verschlüsselten Stücken wie in der App (`u16-Länge | Chiffretext`, Klartext
`Flag | ≤ 60000 Byte`).

| Gerät → Node | Node → Gerät |
|---|---|
| `{t:"watch", keys:[hex…]}` – Kontakte, deren Erreichbarkeit interessiert | `{t:"online", keys}` – davon gerade verbunden |
| `{t:"connect", key, ref}` – Tunnel anfragen | `{t:"presence", key, online}` – Änderung |
| `{t:"ping"}` / `{t:"pong"}` | `{t:"ready", ref, token}` / `{t:"incoming", from, token}` / `{t:"unavailable", ref}` |

Erreichbarkeit meldet der Node nur, wenn beide Geräte einander beobachten (Kontakte). Tunnel
kann jedes Gerät anfragen (z. B. erste Kontaktaufnahme) – begrenzt auf 120 Anfragen pro Minute;
die App des Gegenübers entscheidet, ob sie annimmt (blockierte Kontakte nicht).

**Datenverbindung**: `MSHR` 0x02 + 16 Byte Token. Kommen beide Seiten mit demselben Token (binnen
20 s), reicht der Node die Bytes durch. Der Anfragende ist der Noise-Initiator der App-Verbindung.
