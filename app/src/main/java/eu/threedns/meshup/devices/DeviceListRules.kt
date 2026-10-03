package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.SignedDeviceList

/** Ein Gerät aus einer geprüften Liste (Schlüssel als Hex, wie überall in der App). */
data class ListedDevice(val key: String, val kind: Int, val flags: Int, val addedAt: Long) {
    val primary: Boolean get() = flags and eu.threedns.meshup.mesh.protocol.DeviceEntry.PRIMARY != 0

    /** Computer oder Handy/Tablet (unbekannte Arten zählen wie Handys). */
    val desktop: Boolean get() = kind == DeviceKind.DESKTOP
}

/** Eine geprüfte Geräteliste: Signatur und Aufbau stimmen. Ob sie gilt, entscheidet [DeviceListRules.decide]. */
class VerifiedDeviceList(
    val account: String,
    val version: Long,
    val issuedAt: Long,
    val devices: List<ListedDevice>,
    val revoked: List<String>,
    /** Unverändert, wie empfangen – zum Speichern und Weitergeben. */
    val signed: SignedDeviceList,
)

/**
 * Regeln für Gerätelisten (Mehrgeräte, Design „Signierte Geräteliste“) – reine Logik ohne Android:
 *
 *  - Die Signatur muss zum Konto A passen, Format 1, das Konto im Body ist A.
 *  - Höchstens 4 Handys/Tablets und 2 Computer, genau ein Hauptgerät, höchstens 32 Widerrufe.
 *  - Jedes Gerät außer A selbst hat seiner Aufnahme zugestimmt (proof, siehe DeviceEntry).
 *  - Eine höhere Version ersetzt die alte, eine niedrigere wird ignoriert; gleiche Version mit anderem
 *    Inhalt gilt nicht (die alte bleibt).
 *  - Widerrufene Schlüssel bleiben dauerhaft gesperrt – auch wenn sie später aus den letzten 32 fallen.
 *    Ein Gerät, das aus der Liste verschwindet, gilt als widerrufen. A selbst wird nie gesperrt.
 *  - Ein Geräteschlüssel gehört höchstens zu einem Konto: Was schon einem anderen gehört (Gerät,
 *    Widerruf oder selbst ein Konto), übernimmt die neue Liste nicht.
 */
object DeviceListRules {
    const val MAX_HANDHELD = 4
    const val MAX_DESKTOP = 2
    const val MAX_REVOKED = 32

    /**
     * Version einer Liste, mit der ein Gerät Hauptgerät wird, ohne die neueste Liste sicher zu kennen (Phase 8: „Hauptgerät
     * übernehmen“ aus dem Backup, Wiederherstellen eines Backups des Hauptgeräts): über [known] hinaus, mindestens die
     * Uhrzeit in Sekunden. Gewöhnliche Änderungen zählen +1 – so überholt die neue Liste auch Versionen, die das alte
     * Hauptgerät nach dem Backup noch signiert hat, und eine spätere Übernahme überholt eine frühere (Risiko R8).
     */
    fun takeoverVersion(known: Long, now: Long): Long = maxOf(known + 1, now / 1000)

    sealed interface Check {
        data class Valid(val list: VerifiedDeviceList) : Check
        data class Invalid(val reason: String) : Check
    }

    /** Signatur und Aufbau einer Liste, die für Konto [account] (Hex) gelten soll. */
    fun check(account: String, signed: SignedDeviceList): Check {
        val accountBytes = runCatching { account.hexToBytes() }.getOrNull()
        if (accountBytes == null || accountBytes.size != 32) return Check.Invalid("Konto ungültig")
        if (!DeviceListCodec.verifySignature(accountBytes, signed)) return Check.Invalid("Signatur passt nicht zum Konto")
        val body = DeviceListCodec.decodeBody(signed.body) ?: return Check.Invalid("Aufbau ungültig")
        if (body.format != DeviceListCodec.FORMAT) return Check.Invalid("Format ${body.format} unbekannt")
        if (!body.account.contentEquals(accountBytes)) return Check.Invalid("Liste eines anderen Kontos")
        if (body.version <= 0) return Check.Invalid("Version ${body.version}")
        if (body.devices.isEmpty()) return Check.Invalid("keine Geräte")
        if (body.devices.any { it.key.size != 32 } || body.revoked.any { it.size != 32 }) return Check.Invalid("Schlüssellänge")

        val devices = body.devices.map { ListedDevice(it.key.toHex(), it.kind, it.flags, it.addedAt) }
        val revoked = body.revoked.map { it.toHex() }
        val deviceKeys = devices.map { it.key }.toSet()
        if (deviceKeys.size != devices.size) return Check.Invalid("Gerät doppelt")
        if (revoked.toSet().size != revoked.size) return Check.Invalid("Widerruf doppelt")
        if (revoked.any { it in deviceKeys }) return Check.Invalid("Gerät zugleich widerrufen")
        if (account in revoked) return Check.Invalid("Konto widerrufen")
        if (revoked.size > MAX_REVOKED) return Check.Invalid("${revoked.size} Widerrufe")
        if (devices.count { it.primary } != 1) return Check.Invalid("nicht genau ein Hauptgerät")
        if (devices.count { it.desktop } > MAX_DESKTOP) return Check.Invalid("zu viele Computer")
        if (devices.count { !it.desktop } > MAX_HANDHELD) return Check.Invalid("zu viele Handys/Tablets")
        for (entry in body.devices) {
            if (entry.key.contentEquals(accountBytes)) continue
            if (!DeviceListCodec.verifyProof(entry.key, accountBytes, entry.proof)) {
                return Check.Invalid("Gerät ${entry.key.toHex().take(8)} ohne gültige Zustimmung")
            }
        }
        return Check.Valid(VerifiedDeviceList(account, body.version, body.issuedAt, devices, revoked, signed))
    }

    /** Was über Konto [current]?.account schon bekannt ist. */
    class Known(
        /** Zuletzt übernommene Liste dieses Kontos. */
        val current: VerifiedDeviceList?,
        /** Alle je für dieses Konto gesperrten Geräteschlüssel. */
        val revoked: Set<String>,
    )

    sealed interface Decision {
        /**
         * Übernehmen. [devices] = die wirksamen Geräte (ohne dauerhaft gesperrte und fremde), [newlyRevoked] =
         * ab jetzt gesperrt, [ignored] = in der Liste, aber nicht übernommen.
         */
        data class Accept(
            val list: VerifiedDeviceList,
            val devices: List<ListedDevice>,
            val newlyRevoked: Set<String>,
            val ignored: Set<String>,
        ) : Decision

        /** Diese Version ist schon bekannt. */
        data object Unchanged : Decision

        /** Älter als die bekannte – ignorieren. */
        data object Outdated : Decision

        /** Gilt nicht, die bisherige bleibt. */
        data class Conflict(val reason: String) : Decision
    }

    /**
     * Gilt [incoming] gegenüber dem bekannten Stand? [ownerOf] = welchem Konto ein Schlüssel schon gehört
     * (als Gerät oder Widerruf einer anderen Liste, oder weil er selbst ein bekanntes Konto ist), sonst null.
     */
    fun decide(incoming: VerifiedDeviceList, known: Known, ownerOf: (String) -> String?): Decision {
        val current = known.current
        if (current != null) {
            if (incoming.version < current.version) return Decision.Outdated
            if (incoming.version == current.version) {
                return if (incoming.signed.body.contentEquals(current.signed.body)) Decision.Unchanged
                else Decision.Conflict("Version ${incoming.version} mit anderem Inhalt")
            }
        }
        val account = incoming.account
        val listed = incoming.devices.map { it.key }.toSet()
        // Aus der Liste verschwunden heißt widerrufen – nur das Konto selbst nie.
        val dropped = current?.devices.orEmpty().map { it.key }.filter { it !in listed }
        fun foreign(key: String) = key != account && ownerOf(key).let { it != null && it != account }
        val blocked = known.revoked + incoming.revoked + dropped
        val devices = incoming.devices.filter { (it.key == account || it.key !in blocked) && !foreign(it.key) }
        if (devices.isEmpty()) return Decision.Conflict("kein wirksames Gerät")
        val newlyRevoked = (incoming.revoked + dropped).filter { it != account && it !in known.revoked && !foreign(it) }.toSet()
        val ignored = listed - devices.map { it.key }.toSet()
        return Decision.Accept(incoming, devices, newlyRevoked, ignored)
    }
}

/** An welche Geräte ein Inhalt für ein Konto geht (je Gerät ein eigener Umschlag). */
data class DeliveryTargets(val account: String, val keys: List<String>, val listVersion: Long) {
    /** Genau ein Umschlag an das Konto selbst, ohne Mehrgeräte-Hülle – wie vor den Mehrgeräten. */
    val single: Boolean get() = keys.size == 1 && keys[0] == account

    companion object {
        /** Ohne geprüfte Liste wie heute: ein Umschlag an das Konto. */
        fun single(account: String) = DeliveryTargets(account, listOf(account), 0)

        /**
         * Aus den wirksamen Geräten der geprüften Liste (Version [listVersion]): jedes Gerät einmal, das Konto
         * (D0 = A) zuerst. Ohne Geräte wie heute.
         */
        fun of(account: String, devices: List<ListedDevice>?, listVersion: Long): DeliveryTargets {
            val keys = devices.orEmpty().map { it.key }.distinct()
            if (keys.isEmpty()) return single(account)
            val ordered = keys.filter { it == account } + keys.filter { it != account }.sorted()
            return DeliveryTargets(account, ordered, listVersion)
        }
    }
}
