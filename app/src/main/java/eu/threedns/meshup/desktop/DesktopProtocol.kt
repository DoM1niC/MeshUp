package eu.threedns.meshup.desktop

import eu.threedns.meshup.share.ResolvedTargets
import eu.threedns.meshup.share.TargetGroup
import eu.threedns.meshup.share.TargetSection
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Was Handy und Computer über die Verknüpfung vereinbaren – ohne Android, damit es sich testen lässt.
 *
 * Funktionsstufe („api“ im Hello), gleich wie desktop/src/renderer/phonecompat.js:
 *  1. Chats lesen und schreiben (erste Desktop-Version)
 *  2. Fotos, Videos, Dateien, Sprachnachrichten, Umfragen, Nachrichten bearbeiten, löschen und
 *     weiterleiten, Chats verwalten, Gruppen, Kontakte, Suche, Status
 *  3. Anrufe über den Computer (Hello „calls“: 1)
 *  4. Fehler mit Code, Absage verstehen, Weckruf-Adresse im Hello, Lebenszeichen
 *  5. Broadcast-Listen (Anfrage „broadcast“)
 *  6. Umfragen mit Laufzeit und beenden (poll mit „endsAt“, Anfrage „pollClose“, im Umfrage-JSON endsAt, closedAt, canClose)
 *  7. Bitte um den Live-Standort (Anfragen „locationRequest“, „locationShare“, „locationDecline“; an Nachrichten der
 *     Art 8 „locationRequest“ mit state, until, canAnswer; „locationShare“ antwortet mit started oder confirmOnPhone)
 *  8. Neue Push-Adresse während der Verbindung: `{t: "push", push}` vom Handy (null = Push aus), der Computer
 *     merkt sie sich und bestätigt mit `{t: "pushOk", push}`
 *  9. Über den Mesh-Node: QR-Code mit `r=1` (MeshUp im Browser nur so, ohne Adressen) – das Handy beobachtet den Computer am
 *     Node und verbindet sich durch einen Tunnel (RelayTransport.openLink), darin dasselbe Protokoll. Meldet der Computer
 *     das Handy ab, schickt er vorher `{t: "unlinked"}` – das Handy vergisst ihn dann ebenfalls (wie umgekehrt). Kann er
 *     eine Push-Adresse nicht wecken, bestätigt er `{t: "pushOk", push: null}`.
 * 10. Netz-Chats über eine Bridge (Plan „MeshUp-Bridges“ §5.8): an Chats `network`, `netLabel` (Name des Netzes für die
 *     Plakette „über …“) und `netKind`, `peerKey` dann null (kein MeshUp-Kontakt, keine Anrufe); Netz-Gruppen mit
 *     `group: true`; `chatInfo` liefert für sie `network`, `netLabel`, `identifiers`, `members` (nur Namen) und `security`
 *     (die ehrliche Kennzeichnung). Senden, Antworten, Reagieren und Lesen laufen über dieselben Anfragen.
 * 11. Medien in Netz-Chats (P5): Fotos, Videos, Dateien und Sprachnachrichten senden („upload“, „sendMedia“, „sendVoice“)
 *     und anzeigen bzw. abspielen („media“, „fileInfo“, „fileChunk“, „download“) wie in anderen Chats – das Handy lädt sie
 *     über die Bridge; `chatInfo` der Netz-Chats zusätzlich mit `avatarId`, `about`, `aboutAt`, `business`, `lastSeen`
 *     (nur, was das Netz liefert) und `phones` (lesbar formatiert).
 * 12. Status über eine Bridge (P6): In „stories“ auch Kontakte in anderen Netzen (`network`, `netLabel` am Verfasser und am
 *     Status, `canLike: false`), eigene Status mit `alsoNet` (auch dorthin gesendet), dazu `netStatus` = `{label, default}`,
 *     wenn eigene Status auch ins Netz können; „storyPost“ nimmt `alsoNet`, „storyMute“ auch x:-IDs, „storyViews“ nennt
 *     Betrachter aus dem Netz mit `netLabel` (und seit Stufe 40 jeden Betrachter mit `avatarId`, Bild per „avatar“; ältere
 *     Computer überlesen es). „storyReply“ antwortet bei Status aus dem Netz im Einzelchat dort.
 *     Standort, Umfragen und Karten in Netz-Chats (P7): `location` mit `inNetwork` (Beginn eines Live-Standorts, den nur
 *     die App des Netzes weiterführt), Name und Anschrift stehen im `text`; Umfragen („poll“ ohne `endsAt`) und Stimmen
 *     („vote“) gehen über die Bridge, Kontakte und Termine kommen als Karten (Arten 9 und 10) wie sonst.
 *     Ohne neue Stufe (nur zusätzliche Felder): eigene Status, die im Netz selbst gepostet wurden (Bridge-Link 1.5, status.own,
 *     etwa am Handy in WhatsApp), stehen unter den eigenen mit `network` und `netLabel` („In … gepostet“);
 *     „storyDelete“ antwortet bei Status im Netz mit `netDeleted` (false: dort nicht gelöscht). Ebenso ohne neue Stufe
 *     (Bridge-Link 1.6): Bei zwei eigenen Logins desselben Netzes trägt ein solcher Status `netAccount` – über welche Nummer
 *     („…2414“, „In … gepostet · …2414“); fehlt bei nur einem Login.
 * 13. Online-Status in Netz-Chats (Bridge-Link 1.4): Netz-Einzelchats tragen in `status` „online“ bzw. „zuletzt online …“
 *     (übersetzt wie bei MeshUp-Kontakten; fehlt = unbekannt, verborgen oder der Austausch ist aus), `chatInfo` ebenso
 *     `status`. Der Computer meldet mit `{t: "netWatch", chat, watching}`, dass er gerade in einen Netz-Chat schaut
 *     (Fenster fokussiert, Chat offen; alle 30 s wiederholt, `watching: false` beim Verlassen) – das Handy reicht es an
 *     die Bridge weiter: Solange jemand hinschaut, ist man im Netz „online“. Das Profilbild in der Info öffnet sich beim
 *     Anklicken groß (die Bilder kommen wie bisher über „avatar“, schon in voller Größe).
 * 14. Menü zum Chat in der Chatliste ([DesktopChatActions], desktop/src/renderer/chatmenu.js): `{t: "chatUnread", chat,
 *     unread}` markiert als ungelesen (Zähler mindestens 1, bis der Chat gelesen wird) bzw. als gelesen – Netz-Chats auch
 *     im Netz (NetCommand „mark_unread“); `{t: "netArchive", chat, archived}` archiviert einen Netz-Chat im Netz bzw. holt
 *     ihn zurück (damals kannte MeshUp selbst kein Archiv – das eigene kam mit Stufe 44, siehe dort). Netz-Chats tragen
 *     in der Chatliste `netArchived`. Fehler
 *     CHAT_NOT_ALLOWED (falsche Art Chat) bzw. NET_SETTING (im Netz nicht übernommen). Stumm, Anheften, Favorit, Leeren,
 *     Löschen, Blockieren und Verlassen laufen wie bisher über „chatSet“, „clearChat“, „deleteChat“, „block“, „group“.
 * 15. Weiterleiten auch an Kontakte ohne Chat, wie in der App: `{t: "forwardTargets", query}` liefert die Auswahl
 *     ([forwardTargets]: Abschnitte „recent“ = Chats, „contacts“ = MeshUp-Kontakte ohne Chat, „network“ = je Netz
 *     „Über WhatsApp“ mit Netz-Einzelchats und Kontakten des Netzes ohne Chat, Favoriten oben; die Suche findet Namen und
 *     Telefonnummern, gefiltert auf dem Handy wie in der App; `loading` = Name des Netzes, dessen Kontaktliste noch kommt –
 *     dann nach kurzer Zeit noch einmal fragen). „forward“ nimmt statt `chats` auch `targets` (IDs aus dieser Auswahl):
 *     Ein Ziel ohne Chat bekommt ihn erst jetzt – MeshUp-Kontakte hier, Kontakte im Netz über die Bridge (create_dm,
 *     höchstens 15 s); die Antwort nennt dazu `chats` und `failed` ([forwardResult]). Ältere Computer schicken weiter
 *     `chats`, ältere Handys kennen „forwardTargets“ nicht – der Computer zeigt dann wie bisher nur Chats.
 *     Ohne neue Stufe (nur ein zusätzliches Feld): Das Profil trägt `mediaQuality` („low“ … „original“, [qualityName]) –
 *     die Vorauswahl der Medienqualität aus den Einstellungen; der Sendedialog am Computer öffnet jedes Mal damit.
 *     Ebenso ohne neue Stufe: Status in „stories“ tragen ihre Linkvorschau als `link` = `{url, title, description,
 *     imageId}` (Bild per „avatar“ wie Profilbilder); ältere Computer überlesen es. „storyPost“ mit einem Link im Text bzw.
 *     in der Bildunterschrift: Das Handy lädt die Vorschau vor dem Verteilen (höchstens 8 s, nur mit Linkvorschauen an).
 * 16. Medien eines Chats, Anrufliste und eigenes Profil, wie in der App:
 *     - `{t: "gallery", chat, tab, beforeTime?, beforeId?, limit?}` ([DesktopGallery]): „Medien, Links und Doks“ eines Chats
 *       (Reiter „media“, „docs“, „links“ wie ui.chat.MediaGalleryScreen), seitenweise neueste zuerst (`limit` 60, höchstens
 *       200; weiter hinter `time`/`id` des letzten Eintrags) → `{chat, items, more, counts?}`, Einträge im Nachrichten-JSON
 *       wie im Chat samt `chat`, `counts` = `{media, docs, links, total}` nur auf der ersten Seite. Bilder und Dateien
 *       holt der Computer wie im Chat („media“, „fileInfo“, „fileChunk“, „download“ – für jeden Chat, nicht nur den offenen).
 *     - `{t: "calls", limit?}` ([DesktopCallLog]): Anrufliste wie im Reiter „Anrufe“ (`limit` 100, höchstens 300) →
 *       `{calls: [{id, chat, peerKey, title, avatarId, group, network, netLabel, outgoing, status, missed, video, time,
 *       sec}]}`, `status` answered, missed, unanswered, declined oder failed. Ändert sie sich, kommt `{t: "event",
 *       e: "calls", calls}` (die neuesten 100, gleich beim Verbinden) – nur an Computer ab dieser Stufe.
 *     - `{t: "profileSet", name?, about?, avatarUpload?, avatarSize?, avatarRemove?}` ([DesktopProfile]): eigenes Profil wie
 *       im Profil-Editor der App, das Bild vorher per „upload“; danach das Ereignis „profile“. Fehler NAME_EMPTY (leerer
 *       Name), UPLOAD, IMAGE, BAD_REQUEST (auch bei unbekanntem Reiter in „gallery“).
 * 17. Neuer Chat am Computer auch mit Kontakten im Netz, wie „Neuer Chat“ in der App: `{t: "startTarget", target}` mit der
 *     ID eines Ziels aus „forwardTargets“ → `{chat}`. Ein bestehender Chat bleibt, ein MeshUp-Kontakt bekommt seinen hier,
 *     ein Kontakt im Netz über die Bridge (create_dm, höchstens 15 s) – derselbe Weg wie beim Weiterleiten. Fehler
 *     BAD_REQUEST (ohne `target`), CHAT_NOT_FOUND (kein Ziel der Auswahl), START_FAILED (mit dem Grund der Bridge, etwa
 *     „Diese Nummer ist nicht im Netz“).
 * 18. Status am Computer erstellen wie in der App ([DesktopStories]):
 *     - Videostatus: „storyPost“ `{upload, size, caption?, alsoNet?, mime?}` mit `mime` video/… (oder einer Datei, die am
 *       Kopf ein Video ist: MP4, MOV, 3GP, WebM, AVI) geht wie ein in der App gewähltes Video als Status – umgewandelt
 *       (720p), länger als 30 s (seit Stufe 19 90 s) auf den Anfang gekürzt, mit Vorschaubild, mit `alsoNet` auch ins
 *       Netz der Bridge; → `{story}`, sobald er verteilt ist (das Umwandeln dauert – der Computer wartet lange genug; geht
 *       die Verbindung vorher verloren, wird er trotzdem fertig und kommt mit dem Ereignis „stories“). Fehler VIDEO (nicht
 *       lesbar), SEND_FAILED (gescheitert bzw. am Handy abgebrochen – dann „Abgebrochen“), UPLOAD. Fotos (`mime`
 *       image/… bzw. ohne) wie bisher. Ohne neue Anfrage – ältere Handys versuchen ein Video als Foto (IMAGE), daher die
 *       Stufe.
 *     - Ohne eigene Stufe (nur ein zusätzliches Feld): Das Profil trägt `storyVideoMaxMs` (30000, seit Stufe 19 90000) – so
 *       lang wird ein Videostatus höchstens, längere kürzt das Handy auf den Anfang.
 *     - `{t: "storyPrivacy"}` → `{mode, except, only}` (`mode` contacts, except oder only wie „Status-Datenschutz“ der App,
 *       beide Listen mit Schlüsseln immer, so wie gespeichert); `{t: "storyPrivacySet", mode, except?, only?}` → `{}` –
 *       gespeichert wie in der App (nur die Liste der gewählten Art, fehlt sie: bleibt die gespeicherte; Schlüssel, die
 *       die App nicht anbietet, fallen weg; leer ist erlaubt), abgeglichen mit den eigenen Geräten. Angeboten werden die
 *       gespeicherten, nicht blockierten Kontakte – Namen und Bilder liefert „contacts“. Fehler BAD_REQUEST (unbekannte
 *       Art, Liste kein Array). Kein Ereignis: Der Computer fragt beim Öffnen neu. Später ohne eigene Stufe dazu: `allowSave`
 *       in beiden (Speichern und Weiterleiten erlauben) und `noSave` an jedem Status – siehe [DesktopStories].
 * 19. Videos am Computer zuschneiden wie in der App ([DesktopVideoTrim]) – ohne neue Anfrage, nur Felder:
 *     - „storyPost“ mit einem Video und die Videos (`as: "video"`) in den `items` von „sendMedia“ nehmen `trimStartMs` und
 *       `trimEndMs` (ms im Quellvideo, je optional; Zahlen, auch mit Nachkommastellen): nur dieser Ausschnitt geht raus –
 *       derselbe Weg wie in der App (Status: umgewandelt und zugeschnitten; Chat: in einer umwandelnden Stufe beim
 *       Umwandeln, in „original“ nur zugeschnitten). Ohne Anfang ab 0, ohne Ende bis zum Schluss, beim Status höchstens
 *       90 s ab dem Anfang. Geprüft gegen die Länge laut Handy: 0 ≤ Anfang < Ende ≤ Länge (bis 500 ms darüber gilt als
 *       Ende), beim Status Ende − Anfang ≤ 90000 – sonst BAD_REQUEST, ebenso für Angaben, die keine Zahl sind, und für
 *       Zuschnitt an Fotos und Dateien; VIDEO, wenn sich die Länge des Videos nicht lesen lässt. Bei „sendMedia“ wird alles
 *       geprüft, bevor etwas gesendet wird. Ohne die Felder wie bisher (Status: die ersten 90 s, Chat: das ganze Video).
 *     - Das Profil trägt `storyVideoMaxMs` = 90000: Status-Videos bis 90 s (vorher 30 s, auch für ältere Computer).
 *     Ältere Handys überlesen die Felder und schicken das ganze Video (Status: dessen Anfang) – daher die Stufe; der Computer
 *     bietet das Zuschneiden erst ab ihr an (phonecompat.js, Funktion `videoTrim`).
 * 20. Aus dem Status in den Chat wie im Betrachter der App ([DesktopStories]): `{t: "storyChat", story}` → `{chat}` – der
 *     Chat mit dem Verfasser eines fremden Status (ChatRepository.chatForStory): bei MeshUp-Kontakten der Einzelchat (bei
 *     Bedarf angelegt), bei Status aus einem anderen Netz der Einzelchat dort (über die Bridge angelegt, falls nötig,
 *     höchstens 15 s). Fehler STORY_NOT_FOUND, NOT_ALLOWED (eigener Status), START_FAILED (kein Chat möglich). Ältere
 *     Handys: Der Computer nimmt bei MeshUp-Kontakten „startChat“ und bietet es bei Status aus einem anderen Netz nicht an
 *     (phonecompat.js, Funktion `storyChat`).
 * 21. Erwähnungen in Gruppen wie in der App ([DesktopMentions]): Nachrichten tragen `mentions` = `[{id, start, length, me,
 *     name, open}]` (Bereiche im Rohtext samt „@“, UTF-16), Chats in der Liste `mention` (ungelesene Erwähnung von mir);
 *     „send“, „edit“ und „schedule“ nehmen `mentions` = `[{id, start, length}]`, „chatInfo“ nennt je Mitglied
 *     `mentionName` und `detail` für die Vorschläge nach „@“, und `{t: "mentionChat", chat, member}` → `{chat}` öffnet den
 *     Einzelchat mit einem erwähnten Mitglied. Ältere Handys überlesen `mentions` und senden nur den Text – der Computer
 *     bietet die Vorschläge erst ab dieser Stufe an (phonecompat.js, Funktion `mentions`).
 * 22. Mitglieder einer Netz-Gruppe verwalten wie in der Netz-Info der App ([DesktopNetMembers], Bridge-Link 1.14):
 *     „chatInfo“ einer Netz-Gruppe nennt `memberActions` (kick, ban, unban, invite, revoke – was ich hier darf), `reason`,
 *     `banned` = `[{key, name, detail}]` und `invited` = `[{key, name}]` (Einladung zurückziehen: „kick“);
 *     `{t: "netMember", chat, member | identifier, action, reason?}` → `{}` bzw.
 *     `{pending: true}` entfernt, bannt, entbannt bzw. lädt ein (Fehler MEMBER_FAILED mit der Meldung der Bridge,
 *     NOT_ALLOWED, BAD_REQUEST), `{t: "netMemberCandidates", chat}` → `{contacts, phone, byId, idHint}` nennt, wen man
 *     hinzufügen kann. Ohne eigene Stufe dazu `memberCount` an „chatInfo“ (Zahl aller Mitglieder, die Liste großer
 *     Gruppen ist gekürzt) – ältere Computer zählen die Liste. Ältere Handys kennen die Anfragen nicht – der Computer
 *     bietet die Verwaltung erst ab dieser Stufe an (phonecompat.js, Funktion `netMembers`).
 * 23. Status in Chats teilen und weiterleiten wie im Betrachter der App ([DesktopStories]): `{t: "storyShare", story,
 *     targets}` (nur die ID, Ziele aus „forwardTargets“ mit `for: "storyShare"`) und `{t: "storyForward", story, targets}`
 *     (als Foto bzw. Video) → wie „forward“ mit `targets`, beim Weiterleiten ggf. `pending: true`. Fehler STORY_NOT_FOUND,
 *     NOT_ALLOWED. Ältere Handys kennen die Anfragen nicht – der Computer bietet beides erst ab dieser Stufe an
 *     (phonecompat.js, Funktion `storyShare`).
 * 24. Karte am Computer wie in der App ([DesktopMap]): `{t: "mapTile", z, x, y}` → `{mime, data}` (OSM-Kachel aus dem
 *     Speicher des Handys; MAPS_OFF, BAD_REQUEST), `{t: "liveStop", message?}` → `{}` (eigenen Live-Standort beenden),
 *     `{t: "liveMap"}` → `{live}` und das Ereignis `{t: "event", e: "liveMap", live}` mit allen laufenden
 *     Live-Standorten (nur an Computer ab dieser Stufe). Ältere Handys kennen nichts davon – der Computer öffnet Standorte dann wie bisher bei OpenStreetMap
 *     (phonecompat.js, Funktion `liveMap`).
 * 25. WhatsApp-Anrufe am Computer ([DesktopNetCalls], Anrufe über die eigene Bridge) – keine neue Anfrage, nur Felder: Netz-Chats
 *     in „chats“ und „chatInfo“ sowie Netz-Einträge der Anrufliste tragen `canCall` (Einzelchat, Bridge mit call.v2, Fähigkeit
 *     call.audio; nur Sprache),
 *     „callStart“ mit einem Netz-Chat ruft über die Bridge an, das Ereignis „call“ nennt `network` und `netLabel` (Name und
 *     Bild des Kontakts im Netz, `chat` = der Netz-Chat). Netz-Anrufe sieht ein Computer erst ab dieser Stufe – ältere
 *     zeigten „Ende-zu-Ende-verschlüsselt“. Ältere Handys: Der Computer zeigt den Anrufknopf in Netz-Einzelchats gesperrt
 *     (phonecompat.js, Funktion `netCalls`).
 * 26. Info zu einem Gruppenmitglied wie „Info anzeigen“ in der App ([DesktopMemberInfo]): `{t: "memberInfo", chat, member}`
 *     → wie „chatInfo“ eines Einzelchats (MeshUp-Kontakt bzw. Kontakt im Netz) samt `chat` = dem Einzelchat, wenn es ihn
 *     schon gibt – ohne einen anzulegen. Fehler CHAT_NOT_FOUND, NOT_ALLOWED (kein Mitglied, ich, anonym). Ohne neue Stufe
 *     dazu `chat` an „chatInfo“ eines Einzelchats. Ältere Handys kennen die Anfrage nicht – der Computer öffnet dann wie
 *     bisher den Chat mit dem Mitglied („mentionChat“) bzw. bietet die Info nicht an (phonecompat.js, Funktion `memberInfo`).
 * 27. In einem Netz anmelden am Computer ([DesktopNetLogin]) – vor allem per QR-Code, den die Handy-App des Netzes scannt:
 *     `{t: "netLogins"}` → `{networks, active}` (Netze der gekoppelten Bridges mit Logins und Login-Wegen, laufende
 *     Anmeldungen samt Schritt, QR-Code als SVG), `{t: "netLoginStart", bridge, network, flow}`, `{t: "netLoginSubmit",
 *     bridge, process, input}` und `{t: "netLoginClose", bridge}` → `{}`; Ereignis `{t: "event", e: "netLogins", …}` bei jeder
 *     Änderung (nur an Computer ab dieser Stufe). Web-Anmeldungen der Netze (Cookies) gehen nur am Handy (PHONE_ONLY).
 *     Ältere Handys kennen nichts davon – der Computer zeigt die Seite nicht (phonecompat.js, Funktion `netLogin`).
 * 28. Teil-Updates statt ganzer Listen ([DesktopDiff]): Das Ereignis „chats“ trägt an Computer ab dieser Stufe `partial: true`
 *     mit `chats` = nur geänderten bzw. neuen Chats und `order` = allen IDs in der Reihenfolge der Liste, „messages“ ebenso mit
 *     `messages` = geänderten bzw. neuen Nachrichten und `removed` = gelöschten IDs. Das erste „chats“ einer Verbindung und die
 *     Antwort auf „open“ sind ganz. Unverändertes geht an keinen Computer mehr. Ältere Computer bekommen ganze Listen.
 *     Ohne neue Stufe dazu: „open“ mit `read: false` öffnet den Chat, ohne ihn als gelesen zu markieren (der Computer ist nicht
 *     vorn), „media“ mit `preview` = längster Seite liefert ein Foto verkleinert (JPEG, im Cache gemerkt) – ältere Computer
 *     schicken beides nicht.
 * 29. Erwähnungen in Bildunterschriften ([DesktopMentions.caption]) – keine neue Anfrage, nur ein Feld: Jeder Teil in `items`
 *     von „sendMedia“ nimmt `mentions` = `[{id, start, length}]` in seiner `caption` wie „send“ (Bereiche im Text vor dem
 *     Kürzen um Leerraum außen), in Gruppen und Netz-Gruppen geht es mit der Bildunterschrift (Payload.Message.mentions). Ältere
 *     Handys überlesen das Feld und senden nur den Text – der Computer bietet dort keine Vorschläge an (phonecompat.js,
 *     Funktion `captionMentions`).
 * 30. Fotos, Videos und Dateien planen wie im Sendedialog der App ([DesktopScheduledMedia]): `{t: "scheduleMedia", chat, items,
 *     quality, replyTo?, at}` (Teile wie bei „sendMedia“, vorher per „upload“) → `{scheduled}`; gesendet wird zum Zeitpunkt wie
 *     ein „sendMedia“ (Album, Qualität, Ausschnitt). Geplante Nachrichten des offenen Chats tragen bei Medien `media` =
 *     `{viewOnce, parts: [{kind, name, mime, size, caption}], thumbId}` und als `text` die erste Bildunterschrift;
 *     „scheduledEdit“ nimmt dafür `captions` (je Teil). Ältere Handys kennen „scheduleMedia“ nicht – der Computer bietet
 *     „Senden planen“ im Sendedialog erst ab dieser Stufe an (phonecompat.js, Funktion `scheduleMedia`).
 * 31. Kontaktanfrage aus einer Gruppe heraus ([DesktopContactRequest], wie „Kontaktanfrage senden“ in der App): „chatInfo“ einer
 *     MeshUp-Gruppe nennt je Mitglied `request` (kein gespeicherter Kontakt, dem man eine Anfrage schicken kann – nicht ich,
 *     nicht anonym, nicht blockiert, ich dort nicht als Pseudonym; Regeln in data.ContactRequests), „memberInfo“ ebenso;
 *     `{t: "contactRequest", chat, member}` → `{sent}` speichert das Mitglied als Kontakt und stellt sich vor, mit der Gruppe
 *     als Herkunft (Payload.Profile.viaGroup). Fehler CHAT_NOT_FOUND, NOT_ALLOWED. Ältere Handys kennen die Anfrage nicht – ein
 *     Klick auf eine Erwähnung öffnet dort wie bisher die Info zum Mitglied (phonecompat.js, Funktion `contactRequest`).
 * 32. Im laufenden Sprachanruf zu Video wechseln wie in der App ([DesktopVideoSwitch], call.CallUpgrade): Das Ereignis „call“
 *     trägt `canVideo`, `videoHint`, `videoRequest` (`sent`/`received`) und `videoNotice`; `{t: "callVideoRequest", cancel?}`
 *     fragt (im Gruppenanruf: Kamera an, das macht ohne Rückfrage einen Gruppen-Videoanruf) bzw. zieht zurück,
 *     `{t: "callVideoAnswer", accept}` beantwortet die Anfrage des Gegenübers → `{}` – nur auf dem Computer, auf dem Ton und
 *     Bild gerade laufen. Ältere Computer überlesen die Felder; nach dem Wechsel zeigen sie das Bild wie bei jedem Videoanruf
 *     (`video` wird true), gefragt wird dann an der Anrufansicht des Handys. Ältere Handys: kein Knopf (phonecompat.js,
 *     Funktion `videoSwitch`).
 * 33. Aus „Gesehen von“ am eigenen Status in den Chat mit dem Betrachter wie in der App ([DesktopStories],
 *     ChatRepository.chatForViewer): `{t: "storyChat", story, viewer}` → `{chat}` – `viewer` ist der Schlüssel bzw. die
 *     x:-ID aus „storyViews“; MeshUp-Kontakte bekommen ihren Einzelchat (bei Bedarf angelegt), Betrachter aus einem anderen
 *     Netz den Einzelchat dort (über die Bridge, höchstens 15 s). Fehler NOT_ALLOWED (kein eigener Status bzw. kein
 *     Betrachter davon), START_FAILED. Ältere Handys überlesen `viewer` und lehnen den eigenen Status ab (NOT_ALLOWED) – der
 *     Computer nimmt dort bei MeshUp-Kontakten „startChat“ (phonecompat.js, Funktion `viewerChat`).
 * 34. Gesperrte Chats ([DesktopChatLocks], data.ChatLocks): Die gibt es am Computer nicht – das Handy lässt sie für jeden Computer
 *     aus Chatliste, Suche, markierten Nachrichten, Live-Standorten, Weiterleiten und der Anrufliste (ohne Link) heraus, Anfragen
 *     zu ihnen scheitern mit CHAT_NOT_FOUND bzw. PHONE_ONLY. Ab dieser Stufe trägt die Chatliste („chats“, Antwort und
 *     Ereignis) `lockedHint` – true, wenn es gesperrte, nicht ausgeblendete Chats gibt; der Computer zeigt dann „Gesperrte
 *     Chats sind nur auf dem Handy sichtbar“ und schließt einen offenen Chat, der aus der Liste verschwindet. Ältere Computer
 *     überlesen das Feld (phonecompat.js, Funktion `lockedChats`).
 * 35. Sticker ([DesktopStickers]): Sticker-Nachrichten (Art IMAGE bzw. FILE) tragen `sticker` = `{id, emoji, animated, lottie,
 *     pack: {id, name, publisher}|null, fav, ready}`; „media“ mit `sticker: true` liefert ihr Medium (WebP, PNG bzw. Lottie-JSON).
 *     Die Sammlung des Handys: `{t: "stickers"}` → `{recent, favorites, packs}`, `{t: "stickerMedia", sticker, still?}`,
 *     `{t: "stickerSend", chat, sticker, replyTo?}`, `{t: "stickerFav", fav, sticker? | message?}`, `{t: "stickerToPack", message,
 *     pack? | newPack?}` → `{pack}` und `{t: "stickerCreate", upload, name, emoji?, pack?, newPack?, fav?, send?, replyTo?}` → `{sticker}` (am
 *     Computer erstellt, das Handy rechnet auf WebP 512² ≤ 100 KiB um); Ereignis `{t: "event", e: "stickers"}` bei jeder Änderung
 *     (nur an Computer ab dieser Stufe). Ältere Computer zeigen Sticker als Foto bzw. Datei; ältere Handys: kein Sticker-Reiter,
 *     kein Editor (phonecompat.js, Funktion `stickers`).
 * 36. Threads wie Matrix m.thread ([DesktopThreads], data.Threads): Nachrichten tragen `thread` (Wurzel, nur an Thread-Nachrichten),
 *     `replyFallback: true` (nur wenn gesetzt – `reply` ist dann nur der Rückfall für Geräte ohne Threads, kein Zitat) und Wurzeln
 *     mit Antworten `threadInfo` = `{count, lastAt, lastSender, lastSenderKey, lastText, lastKind, unread, mine}`. Für Computer ab
 *     dieser Stufe liefern „open“, „more“, „around“ und das Ereignis „messages“ nur die Haupt-Timeline (ohne Thread-Antworten);
 *     „open“ mit read liest nur sie; „around“ zu einer Thread-Nachricht liefert die Haupt-Timeline um ihre Wurzel und `thread`.
 *     Neu: `{t: "thread", chat, root, limit?, read?}` → `{chat, root, rootMessage, messages}` (Wurzel bzw. null, Antworten
 *     chronologisch), danach Ereignis `{t: "event", e: "threadMessages", chat, root, rootMessage, messages, removed?, partial?}`
 *     (Diff wie „messages“, ein offener Thread je Verbindung neben dem offenen Chat), `{t: "threadClose"}` → `{}`,
 *     `{t: "threadMore", chat, root, before, limit?}` → `{chat, root, messages}`, `{t: "threads", chat}` → `{chat, threads:
 *     [{root, rootMessage, count, lastAt, lastSender, lastSenderKey, lastText, lastKind, unread, mine}]}` (neueste Aktivität
 *     zuerst). `{t: "read", chat, root?, main?}`: mit `root` nur dieser Thread, mit `main: true` nur die Haupt-Timeline, sonst
 *     der ganze Chat. `thread` (Wurzel) nehmen „send“, „schedule“, „sendMedia“, „scheduleMedia“, „sendVoice“, „poll“,
 *     „stickerSend“ und „stickerCreate“ (mit send) – das Handy rechnet Rückfall-Antwort und `replyFallback` selbst, `replyTo` ist
 *     dann eine echte Antwort im Thread. `netCaps.thread` an jedem Chat (Netz-Chats laut caps.thread, MeshUp-Chats true,
 *     Broadcast-Listen false), die Chatliste nennt `lastThread` (letzte Nachricht im Thread), Treffer der Suche (`threads` bzw.
 *     `thread` je Treffer), markierte und angepinnte Nachrichten `thread`. Ältere Computer sehen wie bisher alle Nachrichten
 *     chronologisch, Thread-Antworten über `reply` als Antworten; ältere Handys: keine Threads (phonecompat.js, Funktion `threads`).
 * 37. Anrufliste löschen wie in der App ([DesktopCallLog], ChatRepository.deleteCalls): `{t: "callsDelete", ids}` → `{deleted}`
 *     (IDs aus „calls“ – eine zusammengefasste Zeile „(3)“ schickt alle drei) bzw. `{t: "callsDelete", all: true}` → `{deleted}`
 *     („Anrufliste löschen“: alles bis zum jüngsten Eintrag). Nur die Liste, die Hinweise in den Chats bleiben; auch auf den
 *     anderen eigenen Geräten des Kontos. Danach wie sonst das Ereignis „calls“. Ältere Handys: kein Löschen (phonecompat.js,
 *     Funktion `callsDelete`).
 * 38. Weiterleiten am Computer wie in der App mit „Zuletzt kontaktiert“ (share.ChatTargets.contactedFirst) – keine neue
 *     Anfrage, nur ein Feld: „forwardTargets“ mit `layout: "contacted"` ([LAYOUT_CONTACTED]) liefert oben den Abschnitt
 *     „contacted“ (bis 8 Chats, in die man selbst zuletzt geschrieben bzw. angerufen hat – ChatRepository.lastOwnPerChat,
 *     MeshUp und Netze gemischt), darunter „chats“ (die übrigen Chats nach letzter Aktivität). MeshUp-Kontakte („contacts“)
 *     und Kontakte im Netz („network“) ohne Chat gibt es nur mit Suche – als Abschnitte mit `searchOnly: true`; ohne Suche
 *     fehlen sie, dafür trägt die Antwort `searchHint` (true: es gibt solche Ziele bzw. die Kontaktliste eines Netzes kommt
 *     noch – der Computer zeigt dann wie die App „Kontakte ohne Chat … findest du über die Suche“). „forward“ mit `targets`,
 *     „startTarget“ und „storyForward“ nehmen dieselben Ziele wie bisher. Ohne `layout` (ältere Computer und „Neuer Chat“,
 *     der daraus nur die Netz-Abschnitte nimmt) und mit `for: "storyShare"` bleibt die Antwort genau wie in Stufe 15 bzw.
 *     23. Ältere Handys überlesen das Feld und schicken die Abschnitte von Stufe 15 – der Computer schickt es erst ab dieser
 *     Stufe (phonecompat.js, Funktion `forwardContacted`).
 * 39. Geteilte Sticker-Pakete ([DesktopStickers], data.StickerPacks): Paketnachrichten (Art 12) tragen `stickerPack` = `{name,
 *     count, publisher, previews, added, ready}`, „media“ mit `pack: i` liefert das i-te Vorschaubild (PNG), `{t:
 *     "stickerPackAdd", message}` → `{pack, name}` fügt das Paket bei den eigenen Stickern hinzu (FILE_INCOMPLETE, solange das
 *     Paket als Datei noch aufs Handy lädt; das Handy lädt es dafür). Ältere Computer zeigen den Text „Sticker-Paket „Name““,
 *     ältere Handys schicken kein `stickerPack` (phonecompat.js, Funktion `stickerPacks`).
 * 40. Status-Editor am Computer wie in der App ([DesktopStoryOverlays], ui.stories.StoryEditorScreen) – keine neue Anfrage,
 *     nur Felder: „storyPost“ mit einem Foto bzw. Video nimmt `overlays` = Text-, Emoji- und Sticker-Ebenen von hinten nach
 *     vorn (`{kind: "text"|"emoji"|"sticker", text?, sticker?, color, x, y, scale, rotation, size, highlight?}` – Mitte 0..1
 *     im fertigen Bild, Drehung in Grad im Uhrzeigersinn, `size` die Schriftgröße vom Regler, `color` ARGB, `highlight` =
 *     `{kind: "none"|"outline"|"box", color?, alpha?, weight?}`, `sticker` = ID aus „stickers“) und `strokes` = Pinselstriche
 *     (`{color, width, points: [[x, y], …]}`, Breite relativ zur Bildbreite). Das Handy brennt sie genau wie der Editor der App
 *     ein – ins Foto (in dessen Auflösung, höchstens 2048 px) bzw. als Overlay ins Video (der Zuschnitt der Stufe 19 bleibt);
 *     fehlende Sticker fallen weg, Unbekanntes wird überlesen, höchstens 40 Ebenen, 200 Striche mit je 2000 Punkten, Text bis
 *     700 Zeichen. Der Computer zeigt die Ebenen mit denselben Maßen (StoryOverlayStyle, desktop/src/renderer/storylayers.js).
 *     Ältere Handys überlesen die Felder und posten das Foto bzw. Video ohne – der Computer bietet die Werkzeuge erst ab
 *     dieser Stufe an (phonecompat.js, Funktion `storyEditor`).
 * 41. Eigene Emoji der Netze ([DesktopCustomEmojis], data.CustomEmojis – Steam-Emoticons, Discord-/Matrix-Emoji): Nachrichten tragen
 *     `emojis` = `[{start, length, name, id, animated, w, h}]` (Bereiche im Rohtext wie `mentions`, dort steht der Kurzname
 *     „:name:“; `id` = SHA-256 des Bildes), Reaktionen der Nachricht und „reactors“ `image` (= `id`; `emoji` ist dann der
 *     Kurzname); `{t: "customEmoji", emoji: id}` → `{mime, data}` liefert das Bild (PNG, GIF, WebP bzw. JPEG). Ältere Computer
 *     überlesen die Felder und zeigen den Kurznamen; ältere Handys schicken keine (phonecompat.js, Funktion `customEmoji`).
 *     Ohne neue Stufe (nur ein Feld): In Matrix-Gruppen (networks.NetReadMarks) trägt jede Nachricht, bis zu der jemand
 *     gelesen hat, `readers` = `[{key, name, avatarId, at}]` (zuletzt gelesen zuerst, Bild per „avatar“) – der Computer zeigt
 *     die Profilbilder darunter wie Element und „Gelesen von N Personen“ beim Klick. Ändert sich ein Lesestand, kommen die
 *     betroffenen Nachrichten neu („messages“). Ältere Computer überlesen es, ältere Handys schicken keins.
 * 42. Kontakte im Netz blockieren und Nutzer im Netz suchen ([DesktopNetBlock], Bridge-Link 1.21 block.v1 und search.v1):
 *     Netz-Einzelchats tragen in „chats“ und „chatInfo“ `netBlocked` (Kontakt im Netz blockiert; an anderen Chats null),
 *     `netCaps` dazu `block` (Blockieren anbieten), `blockSpam` („Auch melden“) und `noUnblock` (Freigeben nicht anbieten);
 *     „chatInfo“ eines Netz-Chats trägt dazu `netCaps` wie die Chatliste. `{t: "netBlock", chat, block, reportSpam?}` →
 *     `{blocked}` bzw. `{pending: true}` (die Bridge braucht länger als 15 s – es läuft weiter, der Stand kommt mit „chats“);
 *     Fehler BAD_REQUEST, CHAT_NOT_FOUND, NOT_ALLOWED (nicht angeboten: kein Netz-Einzelchat, ohne `block`, Freigeben mit
 *     `noUnblock`, Melden ohne `blockSpam`), NET_SETTING (mit der Meldung der Bridge). `{t: "netSearch", query, network?}` →
 *     `{query, networks: [{network, label, targets, loading?, error?}]}` – je Netz mit Suche (verbundener Login, Bridge mit
 *     search.v1, caps.search; `network` = ID bzw. Name schränkt ein) die Treffer der Bridge als Ziele wie in „forwardTargets“
 *     (`{id, title, subtitle, avatarId, group, broadcast, netLabel, favorite, newChat, bot}`; `id` = Chat-ID, wenn es den
 *     Einzelchat gibt, sonst die x:-ID des Kontakts). „startTarget“ nimmt diese IDs an (create_dm mit der Ghost-ID, höchstens
 *     15 s). Unter 2 Zeichen fragt das Handy die Bridge nicht (`targets` leer – so erfährt der Computer, wo sich suchen
 *     lässt); `loading: true` = die Bridge antwortet noch, gleich noch einmal fragen. Ältere Handys kennen die Anfragen nicht –
 *     der Computer bietet beides erst ab dieser Stufe an (phonecompat.js, Funktionen `netBlock` und `netSearch`).
 * 43. Umfrageergebnisse über die Bridge ([DesktopNetPolls], Bridge-Link 1.21 pollresults.v1 – Telegram, wo Stimmen nicht einzeln
 *     kommen; networks.NetPollResults): In Netz-Chats, deren Netz `pollResults` meldet, trägt das Umfrage-JSON `netResults: true`
 *     (Zahlen über die Bridge, Wählende ohne Namen) und mit Ergebnis `results` = `{closed, totalVoters, answers: [{index, voters,
 *     chosen}]}` (`index` = Stelle in `options`, ohne Zeitpunkt – gleiche Zahlen ändern die Nachricht nicht); `voters`, je Antwort `count` und `mine`
 *     kommen schon aus dem Ergebnis, `recent` ist leer – ältere Computer zeigen so die richtigen Zahlen. „votes“ liefert für
 *     solche Umfragen je Antwort `count` (neu) und leere `voters`, dazu `netResults` und `results` (das Handy fragt vorher sofort
 *     nach, höchstens 4 s). `{t: "pollResults", message, force?}` → `{results}` (bzw. `results: null`): beim Anzeigen
 *     nachfragen – das Handy fragt die Bridge höchstens alle 30 s je Umfrage (mit `force` sofort, etwa nach einer Stimme), neue
 *     Zahlen kommen dann auch mit „messages“. Das Handy fragt selbst nach, wenn es die Nachrichtenliste schickt, und ~2 s nach
 *     einer eigenen Stimme. Ältere Handys schicken kein `netResults` (phonecompat.js, Funktion `netPollResults`).
 *     Einmal-Ansicht aus Signal und Telegram (viewonce.v1): ohne neue Felder – solche Nachrichten tragen wie bei MeshUp-Kontakten
 *     `viewOnce` {kind, opened, ms}, geöffnet wird nur am Handy (ein großes Foto als Datei-Angebot hat `kind: "photo"`).
 * 44. Chats archivieren (wie bei WhatsApp, conversations.archived): Chats in „chats“ tragen `archived`; „chatSet“ nimmt
 *     `archived` (true/false) an wie `pinned`, `muted` und `favorite`. Archivierte stehen nicht in der Liste, sondern unter
 *     „Archiviert“ oben; sie bleiben archiviert, auch wenn Neues kommt, und zählen nicht zu den Ungelesenen am Reiter. Ältere
 *     Handys schicken kein `archived` – der Computer bietet Archivieren erst ab dieser Stufe an (phonecompat.js, `archive`).
 * 45. Eigene Listen der Chatliste wie „Neue Liste“ bei WhatsApp ([DesktopChatLists], data.ChatLists – nur in MeshUp, auf allen
 *     eigenen Handys gleich): Chats in „chats“ tragen `lists` (IDs der Listen, in denen sie stehen; fehlt = in keiner).
 *     `{t: "chatLists"}` → `{lists: [{id, name, emoji, color, chats}]}` in der Reihenfolge der Chips (`emoji` null = keins,
 *     `color` einer der festen Namen aus devices.ChatListSync.COLORS, `chats` ohne gesperrte), Ereignis „chatLists“ mit
 *     `lists` gleich beim Verbinden und bei jeder Änderung (nur an Computer ab dieser Stufe). `{t: "chatListSet", list?, name,
 *     emoji?, color?, chats?}` → `{list}` legt an (ohne `list` = ID der Liste; `id` ist die der Anfrage) bzw. ändert – `chats` = genau diese Chats, fehlt = unverändert; was
 *     der Computer nicht sieht (gesperrte Chats), bleibt darin. `{t: "chatListDelete", list}` → `{}`, `{t: "chatListAdd", list,
 *     chat, on}` → `{}` („Zu Liste hinzufügen“ im Menü zum Chat). Fehler NAME_EMPTY, LIST_NOT_FOUND, BAD_REQUEST,
 *     CHAT_NOT_FOUND. Ältere Handys kennen die Anfragen nicht – der Computer zeigt Listen erst ab dieser Stufe und sperrt „+“
 *     (phonecompat.js, Funktion `chatLists`).
 * 46. Communitys wie der Reiter „Communitys“ der App ([DesktopCommunities], networks.NetCommunity, community.v1): Ein Computer ab
 *     dieser Stufe bekommt in „chats“ auch die Communitys selbst (netKind „space“, ohne letzte Nachricht – seine Chatliste
 *     blendet sie aus); Netz-Chats tragen `parent`, `announce`, `locked`, `defaultSub`, `selfAdmin`, `topic`, netCaps
 *     `community`. „chatInfo“ einer Netz-Gruppe nennt `topic`, `community` {id, title} und `groupSettings` {announce, locked,
 *     canChange, canAnnounce}, memberActions dazu `promote`/`demote` („netMember“). `{t: "community", action, …}` mit networks, create,
 *     groups, join, link, unlink, linkable, contacts, createGroup, settings, info (Felder in [DesktopCommunities], länger als 15 s mit `pending`). Ältere
 *     Handys kennen nichts davon – der Computer zeigt die Leiste „Communitys“ dann gesperrt (phonecompat.js, `communities`).
 * 47. MeshUp-Communitys ohne Bridge ([DesktopCommunities], data.MeshCommunities, docs/communities-meshup.md): „chats“ trägt
 *     für Computer ab dieser Stufe auch die MeshUp-Communitys (`community: true`, `selfAdmin`, `topic`) und an MeshUp-Gruppen
 *     `parent`, `announce` (nur Admins senden), `defaultSub` (Ankündigungsgruppe), `selfAdmin`, `topic`; „chatInfo“ einer
 *     MeshUp-Gruppe `topic`, `community` und `groupSettings` (`canLock: false`); netCaps der Netz-Chats `communityCmds`
 *     (was das Netz an Community-Befehlen kann; fehlt = alles außer community_join). „community“ mit einer MeshUp-Community
 *     als `chat` bzw. `create` mit `mesh: true` geht ohne Bridge; neu `invite`, `inviteReset` (→ {link, text}) und `leave`
 *     {chat, groups}; `networks` nennt MeshUp zuerst (`mesh: true`); `settings` auch für gewöhnliche MeshUp-Gruppen. Ältere
 *     Handys: nur Netz-Communitys, MeshUp gesperrt (phonecompat.js, `meshCommunities`).
 * 48. „Einmal ansehen“ vom Computer senden ([DesktopViewOnce], sendview.js) – in MeshUp-Chats und, wo Bridge und Netz es
 *     annehmen (Bridge-Link 1.24, viewoncesend.v1), in Netz-Chats: „sendMedia“ und „scheduleMedia“ nehmen `viewOnce: true` für
 *     genau ein Foto bzw. Video (ohne Bildunterschrift, Fotos nie im Original); sonst Fehler VIEW_ONCE, gesendet wird nichts.
 *     netCaps der Netz-Chats tragen `viewOnce` (true/false) und, wenn es geht, `viewOnceKinds` (["image", "video", "voice"]).
 *     Die eigene Einmal-Ansicht kommt wie bisher mit `viewOnce` {kind, opened, ms}. Ältere Handys überlesen `viewOnce` – der
 *     Computer bietet den Schalter erst ab dieser Stufe an (phonecompat.js, `viewOnceSend`).
 * 49. Schreibrechte in Netz-Chats ([DesktopWriteAccess], networks.NetWriteAccess, Bridge-Link 1.25 readonly.v1): Netz-Chats in
 *     „chats“ tragen `readOnly` (true = statt der Eingabe ein Hinweis) und dann `writeNotice` ("admins", "moderators", "level",
 *     "denied"), bei "level" dazu `sendLevel` und `ownLevel` (Matrix). Das Handy entscheidet – auch für Bridges ohne readOnly
 *     (dann wie community.v1). Ältere Handys schicken kein `readOnly`; der Computer bleibt bei `announce`/`selfAdmin`
 *     (phonecompat.js, `writeNotice`).
 * 50. Mitglieder einer Community sehen und einladen ([DesktopCommunities], networks.CommunityMembers, Bridge-Link 1.26
 *     communitymembers.v1; MeshUp: die Mitglieder der Ankündigungsgruppe): „community“ mit `members` (→ {members: [{key, name,
 *     role, mine, invited, anonymous, avatarId}], count, partial, canInvite, canInviteLink}), `addMembers` {chat, members}
 *     (→ {added, failed}), `inviteLink` {chat, reset?} (→ {link, resettable, joinRule, text}) und `memberChat` {chat, member}
 *     (→ {chat}); `contacts` bei Netzen auch für Nicht-Admins, wo das Netz Einladen zulässt (Matrix). Ältere Handys: keine
 *     Mitglieder auf der Seite der Community (phonecompat.js, `communityMembers`).
 * 51. Einladungen zu Communitys als Anfrage ([DesktopCommunityInvites], data.CommunityInvites; Netz: Bridge-Link 1.27
 *     spaceinvite.v1): Ereignis „communityInvites“ {invites: [{id, community, name, description, avatarId, members, from,
 *     fromName, network, state}]} (auch als „community“ `invites`), „community“ `inviteAnswer` {invite, accept} und
 *     `inviteRevoke` {chat, member}; `members` einer
 *     MeshUp-Community nennt die eigenen Einladungen (`invited`, `declined`), `addMembers` schickt dort Einladungen (→ {added,
 *     invited, failed}). Ältere Handys: keine Einladungen in der Leiste (phonecompat.js, `communityInvites`).
 * 52. WhatsApp-Erweiterungen aus Bridge-Link 1.28 ([DesktopNetInvites]): Nachrichten mit `netInvite` {name, parent, caption,
 *     expiresAt, expired, joinable, image} (Einladung in eine Gruppe als Karte; Bild über „media“ {message, thumb: true}) bzw.
 *     `viewOnceElsewhere` (Einmal-Ansicht nur am Handy); „joinInvite“ {message} bzw. {chat, link} (→ {chat} bzw. {pending});
 *     netCaps `joinInvite` und `inviteLinks`; Netz-Chats mit `threadReplies` (im Thread die Eingabe trotz `readOnly`). Ältere
 *     Handys: nichts davon, der Computer zeigt den Text (phonecompat.js, `netInvites`).
 * 53. Lücken bei Listen und Communitys: „chatListOrder“ {lists} ordnet die eigenen Listen ([DesktopChatLists]; Menü am Chip
 *     „Nach links/rechts“); MeshUp-Community löschen („community“ `dissolve` {chat}, `dismiss` {chat}; Communitys in „chats“ mit
 *     `dissolved`), Mitglieder aus einer Community entfernen („community“ `removeInfo` {chat, member} → {groups, ban},
 *     `removeMember` {chat, member, groups?, ban?} → {removed}; `members` mit `canRemove` – MeshUp, bei Netzen laut
 *     `communityCmds` `remove`, Bridge-Link 1.29), Bilder nicht beigetretener Gruppen in `groups` (`avatarId`)
 *     ([DesktopCommunities]). Ältere Handys: nichts davon (phonecompat.js, `chatListOrder`, `communityDissolve`,
 *     `communityRemove`, `communityGroupAvatars`).
 * 54. Alle Filter-Chips sortierbar wie bei WhatsApp ([DesktopChatLists], devices.ChatFilterOrder): „chatLists“ und das Ereignis
 *     tragen `filters` {order, hidden} – „Ungelesen“, „Favoriten“, „Gruppen“ (`@unread`, `@favorites`, `@groups`) und die
 *     Listen in einer Reihenfolge nach „Alle“, ausgeblendete eingebaute; „chatFilterOrder“ {order} ordnet alle gemeinsam,
 *     „chatFilterHide“ {filter, hidden} blendet einen eingebauten aus bzw. ein. Ältere Handys: nur die Listen lassen sich
 *     ordnen (Stufe 53), die eingebauten stehen vorn (phonecompat.js, `chatFilters`).
 * 55. Netz-Chips (WhatsApp, Signal …) gehören zur Reihenfolge der Filter-Chips ([DesktopChatLists], devices.ChatFilterOrder):
 *     `filters.order` nennt sie mit festem Schlüssel `@net:<Netz>` an ihrem Platz, `filters.hidden` auch ausgeblendete Netze;
 *     „chatFilterOrder“ ordnet sie mit, „chatFilterHide“ blendet auch einen Netz-Chip aus (nur den Chip, die Chats bleiben
 *     unter „Alle“). Ältere Handys: die Netze fest hinter den Listen (phonecompat.js, `chatNetFilters`); ältere Computer
 *     überlesen die Netz-Schlüssel, die Netze behalten dann ihren Platz.
 * 56. Gruppenanrufe ein/aus in MeshUp-Gruppen (Format 3 des Gruppenstands, data.ChatRepository.setGroupCalls): MeshUp-Gruppen in
 *     „chats“ tragen `callsOff` ([DesktopCommunities.meshGroupFields]) – dann kein Gruppenanruf-Knopf (auch nicht für Admins);
 *     „chatInfo“ nennt in `groupSettings` zusätzlich `calls` (erlaubt) und `canCalls`; „community“ [DesktopCommunities.SETTINGS]
 *     nimmt für MeshUp-Gruppen `calls` (true/false, nur Admins) neben bzw. statt `announce`. Ein Gruppenanruf in einer Gruppe mit
 *     Gruppenanrufen aus scheitert mit der Meldung des Handys. Ältere Handys: kein Schalter, Knöpfe wie bisher (phonecompat.js,
 *     `groupCalls`).
 * 57. Suche in den Communitys (docs/communities.md „Suchen und filtern“): MeshUp-Communitys in „chats“ tragen `groupNames`
 *     ([{id, name}] – Gruppen laut Community-Stand, in denen ich nicht bin, [DesktopCommunities.meshCommunityFields]), damit die
 *     Suche sie findet; „search“ nimmt `communities: true` (nur Chats einer Community – „Nachrichten in Communitys“). Ältere
 *     Handys: ohne nicht beigetretene Gruppen, die Nachrichten-Treffer filtert der Computer aus der allgemeinen Suche
 *     (phonecompat.js, `communitySearch`).
 * 58. Admins einer Community ernennen bzw. absetzen (Netz und MeshUp): „community“ [DesktopCommunities.MEMBERS] trägt je Mitglied
 *     `roles` (["promote"], ["demote"] bzw. beides bei Matrix-Moderatoren – leer, wo ich es nicht darf), [DesktopCommunities
 *     .MEMBER_ROLE] `{chat, member, admin}` → `{}` bzw. `{pending: true}` setzt es (MeshUp über die Ankündigungsgruppe, Netz per
 *     „member“ promote/demote am Space). Ältere Handys: kein Eintrag im Menü (phonecompat.js, `communityRoles`).
 * 59. Moderatoren in MeshUp-Gruppen (docs/gruppen-moderatoren.md, Format 4): „chatInfo“ einer Gruppe trägt `moderator` (ich),
 *     `canModerators` (ich darf ernennen) und je Mitglied `moderator`; „group“ `moderator` {chat, key, moderator} ernennt bzw.
 *     setzt ab, „group“ `ban`/`unban` {chat, key} sperrt (und entfernt) bzw. gibt frei – Admins und Moderatoren, die in
 *     „chatInfo“ dazu `banned` ([{key, name}]) bekommen. Moderatoren nutzen „group“ `add`/`remove`/`ban`/`unban` (das Handy
 *     schickt dann eine Moderations-Aktion). MeshUp-Gruppen in
 *     „chats“ tragen `selfModerator` und bei „Nur Admins senden“ `readOnly`/`writeNotice` („moderators“, sobald es welche gibt).
 *     Ältere Handys: nichts davon (phonecompat.js, `groupModerators`).
 * 60. Moderatoren in Netz-Gruppen und -Communitys (Bridge-Link 1.30, nur wo `caps.communityCmds` „moderator“ nennt – Matrix):
 *     „chatInfo“ einer Netz-Gruppe nennt in `memberActions` dazu `moderator`/`unmoderator` und an Mitgliedern `moderator: true`
 *     („Moderator“ statt „Admin“); [DesktopNetMembers.MEMBER] nimmt die Aktionen. „community“ [DesktopCommunities.MEMBERS] nennt
 *     sie in `roles`, [DesktopCommunities.MEMBER_ROLE] nimmt `{chat, member, moderator}` (Netz-Communitys). Ältere Handys: ohne
 *     Moderatoren-Einträge (phonecompat.js, `netModerators`).
 * 61. Textstatus schreiben wie in der App (panels.js textStatusDialog): „storyPost“ mit `text` nimmt `textScale` (Schriftgröße relativ zur
 *     automatischen, wie per Pinch im Editor; [eu.threedns.meshup.data.Stories.textScale] begrenzt sie). Keine neue Anfrage;
 *     ältere Computer schicken keine – dann die automatische Größe (phonecompat.js, `storyTextScale`).
 * 62. Feed am Computer wie in der App ([DesktopFeeds], docs/feeds.md): `{t: "feed", action, …}` mit timeline, author, post,
 *     people, send, react, boost, delete, follow, removeFollower, mute, share, likers, seen (Felder dort); Bilder der Beiträge
 *     per `{t: "feedMedia", image}`, das Video eines Beitrags per „fileInfo“/„fileChunk“/„download“ mit `feed: "<Konto>/<ID>"`;
 *     Ereignis „feed“ {new} beim Verbinden und bei jeder Änderung. Ältere Handys: Leiste „Feed“ gesperrt, geteilte Beiträge
 *     im Chat bleiben Link und Linkvorschau (phonecompat.js, `feed`).
 * 63. Feed wie in der App seit Stufe 62 ([DesktopFeeds.EXTRAS_API]): „feed“ mit `edit` `{post, text, mentions}` (eigenen Beitrag bzw.
 *     Kommentar bearbeiten; am Beitrag `canEdit`, `editedAt`) und `mentionable` (wen ich erwähnen kann); `send` nimmt
 *     `mentions`, für ein Video `trimStartMs`/`trimEndMs` und eine einzelne GIF-Datei (am Beitrag `gif` statt `video`, die
 *     Datei per „fileInfo“/„fileChunk“ mit `feed`); am Beitrag `mentions`; Ereignis „feedNotice“ `{kind, key, name, avatarId,
 *     author, post, text, others}` (neuer Follower, Kommentar, Antwort, Reaktion, Erwähnung; später auch `accepted` = meine
 *     Folge-Anfrage wurde angenommen – Computer, die die Art nicht kennen, überlesen sie) für Benachrichtigungen am Computer;
 *     bei Kommentar, Antwort und Erwähnung auch `item` = ID des Kommentars bzw. Beitrags von `key` (für die Knöpfe „Gefällt
 *     mir“/„Antworten“ der Benachrichtigung: „react“ auf ihn bzw. „send“ mit `reply`/`quote`).
 *     Ältere Handys: ohne Bearbeiten, Erwähnungen, Zuschneiden und Hinweise, ein GIF geht als Foto (phonecompat.js,
 *     `feedEdit`, `feedMentions`, `feedTrim`, `feedGif`, `feedNotices`); ältere Computer überlesen die Felder.
 * 64. Feed – was die App schon konnte ([DesktopFeeds.MORE_API]): „feed“ mit `answerRequest` `{key, accept}` (Folge-Anfrage;
 *     `people` nennt `requests`, Personen `requestAt`), `followLink` (→ `link`, Kontaktkarte mit f=1), `prefs`/`setPrefs`
 *     (Aufbewahrung, Videos automatisch, Benachrichtigungen je Art), `draft`/`saveDraft` (Entwurf des Handys), `block` `{key}`;
 *     `timeline` nimmt `query` (Suche – `tag` und `query` fragen die Datenbank), `boost` nimmt `comment` (am Beitrag `comment`);
 *     am Video `ready`/`size`, an `timeline`/`author`/`post` `autoplay` (Video läuft in der Karte) und `requests` (Zahl).
 *     Ältere Handys: nichts davon (phonecompat.js, `feedRequests`, `feedFollowLink`, `feedSearch`, `feedSettings`,
 *     `feedBoostComment`, `feedDraft`, `feedBlock`, `feedInlineVideo`); ältere Computer überlesen die Felder.
 * 65. Feed – Umfragen, geplante Beiträge, Fotos in hoher Qualität ([DesktopFeeds.PLAN_API]): am Beitrag `poll` `{options,
 *     endsAt, counts, total, myVote, ended}`, „feed“ mit `vote` `{author, post, option}` (null nimmt die Stimme zurück), `send`
 *     nimmt `poll` `{options, days}`; `schedule` `{text, at, uploads, mentions, poll, trimStartMs, trimEndMs}` (→ `scheduled`),
 *     `scheduled` (Liste, auch an `author` beim eigenen Konto, mit `exactAlarms`), `cancelScheduled`/`postScheduled`
 *     `{scheduled}`; `prefs`/`setPrefs` kennen `hqPhotos`, an Fotos `full` `{ready, size}` – die Datei per
 *     „fileInfo“/„fileChunk“/„download“ mit `feed` und `photo` (Nummer des Fotos). Ältere Handys: nichts davon (phonecompat.js,
 *     `feedPolls`, `feedSchedule`, `feedHqPhotos`); ältere Computer überlesen die Felder (Umfrage als Text, Foto als Vorschau).
 * 66. Feed – was die App seit Stufe 65 dazubekam ([DesktopFeeds.POLLS_API]): Mehrfachauswahl (`poll` nennt `multi`, `myVotes`,
 *     `voters`, `closedAt`, `own`; `vote` nimmt `options: [Nummern]` als ganze Stimme, `poll` an `send`/`schedule` nimmt
 *     `multi`), `endPoll` `{post}` (→ `ended`; nur der Verfasser), `voters` `{post}` (→ `options: [{text, voters: [{key, name,
 *     avatarId, at}]}]`, `voters`, `multi`; nur der Verfasser), `editScheduled` `{scheduled, text, at, mentions, poll, media:
 *     "keep" | "none", uploads, trimStartMs, trimEndMs}` (→ `scheduled`; ein geplanter Beitrag nennt dazu `pollMulti`,
 *     `mentions`, `trimStartMs`/`trimEndMs`). Das Ereignis „feed“ kommt auch, wenn eine Datei des Feeds am Handy fertig geladen
 *     ist. Ältere Handys: nichts davon (phonecompat.js, `feedPollMulti`, `feedPollEnd`, `feedPollVoters`, `feedScheduleEdit`,
 *     `feedFileReady`); ältere Computer überlesen die Felder (Mehrfachauswahl sieht dort wie eine Einfachauswahl aus).
 * 67. Abwesenheit des Gegenübers (data.Away): MeshUp-Einzelchats tragen in „chats“ `away` `{from, until, text}`, auch eine
 *     künftige; null = keine. Beginn und Ende der Anzeige bestimmt der Computer. Ältere überlesen das Feld (kein Banner).
 * 68. Status-Editor am Computer wie in der App ([DesktopStoryTools]): „storyTools“ (Schalter für Wetter und Musik, zuletzt gewählte
 *     Orte), „storyWeather“ `{action: search|weather|here}`, „storyMusic“ `{action: start|search|cover|load}`, der Titel selbst per
 *     „fileInfo“/„fileChunk“ mit `storyMusic`; „storyPost“ nimmt `overlay` + `overlaySize` (durchsichtiges Bild über dem Video),
 *     `music` `{track, startMs, endMs}` und `linkCard: false`. Fotos und Farbflächen zeichnet der Computer fertig, dafür genügt
 *     Stufe 2. Ältere Handys: Wetter und Musik gesperrt, Ebenen eines Videos als Daten wie bisher (Stufe 40); ältere Computer
 *     schicken nichts davon.
 * 69. KI-Assistent und eigene Abwesenheit am Computer ([DesktopAssistant]): Ereignis und Anfrage „assistant“ (Einstellungen, nie
 *     Adresse oder Token), „assistantSet“, „assistantLists“ `{list: models|voices}`, „assistantMode“ `{chat, mode}` und an jedem
 *     Chat `assistant` (off|called|every); „transcribe“ `{message, start}` samt `voice.transcript` in „messages“, „speak“
 *     `{message, part}` (Ton in Stücken); „away“ und „awaySet“ `{from, until, text}`. Fehler ASSISTANT_OFF, ASSISTANT_MISSING.
 *     Ältere Handys: nichts davon, der Computer bietet es nicht an; ältere Computer überlesen Ereignis und Felder.
 *
 * Hello (dritte Handshake-Nachricht): `{name, secret|null, version: 1, calls: 1, api, appVersion, push}`.
 * Ältere Computer lesen nur name, secret und calls. Ein Computer ab Stufe 4 schickt vor dem Schließen
 * `{t: "rejected", reason}`, wenn er dieses Handy nicht (mehr) kennt; ältere schließen einfach.
 */
internal object DesktopProtocol {
    const val API_LEVEL = 69
    const val VERSION = 1
    const val CALLS = 1

    /** Der Computer ist jetzt mit einem anderen Handy gekoppelt. */
    const val REJECT_UNKNOWN_PHONE = "unknown-phone"

    /** Der Computer hat gar kein Handy mehr (dort „Handy abmelden“). */
    const val REJECT_NOT_PAIRED = "not-paired"

    /** Kopplungscode abgelaufen oder schon verbraucht. */
    const val REJECT_PAIRING_EXPIRED = "pairing-expired"

    /** Ohne Absage, aber mehrmals gleich wieder getrennt (ältere Computer). */
    const val REFUSED = "refused"

    /** Ab dieser Stufe weckt der Computer das Handy über die Push-Adresse aus dem Hello (desktop/src/main/wake.js). */
    const val WAKE_API = 4

    /**
     * Ab dieser Stufe bekommt der Computer eine neue Push-Adresse sofort ([pushUpdate]) – nicht erst beim nächsten
     * Verbinden. Ältere überlesen die Nachricht; für sie gilt weiter die Adresse aus dem Hello.
     */
    const val PUSH_UPDATE_API = 8

    /** Hello für den Computer; [push] = eigene Push-Adresse zum Wecken, wenn Push an ist. */
    fun hello(name: String, secret: String?, appVersion: String, push: String?): JsonObject = obj(
        "name" to name,
        "secret" to secret,
        "version" to VERSION,
        // Anrufe über den Computer (Protokoll in DesktopCalls).
        "calls" to CALLS,
        "api" to API_LEVEL,
        "appVersion" to appVersion,
        "push" to push,
    )

    /** Ab dieser Stufe verbindet sich das Handy auch über den Mesh-Node (QR-Code mit r=1) und versteht `{t: "unlinked"}`. */
    const val RELAY_API = 9

    /** Art im Handshake des Computers: MeshUp im Browser (eigenes Symbol, „Browser“ statt „Computer“). */
    const val KIND_BROWSER = "browser"

    /** Hat der Computer das Handy abgemeldet (ab Stufe [RELAY_API])? Dann vergisst es ihn ebenfalls. */
    fun unlinked(message: JsonObject): Boolean = message.str("t") == "unlinked"

    /** Neue Push-Adresse für den verbundenen Computer ([push] = null: Push ist aus, er kann das Handy nicht mehr wecken). */
    fun pushUpdate(push: String?): JsonObject = obj("t" to "push", "push" to push)

    /**
     * Muss der Computer die Adresse [current] noch bekommen? Nur ab [PUSH_UPDATE_API] ([remoteApi] aus seiner Info im
     * Handshake) und nur, wenn er bisher eine andere hat ([told]: aus dem Hello bzw. dem letzten [pushUpdate]).
     */
    fun pushUpdateNeeded(remoteApi: Int?, told: String?, current: String?): Boolean =
        (remoteApi ?: 0) >= PUSH_UPDATE_API && told != current

    /** Bestätigung einer [pushUpdate]: Diese Adresse hat der Computer jetzt; [Ack.push] = null heißt „Push aus“. */
    class Ack(val push: String?)

    /** Bestätigt [message] eine neue Push-Adresse? null, wenn es keine Bestätigung ist. */
    fun pushAck(message: JsonObject): Ack? =
        if (message.str("t") == "pushOk") Ack(message.str("push")?.takeIf { it.isNotBlank() }) else null

    /** Grund einer Absage des Computers; null, wenn [message] keine ist. */
    fun rejection(message: JsonObject): String? =
        if (message.str("t") == "rejected") message.str("reason")?.take(32)?.ifBlank { null } ?: REFUSED else null

    /** Ab dieser Stufe: Weiterleiten auch an Kontakte ohne Chat („forwardTargets“, „forward“ mit `targets`). */
    const val FORWARD_TARGETS_API = 15

    /** Ab dieser Stufe: Neuer Chat mit einem Ziel aus „forwardTargets“ – auch mit Kontakten im Netz ohne Chat. */
    const val START_TARGET_API = 17

    /** `{t: "startTarget", target}` → `{chat}`. */
    const val START_TARGET = "startTarget"

    /** Ab dieser Stufe: „forwardTargets“ mit `layout: "contacted"` – oben „Zuletzt kontaktiert“ wie in der App. */
    const val CONTACTED_TARGETS_API = 38

    /** Wert von `layout` an „forwardTargets“ (Stufe 38): Abschnitte wie ForwardScreen in der App. */
    const val LAYOUT_CONTACTED = "contacted"

    /** Will der Computer die Auswahl mit „Zuletzt kontaktiert“ (Stufe 38)? Ohne bzw. mit anderem `layout`: wie bisher. */
    fun contactedLayout(request: JsonObject): Boolean = request.str("layout") == LAYOUT_CONTACTED

    /** Abschnitt einer Auswahl als Schlüssel für den Computer (er übersetzt selbst). */
    fun sectionKey(section: TargetSection): String = when (section) {
        TargetSection.RECENT -> "recent"
        TargetSection.GROUPS -> "groups"
        TargetSection.BROADCASTS -> "broadcasts"
        TargetSection.CONTACTS -> "contacts"
        TargetSection.NETWORK -> "network"
        // Stufe 38 („Zuletzt kontaktiert“, „Weitere Chats“) – nur für Computer, die `layout: "contacted"` schicken.
        TargetSection.CONTACTED -> "contacted"
        TargetSection.CHATS -> "chats"
    }

    /** Abschnitte mit bestehenden Chats – deren Ziele brauchen keinen neuen Chat (`newChat` false). */
    private val CHAT_SECTIONS = setOf(TargetSection.RECENT, TargetSection.CONTACTED, TargetSection.CHATS)

    /**
     * Stufe 38: Gibt es in der ungefilterten Auswahl [all] Ziele nur für die Suche (Kontakte ohne Chat) – oder kommt die
     * Kontaktliste eines Netzes noch ([loading])? Dann zeigt der Computer ohne Suche den Hinweis wie die App.
     */
    fun searchHint(all: List<TargetGroup>, loading: String?): Boolean =
        loading != null || all.any { it.searchOnly && it.targets.isNotEmpty() }

    /**
     * Antwort auf „forwardTargets“ (Stufe 15): die Abschnitte wie in der App (ChatTargets.forForward), je Ziel `id`,
     * `title`, `subtitle`, `avatarId` ([avatarId] meldet das Bild für „avatar“ an), `group`, `broadcast`, `netLabel`
     * (Plakette „über …“), `favorite` und `newChat` (noch kein Chat – er entsteht beim Weiterleiten). [loading] = Name des
     * Netzes, dessen Kontaktliste gerade erst kommt. Stufe 38 (nur mit `layout: "contacted"`): Abschnitte nur für die
     * Suche tragen `searchOnly: true`, die Antwort [searchHint] ([DesktopProtocol.searchHint]); null = Feld fehlt (wie
     * bisher).
     */
    fun forwardTargets(groups: List<TargetGroup>, avatarId: (String) -> String?, loading: String?, searchHint: Boolean? = null): JsonObject {
        val sections = JsonArray(
            groups.map { g ->
                val section = obj(
                    "section" to sectionKey(g.section),
                    "network" to g.network,
                    "targets" to JsonArray(
                        g.targets.map { t ->
                            obj(
                                "id" to t.id,
                                "title" to t.title,
                                "subtitle" to t.subtitle.ifBlank { null },
                                "avatarId" to t.avatar?.let(avatarId),
                                "group" to t.group,
                                "broadcast" to t.broadcast,
                                "netLabel" to t.network,
                                "favorite" to t.favorite,
                                "newChat" to (g.section !in CHAT_SECTIONS),
                            )
                        },
                    ),
                )
                // Nur, wenn gesetzt – die Antwort für ältere Computer bleibt Feld für Feld wie in Stufe 15.
                if (g.searchOnly) JsonObject(section + ("searchOnly" to JsonPrimitive(true))) else section
            },
        )
        val json = obj("sections" to sections, "loading" to loading)
        return if (searchHint == null) json else JsonObject(json + ("searchHint" to JsonPrimitive(searchHint)))
    }

    /**
     * Was „forward“ mit `targets` (Stufe 15) wirklich bekommt: nur, was die Auswahl auch anbietet ([offered], wie in der
     * App) – ein Computer legt so keinen beliebigen Chat an –, ohne Doppelte, in der Reihenfolge der Anfrage.
     */
    fun forwardIds(requested: List<String>, offered: Collection<String>): List<String> {
        val allowed = offered.toHashSet()
        return requested.filter { it in allowed }.distinct()
    }

    /**
     * Antwort auf „forward“ mit `targets`: wie bisher `sent`, `skipped`, `reason`, dazu `chats` (so viele Chats bekamen
     * es) und `failed` (Ziele, für die kein Chat zustande kam: `title`, `reason` – etwa „WhatsApp-Bridge antwortet nicht“).
     */
    fun forwardResult(sent: Int, skipped: Int, reason: String?, chats: Int, failed: List<ResolvedTargets.Failure>): JsonObject = obj(
        "sent" to sent,
        "skipped" to skipped,
        "reason" to reason,
        "chats" to chats,
        "failed" to JsonArray(failed.map { obj("title" to it.title, "reason" to it.reason) }),
    )

    /**
     * Stufen der Medienqualität, wie der Computer sie nennt (Reihenfolge = Ordinal von MediaQuality): in „sendMedia“
     * (`quality`) und – ohne neue Stufe, nur ein zusätzliches Feld – im Profil als `mediaQuality`, der Vorauswahl aus den
     * Einstellungen der App. Damit öffnet der Sendedialog am Computer wie in der App jedes Mal mit dieser Stufe; ältere
     * Computer überlesen das Feld, ältere Handys schicken es nicht (dann „medium“, wie in der App vorgegeben).
     */
    val QUALITY_NAMES = listOf("low", "medium", "high", "original")

    /** Name der Stufe [ordinal] (Einstellung `mediaQuality`); unbekannt = „medium“, die Vorgabe der App. */
    fun qualityName(ordinal: Int): String = QUALITY_NAMES.getOrElse(ordinal) { QUALITY_NAMES[1] }

    /** Ordinal der Stufe [name] aus „sendMedia“; fehlt oder unbekannt = 1 („medium“). */
    fun qualityOrdinal(name: String?): Int = QUALITY_NAMES.indexOf(name).takeIf { it >= 0 } ?: 1

    /** Fehlerantwort; [code] lesen Computer ab Stufe 4, ältere zeigen nur [message]. */
    fun error(id: Int, message: String, code: String?): JsonObject =
        if (code == null) obj("id" to id, "ok" to false, "error" to message) else obj("id" to id, "ok" to false, "error" to message, "code" to code)
}

/** Fehler einer Anfrage mit festem Code für den Computer, z. B. UNKNOWN_REQUEST (siehe DesktopApi.fail). */
internal class DesktopError(val code: String, message: String) : IllegalStateException(message)

/** Der Computer hat die Verbindung abgewiesen ([DesktopProtocol.rejection]). */
internal class DesktopRejected(val reason: String) : java.io.IOException("Abgewiesen: $reason")

/**
 * Lebenszeichen einer Verbindung zum Computer – reine Logik, Zeiten in ms. Tot ist die Verbindung,
 * wenn vom Computer zu lange nichts kam ([deadAfterMs]). Ein Ping (der Computer antwortet mit Pong,
 * auch ältere) geht raus, wenn wir [pingAfterMs] lang nichts gesendet oder nichts bekommen haben.
 * Große eigene Sendungen verlängern die Frist: Die Antwort steht dort hinter unseren Daten (gerechnet
 * mit [minRate] Byte/s). [probe] verlangt eine schnelle Antwort, etwa wenn die App in den Vordergrund kommt.
 *
 * Nach [deadAfterMs] Stille wird nicht gleich getrennt, sondern erst nachgefragt ([Action.PROBE], Antwort binnen
 * [replyMs]): Im Standby stimmt die Stille oft nicht. Zeitgeber laufen im Tiefschlaf nicht, die Prüfung kommt dann spät –
 * und ein Browser-Tab im Hintergrund pingt nur noch einmal je Minute (gedrosselte Zeitgeber), antwortet aber sofort.
 */
internal class LinkLiveness(
    private val pingAfterMs: Long,
    private val deadAfterMs: Long,
    now: Long,
    private val minRate: Long = MIN_RATE,
    private val replyMs: Long = REPLY_MS,
) {
    enum class Action {
        NONE,
        PING,

        /** Zu lange still: Ping senden und [replyMs] wach auf die Antwort warten – erst danach [DEAD]. */
        PROBE,
        DEAD,
    }

    private var lastReceived = now
    private var lastSent = now
    private var lastPing = now
    private var sentSince = 0L
    private var probeUntil = 0L

    @Synchronized
    fun received(now: Long) {
        lastReceived = now
        sentSince = 0
        probeUntil = 0
    }

    @Synchronized
    fun sent(now: Long, bytes: Int) {
        lastSent = now
        sentSince += bytes
    }

    /** Wann zuletzt etwas vom Computer kam (dieselbe Uhr wie die übrigen Zeiten). */
    @Synchronized
    fun lastReceived(): Long = lastReceived

    /** Ein Ping ist raus. */
    @Synchronized
    fun pinged(now: Long) {
        lastPing = now
    }

    /** Antwort binnen [timeoutMs] verlangen, sonst gilt die Verbindung als tot. */
    @Synchronized
    fun probe(now: Long, timeoutMs: Long) {
        val until = now + timeoutMs
        if (probeUntil == 0L || until < probeUntil) probeUntil = until
    }

    @Synchronized
    fun check(now: Long): Action {
        val backlog = backlogMs()
        return when {
            probeUntil != 0L && now >= probeUntil + backlog -> Action.DEAD
            now - lastReceived >= deadAfterMs + backlog -> {
                // Eine laufende Nachfrage entscheidet (oben); sonst jetzt nachfragen.
                if (probeUntil != 0L) return Action.NONE
                // Der Rückstau steckt schon in der Frist, die eben ablief – nicht noch einmal aufschlagen.
                probeUntil = now + replyMs - backlog
                Action.PROBE
            }
            now - lastSent >= pingAfterMs -> Action.PING
            now - lastReceived >= pingAfterMs && now - lastPing >= pingAfterMs -> Action.PING
            else -> Action.NONE
        }
    }

    /** Wie lange bis zur nächsten fälligen Prüfung (ms, mindestens 0). */
    @Synchronized
    fun nextCheckIn(now: Long): Long {
        val backlog = backlogMs()
        var next = minOf(lastSent + pingAfterMs, maxOf(lastReceived, lastPing) + pingAfterMs)
        // Läuft eine Nachfrage, entscheidet ihre Frist – die Stille selbst ist dann schon gemeldet.
        next = minOf(next, if (probeUntil != 0L) probeUntil + backlog else lastReceived + deadAfterMs + backlog)
        return (next - now).coerceAtLeast(0)
    }

    private fun backlogMs(): Long = sentSince * 1000 / minRate

    companion object {
        const val MIN_RATE = 32L * 1024

        /** Antwortfrist auf die Nachfrage nach langer Stille – großzügig für Mobilfunk und den Weg über den Mesh-Node. */
        const val REPLY_MS = 5_000L
    }
}

/**
 * Wartezeit bis zum nächsten Verbindungsversuch: verdoppelt sich bis [maxMs] bzw. bis zur Grenze, die
 * [next] mitgibt (je länger der Computer weg ist, desto höher, [LinkRetry.maxBackoff]); [reset] nach
 * Erfolg oder Anstoß.
 */
internal class ReconnectBackoff(private val minMs: Long, private val maxMs: Long) {
    private var next = minMs

    fun next(limit: Long = maxMs): Long {
        val wait = next.coerceAtMost(limit)
        next = (wait * 2).coerceAtMost(maxOf(limit, minMs))
        return wait
    }

    fun reset() {
        next = minMs
    }
}

/**
 * Ältere Computer schicken keine Absage: Wird die Verbindung mehrmals hintereinander gleich wieder
 * geschlossen, ohne dass der Computer etwas geschickt hat, gilt das als Absage ([DesktopProtocol.REFUSED]).
 */
internal class QuickCloses(private val limit: Int = 3) {
    private var count = 0

    /** Sitzung zu Ende; [accepted] = der Computer hat etwas geschickt bzw. sie hielt eine Weile. true = abgewiesen. */
    fun record(accepted: Boolean): Boolean {
        count = if (accepted) 0 else count + 1
        return count >= limit
    }

    fun reset() {
        count = 0
    }
}

/** Wann es wieder versucht wird: nach einer Absage nur selten, sonst mit wachsenden Pausen. */
internal object LinkRetry {
    /** Nach einer ausdrücklichen Absage nur noch selten – sofort wieder erst nach neuer Kopplung (QR-Code). */
    const val REJECTED_RETRY_MS = 30 * 60_000L

    /** Ohne Absage, nur sofort getrennt: etwas öfter – vielleicht war der Computer nur gestört. */
    const val REFUSED_RETRY_MS = 10 * 60_000L

    /** Noch so lange warten (ms) – oder null: jetzt versuchen. Zeiten in ms seit 1970. */
    fun waitAfterRejection(reason: String?, rejectedAt: Long, now: Long): Long? {
        if (reason == null) return null
        val pause = if (reason == DesktopProtocol.REFUSED) REFUSED_RETRY_MS else REJECTED_RETRY_MS
        return (rejectedAt + pause - now).takeIf { it > 0 && now >= rejectedAt }
    }

    /** Längste Pause, solange der Computer höchstens [LinkKeepAwake.AWAY_MS] weg ist. */
    const val SHORT_MAX_BACKOFF_MS = 60_000L

    /** … bis zu einer Stunde weg. */
    const val MEDIUM_MAX_BACKOFF_MS = 5 * 60_000L

    /** … länger weg. */
    const val LONG_MAX_BACKOFF_MS = 15 * 60_000L

    /**
     * Längste Pause zwischen zwei Versuchen, solange der Computer nicht erreichbar ist: je länger er weg ist
     * ([awayMs] seit dem letzten Lebenszeichen), desto seltener – akkuschonend, vor allem ohne Push, wo der
     * Dienst dafür weiterläuft. Netzwechsel, App öffnen, Weckruf und ein Fund per mDNS versuchen trotzdem sofort.
     */
    fun maxBackoff(awayMs: Long): Long = when {
        awayMs < LinkKeepAwake.AWAY_MS -> SHORT_MAX_BACKOFF_MS
        awayMs < 60 * 60_000L -> MEDIUM_MAX_BACKOFF_MS
        else -> LONG_MAX_BACKOFF_MS
    }
}
