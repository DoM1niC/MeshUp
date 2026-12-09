package eu.threedns.meshup.groups

import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload

/**
 * MeshUp-Communitys (docs/communities-meshup.md) – reine Regeln ohne Android: wann ein Gerät einen Community-Stand übernimmt
 * ([decide]), ob ein Admin eine Beitrittsanfrage über die Community annimmt ([join]) und wann eine Gruppennachricht in einer
 * Gruppe mit „nur Admins senden“ gilt ([mayPost]).
 */
object CommunityRules {
    /** Höchstens so viele Mitglieder in der Ankündigungsgruppe: Jede Ankündigung geht einzeln an jedes (Fan-out). */
    const val MAX_MEMBERS = 256

    /** Was dieses Gerät über die Community weiß. Schlüssel als Hex; [dissolved] = hier schon aufgelöst (endgültig). */
    data class Known(val version: Long, val admins: Set<String>, val dissolved: Boolean = false)

    /**
     * Stand [c] für die eigene Identität. [known] = null, wenn die Community hier unbekannt ist; [own] = von einem eigenen Gerät
     * (nur die Version zählt); [welcome] = eine unbekannte Community darf kommen – man ist Mitglied ihrer Ankündigungsgruppe bzw.
     * wartet dort auf Aufnahme, oder der Stand lag einem eben übernommenen Gruppenstand bei, der dieselbe Community nennt. Wer
     * zustellt, ist egal: Es zählt die Signatur eines Admins (beim ersten Stand mit Kette bis zum Gründer). Ist die Community hier
     * schon aufgelöst ([Known.dissolved]), gilt kein Stand mehr.
     */
    fun decide(
        c: Payload.CommunityUpdate,
        known: Known?,
        own: Boolean,
        welcome: Boolean,
        now: Long,
        isRevokedDevice: (String) -> Boolean = { false },
    ): GroupStateRules.Decision {
        if (!CommunityCodec.isValidId(c.communityId)) return GroupStateRules.Decision.Reject("Community-ID")
        if (!GroupInvite.isValidGroupId(c.announcement)) return GroupStateRules.Decision.Reject("Ankündigungsgruppe")
        if (c.version > now + GroupStateRules.MAX_VERSION_SKEW_MS) return GroupStateRules.Decision.Reject("Version in der Zukunft")
        // Aufgelöst bleibt aufgelöst: Kein späterer Stand (auch nicht von einem eigenen Gerät) holt die Community zurück.
        if (known?.dissolved == true) return GroupStateRules.Decision.Reject("aufgelöst")
        val first = known == null
        if (own) {
            if (known != null && c.version <= known.version) return GroupStateRules.Decision.Reject("nicht neuer")
            return GroupStateRules.Decision.Accept(first)
        }
        val by = when (val check = GroupAuth.verifyCommunity(c, chain = first, isRevokedDevice = isRevokedDevice)) {
            is GroupAuth.Check.Invalid -> return GroupStateRules.Decision.Reject(check.reason, suspicious = true)
            is GroupAuth.Check.Valid -> check.by
        }
        if (known != null) {
            if (by !in known.admins) {
                val chained = GroupAuth.verifyCommunity(c, chain = true, isRevokedDevice = isRevokedDevice) is GroupAuth.Check.Valid
                return GroupStateRules.Decision.Reject("laut eigenem Stand kein Admin", chained = chained)
            }
            if (c.version <= known.version) return GroupStateRules.Decision.Reject("nicht neuer")
        } else if (!welcome) {
            return GroupStateRules.Decision.Reject("nicht Mitglied")
        }
        return GroupStateRules.Decision.Accept(first)
    }

    /**
     * Passt die Ankündigungsgruppe, die ein Community-Stand nennt, zu dem, was dieses Gerät über genau diese Gruppe weiß
     * ([isGroup] = eine Gruppe, [version] = ihr Stand, [parentId] = ihre Community laut ihrem eigenen, signierten Stand)? Eine
     * Gruppe mit Stand muss die Community selbst nennen; ein Platzhalter (Beitritt angefragt bzw. abgelehnt, [version] ≤ 0) darf
     * noch ohne sein. Sonst könnte jeder, der eine Community anlegt, eine fremde Gruppe zu deren Ankündigungsgruppe erklären –
     * und sie mit „aufgelöst“ bei allen beenden, die darin sind. Für Gruppen, die es hier nicht gibt, fragt der Aufrufer nicht.
     */
    fun announcementFits(communityId: String, isGroup: Boolean, version: Long, parentId: String?): Boolean =
        isGroup && (parentId == communityId || (version <= 0L && parentId == null))

    // ---------------------------------------------------------------- Nur Admins senden

    /**
     * Darf [senderIsAdmin] in einer Gruppe mit [announce] diese Art Inhalt schicken? Nachrichten nur Admins; Reaktionen und
     * Umfrage-Stimmen alle (wie bei WhatsApp).
     */
    fun mayPost(announce: Boolean, senderIsAdmin: Boolean): Boolean = !announce || senderIsAdmin

    // ---------------------------------------------------------------- Beitritt über die Community

    /** Was ein Admin über die Community weiß, an deren Gruppe [targetId] eine Anfrage geht. */
    data class JoinContext(
        /** Gruppe, der beigetreten werden soll (ich bin dort Admin). */
        val targetId: String,
        /** Community laut signiertem Stand der Gruppe ([Payload.GroupUpdate.communityId], parentId); null = keine. */
        val targetCommunity: String?,
        /** Community-ID, Ankündigungsgruppe und Gruppen laut eigenem Stand der Community; null = hier unbekannt. */
        val community: String?,
        val announcement: String?,
        val groups: Set<String>,
        /** Mitglieder der nachweisenden Gruppen laut eigenen Ständen (Hex) – Ankündigungsgruppe bzw. verknüpfte Gruppen. */
        val localMembers: Set<String>,
        /**
         * Stand der nachweisenden Gruppen, die dieses Gerät selbst kennt (ID → Version): Ein Nachweis, der nicht neuer ist,
         * sagt nichts, was hier nicht schon bekannt wäre – wer dort inzwischen entfernt wurde, legte sonst einen alten Stand vor.
         */
        val localVersions: Map<String, Long> = emptyMap(),
        val banned: Boolean,
        /** Mitglieder der Zielgruppe jetzt (für [MAX_MEMBERS] in der Ankündigungsgruppe). */
        val memberCount: Int,
    )

    sealed interface Join {
        data object Accept : Join

        /** Ablehnen mit [reason] (Payload.JoinRejected) bzw. [silent] ohne Antwort (kaputte Anfrage). */
        data class Reject(val reason: Int, val why: String, val silent: Boolean = false) : Join
    }

    /**
     * Beitrittsanfrage [r] von [requester] über die Community ([Payload.JoinRequest.community], leeres Geheimnis): Zur
     * Ankündigungsgruppe weist eine verknüpfte Gruppe nach, zu einer verknüpften Gruppe die Ankündigungsgruppe – laut eigenem
     * Stand ([JoinContext.localMembers]) oder mit [Payload.JoinRequest.proof] (gültig signiert, Kette bis zum Gründer, Format 2 mit
     * derselben Community, nennt den Anfragenden). Die Zielgruppe muss selbst die Community nennen, die Community muss hier
     * bekannt sein und (für eine verknüpfte Gruppe) sie aufführen.
     */
    fun join(r: Payload.JoinRequest, requester: String, ctx: JoinContext, isRevokedDevice: (String) -> Boolean = { false }): Join {
        val community = r.community ?: return Join.Reject(Payload.JoinRejected.INVALID_LINK, "ohne Community", silent = true)
        if (ctx.community == null || ctx.community != community || ctx.announcement == null) {
            return Join.Reject(Payload.JoinRejected.NOT_IN_COMMUNITY, "Community hier unbekannt")
        }
        if (ctx.targetCommunity != community) return Join.Reject(Payload.JoinRejected.NOT_IN_COMMUNITY, "Gruppe gehört nicht zur Community")
        if (r.anonymous) return Join.Reject(Payload.JoinRejected.NOT_IN_COMMUNITY, "anonym über die Community")
        val toAnnouncement = ctx.targetId == ctx.announcement
        if (!toAnnouncement && ctx.targetId !in ctx.groups) return Join.Reject(Payload.JoinRejected.NOT_IN_COMMUNITY, "Gruppe nicht in der Community")
        if (ctx.banned) return Join.Reject(Payload.JoinRejected.BANNED, "gesperrt")
        if (toAnnouncement && ctx.memberCount >= MAX_MEMBERS) return Join.Reject(Payload.JoinRejected.FULL, "voll")
        if (requester in ctx.localMembers) return Join.Accept
        val sources = if (toAnnouncement) ctx.groups else setOf(ctx.announcement)
        return if (proves(r.proof, requester, sources, community, isRevokedDevice, ctx.localVersions)) Join.Accept else Join.Reject(Payload.JoinRejected.NOT_IN_COMMUNITY, "kein Nachweis")
    }

    /**
     * Weist [proof] nach, dass [requester] Mitglied einer der Gruppen [groupIds] ist, die zur Community [communityId] gehören?
     * Nur signierte Stände mit Format 2 (sonst wäre die Community nicht mitsigniert) und Kette bis zum Gründer der Gruppe.
     * Kennt dieses Gerät die Gruppe selbst ([knownVersions], ID → Version des eigenen Stands), zählt nur ein neuerer Stand: Wer
     * laut eigenem Stand nicht (mehr) Mitglied ist, weist es nicht mit einem alten nach.
     */
    fun proves(
        proof: Payload.GroupUpdate?,
        requester: String,
        groupIds: Set<String>,
        communityId: String,
        isRevokedDevice: (String) -> Boolean = { false },
        knownVersions: Map<String, Long> = emptyMap(),
    ): Boolean {
        if (proof == null || proof.groupId !in groupIds || proof.communityId != communityId) return false
        knownVersions[proof.groupId]?.let { known -> if (proof.version <= known) return false }
        if (!GroupStateCodec.isSignedId(proof.groupId) || proof.auth?.sig2 == null) return false
        if (GroupAuth.verify(proof, chain = true, isRevokedDevice = isRevokedDevice) !is GroupAuth.Check.Valid) return false
        return proof.members.any { it.key.toHex() == requester } && proof.anonymous.none { it.toHex() == requester }
    }

    /** Ein Gruppenstand als Nachweis: ohne Einladungsgeheimnis, Bilder und beigelegten Community-Stand. */
    fun proofOf(u: Payload.GroupUpdate): Payload.GroupUpdate = u.copy(invite = null, avatar = null, banner = null, community = null)
}
