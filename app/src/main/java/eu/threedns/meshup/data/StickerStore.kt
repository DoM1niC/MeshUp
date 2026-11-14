package eu.threedns.meshup.data

import android.content.Context
import android.graphics.Bitmap
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.StickerEntity
import eu.threedns.meshup.data.db.StickerPackEntity
import eu.threedns.meshup.data.db.StickerPackItemEntity
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaSniffer
import eu.threedns.meshup.files.StickerImages
import eu.threedns.meshup.mesh.protocol.StickerData
import eu.threedns.meshup.mesh.protocol.StickerInfo
import eu.threedns.meshup.mesh.protocol.StickerPackFile
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * Die Sticker auf diesem Gerät: Favoriten, eigene Pakete und „Zuletzt benutzt“ (Tabellen stickers, sticker_packs,
 * sticker_pack_items), die Dateien unter filesDir/[DIR] – benannt nach der ID (SHA-256), so findet ein Backup sie ohne
 * Pfade in der Datenbank. Ein Sticker bleibt, solange ihn etwas hält (Favorit, Paket oder unter den [RECENT_MAX] zuletzt
 * gesendeten); danach räumt [sweep] Zeile und Datei weg.
 *
 * Mehrere Geräte: Beim Koppeln kommt die Sammlung mit (PairingArchive); danach gleichen sich Pakete und Favoriten zwischen den
 * eigenen Handys ab ([sync], data.StickerSync) – „Zuletzt benutzt“ bleibt je Gerät. Sticker in Chats laufen wie jede Nachricht
 * über alle eigenen Geräte.
 *
 * Pakete teilen ([sharePack], data.StickerPacks): als Nachricht mit Paketkarte; „Hinzufügen“ ([importPack]) legt es hier an.
 */
class StickerStore(
    private val context: Context,
    private val db: AppDatabase,
    private val repo: ChatRepository,
    private val transfers: () -> FileTransfers,
    scope: CoroutineScope,
) {
    private val dao = db.stickers()
    private val dir = File(context.filesDir, DIR)

    /** Abgleich mit den anderen eigenen Geräten (setzt der AppContainer); null = keiner (Tests, vor dem Aufbau). */
    @Volatile
    var sync: StickerSync? = null

    /** Ein eigenes Paket mit seinen Stickern in ihrer Reihenfolge. */
    class Pack(val pack: StickerPackEntity, val stickers: List<StickerEntity>)

    /** Was der Sticker-Reiter zeigt. */
    class Library(val recent: List<StickerEntity>, val favorites: List<StickerEntity>, val packs: List<Pack>, val byId: Map<String, StickerEntity>) {
        companion object {
            val EMPTY = Library(emptyList(), emptyList(), emptyList(), emptyMap())
        }
    }

    private val source: Flow<Library> = combine(dao.observeAll(), dao.observePacks(), dao.observeItems()) { all, packs, items ->
        library(all, packs, items)
    }.flowOn(Dispatchers.Default)

    /** Stand der Sammlung (wird beobachtet, solange jemand hinsieht). */
    val library: StateFlow<Library> = source.stateIn(scope, SharingStarted.WhileSubscribed(5_000), Library.EMPTY)

    /** Jede Änderung an der Sammlung (für die verknüpften Computer: Ereignis „stickers“). */
    val changes: Flow<Unit> = source.drop(1).map { }

    /** Ein Sticker, gespeichert um [at] (Uhr des Geräts). */
    class Saved(val id: String, val at: Long)

    private val saved = MutableStateFlow<Saved?>(null)

    /** Zuletzt gespeicherter Sticker ([save]) – der Status-Editor setzt einen dort erstellten danach gleich aufs Bild. */
    val lastSaved: StateFlow<Saved?> = saved.asStateFlow()

    /** Die Sammlung jetzt, aus der Datenbank (ohne auf Beobachter zu warten). */
    suspend fun snapshot(): Library = withContext(Dispatchers.IO) {
        val packs = dao.packs()
        library(dao.all(), packs, packs.flatMap { dao.items(it.id) })
    }

    private fun library(all: List<StickerEntity>, packs: List<StickerPackEntity>, items: List<StickerPackItemEntity>): Library {
        val byId = all.associateBy { it.id }
        val recent = all.filter { it.usedAt > 0 }.sortedByDescending { it.usedAt }.take(RECENT_SHOWN)
        val favorites = all.filter { it.favoriteAt > 0 }.sortedByDescending { it.favoriteAt }
        val grouped = items.groupBy { it.packId }
        val list = packs.map { p -> Pack(p, grouped[p.id].orEmpty().sortedWith(compareBy({ it.position }, { it.addedAt })).mapNotNull { byId[it.stickerId] }) }
        return Library(recent, favorites, list, byId)
    }

    // ---------------------------------------------------------------- Dateien

    /** Datei des Stickers (WebP bzw. Lottie-JSON). */
    fun file(s: StickerEntity): File = File(dir, s.id + extension(s.mime))

    /** Standbild (Lottie und animierte Sticker; für Vorschau und Datei-Angebot). */
    fun still(id: String): File = File(dir, "${id}_still.webp")

    /** Was eine Vorschau zeigt: bei Lottie das Standbild, sonst der Sticker selbst (animiert spielt er). */
    fun preview(s: StickerEntity): File = if (s.mime == Stickers.MIME_LOTTIE) still(s.id) else file(s)

    suspend fun get(id: String): StickerEntity? = dao.get(id)

    /** Sticker [id] als Bild für den Status-Editor: Standbild, bei animierten das erste Bild; null = nicht (mehr) da. */
    suspend fun image(id: String): Bitmap? = withContext(Dispatchers.IO) {
        val s = dao.get(id) ?: return@withContext null
        runCatching { StickerImages.decodeFirstFrame(preview(s).readBytes()) }.getOrNull()
    }

    /**
     * Sticker aufnehmen (oder den vorhandenen gleichen holen): [bytes] = WebP/PNG bzw. Lottie-JSON ([info] mit lottie), geprüft
     * nach Art und Größe; [still] = Standbild, sonst bei animierten das erste Bild. Emoji und Herkunft ergänzen nur, was fehlt.
     */
    suspend fun put(bytes: ByteArray, info: StickerInfo? = null, still: ByteArray? = null): StickerEntity = withContext(Dispatchers.IO) {
        val head = bytes.copyOf(minOf(bytes.size, MediaSniffer.HEAD_BYTES))
        val lottie = info?.lottie == true || Stickers.imageMime(head) == null && Stickers.looksLikeLottie(bytes)
        val mime = if (lottie) Stickers.MIME_LOTTIE else Stickers.imageMime(head) ?: throw IllegalArgumentException(Strings.get(R.string.sticker_error_unreadable))
        val limit = if (lottie) Stickers.MAX_LOTTIE_BYTES else Stickers.MAX_RECEIVED_IMAGE_BYTES
        if (bytes.size > limit) throw IllegalArgumentException(Strings.get(R.string.sticker_error_too_large))
        val id = Stickers.idOf(bytes)
        dir.mkdirs()
        val existing = dao.get(id)
        val target = File(dir, id + extension(mime))
        if (!target.isFile || target.length() != bytes.size.toLong()) writeAtomically(target, bytes)
        val animated = lottie || Stickers.isAnimatedWebp(head) || eu.threedns.meshup.files.GifMedia.looksLikeGif(head)
        val stillFile = still(id)
        if (animated && !stillFile.isFile) {
            (still ?: if (!lottie) StickerImages.still(bytes) else null)?.let { writeAtomically(stillFile, it) }
        }
        val (w, h) = if (lottie) Stickers.SIDE to Stickers.SIDE else size(bytes)
        val clean = info?.let(Stickers::clean)
        if (existing == null) {
            dao.insertIgnore(
                StickerEntity(
                    id = id, mime = mime, width = w, height = h, size = bytes.size.toLong(), animated = animated,
                    emoji = clean?.emoji, addedAt = System.currentTimeMillis(),
                    packId = clean?.packId, packName = clean?.packName, publisher = clean?.publisher,
                ),
            )
        } else if (existing.emoji == null && clean?.emoji != null) {
            dao.setEmoji(id, clean.emoji)
        }
        dao.get(id) ?: throw IllegalStateException("Sticker nicht gespeichert")
    }

    private fun size(bytes: ByteArray): Pair<Int, Int> {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        return o.outWidth.coerceAtLeast(0) to o.outHeight.coerceAtLeast(0)
    }

    /** Medium eines Stickers im Chat (Foto im Umschlag bzw. fertig geladene Datei); null = nicht (mehr) da. */
    suspend fun bytesOf(m: MessageEntity): ByteArray? = withContext(Dispatchers.IO) {
        when {
            m.kind == MessageKind.IMAGE -> m.mediaPath?.let { runCatching { File(it).readBytes() }.getOrNull() }
            m.kind == MessageKind.FILE && m.fileId != null -> runCatching {
                ByteArrayOutputStream().also { transfers().export(m.fileId, it) }.toByteArray()
            }.getOrNull()
            else -> null
        }
    }

    /** Sticker einer Nachricht in die Sammlung (ohne Favorit/Paket) – null, wenn die Nachricht keiner ist bzw. er fehlt. */
    suspend fun fromMessage(messageId: String): StickerEntity? {
        val m = repo.getMessage(messageId)?.takeIf { !it.deleted } ?: return null
        val info = Stickers.decode(m.sticker) ?: return null
        val bytes = bytesOf(m) ?: return null
        val still = if (info.lottie) m.mediaPath?.let { runCatching { File(it).readBytes() }.getOrNull() } else null
        return put(bytes, info, still)
    }

    /** ID des Stickers einer Nachricht ohne ihn zu lesen (bei Datei-Angeboten erst, wenn er da ist); null = unbekannt. */
    fun idOf(m: MessageEntity): String? = Stickers.decode(m.sticker)?.id?.takeIf { Stickers.isId(it) }

    // ---------------------------------------------------------------- Favoriten und Zuletzt

    suspend fun setFavorite(id: String, favorite: Boolean) {
        dao.setFavorite(id, if (favorite) System.currentTimeMillis() else 0)
        sync?.favoriteChanged(id, favorite)
        if (!favorite) sweep()
    }

    /** Sticker einer Nachricht zu den Favoriten bzw. heraus; false = nicht möglich (kein Sticker, Datei fehlt). */
    suspend fun setFavoriteFromMessage(messageId: String, favorite: Boolean): Boolean {
        if (!favorite) {
            val m = repo.getMessage(messageId) ?: return false
            val id = idOf(m) ?: bytesOf(m)?.let(Stickers::idOf) ?: return false
            setFavorite(id, false)
            return true
        }
        val s = fromMessage(messageId) ?: return false
        setFavorite(s.id, true)
        return true
    }

    fun isFavorite(id: String?): Flow<Boolean> = library.map { lib -> id != null && (lib.byId[id]?.favoriteAt ?: 0L) > 0 }

    suspend fun forgetRecent(id: String) {
        dao.forgetUse(id)
        sweep()
    }

    // ---------------------------------------------------------------- Pakete

    /** Neues eigenes Paket, hinten angefügt; Ersteller = eigener Name. */
    suspend fun createPack(name: String, publisher: String? = null): StickerPackEntity {
        val clean = name.trim().take(Stickers.MAX_NAME).ifEmpty { Strings.get(R.string.sticker_pack_default_name) }
        val now = System.currentTimeMillis()
        val position = (dao.packs().maxOfOrNull { it.position } ?: -1) + 1
        val pack = StickerPackEntity(UUID.randomUUID().toString(), clean, publisher?.take(Stickers.MAX_NAME), position, now, now)
        dao.upsertPack(pack)
        sync?.packChanged(pack.id, created = true)
        return pack
    }

    suspend fun renamePack(id: String, name: String) {
        val clean = name.trim().take(Stickers.MAX_NAME).takeIf { it.isNotEmpty() } ?: return
        dao.renamePack(id, clean, System.currentTimeMillis())
        sync?.packChanged(id, renamed = true)
    }

    /** Paket eine Stelle nach vorn ([up]) bzw. hinten. */
    suspend fun movePack(id: String, up: Boolean) {
        val moved = db.withWriteTransaction<Boolean> {
            val list = dao.packs().toMutableList()
            val i = list.indexOfFirst { it.id == id }
            val j = if (up) i - 1 else i + 1
            if (i < 0 || j !in list.indices) return@withWriteTransaction false
            java.util.Collections.swap(list, i, j)
            list.forEachIndexed { index, p -> if (p.position != index) dao.setPackPosition(p.id, index) }
            true
        }
        if (moved) sync?.orderChanged()
    }

    suspend fun deletePack(id: String) {
        db.withWriteTransaction {
            dao.deleteItems(id)
            dao.deletePack(id)
        }
        sync?.packDeleted(id)
        sweep()
    }

    /** Sticker [stickerId] hinten an Paket [packId]; false = Paket voll ([Stickers.MAX_PER_PACK]) bzw. unbekannt. */
    suspend fun addToPack(packId: String, stickerId: String): Boolean {
        // null = schon drin, true = eben hinzugefügt, false = nicht möglich.
        val added = db.withWriteTransaction<Boolean?> {
            dao.pack(packId) ?: return@withWriteTransaction false
            val items = dao.items(packId)
            if (items.any { it.stickerId == stickerId }) return@withWriteTransaction null
            if (items.size >= Stickers.MAX_PER_PACK) return@withWriteTransaction false
            dao.insertItem(StickerPackItemEntity(packId, stickerId, (items.maxOfOrNull { it.position } ?: -1) + 1, System.currentTimeMillis()))
            true
        }
        if (added == true) sync?.packChanged(packId, items = true, added = listOf(stickerId))
        return added != false
    }

    /** Sticker einer Nachricht in ein Paket (bzw. ein neues mit [newPackName]); liefert das Paket oder null. */
    suspend fun addMessageToPack(messageId: String, packId: String?, newPackName: String?): StickerPackEntity? {
        val s = fromMessage(messageId) ?: return null
        val pack = packId?.let { dao.pack(it) } ?: newPackName?.let { createPack(it) } ?: return null
        return pack.takeIf { addToPack(it.id, s.id) }
    }

    suspend fun removeFromPack(packId: String, stickerId: String) {
        dao.deleteItem(packId, stickerId)
        sync?.packChanged(packId, items = true)
        sweep()
    }

    /** Sticker im Paket eine Stelle nach vorn bzw. hinten. */
    suspend fun moveInPack(packId: String, stickerId: String, up: Boolean) {
        val moved = db.withWriteTransaction<Boolean> {
            val list = dao.items(packId).toMutableList()
            val i = list.indexOfFirst { it.stickerId == stickerId }
            val j = if (up) i - 1 else i + 1
            if (i < 0 || j !in list.indices) return@withWriteTransaction false
            java.util.Collections.swap(list, i, j)
            list.forEachIndexed { index, item -> if (item.position != index) dao.setItemPosition(packId, item.stickerId, index) }
            true
        }
        if (moved) sync?.packChanged(packId, items = true)
    }

    // ---------------------------------------------------------------- Pakete teilen (data.StickerPacks)

    /**
     * Paket [packId] in Chat [conversationId] teilen: eine Nachricht mit Paketkarte (ChatRepository.sendStickerPack) – alle
     * Sticker samt Medium, im Umschlag bzw. als P2P-Datei. Nicht in Netz-Chats (null). Wirft bei einem leeren oder zu großen
     * Paket (Meldung für den Nutzer).
     */
    suspend fun sharePack(conversationId: String, packId: String, replyTo: String? = null, thread: String? = null): String? {
        val pack = dao.pack(packId) ?: return null
        val file = withContext(Dispatchers.IO) {
            val data = dao.items(packId).mapNotNull { dao.get(it.stickerId) }.mapNotNull { packed(it) }
            StickerPackFile(pack.id, pack.name, pack.publisher, data.size, data)
        }
        if (file.stickers.isEmpty()) throw IllegalStateException(Strings.get(R.string.sticker_pack_error_empty))
        val full = withContext(Dispatchers.Default) { StickerPacks.encode(file) }
        if (full.size > StickerPacks.MAX_FILE_BYTES) throw IllegalStateException(Strings.get(R.string.sticker_pack_error_too_large))
        return repo.sendStickerPack(
            conversationId,
            full,
            preview = { withContext(Dispatchers.Default) { StickerPacks.encode(previewOf(file)) } },
            label = StickerPacks.label(pack.name),
            fallback = StickerPacks.fallbackText(pack.name, file.count),
            replyTo = replyTo,
            thread = thread,
        )
    }

    /** Sticker [s] samt Medium für ein Paket bzw. den Abgleich (Lottie gepackt, mit Standbild); null = Datei fehlt. */
    internal fun packed(s: StickerEntity): StickerData? {
        val bytes = runCatching { file(s).readBytes() }.getOrNull() ?: return null
        val still = if (s.mime == Stickers.MIME_LOTTIE) runCatching { still(s.id).readBytes() }.getOrNull() else null
        return StickerPacks.pack(s.id, s.mime, bytes, still, s.emoji)
    }

    /** Vorschau eines Pakets für die Karte: die ersten Sticker verkleinert (WebP), solange das Paket als Datei unterwegs ist. */
    private fun previewOf(file: StickerPackFile): StickerPackFile {
        val previews = file.stickers.asSequence().mapNotNull { previewImage(it) }.take(StickerPacks.PREVIEW_COUNT).toList()
        return file.copy(stickers = previews, preview = true)
    }

    private fun previewImage(d: StickerData): StickerData? {
        val u = StickerPacks.unpack(d) ?: return null
        val source = if (u.mime == Stickers.MIME_LOTTIE) u.still ?: return null else u.bytes
        val bitmap = StickerImages.decodeFirstFrame(source, StickerPacks.PREVIEW_SIDE) ?: return null
        val webp = runCatching { StickerImages.encodeWebp(bitmap, StickerPacks.MAX_PREVIEW_BYTES) }.getOrNull() ?: return null
        return StickerData(Stickers.idOf(webp), Stickers.MIME_WEBP, webp, emoji = u.emoji)
    }

    /** Was die Paketkarte einer Nachricht zeigt: [id] = das Paket hier (zum Vergleich „schon hinzugefügt“), die ersten Sticker. */
    class PackCard(val id: String, val name: String, val publisher: String?, val count: Int, val previews: List<Bitmap>)

    private val cards = android.util.LruCache<String, PackCard>(16)

    /** Paketkarte der Nachricht [m] (MessageKind.STICKER_PACK); null = Paketdatei fehlt bzw. unlesbar. */
    suspend fun packCard(m: MessageEntity): PackCard? = withContext(Dispatchers.IO) {
        val path = m.mediaPath ?: return@withContext null
        cards.get(path)?.let { return@withContext it }
        val head = StickerPacks.decode(runCatching { File(path).readBytes() }.getOrNull()) ?: return@withContext null
        val previews = head.stickers.asSequence().mapNotNull { d ->
            val u = StickerPacks.unpack(d) ?: return@mapNotNull null
            val source = if (u.mime == Stickers.MIME_LOTTIE) u.still else u.bytes
            source?.let { StickerImages.decodeFirstFrame(it, CARD_SIDE) }
        }.take(StickerPacks.PREVIEW_COUNT).toList()
        PackCard(localIdOf(m, head), head.name, head.publisher, head.count, previews).also { cards.put(path, it) }
    }

    /** Gibt es das Paket [id] hier (Paketkarte: „Hinzugefügt“)? */
    suspend fun hasPack(id: String): Boolean = dao.pack(id) != null

    /** [index]-tes Vorschaubild der Paketkarte als PNG (für den Computer); null = gibt es nicht. */
    suspend fun packPreviewPng(m: MessageEntity, index: Int): ByteArray? {
        val bitmap = packCard(m)?.previews?.getOrNull(index) ?: return null
        return withContext(Dispatchers.Default) { ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
    }

    /** Paket-ID hier zu einer Paketnachricht: das eigene Paket selbst bzw. vom Absender abgeleitet (StickerPacks.localId). */
    private fun localIdOf(m: MessageEntity, head: StickerPackFile): String = if (m.outgoing) head.id else StickerPacks.localId(m.senderKey, head.id)

    /**
     * „Hinzufügen“ an einer Paketkarte: legt das Paket hier an (alle brauchbaren Sticker, StickerPacks.unpack) und gleicht es mit
     * den anderen eigenen Geräten ab; schon vorhanden, bleibt es, wie es ist. Ein Paket als Datei muss vollständig geladen sein.
     * Wirft mit einer Meldung für den Nutzer, wenn es nicht geht.
     */
    suspend fun importPack(messageId: String): StickerPackEntity {
        val unavailable = { IllegalStateException(Strings.get(R.string.sticker_pack_unavailable)) }
        val m = repo.getMessage(messageId)?.takeIf { it.kind == MessageKind.STICKER_PACK && !it.deleted } ?: throw unavailable()
        val head = withContext(Dispatchers.IO) { StickerPacks.decode(m.mediaPath?.let { runCatching { File(it).readBytes() }.getOrNull() }) } ?: throw unavailable()
        val localId = localIdOf(m, head)
        dao.pack(localId)?.let { return it }
        val bytes = withContext(Dispatchers.IO) {
            val fileId = m.fileId
            when {
                fileId == null -> runCatching { File(m.mediaPath!!).readBytes() }.getOrNull()
                !transfers().complete(fileId) -> throw IllegalStateException(Strings.get(R.string.sticker_pack_error_loading))
                else -> runCatching { ByteArrayOutputStream().also { transfers().export(fileId, it) }.toByteArray() }.getOrNull()
            }
        } ?: throw unavailable()
        val file = withContext(Dispatchers.Default) { StickerPacks.decode(bytes) }?.takeIf { !it.preview && it.id == head.id } ?: throw unavailable()
        val unpacked = withContext(Dispatchers.Default) { file.stickers.mapNotNull { StickerPacks.unpack(it) } }
        val stickers = unpacked.mapNotNull { u ->
            runCatching { put(u.bytes, StickerInfo(emoji = u.emoji, lottie = u.mime == Stickers.MIME_LOTTIE), u.still) }.getOrNull()
        }.distinctBy { it.id }.take(Stickers.MAX_PER_PACK)
        if (stickers.isEmpty()) throw unavailable()
        val now = System.currentTimeMillis()
        var created = false
        val pack = db.withWriteTransaction<StickerPackEntity> {
            dao.pack(localId) ?: StickerPackEntity(localId, file.name, file.publisher, (dao.packs().maxOfOrNull { it.position } ?: -1) + 1, now, now).also { p ->
                dao.upsertPack(p)
                stickers.forEachIndexed { i, s -> dao.insertItem(StickerPackItemEntity(localId, s.id, i, now)) }
                created = true
            }
        }
        if (created) sync?.packChanged(localId, created = true, added = stickers.map { it.id })
        return pack
    }

    // ---------------------------------------------------------------- Erstellen und Senden

    /**
     * Fertig bearbeitetes Motiv (durchsichtiger Hintergrund) als Sticker speichern: eingepasst auf 512×512, WebP ≤ 100 KiB
     * ([StickerImages]). [favorite] bzw. [packId]: wohin; ohne beides landet er in den Favoriten.
     */
    suspend fun create(motif: Bitmap, emoji: String?, outline: Boolean, packId: String?, favorite: Boolean): StickerEntity {
        val bytes = withContext(Dispatchers.Default) { StickerImages.encodeWebp(StickerImages.compose(motif, outline)) }
        return save(bytes, emoji, packId, favorite)
    }

    /** Fertige Sticker-Bytes ablegen (siehe [create]); Emoji ersetzt ein vorhandenes, wenn angegeben. */
    suspend fun save(bytes: ByteArray, emoji: String?, packId: String?, favorite: Boolean): StickerEntity {
        val clean = emoji?.trim()?.take(Stickers.MAX_EMOJI)?.takeIf { it.isNotEmpty() }
        val s = put(bytes, StickerInfo(emoji = clean))
        if (clean != null && s.emoji != clean) dao.setEmoji(s.id, clean)
        if (packId != null) addToPack(packId, s.id)
        if (favorite || packId == null) {
            dao.setFavorite(s.id, System.currentTimeMillis())
            sync?.favoriteChanged(s.id, true)
        }
        saved.value = Saved(s.id, System.currentTimeMillis())
        return dao.get(s.id) ?: s
    }

    /**
     * Gespeicherten Sticker [id] in Chat [conversationId] senden (ChatRepository.sendSticker); er rückt in „Zuletzt benutzt“
     * nach vorn. Ein eigenes Paket, in dem er steckt, geht mit Namen und Ersteller mit.
     */
    suspend fun send(conversationId: String, id: String, replyTo: String? = null, thread: String? = null): String? {
        val s = dao.get(id) ?: return null
        val still = withContext(Dispatchers.IO) { still(s.id).takeIf { it.isFile }?.readBytes() }
        // Lottie nimmt kein Netz an (die Bridge lehnt ab): dorthin das Standbild als gewöhnlicher Sticker.
        val asStill = s.mime == Stickers.MIME_LOTTIE && repo.getConversation(conversationId)?.type == eu.threedns.meshup.data.db.ConversationType.NETWORK
        if (asStill && still == null) throw IllegalStateException(Strings.get(R.string.sticker_error_unavailable))
        val bytes = if (asStill) still!! else withContext(Dispatchers.IO) { runCatching { file(s).readBytes() }.getOrNull() } ?: return null
        val pack = dao.packs().firstOrNull { p -> dao.items(p.id).any { it.stickerId == id } }
        val info = StickerInfo(
            id = s.id,
            emoji = s.emoji,
            animated = s.animated && !asStill,
            lottie = s.mime == Stickers.MIME_LOTTIE && !asStill,
            packId = pack?.id ?: s.packId,
            packName = pack?.name ?: s.packName,
            publisher = pack?.publisher ?: s.publisher,
        )
        val (w, h) = if (asStill) size(bytes) else (s.width.takeIf { it > 0 } ?: Stickers.SIDE) to (s.height.takeIf { it > 0 } ?: Stickers.SIDE)
        val messageId = repo.sendSticker(conversationId, bytes, info, w, h, replyTo, still.takeIf { !asStill }, thread)
        if (messageId != null) {
            dao.setUsed(id, System.currentTimeMillis())
            sweep()
        }
        return messageId
    }

    /** Sticker [ids] in einem Status verwendet: Sie rücken in „Zuletzt benutzt“ nach vorn wie nach dem Senden. */
    suspend fun markUsed(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        ids.forEach { dao.setUsed(it, now) }
        sweep()
    }

    /** Bild als Sticker senden, ohne es zu sammeln ([favorite] false) – etwa „Als Sticker“ im Sendedialog; es landet in „Zuletzt“. */
    suspend fun createAndSend(
        conversationId: String,
        motif: Bitmap,
        emoji: String?,
        outline: Boolean,
        replyTo: String?,
        favorite: Boolean = false,
        packId: String? = null,
        /** Im Thread mit dieser Wurzel (data.Threads). */
        thread: String? = null,
    ): String? {
        val bytes = withContext(Dispatchers.Default) { StickerImages.encodeWebp(StickerImages.compose(motif, outline)) }
        val s = put(bytes, StickerInfo(emoji = emoji?.trim()?.take(Stickers.MAX_EMOJI)?.takeIf { it.isNotEmpty() }))
        if (packId != null) addToPack(packId, s.id)
        if (favorite) {
            dao.setFavorite(s.id, System.currentTimeMillis())
            sync?.favoriteChanged(s.id, true)
        }
        return send(conversationId, s.id, replyTo, thread)
    }

    /**
     * Aufräumen: Sticker, die nichts mehr hält, samt Dateien – nicht, was jünger als [ORPHAN_GRACE_MS] ist: Zwischen [put] und
     * Favorit, Paket bzw. „benutzt“ (Paket importieren, erstellen und senden) hält einen neuen Sticker noch nichts.
     */
    suspend fun sweep() = withContext(Dispatchers.IO) {
        val ids = dao.orphans(RECENT_MAX, orphanCutoff(System.currentTimeMillis()))
        if (ids.isEmpty()) return@withContext
        val rows = ids.mapNotNull { dao.get(it) }
        dao.delete(ids)
        rows.forEach { s ->
            file(s).delete()
            still(s.id).delete()
        }
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    companion object {
        const val DIR = "stickers"

        /** Kantenlänge der Vorschaubilder auf der Paketkarte (Pixel). */
        private const val CARD_SIDE = 128

        /** So viele zuletzt gesendete zeigt der Reiter. */
        const val RECENT_SHOWN = 24

        /** So viele zuletzt gesendete bleiben gespeichert (auch ohne Favorit/Paket). */
        const val RECENT_MAX = 30

        /** So lange bleibt ein neu aufgenommener Sticker, auch wenn ihn (noch) nichts hält ([sweep]). */
        const val ORPHAN_GRACE_MS = 10 * 60_000L

        /** Aufgeräumt wird nur, was vor diesem Zeitpunkt aufgenommen wurde; eine Zeit aus der Zukunft (Uhr verstellt) gilt nie als alt. */
        fun orphanCutoff(now: Long): Long = now - ORPHAN_GRACE_MS

        fun extension(mime: String): String = when (mime) {
            Stickers.MIME_LOTTIE -> ".json"
            Stickers.MIME_PNG -> ".png"
            "image/jpeg" -> ".jpg"
            "image/gif" -> ".gif"
            else -> ".webp"
        }
    }
}
