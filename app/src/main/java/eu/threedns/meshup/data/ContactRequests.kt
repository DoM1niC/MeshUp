package eu.threedns.meshup.data

import eu.threedns.meshup.R
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.networks.NetIds

/**
 * Kontaktanfrage aus einer Gruppe heraus: Wer in einer MeshUp-Gruppe ein Mitglied antippt (Erwähnung, Bild am Absender), das
 * kein gespeicherter Kontakt ist, bekommt statt gleich der Kontakt-Info ein Blatt mit „Kontaktanfrage senden“, „Nachricht
 * schreiben“ und „Kontakt-Info“ – am Computer eine Karte mit denselben Aktionen (Funktionsstufe 32). Die Anfrage ist die
 * gewohnte Vorstellung (ChatRepository.addContact → Outbox.introduce, Payload.Profile mit intro), dazu die Gruppe als Herkunft
 * ([viaGroup], Payload.Profile.viaGroup).
 *
 * Regeln ([offer]) – nie angeboten bei:
 *  - mir selbst (Konto, eigene Geräte, eigene Pseudonyme),
 *  - anonymen Mitgliedern (ihr Schlüssel ist ein Pseudonym und wird nie zum Kontakt),
 *  - Gruppen, in denen ich selbst als Pseudonym auftrete (Conversation.selfKey): Die Anfrage käme von meinem Konto und
 *    verknüpfte es mit dem Pseudonym,
 *  - Netz-Gruppen und Kontakten im Netz (x:-IDs über eine Bridge – keine MeshUp-Nutzer),
 *  - gespeicherten Kontakten und Blockierten (dort wie bisher die Kontakt-Info).
 *
 * Beim Empfänger ([introText]) steht dann „Anna hat dich über die Gruppe „Familie“ als Kontakt hinzugefügt“ – der Name der
 * Gruppe aus der eigenen Datenbank, und nur, wenn er die Gruppe kennt (unter seinem Konto, nicht als Pseudonym) und der Absender
 * dort benanntes Mitglied ist ([groupTitle]); sonst der bisherige Text.
 *
 * Rein und ohne Android, damit es sich testen lässt.
 */
object ContactRequests {
    /**
     * Statt der Kontakt-Info erst „Kontaktanfrage senden“ anbieten? [member] = das angetippte Mitglied der Gruppe [conv],
     * [contact] = sein Kontakt hier (null = unbekannt), [mine] = eine eigene Identität (siehe Klassenkommentar).
     */
    fun offer(conv: ConversationEntity?, member: GroupMemberEntity?, contact: ContactEntity?, mine: Boolean): Boolean =
        viaGroup(conv) != null && member != null && member.groupId == conv?.id && !member.anonymous &&
            NetIds.isKey(member.memberKey) && !mine && contact?.saved != true && contact?.blocked != true

    /**
     * Herkunft für die Vorstellung (Payload.Profile.viaGroup): die ID der MeshUp-Gruppe [conv], in der ich unter meinem Konto
     * auftrete – sonst null (Einzelchat, Netz-Gruppe, Pseudonym).
     */
    fun viaGroup(conv: ConversationEntity?): String? =
        conv?.takeIf { it.type == ConversationType.GROUP && it.selfKey == null && GroupInvite.isValidGroupId(it.id) }?.id

    /**
     * Empfänger: Name der Gruppe [viaGroup] aus der Vorstellung von [senderKey] – nur, wenn ich sie kenne ([group], unter
     * meinem Konto) und er dort benanntes Mitglied ist ([members]); sonst null (dann der bisherige Text).
     */
    fun groupTitle(viaGroup: String?, group: ConversationEntity?, members: List<GroupMemberEntity>, senderKey: String): String? {
        if (viaGroup == null || group == null || group.id != viaGroup || viaGroup(group) == null) return null
        if (members.none { it.groupId == viaGroup && it.memberKey == senderKey && !it.anonymous }) return null
        return group.title?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Hinweis im neuen Chat beim Empfänger einer Kontaktanfrage von [name]: über die Gruppe [groupTitle] (siehe [groupTitle]),
     * über das Verzeichnis ([viaDirectory]) bzw. ohne Herkunft.
     */
    fun introText(name: String, groupTitle: String?, viaDirectory: Boolean, texts: TextSource = AppTexts): String = when {
        groupTitle != null -> texts.get(R.string.data_sys_contact_added_you_via_group, name, groupTitle)
        viaDirectory -> texts.get(R.string.discovery_sys_found_you, name)
        else -> texts.get(R.string.data_sys_contact_added_you, name)
    }
}
