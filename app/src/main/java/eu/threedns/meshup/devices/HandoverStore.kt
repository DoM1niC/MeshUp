package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Was mit dem Hauptgerät wechselt und nicht in der Kopplung steckt: das Verzeichnis (eintragen darf nur das Hauptgerät). */
@Serializable
data class HandoverExtras(
    val discoverable: Boolean = true,
    val discoveryPhone: String? = null,
    val discoveryEmail: String? = null,
    val discoveryPhoneId: String? = null,
    val discoveryEmailId: String? = null,
    val discoveryNodes: Set<String> = emptySet(),
    /** Namen der eigenen Geräte, wie das bisherige Hauptgerät sie kennt (Schlüssel vor der Übertragung). */
    val names: Map<String, String> = emptyMap(),
)

/** Identitätsdateien wechseln (data.IdentityStore) – beim Start, bevor irgendetwas die Schlüssel liest. */
interface RoleFiles {
    /** Hauptgerät werden: [sealedAccount] (versiegelter Kontoschlüssel) als identity.bin, device.bin weg. */
    fun switchToPrimary(sealedAccount: ByteArray)

    /** Zweitgerät werden: device.bin mit [account] und dem versiegelten Geräteschlüssel [sealedDevice], identity.bin weg. */
    fun switchToSecondary(account: ByteArray, sealedDevice: ByteArray)
}

/**
 * Was Übertragung, Übernahme und „ersetzt“ übersteht (Mehrgeräte Phase 8): kleine JSON-Dateien in no_backup/handover –
 * nie im Backup, beim Zurücksetzen weg, beim Wiederherstellen geleert. Private Schlüssel stehen darin nur mit dem
 * Android-Keystore dieses Geräts versiegelt ([seal]).
 *
 * - `out.json` – bisheriges Hauptgerät: Versuch, Ziel, Stand ([Handover.OldPhase]), neue Liste, frischer Geräteschlüssel.
 * - `in.json` – Zielgerät: Kopie des Kontoschlüssels und der neuen Liste, bis das bisherige Hauptgerät bestätigt.
 * - `takeover.json` – Zweitgerät übernimmt: Kontoschlüssel, Grundlage der neuen Liste, bisheriger Geräteschlüssel.
 * - `reissue.json` – nach dem Wiederherstellen eines Backups des Hauptgeräts ist eine neue Liste fällig.
 * - `replaced.json` – dieses Hauptgerät wurde ersetzt (es verbindet sich nicht mehr).
 *
 * Den Wechsel der Identitätsdateien macht [applyIdentity] beim Start; was danach mit Liste und Einstellungen geschieht,
 * devices.HandoverManager.
 */
class HandoverStore(
    private val dir: File,
    private val seal: (ByteArray) -> ByteArray,
    private val unseal: (ByteArray) -> ByteArray,
) {
    /** Bisheriges Hauptgerät. */
    @Serializable
    data class Outgoing(
        val id: String,
        /** Konto A (öffentlich). */
        val account: String,
        val target: String,
        val targetName: String = "",
        val phase: Handover.OldPhase,
        val listBody: String,
        val listSig: String,
        val version: Long,
        /** Frischer Geräteschlüssel D′ dieses Geräts (öffentlich) und versiegelt der private Teil. */
        val newKey: String,
        val newSealed: String,
        val at: Long,
        /** Push-Adresse des neuen Hauptgeräts (aus STAGED). */
        val push: String? = null,
        /** Beim Start: Identität ist gewechselt bzw. Liste und Einstellungen sind übernommen. */
        val switched: Boolean = false,
        val applied: Boolean = false,
    ) {
        fun list() = SignedDeviceList(listBody.hexToBytes(), listSig.hexToBytes())
    }

    /** Zielgerät. */
    @Serializable
    data class Incoming(
        val id: String,
        /** Bisheriges Hauptgerät (A) und sein frischer Geräteschlüssel D′ aus der neuen Liste. */
        val from: String,
        val fromName: String = "",
        val newKey: String,
        /** Bisheriger Geräteschlüssel dieses Geräts (fällt mit der Übernahme weg). */
        val previous: String,
        val listBody: String,
        val listSig: String,
        val version: Long,
        val accountSealed: String,
        val extra: String? = null,
        val push: String? = null,
        val at: Long,
        val committed: Boolean = false,
        val switched: Boolean = false,
    ) {
        fun list() = SignedDeviceList(listBody.hexToBytes(), listSig.hexToBytes())
    }

    /** Zweitgerät übernimmt (aus einem Backup oder einer unbestätigten Übertragung). */
    @Serializable
    data class Takeover(
        val account: String,
        val accountSealed: String,
        val previous: String?,
        val baseBody: String? = null,
        val baseSig: String? = null,
        val at: Long,
        val switched: Boolean = false,
    ) {
        fun base() = if (baseBody != null && baseSig != null) SignedDeviceList(baseBody.hexToBytes(), baseSig.hexToBytes()) else null
    }

    /**
     * Nach dem Wiederherstellen: [previous] = Geräteschlüssel dieses Handys davor, falls es Zweitgerät desselben Kontos war;
     * [moved] = das Konto kam per Umzug vom alten Handy (MoveManager), das sich schon zurücksetzt.
     */
    @Serializable
    data class Reissue(val previous: String? = null, val moved: Boolean = false)

    /** Ersetzt durch Liste [version] (von wem auch immer überbracht, von A signiert). */
    @Serializable
    data class Replaced(val version: Long, val at: Long)

    private val json = Json { ignoreUnknownKeys = true }

    private val outFile get() = File(dir, "out.json")
    private val inFile get() = File(dir, "in.json")
    private val takeoverFile get() = File(dir, "takeover.json")
    private val reissueFile get() = File(dir, REISSUE_FILE)
    private val replacedFile get() = File(dir, "replaced.json")

    fun outgoing(): Outgoing? = read(outFile, Outgoing.serializer())
    fun saveOutgoing(o: Outgoing) = write(outFile, Outgoing.serializer(), o)
    fun dropOutgoing() = outFile.delete()

    fun incoming(): Incoming? = read(inFile, Incoming.serializer())
    fun saveIncoming(i: Incoming) = write(inFile, Incoming.serializer(), i)
    fun dropIncoming() = inFile.delete()

    fun takeover(): Takeover? = read(takeoverFile, Takeover.serializer())
    fun saveTakeover(t: Takeover) = write(takeoverFile, Takeover.serializer(), t)
    fun dropTakeover() = takeoverFile.delete()

    fun reissue(): Reissue? = read(reissueFile, Reissue.serializer())
    fun saveReissue(r: Reissue) = write(reissueFile, Reissue.serializer(), r)
    fun dropReissue() = reissueFile.delete()

    fun replaced(): Replaced? = read(replacedFile, Replaced.serializer())
    fun saveReplaced(r: Replaced) = write(replacedFile, Replaced.serializer(), r)
    fun dropReplaced() = replacedFile.delete()

    /** Privaten Schlüssel versiegeln (als Hex für die Dateien). */
    fun sealKey(privateKey: ByteArray): String = seal(privateKey).toHex()

    /** Versiegelten Schlüssel öffnen – null, wenn der Keystore ihn nicht mehr öffnet. */
    fun unsealKey(sealed: String): ByteArray? = runCatching { unseal(sealed.hexToBytes()) }.getOrNull()

    /**
     * Beim Start, bevor jemand die Schlüssel liest: festgehaltene Rollenwechsel ausführen – Übernahme und abgeschlossene
     * Übertragung an dieses Gerät (wird Hauptgerät), abgeschlossene Übertragung von diesem Gerät (wird Zweitgerät). Jeder
     * Schritt lässt sich wiederholen, bricht der Start mittendrin ab. true = die Rolle hat gewechselt.
     */
    fun applyIdentity(files: RoleFiles): Boolean {
        var changed = false
        takeover()?.takeIf { !it.switched }?.let {
            files.switchToPrimary(it.accountSealed.hexToBytes())
            saveTakeover(it.copy(switched = true))
            changed = true
        }
        incoming()?.takeIf { it.committed && !it.switched }?.let {
            files.switchToPrimary(it.accountSealed.hexToBytes())
            saveIncoming(it.copy(switched = true))
            changed = true
        }
        outgoing()?.takeIf { it.phase == Handover.OldPhase.COMMITTED && !it.switched }?.let {
            files.switchToSecondary(it.account.hexToBytes(), it.newSealed.hexToBytes())
            saveOutgoing(it.copy(switched = true))
            changed = true
        }
        return changed
    }

    /** Alles vergessen (etwa nach dem Wiederherstellen eines Backups – nichts davon gilt dann noch). */
    fun clear() {
        dir.deleteRecursively()
    }

    private fun <T> read(file: File, serializer: KSerializer<T>): T? =
        if (!file.exists()) null else runCatching { json.decodeFromString(serializer, file.readText()) }.getOrNull()

    /** Atomar: erst eine Kopie schreiben und auf die Platte zwingen, dann umbenennen. */
    private fun <T> write(file: File, serializer: KSerializer<T>, value: T) {
        dir.mkdirs()
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use {
            it.write(json.encodeToString(serializer, value).toByteArray())
            it.fd.sync()
        }
        if (!tmp.renameTo(file)) throw IOException("${file.name} nicht geschrieben")
    }

    companion object {
        /** Ordner in no_backup (nicht im Backup, nicht in der Kopplungsdatei). */
        const val DIR = "handover"

        /** Neue Liste nach dem Wiederherstellen fällig (legt AccountBackup.applyPending hierher). */
        const val REISSUE_FILE = "reissue.json"
    }
}
