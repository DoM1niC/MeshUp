package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceListBody

/**
 * Hauptgerät übertragen, übernehmen und ersetzt werden (Mehrgeräte Phase 8) – die Regeln ohne Android.
 *
 * **Wer A als Geräteschlüssel hat.** Das Hauptgerät benutzt den Kontoschlüssel A auch für seine Verbindungen (D0 = A):
 * Ältere Gegenüber, die Brücke, Push und das Verzeichnis sprechen mit A. Deshalb übernimmt ein neues Hauptgerät A in
 * *beiden* Rollen – sein bisheriger Geräteschlüssel fällt weg (aus der Liste verschwunden heißt widerrufen), und das
 * bisherige Hauptgerät bekommt einen frischen Geräteschlüssel und bleibt als Zweitgerät. Für Kontakte, Gruppen, die
 * Sicherheitsnummer und andere Zweitgeräte ändert sich nichts: Hauptgerät ist weiter „A“, nur auf einem anderen Handy.
 *
 * **Übertragen** ([transferBody], Ablauf in [HandoverPrimary]/[HandoverTarget]): Das Hauptgerät signiert die neue Liste
 * Version + 1 und gibt A samt Liste über eine direkte, verschlüsselte Verbindung weiter. Entschieden ist die Übertragung,
 * sobald das bisherige Hauptgerät die Bestätigung STAGED bekommen und das festgehalten hat ([OldPhase.COMMITTED]) – vorher
 * bleibt es Hauptgerät, danach ist es Zweitgerät. Jeder Abbruch dazwischen klärt sich beim nächsten Verbinden
 * ([oldReply], [newReply]) oder über die Liste selbst: Den frischen Schlüssel des bisherigen Hauptgeräts nennt nur die neue
 * Liste ([confirmsTransfer]).
 *
 * **Übernehmen** ([becomePrimaryBody]): Ein Zweitgerät holt A aus einem Backup des Hauptgeräts (oder aus einer
 * unbestätigten Übertragung) und signiert eine Liste mit [DeviceListRules.takeoverVersion]. Ebenso ein Gerät, auf dem ein
 * Backup des Hauptgeräts wiederhergestellt wurde. Ein früheres Hauptgerät, das danach eine höhere Liste sieht, die es nicht
 * selbst signiert hat, ist ersetzt.
 */
object Handover {
    /** Kennung eines Übertragungsversuchs (PairMessage.sid). */
    const val ID_SIZE = 16

    /**
     * Neue Liste beim Übertragen. [current] = die aktuelle Liste des Hauptgeräts A; [target] = das Zweitgerät, das Hauptgerät
     * wird (sein Schlüssel fällt weg, es übernimmt A); [newKey]/[newProof] = frischer Schlüssel des bisherigen Hauptgeräts mit
     * dessen Zustimmung. Art und „hinzugefügt am“ bleiben beim jeweiligen Handy; [knownRevoked] = bisherige Widerrufe, die
     * neuesten zuerst. null = passt nicht (A ist nicht Hauptgerät, [target] kein Zweitgerät, [newKey] schon vergeben).
     */
    fun transferBody(
        current: DeviceListBody,
        target: ByteArray,
        newKey: ByteArray,
        newProof: ByteArray,
        now: Long,
        knownRevoked: List<ByteArray> = emptyList(),
    ): DeviceListBody? {
        val account = current.account
        val primary = current.devices.firstOrNull { it.key.contentEquals(account) && it.primary } ?: return null
        val moving = current.devices.firstOrNull { it.key.contentEquals(target) && !it.primary } ?: return null
        if (target.contentEquals(account) || newKey.contentEquals(account) || newKey.contentEquals(target)) return null
        if (current.devices.any { it.key.contentEquals(newKey) } || current.revoked.any { it.contentEquals(newKey) }) return null
        val others = current.devices.filter { !it.key.contentEquals(account) && !it.key.contentEquals(target) }
        val devices = others +
            DeviceEntry(account, moving.kind, DeviceEntry.PRIMARY, moving.addedAt) +
            DeviceEntry(newKey, primary.kind, 0, primary.addedAt, newProof)
        return current.copy(
            version = current.version + 1,
            issuedAt = now,
            devices = devices,
            revoked = revocations(listOf(target) + knownRevoked + current.revoked, devices.map { it.key }),
        )
    }

    /**
     * Liste, mit der dieses Gerät Hauptgerät wird (übernehmen bzw. nach dem Wiederherstellen): Grundlage [base] (die
     * neueste bekannte Liste des Kontos; null = keine), darin A als Hauptgerät dieses Handys ([kind], [addedAt]). Der
     * bisherige Geräteschlüssel dieses Handys [previous] (Zweitgerät, das übernimmt) fällt weg und gilt als widerrufen. Alle
     * übrigen Geräte bleiben – auch ein frischer Schlüssel des bisherigen Hauptgeräts aus einer unbestätigten Übertragung.
     */
    fun becomePrimaryBody(
        base: DeviceListBody?,
        account: ByteArray,
        kind: Int,
        addedAt: Long,
        previous: ByteArray?,
        version: Long,
        now: Long,
        format: Int = eu.threedns.meshup.mesh.protocol.DeviceListCodec.FORMAT,
    ): DeviceListBody {
        val keep = base?.devices.orEmpty().filter { !it.key.contentEquals(account) && (previous == null || !it.key.contentEquals(previous)) }
        val devices = keep + DeviceEntry(account, kind, DeviceEntry.PRIMARY, addedAt)
        val dropped = listOfNotNull(previous?.takeIf { !it.contentEquals(account) })
        return DeviceListBody(
            format = base?.format ?: format,
            account = account,
            version = version,
            issuedAt = now,
            devices = devices,
            revoked = revocations(dropped + base?.revoked.orEmpty(), devices.map { it.key }),
        )
    }

    /** Widerrufe für eine neue Liste: ohne Doppelte, ohne wirksame Geräte, die neuesten 32. */
    private fun revocations(newestFirst: List<ByteArray>, devices: List<ByteArray>): List<ByteArray> {
        val listed = devices.map { it.toHex() }.toSet()
        return newestFirst.distinctBy { it.toHex() }.filter { it.toHex() !in listed }.take(DeviceListRules.MAX_REVOKED)
    }

    /**
     * Bestätigt die geprüfte Liste [list] eine Übertragung, bei der das bisherige Hauptgerät den Schlüssel [newKey] bekam und
     * [target] Hauptgerät wurde? Ja, wenn sie [newKey] nennt, [target] nicht mehr und A Hauptgerät ist – den frischen
     * Schlüssel kennt nur, wer die Liste der Übertragung (oder eine darauf aufbauende Übernahme) gesehen hat.
     */
    fun confirmsTransfer(list: VerifiedDeviceList, newKey: String, target: String): Boolean =
        list.devices.any { it.key == newKey } && list.devices.none { it.key == target } && list.devices.any { it.key == list.account && it.primary }

    /**
     * Namen und „zuletzt aktiv“ der eigenen Geräte nach einer Übertragung: Das Handy mit dem bisherigen Schlüssel [moved]
     * heißt jetzt A ([account]), das bisherige Hauptgerät (A) heißt [newKey]. [self] = welcher Schlüssel dieses Gerät danach
     * hat; fehlt dort ein Eintrag, bekommt es [selfName].
     */
    fun renameNotes(
        notes: Map<String, OwnDeviceNote>,
        account: String,
        moved: String,
        newKey: String,
        self: String,
        selfName: String,
    ): Map<String, OwnDeviceNote> {
        val result = notes.toMutableMap()
        val primaryNote = result.remove(account)
        val movedNote = result.remove(moved)
        movedNote?.let { result[account] = it.copy(key = account) }
        primaryNote?.let { result[newKey] = it.copy(key = newKey) }
        if (result[self] == null && selfName.isNotBlank()) result[self] = OwnDeviceNote(self, name = selfName)
        return result
    }

    // ---------------------------------------------------------------- Abbruch klären

    /** Stand am bisherigen Hauptgerät, festgehalten in [HandoverStore]. */
    enum class OldPhase {
        /** Kontoschlüssel vielleicht unterwegs (KEY gesendet), keine Antwort – dieses Gerät ist noch Hauptgerät. */
        PENDING,

        /** STAGED bekommen: übertragen. Beim nächsten Start wird dieses Gerät Zweitgerät. */
        COMMITTED,

        /** Abgebrochen, bevor das andere Gerät bestätigt hat: Es soll seine Kopie verwerfen (ABORT). */
        ABORTED,
    }

    /** Antwort auf eine Nachricht zur Übertragung, außerhalb des laufenden Ablaufs. */
    enum class Reply {
        NONE,

        /** Übertragung festhalten (COMMITTED), dann DONE schicken. */
        COMMIT_AND_DONE,
        DONE,
        ABORT,

        /** Stand vergessen – das andere Gerät hat nichts (mehr) davon. */
        FORGET,

        /**
         * Schon übertragen, aber das neue Hauptgerät hat nichts davon: Der Kontoschlüssel ist dort verloren – übernehmen geht
         * nur noch aus einem Backup.
         */
        LOST,

        /** Neues Hauptgerät: Übernahme abschließen (Kopie wird zu A). */
        COMMIT,

        /** Neues Hauptgerät: Kopie verwerfen und mit ABORT bestätigen. */
        DISCARD_AND_ABORT,
        STAGED,
    }

    /**
     * Bisheriges Hauptgerät mit Stand [phase] (null = keiner) für Versuch [matches] bekommt [type] (PairProtocol.Type) vom
     * Zielgerät. STAGED und QUERY heißen beide: Das Zielgerät hält die Kopie bereit (gefragt wird nur mit Kopie).
     */
    fun oldReply(phase: OldPhase?, matches: Boolean, type: Int): Reply {
        val known = phase?.takeIf { matches }
        return when (type) {
            PairProtocol.Type.HANDOVER_STAGED, PairProtocol.Type.HANDOVER_QUERY -> when (known) {
                OldPhase.PENDING -> Reply.COMMIT_AND_DONE
                OldPhase.COMMITTED -> Reply.DONE
                OldPhase.ABORTED, null -> Reply.ABORT
            }
            PairProtocol.Type.HANDOVER_ABORT -> when (known) {
                OldPhase.PENDING, OldPhase.ABORTED -> Reply.FORGET
                OldPhase.COMMITTED -> Reply.LOST
                null -> Reply.NONE
            }
            else -> Reply.NONE
        }
    }

    /** Zielgerät, das für Versuch [matches] eine Kopie bereithält ([staged]), bekommt [type] vom bisherigen Hauptgerät. */
    fun newReply(staged: Boolean, matches: Boolean, type: Int): Reply {
        val holding = staged && matches
        return when (type) {
            PairProtocol.Type.HANDOVER_DONE -> if (holding) Reply.COMMIT else Reply.NONE
            // Auch ohne Kopie bestätigen: Dann vergisst das andere Gerät seinen Abbruch.
            PairProtocol.Type.HANDOVER_ABORT -> if (holding) Reply.DISCARD_AND_ABORT else Reply.ABORT
            PairProtocol.Type.HANDOVER_QUERY -> if (holding) Reply.STAGED else Reply.ABORT
            else -> Reply.NONE
        }
    }

    /**
     * Bremse für die Quittung eines ABORT ohne eigenen Stand ([newReply] ohne Kopie): Haben beide Geräte keinen Stand mehr
     * (etwa wenn sich ABORT und Rückfrage beim Verbinden gekreuzt haben), quittierten sie einander sonst endlos. Je Gerät und
     * Versuch gibt es die Quittung deshalb höchstens einmal je [windowMs] – wer sie verpasst hat, bekommt sie beim nächsten
     * Verbinden danach. Nicht threadsicher (der HandoverManager ruft unter seiner Sperre).
     */
    class AbortAcks(private val windowMs: Long = ABORT_ACK_MS) {
        private val last = HashMap<String, Long>()

        /** Darf der ABORT von [peer] zu Versuch [sid] (hex) jetzt ([now], ms) quittiert werden? Merkt sich die Quittung. */
        fun allow(peer: String, sid: String, now: Long): Boolean {
            last.values.removeAll { now - it !in 0 until windowMs }
            val key = "$peer/$sid"
            if (key in last) return false
            // Fremde Geräte können beliebige Versuche nennen: nie mehr als ein paar merken – dann lieber gar nicht quittieren.
            if (last.size >= MAX_ABORT_ACKS) return false
            last[key] = now
            return true
        }
    }

    /** Eine Quittung ohne Stand je Gerät und Versuch höchstens so oft ([AbortAcks]). */
    const val ABORT_ACK_MS = 60_000L
    private const val MAX_ABORT_ACKS = 64
}
