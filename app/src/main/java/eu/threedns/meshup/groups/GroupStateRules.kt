package eu.threedns.meshup.groups

import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload

/**
 * Wann ein Gerät einen Gruppenstand übernimmt (data.IncomingHandler.onGroupUpdate) – reine Logik ohne Android.
 *
 * Wie bisher: Absender (Umschlag, also nachweislich er) ist im Stand Admin, die Version ist höher als die bekannte, nicht weit
 * in der Zukunft; wer die Gruppe kennt, nimmt Stände nur von einem Admin seines Stands; den ersten Stand nach einer
 * Beitrittsanfrage nur vom Admin aus dem Link, eine unbekannte Gruppe nur mit eigener Mitgliedschaft und von jemandem, der
 * einen hinzufügen darf. Eigene Geräte (Abgleich) gelten ohne diese Prüfungen, nur die Version zählt.
 *
 * Neu für Gruppen mit signierter ID (GroupStateCodec.isSignedId): Jeder Stand braucht eine gültige Signatur seines Admins,
 * der ihn auch selbst zugestellt hat; der erste Stand außerdem eine Kette von Ernennungen bis zum Gründer der ID
 * ([GroupAuth.verify]). Unsignierte Stände gelten dort nie – auch nicht von älteren Versionen.
 *
 * Widerspruch: Schickt jemand, der laut eigenem Stand kein Admin ist, einen neueren Stand, in dem er Admin ist, und der Admin,
 * von dem der eigene Stand kam ([Known.lastBy]), ist darin keiner (in signierten Gruppen mit gültiger Kette), so behaupten
 * zwei Seiten einander ausschließende Gruppen – ein gefälschter erster Stand bei einem Neuling oder ein abgesetzter Admin, der
 * weitermacht. Übernommen wird nichts, aber einmal je Absender gewarnt ([Decision.Reject.conflict]).
 */
object GroupStateRules {
    /** Versionen weit in der Zukunft würden alle späteren Stände blockieren. */
    const val MAX_VERSION_SKEW_MS = 24 * 3600_000L

    /** Was dieses Gerät über die Gruppe weiß. Schlüssel als Hex. */
    data class Known(
        /** groupVersion; ≤ 0 = Platzhalter einer eigenen Beitrittsanfrage (bzw. abgelehnt). */
        val version: Long,
        /** Admins laut eigenem Stand. */
        val admins: Set<String>,
        /** Platzhalter: der Admin aus dem Einladungslink (peerKey), nur er liefert den ersten Stand. */
        val linkAdmin: String? = null,
        val lastBy: String? = null,
        val warned: Set<String> = emptySet(),
    ) {
        val placeholder: Boolean get() = version <= 0
    }

    sealed interface Decision {
        /** Übernehmen; [first] = erster Stand dieses Geräts (unbekannte Gruppe oder Platzhalter). */
        data class Accept(val first: Boolean) : Decision

        /**
         * Nicht übernehmen. [suspicious] = Signatur oder Nachweis stimmt nicht (gehört ins Log), [conflict] = widersprüchlicher
         * Stand, vor dem gewarnt werden soll. [chained] = signiert und mit gültiger Kette bis zum Gründer, nur nicht von einem Admin
         * des eigenen Stands: Seine Ernennungen taugen trotzdem für die eigenen Admins – etwa wenn der letzte Admin vor dem Gehen
         * alle zu Admins gemacht hat, sein Weggang aber zuerst ankam (dann sind sie es hier schon, nur ohne Ernennung).
         */
        data class Reject(
            val reason: String,
            val suspicious: Boolean = false,
            val conflict: Boolean = false,
            val chained: Boolean = false,
        ) : Decision
    }

    /**
     * Stand [u] von [senderKey] (Konto bzw. Pseudonym, aus dem Umschlag) für die eigene Identität [self]. [known] = null, wenn
     * die Gruppe hier unbekannt ist; [own] = von einem eigenen Gerät; [mayAdd] = [senderKey] darf einen in Gruppen aufnehmen
     * (nur für unbekannte Gruppen gefragt); [isRevokedDevice] = hier als widerrufen bekannte Geräteschlüssel.
     */
    fun decide(
        u: Payload.GroupUpdate,
        senderKey: String,
        self: String,
        known: Known?,
        own: Boolean,
        mayAdd: Boolean,
        now: Long,
        isRevokedDevice: (String) -> Boolean = { false },
    ): Decision {
        if (!GroupInvite.isValidGroupId(u.groupId)) return Decision.Reject("Gruppen-ID")
        if (u.version > now + MAX_VERSION_SKEW_MS) return Decision.Reject("Version in der Zukunft")
        val admins = u.admins.filter { it.size == GroupStateCodec.KEY_SIZE }.map { it.toHex() }.toSet()
        val members = u.members.filter { it.key.size == GroupStateCodec.KEY_SIZE }.map { it.key.toHex() }.toSet()
        if (senderKey !in admins) return Decision.Reject("Absender ist im Stand kein Admin")
        val first = known == null || known.placeholder
        if (own) {
            if (known != null && u.version <= known.version) return Decision.Reject("nicht neuer")
            if (known == null && self !in members) return Decision.Reject("nicht Mitglied")
            return Decision.Accept(first)
        }
        val signed = GroupStateCodec.isSignedId(u.groupId)
        if (signed) {
            when (val check = GroupAuth.verify(u, chain = first, isRevokedDevice = isRevokedDevice)) {
                is GroupAuth.Check.Invalid -> return Decision.Reject(check.reason, suspicious = true)
                is GroupAuth.Check.Valid -> if (check.by != senderKey) return Decision.Reject("nicht vom Admin selbst zugestellt", suspicious = true)
            }
        }
        if (known != null) {
            if (known.placeholder && known.linkAdmin != null && known.linkAdmin != senderKey) return Decision.Reject("nicht der Admin aus dem Link")
            if (!known.placeholder && senderKey !in known.admins) {
                val chained = signed && GroupAuth.verify(u, chain = true, isRevokedDevice = isRevokedDevice) is GroupAuth.Check.Valid
                val conflict = conflicting(u, senderKey, known, admins, signed, chained)
                return Decision.Reject("laut eigenem Stand kein Admin", conflict = conflict, chained = chained)
            }
            if (u.version <= known.version) return Decision.Reject("nicht neuer")
        } else if (self !in members) {
            return Decision.Reject("nicht Mitglied")
        } else if (!mayAdd) {
            return Decision.Reject("darf nicht hinzufügen")
        }
        return Decision.Accept(first)
    }

    /**
     * Schließen sich [u] (von [senderKey], Admins [admins]) und der eigene Stand aus? Nur bei neuerer Version – ältere Stände
     * eines inzwischen abgesetzten Admins kommen im Mesh oft verspätet und sind kein Widerspruch.
     */
    private fun conflicting(u: Payload.GroupUpdate, senderKey: String, known: Known, admins: Set<String>, signed: Boolean, chained: Boolean): Boolean {
        if (u.version <= known.version || senderKey in known.warned) return false
        val last = known.lastBy ?: return false
        if (last == senderKey || last in admins) return false
        return !signed || chained
    }
}
