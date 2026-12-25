# WhatsApp-Communities (`community.v1`)

Vertrag zwischen App (Android und Computer), Gateway und Bridge für Communities in Netz-Chats. Stand 2026-11-09,
Bridge-Link 1.23 (Ergänzungen bis 1.29). Bisher zeigt die App eine Community nur als `NetChat` mit `kind: "space"`; ab `community.v1` lässt sie
sich anlegen und verwalten, und Gruppen tragen, was die App für die Verwaltung braucht.

Code: Gateway `meshup_node/gateway/src/gateway/bridges.js` (Feature je Befehl, Fristen, Chat-IDs), `meshup_node/gateway/src/gateway/gateway.js`
(`group_info` mit Bild), `meshup_node/gateway/src/gateway/translate.js` (`netChat`), `meshup_node/gateway/src/mesh/payload.js` (`net-chat`); Bridge
(Repo `meshup-bridge`) `pkg/link/community.go`, `internal/linkbridge/community.go`, `internal/wahybrid/community.go`,
Bridge-Link `docs/bridge-link.md` §5.19.

**Inhalt:** [Feature](#feature) · [Anzeige](#anzeige-netchat) · [Befehle](#befehle) · [Fehler](#fehler) ·
[Bild der Gruppe](#bild-der-gruppe-group_info-avatar) · [Beispiele](#beispiele) · [Grenzen](#grenzen) ·
[Mitglieder sehen und einladen](#mitglieder-sehen-und-einladen-communitymembersv1) (Bridge-Link 1.26) ·
[Einladungen in Spaces](#einladungen-in-spaces-spaceinvitev1) (Bridge-Link 1.27) · [WhatsApp: Hinzufügen und Einladungen](#whatsapp-hinzufügen-und-einladungen) ·
[Mitglieder entfernen](#mitglieder-entfernen-bridge-link-129) und [Bilder nicht beigetretener Gruppen](#bilder-nicht-beigetretener-gruppen-bridge-link-129) (Bridge-Link 1.29)

## Feature

- `community.v1` steht in `NetHello.features`, sobald mindestens eine verbundene Bridge es nennt – die WhatsApp-Bridge
  und die Matrix-Bridge (Matrix-Spaces, auch die per mautrix-whatsapp verbrückten WhatsApp-Communities). Zusätzlich trägt
  das Netz in `NetHello.networks[].caps` `"community": true`; daran erkennt die App, **welches** Netz es kann (die
  Features im NetHello gelten für alle Bridges zusammen).
- Optional `NetHello.networks[].caps.communityCmds: [..]`: die Befehle, die das Netz grundsätzlich kann (Namen wie unten:
  `community_create`, `create_group`, `community_link`, `community_unlink`, `community_groups`, `community_join`,
  `group_settings`, `group_info`, `promote`, `demote`, seit 1.29 `remove`). Die App bietet nur an, was dort steht; **fehlt
  die Liste, gilt alles außer `community_join` und `remove`** (WhatsApp heute – beide antworten dort `unsupported`).
  `community_join` und `remove` bietet sie nur an, wenn sie dort stehen (`community_join` ersetzt das frühere
  `caps.communityJoin`). Antwortet ein einzelner Chat trotzdem mit
  `unsupported` (Matrix: Raum einer Bridge, etwa mautrix-whatsapp – dort gehen nur `group_info`, `community_groups` und
  Mitglieder, siehe Bridge `docs/matrix.md`), bietet die App den Befehl dort nicht mehr an.
- Befehle ohne Chat, Login und Netz (`community_create`) leitet das Gateway an eine Bridge, deren Netz den Befehl laut
  `communityCmds` kann, bevorzugt eine ohne Einschränkung (WhatsApp). Die App schickt `network` mit, wenn sie kann.
- Das Gateway prüft je Bridge: Gehört der Chat zu einer Bridge ohne `community.v1`, antwortet es selbst mit
  `unsupported` („Das kann die Bridge für … nicht (community.v1)“), der Befehl erreicht die Bridge nie.
- Ohne `community.v1` bleibt alles wie bisher: `space` und `parent` kommen weiter, die neuen Felder fehlen (= false).
- MeshUp-eigene Communitys ohne Bridge: [communities-meshup.md](communities-meshup.md).

## Anzeige (`NetChat`)

Wie bisher:

- **Community** = `NetChat` mit `kind: "space"`: `name`, `topic` = Beschreibung, `avatar` (Medien-URI, Bild per
  `NetCommand avatar`). Eine Community hat keine eigenen Nachrichten.
- **Gruppe einer Community** = `kind: "group"` mit `parent` = `chatId` der Community.

Neu in `Payload.NetChat` (alle `Boolean = false`, in dieser Reihenfolge **nach** `blocked` angehängt – Kodierung wie
kotlinx: ein Feld mit `false` fehlt, ältere Versionen sehen dieselben Bytes):

| Feld | Bedeutung |
|---|---|
| `announce` | Nur Admins dürfen Nachrichten schicken („Nur Admins können Nachrichten senden“). Die Ankündigungsgruppe einer Community ist immer `announce`. Bei `space` immer false. |
| `locked` | Nur Admins dürfen Name, Beschreibung und Bild ändern („Gruppeninfo bearbeiten: nur Admins“). |
| `defaultSub` | Der Chat ist die **Ankündigungsgruppe** seiner Community (`parent`). Nur bei `kind: "group"` mit `parent`. |
| `selfAdmin` | Ich (der Besitzer des Logins) bin Admin dieses Chats; beim `space`: Admin der Community. Auch bei Gruppen ohne Community. |

Die Felder kommen bei jeder Änderung neu – wie immer als vollständiger `NetChat`: Nur-Admins an/aus, Gruppeninfo
gesperrt/frei, Gruppe der Community hinzugefügt bzw. aus ihr entfernt (`parent` neu bzw. weg), ich zum Admin gemacht bzw.
nicht mehr Admin (`selfAdmin`, dazu `members[].role`) – egal ob am Handy, von anderen oder aus MeshUp.

`members[].role` bleibt `admin`/`member` (Admin = Stufe ≥ 50; der Ersteller einer WhatsApp-Gruppe ist auch `admin`); seit 1.26 bei
Matrix auch `moderator` ([Rollen](#rollen-admin-moderator-member)).

## Befehle

Alle als `NetCommand {id, cmd, args}` (args = JSON-Text) → `NetResult {id, ok, error, data}` (data = JSON-Text).
`chatId` und `parent` sind immer `chatId`s aus `NetChat`. Das Gateway wartet auf diese Befehle bis 60 s; die Bridge
antwortet vorher (sonst `timeout`). Der neue Stand kommt **danach** als `NetChat` – die Antwort selbst trägt ihn nicht.

| `cmd` | `args` | `data` bei Erfolg |
|---|---|---|
| `community_create` | `{name, description?, network?, login?}` | `{chatId}` – der neue `space`. Die Ankündigungsgruppe legt WhatsApp selbst an; sie kommt danach als `NetChat` mit `parent` und `defaultSub`. |
| `create_group` (vorhanden) | `{name, participants[], parent?}` – neu `parent` = `chatId` eines `space` | `{chatId, remoteId}` – die neue Gruppe; mit `parent` in dieser Community |
| `community_link` | `{parent, chatId}` | `{}` – die vorhandene Gruppe `chatId` gehört jetzt zur Community `parent` |
| `community_unlink` | `{parent, chatId}` | `{}` – die Gruppe gehört nicht mehr zur Community (sie bleibt als Gruppe) |
| `community_groups` | `{chatId}` (`space`) | `{groups: [{id, chatId?, name, defaultSub, joined, avatar?}]}` – `avatar` seit 1.29 ([Bilder](#bilder-nicht-beigetretener-gruppen-bridge-link-129)) |
| `community_join` | `{parent, id}` (`id` aus `community_groups`) | `{chatId}` – bei WhatsApp **immer `unsupported`** (siehe [Grenzen](#grenzen)) |
| `group_settings` | `{chatId, announce?, locked?}` (mindestens eins, je bool) | `{}` |
| `group_info` | `{chatId, name?, description?, avatar?}` (mindestens eins) | `{}` |
| `member` (vorhanden) | `{chatId, member, action}` – neu `action` `promote` (zum Admin machen) bzw. `demote` (Admin entziehen) | `{chatId}` |

Einzelheiten:

- **`community_create`**: `name` nicht leer, höchstens 100 Zeichen; `description` optional („“ bzw. fehlt = keine).
  Der Ersteller ist Admin der Community (`selfAdmin`). Ohne `network`/`login` nimmt das Gateway die (erste) Bridge mit
  `community.v1` und die Bridge ihren Standard-Login; mit mehreren WhatsApp-Logins wählt `login` (aus `NetState`).
- **`create_group` mit `parent`**: wie bisher mindestens ein Teilnehmer (`participants[]`, Ghost-IDs bzw. Nummern).
  Bei WhatsApp dürfen das meist nur Admins der Community (`not_admin`). Ohne `community.v1` antwortet das Gateway auf
  `create_group` **mit** `parent` mit `unsupported` (eine ältere Bridge legte sonst eine Gruppe ohne Community an).
- **`community_link`**: nur Admins der Community (die Bridge prüft vorher `selfAdmin` des `space`); WhatsApp verlangt
  meist auch Admin der Gruppe. Gehört die Gruppe schon zu dieser Community: Erfolg ohne Netz. Gehört sie zu einer
  anderen: `bad_request`. Einzelchats, Status, Communities: `bad_request`.
- **`community_unlink`**: nur Admins der Community. Gehört die Gruppe nicht zu `parent`: `not_found`. Die
  Ankündigungsgruppe lässt sich nicht lösen: `bad_request`.
- **`community_groups`**: alle Gruppen der Community laut WhatsApp, auch die, in denen ich nicht bin. `id` ist eine
  undurchsichtige Kennung der Bridge (bei WhatsApp die Gruppen-JID, etwa `120363…@g.us`) – nur für `community_join`.
  `chatId` steht nur da, wenn es den Chat bei uns gibt (dann kennt die App ihn aus `NetChat`); `joined` = ich bin
  Mitglied. `defaultSub` = Ankündigungsgruppe. Reihenfolge: Ankündigungsgruppe zuerst, dann nach Name. Fragt das Netz
  ab – nicht bei jedem Anzeigen, sondern beim Öffnen der Community und nach „Aktualisieren“.
- **`group_settings`**: nur Admins (`selfAdmin`, sonst `not_admin` ohne Netz). Was schon so ist, geht nicht ans Netz.
  `announce` an der Ankündigungsgruppe bzw. an einem `space`: `bad_request`. Gilt für Gruppen mit und ohne Community.
- **`group_info`**: `name` nicht leer (höchstens 100 Zeichen), `description` („“ = entfernen), `avatar` siehe unten.
  Ist der Chat `locked` und ich nicht `selfAdmin`: `not_admin` ohne Netz. Mehrere Angaben gehen nacheinander ans Netz
  (Name, Beschreibung, Bild); scheitert eine, kommt ihr Fehler, die davor gelten. Auch für `space` (Community-Info).
- **`member` `promote`/`demote`**: nur Admins; `member` = Ghost-ID aus `NetChat.members` (beigetreten). Schon Admin bzw.
  schon kein Admin: Erfolg ohne Netz. Das eigene Konto: `bad_request`. Auch am `space` (Admins der Community).
  Ohne `community.v1` antwortet das Gateway auf diese beiden Aktionen mit `unsupported`; `kick`, `ban`, `unban`,
  `invite` bleiben bei `member.v1` (und ihrem Fehlercode `not_allowed`).

## Fehler

`NetResult.error = {code, message, retryable}`; `message` ist ein deutscher Satz für die Anzeige (wörtlich von der Bridge).

| `code` | Wann |
|---|---|
| `bad_request` | Argumente fehlen oder passen nicht (leerer Name, kein `space` als `parent`, Einzelchat, Ankündigungsgruppe lösen, `announce` an der Ankündigungsgruppe, Gruppe gehört zu einer anderen Community, Name zu lang, Bild kein JPEG/PNG …) |
| `not_found` | Chat, Community, Gruppe oder Mitglied unbekannt bzw. nicht (mehr) da; Gruppe gehört nicht zu dieser Community |
| `not_admin` | Dafür fehlen die Admin-Rechte – vorher geprüft (`selfAdmin`) oder von WhatsApp abgelehnt |
| `unsupported` | Die Bridge des Chats kann es nicht (ohne `community.v1`, anderes Netz) bzw. das Netz kann es nicht (`community_join` bei WhatsApp) |
| `no_such_chat` | (Gateway, mehrere Bridges) keine Bridge kennt den Chat |
| `not_logged_in` | Login nicht verbunden (`retryable`) |
| `rate_limited` | WhatsApp bremst (`retryable`) |
| `network_error`, `timeout` | keine Verbindung zum Netz bzw. keine Antwort rechtzeitig (`timeout`: der neue Stand kommt trotzdem als `NetChat`, wenn es noch klappt) |
| `too_large` | (`group_info`) Bild größer als 512 KiB |
| `internal` | sonst |

## Bild der Gruppe (`group_info` `avatar`)

**App → Gateway:** `avatar` in `args` ist

- **Base64** (RFC 4648 §4, mit Auffüllung `=`, ohne Zeilenumbrüche) der Bytes eines **JPEG oder PNG**, höchstens
  **512 KiB** (größer: `too_large`, anderes Format bzw. kein Base64: `bad_request`). Die Grenze kommt vom Umschlag: Base64
  im JSON der `args` braucht ⅓ mehr, ein Umschlag trägt höchstens 768 KiB. Am besten quadratisch, 640 × 640, JPEG (meist
  unter 150 KiB) – die Bridge schneidet nicht quadratische Bilder mittig zu und rechnet sie für WhatsApp auf 190…720 Pixel um.
- `""` (leerer Text): Bild entfernen.
- fehlt bzw. `null`: Bild bleibt.

**Gateway → Bridge:** Das Gateway lädt das Bild per `media.put`/`media.chunk` zur Bridge des Chats hoch (Name
`gruppenbild.jpg` bzw. `.png`) und schickt `net.cmd group_info` mit `avatar` = der Medien-URI der Bridge (`mxc://…`)
bzw. `""`. Der neue Stand kommt als `NetChat.avatar` (neue URI, das Bild wie immer per `NetCommand avatar`).

## Beispiele

Community anlegen, dann eine Gruppe darin:

```text
App → NetCommand {id: "c1", cmd: "community_create", args: "{\"name\":\"Sportverein\",\"description\":\"Alles rund um den Verein\"}"}
App ← NetResult  {id: "c1", ok: true, data: "{\"chatId\":\"!space1:meshup.local\"}"}
App ← NetChat    {chatId: "!space1:…", kind: "space", name: "Sportverein", topic: "Alles rund um den Verein", selfAdmin: true, …}
App ← NetChat    {chatId: "!ann1:…", kind: "group", name: "Sportverein", parent: "!space1:…", defaultSub: true, announce: true, selfAdmin: true, …}

App → NetCommand {id: "c2", cmd: "create_group", args: "{\"name\":\"Jugend\",\"participants\":[\"@whatsapp_lid-111:meshup.local\"],\"parent\":\"!space1:meshup.local\"}"}
App ← NetResult  {id: "c2", ok: true, data: "{\"chatId\":\"!grp2:meshup.local\",\"remoteId\":\"120363…@g.us\"}"}
```

Gruppen der Community:

```text
App → NetCommand {id: "c3", cmd: "community_groups", args: "{\"chatId\":\"!space1:meshup.local\"}"}
App ← NetResult  {id: "c3", ok: true, data: "{\"groups\":[
        {\"id\":\"120363000000000001@g.us\",\"chatId\":\"!ann1:meshup.local\",\"name\":\"Sportverein\",\"defaultSub\":true,\"joined\":true},
        {\"id\":\"120363000000000003@g.us\",\"name\":\"Fußball\",\"defaultSub\":false,\"joined\":false},
        {\"id\":\"120363000000000002@g.us\",\"chatId\":\"!grp2:meshup.local\",\"name\":\"Jugend\",\"defaultSub\":false,\"joined\":true}]}"}
```

Einstellungen, Info, Rollen:

```text
App → NetCommand {id: "c4", cmd: "group_settings", args: "{\"chatId\":\"!grp2:meshup.local\",\"announce\":true}"}
App ← NetResult  {id: "c4", ok: true, data: "{}"}
App ← NetChat    {chatId: "!grp2:…", announce: true, …}

App → NetCommand {id: "c5", cmd: "group_info", args: "{\"chatId\":\"!grp2:meshup.local\",\"name\":\"Jugend 2026\",\"avatar\":\"/9j/4AAQSkZJRg…\"}"}
App ← NetResult  {id: "c5", ok: true, data: "{}"}

App → NetCommand {id: "c6", cmd: "member", args: "{\"chatId\":\"!grp2:meshup.local\",\"member\":\"@whatsapp_lid-111:meshup.local\",\"action\":\"promote\"}"}
App ← NetResult  {id: "c6", ok: true, data: "{\"chatId\":\"!grp2:meshup.local\"}"}

App → NetCommand {id: "c7", cmd: "group_settings", args: "{\"chatId\":\"!grp9:meshup.local\",\"locked\":true}"}
App ← NetResult  {id: "c7", ok: false, error: {code: "not_admin", message: "Nur Admins dürfen die Einstellungen dieser Gruppe ändern.", retryable: false}}
```

## Grenzen

- **Einer Gruppe der Community beitreten** (`community_join`) kann whatsmeow nicht (es gibt dort keinen Aufruf dafür;
  nur Beitritt per Einladungslink). Die Bridge antwortet `unsupported` („… am Handy beitreten“); die App zeigt solche
  Gruppen (`joined: false`) nur an.
- Community **löschen** bzw. verlassen: nicht Teil von `community.v1` (Verlassen einer Gruppe weiter mit `leave`). MeshUp-eigene
  Communitys lassen sich seit DB 55 löschen ([communities-meshup.md](communities-meshup.md#löschen)).
- Beitrittsanfragen, „Mitglieder dürfen Gruppen hinzufügen“: nicht Teil von `community.v1`. Mitglieder der Community sehen,
  einladen und den Einladungslink gibt es seit Bridge-Link 1.26 ([`communitymembers.v1`](#mitglieder-sehen-und-einladen-communitymembersv1)).
- WhatsApp (direkte Bridge) und Matrix (Spaces; WhatsApp über mautrix-whatsapp nur Name, Thema, Bild und Mitglieder).
  Andere Netze (Discord-Server …) zeigen ihre `space`s weiter nur an.

## Mitglieder sehen und einladen (`communitymembers.v1`)

Seit Bridge-Link 1.26 (Stand 2026-11-09). Eine Community hat Mitglieder – bei WhatsApp alle Teilnehmer ihrer Gruppen (die
Ankündigungsgruppe eingeschlossen), bei Matrix die Mitglieder des Space. MeshUp-eigene Communitys:
[communities-meshup.md](communities-meshup.md#mitglieder).

**Feature-Name.** `communitymembers.v1` statt `community.v2`: Es ergänzt `community.v1` nur um Mitglieder (Liste, Einladen,
Link) und ersetzt nichts – ein Gateway bzw. eine App, die nur `community.v1` kennt, verwaltet Communities weiter wie bisher.
Ein eigener Name lässt das Gateway `community_invite_link` getrennt sperren und sagt der App, dass `members` am `space`
die Mitglieder der Community sind (vorher: nur, wen der Connector zufällig kannte – bei WhatsApp meist die Admins).

### Feature und Fähigkeiten

- `communitymembers.v1` im `hello` der Bridge (netzabhängig wie `community.v1`: WhatsApp und Matrix) und – sobald eine
  verbundene Bridge es nennt – in `NetHello.features`. Welches Netz es kann, sagt `NetHello.networks[].caps`
  `"communityMembers": true` (die Features gelten für alle Bridges zusammen).
- `caps.communityCmds` (falls vorhanden) nennt zusätzlich, was das Netz davon grundsätzlich kann: `invite` (Mitglieder zur
  Community einladen, `member` mit `invite` am `space`) und `community_invite_link`. **Fehlt die Liste, kann ein Netz mit
  `communityMembers` beides** (WhatsApp). Ohne `communityMembers` gilt keins davon, auch wenn die Liste fehlt (eine Bridge vor
  1.26 kennt sie nicht).
- Antwortet ein einzelner Chat trotzdem `unsupported` (Matrix: Space einer anderen Bridge beim Einladungslink), bietet die App
  den Befehl dort nicht mehr an – wie bei `community.v1`.

### Mitglieder (`NetChat` des `space`)

Kein neuer Befehl: Die Mitglieder einer Community stehen wie bei Gruppen in `NetChat.members` des `space`, die Gesamtzahl in
`NetChat.memberCount`. Nur an ein Gateway mit `communitymembers.v1`; sonst bleibt der `space` wie bisher.

| Feld | Bedeutung am `space` |
|---|---|
| `members[]` | Mitglieder der Community, **höchstens 1000** (wie `member_list_limit` bei Matrix-Räumen; die App nimmt höchstens 1024): das eigene Konto, dann Admins und Moderatoren, dann nach Namen. `role` siehe [Rollen](#rollen-admin-moderator-member). `membership` `join`, bei Matrix auch `invite` (eingeladen, noch nicht beigetreten) |
| `memberCount` | alle Mitglieder (beigetreten und eingeladen), auch wenn `members` gekürzt ist; 0 = unbekannt |

- **WhatsApp**: whatsmeow `GetLinkedGroupsParticipants` an der Community – alle Teilnehmer aller Gruppen der Community
  (mautrix-whatsapp gibt am `space` nur die Teilnehmer der Community-Gruppe selbst weiter, meist Admins). Admins kommen aus
  den `power_levels` des `space` (mautrix-whatsapp). Die Bridge fragt das Netz ab, wenn der `space` zum ersten Mal hinausgeht,
  danach höchstens alle 30 Minuten bei einer Meldung des `space`, beim Öffnen der Community (`community_groups`, höchstens
  einmal je Minute) und kurz nach einem Einladen; ändert sich etwas, geht der `space` neu hinaus. Die Liste bleibt über
  einen Neustart der Bridge erhalten. Namen: Kontakte der Bridge bzw. das Adressbuch von WhatsApp.
- **Matrix**: die Mitglieder des Space-Raums (die Bridge holt die vollständige Liste einmal wie bei Gruppen, `/members` bzw.
  über 5000 `/joined_members`); `memberCount` aus der Zusammenfassung des `/sync`.
- **Matrix, Space einer anderen Bridge** (mautrix-whatsapp): nur, wen diese Bridge in den Space einträgt (meist die Admins);
  `memberCount` laut Matrix.

### Rollen (`admin`, `moderator`, `member`)

In Communities und Ankündigungsgruppen schreiben nur Admins bzw. Moderatoren – die Mitgliederliste unterscheidet deshalb drei
Rollen in `members[].role` (an jedem `NetChat`, nicht nur am `space`):

| `role` | WhatsApp | Matrix |
|---|---|---|
| `admin` | Admin bzw. Ersteller (Superadmin) – Stufe 50 bzw. 75 bei mautrix-whatsapp | Stufe ≥ 100 (bzw. die höchste vergebene Stufe über 50, wenn niemand 100 hat) |
| `moderator` | – (gibt es bei WhatsApp nicht) | Stufe ≥ 50 und < 100 (außer der höchsten vergebenen über 50) |
| `member` | sonst | sonst |

- `moderator` schickt die Bridge nur an ein Gateway mit `communitymembers.v1`; einem älteren bleibt es bei `admin` ab Stufe 50
  (wie bisher). Ältere Apps zählen `moderator` ohnehin zu den Rollen, die verwalten dürfen (wie `admin`) – für sie ändert sich
  nichts.
- Dieselben Grenzen wie `sendRole` von `readonly.v1` (Bridge-Link 1.25, [netze.md](netze.md#schreibrechte)): Wo eine Gruppe
  „nur Admins und Moderatoren“ schreiben lässt, tragen genau die Mitglieder mit diesen Kennzeichen das Schreibrecht.
- `selfAdmin` bleibt „Stufe ≥ 50“ (auch Moderatoren dürfen bei Matrix meist Einstellungen und Mitglieder verwalten); die Bridge
  prüft Rechte weiter nach den `power_levels`.
- MeshUp-Communitys kennen nur Admins und Mitglieder.
- Die App zeigt „Admin“ bzw. „Moderator“ am Mitglied, Admins und Moderatoren stehen oben. Sonst (Gruppeninfo, Rechte) zählt ein
  Moderator wie bisher wie ein Admin.

### Einladen (`member` mit `invite` am `space`)

`NetCommand member {chatId, member, action: "invite"}` mit `chatId` = Community (`space`) und `member` = Ghost-ID (aus
`net.cmd contacts` bzw. `resolve_identifier`) → `{chatId}`; bis 60 s (das Gateway wartet wie bei `community.v1`). Der neue
Stand kommt als `NetChat` des `space`.

| Netz | Was passiert |
|---|---|
| WhatsApp | Die Person wird **direkt hinzugefügt** (whatsmeow `UpdateGroupParticipants` `add` an der Community über mautrix-whatsapp – sie landet in der Ankündigungsgruppe). Nur Admins der Community (vorher geprüft bzw. von WhatsApp abgelehnt: `not_admin`). Lässt ihre Privatsphäre das nicht zu: `not_allowed` („… nur per Einladungslink“) |
| Matrix | Einladung in den Space (`/invite`, danach `membership: invite`); nötig ist die Stufe für Einladungen im Space (sonst `not_admin` mit nötiger und eigener Stufe) |
| Matrix, Space von mautrix-whatsapp | Matrix-Einladung des WhatsApp-Kontakts in den Space – mautrix-whatsapp fügt ihn bei WhatsApp hinzu (wie oben, Rechte prüft WhatsApp) |

- Schon Mitglied bzw. schon eingeladen: Erfolg ohne Netz. Das eigene Konto: `bad_request`. Gebannt (Matrix): `bad_request`.
- `ban`, `unban` am `space`: weiter `unsupported`; `kick` am `space` seit 1.29, wo das Netz `remove` nennt
  ([Mitglieder entfernen](#mitglieder-entfernen-bridge-link-129)), sonst `unsupported` (Mitglieder entfernt man dann aus den
  Gruppen der Community).
- Ohne `communitymembers.v1` bei der Bridge antwortet schon das Gateway auf `invite` am `space` mit `unsupported`
  (eine ältere Bridge täte es selbst).

### Einladungslink (`community_invite_link`)

| `cmd` | `args` | `data` bei Erfolg |
|---|---|---|
| `community_invite_link` | `{chatId, reset?}` – `chatId` = Community (`space`), `reset: true` = neuen Link erzeugen (der alte gilt danach nicht mehr) | `{link, resettable, joinRule?}` |

- **WhatsApp**: whatsmeow `GetGroupInviteLink` an der Community → `https://chat.whatsapp.com/…` (wer ihn öffnet, tritt der
  Community bei); `resettable: true`. Nur Admins (`not_admin`).
- **Matrix**: `https://matrix.to/#/<Adresse>` – die kanonische Adresse des Space (`#name:server`), sonst die Raum-ID mit
  `?via=<eigener Server>`; `resettable: false` (`reset: true` → `unsupported`, eine Matrix-Adresse lässt sich nicht
  zurücksetzen). `joinRule` = Beitrittsregel des Space (`public`, `knock`, `restricted`, `invite`): Bei `invite` kommt über
  den Link nur hinein, wer eingeladen ist – die App sagt das dazu.
- **Matrix, Space von mautrix-whatsapp**: `unsupported` („Bei WhatsApp über Matrix nicht möglich – den Einladungslink gibt es
  am Handy.“).
- Fehler wie oben ([Fehler](#fehler)); ohne `communitymembers.v1` bei der Bridge antwortet das Gateway mit `unsupported`
  („… (communitymembers.v1)“).

### Beispiele

```text
App ← NetChat    {chatId: "!space1:…", kind: "space", name: "Sportverein", memberCount: 214, members: [
        {id: "@a_…:meshup.local", membership: "join", role: "admin"},
        {id: "@whatsapp_lid-111:meshup.local", name: "Anna Schmidt", membership: "join", role: "admin"},
        {id: "@whatsapp_lid-222:meshup.local", name: "Ben", membership: "join", role: "member"}, …], selfAdmin: true, …}

App ← NetChat    {chatId: "!mxspace:…", kind: "space", name: "Verein", memberCount: 3, members: [
        {id: "@a_…:meshup.local", membership: "join", role: "admin"},
        {id: "@matrix_c:example.org", name: "Carla", membership: "join", role: "moderator"},
        {id: "@matrix_d:example.org", name: "Dora", membership: "invite", role: "member"}], …}

App → NetCommand {id: "m1", cmd: "member", args: "{\"chatId\":\"!space1:meshup.local\",\"member\":\"@whatsapp_4915112345678:meshup.local\",\"action\":\"invite\"}"}
App ← NetResult  {id: "m1", ok: true, data: "{\"chatId\":\"!space1:meshup.local\"}"}

App → NetCommand {id: "m2", cmd: "community_invite_link", args: "{\"chatId\":\"!space1:meshup.local\"}"}
App ← NetResult  {id: "m2", ok: true, data: "{\"link\":\"https://chat.whatsapp.com/AbCdEf123456\",\"resettable\":true}"}

App → NetCommand {id: "m3", cmd: "community_invite_link", args: "{\"chatId\":\"!mxspace:meshup.local\"}"}
App ← NetResult  {id: "m3", ok: true, data: "{\"link\":\"https://matrix.to/#/#verein:example.org\",\"resettable\":false,\"joinRule\":\"invite\"}"}
```

### Oberfläche

- Community-Seite (App und Computer): Gruppe **„Mitglieder“** mit der Zahl (`memberCount`, sonst die Länge der Liste), den
  ersten fünf (ich zuerst, dann Admins und Moderatoren, je mit Kennzeichen „Admin“ bzw. „Moderator“) und „Alle ansehen“ →
  Liste mit Suche. Antippen wie in der
  Gruppeninfo (Profil, Nachricht).
- **„Mitglieder einladen“** (nur, was das Netz kann): „Kontakte hinzufügen“ (Kontakte des Netzes, je Person `member invite`)
  und „Einladungslink“ (Link kopieren, teilen, als QR-Code; „Zurücksetzen“ nur mit `resettable`). Bei WhatsApp nur für Admins
  der Community; bei Matrix laut Stufe (die Bridge sagt sonst `not_admin`).

## Einladungen in Spaces (`spaceinvite.v1`)

Seit Bridge-Link 1.27 (Stand 2026-11-09; Bridge `docs/bridge-link.md` §5.23). Bisher nahm die Matrix-Bridge Einladungen in
Spaces wie in Räume nach `auto_accept_invites` still an – wer eingeladen wurde, war ohne Zutun in der Community. Jetzt erscheint
die Einladung in MeshUp als **Anfrage** zum Annehmen oder Ablehnen, wie die Einladungen der MeshUp-Communitys
([communities-meshup.md](communities-meshup.md#einladungen)). Räume (keine Spaces) bleiben wie bisher.

**Vertrag (warum `net.chat`).** Eine offene Einladung ist ein `net.chat` mit `kind: space` und `invite` `{by, byName, at}` – kein
eigenes Ereignis: So nutzt sie alles, was das Gateway für Chats schon kann (Spiegel, Schnappschuss für neue Geräte, Zuordnung der
Befehle zur Bridge, `net.chat.gone`). Ihre `chatId` ist `invite:<login>|<Raum-ID>` (nie die eines Portals); nach dem Annehmen
kommt der Space als eigener Chat, die Einladung geht mit `net.chat.gone` (`invite_accepted`, `invite_declined`,
`invite_withdrawn`). Ältere Apps zeigten einen `space` als Community – das Gateway schickt Einladungen deshalb **nur an Geräte
mit `Hello.FEATURE_COMMUNITY_INVITES` (1024)** (live, im Schnappschuss und nachgereicht, sobald ein Gerät das Merkmal neu nennt).

| Richtung | Inhalt |
|---|---|
| Bridge → App | `NetChat` mit `invite` (`Payload.NetInvite {by, byName, at}`), `name`, `topic`, `avatar` (dauerhaft bei der Bridge abgelegt), `remoteId` = Raum-ID; ohne Mitglieder |
| App → Bridge | `net.cmd community_invite_accept {chatId}` bzw. `community_invite_decline {chatId}` → `{}`; Fehler `not_found` (schon erledigt), `network_error`, `not_logged_in`, `rate_limited`, `timeout` |
| Bridge → App | `NetChatGone` der Einladung (erledigt); angenommen danach der `NetChat` des Space |

**Matrix.** Ein Space ist eine Einladung, deren Einladungszustand `m.room.create` mit `type: m.space` trägt; Name, Thema und Bild
kommen von dort, der Einladende aus dem eigenen `m.room.member`. Annehmen = `/join`, Ablehnen = `/leave`; zieht der Einladende
zurück bzw. wird sie mit einem anderen Matrix-Client erledigt, verschwindet sie mit dem nächsten `/sync`. Spaces, zu denen der
Bot einer anderen Bridge einlädt (etwa deren persönliche Filter-Spaces), und ein Gateway ohne das Feature: weiter
`auto_accept_invites`. Gemerkt werden offene Einladungen bei der Bridge (KV-Speicher), damit ein Neustart nichts verliert.

**App** (`networks/Networks.kt` `onSpaceInvite`, `data/CommunityInvites.kt`): Ein `NetChat` mit `invite` wird kein Chat, sondern
eine Zeile in `community_invites` (`network`, `bridgeKey`, `remoteChatId`); oben im Reiter „Communitys“ dieselbe Karte wie bei
MeshUp (mit dem Kennzeichen des Netzes, ohne Ablauf), Benachrichtigung im Kanal „Einladungen“, am Computer ab Stufe 51 ebenso.
„Annehmen“ zeigt „Wird beigetreten …“, bis `NetChatGone` kommt. Alle eigenen Geräte bekommen dieselben `NetChat`/`NetChatGone`
vom Gateway – so gleicht sich das von selbst ab.

## WhatsApp: Hinzufügen und Einladungen

- **Hinzufügen zu einer Community** passiert bei WhatsApp auf dem Server ohne Zustimmung des Hinzugefügten (wie bei Gruppen –
  nur die Privatsphäre-Einstellung „Wer kann mich zu Gruppen hinzufügen“ bremst, dann `not_allowed`). Eine Anfrage, die man in
  MeshUp annimmt, gibt es dafür nicht; wer hinzugefügt wird, sieht die Community einfach.
- **Einladungsnachrichten** (`GroupInviteMessage`, „Einladung zur Gruppe“ mit Code): mautrix-whatsapp macht daraus eine
  Textnachricht („This invitation to join „…“ expires at … Reply to this message with `!wa accept` …“, Metadaten
  `fi.mau.whatsapp.invite`). MeshUp zeigt sie **als gewöhnlichen Text** (englisch), keine Karte mit „Beitreten“ – das wäre eine
  eigene Runde (Bridge: Metadaten weiterreichen, App: Karte, Beitritt per Code).

## Mitglieder entfernen (Bridge-Link 1.29)

Seit 2026-11-09 (Bridge-Link 1.29, ohne eigenes Feature; Bridge `docs/bridge-link.md` §5.25). Admins nehmen ein Mitglied aus der
ganzen Community – wo das Netz es kann.

| | |
|---|---|
| Fähigkeit | `NetHello.networks[].caps.communityCmds` nennt `remove`. **Fehlt die Liste, gilt es nicht** (anders als die übrigen Namen) |
| Befehl | `NetCommand member {chatId: <space>, member, action: "kick"}` → `{chatId}`; bis 60 s; der neue Stand kommt als `NetChat` des `space` |
| Fehler | `unsupported` (Netz ohne `remove`, Space einer anderen Bridge), `not_admin` (Stufe zum Entfernen fehlt bzw. nicht höher als die des Mitglieds – ohne Netz), `not_found` (nicht im Space), sonst wie `member` |

| Netz | Was passiert |
|---|---|
| Matrix | `/kick` im Space-Raum. Die Bridge prüft vorher die Stufe `kick` der `power_levels` des Space und dass die eigene höher ist als die des Mitglieds. Wer nur in Räumen des Space ist, bleibt dort |
| Matrix, Space von mautrix-whatsapp | `unsupported` („Bei WhatsApp über Matrix nicht möglich – Mitglieder bitte am Handy aus der Community entfernen.“) |
| WhatsApp | `unsupported` – whatsmeow bietet keinen Aufruf, der jemanden aus der ganzen Community nimmt; ob `UpdateGroupParticipants` an der Community-JID das tut, ist ohne Test mit echten Konten nicht belegt. Mitglieder entfernt man dort weiter aus den einzelnen Gruppen (Gruppeninfo) |

- Gateway: `member` mit `kick` braucht wie bei Gruppen `member.v1`; eine Bridge vor 1.29 antwortet am `space` selbst `unsupported`.
- App und Computer (ab Funktionsstufe 53): In der Mitgliederliste der Community (Vorschau und „Alle ansehen“) hat das Blatt eines
  Mitglieds für Admins „Aus Community entfernen“ mit Rückfrage („… wird aus der Community entfernt.“) – nur, wo das Netz `remove`
  nennt, nie bei mir und bei Eingeladenen (dafür „Einladung zurückziehen“). MeshUp-Communitys: [communities-meshup.md](communities-meshup.md#mitglieder-entfernen).

## Admins der Community ernennen (`member` promote/demote am `space`)

Seit Bridge-Link 1.23 kann `NetCommand member {chatId: <space>, member, action: "promote" | "demote"}` auch an der Community selbst
laufen (Bridge `cmdMemberRole`, auch an einem `space`, dessen Mitglieder die Bridge nicht alle kennt). WhatsApp setzt den Admin
der Community (`wahybrid.SetAdmin`), Matrix die Stufe im Space-Raum (`SetGroupAdmin`); angeboten nur, wo `communityCmds`
`promote` nennt (ohne Liste: ja). App und Computer (ab Funktionsstufe 58) zeigen im Blatt eines Mitglieds für Admins „Zum Admin
machen“ bzw. „Als Admin entfernen“ (Matrix-Moderatoren beides) – nie bei mir, Eingeladenen und anonymen Mitgliedern
(`networks.CommunityMembers.roleActions`). Die neue Rolle kommt mit dem nächsten `NetChat` des `space`. MeshUp-Communitys:
[communities-meshup.md](communities-meshup.md#admins-ernennen).

## Moderatoren ernennen (Bridge-Link 1.30, `member` moderator/unmoderator)

Seit 2026-11-10 (Bridge-Link 1.30, ohne eigenes Feature; Bridge `docs/bridge-link.md` §5.28). Admins machen ein Mitglied zum
Moderator bzw. nehmen ihm die Rolle – in Netz-Gruppen (Netz-Info) und an der Community selbst (Mitgliederliste der Community).
Moderatoren dürfen im Netz entfernen, bannen und Nachrichten löschen, soweit die Stufen des Raums es zulassen, aber keine Rechte
vergeben und nichts an Name, Beschreibung oder Bild ändern.

| | |
|---|---|
| Fähigkeit | `NetHello.networks[].caps.communityCmds` nennt `moderator` und `unmoderator`. **Fehlt die Liste, gilt es nicht** (wie `remove`) |
| Befehl | `NetCommand member {chatId, member, action: "moderator" \| "unmoderator"}` → `{chatId}`; braucht wie promote/demote `community.v1`, bis 60 s; der neue Stand kommt als `NetChat` (`members[].role` `moderator`) |
| Fehler | `unsupported` (Netz ohne Moderatoren, Raum einer anderen Bridge), `not_admin` (eigene Stufe zu niedrig bzw. nicht über der des Mitglieds), `bad_request` (das Mitglied ist Admin – erst „Als Admin entfernen“) |

| Netz | Moderatoren |
|---|---|
| Matrix | ja – Stufe 50 (über `users_default`); „Zum Admin machen“ vergibt seit 1.30 Stufe 100 (vorher 50, was in MeshUp als Moderator erschien). Einen Admin auf der eigenen Stufe kann man in Matrix nicht absetzen |
| WhatsApp, Signal | nein – nur Admin und Mitglied |
| Telegram | nein (vorerst) – mautrix-telegram setzt keine Admin-Rechte; ein „Moderator“ als Admin mit einzelnen Rechten ginge nur mit eigenem Patch |
| Discord | nein – Rollen gelten serverweit |
| LinkedIn, Snapchat | nein – Gruppen ohne Rollen |
| Steam | nein – nur Einzelchats verbunden |

App: In der Netz-Info hat das Blatt eines Mitglieds für Admins „Zum Moderator machen“ (Mitglied ohne Rolle) bzw. „Als Moderator
entfernen“ (Moderator), ein Moderator dazu „Zum Admin machen“ (statt „Als Admin entfernen“); Kennzeichen „Moderator“ statt „Admin“.
Dasselbe in der Mitgliederliste einer Matrix-Community (`CommunityMembers.roleActions` mit `netModerators`). Ohne Rückfrage wie
„Zum Admin machen“. Computer ab Funktionsstufe 60: „chatInfo“ `memberActions` mit `moderator`/`unmoderator`, Mitglieder mit
`moderator: true`, „community“ `members` mit `roles`, `memberRole {chat, member, moderator}`. Code: `networks/NetMembers.kt`,
`networks/NetCommunity.kt`, `ui/networks/NetMembersUi.kt`, `ui/communities/CommunityRemovalUi.kt`.

## Bilder nicht beigetretener Gruppen (Bridge-Link 1.29)

`community_groups` trägt seit 1.29 je Gruppe, in der ich **nicht** bin und die ein Bild hat, `avatar` – die Medien-URI der Bridge
(`mxc://…`), abrufbar wie andere Bilder per `NetCommand avatar`. Beigetretene Gruppen tragen ihr Bild im `NetChat`; ohne Bild bzw.
bei einer älteren Bridge fehlt das Feld (die App zeigt den Platzhalter).

- **Matrix:** aus `/hierarchy` (`avatar_url`) bzw. dem eigenen Zustand des Raums; die Bridge lädt es wie Raumbilder (Vorschaubild,
  bei Direct Media nur die URI), legt es als temporären Blob ab und merkt es sich 30 Minuten. `community_groups` wartet höchstens
  8 s darauf – was fehlt, kommt beim nächsten Öffnen.
- **WhatsApp:** keins. `GetSubGroups` liefert keine Bilder, und `GetProfilePictureInfo` einer Gruppe ohne Mitgliedschaft ist in
  whatsmeow nur mit Einladungscode vorgesehen (bzw. für die Community selbst mit `IsCommunity`) – Platzhalter.
- **Gateway:** merkt sich zu jeder URI die Bridge (mehrere Bridges), damit `NetCommand avatar` an die richtige geht.
- **App:** holt die Bilder per `NetCommand avatar` (Networks.communityGroupPicture, je URI einmal, nach Fehlschlag mit Pause) und
  zeigt sie in „Gruppen in dieser Community“; der Computer bekommt sie als `avatarId` an `groups` (ab Funktionsstufe 53, das Handy
  wartet höchstens 4 s darauf). MeshUp-Communitys: Vorschaubilder im Community-Stand
  ([communities-meshup.md](communities-meshup.md#bilder-der-gruppen)).

### Beispiele

```text
App → NetCommand {id: "k1", cmd: "member", args: "{\"chatId\":\"!mxspace:meshup.local\",\"member\":\"@matrix_bob=3aexample.org:meshup.local\",\"action\":\"kick\"}"}
App ← NetResult  {id: "k1", ok: true, data: "{\"chatId\":\"!mxspace:meshup.local\"}"}

App → NetCommand {id: "k2", cmd: "member", args: "{\"chatId\":\"!space1:meshup.local\",\"member\":\"@whatsapp_lid-111:meshup.local\",\"action\":\"kick\"}"}
App ← NetResult  {id: "k2", ok: false, error: {code: "unsupported", message: "WhatsApp kann über die Bridge niemanden aus einer Community entfernen – Mitglieder bitte aus den Gruppen der Community entfernen.", retryable: false}}

App ← NetResult  {id: "c3", ok: true, data: "{\"groups\":[…,{\"id\":\"!Lauftreff:example.org\",\"name\":\"Lauftreff\",\"defaultSub\":false,\"joined\":false,\"avatar\":\"mxc://meshup.local/LauftreffBild\"}]}"}
```

