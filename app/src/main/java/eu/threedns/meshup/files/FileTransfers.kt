package eu.threedns.meshup.files

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioFiles
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.CryptoException
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.FileEntity
import eu.threedns.meshup.mesh.FileFrameHandler
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap

data class TransferInfo(val bytesPerSecond: Long, val peers: Int)

class FileTooLargeException : IOException(Strings.get(R.string.files_error_too_large))

/**
 * Große Dateien P2P, ähnlich BitTorrent: Die Datei liegt in Blöcken, jeder mit
 * ChaCha20-Poly1305 verschlüsselt (Schlüssel nur im Ende-zu-Ende-Manifest) und
 * per SHA-256 prüfbar. Jedes direkt verbundene Gerät, das Blöcke hat — der
 * Absender oder andere Empfänger — kann sie liefern; prüfen kann sie jeder,
 * lesen nur, wer das Manifest hat.
 *
 * Frames (alle Zahlen Big Endian):
 *  FILE_QUERY   count(u16) | id(16)…                         „Wer hat diese Dateien?"
 *  FILE_HAVE    count(u16) | {id(16) flags(u8) len(u16) bits}… (flags 1 = komplett)
 *  FILE_REQUEST id(16) | count(u16) | index(u32)…
 *  FILE_CHUNK   id(16) | index(u32) | verschlüsselter Block
 */
class FileTransfers(
    private val context: Context,
    private val db: AppDatabase,
    private val engine: MeshEngine,
) : FileFrameHandler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dao = db.files()
    private val mediaExport = MediaExport(context)
    private val dir = File(context.filesDir, "files").apply { mkdirs() }

    /** Geöffnete Dateien mit Bitfeld im Speicher. */
    private inner class Active(val meta: FileEntity) {
        val fileIdBytes: ByteArray = meta.fileId.hexToBytesSafe()
        val have: BitSet = BitSet.valueOf(meta.have)
        @Volatile var haveCount: Int = meta.haveCount
        @Volatile var wanted: Boolean = meta.wanted
        @Volatile var dirty = false
        @Volatile var playhead = -1
        /** Schützt [have]; BitSet ist nicht threadsicher. */
        val lock = Object()

        val complete: Boolean get() = haveCount >= meta.chunkCount
        val stride: Long get() = meta.chunkSize.toLong() + 16

        fun plainLength(index: Int): Int =
            minOf(meta.chunkSize.toLong(), meta.size - index.toLong() * meta.chunkSize).toInt()

        fun hasChunk(index: Int): Boolean = synchronized(lock) { have[index] }

        // Datei je Zugriff öffnen und schließen — offene Handles würden sich sonst über alle Dateien ansammeln.
        fun readEncrypted(index: Int): ByteArray? {
            if (!hasChunk(index)) return null
            val bytes = ByteArray(plainLength(index) + 16)
            synchronized(this) {
                RandomAccessFile(meta.path, "r").use { f ->
                    f.seek(index * stride)
                    f.readFully(bytes)
                }
            }
            return bytes
        }

        fun writeEncrypted(index: Int, data: ByteArray) = synchronized(this) {
            RandomAccessFile(meta.path, "rw").use { f ->
                f.seek(index * stride)
                f.write(data)
            }
        }
    }

    private val active = ConcurrentHashMap<String, Active>()

    /** Gelöschte Dateien — verhindert, dass ein spät eintreffender Block sie wieder anlegt. */
    private val deleted: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Was die direkt verbundenen Geräte von welcher Datei haben. */
    private val peerHave = ConcurrentHashMap<String, ConcurrentHashMap<String, BitSet>>()

    /** Wer sich für welche Datei interessiert hat (bekommt Fortschritts-Updates). */
    private val interested = ConcurrentHashMap<String, MutableSet<String>>()

    private class Pending(val peer: String, val at: Long)

    private val inflight = ConcurrentHashMap<String, ConcurrentHashMap<Int, Pending>>()

    /** Laufen gerade Blöcke hin oder her? (Dann nicht schlafen gehen.) */
    val busy: Boolean get() = inflight.values.any { it.isNotEmpty() }

    private class Meter {
        var bytes = 0L
        var since = System.currentTimeMillis()
        var rate = 0L
    }

    private val meters = ConcurrentHashMap<String, Meter>()

    /** Eine Datei ist vollständig angekommen (lange Sprachnachrichten werden dann zur Tondatei). */
    @Volatile
    var onComplete: ((fileId: String) -> Unit)? = null
    private val _progress = MutableStateFlow<Map<String, TransferInfo>>(emptyMap())
    val progress: StateFlow<Map<String, TransferInfo>> = _progress.asStateFlow()

    init {
        engine.files = this
        scope.launch {
            dao.wantedIncomplete().forEach { load(it.fileId) }
            var tick = 0
            while (isActive) {
                runCatching { schedule() }.onFailure { Log.w(TAG, "Planung", it) }
                if (tick % 4 == 0) runCatching { flush(); publishProgress() }
                if (tick % 120 == 0) runCatching { requery() }
                tick++
                delay(250)
            }
        }
    }

    private suspend fun load(fileId: String): Active? {
        if (fileId in deleted) return null
        active[fileId]?.let { return it }
        val meta = dao.get(fileId) ?: return null
        return active.getOrPut(fileId) { Active(meta) }
    }

    private fun loadBlocking(fileId: String): Active? = active[fileId] ?: runBlocking { load(fileId) }

    // ---------------------------------------------------------------- Senden

    /**
     * Verschlüsselt und zerlegt eine Datei in den eigenen Speicher und liefert das Manifest.
     * [size] darf grob sein (für die Blockgröße); gezählt wird beim Lesen. Abbrechbar (je Block geprüft) –
     * abgebrochen bleibt nichts liegen.
     */
    suspend fun prepareOutgoing(
        input: InputStream,
        name: String,
        mime: String,
        size: Long,
        messageId: String,
        onProgress: (Float) -> Unit = {},
    ): FileOffer = withContext(Dispatchers.IO) {
        if (size > MAX_SIZE) throw FileTooLargeException()
        val fileId = Crypto.randomBytes(16)
        val idHex = fileId.toHex()
        val key = Crypto.randomBytes(32)
        val chunkSize = chunkSizeFor(size)
        val target = File(dir, "$idHex.bin")
        val hashes = ByteArrayOutputStream()
        var total = 0L
        var index = 0
        try {
            RandomAccessFile(target, "rw").use { out ->
                input.use { inp ->
                    val buffer = ByteArray(chunkSize)
                    while (true) {
                        // „Abbrechen“ (Benachrichtigung, ✕ im Chat) wirkt sofort, nicht erst nach der ganzen Datei.
                        ensureActive()
                        var read = 0
                        while (read < chunkSize) {
                            val n = inp.read(buffer, read, chunkSize - read)
                            if (n < 0) break
                            read += n
                        }
                        if (read == 0) break
                        val enc = Crypto.aeadEncrypt(key, nonce(index), fileId, buffer.copyOf(read))
                        out.seek(index * (chunkSize.toLong() + 16))
                        out.write(enc)
                        hashes.write(Crypto.sha256(enc))
                        total += read
                        index++
                        if (total > MAX_SIZE) throw FileTooLargeException()
                        if (size > 0) onProgress((total.toFloat() / size).coerceAtMost(1f))
                        if (read < chunkSize) break
                    }
                }
            }
        } catch (e: Exception) {
            target.delete()
            throw e
        }
        if (total == 0L) {
            target.delete()
            throw IOException(Strings.get(R.string.files_error_empty))
        }
        val bits = BitSet(index).apply { set(0, index) }
        try {
            dao.insert(
                FileEntity(
                    fileId = idHex,
                    messageId = messageId,
                    name = name,
                    mime = mime,
                    size = total,
                    chunkSize = chunkSize,
                    chunkCount = index,
                    key = key,
                    hashes = hashes.toByteArray(),
                    have = bits.toByteArray(),
                    haveCount = index,
                    path = target.absolutePath,
                    complete = true,
                    wanted = false,
                    own = true,
                    createdAt = System.currentTimeMillis(),
                ),
            )
        } catch (e: Exception) {
            // Auch abgebrochen: keine Datei ohne Eintrag liegen lassen.
            target.delete()
            throw e
        }
        FileOffer(fileId, name, mime, total, chunkSize, key, hashes.toByteArray())
    }

    // ---------------------------------------------------------------- Empfangen

    /**
     * Manifest aus einer Nachricht übernehmen. Liefert die Datei-ID oder null bei ungültigem Manifest. [verifyByKey]: Das
     * Angebot darf ohne Block-Prüfsummen kommen – nur von der eigenen Bridge (Netz-Chats), die ein Medium erst holt, wenn es
     * jemand annimmt, und seine Prüfsummen vorher nicht kennt. Jeder Block wird dann über den AEAD-Tag geprüft (den Schlüssel
     * kennt nur, wer das Manifest hat).
     */
    suspend fun registerIncoming(offer: FileOffer, messageId: String, autoDownload: Boolean, verifyByKey: Boolean = false): String? {
        if (offer.fileId.size != 16 || offer.key.size != 32) return null
        if (offer.size <= 0 || offer.size > MAX_SIZE) return null
        if (offer.chunkSize !in MIN_CHUNK..MAX_CHUNK) return null
        val chunkCount = ((offer.size + offer.chunkSize - 1) / offer.chunkSize).toInt()
        if (offer.hashes.size != chunkCount * 32 && !(verifyByKey && offer.hashes.isEmpty())) return null
        val id = offer.fileId.toHex()
        dao.get(id)?.let { existing ->
            // Gleiche ID, anderer Inhalt: jemand verweist auf eine fremde Datei — ablehnen.
            val same = existing.key.contentEquals(offer.key) && existing.hashes.contentEquals(offer.hashes) && existing.size == offer.size
            return if (same) id else null
        }
        dao.insert(
            FileEntity(
                fileId = id,
                messageId = messageId,
                name = sanitizeName(offer.name),
                mime = offer.mime.take(100).ifBlank { "application/octet-stream" },
                size = offer.size,
                chunkSize = offer.chunkSize,
                chunkCount = chunkCount,
                key = offer.key,
                hashes = offer.hashes,
                have = ByteArray(0),
                haveCount = 0,
                path = File(dir, "$id.bin").absolutePath,
                complete = false,
                wanted = autoDownload,
                own = false,
                createdAt = System.currentTimeMillis(),
            ),
        )
        if (autoDownload) startDownload(id)
        return id
    }

    suspend fun startDownload(fileId: String) {
        val a = load(fileId) ?: return
        if (a.complete) return
        a.wanted = true
        dao.setWanted(fileId, true)
        query(listOf(fileId), engine.connectedKeys())
    }

    suspend fun pauseDownload(fileId: String) {
        val a = load(fileId) ?: return
        a.wanted = false
        a.playhead = -1
        dao.setWanted(fileId, false)
        inflight.remove(fileId)
    }

    suspend fun delete(fileId: String) {
        deleted += fileId
        active.remove(fileId)
        inflight.remove(fileId)
        dao.get(fileId)?.let { File(it.path).delete() }
        dao.delete(fileId)
    }

    // ---------------------------------------------------------------- Lesen (Player, Export)

    fun size(fileId: String): Long = loadBlocking(fileId)?.meta?.size ?: 0

    fun chunkSize(fileId: String): Int = loadBlocking(fileId)?.meta?.chunkSize ?: 1

    fun mime(fileId: String): String = loadBlocking(fileId)?.meta?.mime ?: "application/octet-stream"

    /** Alle Blöcke da (oder eigene Datei)? */
    fun isComplete(fileId: String): Boolean = loadBlocking(fileId)?.complete == true

    /** Der Player braucht diese Stelle: Blöcke ab hier haben Vorrang. */
    fun setPlayhead(fileId: String, position: Long) {
        val a = loadBlocking(fileId) ?: return
        a.playhead = (position / a.meta.chunkSize).toInt().coerceIn(0, a.meta.chunkCount - 1)
        if (!a.complete && !a.wanted) {
            a.wanted = true
            scope.launch {
                dao.setWanted(fileId, true)
                query(listOf(fileId), engine.connectedKeys())
            }
        }
    }

    fun clearPlayhead(fileId: String) {
        active[fileId]?.playhead = -1
    }

    /** Wartet höchstens [timeoutMs] auf einen Block. */
    fun awaitChunk(fileId: String, index: Int, timeoutMs: Long): Boolean {
        val a = loadBlocking(fileId) ?: return false
        synchronized(a.lock) {
            if (a.have[index]) return true
            a.lock.wait(timeoutMs)
            return a.have[index]
        }
    }

    fun readPlain(fileId: String, index: Int): ByteArray? {
        val a = loadBlocking(fileId) ?: return null
        val enc = a.readEncrypted(index) ?: return null
        return try {
            Crypto.aeadDecrypt(a.meta.key, nonce(index), a.fileIdBytes, enc)
        } catch (e: CryptoException) {
            Log.e(TAG, "Block $index von $fileId beschädigt", e)
            null
        }
    }

    /** Entschlüsselt die komplette Datei in einen Ausgabestrom. */
    suspend fun export(fileId: String, out: OutputStream) = withContext(Dispatchers.IO) {
        val a = load(fileId) ?: throw IOException("Datei unbekannt")
        if (!a.complete) throw IOException("Datei noch nicht vollständig")
        out.use {
            for (i in 0 until a.meta.chunkCount) it.write(readPlain(fileId, i) ?: throw IOException("Block $i fehlt"))
        }
    }

    /** Entschlüsselte Kopie im Cache — zum Anzeigen oder Öffnen mit anderen Apps. */
    suspend fun decryptedCopy(fileId: String): File = withContext(Dispatchers.IO) {
        val a = load(fileId) ?: throw IOException("Datei unbekannt")
        val dir = File(context.cacheDir, "open/$fileId").apply { mkdirs() }
        val file = File(dir, a.meta.name)
        if (!file.exists() || file.length() != a.meta.size) export(fileId, file.outputStream())
        file
    }

    suspend fun shareableUri(fileId: String): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.files", decryptedCopy(fileId))

    /**
     * Auf dem Gerät ablegen: Fotos/Videos in der Galerie, Musik und andere Tondateien unter „Music", Rest in
     * „Download". Liefert den Ordner oder null.
     */
    suspend fun saveToDevice(fileId: String): String? = withContext(Dispatchers.IO) {
        val a = load(fileId) ?: return@withContext null
        if (!a.complete) return@withContext null
        val meta = a.meta
        // Ton auch ohne brauchbaren MIME und ohne Endung – an den ersten Bytes.
        val mime = if (AudioFiles.isVague(meta.mime)) {
            readPlain(fileId, 0)?.let { MediaSniffer.audioMime(it.copyOf(minOf(it.size, MediaSniffer.HEAD_BYTES))) } ?: meta.mime
        } else {
            meta.mime
        }
        if (AudioFiles.isAudio(mime, meta.name)) {
            // Name und Typ passend zueinander, wie MediaStore es verlangt.
            val target = AudioFiles.saveTarget(meta.name, mime) { android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
            return@withContext mediaExport.save(target.name, target.mime, music = true) { out -> export(fileId, out) }
        }
        mediaExport.save(meta.name, meta.mime, meta.createdAt) { out -> export(fileId, out) }
    }

    // ---------------------------------------------------------------- Engine

    override fun onFilePeerUp(peerKey: String) {
        scope.launch {
            val wanted = dao.wantedIncomplete().map { it.fileId }
            if (wanted.isNotEmpty()) query(wanted, listOf(peerKey))
        }
    }

    override fun onFilePeerDown(peerKey: String) {
        peerHave.remove(peerKey)
        interested.remove(peerKey)
        inflight.values.forEach { m -> m.entries.removeAll { it.value.peer == peerKey } }
    }

    override fun onFileFrame(peerKey: String, type: Int, body: ByteArray) {
        runCatching {
            when (type) {
                FrameType.FILE_QUERY -> onQuery(peerKey, body)
                FrameType.FILE_HAVE -> onHave(peerKey, body)
                FrameType.FILE_REQUEST -> onRequest(peerKey, body)
                FrameType.FILE_CHUNK -> onChunk(peerKey, body)
            }
        }.onFailure { Log.d(TAG, "Datei-Frame $type von ${peerKey.take(8)}: ${it.message}") }
    }

    private fun onQuery(peerKey: String, body: ByteArray) {
        val inp = DataInputStream(body.inputStream())
        val count = inp.readUnsignedShort().coerceAtMost(MAX_QUERY)
        val ids = List(count) { ByteArray(16).also { b -> inp.readFully(b) }.toHex() }
        scope.launch {
            val entries = ids.mapNotNull { id -> load(id)?.takeIf { it.haveCount > 0 } }
            interested.getOrPut(peerKey) { ConcurrentHashMap.newKeySet() }.addAll(ids)
            if (entries.isNotEmpty()) engine.sendFileFrame(peerKey, FrameType.FILE_HAVE, packHave(entries))
        }
    }

    private fun onHave(peerKey: String, body: ByteArray) {
        val inp = DataInputStream(body.inputStream())
        val count = inp.readUnsignedShort().coerceAtMost(MAX_QUERY)
        val map = peerHave.getOrPut(peerKey) { ConcurrentHashMap() }
        repeat(count) {
            val id = ByteArray(16).also { inp.readFully(it) }.toHex()
            val flags = inp.readUnsignedByte()
            val len = inp.readUnsignedShort()
            val bits = ByteArray(len).also { inp.readFully(it) }
            val a = active[id]
            when {
                flags and 1 == 1 && a != null -> map[id] = BitSet(a.meta.chunkCount).apply { set(0, a.meta.chunkCount) }
                // Leerer Eintrag: Gegenseite hat die Datei (nicht mehr) — nicht weiter dort anfragen.
                len == 0 -> map.remove(id)
                else -> map[id] = BitSet.valueOf(bits)
            }
        }
    }

    private fun onRequest(peerKey: String, body: ByteArray) {
        val inp = DataInputStream(body.inputStream())
        val id = ByteArray(16).also { inp.readFully(it) }
        val count = inp.readUnsignedShort().coerceAtMost(MAX_REQUEST)
        val indices = List(count) { inp.readInt() }.distinct()
        val a = loadBlocking(id.toHex())
        if (a == null) {
            // Datei unbekannt oder gelöscht: leere Antwort, damit die Gegenseite woanders fragt.
            val out = ByteArrayOutputStream()
            DataOutputStream(out).apply {
                writeShort(1)
                write(id)
                writeByte(0)
                writeShort(0)
            }
            engine.sendFileFrame(peerKey, FrameType.FILE_HAVE, out.toByteArray())
            return
        }
        for (index in indices) {
            if (index !in 0 until a.meta.chunkCount || !a.hasChunk(index)) continue
            // Block erst beim Senden lesen — so belegen Anfragen keinen Speicher.
            engine.sendFileFrameLazy(peerKey, FrameType.FILE_CHUNK) {
                val enc = a.readEncrypted(index) ?: return@sendFileFrameLazy null
                ByteArray(20 + enc.size).also { frame ->
                    System.arraycopy(id, 0, frame, 0, 16)
                    frame[16] = (index ushr 24).toByte()
                    frame[17] = (index ushr 16).toByte()
                    frame[18] = (index ushr 8).toByte()
                    frame[19] = index.toByte()
                    System.arraycopy(enc, 0, frame, 20, enc.size)
                }
            }
        }
    }

    private fun onChunk(peerKey: String, body: ByteArray) {
        if (body.size < 20 + 16) return
        val id = body.copyOfRange(0, 16).toHex()
        val index = ((body[16].toInt() and 0xff) shl 24) or ((body[17].toInt() and 0xff) shl 16) or
            ((body[18].toInt() and 0xff) shl 8) or (body[19].toInt() and 0xff)
        val a = loadBlocking(id) ?: return
        inflight[id]?.remove(index)
        if (index !in 0 until a.meta.chunkCount || a.hasChunk(index)) return
        val data = body.copyOfRange(20, body.size)
        if (data.size != a.plainLength(index) + 16) return
        if (!chunkValid(a, index, data)) {
            Log.w(TAG, "Falscher Block $index von ${peerKey.take(8)}")
            return
        }
        if (id in deleted) return // inzwischen gelöscht: keine verwaiste Datei neu anlegen
        a.writeEncrypted(index, data)
        synchronized(a.lock) {
            a.have.set(index)
            a.haveCount = a.have.cardinality()
            a.dirty = true
            a.lock.notifyAll()
        }
        meters.getOrPut(id) { Meter() }.bytes += data.size
        if (a.complete) {
            Log.i(TAG, "Datei ${a.meta.name} vollständig")
            scope.launch {
                flush()
                if (a.meta.hashes.isEmpty()) fillHashes(a)
                announce(a)
                onComplete?.invoke(a.meta.fileId)
            }
        } else if (a.haveCount % ANNOUNCE_EVERY == 0) {
            scope.launch { announce(a) }
        }
    }

    /** Datei ohne Prüfsummen ist ganz da: sie aus den gespeicherten Blöcken nachrechnen (Weiterleiten, erneut Senden). */
    private suspend fun fillHashes(a: Active) {
        val out = ByteArrayOutputStream(a.meta.chunkCount * 32)
        for (i in 0 until a.meta.chunkCount) out.write(Crypto.sha256(a.readEncrypted(i) ?: return))
        dao.setHashes(a.meta.fileId, out.toByteArray())
        // Neu laden lassen: Ab jetzt prüft die Datei wie jede andere (und wird so auch weitergereicht).
        if (!a.dirty) active.remove(a.meta.fileId)
    }

    /**
     * Block prüfen: mit der Prüfsumme aus dem Manifest – oder, bei Angeboten der eigenen Bridge ohne Prüfsummen, indem er
     * sich mit dem Schlüssel entschlüsseln lässt (ChaCha20-Poly1305: der Tag scheitert bei jeder Änderung).
     */
    private fun chunkValid(a: Active, index: Int, data: ByteArray): Boolean {
        if (a.meta.hashes.isEmpty()) {
            return try {
                Crypto.aeadDecrypt(a.meta.key, nonce(index), a.fileIdBytes, data)
                true
            } catch (e: CryptoException) {
                false
            }
        }
        val expected = a.meta.hashes.copyOfRange(index * 32, index * 32 + 32)
        return Crypto.constantTimeEquals(Crypto.sha256(data), expected)
    }

    /** Fortschritt an Interessierte melden — so werden Empfänger selbst zu Quellen. */
    private fun announce(a: Active) {
        val packed = packHave(listOf(a))
        interested.forEach { (peer, ids) -> if (a.meta.fileId in ids) engine.sendFileFrame(peer, FrameType.FILE_HAVE, packed) }
    }

    private fun query(ids: List<String>, peers: List<String>) {
        if (ids.isEmpty()) return
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeShort(ids.size.coerceAtMost(MAX_QUERY))
            ids.take(MAX_QUERY).forEach { write(it.hexToBytesSafe()) }
        }
        val body = out.toByteArray()
        peers.forEach { engine.sendFileFrame(it, FrameType.FILE_QUERY, body) }
    }

    private suspend fun requery() {
        val wanted = active.values.filter { it.wanted && !it.complete }.map { it.meta.fileId }
        if (wanted.isNotEmpty()) query(wanted, engine.connectedKeys())
    }

    private fun packHave(entries: List<Active>): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeShort(entries.size)
            entries.forEach { a ->
                write(a.fileIdBytes)
                if (a.complete) {
                    writeByte(1)
                    writeShort(0)
                } else {
                    val bits = synchronized(a.lock) { a.have.toByteArray() }
                    writeByte(0)
                    writeShort(bits.size)
                    write(bits)
                }
            }
        }
        return out.toByteArray()
    }

    /** Fehlende Blöcke bei Geräten anfordern, die sie haben. */
    private fun schedule() {
        val now = System.currentTimeMillis()
        for (a in active.values) {
            if (!a.wanted || a.complete) continue
            val id = a.meta.fileId
            val pending = inflight.getOrPut(id) { ConcurrentHashMap() }
            pending.entries.removeAll { now - it.value.at > REQUEST_TIMEOUT_MS }
            val sources = peerHave.entries.mapNotNull { (peer, files) -> files[id]?.let { peer to it } }
                .sortedByDescending { (peer, _) -> engine.transportTo(peer)?.medium ?: 0 }
            for ((peer, bits) in sources) {
                val limit = if (engine.transportTo(peer) == TransportKind.BLUETOOTH) INFLIGHT_BLE else INFLIGHT_LAN
                val busy = pending.values.count { it.peer == peer }
                var slots = limit - busy
                if (slots <= 0) continue
                val picks = ArrayList<Int>(slots)
                val start = if (a.playhead >= 0) a.playhead else a.have.nextClearBit(0)
                var i = start
                var wrapped = false
                synchronized(a.lock) {
                    while (slots > 0) {
                        if (i >= a.meta.chunkCount) {
                            if (wrapped || start == 0) break
                            i = 0
                            wrapped = true
                        }
                        if (wrapped && i >= start) break
                        if (!a.have[i] && bits[i] && !pending.containsKey(i)) {
                            picks += i
                            slots--
                        }
                        i++
                    }
                }
                if (picks.isEmpty()) continue
                picks.forEach { pending[it] = Pending(peer, now) }
                val out = ByteArrayOutputStream()
                DataOutputStream(out).apply {
                    write(a.fileIdBytes)
                    writeShort(picks.size)
                    picks.forEach { writeInt(it) }
                }
                if (!engine.sendFileFrame(peer, FrameType.FILE_REQUEST, out.toByteArray())) {
                    picks.forEach { pending.remove(it) }
                }
            }
        }
    }

    /** Bitfelder gebündelt in die Datenbank schreiben. */
    private suspend fun flush() {
        for (a in active.values) {
            if (!a.dirty) continue
            val (bits, count) = synchronized(a.lock) {
                a.dirty = false
                a.have.toByteArray() to a.haveCount
            }
            dao.updateHave(a.meta.fileId, bits, count, count >= a.meta.chunkCount)
        }
    }

    private fun publishProgress() {
        val now = System.currentTimeMillis()
        val map = HashMap<String, TransferInfo>()
        for (a in active.values) {
            if (a.complete && !meters.containsKey(a.meta.fileId)) continue
            val meter = meters[a.meta.fileId]
            if (meter != null) {
                val elapsed = (now - meter.since).coerceAtLeast(1)
                if (elapsed >= 1000) {
                    meter.rate = meter.bytes * 1000 / elapsed
                    meter.bytes = 0
                    meter.since = now
                }
                if (a.complete) meters.remove(a.meta.fileId)
            }
            val peers = peerHave.values.count { it.containsKey(a.meta.fileId) }
            map[a.meta.fileId] = TransferInfo(meter?.rate ?: 0, peers)
        }
        _progress.value = map
    }

    companion object {
        private const val TAG = "FileTransfers"
        const val MAX_SIZE = 2L * 1024 * 1024 * 1024
        private const val MIN_CHUNK = 64 * 1024
        private const val MAX_CHUNK = 512 * 1024
        private const val MAX_QUERY = 256
        private const val MAX_REQUEST = 16
        private const val INFLIGHT_LAN = 8
        private const val INFLIGHT_BLE = 2
        private const val REQUEST_TIMEOUT_MS = 20_000L
        private const val ANNOUNCE_EVERY = 16

        /** 256 KB, bei sehr großen Dateien mehr — höchstens 4096 Blöcke. */
        fun chunkSizeFor(size: Long): Int {
            val minForCount = (size + 4095) / 4096
            val rounded = ((minForCount + 65535) / 65536) * 65536
            return rounded.coerceIn(256L * 1024, MAX_CHUNK.toLong()).toInt()
        }

        /** Nonce je Block: 4 Null-Bytes + Blockindex (64 Bit, little endian). Schlüssel ist je Datei einmalig. */
        fun nonce(index: Int): ByteArray {
            val out = ByteArray(12)
            var v = index.toLong()
            for (i in 4 until 12) {
                out[i] = (v and 0xff).toByte()
                v = v ushr 8
            }
            return out
        }

        fun sanitizeName(name: String): String =
            name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().take(120).ifBlank { "Datei" }

        private fun String.hexToBytesSafe(): ByteArray = ByteArray(length / 2) { i ->
            ((Character.digit(this[i * 2], 16) shl 4) or Character.digit(this[i * 2 + 1], 16)).toByte()
        }
    }
}
