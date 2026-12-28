'use strict';

/*
 * Wie alt ist MeshUp auf dem Handy? Das Handy meldet im Hello seine Funktionsstufe („api“) und seine
 * Version („appVersion“). Ältere Apps ohne „api“ erkennt man an „calls“ (Stufe 3) – oder gar nicht
 * (Stufe 1 oder 2; main/link.js fragt dann einmal mit einer Anfrage der Stufe 2 nach). Hier steht,
 * welche Anfrage und welche Funktion der Oberfläche welche Stufe braucht:
 *
 *   1  Chats lesen und schreiben (erste Desktop-Version der App)
 *   2  Fotos, Videos, Dateien, Sprachnachrichten, Umfragen, Nachrichten bearbeiten, löschen und
 *      weiterleiten, Chats verwalten, Gruppen, Kontakte, Suche, Status
 *   3  Anrufe über den Computer (Hello „calls“: 1)
 *   4  Fehler mit Code, Absage verstehen, Weckruf-Adresse im Hello, Lebenszeichen
 *   5  Broadcast-Listen (Anfrage „broadcast“)
 *   6  Umfragen mit Laufzeit und beenden (poll mit „endsAt“, Anfrage „pollClose“)
 *   7  Bitte um den Live-Standort (Anfragen „locationRequest“, „locationShare“, „locationDecline“; Blasen der Art 8)
 *   8  Neue Push-Adresse während der Verbindung ({t: 'push', push} vom Handy, Bestätigung {t: 'pushOk', push};
 *      shared/link.js) – vorher kam sie nur im Hello
 *   9  Über den Mesh-Node: QR-Code mit r=1 (MeshUp im Browser nur so), das Handy verbindet sich durch einen Tunnel
 *      (shared/relay.js); {t: 'unlinked'} vom Computer – das Handy vergisst ihn dann auch; {t: 'pushOk', push: null},
 *      wenn der Computer eine Adresse nicht wecken kann
 *  10  Netz-Chats über eine Bridge: an Chats network, netLabel, netKind (Plakette „über …“, keine Anrufe), chatInfo mit
 *      security (Kennzeichnung) und members nur mit Namen
 *  11  Medien in Netz-Chats: Fotos, Videos, Dateien und Sprachnachrichten senden und anzeigen (dieselben Anfragen wie
 *      sonst, das Handy lädt sie über die Bridge); chatInfo der Netz-Chats mit avatarId, about, aboutAt, business,
 *      lastSeen und phones
 *  12  Status über eine Bridge: in „stories“ auch Kontakte in anderen Netzen (network, netLabel, canLike: false), eigene mit
 *      alsoNet, dazu netStatus {label, default}; „storyPost“ mit alsoNet („Auch als WhatsApp-Status“), „storyMute“ auch für
 *      Kontakte in anderen Netzen, „storyViews“ mit netLabel
 *      Standort, Umfragen und Karten in Netz-Chats: Umfragen erstellen (ohne Laufzeit) und abstimmen, location mit
 *      inNetwork (Beginn eines Live-Standorts, den nur die App des Netzes weiterführt), Name und Anschrift im Text
 *      Ohne neue Stufe: eigene Status, die im Netz selbst gepostet wurden (status.own), mit network/netLabel („In …
 *      gepostet“); „storyDelete“ antwortet dann mit netDeleted; bei zwei eigenen Logins des Netzes netAccount („· …2414“)
 *  13  Online-Status in Netz-Chats: status an Netz-Einzelchats und in chatInfo („online“, „zuletzt online …“), Anfrage
 *      „netWatch“ {chat, watching} – der Computer meldet, dass er (Fenster fokussiert) in einen Netz-Chat schaut
 *  14  Menü zum Chat in der Chatliste (chatmenu.js): „chatUnread“ {chat, unread} – als ungelesen bzw. gelesen markieren
 *      (Netz-Chats auch im Netz), „netArchive“ {chat, archived} – Netz-Chat im Netz archivieren bzw. zurückholen; an
 *      Netz-Chats netArchived. Ältere Handys: „Als ungelesen markieren“ und „Archivieren“ ausgegraut, „Als gelesen
 *      markieren“ geht dann über „read“
 *  15  Weiterleiten auch an Kontakte ohne Chat, wie in der App: „forwardTargets“ {query} liefert die Auswahl vom Handy
 *      ({sections: [{section: recent|contacts|network, network, targets: [{id, title, subtitle, avatarId, group,
 *      broadcast, netLabel, favorite, newChat}]}], loading} – gesucht wird auf dem Handy, nach Namen und Nummern; loading =
 *      Netz, dessen Kontaktliste noch kommt), „forward“ mit targets statt chats legt fehlende Chats an (MeshUp-Kontakte,
 *      über die Bridge Kontakte im Netz, höchstens 15 s) und antwortet zusätzlich mit chats und failed [{title, reason}].
 *      Ältere Handys: wie bisher nur Chats (aus der Chatliste des Computers)
 *      Ohne neue Stufe: members in chatInfo der Netz-Chats mit key und avatarId (Bilder der Teilnehmer einer WhatsApp-Gruppe),
 *      eingegangene Nachrichten in Gruppen und Netz-Gruppen mit senderAvatarId (Bild am Absender). Ältere Handys schicken
 *      beides nicht – dann wie bisher Initialen bzw. das Bild aus dem Einzelchat mit dem Absender
 *  16  Medien eines Chats, Anrufliste und eigenes Profil wie in der App: „gallery“ {chat, tab: media|docs|links,
 *      beforeTime, beforeId, limit} → {chat, items, more, counts} („Medien, Links und Doks“, seitenweise neueste zuerst,
 *      Einträge wie Nachrichten im Chat, counts {media, docs, links, total} nur auf der ersten Seite); „calls“ {limit} →
 *      {calls: [{id, chat, peerKey, title, avatarId, group, network, netLabel, outgoing, status, missed, video, time, sec}]}
 *      und Ereignis „calls“ bei jeder Änderung (status: answered, missed, unanswered, declined, failed); „profileSet“
 *      {name, about, avatarUpload, avatarSize, avatarRemove} – Name, Info und Profilbild (Bild vorher per „upload“),
 *      danach Ereignis „profile“. Ältere Handys: keine Medienübersicht, keine Anrufliste, Profil nur am Handy
 *  17  Neuer Chat auch mit Kontakten im Netz: „startTarget“ {target} mit der ID eines Ziels aus „forwardTargets“ → {chat}
 *      (ein Kontakt im Netz bekommt seinen Chat über die Bridge). Ältere Handys: nur MeshUp-Kontakte
 *  18  Status am Computer erstellen wie in der App: „storyPost“ {upload, size, caption, alsoNet, mime} mit mime video/…
 *      postet einen Videostatus (das Handy wandelt um und kürzt auf die ersten 30 s – Profil storyVideoMaxMs; das dauert,
 *      lange genug warten; Fehler VIDEO, SEND_FAILED); „storyPrivacy“ → {mode: contacts|except|only, except, only}
 *      (Schlüssel wie in „contacts“) und „storyPrivacySet“ {mode, except, only} – „Status-Datenschutz“, gespeichert wie
 *      in der App. Ältere Handys: nur Text- und Fotostatus (ein Video läse das Handy als Foto: IMAGE), Datenschutz nur
 *      am Handy
 *  19  Videos zuschneiden wie in der App – ohne neue Anfrage, nur Felder: „storyPost“ mit einem Video und die Videos
 *      (as: video) in den items von „sendMedia“ nehmen trimStartMs und trimEndMs (ms im Quellvideo, je optional); das Handy
 *      prüft gegen seine Länge (0 ≤ Anfang < Ende ≤ Länge, beim Status höchstens 90 s – sonst BAD_REQUEST, Länge nicht
 *      lesbar: VIDEO) und schickt nur den Ausschnitt. Status-Videos bis 90 s (Profil storyVideoMaxMs = 90000). Ältere
 *      Handys überlesen die Felder und schicken das ganze Video (Status: dessen Anfang) – Zuschneiden erst ab dieser Stufe
 *      Ohne neue Stufe: an Netz-Chats netCaps {reply, react, edit, delete, poll, location, cards, images, videos, audio,
 *      voice, files, typing} – was das Netz laut Bridge kann (netcaps.js; etwa Snapchat: nur Text, Antworten, Reaktionen);
 *      canEdit und canRevoke an Nachrichten in Netz-Chats nach dessen Fristen. Ältere Handys schicken netCaps nicht – dann
 *      gilt wie bisher alles
 *  20  Aus dem Status in den Chat wie im Betrachter der App (Avatar und Name bzw. „Chat öffnen“ im Menü ⋮): „storyChat“
 *      {story} → {chat} – der Chat mit dem Verfasser eines fremden Status; bei MeshUp-Kontakten der Einzelchat (bei Bedarf
 *      angelegt), bei Status aus einem anderen Netz der Einzelchat dort (über die Bridge, höchstens 15 s). Fehler
 *      STORY_NOT_FOUND, NOT_ALLOWED (eigener), START_FAILED. Ältere Handys: bei MeshUp-Kontakten über „startChat“ {key},
 *      bei Status aus einem anderen Netz nicht angeboten (storymedia.js, chatWay)
 *  21  Erwähnungen in Gruppen wie in der App (mentions.js): Nachrichten mit mentions [{id, start, length, me, name, open}],
 *      Chats mit mention (ungelesene Erwähnung, „@“ vor der Zahl); „send“, „edit“ und „schedule“ nehmen mentions
 *      [{id, start, length}], „chatInfo“ nennt je Mitglied mentionName und detail (für die Vorschläge nach „@“),
 *      „mentionChat“ {chat, member} → {chat} öffnet den Chat mit einem erwähnten Mitglied. Ältere Handys: keine Vorschläge,
 *      Erwähnungen nur als Text
 *  22  Mitglieder einer Netz-Gruppe verwalten wie in der Netz-Info der App (Bridge-Link 1.14): „chatInfo“ nennt
 *      memberActions (kick, ban, unban, invite, revoke), reason, banned [{key, name, detail}] und invited [{key, name}];
 *      „netMember“ {chat, member | identifier, action, reason?} → {} bzw. {pending} entfernt, bannt, entbannt bzw. lädt
 *      ein, „netMemberCandidates“ {chat} → {contacts, phone, byId, idHint}. Ohne Stufe dazu memberCount an „chatInfo“ (Zahl aller Mitglieder). Ältere
 *      Handys: keine Verwaltung, die Mitgliederliste wie bisher
 *  23  Status in Chats teilen und weiterleiten wie im Menü ⋮ des Betrachters der App: „storyShare“ {story, targets} (nur
 *      die ID geht mit; Ziele aus „forwardTargets“ mit for: storyShare – ohne Netz-Chats und Pseudonyme) und „storyForward“
 *      {story, targets} (als Foto bzw. Video, fremde nur ohne noSave) → wie „forward“ mit targets, beim Weiterleiten ggf.
 *      {pending: true}. Fehler STORY_NOT_FOUND, NOT_ALLOWED. Ältere Handys: beides nur am Handy
 *  24  Karte wie in der App: Ein Klick auf einen Standort öffnet sie (map.js) statt OpenStreetMap im Browser. Kacheln
 *      kommen vom Handy („mapTile“ {z, x, y} → {mime, data}; MAPS_OFF, wenn „Kartenausschnitte laden“ aus ist), laufende
 *      Live-Standorte mit dem Ereignis „liveMap“ {live} (und „liveMap“ → {live} für den Stand), eigene beendet „liveStop“
 *      {message?}. Ältere Handys: Standorte wie
 *      bisher bei OpenStreetMap, keine „Live-Standorte“
 *  25  WhatsApp-Anrufe über die eigene Bridge: Netz-Einzelchats in „chats“ und „chatInfo“ sowie Netz-Einträge der
 *      Anrufliste tragen canCall, „callStart“ mit so einem Chat ruft über die Bridge an (nur Sprache), das Ereignis
 *      „call“ nennt network und netLabel – der Computer zeigt „über WhatsApp“ und „Ton über deine Bridge“ statt
 *      „Ende-zu-Ende-verschlüsselt“. Ältere Handys: keine Knöpfe; Netz-Anrufe zeigt das Handy einem älteren Computer nicht
 *  26  Info zu einem Gruppenmitglied wie „Info anzeigen“ in der App: „memberInfo“ {chat, member} → wie „chatInfo“ eines
 *      Einzelchats (MeshUp-Kontakt bzw. Kontakt im Netz) samt chat = dem Einzelchat, wenn es ihn schon gibt – ohne einen
 *      anzulegen (Fehler NOT_ALLOWED: kein Mitglied, ich, anonym). Ohne neue Stufe dazu chat an „chatInfo“ eines
 *      Einzelchats. Ältere Handys: Ein Klick auf ein Mitglied öffnet wie bisher den Chat mit ihm samt Info („mentionChat“)
 *  27  In einem Netz anmelden am Computer (Einstellungen → Verbundene Netze): „netLogins“ → {networks, active} und das
 *      Ereignis „netLogins“, „netLoginStart“ {bridge, network, flow}, „netLoginSubmit“ {bridge, process, input},
 *      „netLoginClose“ {bridge}. Der QR-Code kommt als SVG vom Handy; Web-Anmeldungen (Cookies) gehen nur am Handy.
 *      Ältere Handys: keine Seite
 *  28  Teil-Updates statt ganzer Listen (DesktopDiff.kt, renderer/partial.js): Das Ereignis „chats“ kann partial: true
 *      tragen – chats = nur geänderte bzw. neue Chats, order = alle IDs in der Reihenfolge der Liste –, „messages“ ebenso
 *      – messages = geänderte bzw. neue Nachrichten, removed = gelöschte IDs. Das erste „chats“ einer Verbindung und die
 *      Antwort auf „open“ sind ganz. Unverändertes schickt das Handy gar nicht mehr. Ältere Computer bekommen ganze Listen.
 *      Ohne neue Stufe dazu: „open“ mit read: false (nicht als gelesen markieren – der Computer öffnet den Chat, ohne dass
 *      jemand hinsieht) und „media“ mit preview (Fotos verkleinert, längste Seite in Pixeln). Ältere Handys überlesen
 *      beides: Sie markieren beim Öffnen und schicken das Foto
 *  29  Erwähnungen in Bildunterschriften wie in der App – ohne neue Anfrage, nur ein Feld: Die Teile in items von
 *      „sendMedia“ nehmen mentions [{id, start, length}] in ihrer caption (wie „send“, Stufe 21); der Sendedialog
 *      (sendview.js) zeigt dafür nach „@“ die Vorschläge wie das Eingabefeld. Ältere Handys überlesen das Feld und senden
 *      nur den Text – dort keine Vorschläge in der Bildunterschrift
 *  30  Fotos, Videos und Dateien planen wie im Sendedialog der App (Rechtsklick auf Senden in sendview.js): „scheduleMedia“
 *      {chat, items, quality, replyTo, at} – Teile wie bei „sendMedia“ (vorher per „upload“) → {scheduled}; das Handy sendet
 *      sie zum Zeitpunkt wie ein „sendMedia“. Geplante Nachrichten tragen bei Medien media {viewOnce, parts: [{kind, name,
 *      mime, size, caption}], thumbId} (Vorschaubild per „avatar“) und als text die erste Bildunterschrift; „scheduledEdit“
 *      nimmt dafür captions (je Teil). Ältere Handys: „Senden planen“ nur für Text aus dem Eingabefeld.
 *  31  Kontaktanfrage aus einer Gruppe heraus wie in der App: „chatInfo“ einer MeshUp-Gruppe nennt je Mitglied request (kein
 *      gespeicherter Kontakt, dem man eine Anfrage schicken kann – nicht ich, nicht anonym, nicht blockiert, ich dort nicht als
 *      Pseudonym), „memberInfo“ ebenso; „contactRequest“ {chat, member} → {sent} speichert das Mitglied als Kontakt und stellt
 *      sich vor, mit der Gruppe als Herkunft (sent: false = war schon gespeichert). Ein Klick auf eine Erwähnung bzw. auf Name
 *      oder Bild am Absender zeigt dann eine Karte mit „Kontaktanfrage senden“, „Nachricht schreiben“ und „Kontaktinfo“
 *      (mentionsuggest.js). Ältere Handys: wie bisher gleich die Info zum Mitglied
 *  32  Im laufenden Sprachanruf zu Video wechseln wie in der App: Das Ereignis „call“ trägt canVideo, videoHint,
 *      videoRequest (sent = ich frage, received = das Gegenüber fragt) und videoNotice; „callVideoRequest“ {cancel?} fragt
 *      (im Gruppenanruf: Kamera an – das macht ohne Rückfrage einen Gruppen-Videoanruf) bzw. zieht zurück,
 *      „callVideoAnswer“ {accept} beantwortet die Anfrage des Gegenübers – nur, wo Ton und Bild gerade laufen
 *      (callupgrade.js). Ältere Handys: kein Knopf; ältere Computer zeigen nach dem Wechsel das Bild wie bei jedem
 *      Videoanruf, gefragt wird dann am Handy.
 *  33  Aus „Gesehen von“ am eigenen Status in den Chat mit dem Betrachter wie in der App – keine neue Anfrage, nur ein Feld:
 *      „storyChat“ nimmt viewer (Schlüssel bzw. x:-ID aus „storyViews“) und liefert {chat} mit ihm, bei Betrachtern aus
 *      einem anderen Netz den Einzelchat dort (bei Bedarf angelegt). Ältere Handys: bei MeshUp-Kontakten „startChat“,
 *      Betrachter aus einem anderen Netz nicht anklickbar
 *  34  Gesperrte Chats (DesktopChatLocks.kt): Am Computer gibt es sie nicht – das Handy lässt sie aus Chatliste, Suche,
 *      markierten Nachrichten, Live-Standorten, Weiterleiten und Anrufliste heraus (für jeden Computer). Ab dieser Stufe trägt
 *      „chats“ (Antwort und Ereignis) lockedHint: true, wenn es gesperrte, nicht ausgeblendete gibt – die Chatliste zeigt
 *      dann „Gesperrte Chats sind nur auf dem Handy sichtbar“; ein offener Chat, der aus der Liste verschwindet (gesperrt
 *      bzw. gelöscht), schließt. Ältere Handys: kein Hinweis, der Chat bleibt offen
 *  35  Sticker (Vertrag in stickerpanel.js). Ältere Handys: Foto bzw. Datei wie bisher
 *  36  Threads wie Matrix m.thread (threadview.js, Logik in threads.js): Nachrichten tragen thread (ID der Wurzel) bzw.
 *      replyFallback: true (replyTo ist nur der Rückfall für Geräte ohne Threads – kein Zitat), Wurzeln mit Antworten
 *      threadInfo {count, lastAt, lastSender, lastSenderKey, lastText, lastKind, unread, mine}. „open“, „more“, „around“
 *      und das Ereignis „messages“ liefern nur die Haupt-Timeline. „thread“ {chat, root, limit?, read?} → {chat, root,
 *      rootMessage, messages} öffnet einen Thread (einer je Sitzung, danach Ereignis „threadMessages“ {chat, root,
 *      rootMessage, messages, removed?, partial?}), „threadClose“ → {}, „threadMore“ {chat, root, before, limit?} →
 *      {chat, root, messages}, „threads“ {chat} → {chat, threads: [{root, rootMessage, count, lastAt, lastSender,
 *      lastSenderKey, lastText, lastKind, unread, mine}]}, „read“ {chat, root?} (mit root nur dieser Thread). Senden im
 *      Thread: thread an „send“, „schedule“, „sendMedia“, „scheduleMedia“, „sendVoice“, „poll“, „stickerSend“ und
 *      „stickerCreate“; netCaps.thread an Netz-Chats. Ältere Handys: keine Thread-Aktionen, alles in einer Timeline
 *  37  Anrufliste löschen wie in der App: „callsDelete“ {ids} bzw. {all: true} → {deleted} (nur die Liste, die Hinweise in den
 *      Chats bleiben; auch auf den anderen eigenen Geräten), danach Ereignis „calls“. Ältere Handys: kein Löschen
 *  38  Weiterleiten wie in der App mit „Zuletzt kontaktiert“ (forwardpick.js) – keine neue Anfrage, nur ein Feld:
 *      „forwardTargets“ mit layout: 'contacted' liefert oben section contacted (bis 8 Chats, in die man zuletzt selbst
 *      geschrieben bzw. angerufen hat), darunter chats (die übrigen nach letzter Aktivität); Kontakte ohne Chat (contacts,
 *      network) nur beim Suchen, mit searchOnly: true – ohne Suche fehlen sie, dafür searchHint (Hinweis „findest du über
 *      die Suche“). „forward“ mit targets wie bisher. Ohne layout (ältere Computer, „Neuer Chat“) und mit for: storyShare
 *      bleibt die Antwort wie in Stufe 15 bzw. 23. Ältere Handys überlesen das Feld – dann wie bisher die Abschnitte von
 *      Stufe 15
 *  39  Geteilte Sticker-Pakete (sticker.js stickerPackEl): Paketnachrichten tragen stickerPack {name, count, publisher,
 *      previews, added, ready}, „media“ mit pack: i liefert das i-te Vorschaubild, „stickerPackAdd“ {message} → {pack, name}
 *      fügt das Paket bei den eigenen Stickern hinzu (FILE_INCOMPLETE, solange es noch aufs Handy lädt). Ältere Handys: nur der
 *      Text „Sticker-Paket „Name““
 *  40  Status-Editor wie in der App (storyeditor.js, Maße in storylayers.js) – keine neue Anfrage, nur Felder: „storyPost“ mit
 *      einem Foto bzw. Video nimmt overlays [{kind: text|emoji|sticker, text, sticker, color, x, y, scale, rotation, size,
 *      highlight: {kind, color, alpha, weight}}] und strokes [{color, width, points: [[x, y], …]}] (relativ zum fertigen
 *      Bild); das Handy brennt sie wie sein Editor ein (Foto) bzw. legt sie beim Umwandeln übers Video. Sticker sind IDs aus
 *      „stickers“. Ältere Handys überlesen die Felder – Text, Emojis, Sticker und Zeichnen gibt es erst ab dieser Stufe
 *  41  Eigene Emoji der Netze (Steam-Emoticons, Discord-/Matrix-Emoji; customemoji.js): Nachrichten tragen emojis [{start,
 *      length, name, id, animated, w, h}] (Bereiche im Rohtext wie mentions, dort steht der Kurzname „:name:“), Reaktionen
 *      und „reactors“ image (= id, emoji ist dann der Kurzname); „customEmoji“ {emoji: id} → {mime, data} liefert das Bild.
 *      Ältere Handys schicken nichts davon – dann bleibt der Kurzname als Text
 *  42  Kontakte im Netz blockieren und Nutzer im Netz suchen (netblock.js, Bridge-Link 1.21): Netz-Einzelchats tragen in „chats“
 *      und „chatInfo“ netBlocked, netCaps dazu block, blockSpam und noUnblock; „netBlock“ {chat, block, reportSpam?} →
 *      {blocked} bzw. {pending} (die Bridge braucht länger, der Stand kommt mit „chats“; Fehler NOT_ALLOWED, NET_SETTING mit
 *      der Meldung der Bridge); „netSearch“ {query, network?} → {query, networks: [{network, label, targets, loading?,
 *      error?}]} – je Netz mit Suche die Treffer als Ziele wie bei „forwardTargets“ (dazu bot), startbar mit „startTarget“;
 *      unter 2 Zeichen ohne Treffer (nur, wo sich suchen lässt), loading = gleich noch einmal fragen. Ältere Handys: kein
 *      Blockieren im Netz, in „Neuer Chat“ nur die Kontaktliste
 *  43  Umfrageergebnisse über die Bridge (Bridge-Link 1.21 pollresults.v1 – Telegram; netpolls.js): Umfragen tragen netResults
 *      und results {closed, totalVoters, answers: [{index, voters, chosen}]} (Zahlen, mine und voters schon daraus, recent
 *      leer – anonym), „votes“ je Antwort count; „pollResults“ {message, force?} → {results} fragt beim Anzeigen nach (höchstens
 *      alle 30 s je Umfrage). Einmal-Ansicht aus Signal und Telegram ohne Neues (viewOnce wie bisher, nur am Handy). Ältere
 *      Handys schicken kein netResults – dann die Stimmen wie bisher
 *  44  Chats archivieren wie in der App (conversations.archived; chatlist.js): Chats in „chats“ tragen archived, „chatSet“ nimmt
 *      archived (true/false) wie pinned, muted und favorite – keine neue Anfrage. Archivierte stehen nicht in der Liste, sondern
 *      unter „Archiviert“ oben, bleiben archiviert, wenn Neues kommt, und zählen nicht zu den Ungelesenen am Chats-Symbol.
 *      Ältere Handys schicken kein archived und überlesen es an „chatSet“ – „Archivieren“ im Menü erst ab dieser Stufe
 *  45  Eigene Listen der Chatliste wie „Neue Liste“ bei WhatsApp (chatlists.js, chatlist.js): Chats in „chats“ tragen lists
 *      (IDs der Listen), „chatLists“ → {lists: [{id, name, emoji, color, chats}]} und Ereignis „chatLists“, „chatListSet“
 *      {list?, name, emoji, color, chats?} → {list}, „chatListDelete“ {list}, „chatListAdd“ {list, chat, on} (list = ID der
 *      Liste – id ist die der Anfrage). Ältere Handys: keine
 *      Listen-Chips, „+“ gesperrt mit Hinweis, kein „Zu Liste hinzufügen“ im Menü zum Chat
 *  46  Communitys wie der Reiter „Communitys“ der App (communities.js, community.v1 der Bridge): „chats“ trägt für Computer
 *      ab dieser Stufe auch die Communitys selbst (netKind space – nicht in der Chatliste), Netz-Chats parent, announce,
 *      locked, defaultSub, selfAdmin, topic und netCaps.community; „chatInfo“ einer Netz-Gruppe topic, community {id,
 *      title} und groupSettings {announce, locked, canChange}, memberActions dazu promote/demote („netMember“). Anfrage
 *      „community“ {action: networks|create|groups|join|link|unlink|linkable|contacts|createGroup|settings|info, …}
 *      (DesktopCommunities.kt). Ältere Handys: Leiste „Communitys“ gesperrt, kein Hinweis „Nur Admins …“
 *  47  MeshUp-Communitys ohne Bridge (communities.js, docs/communities-meshup.md): „chats“ trägt auch MeshUp-Communitys
 *      (community: true, selfAdmin, topic) und an MeshUp-Gruppen parent, announce, defaultSub, selfAdmin, topic; „chatInfo“
 *      einer MeshUp-Gruppe topic, community und groupSettings (canLock: false); netCaps.communityCmds an Netz-Chats (was das
 *      Netz an Community-Befehlen kann). „community“ mit einer MeshUp-Community bzw. create mit mesh: true, neu invite,
 *      inviteReset (→ {link, text}) und leave {chat, groups}; networks nennt MeshUp zuerst (mesh: true). Ältere Handys:
 *      nur Netz-Communitys, MeshUp unter „Neue Community“ fehlt
 *  48  „Einmal ansehen“ senden wie in der App (sendview.js): „sendMedia“ und „scheduleMedia“ mit viewOnce: true für genau ein
 *      Foto bzw. Video (ohne Bildunterschrift, Fotos nie im Original; sonst Fehler VIEW_ONCE) – in MeshUp-Chats und in
 *      Netz-Chats, deren netCaps viewOnce: true nennen (Bridge-Link 1.24, viewoncesend.v1; viewOnceKinds = welche Arten).
 *      Ältere Handys überlesen viewOnce – der Schalter fehlt dann
 *  49  Schreibrechte in Netz-Chats wie in der App (communities.js writeNotice, Bridge-Link 1.25 readonly.v1): Netz-Chats in
 *      „chats“ tragen readOnly (true = Hinweis statt Eingabe) und dann writeNotice (admins, moderators, level, denied), bei
 *      level sendLevel und ownLevel – das Handy entscheidet (DesktopWriteAccess.kt). Keine neue Anfrage. Ältere Handys:
 *      kein readOnly, dann wie bisher „Nur Admins …“ bei announce ohne selfAdmin
 *  50  Mitglieder einer Community sehen und einladen (communities.js, Bridge-Link 1.26 communitymembers.v1; MeshUp: die
 *      Mitglieder der Ankündigungsgruppe): „community“ mit members (→ {members: [{key, name, role, mine, invited, anonymous,
 *      avatarId}], count, partial, canInvite, canInviteLink}), addMembers {chat, members} (→ {added, failed}), inviteLink
 *      {chat, reset?} (→ {link, resettable, joinRule, text}) und memberChat {chat, member} (→ {chat}). Ältere Handys: keine
 *      Mitglieder auf der Seite einer Community
 *  52  WhatsApp-Erweiterungen aus Bridge-Link 1.28 (netinvite.js): Nachrichten mit netInvite {name, parent, caption, expiresAt,
 *      expired, joinable, image} als Karte mit „Beitreten“ („joinInvite“ {message} bzw. {chat, link} → {chat} bzw. {pending};
 *      Bild über „media“ {message, thumb}), „Gruppe beitreten“ unter Einladungslinks (netCaps.inviteLinks), viewOnceElsewhere
 *      (Einmal-Ansicht nur am Handy) und threadReplies an Netz-Chats (im Thread die Eingabe trotz readOnly). Ältere Handys:
 *      nichts davon – der Text bleibt
 *  53  Lücken bei Listen und Communitys: „chatListOrder“ {lists} (Reihenfolge der eigenen Listen, Menü am Chip „Nach
 *      links/rechts“), „community“ dissolve/dismiss {chat} (MeshUp-Community löschen bzw. aufgelöste aus der Liste nehmen;
 *      Communitys in „chats“ mit dissolved), removeInfo {chat, member} und removeMember {chat, member, groups?, ban?} (aus der
 *      Community entfernen; members mit canRemove), avatarId an groups (Bilder nicht beigetretener Gruppen). Ältere Handys:
 *      nichts davon
 *  54  Alle Filter-Chips sortierbar wie bei WhatsApp (chatlists.js, chatlist.js; devices.ChatFilterOrder): „chatLists“ und das
 *      Ereignis tragen filters {order, hidden} – Ungelesen, Favoriten, Gruppen (@unread, @favorites, @groups) und die Listen
 *      in einer Reihenfolge nach „Alle“, ausgeblendete eingebaute; „chatFilterOrder“ {order} ordnet alle gemeinsam
 *      („Nach links/rechts“ an jedem Chip außer „Alle“), „chatFilterHide“ {filter, hidden} blendet einen eingebauten aus bzw.
 *      ein (Menü am Chip, „Alle“ zeigt die ausgeblendeten). Ältere Handys: die eingebauten vorn, nur Listen ordnen (Stufe 53)
 *  55  Netz-Chips in der Reihenfolge der Filter-Chips (chatlists.js, chatlist.js; devices.ChatFilterOrder): filters.order nennt
 *      sie mit festem Schlüssel @net:<Netz> an ihrem Platz, filters.hidden auch ausgeblendete Netze; „chatFilterOrder“ ordnet
 *      sie mit („Nach links/rechts“ am Netz-Chip), „chatFilterHide“ blendet einen Netz-Chip aus bzw. ein (nur den Chip, die
 *      Chats bleiben unter „Alle“; ein gewählter ausgeblendeter gilt als „Alle“). Keine neue Anfrage. Ältere Handys: die Netze
 *      fest hinter den Listen, ohne Menü
 *  56  Gruppenanrufe ein/aus in MeshUp-Gruppen (Format 3 des Gruppenstands): MeshUp-Gruppen in „chats“ tragen callsOff – dann
 *      kein Gruppenanruf-Knopf im Chatkopf und kein „Erneut anrufen“ in der Anrufliste (call.js, nav.js); „chatInfo“ nennt in
 *      groupSettings calls und canCalls, „community“ settings {chat, calls} schaltet sie als Admin um (communities.js). Ältere
 *      Handys: kein Schalter, Knöpfe wie bisher
 *  57  Suche in den Communitys: MeshUp-Communitys in „chats“ tragen groupNames (nicht beigetretene Gruppen), „search“ nimmt
 *      communities: true („Nachrichten in Communitys“). Ältere Handys: ohne diese Gruppen, Treffer filtert der Computer selbst
 *  58  Admins einer Community ernennen bzw. absetzen: „community“ members trägt je Mitglied roles (promote/demote), „community“
 *      memberRole {chat, member, admin} setzt es (communities.js communityMemberMenu). Ältere Handys: kein Eintrag im Menü
 *  59  Moderatoren in MeshUp-Gruppen: „chatInfo“ trägt moderator/canModerators und moderator je Mitglied, „group“ moderator
 *      {chat, key, moderator} ernennt bzw. setzt ab; Moderatoren nehmen auf und entfernen normale Mitglieder (panels.js). Ältere
 *      Handys: nichts davon
 *  60  Moderatoren in Netz-Gruppen und -Communitys (Bridge-Link 1.30, nur Matrix): „chatInfo“ nennt in memberActions
 *      moderator/unmoderator und an Mitgliedern moderator: true; „netMember“ nimmt die Aktionen (panels.js netMemberMenu);
 *      „community“ members nennt sie in roles, memberRole nimmt {moderator} (communities.js). Ältere Handys: ohne
 *      Moderatoren-Einträge
 *  61  Textstatus schreiben wie in der App (panels.js textStatusDialog) – keine neue Anfrage, nur ein Feld: „storyPost“ mit
 *      text nimmt textScale (Schriftgröße relativ zur automatischen, 0,5–4 wie per Pinch am Handy). Ältere Handys überlesen
 *      es – „Schrift kleiner/größer“ gibt es erst ab dieser Stufe, der Status hat dort die automatische Größe
 *  62  Feed wie in der App (feed.js, docs/feeds.md): „feed“ {action: timeline|author|post|people|send|react|boost|delete|
 *      follow|removeFollower|mute|share|likers|seen, …} – Zeitleiste und Beiträge eines Kontos seitenweise (limit, beforeAt,
 *      beforeId; timeline auch mit tag), ein Beitrag samt Kommentaren, Personen, Posten (text, uploads, reply, quote),
 *      Reagieren, Im Feed teilen, Löschen, Folgen, Ausblenden, In Chat teilen (targets wie „forward“); Bilder per „feedMedia“
 *      {image}, das Video per „fileInfo“/„fileChunk“ mit feed: "<Konto>/<ID>"; Ereignis „feed“ {new} beim Verbinden und bei
 *      jeder Änderung. Ältere Handys: Leiste „Feed“ gesperrt, geteilte Beiträge im Chat bleiben Link und Linkvorschau
 *  63  Feed wie in der App seit Stufe 62: „feed“ {action: edit, post, text} (eigenen Beitrag bzw. Kommentar bearbeiten; am
 *      Beitrag canEdit, editedAt) und {action: mentionable} (meine Follower); send nimmt mentions, für ein Video
 *      trimStartMs/trimEndMs und eine einzelne GIF-Datei (am Beitrag gif statt video, die Datei per „fileInfo“/„fileChunk“
 *      mit feed); am Beitrag mentions; Ereignis „feedNotice“ {kind, key, name, avatarId, author, post, text} für
 *      Benachrichtigungen. Ältere Handys: ohne Bearbeiten, Erwähnungen, Zuschneiden und Hinweise, ein GIF geht als Foto
 *  64  Feed – was die App schon konnte: „feed“ {action: answerRequest, key, accept} (Folge-Anfragen; people nennt requests),
 *      {action: followLink} („Folge mir“-Link für Link und QR-Code), {action: prefs | setPrefs} (Einstellungen des Feeds),
 *      {action: draft | saveDraft} (Entwurf des Handys), {action: block, key}; timeline nimmt query (Suche), boost nimmt
 *      comment (am Beitrag comment); am Video ready/size und an den Antworten autoplay (Video läuft in der Karte). Ältere
 *      Handys: nichts davon – Anfragen nur melden, Teilen ohne Kommentar, Videos nur im Vollbild
 *  65  Feed – Umfragen, geplante Beiträge, Fotos in hoher Qualität: am Beitrag poll {options, endsAt, counts, total, myVote,
 *      ended}, „feed“ {action: vote, author, post, option} (null nimmt die Stimme zurück), send nimmt poll {options, days};
 *      {action: schedule, text, at, uploads, mentions, poll, trimStartMs, trimEndMs} (→ scheduled), {action: scheduled}
 *      (Liste, auch an author beim eigenen Konto, mit exactAlarms), {action: cancelScheduled | postScheduled, scheduled};
 *      prefs/setPrefs kennen hqPhotos, an Fotos full {ready, size} – die Datei per „fileInfo“/„fileChunk“/„download“ mit
 *      feed und photo. Ältere Handys: nichts davon – eine Umfrage steht als Text da, ein Foto als Vorschau
 *  66  Feed – was die App seit Stufe 65 dazubekam: Mehrfachauswahl (poll nennt multi, myVotes, voters, closedAt, own; vote
 *      nimmt options: [Nummern] als ganze Stimme, poll an send/schedule nimmt multi), „feed“ {action: endPoll, post} (Umfrage
 *      vorzeitig beenden) und {action: voters, post} (wer wie abgestimmt hat) – beides nur der Verfasser; {action:
 *      editScheduled, scheduled, text, at, mentions, poll, media: keep|none, uploads} (geplanten Beitrag ändern; ein
 *      geplanter Beitrag nennt pollMulti, mentions, trimStartMs/trimEndMs); das Ereignis „feed“ kommt auch, wenn eine Datei
 *      des Feeds am Handy fertig geladen ist. Ältere Handys: nichts davon – jede Umfrage ist dort eine Einfachauswahl
 *  67  Abwesenheit des Gegenübers: MeshUp-Einzelchats tragen in „chats“ away {from, until, text} (away.js); ältere Handys
 *      nennen keine – dann kein Banner
 *  68  Status-Editor wie in der App (storyeditor.js): Fotos und Farbflächen zeichnet der Computer fertig, das geht mit jedem Handy;
 *      für Videos, Musik und Wetter braucht er dieses. „storyTools“ → {weather: {enabled, places}, music: {enabled}} (Schalter des
 *      Handys und zuletzt gewählte Orte, ohne Koordinaten); „storyWeather“ {action: search, query} → {places: [{name, details, lat, lon}]}, {action:
 *      weather, name, details, lat, lon} bzw. {action: here} (ungefährer Standort des Handys, die Koordinaten bleiben dort) →
 *      {weather: {name, kind, celsius, low, high, night, fahrenheit}, places}; „storyMusic“ {action: start} → {now, liked},
 *      {action: search, query} → {tracks: [{id, title, artist, album, seconds}]}, {action: cover, track: id, side} → {mime, data}
 *      (ohne: kein Cover), {action: load, track: id, seconds} → {ready, progress}, danach „fileInfo“/„fileChunk“ mit {storyMusic:
 *      id} (Adresse und Token von 3DNS Music bleiben am Handy). „storyPost“ nimmt dazu overlay + overlaySize (Upload:
 *      durchsichtiges Bild über dem Video), music {track, startMs, endMs} (Foto bzw. Video mit diesem Ton) und linkCard: false
 *      (keine Linkkarte unter dem Bild). Ältere Handys: Wetter und Musik gesperrt, auf Videos nur der Umfang von Stufe 40
 *  69  KI-Assistent und eigene Abwesenheit (assistant.js): Ereignis und Anfrage „assistant“ → {complete, primary, enabled, model,
 *      instructions, web, effort, pictures, transcribe, speak, voice, problem} (Adresse und Token des KI-Servers bleiben am Handy),
 *      „assistantSet“ mit einzelnen dieser Felder, „assistantLists“ {list: models|voices} → {names}, „assistantMode“ {chat, mode:
 *      off|called|every}; Chats tragen assistant (geltender Modus), solange er eingeschaltet ist. „transcribe“ {message, start} →
 *      {state: none|running|done|failed, text, reason, again}, schon Umgewandeltes als voice.transcript; „speak“ {message, part} →
 *      {parts, ready, mime, data}. „away“ → {from, until, text} oder {}, „awaySet“ trägt sie ein (ohne from ab sofort) bzw.
 *      beendet sie (ohne until). Ältere Handys: nichts davon – nicht angeboten
 *
 * Läuft in der Oberfläche (window.MeshPhoneCompat) und im Hauptprozess (require).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshPhoneCompat = api;
})(globalThis, () => {
  /** Stufe dieses Computers – geht im Handshake ans Handy. */
  const API_LEVEL = 69;
  /** Höchste Stufe, die eine Funktion dieses Computers braucht; darunter gilt die App als veraltet. */
  const NEEDED = 3;
  /** Neueste App zum Herunterladen. */
  const UPDATE_URL = 'https://git.3dns.eu/dom1nic/meshup/releases/tag/nightly';

  const LEVEL_2 =
    'around upload sendMedia sendVoice poll vote edit delete forward retry info votes reactors typing chatSet clearChat ' +
    'deleteChat chatInfo contacts startChat block createGroup group fileInfo fileChunk download search stories storyMedia ' +
    'storySeen storyReply storyPost storyDelete storyViews';
  const LEVEL_3 = 'callStart callAccept callDecline callHangUp callJoin callTake callTransfer callMute callCamera callSignal';
  const LEVEL_5 = 'broadcast';
  const LEVEL_6 = 'pollClose';
  const LEVEL_7 = 'locationRequest locationShare locationDecline';
  const LEVEL_13 = 'netWatch';
  const LEVEL_14 = 'chatUnread netArchive';
  const LEVEL_15 = 'forwardTargets';
  const LEVEL_16 = 'gallery calls profileSet';
  const LEVEL_17 = 'startTarget';
  const LEVEL_18 = 'storyPrivacy storyPrivacySet';
  const LEVEL_20 = 'storyChat';
  const LEVEL_21 = 'mentionChat';
  const LEVEL_22 = 'netMember netMemberCandidates';
  const LEVEL_23 = 'storyShare storyForward';
  const LEVEL_24 = 'mapTile liveStop liveMap';
  const LEVEL_26 = 'memberInfo';
  const LEVEL_27 = 'netLogins netLoginStart netLoginSubmit netLoginClose';
  const LEVEL_30 = 'scheduleMedia';
  const LEVEL_31 = 'contactRequest';
  const LEVEL_32 = 'callVideoRequest callVideoAnswer';
  const LEVEL_35 = 'stickers stickerMedia stickerSend stickerFav stickerToPack stickerCreate';
  const LEVEL_36 = 'thread threadClose threadMore threads';
  const LEVEL_37 = 'callsDelete';
  const LEVEL_39 = 'stickerPackAdd';
  const LEVEL_41 = 'customEmoji';
  const LEVEL_42 = 'netBlock netSearch';
  const LEVEL_43 = 'pollResults';
  const LEVEL_45 = 'chatLists chatListSet chatListDelete chatListAdd';
  const LEVEL_46 = 'community';
  const LEVEL_52 = 'joinInvite';
  const LEVEL_53 = 'chatListOrder';
  const LEVEL_54 = 'chatFilterOrder chatFilterHide';
  const LEVEL_62 = 'feed feedMedia';
  const LEVEL_68 = 'storyTools storyWeather storyMusic';
  const LEVEL_69 = 'assistant assistantSet assistantLists assistantMode transcribe speak away awaySet';

  /** Anfrage → nötige Stufe; was hier fehlt, gibt es seit Stufe 1. */
  const REQUEST_LEVEL = Object.freeze(
    Object.fromEntries([
      ...LEVEL_2.split(' ').map((t) => [t, 2]),
      ...LEVEL_3.split(' ').map((t) => [t, 3]),
      ...LEVEL_5.split(' ').map((t) => [t, 5]),
      ...LEVEL_6.split(' ').map((t) => [t, 6]),
      ...LEVEL_7.split(' ').map((t) => [t, 7]),
      ...LEVEL_13.split(' ').map((t) => [t, 13]),
      ...LEVEL_14.split(' ').map((t) => [t, 14]),
      ...LEVEL_15.split(' ').map((t) => [t, 15]),
      ...LEVEL_16.split(' ').map((t) => [t, 16]),
      ...LEVEL_17.split(' ').map((t) => [t, 17]),
      ...LEVEL_18.split(' ').map((t) => [t, 18]),
      ...LEVEL_20.split(' ').map((t) => [t, 20]),
      ...LEVEL_21.split(' ').map((t) => [t, 21]),
      ...LEVEL_22.split(' ').map((t) => [t, 22]),
      ...LEVEL_23.split(' ').map((t) => [t, 23]),
      ...LEVEL_24.split(' ').map((t) => [t, 24]),
      ...LEVEL_26.split(' ').map((t) => [t, 26]),
      ...LEVEL_27.split(' ').map((t) => [t, 27]),
      ...LEVEL_30.split(' ').map((t) => [t, 30]),
      ...LEVEL_31.split(' ').map((t) => [t, 31]),
      ...LEVEL_32.split(' ').map((t) => [t, 32]),
      ...LEVEL_35.split(' ').map((t) => [t, 35]),
      ...LEVEL_36.split(' ').map((t) => [t, 36]),
      ...LEVEL_37.split(' ').map((t) => [t, 37]),
      ...LEVEL_39.split(' ').map((t) => [t, 39]),
      ...LEVEL_41.split(' ').map((t) => [t, 41]),
      ...LEVEL_42.split(' ').map((t) => [t, 42]),
      ...LEVEL_43.split(' ').map((t) => [t, 43]),
      ...LEVEL_45.split(' ').map((t) => [t, 45]),
      ...LEVEL_46.split(' ').map((t) => [t, 46]),
      ...LEVEL_52.split(' ').map((t) => [t, 52]),
      ...LEVEL_53.split(' ').map((t) => [t, 53]),
      ...LEVEL_54.split(' ').map((t) => [t, 54]),
      ...LEVEL_62.split(' ').map((t) => [t, 62]),
      ...LEVEL_68.split(' ').map((t) => [t, 68]),
      ...LEVEL_69.split(' ').map((t) => [t, 69]),
    ]),
  );

  /** Funktionen der Oberfläche → nötige Stufe. */
  const FEATURE_LEVEL = Object.freeze({
    chats: 1,
    media: 2,
    files: 2,
    voice: 2,
    polls: 2,
    manage: 2,
    groups: 2,
    contacts: 2,
    search: 2,
    status: 2,
    calls: 3,
    broadcast: 5,
    pollEnd: 6,
    locationRequest: 7,
    networks: 10,
    netMedia: 11,
    netStatus: 12,
    netPolls: 12,
    netPresence: 13,
    markUnread: 14,
    netArchive: 14,
    forwardContacts: 15,
    gallery: 16,
    callLog: 16,
    profileEdit: 16,
    // Neuer Chat auch mit Kontakten im Netz (WhatsApp …) über „startTarget“.
    newChatTargets: 17,
    // Status am Computer erstellen: Video über „storyPost“ (mit mime), „Status-Datenschutz“ lesen und ändern.
    storyVideo: 18,
    storyPrivacy: 18,
    // Videos zuschneiden: trimStartMs/trimEndMs an „storyPost“ und den Videos in „sendMedia“ (nur Felder, keine neue Anfrage).
    videoTrim: 19,
    // Aus dem Status-Betrachter in den Chat mit dem Verfasser über „storyChat“ – auch bei Status aus einem anderen Netz.
    storyChat: 20,
    // Erwähnungen in Gruppen: Vorschläge nach „@“, mentions an „send“, „edit“ und „schedule“, „mentionChat“.
    mentions: 21,
    // Mitglieder einer Netz-Gruppe entfernen, bannen, entbannen und hinzufügen („netMember“, „netMemberCandidates“).
    netMembers: 22,
    // Status in Chats teilen („storyShare“) und als Foto bzw. Video weiterleiten („storyForward“).
    storyShare: 23,
    // Karte wie in der App: Kacheln vom Handy („mapTile“), Live-Standorte („liveMap“), eigenen beenden („liveStop“).
    liveMap: 24,
    // WhatsApp-Anrufe über die eigene Bridge: canCall an Netz-Chats und in der Anrufliste, „callStart“ mit einem Netz-Chat.
    netCalls: 25,
    // Info zu einem Gruppenmitglied in der Leiste rechts („memberInfo“), ohne seinen Chat zu öffnen.
    memberInfo: 26,
    // In einem Netz anmelden am Computer (QR-Code für die Handy-App des Netzes): „netLogins“ und Ereignis „netLogins“.
    netLogin: 27,
    // Teil-Updates der Ereignisse „chats“ und „messages“ (partial) – der Computer versteht beide Formen; nur zur Anzeige.
    partialEvents: 28,
    // Erwähnungen in der Bildunterschrift des Sendedialogs: mentions an den Teilen von „sendMedia“ (nur ein Feld).
    captionMentions: 29,
    // Fotos, Videos und Dateien planen: „Senden planen“ im Sendedialog („scheduleMedia“), geplante Medien in der Liste.
    scheduleMedia: 30,
    // Kontaktanfrage an ein Gruppenmitglied, das kein gespeicherter Kontakt ist („contactRequest“, request in „chatInfo“).
    contactRequest: 31,
    // Im laufenden Sprachanruf zu Video wechseln: „Video“ im Sprachanruf, Anfrage annehmen bzw. ablehnen (callupgrade.js).
    videoSwitch: 32,
    // „Gesehen von“ am eigenen Status: Klick auf einen Betrachter öffnet den Chat mit ihm („storyChat“ mit viewer).
    viewerChat: 33,
    // Gesperrte Chats: Hinweis „nur auf dem Handy sichtbar“ (lockedHint an „chats“), verschwundenen offenen Chat schließen.
    lockedChats: 34,
    stickers: 35,
    // Threads wie Element (Matrix m.thread): Thread-Ansicht, Zusammenfassung unter der Wurzel, Liste „Threads“ rechts.
    threads: 36,
    // Anrufliste löschen: einzelne Einträge (Rechtsklick) und „Anrufliste löschen“ im Menü der Liste.
    callsDelete: 37,
    // Weiterleiten mit „Zuletzt kontaktiert“, Kontakte ohne Chat nur beim Suchen: layout an „forwardTargets“ (nur ein Feld).
    forwardContacted: 38,
    // Geteilte Sticker-Pakete: Karte mit Vorschau und „Hinzufügen“ („stickerPackAdd“).
    stickerPacks: 39,
    // Status-Editor wie in der App: Text, Emojis, Sticker und Zeichnen auf Foto und Video (overlays/strokes an „storyPost“).
    storyEditor: 40,
    // Eigene Emoji der Netze als Bild im Text und in Reaktionen („customEmoji“) – sonst der Kurzname „:name:“.
    customEmoji: 41,
    // Kontakte im Netz blockieren bzw. freigeben („netBlock“, netBlocked an Netz-Einzelchats) – Bridge-Link 1.21.
    netBlock: 42,
    // Nutzer im Netz suchen in „Neuer Chat“ („netSearch“, Treffer startbar mit „startTarget“) – Bridge-Link 1.21.
    netSearch: 42,
    // Umfrageergebnisse über die Bridge (Telegram): Zahlen ohne Wählende, „pollResults“ beim Anzeigen.
    netPollResults: 43,
    // Chats archivieren: archived an „chats“ und „chatSet“ (nur ein Feld) – „Archiviert“ oben in der Liste, Menü „Archivieren“.
    archive: 44,
    // Eigene Listen der Chatliste: Chips, „Neue Liste erstellen“, „Zu Liste hinzufügen“ im Menü zum Chat.
    chatLists: 45,
    // Communitys: Leiste „Communitys“, Seite einer Community, Verwaltung („community“), Admins ernennen (promote/demote).
    communities: 46,
    // MeshUp-Communitys ohne Bridge: anlegen, Gruppen, Beitreten per Anfrage, einladen, verlassen; „nur Admins senden“ in MeshUp-Gruppen.
    meshCommunities: 47,
    // „Einmal ansehen“ im Sendedialog: viewOnce an „sendMedia“/„scheduleMedia“ (nur ein Feld), netCaps.viewOnce der Netz-Chats.
    viewOnceSend: 48,
    // Schreibrechte in Netz-Chats: readOnly und writeNotice an „chats“ (nur Felder) – Hinweis statt Eingabe wie in der App.
    writeNotice: 49,
    // Mitglieder einer Community: Liste, „Alle ansehen“, Kontakte hinzufügen, Einladungslink („community“ members …).
    communityMembers: 50,
    // Einladungen zu Communitys als Anfrage: oben in der Leiste „Communitys“, „Eingeladen“/„Abgelehnt“ (Ereignis communityInvites).
    communityInvites: 51,
    // WhatsApp-Erweiterungen (Bridge-Link 1.28): Einladung als Karte mit „Beitreten“ („joinInvite“), Einmal-Ansicht nur am Handy,
    // Eingabe im Thread einer Ankündigungsgruppe (threadReplies an „chats“).
    netInvites: 52,
    // Eigene Listen ordnen: „Nach links/rechts“ im Menü am Listen-Chip („chatListOrder“).
    chatListOrder: 53,
    // MeshUp-Community löschen (nur Admins; „community“ dissolve/dismiss, dissolved an Communitys in „chats“).
    communityDissolve: 53,
    // Mitglieder aus einer Community entfernen („community“ removeInfo/removeMember, canRemove an members).
    communityRemove: 53,
    // Bilder nicht beigetretener Gruppen auf der Seite einer Community (avatarId an „community“ groups).
    communityGroupAvatars: 53,
    // Alle Filter-Chips ordnen (auch Ungelesen, Favoriten, Gruppen) und eingebaute ausblenden („chatFilterOrder“, „chatFilterHide“).
    chatFilters: 54,
    // Auch die Netz-Chips ordnen und ausblenden (Schlüssel @net:<Netz> in filters, „chatFilterOrder“, „chatFilterHide“).
    chatNetFilters: 55,
    // Gruppenanrufe ein/aus in MeshUp-Gruppen (callsOff an „chats“, groupSettings.calls, „community“ settings {calls}).
    groupCalls: 56,
    // Suche in den Communitys: nicht beigetretene Gruppen (groupNames an MeshUp-Communitys), „search“ mit communities: true.
    communitySearch: 57,
    // Admins einer Community ernennen bzw. absetzen („community“ memberRole, roles an den Mitgliedern).
    communityRoles: 58,
    // Moderatoren in MeshUp-Gruppen (Format 4): „group“ moderator, moderator an chatInfo-Mitgliedern.
    groupModerators: 59,
    // Moderatoren in Netz-Gruppen und -Communitys (Bridge-Link 1.30, Matrix): memberActions/roles mit moderator/unmoderator.
    netModerators: 60,
    // Schriftgröße eines Textstatus wählen: textScale an „storyPost“ (nur ein Feld).
    storyTextScale: 61,
    // Feed: Leiste „Feed“ (Zeitleiste, Beiträge, Kommentare, Personen), Karte „Beitrag im Feed“ im Chat („feed“, „feedMedia“).
    feed: 62,
    // Feed, Stufe 63 – keine neue Anfrage, nur Aktionen und Felder von „feed“: eigenen Beitrag bzw. Kommentar bearbeiten (edit),
    feedEdit: 63,
    // Follower erwähnen (mentionable, mentions an send),
    feedMentions: 63,
    // GIF-Dateien unverändert posten (sonst macht das Handy ein Foto daraus),
    feedGif: 63,
    // Video vor dem Posten zuschneiden (trimStartMs/trimEndMs an send),
    feedTrim: 63,
    // Benachrichtigungen des Feeds (Ereignis „feedNotice“).
    feedNotices: 63,
    // Feed, Stufe 64 – wieder nur Aktionen und Felder von „feed“: Folge-Anfragen annehmen bzw. ablehnen (answerRequest, requests),
    feedRequests: 64,
    // „Folge mir“-Link mit QR-Code (followLink),
    feedFollowLink: 64,
    // Suche im Text der Zeitleiste (query an timeline),
    feedSearch: 64,
    // Einstellungen des Feeds am Handy (prefs, setPrefs),
    feedSettings: 64,
    // Im Feed teilen mit eigenem Text (comment an boost und am Beitrag),
    feedBoostComment: 64,
    // der Entwurf des Handys für einen neuen Beitrag (draft, saveDraft),
    feedDraft: 64,
    // Konto am Beitrag blockieren (block),
    feedBlock: 64,
    // fertig geladene Videos laufen stumm in der Karte (ready/size am Video, autoplay).
    feedInlineVideo: 64,
    // Feed, Stufe 65 – Umfragen: anzeigen, abstimmen (vote) und beim Verfassen anlegen (poll an send),
    feedPolls: 65,
    // geplante Beiträge: „Später posten“ (schedule) und die Liste „Geplant“ im eigenen Feed (scheduled, cancelScheduled, postScheduled),
    feedSchedule: 65,
    // Fotos in hoher Qualität: der Schalter (hqPhotos an prefs/setPrefs) und die volle Datei je Foto (full, photo an den Datei-Anfragen).
    feedHqPhotos: 65,
    // Feed, Stufe 66 – Umfragen mit Mehrfachauswahl: mehrere Antworten wählen (options an vote; multi, myVotes, voters am
    // Beitrag) und beim Verfassen bzw. Planen der Schalter „Mehrfachauswahl“ (multi an poll),
    feedPollMulti: 66,
    // die eigene Umfrage vorzeitig beenden (endPoll; closedAt und own am Beitrag),
    feedPollEnd: 66,
    // „Stimmen ansehen“ an der eigenen Umfrage (voters),
    feedPollVoters: 66,
    // geplante Beiträge bearbeiten (editScheduled; pollMulti, mentions, trimStartMs/trimEndMs am geplanten Beitrag),
    feedScheduleEdit: 66,
    // das Ereignis „feed“ meldet auch fertig geladene Dateien – die Karte muss nicht mehr selbst nachfragen.
    feedFileReady: 66,
    // Status-Editor: Wetter- und Musikkarte („storyTools“, „storyWeather“, „storyMusic“) …
    storyTools: 68,
    // … und Videos mit fertig gezeichnetem Bild darüber (overlay an „storyPost“) – so gehen alle Schriften, Effekte und Pinsel.
    storyOverlay: 68,
    // KI-Assistent: Einstellungen, Modus je Chat, „In Text umwandeln“ und „Vorlesen“ (Ereignis „assistant“) …
    assistant: 69,
    // … und die eigene Abwesenheit eintragen und beenden („away“, „awaySet“).
    awayEdit: 69,
  });

  /** Stufe laut Hello; null = ältere App ohne Angabe (Stufe 1 oder 2). */
  function levelOf(hello) {
    const api = Number(hello?.api);
    if (Number.isInteger(api) && api >= 1) return Math.min(api, 1000);
    if (Number(hello?.calls) >= 1) return 3;
    return null;
  }

  function requiredLevel(t) {
    return Object.hasOwn(REQUEST_LEVEL, t) ? REQUEST_LEVEL[t] : 1;
  }

  /** Kann die App auf dem Handy das? Unbekannte Stufe (null): ja – bis das Gegenteil feststeht. */
  function supports(api, feature) {
    const need = Object.hasOwn(FEATURE_LEVEL, feature) ? FEATURE_LEVEL[feature] : 1;
    return api == null || api >= need;
  }

  function isOutdated(api) {
    return api != null && api < NEEDED;
  }

  /**
   * Kennt das Handy die Anfrage nicht? Ab Stufe 4 mit Code, ältere Apps schicken nur den Text –
   * auf Deutsch oder Englisch, je nach Sprache des Handys.
   */
  function isUnknownRequest(code, message) {
    if (code === 'UNKNOWN_REQUEST') return true;
    if (code) return false;
    return /^(unbekannte anfrage|unknown request)$/i.test(String(message ?? '').trim());
  }

  return Object.freeze({ API_LEVEL, NEEDED, UPDATE_URL, REQUEST_LEVEL, FEATURE_LEVEL, levelOf, requiredLevel, supports, isOutdated, isUnknownRequest });
});
