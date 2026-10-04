package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Base64

/**
 * Was eine abgebrochene Kopplung für den nächsten Versuch aufhebt (Mehrgeräte Phase 5a), in einem eigenen Ordner:
 *
 * - Hauptgerät: die Kopplungsdatei (out.meshup) mit Kennung, Zeitpunkt und Prüfsummen des Schnappschusses und dem Code
 *   des neuen Geräts – damit lässt sich nach einem Neustart ohne neuen Scan wieder verbinden ([Outgoing]).
 * - Neues Gerät: der empfangene Teil (in.meshup) mit Konto, Hauptgerät, Schnappschuss und dem Geheimnis des gezeigten
 *   Codes – nach einem Neustart zeigt es denselben Code ([Incoming]).
 *
 * Die Angaben liegen versiegelt ([seal], in der App mit dem Android-Keystore wie identity.bin); die Daten selbst sind
 * ohnehin an den Geräteschlüssel des neuen Geräts verschlüsselt (PairingArchive). Ein Teilstand gehört nur zu genau
 * einem Schnappschuss (Kennung und Prüfsummen); wie viel davon taugt, zeigen die Prüfsummen je Block
 * ([PairBlocks.verifiedPrefix]) – ein abgeschnittenes oder beschädigtes Ende wird einfach neu geholt. Älter als
 * [PairProtocol.RESUME_MAX_AGE_MS] gilt beides als veraltet und wird gelöscht.
 */
class PairingStore(
    private val dir: File,
    private val seal: (ByteArray) -> ByteArray,
    private val unseal: (ByteArray) -> ByteArray,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Hauptgerät: Kopplungsdatei für das Gerät [device] (hex) mit dem Code, den es gezeigt hat. */
    @Serializable
    data class Outgoing(
        val device: String,
        val secret: String,
        val addresses: List<String>,
        val name: String,
        val kind: Int,
        val account: String,
        val snapshot: String,
        val createdAt: Long,
        val content: Int,
        val size: Long,
        val block: Int,
        val hashes: String,
    ) {
        /** Der Code des neuen Geräts – zum Wiederverbinden ohne neuen Scan; null, wenn die Angaben nicht taugen. */
        fun code(): PairCode? = runCatching { PairCode(device.hexToBytes(), secret.hexToBytes(), addresses, name, kind) }.getOrNull()
    }

    /** Neues Gerät: empfangener Teil von Schnappschuss [snapshot] (hex) des Kontos [account] über Hauptgerät [primary]. */
    @Serializable
    data class Incoming(
        val account: String,
        val primary: String,
        val accountName: String,
        val snapshot: String,
        /** Zeitpunkt des Schnappschusses (Uhr des Hauptgeräts). */
        val createdAt: Long,
        val content: Int,
        val size: Long,
        /** Blockgröße der Prüfsummen. */
        val block: Int,
        /** SHA-256 über alle Prüfsummen ([PairBlocks.fingerprint]). */
        val fingerprint: String,
        /** Geheimnis des Codes, den dieses Gerät gezeigt hat. */
        val secret: String,
        /** Begonnen (Uhr dieses Geräts) – für das Aufräumen. */
        val savedAt: Long,
    )

    private val json = Json { ignoreUnknownKeys = true }

    val outFile: File get() = File(dir, "out.meshup")
    val inFile: File get() = File(dir, "in.meshup")
    private val outMeta get() = File(dir, "out.state")
    private val inMeta get() = File(dir, "in.state")

    // ---------------------------------------------------------------- Hauptgerät

    /** Gespeicherte Kopplungsdatei, solange sie vollständig und nicht veraltet ist; sonst null. */
    fun outgoing(): Outgoing? {
        val meta = read(outMeta, Outgoing.serializer()) ?: return null
        val fresh = clock() - meta.createdAt in 0..PairProtocol.RESUME_MAX_AGE_MS
        return meta.takeIf { fresh && outFile.length() == meta.size && blocksOf(meta) != null }
    }

    /**
     * Veraltetes und Reste ohne Angaben löschen (beim Start; nicht, während eine Kopplung läuft). Liefert das Gerät einer
     * Kopplungsdatei, die dabei wegfiel (Phase 5b: was vorab dafür versiegelt wurde, ist dann überflüssig).
     */
    fun cleanup(): String? {
        var dropped: String? = null
        if (outgoing() == null) {
            dropped = read(outMeta, Outgoing.serializer())?.device
            dropOutgoing()
        }
        if (incoming() == null) dropIncoming()
        return dropped
    }

    fun saveOutgoing(meta: Outgoing) = write(outMeta, Outgoing.serializer(), meta)

    fun dropOutgoing() {
        outMeta.delete()
        outFile.delete()
    }

    /** Neue Angaben zur eben gebauten Datei [outFile]: Prüfsummen, frische Kennung, Code des neuen Geräts. */
    fun describeOutgoing(code: PairCode, account: String, createdAt: Long, content: PairContent, snapshot: ByteArray): Outgoing {
        val size = outFile.length()
        val blocks = RandomAccessFile(outFile, "r").use { raf -> PairBlocks.of(size) { offset, buffer, count -> raf.seek(offset); raf.read(buffer, 0, count) } }
        return Outgoing(
            device = code.deviceKey,
            secret = code.secret.toHex(),
            addresses = code.addresses,
            name = code.name,
            kind = code.kind,
            account = account,
            snapshot = snapshot.toHex(),
            createdAt = createdAt,
            content = content.wire,
            size = size,
            block = blocks.blockSize,
            hashes = Base64.getEncoder().encodeToString(blocks.hashes),
        )
    }

    /** Die gespeicherte Datei zum Senden. */
    fun archive(meta: Outgoing): PairArchive =
        FileArchive(outFile, meta.size, meta.snapshot.hexToBytes(), meta.createdAt, PairContent.of(meta.content), checkNotNull(blocksOf(meta)) { "Prüfsummen passen nicht" })

    private fun blocksOf(meta: Outgoing): PairBlocks? =
        runCatching { PairBlocks.parse(meta.size, meta.block, Base64.getDecoder().decode(meta.hashes)) }.getOrNull()

    // ---------------------------------------------------------------- Neues Gerät

    /** Teilstand, solange er nicht veraltet ist; sonst null. */
    fun incoming(): Incoming? {
        val meta = read(inMeta, Incoming.serializer()) ?: return null
        return meta.takeIf { clock() - it.savedAt in 0..PairProtocol.RESUME_MAX_AGE_MS }
    }

    fun dropIncoming() {
        inMeta.delete()
        inFile.delete()
    }

    /**
     * Für INFO: Teilstand von Konto [account] über Hauptgerät [primary] – Schnappschuss und ungefähr, wie viel da ist
     * (ganze Blöcke; geprüft wird erst beim Fortsetzen).
     */
    fun partial(account: String, primary: String): PairPartial? {
        val meta = incoming()?.takeIf { it.account == account && it.primary == primary } ?: return null
        return PairPartial(meta.snapshot.hexToBytes(), have(meta))
    }

    /** Ungefähr da: ganze Blöcke des empfangenen Teils (die ganze Datei, wenn sie vollständig ist). */
    fun have(meta: Incoming): Long {
        val length = inFile.length().coerceIn(0, meta.size)
        return if (length == meta.size || meta.block <= 0) length else length / meta.block * meta.block
    }

    /**
     * Senke für [offer]: Gehört der Teilstand zu genau diesem Schnappschuss (Konto, Hauptgerät, Kennung, Prüfsummen),
     * geht es hinter dem letzten geprüften Block weiter; sonst beginnt ein neuer Teilstand. [secret] = Geheimnis des
     * gezeigten Codes.
     */
    fun openSink(account: String, primary: String, accountName: String, offer: PairOffer, secret: ByteArray): PairSink {
        val blocks = offer.blocks
        val snapshot = offer.snapshot
        val meta = incoming()
        val same = meta != null && blocks != null && snapshot != null && meta.account == account && meta.primary == primary &&
            meta.snapshot == snapshot.toHex() && meta.size == offer.size && meta.fingerprint == blocks.fingerprint().toHex()
        val start = if (same) {
            if (!inFile.exists()) {
                0L
            } else {
                RandomAccessFile(inFile, "r").use { raf ->
                    blocks.verifiedPrefix(raf.length()) { offset, buffer, count -> raf.seek(offset); raf.read(buffer, 0, count) }
                }
            }
        } else {
            dropIncoming()
            dir.mkdirs()
            // Ohne Schnappschuss und Prüfsummen (Hauptgerät mit Phase 2) gibt es nichts fortzusetzen.
            if (blocks != null && snapshot != null) {
                write(
                    inMeta,
                    Incoming.serializer(),
                    Incoming(
                        account, primary, accountName, snapshot.toHex(), offer.createdAt, offer.content.wire, offer.size, blocks.blockSize,
                        blocks.fingerprint().toHex(), secret.toHex(), clock(),
                    ),
                )
            }
            0L
        }
        return FileSink(inFile, start)
    }

    // ---------------------------------------------------------------- Ablage

    private fun <T> read(file: File, serializer: KSerializer<T>): T? = runCatching {
        if (!file.exists()) return null
        json.decodeFromString(serializer, unseal(file.readBytes()).decodeToString())
    }.getOrNull()

    private fun <T> write(file: File, serializer: KSerializer<T>, value: T) {
        dir.mkdirs()
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use {
            it.write(seal(json.encodeToString(serializer, value).toByteArray()))
            it.fd.sync()
        }
        check(tmp.renameTo(file)) { "Kopplungsstand nicht gespeichert" }
    }

    /** Kopplungsdatei zum Senden, Stück für Stück gelesen. */
    private class FileArchive(
        file: File,
        override val size: Long,
        override val snapshot: ByteArray,
        override val createdAt: Long,
        override val content: PairContent,
        override val blocks: PairBlocks,
    ) : PairArchive {
        private val raf = RandomAccessFile(file, "r")

        override fun read(offset: Long, buffer: ByteArray): Int = synchronized(raf) {
            raf.seek(offset)
            raf.read(buffer, 0, minOf(buffer.size.toLong(), size - offset).toInt())
        }

        override fun close() = raf.close()
    }

    /** Eine Datei, die nur einmal gesendet wird (Nachladen): frische Kennung, Prüfsummen, ohne Ablage. */
    fun oneOff(file: File, content: PairContent): PairArchive {
        val size = file.length()
        val blocks = RandomAccessFile(file, "r").use { raf -> PairBlocks.of(size) { offset, buffer, count -> raf.seek(offset); raf.read(buffer, 0, count) } }
        return FileArchive(file, size, Crypto.randomBytes(PairProtocol.SNAPSHOT_SIZE), clock(), content, blocks)
    }

    /** Senke für eine Datei, die nur einmal empfangen wird (Nachladen): immer von vorn, ohne Teilstand. */
    fun oneOffSink(file: File): PairSink = FileSink(file, 0)

    /** Empfangener Teil: ab [start] weiterschreiben, gepuffert; [commit] gibt den Puffer ans System. */
    private class FileSink(file: File, override val start: Long) : PairSink {
        private val raf = RandomAccessFile(file.apply { parentFile?.mkdirs() }, "rw").apply {
            setLength(start)
            seek(start)
        }
        private val buffer = ByteArray(BUFFER)
        private var filled = 0

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            var pos = offset
            var left = length
            while (left > 0) {
                if (filled == buffer.size) flush()
                val n = minOf(left, buffer.size - filled)
                System.arraycopy(bytes, pos, buffer, filled, n)
                filled += n
                pos += n
                left -= n
            }
        }

        override fun commit(offset: Long) = flush()

        override fun rewind(offset: Long) {
            flush()
            raf.setLength(offset)
            raf.seek(offset)
        }

        override fun close() {
            flush()
            raf.close()
        }

        private fun flush() {
            if (filled == 0) return
            raf.write(buffer, 0, filled)
            filled = 0
        }

        private companion object {
            const val BUFFER = 256 * 1024
        }
    }
}
