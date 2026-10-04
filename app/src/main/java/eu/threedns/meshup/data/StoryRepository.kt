package eu.threedns.meshup.data

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.data.db.StoryViewEntity
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.MediaPreparation
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.files.PreparationProgress
import eu.threedns.meshup.files.VideoPresets
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Status (Stories): eigene posten, die von Kontakten empfangen, nach 24 Stunden aufräumen.
 * Ein Status geht als eigener Umschlag an jeden Kontakt, der ihn sehen darf ([StoryPrivacy]);
 * Videos kommen wie Videonachrichten P2P in Blöcken. Status wecken niemanden per Push.
 *
 * Mehrgeräte Phase 4: Eigene Status, ihr Löschen und das eigene Ansehen bzw. Liken fremder Status gleichen sich mit den
 * anderen eigenen Geräten ab (Payload.Own) – ein Status, der auf einem Gerät gepostet wird, steht auf allen als eigener.
 */
class StoryRepository(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val identities: Identities,
    private val outbox: Outbox,
    private val media: MediaFiles,
    private val compressor: MediaCompressor,
    /** Videostatus umwandeln unter dem Vordergrunddienst, mit Fortschritt und „Abbrechen“. */
    private val prep: MediaPreparation,
    private val transfers: () -> FileTransfers,
) {
    private val stories = db.stories()
    private val contacts = db.contacts()
    val myKey: String = identities.mainKey

    /** Fortschritt beim Vorbereiten eines Videostatus (0..1); null = nichts unterwegs. */
    private val _uploading = MutableStateFlow<Float?>(null)
    val uploading: StateFlow<Float?> = _uploading.asStateFlow()

    /** Aufrufe und Likes nacheinander zusammenführen (Handy und Computer können gleichzeitig liken). */
    private val viewLock = Mutex()

    /** Kontakte, die ein anderes eigenes Gerät gespeichert hat: Ihre laufenden Status liefert jenes nach, nicht dieses. */
    private val skipShare: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Mehrgeräte: Kontakt [key] wurde auf einem anderen eigenen Gerät gespeichert (siehe [shareWithNewContacts]). */
    fun skipShareFor(key: String) {
        skipShare += key
    }

    fun observeAll(): Flow<List<StoryEntity>> = stories.observeAll()

    /** Wer meine Status angesehen hat (samt Likes). */
    fun observeOwnViews(): Flow<List<StoryViewEntity>> = stories.observeViewsOf(myKey)

    /** IDs der fremden Status, denen ich ein Like gegeben habe. */
    fun observeMyLikes(): Flow<Set<String>> = stories.observeLikedBy(myKey).map { it.toSet() }

    suspend fun get(id: String): StoryEntity? = stories.get(id)

    // ---------------------------------------------------------------- Posten

    /** Foto (Text, Zeichnungen und Emojis schon eingebrannt). */
    suspend fun postImage(bitmap: Bitmap, caption: String?): String {
        val image = withContext(Dispatchers.Default) { media.encodeStory(bitmap) }
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val story = StoryEntity(
            id = id,
            authorKey = myKey,
            kind = StoryKind.IMAGE,
            text = clean(caption),
            mediaPath = media.saveMessageImage("story_$id", image.bytes),
            width = image.width,
            height = image.height,
            createdAt = now,
            sentAt = now,
            expiresAt = now + Stories.TTL_MS,
            viewed = true,
        )
        stories.insert(story)
        distribute(
            id,
            Payload.Story(id, now, StoryKind.IMAGE, story.text, image = image.bytes, width = image.width, height = image.height, expiresInMs = Stories.TTL_MS),
        )
        return id
    }

    /** Textstatus; [textScale]: Schriftgröße relativ zur automatischen (per Pinch gewählt, 1 = automatisch). */
    suspend fun postText(text: String, background: Int, font: Int, textScale: Float = 1f): String? {
        val body = clean(text) ?: return null
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val bg = background.takeIf { it in Stories.BACKGROUNDS } ?: Stories.BACKGROUNDS.first()
        val f = font.coerceIn(0, Stories.FONTS - 1)
        val scale = Stories.textScale(textScale)
        stories.insert(
            StoryEntity(
                id = id,
                authorKey = myKey,
                kind = StoryKind.TEXT,
                text = body,
                background = bg,
                font = f,
                textScale = scale,
                createdAt = now,
                sentAt = now,
                expiresAt = now + Stories.TTL_MS,
                viewed = true,
            ),
        )
        distribute(id, Payload.Story(id, now, StoryKind.TEXT, body, background = bg, font = f, expiresInMs = Stories.TTL_MS, textScale = scale))
        return id
    }

    /**
     * Video: auf 720p umkodieren, auf [Stories.MAX_VIDEO_MS] kürzen und [overlay] einbrennen,
     * dann P2P anbieten – unter dem Vordergrunddienst ([MediaPreparation]), damit Android die App
     * dabei nicht beendet. [uploading] 0..1 beim Umkodieren.
     */
    suspend fun postVideo(uri: Uri, overlay: Bitmap?, caption: String?): String? {
        _uploading.value = 0f
        try {
            return prep.item(PreparationProgress.Kind.STATUS, null) { report ->
                prepareVideo(uri, overlay, caption, report) { _uploading.value = it }
            }
        } finally {
            _uploading.value = null
        }
    }

    /** [report]: Fortschritt für die Benachrichtigung – Umwandeln fast alles, Verschlüsseln den Rest. */
    private suspend fun prepareVideo(uri: Uri, overlay: Bitmap?, caption: String?, report: (Float) -> Unit, uploading: (Float) -> Unit): String? {
        val onProgress = { p: Float ->
            uploading(p)
            report(p * 0.95f)
        }
        val info = withContext(Dispatchers.IO) { compressor.probe(uri) } ?: return null
        val plan = VideoPresets.plan(info, MediaQuality.MEDIUM).copy(transcode = true)
        val clip = if (info.durationMs > Stories.MAX_VIDEO_MS) Stories.MAX_VIDEO_MS else 0L
        val video = try {
            compressor.transcode(uri, info, plan, overlay = overlay, clipMs = clip, onProgress = onProgress)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Hardware-Decoder gescheitert, versuche Software-Decoder: ${e.message}")
            compressor.transcode(uri, info, plan, softwareDecoder = true, overlay = overlay, clipMs = clip, onProgress = onProgress)
        }
        try {
            val id = UUID.randomUUID().toString()
            val fileUri = Uri.fromFile(video)
            val thumb = withContext(Dispatchers.IO) { compressor.thumbnail(fileUri, "video/mp4") }
            val probed = withContext(Dispatchers.IO) { compressor.probe(fileUri) }
            val input = withContext(Dispatchers.IO) { video.inputStream() }
            val offer = transfers().prepareOutgoing(input, "Status_$id.mp4", "video/mp4", video.length(), Stories.envelopeTag(id)) {
                report(0.95f + it * 0.05f)
            }.copy(
                thumbnail = thumb?.first,
                width = probed?.width ?: plan.width,
                height = probed?.height ?: plan.height,
                durationMs = (probed?.durationMs ?: clip.takeIf { it > 0 } ?: info.durationMs).toInt(),
            )
            val now = System.currentTimeMillis()
            val story = StoryEntity(
                id = id,
                authorKey = myKey,
                kind = StoryKind.VIDEO,
                text = clean(caption),
                mediaPath = thumb?.first?.let { media.saveThumbnail("story_$id", it) },
                fileId = offer.fileId.toHex(),
                width = offer.width,
                height = offer.height,
                durationMs = offer.durationMs,
                createdAt = now,
                sentAt = now,
                expiresAt = now + Stories.TTL_MS,
                viewed = true,
            )
            stories.insert(story)
            distribute(
                id,
                Payload.Story(id, now, StoryKind.VIDEO, story.text, file = offer, width = offer.width, height = offer.height, durationMs = offer.durationMs, expiresInMs = Stories.TTL_MS),
            )
            return id
        } finally {
            video.delete()
        }
    }

    /** Eigenen Status löschen – auch bei allen, die ihn bekommen haben. */
    suspend fun delete(id: String) {
        val story = stories.get(id)?.takeIf { it.authorKey == myKey } ?: return
        remove(listOf(story))
        val payload = Payload.StoryDelete(listOf(id))
        // Auch auf den anderen eigenen Geräten weg (mirror).
        outbox.announce(outbox.sealToChat(null, recipients(), payload, messageId = Stories.envelopeTag(id), ttlMillis = Stories.TTL_MS, mirror = true).all)
    }

    /** Fremden Status angesehen: merken und – mit Lesebestätigungen – dem Verfasser sagen. */
    suspend fun markViewed(id: String) {
        val story = stories.get(id) ?: return
        if (story.authorKey == myKey || story.viewed) return
        stories.markViewed(id)
        val payload = Payload.StoryView(originalId(story), System.currentTimeMillis())
        val ttl = (story.expiresAt - System.currentTimeMillis()).coerceIn(60_000L, Stories.TTL_MS)
        // Mehrgeräte: auf den anderen eigenen Geräten auch angesehen – unabhängig von Lesebestätigungen.
        syncOwn(story, payload, ttl)
        // Wie bei WhatsApp: ohne Lesebestätigungen sieht man auch selbst nicht, wer angesehen hat.
        if (!settings.settings.value.readReceipts) return
        outbox.announce(outbox.seal(story.authorKey, payload, messageId = Stories.envelopeTag(story.id), ttlMillis = ttl))
    }

    /** Eigenes Ansehen bzw. Like eines fremden Status an die anderen eigenen Geräte (Verfasser als Chat). */
    private suspend fun syncOwn(story: StoryEntity, payload: Payload.StoryView, ttl: Long) {
        val ids = runCatching { outbox.sealOwn(story.authorKey, eu.threedns.meshup.mesh.protocol.Codec.encodePayload(payload), ttlMillis = ttl) }
            .getOrDefault(emptyList())
        outbox.announce(ids)
    }

    /**
     * Fremden Status liken bzw. das Like zurücknehmen (das Herz im Betrachter). Geht als neuer StoryView mit
     * späterem Zeitpunkt an den Verfasser; ohne Verbindung wartet der Umschlag und wird nachgeschickt. Anders
     * als das bloße Ansehen auch ohne Lesebestätigungen – ein Like ist wie eine Antwort eine bewusste Geste.
     */
    suspend fun setLiked(id: String, liked: Boolean) {
        viewLock.withLock {
            val story = stories.get(id) ?: return
            if (story.authorKey == myKey || identities.isMine(story.authorKey)) return
            val old = stories.view(id, myKey)
            if ((old?.liked ?: false) == liked) return
            val now = System.currentTimeMillis()
            val at = Stories.nextLikeAt(old?.likedAt ?: 0, now)
            stories.upsertView(StoryViewEntity(id, myKey, old?.viewedAt ?: now, liked, at))
            val ttl = (story.expiresAt - now).coerceIn(60_000L, Stories.TTL_MS)
            val payload = Payload.StoryView(originalId(story), at, liked)
            outbox.announce(outbox.seal(story.authorKey, payload, messageId = Stories.envelopeTag(story.id), ttlMillis = ttl))
            syncOwn(story, payload, ttl)
        }
    }

    /** Wer meinen Status sehen darf: gespeicherte, nicht blockierte Kontakte nach [StoryPrivacy]. */
    suspend fun recipients(): List<String> {
        val s = settings.settings.value
        val saved = contacts.savedUnblocked().map { it.key }.filterNot { identities.isMine(it) }
        return when (s.storyPrivacy) {
            StoryPrivacy.EXCEPT -> saved.filter { it !in s.storyExcept }
            StoryPrivacy.ONLY -> saved.filter { it in s.storyOnly }
            else -> saved
        }
    }

    /**
     * An alle, die ihn sehen dürfen – von einem Zweitgerät an ältere Kontakte gesammelt über das Hauptgerät (ein Umschlag) –
     * und an die anderen eigenen Geräte, die ihn als eigenen zeigen (mirror).
     */
    private suspend fun distribute(storyId: String, payload: Payload.Story) {
        val ids = outbox.sealToChat(null, recipients(), payload, messageId = Stories.envelopeTag(storyId), ttlMillis = Stories.TTL_MS, mirror = true).all
        outbox.announce(ids)
    }

    /**
     * Laufende eigene Status an [key] nachliefern – wie bei WhatsApp sieht ein neuer Kontakt auch,
     * was vor dem Hinzufügen gepostet wurde. Nur, wenn er sie nach [StoryPrivacy] sehen darf.
     */
    suspend fun shareActiveWith(key: String) {
        if (key !in recipients()) return
        val now = System.currentTimeMillis()
        val ids = stories.byAuthor(myKey)
            .filter { it.expiresAt - now >= MIN_RESEND_MS }
            .sortedBy { it.createdAt }
            .flatMap { s ->
                val remaining = s.expiresAt - now
                val payload = payloadOf(s, remaining) ?: return@flatMap emptyList()
                outbox.seal(key, payload, messageId = Stories.envelopeTag(s.id), ttlMillis = remaining)
            }
        if (ids.isNotEmpty()) Log.i(TAG, "${ids.size} laufende Status an ${key.take(8)} nachgeliefert")
        outbox.announce(ids)
    }

    /**
     * Mehrgeräte Phase 5b: laufende Status an das eigene Gerät [device], das gerade gekoppelt wird – sie kommen nicht mit
     * der Kopplungsdatei (dort fehlen Status ganz). Eigene als eigene (Abgleich), die der Kontakte, als kämen sie von ihnen
     * (Brücke, ohne Benachrichtigung), samt eigenem Ansehen und Like. Videos nur als Manifest, die Blöcke kommen per P2P.
     * Die Umschläge leben so lange wie der Status. Liefert die Umschläge (zum Verschicken).
     */
    suspend fun shareActiveWithOwnDevice(device: String): List<String> {
        val now = System.currentTimeMillis()
        val ids = mutableListOf<String>()
        for (s in stories.active(now)) {
            val remaining = s.expiresAt - now
            if (remaining < MIN_RESEND_MS) continue
            val payload = ownDevicePayload(s, remaining) ?: continue
            val tag = Stories.envelopeTag(s.id)
            runCatching {
                if (s.authorKey == myKey) {
                    ids += outbox.syncOwnTo(device, null, payload, tag = tag, ttlMillis = remaining)
                } else {
                    val bridged = Payload.Bridged(s.authorKey, s.authorKey, eu.threedns.meshup.mesh.protocol.Codec.encodePayload(payload), quiet = true)
                    ids += outbox.sealToOwnDevice(device, bridged, remaining)
                    if (s.viewed) {
                        val liked = stories.view(s.id, myKey)
                        val view = Payload.StoryView(originalId(s), liked?.likedAt?.takeIf { it > 0 } ?: now, liked?.liked)
                        ids += outbox.syncOwnTo(device, s.authorKey, view, ttlMillis = remaining)
                    }
                }
            }.onFailure { Log.w(TAG, "Status ${s.id.take(8)} nicht an das neue Gerät: ${it.message}") }
        }
        if (ids.isNotEmpty()) Log.i(TAG, "Laufende Status an das neue Gerät ${device.take(8)} (${ids.size} Umschläge)")
        return ids
    }

    /** Inhalt eines laufenden Status für ein eigenes Gerät – Videos auch, wenn die Blöcke hier (noch) nicht alle da sind. */
    private suspend fun ownDevicePayload(s: StoryEntity, remaining: Long): Payload.Story? {
        val id = originalId(s)
        return when (s.kind) {
            StoryKind.TEXT -> Payload.Story(id, s.sentAt, StoryKind.TEXT, s.text, background = s.background, font = s.font, expiresInMs = remaining, textScale = s.textScale)
            StoryKind.IMAGE -> media.read(s.mediaPath)?.let { bytes ->
                Payload.Story(id, s.sentAt, StoryKind.IMAGE, s.text, image = bytes, width = s.width, height = s.height, expiresInMs = remaining)
            }
            StoryKind.VIDEO -> db.files().get(s.fileId ?: return null)?.let { f ->
                val offer = FileOffer(f.fileId.hexToBytes(), f.name, f.mime, f.size, f.chunkSize, f.key, f.hashes, media.read(s.mediaPath), s.width, s.height, s.durationMs)
                Payload.Story(id, s.sentAt, StoryKind.VIDEO, s.text, file = offer, width = s.width, height = s.height, durationMs = s.durationMs, expiresInMs = remaining)
            }
            else -> null
        }
    }

    /**
     * Neu gespeicherte oder entsperrte Kontakte bekommen die laufenden Status nachgeliefert.
     * Läuft, solange der Prozess lebt; der erste Stand gilt als bekannt.
     */
    suspend fun shareWithNewContacts() {
        var known: Set<String>? = null
        contacts.observeSaved()
            .map { list -> list.filterNot { it.blocked }.map { it.key }.toSet() }
            .distinctUntilChanged()
            .collect { keys ->
                val added = known?.let { keys - it }.orEmpty()
                known = keys
                for (key in added) {
                    // Auf einem anderen eigenen Gerät gespeichert: Das liefert nach.
                    if (skipShare.remove(key)) continue
                    runCatching { shareActiveWith(key) }.onFailure { Log.w(TAG, "Status nachliefern", it) }
                }
            }
    }

    /** Umschlag-Inhalt eines eigenen Status mit der verbleibenden Laufzeit. */
    private suspend fun payloadOf(s: StoryEntity, remaining: Long): Payload.Story? = when (s.kind) {
        StoryKind.TEXT -> Payload.Story(s.id, s.sentAt, StoryKind.TEXT, s.text, background = s.background, font = s.font, expiresInMs = remaining, textScale = s.textScale)
        StoryKind.IMAGE -> media.read(s.mediaPath)?.let { bytes ->
            Payload.Story(s.id, s.sentAt, StoryKind.IMAGE, s.text, image = bytes, width = s.width, height = s.height, expiresInMs = remaining)
        }
        StoryKind.VIDEO -> videoOffer(s)?.let { offer ->
            Payload.Story(s.id, s.sentAt, StoryKind.VIDEO, s.text, file = offer, width = s.width, height = s.height, durationMs = s.durationMs, expiresInMs = remaining)
        }
        else -> null
    }

    /** Manifest des schon zerlegten Videos – die Blöcke liegen noch im eigenen Speicher. */
    private suspend fun videoOffer(s: StoryEntity): FileOffer? {
        val f = db.files().get(s.fileId ?: return null)?.takeIf { it.complete } ?: return null
        return FileOffer(
            fileId = f.fileId.hexToBytes(),
            name = f.name,
            mime = f.mime,
            size = f.size,
            chunkSize = f.chunkSize,
            key = f.key,
            hashes = f.hashes,
            thumbnail = media.read(s.mediaPath),
            width = s.width,
            height = s.height,
            durationMs = s.durationMs,
        )
    }

    private fun clean(text: String?): String? = text?.trim()?.take(Stories.MAX_TEXT)?.ifBlank { null }

    // ---------------------------------------------------------------- Empfangen

    /** Status eines Kontakts – nur von gespeicherten, nicht blockierten Kontakten. */
    suspend fun receive(senderKey: String, s: Payload.Story) {
        if (!ID.matches(s.id)) return
        val contact = contacts.get(senderKey) ?: return
        if (!contact.saved || contact.blocked) return
        val now = System.currentTimeMillis()
        val ttl = s.expiresInMs.coerceAtMost(Stories.TTL_MS)
        if (ttl <= 0) return
        // Nachgelieferte Status sind schon älter: das Alter ergibt sich aus der Restlaufzeit –
        // ohne die Uhr des Absenders.
        val postedAt = now - (Stories.TTL_MS - ttl)
        // Gleiche ID von jemand anderem: nicht verwerfen, sondern unter eigener ID ablegen.
        val existing = stories.get(s.id)
        if (existing != null && existing.authorKey == senderKey) return
        val id = if (existing == null) s.id else "${s.id}~${senderKey.take(8)}"
        if (existing != null && stories.get(id) != null) return
        val text = s.text?.take(Stories.MAX_TEXT)
        var mediaPath: String? = null
        var fileId: String? = null
        when (s.kind) {
            StoryKind.IMAGE -> {
                val bytes = s.image?.takeIf { it.size <= MediaFiles.MAX_IMAGE_BYTES * 2 } ?: return
                mediaPath = media.saveMessageImage("story_$id", bytes)
            }
            StoryKind.VIDEO -> {
                val offer = s.file?.takeIf { it.mime.startsWith("video/") } ?: return
                fileId = transfers().registerIncoming(offer, Stories.envelopeTag(id), autoDownload = offer.size <= AUTO_DOWNLOAD_BYTES) ?: return
                mediaPath = offer.thumbnail?.takeIf { it.size <= 200 * 1024 }?.let { media.saveThumbnail("story_$id", it) }
            }
            StoryKind.TEXT -> if (text.isNullOrBlank()) return
            else -> return
        }
        stories.insert(
            StoryEntity(
                id = id,
                authorKey = senderKey,
                kind = s.kind,
                text = text,
                background = s.background.takeIf { it in Stories.BACKGROUNDS } ?: Stories.BACKGROUNDS.first(),
                font = s.font.coerceIn(0, Stories.FONTS - 1),
                textScale = Stories.textScale(s.textScale),
                mediaPath = mediaPath,
                fileId = fileId,
                width = s.width.coerceIn(0, 10_000),
                height = s.height.coerceIn(0, 10_000),
                durationMs = s.durationMs.coerceIn(0, Stories.MAX_VIDEO_MS.toInt() * 2),
                createdAt = postedAt,
                sentAt = s.sentAt,
                expiresAt = now + ttl,
            ),
        )
    }

    /**
     * „Angesehen“ oder Like für einen eigenen Status – nur an die Hauptidentität (an Pseudonyme verwirft es
     * schon der IncomingHandler). Ein Like zählt immer auch als Aufruf; eine Benachrichtigung gibt es nicht.
     */
    suspend fun receiveView(senderKey: String, v: Payload.StoryView) {
        if (!ID.matches(v.storyId) || v.at <= 0) return
        val story = stories.get(v.storyId) ?: return
        if (story.authorKey != myKey || identities.isMine(senderKey)) return
        viewLock.withLock {
            val old = stories.view(story.id, senderKey)
            val merged = Stories.mergeView(old, story.id, senderKey, v.at, v.liked, System.currentTimeMillis())
            if (merged != old) stories.upsertView(merged)
        }
    }

    // ---------------------------------------------------------------- Von einem anderen eigenen Gerät (Mehrgeräte Phase 4)

    /**
     * Eigener Status, den ein anderes eigenes Gerät gepostet hat: hier ebenso als eigener, mit derselben ID und der
     * Restlaufzeit von dort. Ein Video kommt als Manifest; die Blöcke holt sich dieses Gerät per P2P. Ansichten und Likes
     * schicken die Kontakte an alle Geräte des Kontos.
     */
    suspend fun receiveOwn(s: Payload.Story) {
        if (!ID.matches(s.id) || stories.get(s.id) != null) return
        val now = System.currentTimeMillis()
        val ttl = s.expiresInMs.coerceAtMost(Stories.TTL_MS)
        if (ttl <= 0) return
        val text = s.text?.take(Stories.MAX_TEXT)
        var mediaPath: String? = null
        var fileId: String? = null
        when (s.kind) {
            StoryKind.IMAGE -> {
                val bytes = s.image?.takeIf { it.size <= MediaFiles.MAX_IMAGE_BYTES * 2 } ?: return
                mediaPath = media.saveMessageImage("story_${s.id}", bytes)
            }
            StoryKind.VIDEO -> {
                val offer = s.file?.takeIf { it.mime.startsWith("video/") } ?: return
                fileId = transfers().registerIncoming(offer, Stories.envelopeTag(s.id), autoDownload = offer.size <= AUTO_DOWNLOAD_BYTES) ?: return
                mediaPath = offer.thumbnail?.takeIf { it.size <= 200 * 1024 }?.let { media.saveThumbnail("story_${s.id}", it) }
            }
            StoryKind.TEXT -> if (text.isNullOrBlank()) return
            else -> return
        }
        val inserted = stories.insert(
            StoryEntity(
                id = s.id,
                authorKey = myKey,
                kind = s.kind,
                text = text,
                background = s.background.takeIf { it in Stories.BACKGROUNDS } ?: Stories.BACKGROUNDS.first(),
                font = s.font.coerceIn(0, Stories.FONTS - 1),
                textScale = Stories.textScale(s.textScale),
                mediaPath = mediaPath,
                fileId = fileId,
                width = s.width.coerceIn(0, 10_000),
                height = s.height.coerceIn(0, 10_000),
                durationMs = s.durationMs.coerceIn(0, Stories.MAX_VIDEO_MS.toInt() * 2),
                createdAt = now - (Stories.TTL_MS - ttl),
                sentAt = s.sentAt,
                expiresAt = now + ttl,
                viewed = true,
            ),
        )
        if (inserted == -1L) media.delete(mediaPath) else Log.i(TAG, "Eigener Status ${s.id.take(8)} von einem anderen Gerät übernommen")
    }

    /** Eigene Status anderswo gelöscht: hier ebenso. */
    suspend fun receiveOwnDelete(d: Payload.StoryDelete) {
        remove(d.ids.take(100).filter { ID.matches(it) }.mapNotNull { id -> stories.get(id)?.takeIf { it.authorKey == myKey } })
    }

    /** Status von [author] anderswo angesehen bzw. geliked ([Payload.StoryView.liked]): hier ebenso – die letzte Änderung gewinnt. */
    suspend fun receiveOwnView(author: String, v: Payload.StoryView) {
        if (!ID.matches(v.storyId) || v.at <= 0) return
        val story = stories.get(v.storyId)?.takeIf { it.authorKey == author }
            ?: stories.get("${v.storyId}~${author.take(8)}")?.takeIf { it.authorKey == author }
            ?: return
        if (!story.viewed) stories.markViewed(story.id)
        if (v.liked == null) return
        viewLock.withLock {
            val old = stories.view(story.id, myKey)
            val merged = Stories.mergeView(old, story.id, myKey, v.at, v.liked, System.currentTimeMillis())
            if (merged != old) stories.upsertView(merged)
        }
    }

    suspend fun receiveDelete(senderKey: String, d: Payload.StoryDelete) {
        val list = d.ids.take(100).filter { ID.matches(it) }.mapNotNull { id ->
            stories.get(id)?.takeIf { it.authorKey == senderKey } ?: stories.get("$id~${senderKey.take(8)}")?.takeIf { it.authorKey == senderKey }
        }
        remove(list)
    }

    // ---------------------------------------------------------------- Aufräumen

    /** Abgelaufene Status samt Bildern, Videoblöcken und Ansichten entfernen. */
    suspend fun deleteExpired(now: Long = System.currentTimeMillis()) {
        remove(stories.expired(now))
    }

    private suspend fun remove(list: List<StoryEntity>) {
        if (list.isEmpty()) return
        list.forEach { s ->
            media.delete(s.mediaPath)
            s.fileId?.let { transfers().delete(it) }
        }
        val ids = list.map { it.id }
        stories.deleteViews(ids)
        stories.delete(ids)
    }

    companion object {
        private const val TAG = "Stories"
        private val ID = Regex("^[A-Za-z0-9-]{1,64}$")
        private const val AUTO_DOWNLOAD_BYTES = 30L * 1024 * 1024
        /** Status, die gleich ablaufen, lohnen das Nachliefern nicht mehr. */
        private const val MIN_RESEND_MS = 5 * 60_000L

        /** Die ID, die der Verfasser kennt (lokal ggf. mit „~absender"). */
        fun originalId(story: StoryEntity): String = story.id.substringBefore('~')
    }
}
