# MeshUp-Communitys (ohne Server, ohne Bridge)

Plan und Vertrag für Communitys im MeshUp-Gruppenprotokoll – wie die WhatsApp-Communities über die Bridge
([communities.md](communities.md)), nur ohne Gateway: eine Community ist ein **signierter Stand** wie eine Gruppe, ihre
Mitglieder sind die Mitglieder ihrer **Ankündigungsgruppe** (einer gewöhnlichen MeshUp-Gruppe, in der nur Admins senden).
Stand 2026-11-08: DB 50 (Migration 49 → 50), Desktop-Stufe 47, Fähigkeit `Hello.FEATURE_COMMUNITIES = 512`; seit 2026-11-09
[Mitglieder](#mitglieder) sehen und einladen (Desktop-Stufe 50), Einladungen als Anfrage (DB 53, Desktop-Stufe 51,
`Hello.FEATURE_COMMUNITY_INVITES = 1024`, [Einladungen](#einladungen)); seit DB 55 Format 2 des Community-Stands:
[Löschen](#löschen), [Mitglieder entfernen](#mitglieder-entfernen), [Bilder der Gruppen](#bilder-der-gruppen)
(Desktop-Stufe 53); seit DB 56 Format 3 des Gruppenstands: [Gruppenanrufe ein/aus](#format-3-gruppenanrufe-einaus)
(Desktop-Stufe 56). Übersicht für Nutzer: [Funktionen](funktionen.md#communitys).

Code: `mesh/protocol/GroupState.kt` (Format 2 des Gruppenstands), `mesh/protocol/CommunityState.kt` (Community-Stand),
`groups/GroupAuth.kt` (Prüfen und Signieren für beide), `groups/CommunityRules.kt` (wann ein Gerät einen Community-Stand
übernimmt, Beitritt über die Community), `data/MeshCommunities.kt` (Anlegen, Gruppen, Einladen, Verlassen),
`data/IncomingHandler.kt` (Empfang), `contact/CommunityInvite.kt` (Link), Oberfläche `ui/communities/` (dieselben Bausteine wie
die WhatsApp-Communities), Computer `desktop/DesktopCommunities.kt` und `desktop/src/renderer/communities.js`.

**Inhalt:** [Überblick](#überblick) · [Format 2 des Gruppenstands](#format-2-des-gruppenstands) ·
[Format 3: Gruppenanrufe ein/aus](#format-3-gruppenanrufe-einaus) ·
[Community-Stand](#community-stand) · [Abläufe](#abläufe) · [„Nur Admins senden“](#nur-admins-senden) ·
[Mehrere Geräte](#mehrere-geräte) · [Ältere Versionen](#ältere-versionen) · [Daten](#daten-db-50) ·
[Computer](#computer-stufe-47) · [Mitglieder](#mitglieder) · [Einladungen](#einladungen) · [Format 2 des Community-Stands](#format-2-des-community-stands) ·
[Löschen](#löschen) · [Mitglieder entfernen](#mitglieder-entfernen) · [Bilder der Gruppen](#bilder-der-gruppen) · [Grenzen](#grenzen)

## Überblick

| Teil | Was es ist |
|---|---|
| Community C | signierter Stand: ID, Name, Beschreibung, Bild (Prüfsumme), Admins (mit Ernennungen wie bei Gruppen), Ankündigungsgruppe A, verknüpfte Gruppen G₁…Gₙ (je ID, Name, Admins, Mitgliederzahl), Version |
| Ankündigungsgruppe A | MeshUp-Gruppe mit signierter ID, `announce` immer an, `community` = C, Admins = Admins von C. Ihre Mitglieder sind die Mitglieder der Community – an sie geht der Community-Stand |
| Gruppe Gᵢ | gewöhnliche MeshUp-Gruppe mit signierter ID und `community` = C im eigenen, von einem ihrer Admins signierten Stand. Zur Community gehört sie, wenn **beide** Seiten zustimmen: C nennt Gᵢ, und Gᵢ nennt C |

Es gibt keinen Server, der Mitgliedschaften durchsetzt; jedes Gerät entscheidet aus dem, was es selbst weiß (Stände, die es
übernommen hat) und was ihm nachgewiesen wird (signierte Stände). Neues kommt dafür nur an zwei Stellen dazu: das Format 2
des Gruppenstands und der Community-Stand. Alles Übrige – Zustellung, Beitrittsanfragen, Einladungsgeheimnis, Ernennungen,
Mehrgeräte-Abgleich – nutzt die vorhandenen Wege.

## Format 2 des Gruppenstands

`Payload.GroupUpdate` bekommt drei signierte Felder (nach `auth` angehängt, kotlinx-CBOR: Felder mit Standardwert fehlen –
ältere Versionen überlesen unbekannte Schlüssel):

| Feld | Bedeutung |
|---|---|
| `description: String?` | Beschreibung der Gruppe (höchstens 2048 Zeichen; null = keine) |
| `announce: Boolean?` | Nur Admins senden. Neue Versionen schicken es **immer** (true/false); null = Stand einer älteren Version – dann bleiben Beschreibung, `announce` und `communityId` hier, wie sie sind (wie bisher `pinAdminsOnly`) |
| `communityId: String?` | Community, zu der die Gruppe gehört (null = keine) |
| `community: CommunityUpdate?` | **nicht** signiert durch die Gruppe: beigelegter Community-Stand (selbst signiert) für neue Mitglieder – siehe [Beitritt](#beitreten) |

Signiert wird **zweimal**: `GroupAuthInfo.sig` wie bisher über Format 1 (ohne die neuen Felder – damit Versionen mit
Signaturen, aber ohne Communitys, den Stand weiter annehmen) und neu `GroupAuthInfo.sig2` über Format 2:

    sig2  = XEdDSA(B bzw. ein Gerät von B, "MeshUp-group-state/2" ‖ body2)
    body2 = kanonisches CBOR {format: 2, …alle Felder von Format 1…, description, announce, communityId}

Regeln beim Prüfen (`GroupAuth.verify`): `sig` muss immer stimmen; trägt der Stand eins der neuen Felder oder `sig2`, muss
auch `sig2` stimmen. Ein Stand mit neuen Feldern ohne `sig2` ist ungültig. Weglassen kann `sig2` nur der Admin selbst (die
Stände gelten nur vom Admin, der sie signiert hat) – und das tut nur eine ältere Version, die die Felder ohnehin nicht kennt.
Gruppen mit zufälliger ID (Version 4, unsigniert) tragen Beschreibung und `announce` unsigniert wie bisher `pinAdminsOnly`;
eine Community nehmen nur signierte Gruppen auf.

## Format 3: Gruppenanrufe ein/aus

Seit DB 56 (Desktop-Stufe 56) können Admins einer MeshUp-Gruppe Gruppenanrufe ausschalten – in Ankündigungsgruppen sind sie
von Anfang an aus (wer nur liest, soll nicht die ganze Community anrufen). `Payload.GroupUpdate` bekommt dafür ein weiteres
signiertes Feld:

| Feld | Bedeutung |
|---|---|
| `calls: Boolean?` | Gruppenanrufe erlaubt (true) bzw. aus (false). Neue Versionen schicken es **immer**; null = Stand einer älteren Version – dann bleibt es hier, wie es ist (wie `announce`) |

Signiert wird dazu ein **drittes** Mal – `sig` und `sig2` bleiben, damit Versionen mit Format 1 bzw. 2 den Stand weiter
annehmen (sie überlesen `calls`):

    sig3  = XEdDSA(B bzw. ein Gerät von B, "MeshUp-group-state/3" ‖ body3)
    body3 = kanonisches CBOR {format: 3, …alle Felder von Format 2…, calls}

Trägt ein Stand `calls` oder `GroupAuthInfo.sig3`, muss auch `sig3` stimmen (`GroupStateCodec.needsFormat3`, `GroupAuth.verify`).
Das Etikett ist kein Anfang eines anderen.

Regeln (`ConversationEntity.callsOff`, `ChatRepository.setGroupCalls`, `call.CallManager`):

- **Aus** heißt: niemand startet in der Gruppe einen Gruppenanruf – auch Admins nicht (sie schalten bei Bedarf wieder ein). Der
  Knopf im Chatkopf, „Zurückrufen“ aus dem Verlauf und aus der Anrufliste fehlen bzw. melden „Gruppenanrufe sind in dieser
  Gruppe ausgeschaltet“; `startGroupCall` lehnt ab.
- Eingehend klingelt ein neuer Gruppenanruf in einer Gruppe mit Anrufen aus nicht (etwa von einer älteren Version): kein
  verpasster Anruf, kein „läuft“-Hinweis. Einen Anruf, in dem man schon ist, lässt das Umschalten weiterlaufen.
- Neue Gruppen mit `announce` (Ankündigungsgruppen) haben Anrufe aus. Schaltet ein Admin „Nur Admins senden“ ein, gehen im
  selben Stand auch die Anrufe aus (wieder einschalten geht danach); Ausschalten von `announce` lässt sie, wie sie sind. Ein
  Stand einer Version mit Format 2, der `announce` neu einschaltet, schaltet sie hier ebenso aus.
- Migration 55 → 56 schaltet sie in bestehenden Gruppen mit `announce` aus – auf jedem Gerät gleich, weil `announce` überall
  gleich steht.
- Mehrere Geräte: eigener Eintrag `g.calls` im Gruppen-Abgleich (`devices.GroupSync`).
- Netz-Chats betrifft das nicht – dort ruft MeshUp ohnehin nur Einzelchats an.

## Community-Stand

`Payload.CommunityUpdate` (Typ `community`):

| Feld | Bedeutung |
|---|---|
| `communityId` | UUID Version 8 aus SHA-256(`MeshUp-community-id/1` ‖ Gründer ‖ 16 Byte Zufall) – bindet den Gründer wie eine Gruppen-ID |
| `name`, `description` | höchstens 64 bzw. 2048 Zeichen |
| `admins` | Admins der Community (Schlüssel und Name) |
| `announcement` | ID der Ankündigungsgruppe A |
| `groups` | verknüpfte Gruppen (ohne A): `{groupId, name, admins, members}` – so sehen Mitglieder auch Gruppen, in denen sie nicht sind, und wissen, an wen eine Beitrittsanfrage geht; seit Format 2 dazu `avatarHash`/`avatar` ([Bilder der Gruppen](#bilder-der-gruppen)) |
| `avatarHash`, `avatar` | Bild wie bei Gruppen: Prüfsumme immer, Bytes nur bei Änderung und an neue Mitglieder |
| `version` | wie bei Gruppen: `max(jetzt, alt + 1)`, höchstens 24 h in der Zukunft |
| `auth` | `GroupAuthInfo` wie bei Gruppen: Signatur `sig` des Admins B über `"MeshUp-community-state/1" ‖ body`, seit Format 2 dazu `sig2` über `"MeshUp-community-state/2" ‖ body2`, Ernennungen `"MeshUp-community-admin/1" ‖ ID ‖ admin ‖ X` bis zum Gründer, Gerätelisten für Zweitgeräte |
| `dissolved` | Format 2: aufgelöst ([Löschen](#löschen)) – ohne Gruppen, endgültig |

`body` = kanonisches CBOR {format: 1, communityId, version, by, name, description, admins (nach Schlüssel), announcement,
groups (nach ID, je mit sortierten Admins), avatarHash}. Alle Etiketten sind verschieden, keins ist Anfang eines anderen; die
Ernennungen einer Gruppe taugen nicht für eine Community und umgekehrt. Prüfen und Signieren teilen sich den Code der Gruppen
(`GroupAuth`, Ernennungsketten, Gerätelisten, `GroupTrust` in der Tabelle `group_trust` unter der Community-ID).

**Annehmen** (`CommunityRules.decide`):

- gültige Signatur eines Admins B des Stands mit Kette bis zum Gründer (beim ersten Stand), Version neuer als die bekannte,
  nicht weit in der Zukunft;
- kennt das Gerät die Community, muss B dort schon Admin sein (wie bei Gruppen: abgesetzte Admins können nichts mehr ändern);
- eine **unbekannte** Community nur, wenn das Gerät Mitglied ihrer Ankündigungsgruppe ist bzw. auf Aufnahme dort wartet, oder
  wenn der Stand einem eben übernommenen Gruppenstand beilag, der dieselbe Community nennt (Einführung über eine Gruppe);
- wer den Stand zustellt, ist egal – er muss nur signiert sein (so kann auch ein Gruppen-Admin ihn an seine neuen Mitglieder
  weitergeben, ohne Community-Admin zu sein). Eigene Geräte: nur die Version zählt.

**Verteilt** wird der Stand an alle Mitglieder von A (außer anonymen) und an die eigenen Geräte; an neue Mitglieder von A und
von Gᵢ liegt er dem Gruppenstand bei.

## Abläufe

### Anlegen

Name (+ Beschreibung, Bild) → neue Community C (Gründer = eigenes Konto) und Ankündigungsgruppe A (Name wie C, `announce`,
`communityId` = C, einziges Mitglied und Admin = ich). Beide Stände gehen an die eigenen Geräte. „Neue Community“ bietet
zuerst MeshUp an, darunter Netze mit `caps.community` (WhatsApp über die Bridge), falls verbunden.

### Gruppen hinzufügen und entfernen

- **Neue Gruppe erstellen** (Admins von C): Name und Kontakte wie bei „Neue Gruppe“; die Gruppe trägt gleich `communityId` = C,
  C nennt sie, ihre Mitglieder kommen in A.
- **Vorhandene Gruppe hinzufügen**: nur Gruppen mit signierter ID, in denen ich Admin bin und die zu keiner Community gehören.
  Ich setze als Gruppen-Admin `communityId` = C, als Community-Admin kommt sie in C, ihre (nicht anonymen) Mitglieder in A.
- **Entfernen** (Admins von C): C nennt die Gruppe nicht mehr; bin ich auch ihr Admin, löscht ihr Stand `communityId`. Die
  Gruppe bleibt als gewöhnliche Gruppe bestehen, ihre Mitglieder bleiben in A. (Ein *Mitglied* aus der Community entfernen:
  [Mitglieder entfernen](#mitglieder-entfernen).)
- Ändert sich Name oder Admins einer Gruppe durch eine eigene Aktion als Community-Admin, geht ein neuer Stand von C mit; die
  Mitgliederzahl merkt sich das Gerät nur und schickt sie mit dem nächsten Stand (sonst ginge je Beitritt ein Stand an alle).
  Was andere Gruppen-Admins ändern, zeigt C erst beim nächsten Stand („soweit bekannt“); Mitglieder der Gruppe sehen ohnehin
  ihren eigenen Gruppenstand.

### Einladen

Community-Link `meshup://community?c=<C>&g=<A>&s=<Geheimnis von A>&a=<Admin>&n=<Name>` (eigenes Präfix, auch als QR) –
nur für Admins von C. Er nutzt das Einladungsgeheimnis von A: Wer ihn öffnet, schickt wie bei einem Gruppenlink eine
`JoinRequest` für A an den Admin aus dem Link; dessen Gerät nimmt automatisch an und legt dem Stand von A den von C bei.
„Link zurücksetzen“ erneuert das Geheimnis von A. Anonym beitreten geht bei Communitys nicht.

### Beitreten

- **Zur Community** (Ankündigungsgruppe) über den Link (oben) bzw. automatisch: Wer neu in eine Gruppe Gᵢ von C kommt (vom
  Admin hinzugefügt oder über deren Link) und nicht in A ist, bekommt den Stand von C beigelegt und schickt einem Admin von C
  eine `JoinRequest` für A mit `community` = C, leerem Geheimnis und als Nachweis `proof` = dem signierten Stand von Gᵢ, der
  ihn nennt. Der Admin nimmt an, wenn Gᵢ in C steht, der Nachweis gültig signiert ist (Kette bis zum Gründer von Gᵢ, Format 2
  mit `communityId` = C) und der Anfragende darin Mitglied und in A nicht gesperrt ist.
- **Zu einer Gruppe der Community**: Mitglieder von A sehen alle Gruppen aus C, auch nicht beigetretene (Name, Mitgliederzahl,
  ohne Bild), und können „Beitreten“: `JoinRequest` für Gᵢ mit `community` = C an einen Admin von Gᵢ (laut C), Nachweis =
  der Stand von A. Der Admin nimmt an, wenn Gᵢ selbst C nennt, er C kennt und der Anfragende laut seinem Stand von A (bzw.
  dem gültigen Nachweis mit ID = Ankündigungsgruppe von C) Mitglied von A und in Gᵢ nicht gesperrt ist. Antwort wie bisher:
  Gruppenstand bzw. `JoinRejected`.
- Ein Admin, der nicht prüfen kann (C unbekannt), lehnt ab (`JoinRejected` `NOT_IN_COMMUNITY` = 4; ältere Versionen zeigen
  „ungültiger Link“).

### Verlassen und Bearbeiten

- **Community verlassen**: Ist man der letzte Admin von C, macht man vorher ein anderes Mitglied von A zum Admin von A und
  damit von C (signiert, solange man selbst noch Admin ist; nie alle – sonst dürften alle in A senden). Dann verlässt man A
  (`GroupLeave`, auch an die eigenen Geräte); wer das `GroupLeave` eines Admins von C bekommt, führt ihn dort nicht mehr als
  Admin (wie bei Gruppen ohne neuen Stand – den eigenen Weggang kann man nicht selbst signieren). Ankündigungen in der
  Gruppeninfo verlassen heißt ebenso Community verlassen. Auf Rückfrage („Auch die N Gruppen verlassen“) verlässt er dazu alle Gruppen von
  C, in denen er ist. Die Community verschwindet aus dem Reiter; Gruppen, die er behält, bleiben normale Chats.
- **Bearbeiten** (Admins von C): Name, Beschreibung, Bild – neuer Stand von C. Der Name von A folgt dem Namen von C nicht
  (A heißt in der Oberfläche ohnehin „Ankündigungen“).
- **Admins von C** = Admins von A: Wer in der Gruppeninfo von A jemanden zum Admin macht (bzw. absetzt), ernennt ihn zugleich
  in C (Ernennung `MeshUp-community-admin/1`) bzw. setzt ihn ab – beide Stände gehen raus.

## „Nur Admins senden“

- Schalter „Nur Admins können senden“ in der Gruppeninfo jeder MeshUp-Gruppe (Admins); in A immer an, nicht abschaltbar.
- **Senden:** Nicht-Admins sehen statt der Eingabe den Hinweis „Nur Admins können Nachrichten senden“ (wie bei Netz-Chats);
  die App verweigert das Senden auch ohne Oberfläche (Computer: `NOT_ALLOWED`).
- **Empfang:** Nachrichten (`Payload.Message`) von Mitgliedern, die laut eigenem Stand keine Admins sind, werden in einer
  Gruppe mit `announce` verworfen (`GroupArrival.decide`) – auch zurückgehaltene, wenn sie später übernommen werden.
  **Reaktionen und Umfrage-Stimmen bleiben erlaubt** (wie bei WhatsApp), Anpinnen richtet sich weiter nach `pinAdminsOnly`.
- **Reaktionen und Stimmen nur an die Admins** (seit 2026-11, [Plan Etappe 2](plan-sender-keys.md#umsetzung-stand-2026-11-09),
  `data/Tallies.kt`): Markiert der Verfasser seine Nachricht (`Payload.Message.tally`, neuere Versionen als Admin), schicken
  Mitglieder ihre Reaktion bzw. Stimme nur an die Admins statt an alle. Das Hauptgerät des Verfassers verteilt entprellt einen
  Stand (`Payload.Tally`: Zähler je Emoji bzw. Antwort, ohne Namen) an die Mitglieder – per Sammel-Ablage, so sehen ihn auch
  Offline-Mitglieder. Mitglieder sehen danach Zähler („N weitere Mitglieder“), Admins weiter die Namen; die eigene Reaktion ist
  sofort sichtbar. Ältere Versionen schicken weiter an alle und verwerfen den Stand.
- Eine Nachricht, die vor dem Einschalten abgeschickt wurde und danach ankommt, fällt weg (es zählt der eigene Stand beim
  Empfang). Geht in einer `announce`-Gruppe der letzte Admin, werden – anders als sonst – nicht alle Mitglieder Admins.

## Mehrere Geräte

- Gruppen (A und Gᵢ) gleichen sich wie bisher ab (`OwnGroup` mit Uhren je Eintrag); neu sind die Einträge `g.desc`,
  `g.announce` und `g.community`.
- Der Community-Stand geht als `Own` mit `CommunityUpdate` (mit Bild und Vertrauensdaten) an die eigenen Geräte; dort zählt nur
  die Version (gleichzeitige Änderungen an derselben Community auf zwei eigenen Geräten: der neuere Stand gewinnt). Signieren
  kann jedes eigene Gerät (Zweitgeräte mit Geräteliste, wie bei Gruppen).
- Beitrittsanfragen an ein Konto mit mehreren Geräten entscheidet wie bisher genau ein Gerät (`GroupSync.joinAction`).

## Ältere Versionen

| Version | Was sie sieht |
|---|---|
| ohne Signaturen (vor 256) | Gruppen wie bisher; Beschreibung, `announce`, Community unbekannt. In A kann sie schreiben – neuere Mitglieder verwerfen das |
| mit Signaturen, ohne Communitys (256, ohne 512) | nimmt Stände an (Format-1-Signatur), sieht A und Gᵢ als normale Gruppen ohne Beschreibung; Community-Stände (`community`) kennt sie nicht und verwirft sie still; Community-Links öffnet sie nicht. Als Admin schickt sie Stände ohne `sig2` – neuere behalten dann Beschreibung, `announce` und Community |
| mit Communitys (512), vor DB 56 | alles außer „Gruppenanrufe ein/aus“: Stände nimmt sie an (Format 1 und 2), `calls` überliest sie und zeigt den Gruppenanruf-Knopf weiter; ihre Anrufe klingeln bei neueren Mitgliedern in Gruppen mit Anrufen aus nicht. Als Admin schickt sie Stände ohne `calls` – neuere behalten dann die Einstellung |
| ab DB 56 | alles |

`FEATURE_COMMUNITIES` sagt anderen, dass das Gerät Communitys versteht; die App schickt Community-Stände trotzdem allen
Mitgliedern (ältere verwerfen sie still).

## Daten (DB 50)

- `conversations`: neue Spalten `description` (Text) und `announce` (Zahl, 0) für MeshUp-Gruppen und Communitys. Eine
  Community ist ein Eintrag mit `type` = 4 (`ConversationType.COMMUNITY`): `title`, `description`, Bild, `groupVersion` =
  Version, `active` = Mitglied von A. Gruppen nennen ihre Community in `parentId` (wie Netz-Gruppen ihren Space). Die
  Chatliste zeigt Communitys nie.
- Neue Tabelle `community_groups` (communityId, groupId, name, admins, members, announcement, position): die Gruppen laut
  Community-Stand (A mit announcement = 1).
- Admins einer Community stehen in `group_members` (unter der Community-ID), ihre Vertrauensdaten in `group_trust`.

## Computer (Stufe 47)

- „chats“ trägt für Computer ab Stufe 47 auch MeshUp-Communitys (`community: true`, `topic`, `selfAdmin`, ohne letzte
  Nachricht) und an MeshUp-Gruppen `parent`, `announce`, `defaultSub`, `selfAdmin`, `topic`. Die Leiste „Communitys“ zeigt sie mit
  denselben Bausteinen wie die WhatsApp-Communities.
- Anfrage „community“ wie in Stufe 46, für MeshUp-Communitys ohne Bridge: `networks` nennt zuerst `{mesh: true}`, `create`
  mit `mesh: true`, `groups` (alle Gruppen laut Community-Stand, `canJoin` true), `join` (Beitrittsanfrage), `link`/`unlink`/
  `linkable`, `contacts` (MeshUp-Kontakte), `createGroup` (Schlüssel), `settings` (`announce` auch für gewöhnliche
  MeshUp-Gruppen), `info` (Name, Beschreibung, Bild) und neu `invite`/`inviteReset` (→ `{link, text}`; den QR-Code zeigt nur
  das Handy) und `leave` (`{chat, groups}`). Verlassen der Ankündigungen über „group“ `leave` heißt Community verlassen.
- Ältere Handys: Die Leiste zeigt nur Netz-Communitys, MeshUp ist bei „Neue Community“ gesperrt (phonecompat.js
  `meshCommunities: 47`).
- Stufe 56: MeshUp-Gruppen in „chats“ tragen `callsOff` (dann kein Gruppenanruf-Knopf), „chatInfo“ nennt in `groupSettings`
  `calls` und `canCalls`, `settings` nimmt `calls` (neben bzw. statt `announce`). Ältere Handys: kein Schalter (phonecompat.js
  `groupCalls: 56`).
- Stufe 57 (Suche in den Communitys): MeshUp-Communitys in „chats“ tragen `groupNames` (`[{id, name}]` – Gruppen laut
  Community-Stand, in denen ich nicht bin, auch angefragte; ohne solche fehlt das Feld), damit die Suche der Übersicht sie
  findet (Treffer „Nicht beigetreten“, ein Klick öffnet die Seite der Community). „search“ nimmt `communities: true` – dann nur
  Treffer aus Chats einer Community (Netz-Space bzw. MeshUp-Community als `parentId`, ConversationDao.searchCommunities) für
  „Nachrichten in Communitys“. Ältere Handys: ohne nicht beigetretene Gruppen; die allgemeinen Treffer filtert der Computer auf
  Community-Chats (phonecompat.js `communitySearch: 57`).

## Mitglieder

Seit 2026-11-09 (mit Bridge-Link 1.26 `communitymembers.v1` für Netz-Communitys, [communities.md](communities.md#mitglieder-sehen-und-einladen-communitymembersv1);
Computer ab Stufe 50). Kein neues Protokoll: Die Mitglieder einer MeshUp-Community **sind** die Mitglieder ihrer
Ankündigungsgruppe A.

- **Sehen**: Die Community-Seite zeigt die Gruppe „Mitglieder“ mit der Zahl (Mitglieder von A laut eigenem Stand) und den ersten
  fünf – ich zuerst, dann die Admins (= Admins von A und C, Kennzeichen „Admin“), dann nach Namen; „Alle ansehen“ öffnet die
  Liste mit Suche. Antippen wie in der Gruppeninfo von A (Profil, Nachricht; anonyme Mitglieder nur mit Namen). Moderatoren gibt
  es bei MeshUp nicht. Wer nur in einer Gruppe Gᵢ ist und (noch) nicht in A, zählt nicht mit.
- **Einladen** (Admins von C):
  - „Kontakte einladen“ (bis 2026-11-09 „Kontakte hinzufügen“): MeshUp-Kontakte auswählen (ohne die, die schon in A bzw. dort
    gesperrt bzw. offen eingeladen sind) – seit DB 53 bekommen sie eine **Einladung**, die sie annehmen oder ablehnen
    ([Einladungen](#einladungen)); vorher kamen sie ohne Zutun als Mitglieder in A.
  - „Einladungslink“: der vorhandene Community-Link mit QR-Code ([Einladen](#einladen)), „Link zurücksetzen“ wie bisher.
- Nicht-Admins sehen die Mitglieder, aber keine Einladen-Gruppe (wie bei WhatsApp).
- App: `networks/CommunityMembers.kt` (Reihenfolge, Zahl, Suche), `data/MeshCommunities.members`/`addMembers`,
  `ui/communities/CommunityMembersUi.kt`; „Kontakte einladen“ öffnet die Auswahl wie „Mitglieder hinzufügen“ der
  Ankündigungsgruppe. Computer ab Stufe 50: „community“ `members`, `addMembers`, `inviteLink`, `memberChat` (DesktopCommunities.kt).
  Der bisherige Eintrag „Zur Community einladen“ steht seitdem unter „Mitglieder einladen“.

## Einladungen

Seit 2026-11-09 (DB 53, Computer ab Stufe 51, `Hello.FEATURE_COMMUNITY_INVITES = 1024`). Wer bei MeshUp „Kontakte einladen“
wählt, holt die Kontakte nicht mehr ohne Zutun in die Community: Jeder bekommt eine **Einladung**, die er annimmt oder ablehnt
(wie bei WhatsApp-Gruppen mit Privatsphäre-Einstellung). Code: `data/CommunityInvites.kt` (Senden, Empfang, Annehmen, Ablehnen,
Abgleich), `groups/CommunityInviteRules.kt` (reine Regeln), Tabelle `community_invites` (`data/db/CommunityTables.kt`),
Oberfläche `ui/communities/CommunityInvitesUi.kt`, Computer `desktop/DesktopCommunityInvites.kt`.

### Draht

| Was | Wie |
|---|---|
| Einladung (Admin → Kontakt) | `Payload.Message` im Einzelchat mit `communityInvite` = `CommunityInvitation {id, communityId, announcement, secret, until, state, members}` – trägt, was der Community-Link trägt (Community, Ankündigungsgruppe A, Einladungsgeheimnis von A; Admin = Absender), dazu den **signierten Stand von C mit Bild** (zum Anzeigen und als Nachweis) und die Mitgliederzahl von A laut Absender (unsigniert, „soweit bekannt“). `text` ist der Hinweis für ältere Versionen mit dem Community-Link („Ich lade dich in meine MeshUp-Community „…“ ein. Zum Beitreten den Link öffnen: meshup://community?…“) |
| Annehmen (Eingeladener → Einladender) | die gewohnte `JoinRequest` für A mit dem Geheimnis wie über den Link, dazu `invite` = ID der Einladung; der Einladende nimmt auf, wenn das Geheimnis stimmt **oder** die Einladung bei ihm noch offen ist (so auch nach „Link zurücksetzen“). Community-Stand und Bild kommen wie beim Link mit dem ersten Stand von A |
| Ablehnen (Eingeladener → Einladender) | `Payload.CommunityInviteAnswer {id, communityId, answer: DECLINED, at}` – beim Einladenden steht die Person dann mit „Abgelehnt“ in der Mitgliederliste |
| Zurückziehen (Einladender → Eingeladener) | `CommunityInviteAnswer` mit `REVOKED` – die Einladung verschwindet beim Eingeladenen |
| Abgleich der eigenen Geräte | Einladender: die Nachricht ohne Geheimnis und Stand als `Payload.Own` an den Eingeladenen (`chat`) – „Eingeladen“ und Aufnahme gehen damit auf jedem eigenen Gerät; Zurückziehen bzw. „Abgelehnt“ ausblenden als `CommunityInviteAnswer` `REVOKED`. Eingeladener: die Einladung erreicht alle seine Geräte wie jede Nachricht; angenommen bzw. abgelehnt geht als `CommunityInviteAnswer` (`ACCEPTED` bzw. `DECLINED`) an die anderen – dort ebenso „Beitritt angefragt“ bzw. weg. Kommt der Stand von A (Mitglied), ist die Einladung auf allen Geräten erledigt |

### Regeln (`CommunityInviteRules`)

- **Gültig** nur, wenn der Stand von C gültig signiert ist (Kette bis zum Gründer wie beim ersten Stand), zu `communityId` und
  `announcement` passt, den **Absender als Admin** nennt und – kennt das Gerät C schon – der Absender auch laut eigenem Stand
  Admin ist (abgesetzte Admins laden nicht mehr ein). Schon Mitglied: keine Einladung. Ungültiges fällt still weg.
- **Ablauf:** 30 Tage (`TTL_MS`), beim Empfänger ab Empfang (Restlaufzeit laut Absender, wie bei Bitten um den
  Live-Standort), beim Einladenden ab dem Senden. Abgelaufene verschwinden (Reiter, Mitgliederliste) und werden gelöscht.
- **Eine je Community:** Eine neuere Einladung in dieselbe Community ersetzt die ältere (auch von einem anderen Admin). Höchstens
  50 offene eingehende Einladungen (älteste fallen weg).
- **Antworten:** „abgelehnt“ zählt nur vom Eingeladenen einer eigenen Einladung, „zurückgezogen“ nur vom Einladenden einer
  eingehenden; von eigenen Geräten jede.
- **Aufnahme mit Einladung:** nur eine eigene, offene, nicht abgelaufene Einladung an genau diesen Anfragenden für genau diese
  Ankündigungsgruppe (`admits`); nie anonym.
- Wer schon Mitglied, in A gesperrt oder offen eingeladen ist, steht beim Einladen nicht zur Wahl; wer abgelehnt hat, schon.

### Oberfläche

- **Reiter „Communitys“** (App): oben die Gruppe „Einladungen“ – je Einladung eine Karte „Einladung zu {Community}“ mit Bild,
  „von {Name}“, Mitgliederzahl (falls bekannt), Beschreibung (bei Netzen das Kennzeichen des Netzes) und „Ablehnen“ /
  „Annehmen“. Angenommen: „Beitritt angefragt – wartet auf {Name}“, bis die Community da ist (bzw. der Admin ablehnt). Die
  Zahl offener Einladungen steht am Reiter.
- **Benachrichtigung** im neuen Kanal „Einladungen“ (Gruppe Nachrichten, mittlere Wichtigkeit – eine Anfrage, kein Chat):
  „Einladung zu {Community}“ – „{Name} lädt dich ein“ mit Bild und „Ablehnen“/„Annehmen“; Antippen öffnet den Reiter. Mit
  verborgenen Inhalten (App-Sperre) ohne Namen, Bild und Knöpfe.
- **Einladender:** „Kontakte einladen“ (Community-Seite) – ebenso „Mitglieder hinzufügen“ in der Gruppeninfo der
  Ankündigungen und „Zu Gruppe hinzufügen“ am Kontakt, wenn die Gruppe die Ankündigungsgruppe ist. In der Mitgliederliste
  stehen Eingeladene zuletzt mit „Eingeladen“ bzw. „Abgelehnt“; ihr Blatt bietet „Einladung zurückziehen“ bzw. „Aus der Liste
  entfernen“ (neben Nachricht und Info). Wer beitritt, steht dort als Mitglied.
- **Computer** (Stufe 51): dieselbe Karte oben in der Leiste „Communitys“ (Ereignis „communityInvites“), Zähler am Symbol,
  „Kontakte einladen“ und „Eingeladen“/„Abgelehnt“ samt Zurückziehen ([netze.md](netze.md#computer)).

### Ältere Versionen

| Version | Was sie sieht |
|---|---|
| ohne Einladungen (vor 1024) | eine Textnachricht des Admins mit dem Community-Link – mit Communitys (512) öffnet sie den Link wie jeden Community-Link und tritt so bei; ohne Communitys bleibt es ein Text. „Abgelehnt“ und „Zurückziehen“ erreichen sie nicht (der Text bleibt im Chat; der Link gilt, bis der Admin ihn zurücksetzt) |
| Admin ohne Einladungen | lädt wie bisher direkt ein (hinzufügen in A) |

Die App schickt die Einladung allen; ob ein Kontakt sie als Anfrage sieht, entscheidet seine Version (der Rückfall ist der
Text). Direkt hinzugefügt wird niemand mehr.

### Daten (DB 53)

Tabelle `community_invites` (Migration 52 → 53): `id` (Einladung bzw. bei Netzen die App-ID des Einladungs-Chats),
`communityId`, `outgoing`, `peerKey` (Einladender bzw. Eingeladener), `peerName`, `name`, `description`, `avatarPath` (Bild
unter der ID der Einladung), `members`, `announcement`, `secret`, `network`/`bridgeKey`/`remoteChatId`/`avatarUri` (Netz),
`state` (offen, angenommen, abgelehnt), `sentAt`, `until` (eigene Uhr, 0 = ohne Ablauf), `updatedAt`.

## Netz-Communitys: was das Netz kann (`communityCmds`)

Nicht jedes Netz kann alles (etwa Matrix-Spaces über die Matrix-Bridge). Die Bridge nennt daher optional in
`NetHello.networks[].caps` `communityCmds: [...]` – die Befehle, die das Netz grundsätzlich kann (`community_create`,
`create_group` mit parent, `community_link`, `community_unlink`, `community_groups`, `community_join`, `group_settings`,
`group_info`, `promote`, `demote`). Die Oberfläche (App und Computer) bietet nur an, was dort steht; **fehlt die Liste, gilt
alles außer `community_join`** (so verhält sich WhatsApp heute). `community_join` wird nur angeboten, wenn es in der Liste
steht – das ersetzt das bisherige `caps.communityJoin`. Antwortet ein einzelner Chat trotzdem mit `unsupported` (etwa ein
verbrückter Raum), zeigt die App „Geht bei diesem Netz nicht“ und bietet die Aktion für diesen Chat nicht mehr an. Der Computer
bekommt die Liste als `netCaps.communityCmds` (null = Standard) und rechnet gleich.

Seit Bridge-Link 1.26 (`communitymembers.v1`, `caps.communityMembers`) kommen `invite` und `community_invite_link` dazu – ohne
Liste kann sie ein Netz mit `communityMembers` (WhatsApp), ohne `communityMembers` keins (siehe
[communities.md](communities.md#feature-und-fähigkeiten)). Seit 1.29 `remove` (aus der Community entfernen): nur, wenn die Liste es
nennt (Matrix) – ohne Liste nie ([communities.md](communities.md#mitglieder-entfernen-bridge-link-129)).

## Grenzen

- **Fan-out:** Jede Nachricht geht einzeln verschlüsselt an jedes Mitglied – eine Ankündigung an N Mitglieder sind N Kopien.
  Deshalb höchstens **256 Mitglieder in der Ankündigungsgruppe** (weitere Beitritte: `JoinRejected` `FULL` = 3) und
  höchstens **50 Gruppen** je Community. Der Community-Stand passt damit sicher in einen Umschlag.
- Keine Server-Wahrheit: Was ein Gerät nicht weiß, kann es nicht prüfen. Ein Gruppen-Admin, der weder C noch A kennt, kann
  Beitrittsanfragen über die Community nicht annehmen; Namen und Mitgliederzahlen nicht beigetretener Gruppen sind so alt wie
  der letzte Stand von C.
- Ein Nachweis (Stand einer Gruppe, der einen nennt) bleibt gültig, auch wenn man inzwischen entfernt wurde – wer so in A kommt,
  kann dort nur lesen; Admins können ihn entfernen bzw. sperren.
- Anonyme Mitglieder (Pseudonyme) kommen nicht automatisch in A; anonym einer Community beitreten geht nicht.
- Bilder nicht beigetretener Gruppen: nur als kleines Vorschaubild (96 px), und nur, wenn ein Admin der Community das Bild der
  Gruppe kennt (er ist in ihr); höchstens 120 KiB Vorschaubilder je Stand, die übrigen kommen nur mit Hash (Platzhalter).
- Löschen ist endgültig und braucht keine Zustimmung der übrigen Admins (wie bei WhatsApp). Ältere Versionen (ohne Format 2)
  sehen die Community danach ohne Gruppen weiter; ihre Gruppen behalten bei ihnen die Community, bis ein Gruppen-Admin mit neuer
  Version einen neuen Stand schickt.
- **Einladungen:** Die Einladung trägt das Einladungsgeheimnis der Ankündigungsgruppe wie der Community-Link. Zurückziehen
  löscht sie beim Eingeladenen, macht ein dort schon ausgelesenes Geheimnis aber nicht ungültig – dafür „Link zurücksetzen“.
  Einladungen kann jeder Admin einer gültig signierten Community schicken, also auch Fremde mit dem eigenen Schlüssel (wie
  Kontaktanfragen); blockierte Kontakte erreichen einen nicht.

## Format 2 des Community-Stands

Seit DB 55 (Desktop-Stufe 53) trägt der Community-Stand wie Gruppenstände ein Format 2 mit zweiter Signatur:

    sig2  = XEdDSA(B bzw. ein Gerät von B, "MeshUp-community-state/2" ‖ body2)
    body2 = kanonisches CBOR {format: 2, …alle Felder von Format 1…, groups: [{groupId, name, admins, members, avatarHash}], dissolved}

- `sig` über Format 1 bleibt unverändert – ältere Versionen prüfen nur sie und überlesen die neuen Felder.
- Neue Versionen signieren immer beide; trägt ein Stand `dissolved`, einen `avatarHash` einer Gruppe oder `sig2`, muss auch `sig2`
  stimmen (`CommunityCodec.needsFormat2`, `GroupAuth.verifyCommunity`). Wer `dissolved` bzw. einen Hash wegnimmt oder tauscht,
  fällt durch.
- Code: `mesh/protocol/CommunityState.kt` (`body2`, `stateMessage2`, `signState2`), `groups/GroupAuth.kt`,
  `mesh/protocol/Payload.kt` (`CommunityUpdate.dissolved`, `CommunityGroupInfo.avatarHash`/`avatar`).

## Löschen

Admins von C können die Community **löschen** (auflösen) – „Community löschen“ unten auf ihrer Seite (App und Computer ab Stufe
53), mit Rückfrage, die erklärt, was passiert:

- Ein letzter Stand von C mit `dissolved: true` und ohne Gruppen (neue Version, Format 2) geht an alle Mitglieder von A und an die
  eigenen Geräte. **Endgültig:** Kennt ein Gerät C als aufgelöst, nimmt es keinen Stand mehr an – auch keinen neueren eines
  Admins und keinen von eigenen Geräten (`CommunityRules.decide`, `Known.dissolved`); Einladungen in C gelten nicht mehr
  (`CommunityInviteRules`), Beitrittsanfragen über C lehnt ein Admin ab (`NOT_IN_COMMUNITY`).
- **Ankündigungsgruppe A endet:** auf jedem Gerät, das den Stand übernimmt, inaktiv (niemand schreibt mehr, der Verlauf bleibt)
  mit dem Hinweis „{Name} hat die Community „…“ aufgelöst“; statt der Eingabe „Die Community wurde aufgelöst. Hier kann niemand
  mehr Nachrichten senden.“
- **Gruppen Gᵢ bleiben** als gewöhnliche Gruppen mit Mitgliedern und Verlauf: Ist das Gerät Admin einer Gᵢ, schickt es einen neuen
  Stand von Gᵢ ohne `communityId` (der Löschende gleich, andere Admins beim Empfang); sonst löst es Gᵢ nur bei sich. Ein später
  eintreffender Gruppenstand, der die aufgelöste C noch nennt, setzt sie nicht wieder (`IncomingHandler.communityOf`).
- **Mitglieder** sehen C im Reiter mit „Community wurde aufgelöst“; ihre Seite zeigt nur den Hinweis und „Aus der Liste entfernen“.
  Der Eintrag bleibt als **Grabstein** (`conversations.active = 0` bei type 4; entfernt: `archived = 1`), damit kein älterer Stand
  die Community zurückbringt.
- Offene Einladungen (ein- und ausgehend) zu C werden gelöscht.
- Computer: „community“ `dissolve` {chat} bzw. `dismiss` {chat}; Communitys in „chats“ mit `dissolved: true`.

## Mitglieder entfernen

Admins von C (die auch Admin von A sind) entfernen ein Mitglied aus der Community – im Blatt des Mitglieds „Aus Community
entfernen“ (App und Computer ab Stufe 53), mit Rückfrage:

- Es geht aus **A** (wie „Entfernen“ in einer Gruppe: neuer Stand von A, der Entfernte bekommt ihn auch) – damit ist es nicht mehr
  Mitglied der Community und sieht sie nicht mehr, außer es bleibt in einer Gruppe Gᵢ (dann steht C bei ihm weiter mit dieser
  Gruppe).
- **„Auch aus N Gruppen der Community entfernen“** (Standard an): aus allen Gᵢ, in denen ich Admin bin und es Mitglied ist
  (`MeshCommunities.removableGroups`). In anderen Gᵢ entscheiden deren Admins.
- **„Erneuten Beitritt sperren“**: in A gesperrt statt nur entfernt – es kommt weder über den Community-Link noch über eine Gruppe
  Gᵢ wieder in A (Beitrittsanfragen mit Nachweis lehnt der Admin mit `BANNED` ab).
- Nicht: das eigene Konto, Admins von C (vorher absetzen – wie bei WhatsApp), Eingeladene (dafür „Einladung zurückziehen“). Eine
  offene Einladung an das Mitglied wird zurückgezogen.
- Kein neues Protokoll: es sind gewöhnliche Gruppenstände von A bzw. Gᵢ. Code: `data/MeshCommunities.removeMember`,
  `ui/communities/CommunityRemovalUi.kt`; Computer „community“ `removeInfo` {chat, member} → {groups, ban} und `removeMember`
  {chat, member, groups?, ban?} → {removed}.

## Admins ernennen

Admins von C sind die Admins (Hauptidentitäten) der Ankündigungsgruppe A (`MeshCommunities.syncAdmins`). Im Blatt eines Mitglieds
bieten Admins deshalb „Zum Admin machen“ bzw. „Als Admin entfernen“ (App, Computer ab Stufe 58): Es ist `ChatRepository.setAdmin`
an A – ein gewöhnlicher, signierter Stand von A mit Ernennung –, danach zieht der Admin den Community-Stand mit den neuen Admins
nach (`groupChanged` → `syncAdmins` → neuer Stand an alle). Nicht: das eigene Konto, Eingeladene, anonyme Mitglieder. Regeln:
`networks.CommunityMembers.roleActions`; Oberfläche `ui/communities/CommunityRemovalUi.kt` (`rememberCommunityRoles`); Computer
„community“ `members` mit `roles` je Mitglied und `memberRole` {chat, member, admin} → {}.

**Moderatoren** (Format 4, [gruppen-moderatoren.md](gruppen-moderatoren.md)): Moderatoren von A stehen in der Mitgliederliste
der Community als „Moderator“, dürfen in A schreiben und normale Mitglieder aus der Community entfernen
(`MeshCommunities.canRemoveMembers`) – aber keine Rechte vergeben. „Zum Admin machen“ an einem Moderator macht ihn zum Admin
von A (und damit von C); die Moderator-Rolle entfällt dabei.

## Bilder der Gruppen

Mitglieder von C sehen auf der Seite der Community auch das Bild von Gruppen, in denen sie nicht sind:

- Ein Admin von C, der das Bild einer Gᵢ kennt (er ist in ihr), legt beim Aufnehmen bzw. Ändern der Gruppe ein **Vorschaubild**
  an (`MediaFiles.groupThumb`: mittig quadratisch, 96 px, JPEG bis 4 KiB) und nennt im Stand von C dessen Prüfsumme
  (`CommunityGroupInfo.avatarHash`, signiert in Format 2). Ändert sich das Bild von Gᵢ durch eine eigene Aktion, geht ein neuer
  Stand mit den Bildern hinaus.
- Die **Bytes** (`CommunityGroupInfo.avatar`) gehen wie das Bild der Community nur bei Änderung und an neue Mitglieder bzw. eigene
  Geräte mit – zusammen höchstens 120 KiB je Stand; was darüber liegt, kommt nur mit Hash (der Empfänger zeigt dann den
  Platzhalter, bis ein Stand mit Bild kommt). Der Empfänger nimmt Bytes nur, wenn sie zum signierten Hash passen.
- Gespeichert in `community_groups.avatarHash`/`avatarPath` (Migration 54 → 55), das Bild unter `cg_<Community>_<Gruppe>`.
  Die App zeigt es an nicht beigetretenen Gruppen (beigetretene haben ihr eigenes Bild); der Computer bekommt es als `avatarId` an
  „community“ `groups`.
- Netz-Communitys: [communities.md](communities.md#bilder-nicht-beigetretener-gruppen-bridge-link-129).

### Daten (DB 55)

Migration 54 → 55 (`MIGRATION_COMMUNITY_GAPS`, in sich geschlossen zum Umnummerieren): nur `community_groups.avatarHash` und
`avatarPath` (Text, null). Aufgelöst braucht keine Spalte (`conversations.active` = 0 bei type 4, aus dem Reiter genommen:
`archived` = 1).

