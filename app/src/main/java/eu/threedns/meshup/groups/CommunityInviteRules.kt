package eu.threedns.meshup.groups

import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.CommunityInviteEntity
import eu.threedns.meshup.data.db.CommunityInviteState
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.CommunityInvitation
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload

/**
 * Einladungen zu Communitys (docs/communities-meshup.md „Einladungen“) – reine Regeln ohne Android: wann eine eingehende
 * MeshUp-Einladung gilt ([check]), wie lange ([localUntil], [TTL_MS]), was der Reiter zeigt ([shown]), welche Antworten gelten
 * ([answerApplies]) und wann der Einladende eine Beitrittsanfrage aus einer Einladung aufnimmt ([admits]).
 */
object CommunityInviteRules {
    /** So lange gilt eine Einladung (beim Empfänger ab Empfang, beim Einladenden ab dem Senden). */
    const val TTL_MS = 30L * 24 * 3600_000

    /** Höchstens so viele offene eingehende Einladungen hält ein Gerät (älteste fallen weg) – gegen Spam von Admins. */
    const val MAX_INCOMING = 50

    /** Höchstens so viele Kontakte auf einmal einladen (wie die Grenze der Ankündigungsgruppe). */
    const val MAX_PER_SEND = CommunityRules.MAX_MEMBERS

    private val INVITE_ID = Regex("^[A-Za-z0-9-]{1,64}$")

    fun isValidId(id: String): Boolean = INVITE_ID.matches(id)

    sealed interface Check {
        data object Valid : Check

        data class Invalid(val reason: String) : Check
    }

    /**
     * Eingehende Einladung [i] von [sender] (Konto, Hex): gültig, wenn sie den Link vollständig trägt, ihr Community-Stand gültig
     * signiert ist (Kette bis zum Gründer) und [sender] darin Admin ist. Kennt das Gerät die Community schon ([known]), muss
     * [sender] auch laut eigenem Stand Admin sein (abgesetzte Admins laden nicht mehr ein); ist man schon Mitglied ([member]),
     * gilt sie nicht.
     */
    fun check(
        i: CommunityInvitation,
        sender: String,
        known: CommunityRules.Known?,
        member: Boolean,
        now: Long,
        isRevokedDevice: (String) -> Boolean = { false },
    ): Check {
        if (!isValidId(i.id)) return Check.Invalid("ID")
        if (!CommunityCodec.isValidId(i.communityId)) return Check.Invalid("Community-ID")
        if (!GroupStateCodec.isSignedId(i.announcement) || !GroupInvite.isValidGroupId(i.announcement) || i.announcement == i.communityId) {
            return Check.Invalid("Ankündigungsgruppe")
        }
        if (i.secret?.size != 16) return Check.Invalid("Geheimnis")
        val state = i.state ?: return Check.Invalid("ohne Stand")
        if (state.communityId != i.communityId || state.announcement != i.announcement) return Check.Invalid("Stand passt nicht")
        if (state.version > now + GroupStateRules.MAX_VERSION_SKEW_MS) return Check.Invalid("Version in der Zukunft")
        if (GroupAuth.verifyCommunity(state, chain = true, isRevokedDevice = isRevokedDevice) !is GroupAuth.Check.Valid) return Check.Invalid("Signatur")
        if (state.admins.none { it.key.toHex() == sender }) return Check.Invalid("Absender kein Admin")
        if (known != null && sender !in known.admins) return Check.Invalid("laut eigenem Stand kein Admin")
        // Aufgelöst (hier bekannt bzw. laut Stand der Einladung): Einer aufgelösten Community tritt niemand mehr bei.
        if (known?.dissolved == true || state.dissolved) return Check.Invalid("aufgelöst")
        if (member) return Check.Invalid("schon Mitglied")
        return Check.Valid
    }

    /**
     * Ende einer eingehenden Einladung in der eigenen Uhr: die Restlaufzeit laut Absender ([until] − [sentAt], höchstens
     * [TTL_MS]) ab Empfang – wie bei Bitten um den Live-Standort, damit falsch gehende Uhren nicht stören.
     */
    fun localUntil(until: Long, sentAt: Long, now: Long): Long = now + (until - sentAt).coerceIn(0, TTL_MS)

    /** Gilt die Einladung [row] noch (offen bzw. angenommen und nicht abgelaufen; Netz-Einladungen laufen nicht ab)? */
    fun alive(row: CommunityInviteEntity, now: Long): Boolean = row.until <= 0 || row.until > now

    /** Offen und nicht abgelaufen? */
    fun open(row: CommunityInviteEntity, now: Long): Boolean = row.state == CommunityInviteState.OPEN && alive(row, now)

    /**
     * Was oben im Reiter „Communitys“ steht: eingehende Einladungen, offen bzw. angenommen (Beitritt läuft), nicht abgelaufen –
     * je Community höchstens eine (die neueste), neueste zuerst.
     */
    fun shown(rows: List<CommunityInviteEntity>, now: Long): List<CommunityInviteEntity> =
        rows.filter { !it.outgoing && it.state != CommunityInviteState.DECLINED && alive(it, now) }
            .sortedByDescending { it.sentAt }
            .distinctBy { it.communityId }

    /**
     * „Eingeladen“ bzw. „Abgelehnt“ in der Mitgliederliste der Community: ausgehende, nicht abgelaufene Einladungen, je Person
     * die neueste – ohne die, die inzwischen Mitglied sind ([members]).
     */
    fun pending(rows: List<CommunityInviteEntity>, members: Set<String>, now: Long): List<CommunityInviteEntity> =
        rows.filter { it.outgoing && it.state != CommunityInviteState.ACCEPTED && alive(it, now) && it.peerKey !in members }
            .sortedByDescending { it.sentAt }
            .distinctBy { it.peerKey }

    /**
     * Gilt die Antwort [answer] von [sender] für die Einladung [row]? Von den eigenen Geräten ([own]) jede; sonst „abgelehnt“ nur
     * vom Eingeladenen einer eigenen Einladung, „zurückgezogen“ nur vom Einladenden einer eingehenden. Netz-Einladungen nie.
     */
    fun answerApplies(row: CommunityInviteEntity, sender: String, answer: Int, own: Boolean): Boolean {
        if (row.network != null) return false
        if (own) return answer == Payload.CommunityInviteAnswer.ACCEPTED || answer == Payload.CommunityInviteAnswer.DECLINED ||
            answer == Payload.CommunityInviteAnswer.REVOKED
        return when (answer) {
            Payload.CommunityInviteAnswer.DECLINED -> row.outgoing && row.peerKey == sender
            Payload.CommunityInviteAnswer.REVOKED -> !row.outgoing && row.peerKey == sender
            else -> false
        }
    }

    /**
     * Nimmt der Einladende die Beitrittsanfrage von [requester] für die Ankündigungsgruppe [groupId] mit der Einladung [row] auf,
     * auch wenn das Geheimnis nicht mehr stimmt? Nur eine eigene, offene, nicht abgelaufene Einladung an genau ihn für diese
     * Gruppe.
     */
    fun admits(row: CommunityInviteEntity?, groupId: String, requester: String, now: Long): Boolean =
        row != null && row.outgoing && row.network == null && row.peerKey == requester && row.announcement == groupId && open(row, now)

    /**
     * Wen „Mitglieder einladen“ anbietet: gespeicherte, nicht blockierte Kontakte ([contacts], Schlüssel), die weder in der
     * Ankündigungsgruppe ([members]) noch dort gesperrt ([banned]) noch offen eingeladen sind ([invited]) – nie ich selbst.
     */
    fun candidates(contacts: List<String>, members: Set<String>, banned: Set<String>, invited: Set<String>, mine: (String) -> Boolean): List<String> =
        contacts.filter { it !in members && it !in banned && it !in invited && !mine(it) }.distinct()
}
