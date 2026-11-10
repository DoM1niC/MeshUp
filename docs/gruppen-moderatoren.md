# Moderatoren in MeshUp-Gruppen

Seit DB 56 ohne Migration (die Spalte `group_members.moderator` gab es schon für Matrix), Format 4 des Gruppenstands, Computer-Stufe
59. Nur in Gruppen mit signierter ID (UUID Version 8, `GroupStateCodec.isSignedId`) – ältere Gruppen kennen keine Moderatoren.

## Was Moderatoren dürfen

| Darf | Darf nicht |
|---|---|
| normale Mitglieder entfernen | Admins oder andere Moderatoren entfernen bzw. sperren, sich selbst entfernen |
| sperren und entsperren | Admins oder Moderatoren ernennen bzw. absetzen |
| Mitglieder aufnehmen (Kontakte, Beitrittsanfragen über ihren Einladungslink) | Name, Beschreibung, Bild, Banner ändern |
| fremde Nachrichten normaler Mitglieder für alle löschen | Einstellungen („Nur Admins senden“, Gruppenanrufe, Anpinnen, Community) |
| in Gruppen mit „Nur Admins senden“ schreiben (auch in Ankündigungen) | den Einladungslink zurücksetzen |

Admins ernennen Moderatoren im Blatt eines Mitglieds („Zum Moderator machen“ / „Als Moderator entfernen“). Wer Admin wird, verliert
die Rolle; Admins sind keine Moderatoren. Admins dürfen seit dieser Version ebenfalls fremde Nachrichten für alle löschen (jede).

## Format 4 des Gruppenstands

`Payload.GroupUpdate.moderators` (Liste der Schlüssel, neue Versionen schicken sie immer, auch leer; `null` = Stand einer älteren
Version – dann bleibt sie beim Empfänger, wie sie ist). Signiert mit einer vierten Signatur:

    sig4  = XEdDSA(Admin B bzw. Gerät von B, "MeshUp-group-state/4" ‖ body4)
    body4 = kanonisches CBOR {format: 4, …Felder von Format 3…, moderators (sortiert)}

`sig`, `sig2`, `sig3` bleiben – Versionen mit Format 1 bis 3 nehmen den Stand weiter an und überlesen `moderators` und `sig4`.
Aufbau (`GroupAuth.structureProblem`): Moderatoren sind Mitglieder, keine Admins, keiner doppelt. Code:
`mesh/protocol/GroupState.kt` (`body4`, `stateMessage4`), `groups/GroupAuth.kt`.

## Moderations-Aktion

Moderatoren setzen nie einen Gruppenstand. Sie schicken `Payload.GroupModeration` (`groupmod`):

    {groupId, base, version, remove[], ban[], unban[], add[], anonymous[], by, signer?, sig, lists, state?, invite?}
    sig = XEdDSA(Moderator M bzw. Gerät von M, "MeshUp-group-mod/1" ‖ CBOR {format: 1, groupId, base, version, by,
          remove, ban, unban, add, anonymous})   – alle Listen nach Schlüssel sortiert

Kein Etikett ist Anfang eines anderen. Jedes Gerät, das die Gruppe kennt, prüft (`groups/GroupModRules.kt`):

- zugestellt vom Moderator selbst (`by` = Absender), der laut eigenem Stand Moderator ist,
- Signatur gültig – M selbst oder ein Gerät, das eine mitgeschickte, von M signierte Geräteliste nennt (nicht widerrufen),
- `version` neuer als der eigene Stand, höchstens 24 h in der Zukunft,
- nur erlaubte Änderungen: entfernt bzw. gesperrt nur normale Mitglieder (nie Admins, Moderatoren, `by`), entsperrt nur
  Gesperrte, aufgenommen nur, wer noch nicht drin ist (Gesperrte nur zusammen mit dem Entsperren), `anonymous` nur unter den
  Aufgenommenen, höchstens 256 Einträge.

Übernommen werden nur Mitglieder und Sperren (mit „Mara hat Tom entfernt“ usw.); die Version des Stands wird `version`.

### Nachziehen durch Admins

Ein Admin-Gerät (Hauptgerät, Hauptidentität), das eine Aktion annimmt, setzt nach 3–15 s (zufällig, damit nicht alle Admins
zugleich senden) einen neuen, admin-signierten Stand mit dem Ergebnis – nur, wenn bis dahin kein neuerer kam
(`ChatRepository.republishModerated`). Nach Sperren gibt es dabei wie beim Admin selbst ein neues Einladungsgeheimnis. So bleibt
die Kette für neue Mitglieder intakt, und **ältere Versionen** (sie kennen `groupmod` nicht und verwerfen es still) holen auf,
sobald ein Admin-Gerät erreichbar ist.

### Neue Mitglieder

Wer aufgenommen wird, kennt die Gruppe noch nicht. Die Aktion an ihn trägt `state`: den zuletzt angenommenen, admin-signierten
Stand (`GroupTrust.adminState`, ohne Geheimnis; Bilder nur, wenn sie noch passen), der M als Moderator nennt. Der Neue prüft ihn mit
Kette bis zum Gründer (`GroupAuth.verify(chain = true)`), dann die Aktion gegen diesen Stand, und übernimmt Stand plus Aktion –
nur, wenn er selbst aufgenommen wird und er wie bei Admins aufgenommen werden darf (Kontakt bzw. Einstellung „Wer darf mich zu
Gruppen hinzufügen“) oder genau über den Link dieses Moderators angefragt hat. Ohne gemerkten Admin-Stand nimmt ein Moderator
keine Beitrittsanfragen an; Kontakte aufnehmen geht dann trotzdem, wirkt beim Neuen aber erst mit dem nächsten Admin-Stand.

### Einladungslink

Moderatoren bekommen das Einladungsgeheimnis wie Admins (`GroupUpdate.invite`, bzw. `GroupModeration.invite` an Moderatoren).
Ihr Link nennt sie selbst – Beitrittsanfragen darüber nehmen sie an (`IncomingHandler.decideJoin` → `acceptJoinAsModerator`),
auch anonyme. Zurücksetzen können nur Admins. Beitritt über die Community (ohne Link) entscheiden weiter die Admins.

## Löschen für alle

`Payload.Delete` wie für eigene Nachrichten. Empfänger (`IncomingHandler.onDelete`) nehmen fremde Nachrichten an, wenn der
Absender in der Gruppe Admin ist – bzw. Moderator (signierte Gruppe) und die Nachricht nicht von einem Admin oder Moderator stammt.
Ältere Versionen nehmen nur Löschungen eigener Nachrichten an.

## Reaktionen und Stimmen („Nur Admins senden“)

In Gruppen mit „Nur Admins senden“ gehen Reaktionen und Stimmen nur an die Admins; der Verfasser sammelt sie und verteilt Zähler
(`data/Tallies`). Moderatoren schreiben dort auch – deshalb geht eine Reaktion auf den Beitrag eines Moderators an die Admins **und**
an ihn (`Tallies.recipients`), er verteilt den Stand, und Empfänger nehmen den Stand von einem Admin oder Moderator an
(`IncomingHandler.onTally`).

## Communitys

In der Ankündigungsgruppe einer MeshUp-Community heißen Moderatoren auch in der Mitgliederliste der Community „Moderator“. Sie
entfernen normale Mitglieder aus der Community (`MeshCommunities.canRemoveMembers`/`removeMember` – aus den übrigen Gruppen nur dort,
wo sie Admin bzw. Moderator sind). Admins der Community bleiben die Admins der Ankündigungsgruppe.

## Mehrere Geräte

Im Abgleich (`devices/GroupSync`) steht ein Moderator als Eintrag `o` (ältere Versionen lesen ihn als normales Mitglied `m`).
Nach einer eigenen Moderations-Aktion bekommen die eigenen anderen Geräte den neuen Stand (`syncGroupToOwnDevices`).

## Computer (Stufe 59)

„chatInfo“ einer Gruppe: `moderator` (ich), `canModerators` (ich darf ernennen), je Mitglied `moderator`; „group“ `moderator`
`{chat, key, moderator}`, „group“ `ban`/`unban` `{chat, key}` (entfernen und sperren bzw. freigeben – Admins und Moderatoren,
dazu `banned: [{key, name}]` in „chatInfo“ nur für sie). Moderatoren nutzen „group“ `add`/`remove`/`ban`/`unban` (das Handy schickt
dann eine Moderations-Aktion), Löschen für
alle über `canRevoke` an fremden Nachrichten. MeshUp-Gruppen in „chats“: `selfModerator`, bei „Nur Admins senden“
`readOnly`/`writeNotice` (`moderators`, sobald es welche gibt). Ältere Handys: nichts davon (`phonecompat.js` `groupModerators`).

## Grenzen

- Konkurrierende Aktionen (Admin und Moderator zugleich): Es gilt die höhere Version – wie bei mehreren Admins.
- Uhrzeiten weit auseinander: Ein Admin-Stand mit älterer Version als eine angenommene Aktion wird bis zum nächsten Stand nicht
  angenommen.
- Ein Neuer, den ein Moderator aufnimmt, sieht Aktionen anderer Moderatoren seit dem letzten Admin-Stand erst mit dem nächsten.

Tests: `GroupFormat4Test`, `GroupModRulesTest`, `DesktopLevel59Test`; Computer `phonecompat.test.js`, `tools/mesh-community-e2e.js`.
