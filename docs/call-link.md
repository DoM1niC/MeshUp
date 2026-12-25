# Call-Link 1.0 – Anrufe über die Bridge in MeshUp führen

Stufe 3 der WhatsApp-Anrufe („Bridge in der Mitte“): Die Bridge ist für MeshUp eine vollwertige Anruf-Gegenstelle. Sie
spricht selbst `CallSignal` (Frame `CALL_SIGNAL` 0x40) und `CALL_AUDIO` (0x41) der App. Das Gateway ist die Weiche zwischen
den Geräten des Besitzers und der Bridge. Dafür gibt es je Bridge einen eigenen Unix-Socket, den **Call-Link** (`call.sock`).
Er ist getrennt vom Bridge-Link (`link.sock`), weil die Bridge dort Anfragen synchron abarbeitet und das Gateway dauerhafte
Nachrichten seriell hinter Medien verarbeitet.

```
App ──Noise/TCP── Mesh-Node ── Gateway ──unix call.sock── Bridge ──SRTP── WhatsApp
      CALL_SIGNAL 0x40  ───────▶  SIG  key|CallSignal  ──▶  meshcall.Session ⇄ meowcaller
      CALL_AUDIO  0x41  ◀──────▶  AUD  key|165 B       ◀─▶  ADPCM ⇄ PCM16 ⇄ MLow
                                  CTL  hello, devices, dev, wake, media, stat, ping, bye
```

Umgesetzt im Gateway: `meshup_node/gateway/src/gateway/calllink.js` (Client), `meshup_node/gateway/src/gateway/calls.js` (Weiche),
Tests `meshup_node/gateway/test/calllink.test.js` und `meshup_node/gateway/test/gateway-callmedia.test.js` mit der Server-Attrappe
`meshup_node/gateway/test/fake-callbridge.js`. Die Bridge-Seite (Go, `pkg/calllink`; die Bausteine `pkg/meshcall` sind fertig, siehe
`docs/meshcall.md` der Bridge) muss genau hierzu passen.

**Inhalt:** [Aushandlung](#1-aushandlung-im-bridge-link-115-callv2) · [Socket und Rahmen](#2-socket-präambel-rahmen) ·
[CTL](#3-ctl-nachrichten) · [CallSignal](#4-callsignal-frame-0x40) · [Regeln Gateway](#5-regeln-gateway) ·
[Regeln Bridge](#6-regeln-bridge) · [Zeiten](#7-zeiten) · [Abläufe](#8-abläufe) · [Abweichungen](#9-abweichungen-vom-entwurf) ·
[Offen](#10-offene-punkte)

## 1. Aushandlung im Bridge-Link (1.15, `call.v2`)

| Stelle | Inhalt |
|---|---|
| hello Gateway → Bridge | `minor: 15`, `features` enthält `call.v2`. Fehlt es (älteres Gateway oder `--call-socket off` für diese Bridge), bietet die Bridge keine Anrufe an. |
| hello Bridge → Gateway | neues Feld `calls: {socket, proto, audio, video, group}`, nur wenn die Anruffunktion an ist **und** das Gateway `call.v2` nennt. `socket` ist ein absoluter Pfad, `proto` ist 1. Dazu `call.v2` in `features`. |
| Gateway | startet den Call-Link nur, wenn das hello `calls` mit `proto: 1` und absolutem `socket` trägt. `--call-socket` (je Bridge `auto`, `off` oder ein Pfad) kann den Pfad ersetzen oder den Call-Link abschalten. |
| `NetHello.features` an die App | `call.v2` nur, wenn beide Seiten es nennen, die Bridge `calls` angeboten hat und der Call-Link nicht abgeschaltet ist. |
| `NetCall.here` | `bool`, **letztes** Feld von `NetCall`, Standard `false`: in MeshUp angenommen, abgelehnt bzw. aus MeshUp gestartet. Nur für den Verlauf (dauerhaftes `net.event` wie call.v1). Das Gateway reicht es durch und schreibt für ältere Apps „WhatsApp-Anruf in MeshUp · 2:31“. |

Signale und Ton laufen **nie** über den Bridge-Link, weder flüchtig noch als `net.event`.

## 2. Socket, Präambel, Rahmen

- **Socket:** Unix-Stream, Modus 0660, Gruppe `meshup-link` (wie `link.sock`), etwa `/run/meshup-bridge/call.sock`. Die
  Bridge ist Server und hält **genau eine** Sitzung. Eine neue ersetzt die alte: an die alte `bye{reason:"replaced"}`, dann
  schließen.
- **Präambel** in beide Richtungen: `4d 53 48 43 01` („MSHC“, Version 1). Das Gateway schickt Präambel und `hello` sofort
  nach dem Verbinden, ohne auf die Präambel der Bridge zu warten. Falsche Präambel oder andere Version: Verbindung schließen.
- **Rahmen:** `u32 BE len | u8 kind | body`. `len` zählt `kind` und `body` und liegt zwischen 1 und 1 MiB (1 048 576).
  Alles andere ist ein Protokollfehler: Die Verbindung wird geschlossen.

| kind | Richtung | body | Ton je 20 ms |
|---|---|---|---|
| `0x00` CTL | ⇄ | CBOR-Map `{t: text, …}`, kerndeterministisch kodiert (wie im Bridge-Link). Gelesen wird jede gültige Kodierung. | – |
| `0x40` SIG | ⇄ | `key[32] \| CallSignal-CBOR` (Inhalt des Frames `CALL_SIGNAL`) | – |
| `0x41` AUD | ⇄ | `key[32] \| CALL_AUDIO` (`seq u16 BE \| predictor i16 LE \| index u8 \| 160 B`, 165 B) | 4 + 1 + 32 + 165 = **202 B** |
| `0x42` VID | ⇄ | reserviert für Stufe 4 (`key[32] \| CALL_VIDEO`). Das Gateway reicht es nur durch, wenn das hello der Bridge `video: true` sagt. | – |

`kind` ist absichtlich gleich dem `FrameType` der App. `key` ist der rohe 32-Byte-Schlüssel des Geräts. Ein SIG/AUD/VID mit
weniger als 32 Byte ist ein Protokollfehler. **Unbekannte `kind`s und unbekannte CTL-Typen werden überlesen**, das gilt auch
für unbekannte Felder. Spätere Erweiterungen sind additiv (`minor`).

Beispiele (Hex):

```
Präambel                 4d 53 48 43 01
CTL {t:"ping"}           00 00 00 09 00  a1 61 74 64 70 69 6e 67
SIG ACCEPT von Gerät d1… 00 00 00 33 40  d1 d1 … (32 B)  bf 66 63 61 6c 6c 49 64 62 63 31 64 74 79 70 65 03 ff
AUD seq 0x0102           00 00 00 c6 41  d1 d1 … (32 B)  01 02 <predictor i16 LE> <index> <160 B>   (202 B gesamt)
```

## 3. CTL-Nachrichten

Typen: `bstr32` = Byte-String mit 32 Byte (Schlüssel), `int`, `bool`, `text`. `?` = optional, fehlt bei Standardwert.

| t | Richtung | Felder | Bedeutung |
|---|---|---|---|
| `hello` | GW → BR | `proto: 1`, `minor: 0`, `client: text`, `token?: text`, `instance?: text`, `gateway: bstr32`, `owner?: bstr32` | Zuerst nach der Präambel. `token` = `link.token` der Bridge (wie beim Bridge-Link), `instance` = `bridge.instance` aus dem hello des Bridge-Links, `gateway` = Schlüssel B, `owner` = Konto A (fehlt vor der Kopplung). |
| `hello` | BR → GW | `proto: 1`, `minor: 0`, `bridge: text`, `maxActive: int`, `audio: bool`, `video: bool`, `group: bool` | Antwort, wenn die Bridge annimmt. Erst danach gelten SIG/AUD/VID; vorher überliest das Gateway sie. |
| `bye` | ⇄ | `reason: text` | `unauthorized` (Token falsch), `instance` (passt nicht), `no_link` (keine Bridge-Link-Sitzung mit `call.v2`), `proto`, `replaced`, `shutdown`. Danach schließt der Sender. |
| `ping` / `pong` | ⇄ | – | Beide Seiten pingen alle 5 s. Kommt 15 s lang **kein Byte**, gilt die Verbindung als tot. |
| `devices` | GW → BR | `devices: [dev…]` | Schnappschuss aller Geräte des Besitzers, gleich nach dem hello der Bridge (bei jeder Verbindung). Ersetzt den bisherigen Stand der Bridge. |
| `dev` | GW → BR | `key: bstr32`, `up: bool`, `features: int`, `wake: bool`, `name?: text` – oder `key`, `gone: true` | Änderung eines Geräts: verbunden bzw. getrennt, Hello-Bitfeld, weckbar (Push-Adresse registriert und erlaubt), Name aus dem Hello. `gone`: nicht mehr in der Geräteliste. |
| `wake` | BR → GW | `key: bstr32`, `callId: text` | Gerät dringend wecken: Push mit `TTL: 30`, `Urgency: high`, höchstens alle 5 s je Gerät. Tunnel sofort anfragen, ohne die gewöhnlichen Sperren. Ist das Gerät schon verbunden, meldet das Gateway nur `dev` erneut. |
| `media` | BR → GW | `key: bstr32`, `callId: text`, `on: bool` | Gerät telefoniert (bzw. nicht mehr) mit dieser Bridge. Davon hängt ab, ob das Gateway AUD vom Gerät weiterreicht und Massenverkehr zurückhält. Die Bridge schaltet `on` schon beim ACCEPT des Geräts (vor dem Annehmen im Netz); ab dann reicht das Gateway Ton durch. `off` gilt nur von derselben Bridge und für denselben Anruf. |
| `stat` | GW → BR | `key`, `callId`, `sent`, `dropped`, `recv`, `droppedBridge`, `queuedMax`, `lagP99?`, `lagMax?` | Alle 5 s während `media on`. `sent` bzw. `dropped` = AUD an das Gerät gesendet bzw. verworfen, `recv` = AUD vom Gerät, `droppedBridge` = an die Bridge verworfen (Stau), `queuedMax` = größter Rückstau im Socket zum Gerät in Byte, `lag*` = Verzögerung der Ereignisschleife des Gateways in ms. Die Zähler laufen seit `media on`. |

`dev`-Beispiel (CBOR-Diagnose): `{"t":"dev","key":h'd1…',"up":true,"features":127,"wake":true,"name":"Pixel"}`.

**Welche Geräte die Bridge anklingeln darf:** nur `features & 64` (`FEATURE_NET_CALLS`) **und** `up`. Ein schlafendes Gerät mit
`features & 64` und `wake` lässt sie wecken. Das Gateway reicht ohnehin nur an solche Geräte weiter.

## 4. CallSignal (Frame 0x40)

Der Frame enthält direkt die Klasse, ohne Hülle (`MeshEngine.sendCallSignal`: `Codec.cbor.encodeToByteArray(CallSignal…)`).
Die Kodierung ist wie kotlinx: Map unbestimmter Länge, Felder in Deklarationsreihenfolge, Standardwerte fehlen. Gelesen wird
nach Feldnamen, unbekannte Felder werden überlesen. Die Bridge darf kerndeterministisch kodieren, das lesen App und Gateway.

```
CallSignal { callId: text, type: int, reason: int = 0, video: bool = false, groupId: text? = null,
             members: [text]? = null, invited: [text]? = null, camera: bool = false, again: bool = false,
             net: NetCallRef? = null,                                    // net NEU (Stufe 3)
             upgrade: bool = false }                                     // upgrade NEU (Wechsel zu Video), letztes Feld
NetCallRef { chatId: text, callId: text? , login: text?, sender: text?, name: text?, network: text?,
             error: text?, where: text?, group: bool = false }
```

- `net.chatId` (Pflicht, sonst verwirft kotlinx das ganze Signal): Netz-Chat. Zwischen Gateway und Gerät gilt die ID des
  Gateways, zwischen Gateway und Bridge die der Bridge (siehe §5). Die Bridge schreibt `net` mit `chatId` in **jedes**
  Signal; die App lässt es bei RINGING, ACCEPT, END und RESUME weg (Gateway: Zuordnung, §5.2). `net.callId`: Anruf-ID des
  Netzes (eingehend im OFFER, ausgehend ab RINGING). `sender`: Ghost des Anrufers. `error`: Einzelheit bei
  `REASON_NET_FAILED` (`privacy`, `not_on_network`, `unsupported`, `media`, `busy_here`, `rate_limited`, `timeout`,
  `failed`, `server:<code>`). `where` bei END(ELSEWHERE): `phone` bzw. `meshup`.
- Typen, die die Bridge nutzt: OFFER 1, RINGING 2, ACCEPT 3, REJECT 4, END 5, RESUME 10 (`reason` = `STATE_WAITING` 0 bzw.
  `STATE_CONNECTED` 1); mit Video (Stufe 4) VIDEO_ON 6, VIDEO_OFF 7, KEYFRAME 8, VIDEO_SLOW 9.
- Gründe: 0 DECLINED, 1 BUSY, 2 ELSEWHERE, 3 DECLINED_ELSEWHERE, **4 NET_FAILED, 5 NET_UNAVAILABLE, 6 NO_ANSWER** (neu).
- **Wechsel zu Video mitten im 1:1-Anruf** (Ablauf §8): **VIDEO_REQUEST 16** (Absender möchte zu Video wechseln; seine Kamera
  läuft lokal schon als Vorschau, Bild geht erst nach der Annahme hinaus), **VIDEO_ACCEPT 17** (angenommen: ab jetzt `video`
  auf beiden Seiten, der Annehmende schaltet seine Kamera ein, danach wie gewohnt VIDEO_ON/VIDEO_OFF) und **VIDEO_DECLINE 18**
  (in beide Richtungen, `reason` 0 = vom Angefragten abgelehnt, 1 = vom Anfragenden zurückgezogen, 2 = abgelaufen). Das Feld
  **`upgrade`** (letztes Feld, nach `net`) setzen OFFER und ACCEPT von Versionen, die das verstehen; nur dann bietet die
  Gegenseite im Sprachanruf „Video“ an (ältere Versionen ignorieren unbekannte Typen). Die Bridge setzt es, wenn der Anruf im
  Netz Video kann. Die App setzt es außerdem in RESUME (falls das ACCEPT verloren ging) und im Gruppenanruf in INVITE, JOIN
  und PRESENT – die Bridge darf es dort weglassen bzw. überlesen.
- **Halten** zwischen MeshUp-Geräten (nicht über die Bridge): **HOLD 19** (Android hält den Anruf des Absenders, weil er ein
  anderes Gespräch angenommen hat – bis UNHOLD weder Ton noch Bild von ihm) und **UNHOLD 20**; im Gruppenanruf mit `groupId`
  an alle Teilnehmer. Nach RESUME bzw. PRESENT folgt HOLD erneut, solange gehalten wird. In einem Netz-Anruf schickt die App
  beides nicht – dort ist es nur still. Ältere Versionen ignorieren die Typen.
- Hello-Bit der App: **`FEATURE_NET_CALLS = 64`**.
- Gemeinsame Testvektoren: `meshup_node/gateway/test/vectors/call-signal-vectors.json`, eine Kopie von `pkg/meshcall/testdata/signal_vectors.json`
  der Bridge, erzeugt mit echtem kotlinx-serialization-cbor 1.11.0 (`gen-signal-vectors.sh`). Sie enthalten je Fall die
  Kodierung der App (`kotlin`), die der Bridge (`go`) und was kotlinx daraus liest. Das Gateway prüft beide Richtungen:
  `kotlin` lesen und Byte für Byte gleich schreiben, `go` lesen (`meshup_node/gateway/test/vectors.test.js`). Die App prüft dieselbe
  Datei (`app/src/test/resources/call_signal_vectors.json`, `NetCallSignalTest`). Seit dem Wechsel zu Video (Bridge 873edfe)
  35 Fälle, auch mit den Typen 16–18, allen Gründen von VIDEO_DECLINE und `upgrade` (mit und ohne `net`); die 25 älteren
  sind Byte für Byte gleich geblieben.

## 5. Regeln Gateway

1. **Nur Besitzergeräte.** Frames von fremden oder widerrufenen Geräten werden überlesen. An die Bridge geht nur, was von
   einer Verbindung mit Hello-Bit 64 kommt; von der Bridge geht nur etwas an verbundene Besitzergeräte mit Bit 64. Alles
   andere wird gezählt und verworfen. Ein schlafendes Gerät bekommt nichts nachgeliefert.
2. **Routing Gerät → Bridge (SIG):** `CallSignal` dekodieren (kaputt: überlesen). Mit `net.chatId` geht es an die Bridge des
   Chats (`bridges.forChat`). Ohne `net` gilt die Zuordnung (Gerät, `callId`) → Bridge; gibt es keine, geht es an den
   einzigen verbundenen Call-Link (etwa nach einem Neustart des Gateways). Die Zuordnung entsteht beim ersten Signal mit
   `net` bzw. beim ersten Signal der Bridge an das Gerät. Sie bleibt auch nach END bzw. REJECT, denn späte Signale zu
   beendeten Anrufen beantwortet die Bridge selbst (wie `CallManager.replyEnded`). Höchstens 1000 Zuordnungen (die älteste
   fällt zuerst), nur im Speicher.
3. **Chat-IDs:** Kollidiert eine Chat-ID zwischen zwei Bridges, trägt der Chat im Gateway eine eigene ID (`aliases`). Zur
   Bridge hin wird `net.chatId` mit `outChat` übersetzt, zum Gerät hin zurück (nur bekannte Aliase, ohne Nebenwirkung). **Nur
   wenn sich die ID ändert, wird neu kodiert** (kotlinx-Stil; unbekannte Felder fallen dabei weg – deshalb kennt das Schema
   des Gateways `upgrade`, `meshup_node/gateway/src/mesh/payload.js`). Sonst gehen die Bytes unverändert durch. Die Typen 16–18 (Wechsel zu
   Video) behandelt das Gateway wie jedes andere Signal: mit `net` an die Bridge des Chats, ohne über die Zuordnung, ohne
   Bridge überlesen (keine Ersatz-Antwort).
4. **Ton:** AUD vom Gerät geht nur an die Bridge, für die `media on` gilt, sonst wird er verworfen. Zur Bridge verwirft das
   Gateway AUD/VID, sobald im Socket mehr als 64 KiB ungeschrieben liegen. SIG und CTL verwirft es nie. Zum Gerät geht AUD
   über die gerade gültige Verbindung und wird verworfen, sobald mehr als 4608 B ungeschrieben im Socket liegen (etwa
   25 Pakete).
5. **Ersatz-Ablehnung** ohne passende Bridge oder ohne verbundenen Call-Link:
   - OFFER → REJECT mit `REASON_NET_UNAVAILABLE` (Bit 64 und `net` gesetzt), sonst `REASON_DECLINED`. Ein OFFER ohne `net` wird
     immer so abgelehnt und geht nie an eine Bridge.
   - RESUME → END(0).
   - Alles andere wird überlesen.
   - Die Antwort ist `{callId, type, reason}`.
6. **Echtzeitbetrieb** (zwischen `media on` und `off`):
   - Umschläge an das Gerät gehen nur, wenn im Socket weniger als 2 KiB liegen, und höchstens mit 32 KiB/s (8 KiB Vorrat).
     Umschläge über 64 KiB warten bis zum Ende.
   - `FILE_REQUEST` des Geräts wird zurückgestellt. Gleiche Anfragen zählen einmal, Anfragen älter als 30 s fallen weg. Nach
     dem Anruf beantwortet das Gateway die übrigen.
   - Kein INVENTORY bzw. WANT für andere Geräte.
   - `state.json` und `hot.json` werden alle 2 s statt alle 200 ms geschrieben, die Bestätigungen an die Bridge (davor
     `links.json`) gehen alle 2 s statt alle 50 ms.
   - Die Verzögerung der Ereignisschleife wird gemessen (`perf_hooks`): Stockungen ab 50 ms und eine Zusammenfassung je
     Minute kommen ins Log, der Wert steht in `status.calls.lag` und in `stat`.
   - Kommt 90 s lang in keiner Richtung Ton, beendet das Gateway den Echtzeitbetrieb selbst. Das ist eine Sicherung, falls
     `off` verloren geht.
7. **Abriss des Call-Links:**
   - Der Echtzeitbetrieb aller Geräte dieser Bridge endet. Danach greift die Ersatz-Ablehnung (Regel 5).
   - Neu verbunden wird nach 1 s, die Pause wächst bis 30 s; nach `bye{replaced}` wartet das Gateway mindestens 60 s.
   - Nach jedem neuen hello schickt das Gateway `devices`.
   - Fällt nur der Bridge-Link weg, bleibt der Call-Link bestehen. Gestoppt wird er erst, wenn ein neues hello des
     Bridge-Links kein `calls` mehr enthält.
8. **Geräte-Feed:**
   - `dev` geht sofort bei Verbindung bzw. Trennung, nach der Kopplung und bei einer neuen Geräteliste.
   - Andere Änderungen (Fähigkeiten aus Hüllen, Push-Adresse) gehen spätestens nach 2 s.

## 6. Regeln Bridge

1. **Annehmen:**
   - Präambel prüfen, dann hello.
   - `token` vergleicht die Bridge wie beim Bridge-Link (zeitkonstant).
   - Sie nimmt nur an, wenn gerade eine Bridge-Link-Sitzung mit `call.v2` besteht und `instance` zu ihrer Instanz passt.
     Sonst `bye` mit Grund und schließen.
   - Antwort: `hello`.
   - Genau eine Sitzung: Eine neue ersetzt die alte (`bye{replaced}`).
2. **Lesen:** in einer eigenen Goroutine, die nie blockiert. Sie verteilt nur in Kanäle je Anruf; Netzarbeit (WhatsApp) läuft
   in anderen Goroutinen.
3. **Schreiben:** eine Goroutine mit zwei Warteschlangen.
   - `ctl`: SIG und CTL, etwa 256 Einträge, verwirft nie. Läuft sie über, endet die Sitzung.
   - `aud`: AUD/VID, etwa 64 Einträge; bei Überlauf fliegt das älteste Paket.
   - SIG und CTL haben immer Vorrang.
   - Schreibfrist 2 s; wird sie überschritten, endet die Sitzung.
4. **Geräte:**
   - Den Stand aus `devices`/`dev` führen.
   - OFFER nur an `up && features & 64`; schlafende mit `wake` per `wake` wecken lassen.
   - Kommt während des Klingelns `dev{up:true}`, das OFFER an dieses Gerät nachschicken. Nach einem Abriss kommen keine
     Signale nach, die Bridge muss neu senden.
5. **Nach jedem (neuen) hello:**
   - Für jeden laufenden Anruf erneut `media{on:true}` schicken; das Gateway hat den Echtzeitbetrieb beim Abriss beendet.
   - Am Ende eines Gesprächs `media{on:false}`.
6. **Nachfrist:** Laufende Anrufe 50 s halten, wenn das Gerät oder der Call-Link weg ist; danach auflegen. RESUME
   beantworten (`STATE_CONNECTED` bzw. `STATE_WAITING`, sonst END bzw. REJECT).
7. **Ton zum Gerät:**
   - Im 20-ms-Takt senden.
   - `seq` je Anruf und Richtung monoton weiterzählen, auch über Sitzungswechsel. Die App verwirft Rücksprünge von mehr als
     0x8000.
   - Stille senden statt Lücken lassen.
   - Ohne Gerät nicht senden.
8. **Chat-IDs:** Die Bridge sieht und schickt nur ihre eigenen Chat-IDs. Die Übersetzung macht das Gateway.
9. **Unbekanntes überlesen** (kinds, CTL-Typen, Felder). `stat` dient nur der Diagnose (Log, Metriken).

## 7. Zeiten

| Wo | Wert |
|---|---|
| ping / tot | alle 5 s / nach 15 s ohne jedes Byte |
| hello der Bridge | binnen 10 s nach dem Verbinden, sonst trennt das Gateway |
| Neuverbinden (Gateway) | 1 s, verdoppelt bis 30 s; nach `replaced` ≥ 60 s |
| `stat` | alle 5 s während `media on` |
| dringendes Wecken | höchstens 1 je 5 s je Gerät, `TTL: 30`; Tunnel dringend 60 s lang |
| Echtzeitbetrieb ohne Ton | Ende nach 90 s |
| zurückgestellter `FILE_REQUEST` | höchstens 30 s alt |
| Bridge (Entwurf §4.4) | Klingeln 90 s, `client.Call` 20 s, Connecting 15 s, Nachfrist 50 s, Angebot höchstens 60 s alt |

## 8. Abläufe

**Eingehend:**
1. Die Bridge schickt `SIG(d, OFFER{callId, net{chatId, callId: waId, sender, name, network, login}})` an jedes
   `up`-Gerät mit Bit 64. Schlafende Geräte mit `wake` bekommen `CTL wake{d, callId}` und nach `dev{d, up}` ihr OFFER.
2. Das Gateway übersetzt bei Bedarf die Chat-ID, merkt sich (d, callId) → Bridge und gibt `CALL_SIGNAL` an d.
3. Die App antwortet RINGING, dann ACCEPT (ohne `net`); über die Zuordnung geht beides an die Bridge.
4. Die Bridge nimmt an und schickt `CTL media{d, callId, on}`. Ab jetzt läuft AUD in beide Richtungen; das Gateway hält
   Massenverkehr zu d zurück.
5. Auflegen: END von d an die Bridge bzw. von der Bridge an d. Dann `media{off}`, und das Gateway holt Zurückgehaltenes
   nach.

**Ausgehend:**
1. Die App schickt `OFFER{callId, net{chatId, login, network}}` an B.
2. Das Gateway wählt die Bridge nach `chatId`. Ohne verbundenen Call-Link antwortet es selbst mit REJECT(5).
3. Die Bridge antwortet RINGING bzw. ACCEPT mit `net.callId`, oder REJECT/END mit Grund 4 bzw. 6.

**Wechsel zu Video** (1:1, Sprachanruf läuft, die Gegenseite hat in OFFER bzw. ACCEPT `upgrade` gesagt; bei Netz-Anrufen
außerdem nur, wo der Chat `caps.call.video` nennt):
1. A tippt „Video“ (Kamera-Berechtigung vorher): `VIDEO_REQUEST` an das Gerät der Gegenseite, das im Anruf ist (Mehrgeräte:
   nur dieses). As Kamera läuft als Vorschau, gesendet wird nichts; A sieht „Warte auf …“ mit „Abbrechen“.
2. B sieht „<A> möchte zu einem Videoanruf wechseln“ mit „Wechseln“ und „Ablehnen“ (auch in der Leiste über der App und
   in der Anruf-Benachrichtigung), dazu ein Anklopf-Ton im Gespräch und kurzes Vibrieren – aus WhatsApp ist die Anfrage
   schnell wieder weg (das Handy zieht sie nach etwa 5 s ohne Antwort zurück, die Bridge meldet das als `VIDEO_DECLINE(2)`,
   ein Zurückziehen am Handy als `VIDEO_DECLINE(1)`).
3. Wechseln: B schickt `VIDEO_ACCEPT`, beide laufen ab jetzt als Videoanruf (`video` = true, Lautsprecher, Schlüsselbild
   per KEYFRAME in beide Richtungen), danach VIDEO_ON/VIDEO_OFF wie gewohnt. Ohne Kamera-Berechtigung nimmt B trotzdem an,
   dann ohne eigenes Bild.
4. Ablehnen: B schickt `VIDEO_DECLINE(0)`; A bleibt beim Ton und sieht kurz „Video abgelehnt – weiter als Sprachanruf“.
   Meldet B (etwa die Bridge, wenn WhatsApp nicht antwortet) `VIDEO_DECLINE(2)`, endet As Anfrage gleich mit „Keine
   Antwort – weiter als Sprachanruf“ statt erst nach 30 s.
5. Ohne Antwort nach **30 s**: A schickt `VIDEO_DECLINE(2)` und bleibt beim Ton („Keine Antwort …“). Bei B verschwindet die
   Anfrage damit – spätestens 35 s nach dem Eintreffen auch ohne dieses Signal.
6. Abbrechen (oder Kamera aus, solange gefragt wird): A schickt `VIDEO_DECLINE(1)`.
7. Gleichzeitig: Wer eine eigene offene Anfrage hat und `VIDEO_REQUEST` bekommt, wertet das als Annahme und schickt
   `VIDEO_ACCEPT` (beide wechseln). `VIDEO_ACCEPT` ist idempotent: Läuft schon Video, ändert es nichts; kommt `VIDEO_REQUEST`
   bei schon laufendem Video, antwortet man noch einmal mit `VIDEO_ACCEPT`.
8. Gekreuzt: Kommt `VIDEO_ACCEPT`, nachdem A abgebrochen hat bzw. die Anfrage abgelaufen ist, gilt es trotzdem – A wechselt
   (nach Abbrechen ohne eigene Kamera). Kommt bei B nach seinem `VIDEO_ACCEPT` noch ein `VIDEO_DECLINE(1/2)`, schickt B das
   `VIDEO_ACCEPT` noch einmal; so laufen am Ende beide als Videoanruf. Nach einer neuen Verbindung (RESUME) schickt A eine
   noch offene Anfrage noch einmal.
9. Anrufliste: Der Eintrag wird zum Videoanruf (`CallEntity.video`). Netz-Anrufe trägt weiter nur die Bridge ein.

**Gruppenanruf:** Kamera einschalten macht ohne Rückfrage einen Gruppen-Videoanruf daraus (wie bei WhatsApp) – bei
höchstens 4 Teilnehmern (mit allen, bei denen es noch klingelt) und wenn alle im Anruf in JOIN bzw. PRESENT `upgrade` gesagt
haben. Wer umschaltet, schickt PRESENT mit `video` an alle; wer ein JOIN bzw. PRESENT mit `video` oder ein VIDEO_ON bekommt,
schaltet ebenfalls um (ohne eigene Kamera). Gruppenanrufe gibt es über die Bridge nicht.

**Abriss:**
1. Der Call-Link fällt weg: Der Echtzeitbetrieb endet, die Ersatz-Ablehnung greift.
2. Das Gateway verbindet neu und schickt `devices`.
3. Die Bridge meldet `media on` erneut, die App schickt RESUME, und das Gespräch läuft weiter.

## 9. Abweichungen vom Entwurf

Grundlage: `entwurf_bridge-zentral.md` §3.1–§3.5 und §6.3 vom 2026-10-05 samt Nachtrag „Gateway mit mehreren Bridges“
(2026-10-09).

| Entwurf | Jetzt | Grund |
|---|---|---|
| Bridge-Link 1.10 | **1.15** | Seit dem Entwurf sind 1.10–1.14 erschienen. |
| `net` nach `camera` | **nach `again`** (letztes Feld) | `CallSignal.again` kam später dazu. Das letzte Feld hält die Kotlin-Reihenfolge stabil. |
| SIG byte-genau durchreichen, nur für die Ersatz-Ablehnung dekodieren | Gateway dekodiert jedes SIG, wählt die Bridge nach `net.chatId` und kodiert neu **nur bei kollidierender Chat-ID** | Nachtrag „mehrere Bridges“. Im Normalfall bleiben die Bytes gleich; beim Neukodieren fallen unbekannte Felder weg (selten, siehe §5.3). |
| `devices` im hello des Gateways | eigene CTL `devices` **nach dem hello der Bridge** | Wie gewünscht „Schnappschuss nach hello“. Die Bridge hat dann schon geprüft und angenommen; bei jeder Verbindung gibt es denselben Ablauf. |
| hello ohne Version | `minor: 0` in beiden hellos, `client` im hello des Gateways | Additive Erweiterungen ohne neue Präambel; Log und Fehlersuche. |
| `stat {key, dropped, queuedMax}` | zusätzlich `callId`, `sent`, `recv`, `droppedBridge`, `lagP99`, `lagMax` | Damit sich Verluste der Richtung und Stockungen des Gateways zuordnen lassen. |
| Gateway wartet nicht ausdrücklich | Präambel und hello sofort, ohne auf die Präambel der Bridge zu warten | Eine Rundreise weniger; die Bridge liest ohnehin erst die Präambel. |
| `FILE_REQUEST` bis zum Ende, höchstens 30 s | bis zum Ende zurückgestellt; Anfragen **älter als 30 s fallen weg** statt nach 30 s bedient zu werden | Blöcke sind 256–512 KiB groß; einer davon im Anruf staut den Ton für Sekunden. Die App fragt nach 20 s ohnehin erneut, nach dem Anruf beantwortet das Gateway die frischen Anfragen. |
| `flushDevice` gedrosselt | Wie im Entwurf (< 2 KiB, ≤ 32 KiB/s, > 64 KiB zurück); dazu kein INVENTORY/WANT und Bestätigungen an die Bridge alle 2 s | INVENTORY/WANT und das synchrone Schreiben vor jedem ack wären sonst ungebremster Massenverkehr bzw. Stockungen. |
| – | Sicherung: 90 s ohne Ton beendet den Echtzeitbetrieb | Ein verlorenes `media off` würde das Gerät sonst dauerhaft drosseln. |
| – | Signale ohne `net` und ohne Zuordnung gehen an den **einzigen** verbundenen Call-Link | Nach einem Neustart des Gateways kennt es keine Zuordnungen mehr. Die Bridge kennt ihre Anrufe und beantwortet Unbekanntes mit END. |
| Zuordnung (Gerät, Anruf) bis zum Ende | Sie bleibt nach END/REJECT (LRU, höchstens 1000) | Die Bridge beantwortet späte Signale zu ihren letzten 16 beendeten Anrufen selbst (`replyEnded`); dafür müssen sie bei ihr ankommen. |
| Vektoren in allen drei Repos (offen) | Vektoren der Bridge (echtes kotlinx 1.11.0) als Kopie im Gateway | Es gab keine Kotlin-Vektoren für `CallSignal`; die der Bridge kommen aus einer wörtlichen Kopie der Klasse. |
| OFFER ohne Bridge → REJECT | Zusätzlich: OFFER **ohne `net`** wird immer mit `REASON_DECLINED` abgelehnt, nie weitergereicht | Das ist ein Anruf beim Kontakt der Bridge selbst; den gibt es nicht. |
| Call-Link stoppen, wenn der Bridge-Link fällt? (offen) | Der Call-Link bleibt; gestoppt wird er erst bei einem hello ohne `calls` | Laufende Gespräche überstehen eine Störung des Bridge-Links. Ob sie neu annimmt, entscheidet die Bridge (`no_link`). |
| AUD von der Bridge nur bei `media on`? (offen) | Von der Bridge reicht das Gateway AUD an jedes verbundene Besitzergerät mit Bit 64 | Der Schlüssel steht im Rahmen, und die Bridge ist vertrauenswürdig. Gezählt wird trotzdem. |
| `wake` immer Push | Ist das Gerät verbunden, kommt nur `dev` erneut | Dann hat die Bridge einen veralteten Stand. |

## 10. Offene Punkte

**Bridge (Go):**
- `pkg/calllink`: Server nach §2, §3 und §6, mit Tests gegen dieselben Fälle wie `meshup_node/gateway/test/calllink.test.js` (Rahmung,
  Fehlerfälle, bye, Lebenszeichen, Vorrang).
- `pkg/meshcall` ist fertig (Signal mit `net`, Gründe 4–6, Vektoren). Noch einbauen: `Manager` an den Call-Link
  anschließen (`devices`/`dev` → `SetDevices`/`SetDevice`/`RemoveDevice`, Abriss → `LinkDown`, `media` und `wake` als CTL).
- Bridge-Link: `FeatureCallV2`, `calls` im hello nur mit `call.v2` vom Gateway, `NetCall.Here` (`cbor:"here,omitempty"`),
  Caps `call` in `net.chat`.
- Neues `media on` nach jedem hello, OFFER nachschicken nach `dev up`, Nachfrist 50 s.

**App:**
- `CallSignal.net` und `NetCallRef` in `Payload.kt` (net als letztes Feld nach `again`), Gründe 4–6,
  `Hello.FEATURE_NET_CALLS = 64` in `FEATURES`, `NetCall.here`.
- Vektoren `call-signal-vectors.json` (Bridge `pkg/meshcall/testdata/signal_vectors.json`) in die App-Tests übernehmen.
- Mit mehreren Bridges sagt `NetHello.features` nur, dass **eine** Bridge Anrufe kann. Die Anrufknöpfe müssen je Chat
  `caps.call` beachten, nicht nur `netKind == "dm"`.
- `startNetCall`: OFFER und RESUME tragen immer `net` (§8). Die Chat-ID ist die des Gateways (`ConversationEntity.remoteChatId`).
