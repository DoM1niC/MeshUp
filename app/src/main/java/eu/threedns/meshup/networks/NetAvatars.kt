package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.ExtContactEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

/**
 * Profilbilder an Teilnehmern und Absendern – auch in Gruppen eines anderen Netzes (WhatsApp über die Bridge). Ohne
 * Android, damit es sich testen lässt.
 *
 * Kontakte im Netz („Ghosts“) liegen in ext_contacts, nicht bei den MeshUp-Kontakten. Ihr Bild holt die App erst, wenn es
 * zu sehen ist (Networks.ensureAvatar): Networks.onGhost lädt es gleich nur für Einzelchats – sonst kosteten große Gruppen
 * Hunderte Abrufe über die Bridge.
 */
object NetAvatars {
    /** Höchstens so viele IDs je Abfrage (ältere SQLite-Versionen erlauben nur 999 Variablen; Gruppen haben bis zu 1024). */
    const val QUERY_CHUNK = 500

    /** Kontakte im Netz unter [keys] (Mitglieder, Absender): ohne MeshUp-Schlüssel, jeder einmal, in fester Reihenfolge. */
    fun netIds(keys: Iterable<String>): List<String> = keys.filter { NetIds.isExternal(it) }.distinct().sorted()

    /** Netz-Gruppe (Chat über eine Bridge ohne Gegenüber)? Dort zeigt der Verlauf wie in Gruppen das Bild jedes Absenders. */
    fun isNetGroup(type: Int?, peerKey: String?): Boolean = type == ConversationType.NETWORK && peerKey == null

    /** Muss das Bild von [contact] geholt werden – hat er eins im Netz, aber (noch) keine Datei hier ([exists])? */
    fun missing(contact: ExtContactEntity, exists: (String) -> Boolean): Boolean {
        if (contact.avatar?.startsWith("mxc://") != true) return false
        val path = contact.avatarPath ?: return true
        return !exists(path)
    }

    /**
     * Bild eines Teilnehmers bzw. Absenders: bei sich selbst ([mine]) das eigene Profilbild [myAvatar] (in anonymen Gruppen
     * null), sonst das des MeshUp-Kontakts ([contact], Pfad) und ohne eins das des Kontakts im Netz ([ext]) – so finden
     * Gruppeninfo und Verlauf auch die Bilder reiner Mitglieder einer WhatsApp-Gruppe, die keinen Einzelchat haben.
     */
    fun pictureOf(mine: Boolean, myAvatar: String?, contact: String?, ext: ExtContactEntity?): String? =
        if (mine) myAvatar else contact ?: ext?.avatarPath

    /**
     * Bild je Schlüssel: MeshUp-Kontakte aus [contacts] (Schlüssel → Pfad), Kontakte im Netz aus [ext]. Hat ein Schlüssel
     * beides, gilt das MeshUp-Bild, solange es eins gibt ([pictureOf]).
     */
    fun merge(contacts: Map<String, String?>, ext: Map<String, ExtContactEntity>): Map<String, String?> {
        if (ext.isEmpty()) return contacts
        val out = HashMap<String, String?>(contacts.size + ext.size)
        for (key in contacts.keys + ext.keys) out[key] = pictureOf(false, null, contacts[key], ext[key])
        return out
    }

    /**
     * Bilder der Teilnehmer einer Netz-Gruppe ([members], Schlüssel → Pfad; Gruppeninfo in der App und am Computer): die der
     * Kontakte im Netz aus [ext], bei sich selbst ([isMine]) das eigene [myAvatar].
     */
    fun memberPictures(members: List<String>, isMine: (String) -> Boolean, myAvatar: String?, ext: Map<String, ExtContactEntity>): Map<String, String?> =
        members.associateWith { pictureOf(isMine(it), myAvatar, null, ext[it]) }

    /**
     * Bilder an den Absendern eingegangener Nachrichten in einer Gruppe bzw. Netz-Gruppe ([senders]; Verlauf am Computer):
     * MeshUp-Kontakte aus [contacts], Kontakte im Netz aus [ext] ([pictureOf]) – nur die, die eins haben.
     */
    fun senderPictures(senders: Iterable<String>, contacts: Map<String, String?>, ext: Map<String, ExtContactEntity>): Map<String, String> {
        val out = HashMap<String, String>()
        for (key in senders) pictureOf(false, null, contacts[key], ext[key])?.let { out[key] = it }
        return out
    }

    /**
     * Bild des Absenders gleich beim Eintreffen einer Nachricht holen ([Networks.ensureAvatar]) – nur für die Benachrichtigung:
     * Den offenen Verlauf versorgt der Chat selbst. Also nur in Netz-Gruppen ([group]; Einzelchats holen das Bild des
     * Gegenübers schon mit seinem NetGhost), nicht für eigene Nachrichten ([fromMe]), nicht still ([quiet]: Nachladen älterer
     * Nachrichten bzw. laut Bridge nicht benachrichtigen) und nicht in stummen Chats ([muted]) – dort benachrichtigt der
     * Notifier nie. Archivierte Chats im Netz benachrichtigen dagegen weiter (MeshUp kennt kein Archiv), dort also schon.
     */
    fun fetchOnArrival(group: Boolean, fromMe: Boolean, quiet: Boolean, muted: Boolean): Boolean = group && !fromMe && !quiet && !muted

    /**
     * Bilder an den Absendern im Verlauf: in MeshUp- und Netz-Gruppen je Mitglied ([members], siehe [merge]), sonst das des
     * Gegenübers ([peerKey], [peerAvatar]).
     */
    fun senderAvatars(type: Int?, peerKey: String?, members: Map<String, String?>, peerAvatar: String?): Map<String, String?> =
        if (type == ConversationType.GROUP || isNetGroup(type, peerKey)) members else mapOf((peerKey ?: "") to peerAvatar)

    /** Kontakte im Netz zu [ids], laufend – in Stücken von [QUERY_CHUNK] abgefragt ([query], etwa NetDao.observeExtContactsIn). */
    fun observe(ids: List<String>, query: (List<String>) -> Flow<List<ExtContactEntity>>): Flow<List<ExtContactEntity>> =
        if (ids.isEmpty()) flowOf(emptyList()) else combine(ids.chunked(QUERY_CHUNK).map(query)) { parts -> parts.flatMap { it } }
}
