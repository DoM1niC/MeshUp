# MeshUp-Communitys (ohne Server, ohne Bridge)

Plan und Vertrag für Communitys im MeshUp-Gruppenprotokoll – wie die WhatsApp-Communities über die Bridge
([communities.md](communities.md)), nur ohne Gateway: eine Community ist ein **signierter Stand** wie eine Gruppe, ihre
Mitglieder sind die Mitglieder ihrer **Ankündigungsgruppe** (einer gewöhnlichen MeshUp-Gruppe, in der nur Admins senden).
Stand 2026-11-08: DB 50 (Migration 49 → 50), Desktop-Stufe 47, Fähigkeit `Hello.FEATURE_COMMUNITIES = 512`.

Code: `mesh/protocol/GroupState.kt` (Format 2 des Gruppenstands), `mesh/protocol/CommunityState.kt` (Community-Stand),
`groups/GroupAuth.kt` (Prüfen und Signieren für beide), `groups/CommunityRules.kt` (wann ein Gerät einen Community-Stand
übernimmt, Beitritt über die Community), `data/MeshCommunities.kt` (Anlegen, Gruppen, Einladen, Verlassen),
`data/IncomingHandler.kt` (Empfang), `contact/CommunityInvite.kt` (Link), Oberfläche `ui/communities/` (dieselben Bausteine wie
die WhatsApp-Communities), Computer `desktop/DesktopCommunities.kt` und `desktop/src/renderer/communities.js`.

**Inhalt:** [Überblick](#überblick) · [Format 2 des Gruppenstands](#format-2-des-gruppenstands) ·
[Community-Stand](#community-stand) · [Abläufe](#abläufe) · [„Nur Admins senden“](#nur-admins-senden) ·
[Mehrere Geräte](#mehrere-geräte) · [Ältere Versionen](#ältere-versionen) · [Daten](#daten-db-50) ·
[Computer](#computer-stufe-47) · [Mitglieder](#mitglieder) · [Grenzen](#grenzen)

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

## Community-Stand

`Payload.CommunityUpdate` (Typ `community`):

| Feld | Bedeutung |
|---|---|
| `communityId` | UUID Version 8 aus SHA-256(`MeshUp-community-id/1` ‖ Gründer ‖ 16 Byte Zufall) – bindet den Gründer wie eine Gruppen-ID |
| `name`, `description` | höchstens 64 bzw. 2048 Zeichen |
| `admins` | Admins der Community (Schlüssel und Name) |
| `announcement` | ID der Ankündigungsgruppe A |
| `groups` | verknüpfte Gruppen (ohne A): `{groupId, name, admins, members}` – so sehen Mitglieder auch Gruppen, in denen sie nicht sind, und wissen, an wen eine Beitrittsanfrage geht |
| `avatarHash`, `avatar` | Bild wie bei Gruppen: Prüfsumme immer, Bytes nur bei Änderung und an neue Mitglieder |
| `version` | wie bei Gruppen: `max(jetzt, alt + 1)`, höchstens 24 h in der Zukunft |
| `auth` | `GroupAuthInfo` wie bei Gruppen: Signatur `sig` des Admins B über `"MeshUp-community-state/1" ‖ body`, Ernennungen `"MeshUp-community-admin/1" ‖ ID ‖ admin ‖ X` bis zum Gründer, Gerätelisten für Zweitgeräte |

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
  Gruppe bleibt als gewöhnliche Gruppe bestehen, ihre Mitglieder bleiben in A.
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
| mit Communitys (512) | alles |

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

## Mitglieder

Seit 2026-11-09 (mit Bridge-Link 1.26 `communitymembers.v1` für Netz-Communitys, [communities.md](communities.md#mitglieder-sehen-und-einladen-communitymembersv1);
Computer ab Stufe 50). Kein neues Protokoll: Die Mitglieder einer MeshUp-Community **sind** die Mitglieder ihrer
Ankündigungsgruppe A.

- **Sehen**: Die Community-Seite zeigt die Gruppe „Mitglieder“ mit der Zahl (Mitglieder von A laut eigenem Stand) und den ersten
  fünf – ich zuerst, dann die Admins (= Admins von A und C, Kennzeichen „Admin“), dann nach Namen; „Alle ansehen“ öffnet die
  Liste mit Suche. Antippen wie in der Gruppeninfo von A (Profil, Nachricht; anonyme Mitglieder nur mit Namen). Moderatoren gibt
  es bei MeshUp nicht. Wer nur in einer Gruppe Gᵢ ist und (noch) nicht in A, zählt nicht mit.
- **Einladen** (Admins von C):
  - „Kontakte hinzufügen“: MeshUp-Kontakte auswählen (ohne die, die schon in A bzw. dort gesperrt sind) – sie kommen als
    Mitglieder in A (`addMembers` als Admin von A, Stand von A mit beigelegtem Stand von C, wie beim Hinzufügen in einer Gruppe).
    Höchstens bis zur Grenze von A (256); was darüber ginge, fällt still weg (wie beim Hinzufügen in A selbst).
  - „Einladungslink“: der vorhandene Community-Link mit QR-Code ([Einladen](#einladen)), „Link zurücksetzen“ wie bisher.
- Nicht-Admins sehen die Mitglieder, aber keine Einladen-Gruppe (wie bei WhatsApp).
- App: `networks/CommunityMembers.kt` (Reihenfolge, Zahl, Suche), `data/MeshCommunities.members`/`addMembers`,
  `ui/communities/CommunityMembersUi.kt`; „Kontakte hinzufügen“ öffnet die Auswahl wie „Mitglieder hinzufügen“ der
  Ankündigungsgruppe. Computer ab Stufe 50: „community“ `members`, `addMembers`, `inviteLink`, `memberChat` (DesktopCommunities.kt).
  Der bisherige Eintrag „Zur Community einladen“ steht seitdem unter „Mitglieder einladen“.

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
[communities.md](communities.md#feature-und-fähigkeiten)).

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
- Bilder nicht beigetretener Gruppen zeigt die App nicht (nur Name und Mitgliederzahl).
- Community löschen gibt es nicht – verlassen alle, ist sie weg.
