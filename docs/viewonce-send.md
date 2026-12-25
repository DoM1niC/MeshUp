# „Einmal ansehen“ in Netz-Chats senden (`viewoncesend.v1`)

Vertrag zwischen App (Android und Computer), Gateway und Bridge für das **Senden** von Einmal-Ansichten (Foto, Video,
Sprachnachricht zum einmaligen Ansehen bzw. Anhören) in Netz-Chats. Stand 2026-11-09, Bridge-Link 1.24. Empfangen geht
schon seit Bridge-Link 1.21 (`viewonce.v1`, [netze.md](netze.md#medien) „Einmal ansehen empfangen“) und bleibt, wie es ist.

Code: Gateway `meshup_node/gateway/src/gateway/gateway.js` (`netSend`, `uploadMedia`, `viewOnceSendProblem`, `sentMediaFields`),
`meshup_node/gateway/src/gateway/translate.js` (`viewOnceKind`, `viewOnceSource`, `viewOnceToContent`), `meshup_node/gateway/src/gateway/bridgelink.js`
(Feature); Bridge (Repo `meshup-bridge`) `pkg/link/viewoncesend.go`, `internal/linkbridge/viewoncesend.go`,
`internal/wahybrid/viewonce.go`, `pkg/meshupconn/netcontent.go` (`InboundEvent`), `pkg/signalconn/connector.go` (Quittung
VIEWED), Bridge-Link `docs/bridge-link.md` §5.20.

**Inhalt:** [Feature](#feature) · [Netze](#netze) · [Senden](#senden) · [Ergebnis und Echo](#ergebnis-und-echo) ·
[Geöffnet](#geöffnet) · [Fehler](#fehler) · [Ältere Gegenseiten](#ältere-gegenseiten) · [Grenzen](#grenzen)

## Feature

Die App bietet „Einmal ansehen“ in einem Netz-Chat nur an, wenn **alle drei** zutreffen:

1. `NetHello.features` enthält **`viewoncesend.v1`**. Das Gateway nennt es, sobald mindestens eine Bridge es nennt; die
   Bridge nennt es nur, wenn ihr Netz Einmal-Ansichten senden kann (netzabhängig wie `videonote.v1`).
2. Das Netz des Chats trägt in `NetHello.networks[].caps` (JSON) **`"viewOnceSend": true`**. Optional
   **`"viewOnceKinds": ["image", "video", "voice"]`** – welche Arten das Netz annimmt: `image` = Foto, `video` = Video,
   `voice` = Sprachnachricht. **Fehlt `viewOnceKinds`, gelten `image` und `video`.** Die Features im NetHello gelten für
   alle Bridges zusammen; welches Netz es kann, sagen nur die Caps.
3. Der Chat schließt es nicht aus: **`NetChat.caps.viewOnceSend: false`** heißt „in diesem Chat nicht“ (Telegram: Gruppen,
   Kanäle, „Gespeicherte Nachrichten“, Bots). Fehlt das Feld, gilt, was das Netz sagt. Im Status-Chat (`kind: "status"`)
   gibt es nie eine Einmal-Ansicht.

Das Gateway prüft dasselbe noch einmal und antwortet selbst mit `unsupported`, wenn etwas fehlt – die Sendung erreicht
die Bridge dann nie (siehe [Fehler](#fehler)).

## Netze

| Netz | `viewOnceSend` | `viewOnceKinds` | Chats | Weg in der Bridge |
|---|---|---|---|---|
| WhatsApp (eigene Bridge) | ✔ | `image`, `video`, `voice` | Einzelchats und Gruppen | direkt über whatsmeow: Medium mit `viewOnce: true` in `viewOnceMessageV2` (Sprachnachricht in `viewOnceMessageV2Extension`), wie die offiziellen Apps |
| Signal | ✔ | `image`, `video` | Einzelchats und Gruppen | Connector (mautrix-signal) mit `com.beeper.view_limited` `{type: count, count: 1}` |
| Telegram | ✔ | `image`, `video`, `voice` | nur Einzelchats mit Menschen (sonst `caps.viewOnceSend: false` am Chat) | Connector (mautrix-telegram), TTL „einmal“ |
| Matrix, Discord, LinkedIn, Steam, Snapchat | – | – | – | – (Matrix-Clients beachten `com.beeper.view_limited` meist nicht; über mautrix-whatsapp in Matrix geht es nicht) |

Empfangen bei WhatsApp bleibt unmöglich: WhatsApp liefert Einmal-Ansichten nie an verknüpfte Geräte (daran ändert
`viewoncesend.v1` nichts).

## Senden

**App → Gateway:** `NetSend {chatId, txn, inner}` mit `inner` = `Payload.Message` **genau wie an MeshUp-Kontakte**
(`ViewOnce.wrap` in der App):

- `viewOnce` = `ViewOnceMedia` mit **genau einem** Medium:
  - **Foto:** `viewOnce.image` (JPEG, mit `width`/`height`) – oder `viewOnce.file` (`FileOffer`) mit `mime` `image/…`
    (großes Foto).
  - **Video:** `viewOnce.file` mit `mime` `video/…`, ohne `thumbnail`. Das Gateway holt die Datei wie jedes Datei-Angebot
    mit dem Datei-Protokoll von diesem Gerät.
  - **Sprachnachricht:** kurz `viewOnce.audio` (Opus in Ogg) mit `viewOnce.audioDurationMs` – lang `viewOnce.file` mit
    `mime` `audio/ogg` und `viewOnce.audioDurationMs > 0`.
  - `limitCount`/`limitMs` bleiben 0; oben in der Nachricht (`image`, `audio`, `file`, `album`, `link`) steht nichts,
    `id` = `txn`, kein `groupId`.
- **Kein `text`:** Die App schickt an Netz-Chats weder Bildunterschrift noch Hinweis für ältere Versionen; steht doch einer
  da, verwirft das Gateway ihn (WhatsApp und Signal zeigen bei Einmal-Ansichten keine Bildunterschrift). Ebenso ohne
  Wirkung: `mentions`, `link`, `album`, `forwarded`, `waveform`, `sticker`.
- `replyTo` (und `thread`) gehen mit – außer bei **Signal**: Signal nimmt keine Einmal-Ansicht als Antwort; die Bridge lässt
  den Bezug dort weg, das Echo zeigt die Nachricht ohne Zitat. `expiresInMs` (verschwindende Nachrichten) geht mit.
- GIFs und Sticker gehen nicht als Einmal-Ansicht.

**Gateway → Bridge:** `net.send` mit `inner = {type: "msg", media: {…}, viewOnce: true}` (ohne `text`), `media` wie bei
jeder Sendung mit Medium (`media.put` vorher): `kind` `image`, `video` bzw. `audio` mit `voice: true`. Die Bridge
behandelt fehlendes `viewLimit` als `{count: 1}`; eine andere Begrenzung lehnt sie ab.

**Bridge:** Signal und Telegram bekommen das Medium mit `com.beeper.view_limited {type: count, count: 1}` über ihren
Connector; WhatsApp geht am Connector vorbei (mautrix-whatsapp kennt ausgehend keine Einmal-Ansicht) als Medium mit
`viewOnce: true` in der Hülle `viewOnceMessageV2` (Sprachnachricht: `viewOnceMessageV2Extension`), ohne Bildunterschrift
und ohne Vorschaubild. Andere Netze: `unsupported`.

## Ergebnis und Echo

- `NetAck` wie bei jeder Sendung (`ok`, `eventId`, bzw. `error`).
- **Echo:** `NetEvent` mit `fromMe: true` und der `txn` – `inner` ist eine `Payload.Message` mit `viewOnce`
  (`ViewOnceMedia` mit dem Medium, wie das sendende Gerät es schickte, `limitCount: 1`; im `text` der Hinweis für ältere
  Apps) – genauso, wie eine empfangene Einmal-Ansicht aus dem Netz aussieht (`viewonce.v1`). Die anderen eigenen Geräte
  bekommen dasselbe Echo; sie behandeln es als eigene Einmal-Ansicht (der Absender öffnet sie nicht mehr, wie in
  MeshUp-Chats). Nie als gewöhnliches Medium.
- Antwortet die Bridge nicht mit Erfolg, bleibt die Nachricht „nicht gesendet“ (erneut senden möglich).

## Geöffnet

Öffnet der **Empfänger** die Einmal-Ansicht, kommt `NetReceipt` (`net-rr`) mit **`opened: true`**, `reader` = der Kontakt,
`upTo` = genau diese Nachricht (wie bisher bei `viewonce.v1`; die App zeigt „Geöffnet“). Je Netz:

- **WhatsApp:** ja. WhatsApp meldet eine geöffnete Einmal-Ansicht mit der Quittung „played“; die Bridge erkennt ihre
  eigenen Einmal-Ansichten (sie merkt sich jede gesendete dauerhaft) und macht daraus `opened` (statt `played`). In Gruppen
  kommt es je Mitglied.
- **Signal:** ja. Signal meldet es mit der Quittung VIEWED (nur, wenn der Kontakt Lesebestätigungen an hat); mautrix-signal
  verwirft sie, die Bridge greift sie vorher ab. Ebenso je Mitglied in Gruppen.
- **Telegram:** noch nicht – mautrix-telegram übergeht `UpdateReadMessagesContents` an eigenen Nachrichten. Die App zeigt
  dort nur „gelesen“.

Die eigene, gesendete Einmal-Ansicht öffnet die App nicht (`NetRead` mit `opened` nur für empfangene).

## Fehler

`NetAck` mit `ok: false`, `error.code` **`unsupported`**, `retryable: false`, Meldung deutsch – vom Gateway selbst, bevor
irgendetwas hochgeladen wird:

| Fall | Meldung |
|---|---|
| Bridge des Chats ohne `viewoncesend.v1` (etwa eine ältere) | „„Einmal ansehen“ kann die Bridge für WhatsApp nicht senden“ |
| Netz ohne `caps.viewOnceSend` | „„Einmal ansehen“ gibt es bei Matrix nicht“ (Name des Netzes aus dem hello) |
| Chat mit `caps.viewOnceSend: false` bzw. Status-Chat | „„Einmal ansehen“ geht in diesem Chat nicht“ |
| Art nicht in `viewOnceKinds` | etwa „Sprachnachrichten zum einmaligen Anhören gibt es bei Signal nicht“ |
| kein bzw. kein passendes Medium (Datei, GIF, Sticker) | „Als „Einmal ansehen“ gehen nur Fotos, Videos und Sprachnachrichten“ |

Dieselben Prüfungen macht die Bridge noch einmal (Meldungen mit Punkt am Ende); bei Signal und Telegram prüft sie dazu die
Fähigkeiten des Chats so, wie bridgev2 es täte. Lehnt das Netz trotzdem ab (etwa Telegram bei einem zu großen Foto, das nur
als Dokument ginge), kommt `unsupported` von der Bridge. Sonst die üblichen Fehler (`too_large`, `network_error`,
`not_logged_in`, …). Die App zeigt die Nachricht als nicht gesendet mit dem Grund.

## Ältere Gegenseiten

- **Bridge vor 1.24** (ohne `viewoncesend.v1`): Das Gateway sendet nichts und antwortet `unsupported` wie bisher.
- **Gateway vor 1.24:** nennt `viewoncesend.v1` nicht – die App bietet „Einmal ansehen“ in Netz-Chats nicht an (sonst
  antwortete das Gateway „„Einmal ansehen“ geht nicht über die Bridge“).
- **App vor 1.24:** schickt keine Einmal-Ansicht an Netz-Chats; ein Echo von einem anderen Gerät zeigt sie wie eine
  empfangene Einmal-Ansicht aus dem Netz (`viewonce.v1`) bzw. – ganz alt – nur den Hinweistext.

## Grenzen

- WhatsApp nimmt von verknüpften Geräten Einmal-Ansichten an (WhatsApp Web kann sie senden); der genaue Aufbau
  (`viewOnceMessageV2` bzw. für Sprachnachrichten `viewOnceMessageV2Extension`) folgt den offiziellen Apps und ist live zu
  prüfen.
- Ein großes WhatsApp-Video (ab 16 MiB) geht gestreamt wie andere große Videos, ebenfalls als Einmal-Ansicht.
- „Geöffnet“ bei Telegram fehlt, solange mautrix-telegram die Meldung an eigenen Nachrichten übergeht.
- Signal nimmt keine Einmal-Ansicht als Antwort: Die Bridge schickt sie dort ohne Zitat (statt sie abzulehnen); das Echo zeigt
  sie ohne `replyTo`.
