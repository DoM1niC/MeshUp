package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload

/**
 * Moderations-Aktionen in Gruppen mit signierter ID (docs/gruppen-moderatoren.md) – reine Regeln ohne Android.
 *
 * Moderatoren (Format 4, [Payload.GroupUpdate.moderators]) dürfen normale Mitglieder entfernen, sperren, entsperren und
 * aufnehmen – sonst nichts: keine Admins oder Moderatoren anfassen, nicht sich selbst, keinen Namen, kein Bild, keine
 * Einstellungen, keine Rechte. Sie schicken dafür keinen Gruppenstand, sondern eine eigene, signierte Aktion
 * ([Payload.GroupModeration]); jedes Gerät prüft sie gegen den eigenen, zuletzt angenommenen Stand ([Known]):
 *
 *  - zugestellt vom Moderator selbst ([Payload.GroupModeration.by] = Absender), der laut eigenem Stand Moderator ist,
 *  - Signatur gültig (GroupAuth.verifyModeration: er selbst bzw. ein Gerät mit seiner Geräteliste),
 *  - Version neuer als der eigene Stand (und nicht weit in der Zukunft),
 *  - nur erlaubte Änderungen ([problem]).
 *
 * Neue Mitglieder kennen die Gruppe noch nicht: Für sie gilt [Known.of] mit dem beigelegten, admin-signierten Stand
 * (GroupAuth.verify mit Kette bis zum Gründer, prüft der Aufrufer).
 */
object GroupModRules {
    /** Höchstens so viele Einträge (zusammen) je Aktion. */
    const val MAX_CHANGES = 256

    /** Was dieses Gerät über die Gruppe weiß (Schlüssel als Hex). */
    data class Known(
        val version: Long,
        val members: Set<String>,
        val admins: Set<String>,
        val moderators: Set<String>,
        val banned: Set<String>,
    ) {
        companion object {
            /** Aus einem (admin-signierten) Stand – für neue Mitglieder, die ihn mit der Aktion bekommen. */
            fun of(u: Payload.GroupUpdate): Known = Known(
                version = u.version,
                members = u.members.map { it.key.toHex() }.toSet(),
                admins = u.admins.map { it.toHex() }.toSet(),
                moderators = u.moderators.orEmpty().map { it.toHex() }.toSet(),
                banned = u.banned.map { it.key.toHex() }.toSet(),
            )
        }
    }

    /** Was sich mit der Aktion ändert (Hex): entfernt (auch durch Sperren), gesperrt (mit Namen), entsperrt, aufgenommen. */
    data class Changes(
        val removed: Set<String>,
        val banned: Map<String, String>,
        val unbanned: Set<String>,
        val added: Map<String, GroupMember>,
        /** Wer von [added] anonym beitritt. */
        val anonymous: Set<String> = emptySet(),
    ) {
        val isEmpty: Boolean get() = removed.isEmpty() && banned.isEmpty() && unbanned.isEmpty() && added.isEmpty()
    }

    sealed interface Decision {
        data class Accept(val changes: Changes) : Decision

        /** [suspicious] = gefälscht oder Regeln verletzt (nicht bloß zu spät bzw. noch nicht bekannt). */
        data class Reject(val reason: String, val suspicious: Boolean = false) : Decision
    }

    /** Prüft Aktion [m] von [senderKey] gegen [known] – samt Signatur ([isRevokedDevice] = hier widerrufene Geräte). */
    fun decide(m: Payload.GroupModeration, senderKey: String, known: Known, now: Long, isRevokedDevice: (String) -> Boolean = { false }): Decision {
        if (m.by.size != GroupStateCodec.KEY_SIZE) return Decision.Reject("Länge", suspicious = true)
        val by = m.by.toHex()
        if (by != senderKey) return Decision.Reject("nicht vom Moderator selbst zugestellt", suspicious = true)
        if (by !in known.moderators) return Decision.Reject("laut eigenem Stand kein Moderator")
        if (m.version <= known.version) return Decision.Reject("nicht neuer")
        if (m.version > now + GroupStateRules.MAX_VERSION_SKEW_MS) return Decision.Reject("Version in der Zukunft")
        val check = GroupAuth.verifyModeration(m, isRevokedDevice)
        if (check is GroupAuth.Check.Invalid) return Decision.Reject(check.reason, suspicious = true)
        problem(m, known)?.let { return Decision.Reject(it, suspicious = true) }
        return Decision.Accept(changesOf(m, known))
    }

    /** Antwort eines Admins auf die Rückfrage eines von einem Moderator Aufgenommenen ([Payload.JoinRequest.via]). */
    enum class Confirm {
        /** Bei mir Mitglied: den geltenden Stand schicken. */
        STATE,

        /** Gilt bei mir nicht und wird es auch nicht: absagen ([Payload.JoinRejected.NOT_CONFIRMED]). */
        DENY,

        /** Der Aufnehmende ist bei mir Moderator (bzw. Admin), die Aktion kam nur noch nicht an: nichts sagen. */
        WAIT,
    }

    /**
     * Was ein Admin mit dem Stand [known] einem Anfragenden [requester] sagt, den laut eigener Angabe [via] aufgenommen hat.
     * Der Neue kennt die Gruppe nur aus dem Stand, den der Moderator beilegte; war der längst abgesetzt, legt er einen alten,
     * gültig signierten Stand vor – das merkt nur, wer den geltenden kennt.
     */
    fun confirm(known: Known, requester: String, via: String): Confirm = when {
        requester in known.members -> Confirm.STATE
        requester in known.banned -> Confirm.DENY
        via in known.moderators || via in known.admins -> Confirm.WAIT
        else -> Confirm.DENY
    }

    /** Was an [m] gegenüber [known] nicht erlaubt ist; null = alles erlaubt. */
    fun problem(m: Payload.GroupModeration, known: Known): String? {
        val keys = m.remove + m.unban + m.ban.map { it.key } + m.add.map { it.key }
        // Zuerst die Menge: Alles Weitere vergleicht die Listen miteinander.
        if (keys.size > MAX_CHANGES || m.anonymous.size > MAX_CHANGES) return "zu viele Änderungen"
        if (m.anonymous.any { it.size != GroupStateCodec.KEY_SIZE }) return "Schlüssellänge"
        // Anonym nur, wer aufgenommen wird.
        if (m.anonymous.map { it.toHex() }.any { k -> m.add.none { it.key.toHex() == k } }) return "anonym ohne Aufnahme"
        if (keys.isEmpty()) return "leer"
        if (keys.any { it.size != GroupStateCodec.KEY_SIZE }) return "Schlüssellänge"
        val by = m.by.toHex()
        val remove = m.remove.map { it.toHex() }
        val ban = m.ban.map { it.key.toHex() }
        val unban = m.unban.map { it.toHex() }
        val add = m.add.map { it.key.toHex() }
        if (remove.toSet().size != remove.size || ban.toSet().size != ban.size || unban.toSet().size != unban.size || add.toSet().size != add.size) {
            return "doppelt"
        }
        val privileged = known.admins + known.moderators + by
        // Entfernen bzw. sperren: nur normale Mitglieder, nie Admins, Moderatoren oder sich selbst.
        if ((remove + ban).any { it in privileged }) return "Admin bzw. Moderator nicht entfernbar"
        if (remove.any { it !in known.members }) return "kein Mitglied"
        // Entsperren nur Gesperrte; nicht zugleich sperren.
        if (unban.any { it !in known.banned || it in ban }) return "nicht gesperrt"
        // Aufnehmen nur, wer weder Mitglied noch Admin/Moderator ist, nicht zugleich entfernt bzw. gesperrt – Gesperrte nur
        // zusammen mit Entsperren.
        if (add.any { it in known.members || it in privileged || it in remove || it in ban }) return "schon Mitglied"
        if (add.any { it in known.banned && it !in unban }) return "gesperrt"
        return null
    }

    /** Die Änderungen von [m] (schon geprüft) gegenüber [known]. */
    fun changesOf(m: Payload.GroupModeration, known: Known): Changes {
        val bannedNames = m.ban.associate { it.key.toHex() to it.name.take(NAME_MAX) }
        val removed = (m.remove.map { it.toHex() } + bannedNames.keys.filter { it in known.members }).toSet()
        return Changes(
            removed = removed,
            banned = bannedNames,
            unbanned = m.unban.map { it.toHex() }.toSet(),
            added = m.add.associateBy { it.key.toHex() },
            anonymous = m.anonymous.map { it.toHex() }.toSet(),
        )
    }

    /**
     * Stand [u] mit den Änderungen [c] und Version [version] – für die eigene Ansicht (Mitglieder, Sperren), nicht zum
     * Weitergeben: Die Signatur gilt danach nicht mehr ([Payload.GroupUpdate.auth] bleibt nur als Vertrauensdaten).
     */
    fun applied(u: Payload.GroupUpdate, c: Changes, version: Long): Payload.GroupUpdate {
        val members = u.members.filter { it.key.toHex() !in c.removed } + c.added.values.filter { a -> u.members.none { it.key.contentEquals(a.key) } }
        val banned = u.banned.filter { it.key.toHex() !in c.unbanned && it.key.toHex() !in c.banned } +
            c.banned.map { (key, name) -> GroupMember(key.hexToBytes(), name) }
        return u.copy(
            members = members,
            banned = banned,
            anonymous = u.anonymous.filter { it.toHex() !in c.removed } + c.anonymous.filter { k -> u.anonymous.none { it.toHex() == k } }.map { it.hexToBytes() },
            version = version,
        )
    }

    private const val NAME_MAX = 64
}
