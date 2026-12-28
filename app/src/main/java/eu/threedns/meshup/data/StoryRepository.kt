package eu.threedns.meshup.data

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.data.db.StoryNetLinkEntity
import eu.threedns.meshup.data.db.StoryViewEntity
import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.MediaPreparation
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.files.PreparationProgress
import eu.threedns.meshup.files.Soundtrack
import eu.threedns.meshup.files.StillVideo
import eu.threedns.meshup.files.VideoPresets
import eu.threedns.meshup.files.VideoTrim
import eu.threedns.meshup.files.withWhiteBackground
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.util.Mentions
import eu.threedns.meshup.net.LinkPreviewFetcher
import eu.threedns.meshup.net.LinkPreviewImages
import eu.threedns.meshup.net.firstUrl
import eu.threedns.meshup.networks.NetStories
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
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

/**
 * Status im Netz einer Bridge (Plan „MeshUp-Bridges“ P6) – umgesetzt von Networks, das umgekehrt die Status aus dem Netz
 * hier ablegt (siehe [StoryRepository.receiveNet]).
 */
interface NetStatusSink {
    /** Eigenen Status auch als Status im Netz senden; false, wenn es gerade nicht geht (keine Bridge, Bridge lehnt ab). */
    suspend fun postStatus(storyId: String, payload: Payload.Story): Boolean

    /**
     * Eigenen Status auch im Netz löschen – in jedem Status-Chat aus [links] (eigener aus MeshUp, über jede Nummer, über die
     * er ging) bzw. dort, wo er gepostet wurde (status.own); false, wenn die Bitte nicht überall an die Bridge ging (keine
     * Bridge, kein Status-Chat) – dann bleibt er dort bestehen.
     */
    suspend fun deleteStatus(story: StoryEntity, links: List<StoryNetLinkEntity>): Boolean

    /** Status aus dem Netz angesehen: dem Netz „gesehen“ melden (nur mit Lesebestätigungen). */
    suspend fun markStatusViewed(story: StoryEntity)
}

/**
 * Status (Stories): eigene posten, die von Kontakten empfangen, nach 24 Stunden aufräumen.
 * Ein Status geht als eigener Umschlag an jeden Kontakt, der ihn sehen darf ([StoryPrivacy]);
 * Videos kommen wie Videonachrichten P2P in Blöcken. Status wecken niemanden per Push.
 *
 * Mehrgeräte Phase 4: Eigene Status, ihr Löschen und das eigene Ansehen bzw. Liken fremder Status gleichen sich mit den
 * anderen eigenen Geräten ab (Payload.Own) – ein Status, der auf einem Gerät gepostet wird, steht auf allen als eigener.
 *
 * Linkvorschau wie an Nachrichten: Der Verfasser lädt sie zum ersten Link im Text bzw. in der Bildunterschrift und schickt
 * sie mit (Payload.Story.link) – vor dem Verteilen ([linkFor]); nachreichen wie im Chat geht nicht, ein Status ist danach
 * nicht mehr änderbar.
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

    /** Ein fremder Status ist angesehen bzw. weg (gelöscht, abgelaufen) – die Benachrichtigung „… hat dich erwähnt“ ist erledigt. */
    @Volatile
    var onSettled: (String) -> Unit = {}
    val myKey: String = identities.mainKey

    /** Fortschritt beim Vorbereiten eines Videostatus (0..1); null = nichts unterwegs. */
    private val _uploading = MutableStateFlow<Float?>(null)
    val uploading: StateFlow<Float?> = _uploading.asStateFlow()

    /** Aufrufe und Likes nacheinander zusammenführen (Handy und Computer können gleichzeitig liken). */
    private val viewLock = Mutex()

    /** Verknüpfungen eigener Status mit den Status-Chats (Bestätigung und Echo kommen nebeneinander). */
    private val netLock = Mutex()

    /**
     * Status im Netz einer Bridge (P6): eigene auch dorthin, „gesehen“ für die von dort. Wird gesetzt, sobald es
     * Networks gibt (das umgekehrt dieses Repository braucht).
     */
    @Volatile var net: NetStatusSink? = null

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

    /**
     * Foto (Text, Zeichnungen und Emojis schon eingebrannt); [alsoNet]: auch als Status im Netz einer Bridge (P6). [link]:
     * die fertige Linkvorschau aus dem Editor; [fetchLink]: sie lädt noch bzw. der Status kommt vom Computer – dann hier.
     */
    suspend fun postImage(
        bitmap: Bitmap,
        caption: String?,
        alsoNet: Boolean = false,
        link: LinkPreviewInfo? = null,
        fetchLink: Boolean = false,
        mentions: List<Mention> = emptyList(),
    ): String {
        val image = withContext(Dispatchers.Default) { media.encodeStory(bitmap) }
        val (text, mentioned) = Stories.outgoingMentions(caption, mentions, recipients().toSet())
        val preview = linkFor(text, link, fetchLink)
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val story = StoryEntity(
            id = id,
            authorKey = myKey,
            kind = StoryKind.IMAGE,
            text = text,
            mediaPath = media.saveMessageImage("story_$id", image.bytes),
            width = image.width,
            height = image.height,
            createdAt = now,
            sentAt = now,
            expiresAt = now + Stories.TTL_MS,
            viewed = true,
            noSave = noSaveNow(),
            mentions = Mentions.encode(mentioned),
        ).withLink(preview, saveLinkImage(id, preview))
        stories.insert(story)
        val payload = Payload.Story(
            id, now, StoryKind.IMAGE, story.text, image = image.bytes, width = image.width, height = image.height, expiresInMs = Stories.TTL_MS,
            link = preview, noSave = story.noSave, mentions = mentioned,
        )
        distribute(id, payload)
        if (alsoNet) postNet(id, payload)
        return id
    }

    /**
     * Textstatus; [textScale]: Schriftgröße relativ zur automatischen (per Pinch gewählt, 1 = automatisch). [link] und
     * [fetchLink] wie bei [postImage] – vom Computer immer mit [fetchLink].
     */
    suspend fun postText(
        text: String,
        background: Int,
        font: Int,
        textScale: Float = 1f,
        alsoNet: Boolean = false,
        link: LinkPreviewInfo? = null,
        fetchLink: Boolean = false,
        mentions: List<Mention> = emptyList(),
    ): String? {
        val (cleaned, mentioned) = Stories.outgoingMentions(text, mentions, recipients().toSet())
        val body = cleaned ?: return null
        val preview = linkFor(body, link, fetchLink)
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val bg = background.takeIf { it in Stories.BACKGROUNDS } ?: Stories.BACKGROUNDS.first()
        val f = font.coerceIn(0, Stories.FONTS - 1)
        val scale = Stories.textScale(textScale)
        val noSave = noSaveNow()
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
                noSave = noSave,
                mentions = Mentions.encode(mentioned),
            ).withLink(preview, saveLinkImage(id, preview)),
        )
        val payload = Payload.Story(
            id, now, StoryKind.TEXT, body, background = bg, font = f, expiresInMs = Stories.TTL_MS, textScale = scale, link = preview, noSave = noSave,
            mentions = mentioned,
        )
        distribute(id, payload)
        if (alsoNet) postNet(id, payload)
        return id
    }

    /**
     * Eigenen Status auch ins Netz einer Bridge (P6). Scheitert es, bleibt er ein MeshUp-Status; den Grund zeigt Networks
     * (Hinweis im Status-Tab).
     */
    private suspend fun postNet(id: String, payload: Payload.Story) {
        val ok = runCatching { net?.postStatus(id, payload) ?: false }.onFailure { Log.w(TAG, "Status ${id.take(8)} nicht ins Netz", it) }.getOrDefault(false)
        if (!ok) Log.i(TAG, "Status ${id.take(8)} nur in MeshUp")
    }

    /** Lädt Linkvorschauen für Status, die ohne fertige Vorschau gepostet werden (vom Computer, schnell gepostet). */
    private val previewFetcher by lazy { LinkPreviewFetcher(LinkPreviewFetcher.USER_AGENT) }

    /**
     * Linkvorschau für einen neuen eigenen Status zum ersten Link in [text] – nur mit eingeschalteten Linkvorschauen: die
     * fertige aus dem Editor ([ready], wenn sie zu diesem Link gehört), sonst mit [fetch] jetzt geladen, höchstens
     * [LINK_WAIT_MS]. Gewartet wird vor dem Verteilen; danach lässt sich ein Status nicht mehr ändern.
     */
    private suspend fun linkFor(text: String?, ready: LinkPreviewInfo?, fetch: Boolean): LinkPreviewInfo? {
        val url = text?.let { firstUrl(it) } ?: return null
        if (!settings.settings.value.linkPreviews) return null
        ready?.takeIf { it.url == url }?.let { return Stories.link(it, text) }
        if (!fetch) return null
        val loaded = withTimeoutOrNull(LINK_WAIT_MS) { previewFetcher.fetch(url) } ?: return null
        return Stories.link(LinkPreviewInfo(loaded.url, loaded.title, loaded.description, loaded.image), text)
    }

    /** Bild einer Linkvorschau als Datei, wie an Nachrichten; null ohne Bild. */
    private fun saveLinkImage(id: String, link: LinkPreviewInfo?): String? = link?.image?.let { media.saveLinkImage("story_$id", it) }

    /** Linkvorschau eines gespeicherten Status samt Bild – für Nachlieferungen und die anderen eigenen Geräte. */
    private fun linkPayload(s: StoryEntity): LinkPreviewInfo? = Stories.linkOf(s, media.read(s.linkImagePath))

    private fun StoryEntity.withLink(link: LinkPreviewInfo?, imagePath: String?): StoryEntity =
        if (link == null) this else copy(linkUrl = link.url, linkTitle = link.title, linkDescription = link.description, linkImagePath = imagePath)

    /**
     * Video: auf 720p umkodieren, auf den Ausschnitt [clip] zuschneiden (höchstens [Stories.MAX_VIDEO_MS]; ohne Ausschnitt
     * ein längeres Video auf den Anfang – [VideoTrim.forStatus]) und [overlay] einbrennen, dann P2P anbieten – unter dem
     * Vordergrunddienst ([MediaPreparation]), damit Android die App dabei nicht beendet. [uploading] 0..1 beim Umkodieren.
     */
    suspend fun postVideo(
        uri: Uri,
        overlay: Bitmap?,
        caption: String?,
        alsoNet: Boolean = false,
        link: LinkPreviewInfo? = null,
        fetchLink: Boolean = false,
        clip: ClipRange? = null,
        mentions: List<Mention> = emptyList(),
        /** Musik (3DNS Music) statt des Tons aus dem Video. */
        sound: Soundtrack? = null,
    ): String? {
        _uploading.value = 0f
        try {
            return prep.item(PreparationProgress.Kind.STATUS, null) { report ->
                prepareVideo(uri, overlay, caption, report, alsoNet, link, fetchLink, clip, mentions, sound) { _uploading.value = it }
            }
        } finally {
            _uploading.value = null
        }
    }

    /**
     * Foto- oder Textstatus mit Musik: Aus dem fertigen Bild [image] (Text, Ebenen und Musikkarte schon darauf) und dem Ausschnitt
     * [sound] wird ein Video-Status – den spielen auch ältere Versionen, Computer, iOS und andere Netze (WhatsApp) mit Ton.
     */
    suspend fun postStill(
        image: Bitmap,
        sound: Soundtrack,
        caption: String?,
        alsoNet: Boolean = false,
        link: LinkPreviewInfo? = null,
        fetchLink: Boolean = false,
        mentions: List<Mention> = emptyList(),
    ): String? {
        _uploading.value = 0f
        try {
            return prep.item(PreparationProgress.Kind.STATUS, null) { report ->
                val music = sound.limited(Stories.MAX_VIDEO_MS)
                val video = transcoding { software ->
                    compressor.stillVideo(image, music, software) {
                        _uploading.value = it
                        report(it * 0.95f)
                    }
                }
                val (width, height) = StillVideo.size(image.width, image.height)
                publishVideo(video, width, height, music.clip.lengthMs, caption, report, alsoNet, link, fetchLink, mentions)
            }
        } finally {
            _uploading.value = null
        }
    }

    /** Umwandeln mit dem Hardware-Decoder; scheitert es, noch einmal mit dem Software-Decoder ([block] mit true). */
    private suspend fun transcoding(block: suspend (Boolean) -> File): File = try {
        block(false)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Hardware-Decoder gescheitert, versuche Software-Decoder: ${e.message}")
        block(true)
    }

    /** [report]: Fortschritt für die Benachrichtigung – Umwandeln fast alles, Verschlüsseln den Rest. */
    private suspend fun prepareVideo(
        uri: Uri,
        overlay: Bitmap?,
        caption: String?,
        report: (Float) -> Unit,
        alsoNet: Boolean,
        link: LinkPreviewInfo?,
        fetchLink: Boolean,
        requested: ClipRange?,
        mentions: List<Mention>,
        sound: Soundtrack?,
        uploading: (Float) -> Unit,
    ): String? {
        val onProgress = { p: Float ->
            uploading(p)
            report(p * 0.95f)
        }
        val info = withContext(Dispatchers.IO) { compressor.probe(uri) } ?: return null
        // Der Ton behält seine kbit/s: ein Status mit Musik soll nicht schlechter klingen als die Datei.
        val plan = VideoPresets.plan(info, MediaQuality.MEDIUM)
            .copy(transcode = true, audioBitrate = VideoPresets.audioBitrateKeeping(info, MediaQuality.MEDIUM))
        val clip = VideoTrim.forStatus(requested, info.durationMs, Stories.MAX_VIDEO_MS)
        val video = transcoding { software ->
            compressor.transcode(uri, info, plan, softwareDecoder = software, overlay = overlay, clip = clip, sound = sound, onProgress = onProgress)
        }
        return publishVideo(video, plan.width, plan.height, clip?.lengthMs ?: info.durationMs, caption, report, alsoNet, link, fetchLink, mentions)
    }

    /**
     * Fertiges Video [video] als Status anbieten und verteilen; die Datei ist danach weg. [width], [height] und [durationMs] gelten,
     * falls sich das Ergebnis nicht ausmessen lässt.
     */
    private suspend fun publishVideo(
        video: File,
        width: Int,
        height: Int,
        durationMs: Long,
        caption: String?,
        report: (Float) -> Unit,
        alsoNet: Boolean,
        link: LinkPreviewInfo?,
        fetchLink: Boolean,
        mentions: List<Mention>,
    ): String? {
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
                width = probed?.width ?: width,
                height = probed?.height ?: height,
                durationMs = (probed?.durationMs ?: durationMs).toInt(),
            )
            val (text, mentioned) = Stories.outgoingMentions(caption, mentions, recipients().toSet())
            val preview = linkFor(text, link, fetchLink)
            val now = System.currentTimeMillis()
            val story = StoryEntity(
                id = id,
                authorKey = myKey,
                kind = StoryKind.VIDEO,
                text = text,
                mediaPath = thumb?.first?.let { media.saveThumbnail("story_$id", it) },
                fileId = offer.fileId.toHex(),
                width = offer.width,
                height = offer.height,
                durationMs = offer.durationMs,
                createdAt = now,
                sentAt = now,
                expiresAt = now + Stories.TTL_MS,
                viewed = true,
                noSave = noSaveNow(),
                mentions = Mentions.encode(mentioned),
            ).withLink(preview, saveLinkImage(id, preview))
            stories.insert(story)
            // Das Netz bekommt dasselbe Angebot: Das Gateway lädt die Blöcke von hier wie ein Empfänger.
            val payload = Payload.Story(
                id, now, StoryKind.VIDEO, story.text, file = offer, width = offer.width, height = offer.height, durationMs = offer.durationMs,
                expiresInMs = Stories.TTL_MS, link = preview, noSave = story.noSave, mentions = mentioned,
            )
            distribute(id, payload)
            if (alsoNet) postNet(id, payload)
            return id
        } finally {
            video.delete()
        }
    }

    /**
     * Eigenen Status löschen – auch bei allen, die ihn bekommen haben. Liefert false, wenn er auch im Netz einer Bridge
     * steht, dort aber nicht gelöscht werden konnte (er bleibt dort bestehen; der Status-Tab sagt es).
     */
    suspend fun delete(id: String): Boolean {
        val story = stories.get(id)?.takeIf { it.authorKey == myKey } ?: return true
        val links = stories.netLinks(id)
        remove(listOf(story))
        val payload = Payload.StoryDelete(listOf(id))
        // Auch auf den anderen eigenen Geräten weg (mirror). Ein im Netz geposteter (status.own) ging nie an MeshUp-Kontakte.
        // An alle gespeicherten, nicht blockierten Kontakte – nicht nur an die, die ihn nach der Status-Privatsphäre von jetzt
        // sehen dürften ([recipients]): Wer ihn beim Posten bekam und seither ausgenommen wurde, sähe ihn sonst bis zum Ablauf
        // weiter. Wer ihn nie hatte, verwirft die unbekannte ID still ([receiveDelete]).
        val targets = if (Stories.postedInNet(story)) emptyList() else deleteRecipients()
        outbox.announce(outbox.sealToChat(null, targets, payload, messageId = Stories.envelopeTag(id), ttlMillis = Stories.TTL_MS, mirror = true).all)
        // Ging er auch ins Netz einer Bridge bzw. kam er von dort: dort ebenso löschen.
        if (story.netChatId == null && links.isEmpty()) return true
        return runCatching { net?.deleteStatus(story, links) ?: false }.onFailure { Log.w(TAG, "Status ${id.take(8)} im Netz nicht gelöscht", it) }.getOrDefault(false)
    }

    /** Fremden Status angesehen: merken und – mit Lesebestätigungen – dem Verfasser sagen. */
    suspend fun markViewed(id: String) {
        val story = stories.get(id) ?: return
        if (story.authorKey == myKey || story.viewed) return
        stories.markViewed(id)
        onSettled(id)
        // Status aus dem Netz einer Bridge: „gesehen“ geht ans Netz (gleiche Regel wie bei WhatsApp); die anderen eigenen
        // Geräte erfahren es über die Bridge (NetRead wird gespiegelt), nicht über den MeshUp-Abgleich.
        if (story.network != null) {
            if (settings.settings.value.readReceipts) runCatching { net?.markStatusViewed(story) }.onFailure { Log.w(TAG, "Gesehen ans Netz", it) }
            return
        }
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
            // Likes gibt es bei Status aus anderen Netzen nicht (die Bridge lehnt Reaktionen auf Status ab).
            if (story.network != null) return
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

    /** Wer vom Löschen eines eigenen Status erfährt: alle gespeicherten, nicht blockierten Kontakte, unabhängig von [StoryPrivacy]. */
    private suspend fun deleteRecipients(): List<String> = contacts.savedUnblocked().map { it.key }.filterNot { identities.isMine(it) }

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
            // Im Netz gepostete (status.own) sind keine MeshUp-Status: wer sie sieht, bestimmt das Netz.
            .filter { it.expiresAt - now >= MIN_RESEND_MS && !Stories.postedInNet(it) }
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
            // Status aus dem Netz einer Bridge: shareNetStoriesWithOwnDevice (das Gateway schickt sie neuen Geräten nicht).
            if (s.network != null) continue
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

    /**
     * Mehrgeräte: laufende Status aus den Netzen einer Bridge (WhatsApp …) an das eigene Gerät [device] – das Gateway schickt
     * einem neuen Gerät nur Chats, Kontakte und Anmeldungen, keine Status von vorher. Je Status ein [Payload.OwnNetStory] mit
     * allem, was der Empfang vom Gateway braucht (receiveNet); Bilder klein im Inhalt, große und Videos als Angebot (die
     * Blöcke hat das Gateway, solange der Status läuft). Doppelte erkennt das Gerät an der festen ID. Liefert die Umschläge.
     */
    suspend fun shareNetStoriesWithOwnDevice(device: String): List<String> {
        val now = System.currentTimeMillis()
        val ids = mutableListOf<String>()
        val bridges = db.net().bridges().map { it.key }
        for (s in stories.active(now)) {
            val remaining = s.expiresAt - now
            if (s.network == null || remaining < MIN_RESEND_MS) continue
            val chat = s.netChatId ?: continue
            val event = s.netEventId ?: continue
            // Die Bridge steckt in der ID des Status (NetStories.storyId).
            val bridge = bridges.firstOrNull { NetStories.storyId(it, event) == s.id } ?: continue
            val story = netDevicePayload(s, remaining) ?: continue
            val payload = Payload.OwnNetStory(bridge, s.authorKey, s.network, chat, event, s.sentAt, story, viewed = s.viewed)
            runCatching { ids += outbox.syncOwnTo(device, null, payload, tag = Stories.envelopeTag(s.id), ttlMillis = remaining) }
                .onFailure { Log.w(TAG, "Status ${s.id.take(8)} aus dem Netz nicht an das eigene Gerät: ${it.message}") }
        }
        if (ids.isNotEmpty()) Log.i(TAG, "Laufende Status aus den Netzen an das eigene Gerät ${device.take(8)} (${ids.size} Umschläge)")
        return ids
    }

    /**
     * Status aus dem Netz, den das Hauptgerät nachreicht ([shareNetStoriesWithOwnDevice]): wie vom Gateway ablegen, wenn die
     * Bridge hier gekoppelt ist und Verfasser und Status-Chat zu ihr gehören; dort schon angesehen → hier auch (ohne
     * Rückmeldung ans Netz).
     */
    suspend fun receiveNetFromOwn(p: Payload.OwnNetStory) {
        if (!NetStories.fromOwnDevice(p.bridge, p.author, p.chat, p.event, myKey)) return
        if (db.net().bridge(p.bridge)?.takeIf { it.pairedAt > 0 } == null) return
        val network = p.network.lowercase().takeIf { it.isNotBlank() && it.length <= 32 } ?: return
        receiveNet(p.bridge, p.author, network, p.chat, p.event, p.at, p.story)
        if (p.viewed) stories.get(NetStories.storyId(p.bridge, p.event))?.takeIf { !it.viewed }?.let { stories.markViewed(it.id) }
    }

    /** Inhalt eines laufenden Status aus dem Netz für ein eigenes Gerät (wie ihn receiveNet vom Gateway erwartet). */
    private suspend fun netDevicePayload(s: StoryEntity, remaining: Long): Payload.Story? {
        val link = linkPayload(s)
        val thumbnail = media.read(s.mediaPath)?.takeIf { it.size <= NET_THUMBNAIL_BYTES }
        return when (s.kind) {
            StoryKind.TEXT -> Payload.Story(
                s.id, s.sentAt, StoryKind.TEXT, s.text, background = s.background, font = s.font, expiresInMs = remaining,
                textScale = s.textScale, link = link,
            )
            StoryKind.IMAGE, StoryKind.VIDEO -> {
                val f = s.fileId?.let { db.files().get(it) }
                when {
                    f != null -> Payload.Story(
                        s.id, s.sentAt, s.kind, s.text, width = s.width, height = s.height, durationMs = s.durationMs, expiresInMs = remaining, link = link,
                        file = FileOffer(f.fileId.hexToBytes(), f.name, f.mime, f.size, f.chunkSize, f.key, f.hashes, thumbnail, s.width, s.height, s.durationMs),
                    )
                    s.kind == StoryKind.IMAGE -> media.read(s.mediaPath)?.let { bytes ->
                        Payload.Story(s.id, s.sentAt, StoryKind.IMAGE, s.text, image = bytes, width = s.width, height = s.height, expiresInMs = remaining, link = link)
                    }
                    else -> null
                }
            }
            else -> null
        }
    }

    /** Inhalt eines laufenden Status für ein eigenes Gerät – Videos auch, wenn die Blöcke hier (noch) nicht alle da sind. */
    private suspend fun ownDevicePayload(s: StoryEntity, remaining: Long): Payload.Story? {
        val id = originalId(s)
        val link = linkPayload(s)
        return when (s.kind) {
            StoryKind.TEXT -> Payload.Story(
                id, s.sentAt, StoryKind.TEXT, s.text, background = s.background, font = s.font, expiresInMs = remaining, textScale = s.textScale, link = link,
                noSave = s.noSave, mentions = Mentions.decode(s.mentions),
            )
            StoryKind.IMAGE -> media.read(s.mediaPath)?.let { bytes ->
                Payload.Story(id, s.sentAt, StoryKind.IMAGE, s.text, image = bytes, width = s.width, height = s.height, expiresInMs = remaining, link = link, noSave = s.noSave, mentions = Mentions.decode(s.mentions))
            }
            StoryKind.VIDEO -> db.files().get(s.fileId ?: return null)?.let { f ->
                val offer = FileOffer(f.fileId.hexToBytes(), f.name, f.mime, f.size, f.chunkSize, f.key, f.hashes, media.read(s.mediaPath), s.width, s.height, s.durationMs)
                Payload.Story(
                    id, s.sentAt, StoryKind.VIDEO, s.text, file = offer, width = s.width, height = s.height, durationMs = s.durationMs, expiresInMs = remaining,
                    link = link, noSave = s.noSave, mentions = Mentions.decode(s.mentions),
                )
            }
            else -> null
        }
    }

    /**
     * Eben blockiert: Laufende eigene Status verschwinden bei [key] (wie bei WhatsApp). Neue bekommt er ohnehin nicht mehr
     * ([recipients]); freigegeben liefert [shareWithNewContacts] die laufenden wieder nach.
     */
    suspend fun withdrawFrom(key: String) {
        val now = System.currentTimeMillis()
        val ids = stories.byAuthor(myKey).filter { it.expiresAt > now && !Stories.postedInNet(it) }.map { it.id }
        if (ids.isEmpty()) return
        outbox.announce(outbox.seal(key, Payload.StoryDelete(ids), ttlMillis = Stories.TTL_MS))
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
        StoryKind.TEXT -> Payload.Story(
            s.id, s.sentAt, StoryKind.TEXT, s.text, background = s.background, font = s.font, expiresInMs = remaining, textScale = s.textScale, link = linkPayload(s),
            noSave = s.noSave, mentions = Mentions.decode(s.mentions),
        )
        StoryKind.IMAGE -> media.read(s.mediaPath)?.let { bytes ->
            Payload.Story(
                s.id, s.sentAt, StoryKind.IMAGE, s.text, image = bytes, width = s.width, height = s.height, expiresInMs = remaining, link = linkPayload(s),
                noSave = s.noSave, mentions = Mentions.decode(s.mentions),
            )
        }
        StoryKind.VIDEO -> videoOffer(s)?.let { offer ->
            Payload.Story(
                s.id, s.sentAt, StoryKind.VIDEO, s.text, file = offer, width = s.width, height = s.height, durationMs = s.durationMs, expiresInMs = remaining,
                link = linkPayload(s), noSave = s.noSave, mentions = Mentions.decode(s.mentions),
            )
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

    /** Neuer eigener Status: Speichern und Weiterleiten verbieten? Nach „Status-Datenschutz“ beim Posten, danach fest. */
    private fun noSaveNow(): Boolean = !settings.settings.value.storyAllowSave

    // ---------------------------------------------------------------- Empfangen

    /** Status eines Kontakts – nur von gespeicherten, nicht blockierten Kontakten. Liefert ihn, wenn er neu ist. */
    suspend fun receive(senderKey: String, s: Payload.Story): StoryEntity? {
        if (!ID.matches(s.id)) return null
        val contact = contacts.get(senderKey) ?: return null
        if (!contact.saved || contact.blocked) return null
        val now = System.currentTimeMillis()
        val ttl = s.expiresInMs.coerceAtMost(Stories.TTL_MS)
        if (ttl <= 0) return null
        // Nachgelieferte Status sind schon älter: das Alter ergibt sich aus der Restlaufzeit –
        // ohne die Uhr des Absenders.
        val postedAt = now - (Stories.TTL_MS - ttl)
        // Gleiche ID von jemand anderem: nicht verwerfen, sondern unter eigener ID ablegen.
        val existing = stories.get(s.id)
        if (existing != null && existing.authorKey == senderKey) return null
        val id = if (existing == null) s.id else "${s.id}~${senderKey.take(8)}"
        if (existing != null && stories.get(id) != null) return null
        val text = s.text?.take(Stories.MAX_TEXT)
        var mediaPath: String? = null
        var fileId: String? = null
        when (s.kind) {
            StoryKind.IMAGE -> {
                val bytes = s.image?.takeIf { it.size <= MediaFiles.MAX_IMAGE_BYTES * 2 } ?: return null
                mediaPath = media.saveMessageImage("story_$id", bytes)
            }
            StoryKind.VIDEO -> {
                val offer = s.file?.takeIf { it.mime.startsWith("video/") } ?: return null
                fileId = transfers().registerIncoming(offer, Stories.envelopeTag(id), autoDownload = offer.size <= AUTO_DOWNLOAD_BYTES) ?: return null
                mediaPath = offer.thumbnail?.takeIf { it.size <= 200 * 1024 }?.let { media.saveThumbnail("story_$id", it) }
            }
            StoryKind.TEXT -> if (text.isNullOrBlank()) return null
            else -> return null
        }
        val link = Stories.link(s.link, text)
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
                durationMs = s.durationMs.coerceIn(0, Stories.MAX_RECEIVED_VIDEO_MS.toInt()),
                createdAt = postedAt,
                sentAt = s.sentAt,
                expiresAt = now + ttl,
                noSave = s.noSave,
                mentions = Mentions.encode(Stories.receivedMentions(text, s.mentions)),
            ).withLink(link, saveLinkImage(id, link)),
        )
        return stories.get(id)?.takeIf { it.authorKey == senderKey }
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
        val link = Stories.link(s.link, text)
        val linkImagePath = saveLinkImage(s.id, link)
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
                durationMs = s.durationMs.coerceIn(0, Stories.MAX_RECEIVED_VIDEO_MS.toInt()),
                createdAt = now - (Stories.TTL_MS - ttl),
                sentAt = s.sentAt,
                expiresAt = now + ttl,
                viewed = true,
                noSave = s.noSave,
                mentions = Mentions.encode(Stories.receivedMentions(text, s.mentions)),
            ).withLink(link, linkImagePath),
        )
        if (inserted == -1L) {
            media.delete(mediaPath)
            media.delete(linkImagePath)
        } else {
            Log.i(TAG, "Eigener Status ${s.id.take(8)} von einem anderen Gerät übernommen")
        }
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
        onSettled(story.id)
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

    // ---------------------------------------------------------------- Status im Netz einer Bridge (P6)

    /** Status über die Ereignis-ID der Bridge (Antworten darauf, Aufrufe, Löschen). */
    suspend fun byNetEvent(eventId: String): StoryEntity? = stories.byNetEvent(eventId)

    /**
     * Status eines Kontakts aus dem Netz einer Bridge ([author] = x:-ID des Ghosts) im Status-Chat [netChatId]: Text mit
     * Hintergrund und Schrift, Foto (in der Nachricht oder als Angebot) bzw. Video als Angebot – das lädt erst, wenn man
     * es ansieht; das Vorschaubild ist gleich da. Läuft 24 Stunden ab der Zeit des Netzes ([at]). Keine Benachrichtigung.
     *
     * Mit [author] = eigener Schlüssel: ein eigener Status, der im Netz selbst gepostet wurde (Bridge-Link status.own, etwa
     * am Handy in WhatsApp) – er steht unter „Mein Status“ mit dem Hinweis „in WhatsApp gepostet“, „Gesehen von“ kommt aus
     * dem Netz, und er geht nie an MeshUp-Kontakte.
     */
    suspend fun receiveNet(bridgeKey: String, author: String, network: String, netChatId: String, eventId: String, at: Long, s: Payload.Story) {
        val now = System.currentTimeMillis()
        val expiresAt = NetStories.expiresAt(at, now)
        if (expiresAt <= now) return
        val id = NetStories.storyId(bridgeKey, eventId)
        if (stories.get(id) != null) return
        val text = s.text?.take(Stories.MAX_TEXT)
        var mediaPath: String? = null
        var fileId: String? = null
        when (s.kind) {
            StoryKind.IMAGE -> {
                val image = s.image
                val offer = s.file
                when {
                    image != null && image.size <= MediaFiles.MAX_IMAGE_BYTES * 2 -> mediaPath = media.saveMessageImage("story_$id", image)
                    offer != null && offer.mime.startsWith("image/") -> {
                        // Großes Bild: Angebot des Gateways (oft ohne Prüfsummen); bis es da ist, zeigt der Betrachter die Vorschau.
                        val auto = settings.settings.value.netMediaAuto && offer.size <= AUTO_DOWNLOAD_BYTES
                        fileId = transfers().registerIncoming(offer, Stories.envelopeTag(id), autoDownload = auto, verifyByKey = offer.hashes.isEmpty()) ?: return
                        mediaPath = offer.thumbnail?.takeIf { it.size <= 200 * 1024 }?.let { media.saveThumbnail("story_$id", it) }
                    }
                    else -> return
                }
            }
            StoryKind.VIDEO -> {
                val offer = s.file?.takeIf { it.mime.startsWith("video/") } ?: return
                // Video auf Abruf: Das Gateway holt es erst bei der Bridge, wenn der Betrachter es abspielt.
                fileId = transfers().registerIncoming(offer, Stories.envelopeTag(id), autoDownload = false, verifyByKey = offer.hashes.isEmpty()) ?: return
                mediaPath = offer.thumbnail?.takeIf { it.size <= 200 * 1024 }?.let { media.saveThumbnail("story_$id", it) }
            }
            StoryKind.TEXT -> if (text.isNullOrBlank()) return
            else -> return
        }
        // Linkvorschau aus dem Netz (Bridge-Link 1.10, statuspreview.v1): Das Vorschaubild von WhatsApp kann größer sein als
        // die eigenen – dann hier verkleinern.
        val link = Stories.link(s.link?.let { l -> l.copy(image = l.image?.let { if (it.size <= Stories.MAX_LINK_IMAGE) it else LinkPreviewImages.fitOrNull(it) }) }, text)
        val linkImagePath = saveLinkImage(id, link)
        val sentAt = at.takeIf { it in 1..now } ?: now
        val inserted = stories.insert(
            StoryEntity(
                id = id,
                authorKey = author,
                kind = s.kind,
                text = text,
                background = NetStories.background(s.background),
                font = NetStories.font(s.font),
                textScale = Stories.textScale(s.textScale),
                mediaPath = mediaPath,
                fileId = fileId,
                width = s.width.coerceIn(0, 10_000),
                height = s.height.coerceIn(0, 10_000),
                durationMs = s.durationMs.coerceAtLeast(0),
                createdAt = sentAt,
                sentAt = sentAt,
                expiresAt = expiresAt,
                // Eigene Status gelten als gesehen (kein Ring „neu“).
                viewed = author == myKey,
                network = network,
                netChatId = netChatId,
                netEventId = eventId,
            ).withLink(link, linkImagePath),
        )
        if (inserted == -1L) {
            media.delete(mediaPath)
            media.delete(linkImagePath)
        } else if (author == myKey) {
            Log.i(TAG, "Eigener Status ${id.take(8)} aus dem Netz ($network) übernommen")
        }
    }

    /**
     * Eigener Status ist im Netz angekommen – im Status-Chat [netChatId] (eine eigene Nummer): Bestätigung bzw. Echo der
     * Bridge mit der Kennung der Sendung ([NetStories.statusTxn]); auch das Echo einer Sendung von einem anderen eigenen
     * Gerät.
     */
    suspend fun linkNet(txn: String, netChatId: String, eventId: String?) {
        if (eventId.isNullOrBlank()) return
        val story = stories.get(NetStories.storyOfTxn(txn))?.takeIf { it.authorKey == myKey && it.network == null } ?: return
        netLock.withLock {
            val old = stories.netLinks(story.id).firstOrNull { it.netChatId == netChatId }
            if (old?.netEventId == eventId) return
            stories.upsertNetLink(StoryNetLinkEntity(story.id, netChatId, old?.txn ?: txn, eventId))
            syncNet(story.id)
        }
    }

    /** Eigener Status geht gleich in den Status-Chat [netChatId] (Kennung [txn]) – so findet die Bestätigung ihn wieder. */
    suspend fun markNetPending(storyId: String, netChatId: String, txn: String) {
        stories.get(storyId)?.takeIf { it.authorKey == myKey } ?: return
        netLock.withLock {
            if (stories.netLinks(storyId).any { it.netChatId == netChatId }) return
            stories.upsertNetLink(StoryNetLinkEntity(storyId, netChatId, txn))
            syncNet(storyId)
        }
    }

    /**
     * Die Bridge hat einen eigenen Status für den Status-Chat [netChatId] abgelehnt: über diese Nummer nicht; ging er über
     * keine, bleibt er nur in MeshUp. Liefert true, wenn es die Sendung gab.
     */
    suspend fun netFailed(txn: String, netChatId: String): Boolean {
        val storyId = NetStories.storyOfTxn(txn)
        stories.get(storyId)?.takeIf { it.authorKey == myKey } ?: return false
        return netLock.withLock {
            stories.netLinks(storyId).firstOrNull { it.netChatId == netChatId } ?: return@withLock false
            stories.deleteNetLink(storyId, netChatId)
            syncNet(storyId)
            true
        }
    }

    /** netChatId/netEventId des Status nach seinen Verknüpfungen ([NetStories.primaryLink]); keine mehr = nur in MeshUp. */
    private suspend fun syncNet(storyId: String) {
        val primary = NetStories.primaryLink(storyId, stories.netLinks(storyId))
        stories.setNet(storyId, primary?.netChatId, primary?.netEventId)
    }

    /** Kontakte im Netz haben ihre Status gelöscht ([eventIds] im Status-Chat [netChatId]). */
    suspend fun receiveNetDelete(netChatId: String, eventIds: List<String>) {
        val ids = eventIds.take(100)
        if (ids.isEmpty()) return
        remove(stories.byNetEvents(ids).filter { it.network != null && it.netChatId == netChatId })
    }

    /** [viewer] (x:-ID) hat einen eigenen Status im Netz angesehen – zählt wie ein Aufruf aus MeshUp („Gesehen von“). */
    suspend fun receiveNetView(eventId: String, viewer: String, at: Long) {
        val story = stories.byNetEvent(eventId)?.takeIf { it.authorKey == myKey } ?: return
        viewLock.withLock {
            val now = System.currentTimeMillis()
            val old = stories.view(story.id, viewer)
            val merged = Stories.mergeView(old, story.id, viewer, at.takeIf { it > 0 } ?: now, null, now)
            if (merged != old) stories.upsertView(merged)
        }
    }

    /** Status aus dem Netz auf einem anderen eigenen Gerät (bzw. im Netz selbst) angesehen: hier ebenso. */
    suspend fun receiveNetSeen(eventId: String) {
        val story = stories.byNetEvent(eventId)?.takeIf { it.network != null } ?: return
        if (!story.viewed) stories.markViewed(story.id)
    }

    /** Foto eines Status aus dem Netz ist ganz da (Angebot): das Bild ersetzt die Vorschau. */
    suspend fun onFileComplete(fileId: String) {
        val story = stories.byFile(fileId)?.takeIf { it.kind == StoryKind.IMAGE && it.network != null } ?: return
        // Entschlüsselt nur für die Dauer der Umwandlung – keine dauerhafte Klartextkopie im Cache.
        val bytes = transfers().withDecrypted(fileId) { file ->
            val bitmap = eu.threedns.meshup.files.OrientedImages.decode(file, NET_IMAGE_SIDE) ?: return@withDecrypted null
            // Als JPEG gespeichert: Durchsichtiges auf Weiß wie bei eigenen Status, nicht schwarz.
            java.io.ByteArrayOutputStream().also { bitmap.withWhiteBackground().compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
        } ?: return
        val old = story.mediaPath
        val path = media.saveMessageImage("story_${story.id}", bytes)
        stories.setMediaPath(story.id, path)
        if (old != null && old != path) media.delete(old)
    }

    /**
     * Bridge entkoppelt ([tag] = ihre Kurzkennung): ihre Status weg – auch eigene, die im Netz gepostet wurden –, eigene aus
     * MeshUp gelten nur noch in MeshUp.
     */
    suspend fun forgetBridge(tag: String) {
        val prefix = "x:$tag:"
        val list = stories.ofBridge(prefix)
        remove(list.filter { it.authorKey.startsWith(prefix) || (it.authorKey == myKey && Stories.postedInNet(it)) })
        // Eigene aus MeshUp: über diese Bridge nicht mehr; über eine andere vielleicht schon.
        netLock.withLock {
            stories.deleteNetLinksOfBridge(prefix)
            list.filter { it.authorKey == myKey && !Stories.postedInNet(it) }.forEach { syncNet(it.id) }
        }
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
            media.delete(s.linkImagePath)
        }
        val ids = list.map { it.id }
        ids.forEach { onSettled(it) }
        stories.deleteViews(ids)
        stories.deleteNetLinks(ids)
        stories.delete(ids)
        // Erst jetzt, und nur, was auch keine Nachricht und kein Beitrag mehr braucht: Der Absender bestimmt, welche Datei sein
        // Status nennt.
        transfers().deleteUnreferenced(list.mapNotNull { it.fileId })
    }

    companion object {
        private const val TAG = "Stories"
        private val ID = Regex("^[A-Za-z0-9-]{1,64}$")
        private const val AUTO_DOWNLOAD_BYTES = 30L * 1024 * 1024
        /** Fotos aus dem Netz, die als Angebot kamen, werden höchstens so groß gespeichert (längere Seite). */
        private const val NET_IMAGE_SIDE = 2048
        /** Status, die gleich ablaufen, lohnen das Nachliefern nicht mehr. */
        private const val MIN_RESEND_MS = 5 * 60_000L

        /** Vorschaubild eines Status aus dem Netz für ein eigenes Gerät – so groß nimmt receiveNet es an. */
        private const val NET_THUMBNAIL_BYTES = 200 * 1024
        /** So lange wartet ein Status ohne fertige Linkvorschau höchstens auf sie, bevor er verteilt wird. */
        private const val LINK_WAIT_MS = 8_000L

        /** Die ID, die der Verfasser kennt (lokal ggf. mit „~absender"). */
        fun originalId(story: StoryEntity): String = story.id.substringBefore('~')
    }
}
