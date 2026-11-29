package eu.threedns.meshup.data

import android.net.Uri
import android.util.Log
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.FeedFollowState
import eu.threedns.meshup.data.db.FeedLikeEntity
import eu.threedns.meshup.data.db.FeedPersonEntity
import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FeedAuthor
import eu.threedns.meshup.mesh.protocol.FeedBoost
import eu.threedns.meshup.mesh.protocol.FeedImage
import eu.threedns.meshup.mesh.protocol.FeedReactionCount
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.net.LinkPreviewFetcher
import eu.threedns.meshup.net.LinkPreviewImages
import eu.threedns.meshup.net.firstUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Feed (docs/feeds.md): eigene Beiträge an alle, die mir folgen, und die Beiträge derer, denen ich folge – ohne Server, über
 * dieselben versiegelten Umschläge wie Nachrichten und Status. Regeln ohne Datenbank in [Feeds].
 *
 * - **Folgen:** [follow] schickt [Payload.FeedFollow] an das Konto; dessen Hauptgerät merkt sich den Follower, bestätigt
 *   ([Payload.FeedFollowed]) und liefert die letzten Beiträge nach. Folgen darf jeder, der nicht blockiert ist.
 * - **Beiträge** gehen an alle Follower und – als eigene – an die anderen eigenen Geräte (Abgleich).
 * - **Kommentare** sind Beiträge mit [Payload.FeedPost.reply]: an die eigenen Follower und an den Verfasser des Beitrags; der
 *   reicht sie an seine Follower weiter, damit alle dieselbe Unterhaltung sehen.
 * - **Herzen** gehen nur an den Verfasser; er verteilt die Zahlen ([Payload.FeedStats]), nicht die Namen.
 */
class FeedRepository(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val identities: Identities,
    private val outbox: Outbox,
    private val media: MediaFiles,
    private val scope: CoroutineScope,
) {
    private val feed = db.feed()
    private val contacts = db.contacts()
    val myKey: String = identities.mainKey

    /** Folgen, Herzen und Zählen nacheinander (Handy und Abgleich können gleichzeitig ändern). */
    private val lock = Mutex()

    /** Ausstehende Stände eigener Beiträge an die Follower (gebündelt, [STATS_DELAY_MS]). */
    private val pendingStats = ConcurrentHashMap<String, Job>()

    private val seenFile = media.stateFile("feed-seen")

    /** Bis wann der Feed angesehen wurde (Empfangszeit) – für den Punkt am Reiter. */
    private val seenAt = MutableStateFlow(runCatching { seenFile.readText().trim().toLong() }.getOrDefault(0L))

    fun observeTimeline(limit: Int = TIMELINE_LIMIT): Flow<List<FeedPostEntity>> = feed.observeTimeline(limit)

    fun observeByAuthor(author: String, limit: Int = TIMELINE_LIMIT): Flow<List<FeedPostEntity>> = feed.observeByAuthor(author, limit)

    fun observePost(author: String, id: String): Flow<FeedPostEntity?> = feed.observe(author, id)

    fun observeReplies(author: String, id: String): Flow<List<FeedPostEntity>> = feed.observeReplies(author, id)

    fun observePeople(): Flow<List<FeedPersonEntity>> = feed.observePeople()

    /** Wer auf meinen Beitrag [id] reagiert hat, samt Emoji. */
    fun observeLikers(id: String): Flow<List<FeedLikeEntity>> = feed.observeLikers(id)

    /** Zahl der fremden Beiträge, die seit dem letzten Blick in den Feed kamen. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeNew(): Flow<Int> = seenAt.flatMapLatest { feed.observeNewSince(myKey, it) }

    fun markSeen() {
        val now = System.currentTimeMillis()
        seenAt.value = now
        scope.launch(Dispatchers.IO) { runCatching { seenFile.writeText(now.toString()) } }
    }

    suspend fun get(author: String, id: String): FeedPostEntity? = feed.get(author, id)

    /** Der Beitrag selbst oder – liegt er hier nicht – ein Abbild, mit dem ihn jemand geteilt hat. */
    suspend fun resolve(author: String, id: String): FeedPostEntity? = feed.get(author, id) ?: feed.anyBoostOf(author, id)

    // ---------------------------------------------------------------- Posten

    /**
     * Neuer eigener Beitrag bzw. – mit [reply] – ein Kommentar. [images]: bis zu [Feeds.MAX_IMAGES] Fotos (verkleinert, bis alle
     * zusammen in einen Umschlag passen). [link]: die fertige Linkvorschau aus dem Editor; sonst wird sie hier geladen. Liefert
     * die ID oder null (nichts zu posten).
     */
    suspend fun post(text: String?, images: List<Uri> = emptyList(), link: LinkPreviewInfo? = null, reply: FeedRef? = null): String? {
        val body = Feeds.cleanText(text)
        val picked = images.take(Feeds.MAX_IMAGES)
        val limit = Feeds.imageLimit(picked.size)
        val encoded = withContext(Dispatchers.Default) { picked.map { uri -> media.encodeForMessage(uri, fits = { it.bytes.size <= limit }) } }
        if (body == null && encoded.isEmpty()) return null
        val preview = linkFor(body, link)
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val first = encoded.firstOrNull()
        val more = encoded.drop(1)
        val entity = FeedPostEntity(
            authorKey = myKey,
            id = id,
            at = now,
            receivedAt = now,
            text = body,
            mediaPath = first?.let { media.saveMessageImage(fileName(myKey, id), it.bytes) },
            width = first?.width ?: 0,
            height = first?.height ?: 0,
            moreMedia = saveMore(myKey, id, more.map { FeedImage(it.bytes, it.width, it.height) }),
            linkUrl = preview?.url,
            linkTitle = preview?.title,
            linkDescription = preview?.description,
            linkImagePath = preview?.image?.let { media.saveLinkImage(fileName(myKey, id), it) },
            replyAuthor = reply?.author,
            replyId = reply?.id,
        )
        feed.insert(entity)
        val payload = Payload.FeedPost(
            id, now, body, image = first?.bytes, width = entity.width, height = entity.height, link = preview, reply = reply,
            images = more.map { FeedImage(it.bytes, it.width, it.height) },
        )
        distribute(id, payload, extra = listOfNotNull(reply?.author))
        if (reply != null) commented(reply)
        return id
    }

    /** Weitere Fotos eines Beitrags ablegen (FeedPostEntity.moreMedia). */
    private fun saveMore(author: String, id: String, images: List<FeedImage>): String? = Feeds.encodeMedia(
        images.take(Feeds.MAX_IMAGES - 1).filter { it.bytes.size <= MediaFiles.MAX_IMAGE_BYTES * 2 }.mapIndexed { i, img ->
            Feeds.Media(media.saveMessageImage(fileName(author, id) + "-${i + 2}", img.bytes), img.width.coerceIn(0, 10_000), img.height.coerceIn(0, 10_000))
        },
    )

    /** Die weiteren Fotos eines gespeicherten Beitrags für den Versand. */
    private fun readMore(post: FeedPostEntity): List<FeedImage> =
        Feeds.decodeMedia(post.moreMedia).mapNotNull { m -> media.read(m.path)?.let { FeedImage(it, m.width, m.height) } }

    /** [post] im eigenen Feed teilen (bei einem schon geteilten das Original). Eigene lassen sich nicht teilen. */
    suspend fun boost(post: FeedPostEntity): String? {
        if (post.targetAuthor == myKey || post.isReply) return null
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val image = media.read(post.mediaPath)
        val more = readMore(post)
        val linkImage = media.read(post.linkImagePath)
        val name = post.boostName ?: nameOf(post.authorKey, post.authorName)
        val entity = post.copy(
            authorKey = myKey,
            id = id,
            authorName = null,
            at = now,
            receivedAt = now,
            mediaPath = image?.let { media.saveMessageImage(fileName(myKey, id), it) },
            moreMedia = saveMore(myKey, id, more),
            linkImagePath = linkImage?.let { media.saveLinkImage(fileName(myKey, id), it) },
            boostAuthor = post.targetAuthor,
            boostId = post.targetId,
            boostName = name,
            boostAt = if (post.isBoost) post.boostAt else post.at,
            via = null,
        )
        feed.insert(entity)
        val link = entity.linkUrl?.let { LinkPreviewInfo(it, entity.linkTitle, entity.linkDescription, linkImage) }
        val payload = Payload.FeedPost(
            id, now,
            boost = FeedBoost(entity.boostAuthor!!, name, entity.boostId!!, entity.boostAt, entity.text, image, entity.width, entity.height, link, more),
        )
        distribute(id, payload)
        return id
    }

    /** Eigenen Beitrag oder Kommentar löschen – auch bei allen, die ihn bekommen haben. */
    suspend fun delete(id: String) {
        val post = feed.get(myKey, id) ?: return
        remove(listOf(post))
        val targets = (followers() + listOfNotNull(post.replyAuthor)).distinct().filterNot { identities.isMine(it) }
        outbox.announce(outbox.sealToChat(null, targets, Payload.FeedDelete(listOf(id)), messageId = Feeds.envelopeTag(id), mirror = true).all)
        if (post.replyAuthor == myKey) post.replyId?.let { recount(it) }
    }

    private suspend fun distribute(id: String, payload: Payload.FeedPost, extra: List<String> = emptyList()) {
        val targets = (followers() + extra).distinct().filterNot { identities.isMine(it) }
        outbox.announce(outbox.sealToChat(null, targets, payload, messageId = Feeds.envelopeTag(id), mirror = true).all)
    }

    /** Nach einem eigenen Kommentar: unter eigenen Beiträgen neu zählen, unter fremden sofort eins mehr zeigen. */
    private suspend fun commented(reply: FeedRef) {
        if (reply.author == myKey) recount(reply.id) else feed.bumpReplies(reply.author, reply.id, 1)
    }

    /** Die mir folgen, ohne Blockierte. */
    private suspend fun followers(): List<String> = feed.followers().filter { contacts.get(it)?.blocked != true }

    private val previewFetcher by lazy { LinkPreviewFetcher(LinkPreviewFetcher.USER_AGENT) }

    private suspend fun linkFor(text: String?, ready: LinkPreviewInfo?): LinkPreviewInfo? {
        val url = text?.let { firstUrl(it) } ?: return null
        if (!settings.settings.value.linkPreviews) return null
        ready?.takeIf { it.url == url }?.let { return Feeds.link(it, text) }
        val loaded = withTimeoutOrNull(LINK_WAIT_MS) { previewFetcher.fetch(url) } ?: return null
        return Feeds.link(LinkPreviewInfo(loaded.url, loaded.title, loaded.description, loaded.image), text)
    }

    // ---------------------------------------------------------------- Herzen

    /**
     * Auf [post] reagieren (bei einem geteilten am Original): [emoji] setzen bzw. – null – die eigene Reaktion zurücknehmen. Je
     * Konto gilt eine Reaktion; eine andere ersetzt die bisherige. Eigene Beiträge nicht.
     */
    suspend fun setReaction(post: FeedPostEntity, emoji: String?) {
        val target = Feeds.target(post)
        if (target.author == myKey) return
        val reaction = emoji?.let { Feeds.reaction(it) }
        val payload = lock.withLock {
            val current = feed.get(post.authorKey, post.id) ?: return
            if (current.myReaction == reaction) return
            val at = Feeds.nextAt(current.likedAt, System.currentTimeMillis())
            val shown = Feeds.switchReaction(current.reactions, current.myReaction, reaction)
            feed.setLiked(target.author, target.id, reaction != null, reaction, at)
            feed.showReactions(target.author, target.id, shown.sumOf { it.second }, Feeds.encodeReactions(shown))
            Payload.FeedLike(target.author, target.id, at, reaction != null, reaction)
        }
        outbox.announce(outbox.seal(target.author, payload, messageId = Feeds.envelopeTag(target.id)))
        syncOwn(target.author, payload)
    }

    // ---------------------------------------------------------------- Folgen

    /** Dem Konto [key] folgen: angefragt, bis es bestätigt. */
    suspend fun follow(key: String) = setFollowing(key, true)

    /** Nicht mehr folgen: seine Beiträge verschwinden hier (Kommentare unter eigenen Beiträgen bleiben). */
    suspend fun unfollow(key: String) = setFollowing(key, false)

    private suspend fun setFollowing(key: String, follow: Boolean) {
        if (!Feeds.validKey(key) || identities.isMine(key)) return
        val payload = lock.withLock {
            val old = feed.person(key) ?: FeedPersonEntity(key)
            if ((old.following != FeedFollowState.NONE) == follow) return
            val at = Feeds.nextAt(old.followingAt, System.currentTimeMillis())
            feed.upsertPerson(old.copy(following = if (follow) FeedFollowState.REQUESTED else FeedFollowState.NONE, followingAt = at))
            Payload.FeedFollow(follow, at)
        }
        if (!follow) forget(key)
        outbox.announce(outbox.seal(key, payload, messageId = FOLLOW_TAG))
        syncOwn(key, payload)
    }

    /** Follower [key] entfernen: Er bekommt keine neuen Beiträge mehr (erfährt es nicht; er kann erneut folgen). */
    suspend fun removeFollower(key: String) {
        lock.withLock {
            val old = feed.person(key) ?: return
            if (!old.follower) return
            feed.upsertPerson(old.copy(follower = false, followerAt = Feeds.nextAt(old.followerAt, System.currentTimeMillis())))
        }
    }

    /** Beiträge von [key] hier entfernen – außer seinen Kommentaren unter meinen Beiträgen. */
    private suspend fun forget(key: String) {
        remove(feed.allByAuthor(key).filter { it.replyAuthor != myKey } + feed.allVia(key))
    }

    /** Eigene Änderung (Folgen, Herz) an die anderen eigenen Geräte; [chat] = das betroffene Konto. */
    private suspend fun syncOwn(chat: String, payload: Payload) {
        val ids = runCatching { outbox.sealOwn(chat, Codec.encodePayload(payload)) }.getOrDefault(emptyList())
        outbox.announce(ids)
    }

    // ---------------------------------------------------------------- Empfangen

    /** [Payload.FeedFollow] von [sender]: Er folgt mir (nicht mehr). Bestätigt und nachgeliefert wird vom Hauptgerät. */
    suspend fun receiveFollow(sender: String, p: Payload.FeedFollow) {
        if (identities.isMine(sender) || contacts.get(sender)?.blocked == true) return
        val changed = lock.withLock {
            val old = feed.person(sender) ?: FeedPersonEntity(sender)
            if (!Feeds.newer(p.at, old.followerAt)) return@withLock false
            feed.upsertPerson(old.copy(follower = p.follow, followerAt = p.at))
            true
        }
        if (!changed || !p.follow || !identities.local.isPrimary) return
        val ids = ArrayList(outbox.seal(sender, Payload.FeedFollowed(p.at), messageId = FOLLOW_TAG))
        feed.latestByAuthor(myKey, Feeds.CATCH_UP).sortedBy { it.at }.forEach { post ->
            ids += outbox.seal(sender, payloadOf(post), messageId = Feeds.envelopeTag(post.id))
        }
        Log.i(TAG, "${sender.take(8)} folgt jetzt; ${ids.size - 1} Beiträge nachgeliefert")
        outbox.announce(ids)
    }

    /** Bestätigung von [sender]: aus „angefragt“ wird „folge ich“. */
    suspend fun receiveFollowed(sender: String, p: Payload.FeedFollowed) {
        lock.withLock {
            val old = feed.person(sender) ?: return
            if (old.following == FeedFollowState.REQUESTED && p.at >= old.followingAt) feed.upsertPerson(old.copy(following = FeedFollowState.FOLLOWING))
        }
    }

    /** Beitrag, geteilter Beitrag oder Kommentar von [sender]. Liefert ihn, wenn er neu ist. */
    suspend fun receive(sender: String, p: Payload.FeedPost): FeedPostEntity? {
        if (contacts.get(sender)?.blocked == true) return null
        val following = (feed.person(sender)?.following ?: FeedFollowState.NONE) != FeedFollowState.NONE
        val now = System.currentTimeMillis()
        return when (Feeds.classify(p, sender, myKey, following)) {
            Feeds.Incoming.DROP -> null
            Feeds.Incoming.FOLLOWED -> store(sender, null, p, via = null, now = now)
            Feeds.Incoming.RELAYED -> {
                val author = p.author ?: return null
                if (contacts.get(author.key)?.blocked == true) return null
                store(author.key, author.name.take(MAX_NAME).ifBlank { null }, p, via = sender, now = now)
            }
            Feeds.Incoming.COMMENT_ON_MINE -> {
                val reply = p.reply ?: return null
                // Nur unter Beiträgen, die es (noch) gibt.
                feed.get(myKey, reply.id) ?: return null
                val stored = store(sender, null, p, via = null, now = now) ?: return null
                recount(reply.id)
                if (identities.local.isPrimary) relay(sender, p)
                stored
            }
        }
    }

    /** Kommentar von [sender] unter einem meiner Beiträge an meine Follower weiterreichen. */
    private suspend fun relay(sender: String, p: Payload.FeedPost) {
        val targets = followers().filter { it != sender && !identities.isMine(it) }
        if (targets.isEmpty()) return
        val relayed = p.copy(author = FeedAuthor(sender, nameOf(sender, null)))
        outbox.announce(outbox.sealToChat(null, targets, relayed, messageId = Feeds.envelopeTag(p.id)).all)
    }

    private suspend fun store(author: String, authorName: String?, p: Payload.FeedPost, via: String?, now: Long): FeedPostEntity? {
        if (feed.get(author, p.id) != null) return null
        val boost = p.boost
        val text = Feeds.cleanText(boost?.text ?: p.text)
        val imageBytes = (boost?.image ?: p.image)?.takeIf { it.size <= MediaFiles.MAX_IMAGE_BYTES * 2 }
        if (text == null && imageBytes == null) return null
        // Weitere Fotos gibt es nur nach einem ersten.
        val moreMedia = if (imageBytes != null) saveMore(author, p.id, boost?.images ?: p.images) else null
        val link = Feeds.link(boost?.link ?: p.link, text)
        val mediaPath = imageBytes?.let { media.saveMessageImage(fileName(author, p.id), it) }
        val linkImagePath = link?.image?.let { media.saveLinkImage(fileName(author, p.id), it) }
        val entity = FeedPostEntity(
            authorKey = author,
            id = p.id,
            authorName = authorName,
            at = Feeds.clampTime(p.sentAt, now),
            receivedAt = now,
            text = text,
            mediaPath = mediaPath,
            width = (boost?.width ?: p.width).coerceIn(0, 10_000),
            height = (boost?.height ?: p.height).coerceIn(0, 10_000),
            moreMedia = moreMedia,
            linkUrl = link?.url,
            linkTitle = link?.title,
            linkDescription = link?.description,
            linkImagePath = linkImagePath,
            replyAuthor = p.reply?.author,
            replyId = p.reply?.id,
            boostAuthor = boost?.author,
            boostId = boost?.id,
            boostName = boost?.name?.take(MAX_NAME)?.ifBlank { null },
            boostAt = boost?.let { Feeds.clampTime(it.sentAt, now) } ?: 0,
            via = via,
        )
        if (feed.insert(entity) == -1L) {
            media.delete(mediaPath)
            media.delete(linkImagePath)
            Feeds.decodeMedia(moreMedia).forEach { media.delete(it.path) }
            return null
        }
        return entity
    }

    /** Reaktion von [sender] auf einen meiner Beiträge. */
    suspend fun receiveLike(sender: String, p: Payload.FeedLike) {
        if (p.author != myKey || !Feeds.validId(p.id) || identities.isMine(sender) || contacts.get(sender)?.blocked == true) return
        lock.withLock {
            feed.get(myKey, p.id) ?: return
            val old = feed.like(p.id, sender)
            if (!Feeds.newer(p.at, old?.at ?: 0)) return
            feed.upsertLike(FeedLikeEntity(p.id, sender, p.liked, p.at, Feeds.reaction(p.emoji)))
        }
        recount(p.id)
    }

    /** Stand eines Beitrags von [sender] (Herzen, Kommentare). */
    suspend fun receiveStats(sender: String, p: Payload.FeedStats) {
        if (!Feeds.validId(p.id) || identities.isMine(sender) || p.at <= 0) return
        val replies = p.replies.coerceIn(0, MAX_COUNT)
        // Je Emoji; ein Stand ohne Aufschlüsselung zählt alle als Herz.
        val counts = p.reactions.take(MAX_REACTION_KINDS).map { Feeds.reaction(it.emoji) to it.count.coerceIn(0, MAX_COUNT) }
            .groupBy({ it.first }, { it.second }).map { it.key to it.value.sum() }
            .ifEmpty { listOfNotNull((Feeds.DEFAULT_REACTION to p.likes.coerceIn(0, MAX_COUNT)).takeIf { it.second > 0 }) }
        val likes = counts.sumOf { it.second }.coerceIn(0, MAX_COUNT)
        val reactions = Feeds.encodeReactions(counts)
        feed.get(sender, p.id)?.takeIf { p.at > it.statsAt }?.let { feed.setStats(sender, p.id, likes, replies, reactions, p.at) }
        feed.setBoostStats(sender, p.id, likes, replies, reactions, p.at)
    }

    /** [sender] hat eigene Beiträge gelöscht – oder Kommentare, die er weitergereicht hatte. */
    suspend fun receiveDelete(sender: String, d: Payload.FeedDelete) {
        val ids = d.ids.take(Feeds.MAX_DELETE).filter { Feeds.validId(it) }
        if (ids.isEmpty() || identities.isMine(sender)) return
        val own = ids.mapNotNull { feed.get(sender, it) }
        remove(own + feed.relayedBy(sender, ids))
        // Kommentare unter meinen Beiträgen: neu zählen und das Löschen an meine Follower weiterreichen.
        val mine = own.filter { it.replyAuthor == myKey }
        if (mine.isEmpty()) return
        mine.mapNotNull { it.replyId }.distinct().forEach { recount(it) }
        if (!identities.local.isPrimary) return
        val targets = followers().filter { it != sender && !identities.isMine(it) }
        outbox.announce(outbox.sealToChat(null, targets, Payload.FeedDelete(mine.map { it.id }), messageId = Feeds.envelopeTag(mine.first().id)).all)
    }

    // ---------------------------------------------------------------- Von einem anderen eigenen Gerät

    /** Eigener Beitrag bzw. Kommentar, den ein anderes eigenes Gerät gepostet hat. */
    suspend fun receiveOwnPost(p: Payload.FeedPost) {
        if (!Feeds.validId(p.id) || p.author != null || !Feeds.hasContent(p)) return
        val stored = store(myKey, null, p, via = null, now = System.currentTimeMillis()) ?: return
        if (stored.replyAuthor == myKey) stored.replyId?.let { recount(it) }
    }

    suspend fun receiveOwnDelete(d: Payload.FeedDelete) {
        val own = d.ids.take(Feeds.MAX_DELETE).filter { Feeds.validId(it) }.mapNotNull { feed.get(myKey, it) }
        remove(own)
        own.filter { it.replyAuthor == myKey }.mapNotNull { it.replyId }.distinct().forEach { recount(it) }
    }

    /** Anderswo gefolgt bzw. entfolgt ([key] = das Konto). Die Bestätigung des Kontos kommt an alle eigenen Geräte. */
    suspend fun receiveOwnFollow(key: String, p: Payload.FeedFollow) {
        if (!Feeds.validKey(key) || identities.isMine(key)) return
        lock.withLock {
            val old = feed.person(key) ?: FeedPersonEntity(key)
            if (!Feeds.newer(p.at, old.followingAt)) return
            feed.upsertPerson(old.copy(following = if (p.follow) FeedFollowState.FOLLOWING else FeedFollowState.NONE, followingAt = p.at))
        }
        if (!p.follow) forget(key)
    }

    /** Anderswo reagiert bzw. die Reaktion zurückgenommen. */
    suspend fun receiveOwnLike(p: Payload.FeedLike) {
        if (!Feeds.validKey(p.author) || !Feeds.validId(p.id) || p.at <= 0) return
        feed.setLiked(p.author, p.id, p.liked, if (p.liked) Feeds.reaction(p.emoji) else null, p.at)
    }

    // ---------------------------------------------------------------- Zählen

    /** Eigenen Beitrag [id] neu zählen und den Stand – gebündelt – an die Follower. */
    private suspend fun recount(id: String) {
        val post = feed.get(myKey, id) ?: return
        val counts = feed.reactionCounts(id).map { it.emoji to it.count }
        val likes = counts.sumOf { it.second }
        val reactions = Feeds.encodeReactions(counts)
        val replies = feed.countReplies(myKey, id)
        if (likes == post.likes && replies == post.replies && reactions == post.reactions) return
        val at = Feeds.nextAt(post.statsAt, System.currentTimeMillis())
        feed.setStats(myKey, id, likes, replies, reactions, at)
        if (!identities.local.isPrimary) return
        pendingStats[id]?.cancel()
        pendingStats[id] = scope.launch {
            delay(STATS_DELAY_MS)
            pendingStats.remove(id)
            val now = feed.get(myKey, id) ?: return@launch
            val targets = followers().filterNot { identities.isMine(it) }
            val stats = Payload.FeedStats(
                id, now.likes, now.replies, now.statsAt, Feeds.decodeReactions(now.reactions).map { FeedReactionCount(it.first, it.second) },
            )
            runCatching { outbox.announce(outbox.sealToChat(null, targets, stats, messageId = Feeds.envelopeTag(id)).all) }
                .onFailure { Log.w(TAG, "Stand von ${id.take(8)} nicht verteilt", it) }
        }
    }

    // ---------------------------------------------------------------- Teilen in den Chat

    /** Text und Linkvorschau, mit denen [post] als gewöhnliche Nachricht in einen Chat geht ([Feeds.shareUrl]). */
    suspend fun shareMessage(post: FeedPostEntity): Pair<String, LinkPreviewInfo> {
        val name = if (post.isBoost) post.boostName ?: nameOf(post.targetAuthor, null) else nameOf(post.authorKey, post.authorName)
        val url = Feeds.shareUrl(post.targetAuthor, post.targetId)
        val image = withContext(Dispatchers.Default) {
            (media.read(post.mediaPath) ?: media.read(post.linkImagePath))?.let { runCatching { LinkPreviewImages.fit(it) }.getOrNull() }
        }
        return Feeds.shareText(url) to Feeds.sharePreview(url, name, post.text, image)
    }

    // ---------------------------------------------------------------- Hilfen

    /** Anzeigename von [key]: ich selbst, der Kontakt, sonst [hint] bzw. die Kurz-ID. */
    suspend fun nameOf(key: String, hint: String?): String {
        if (key == myKey) return settings.profile.value.name.ifBlank { "~" + key.take(8) }
        return contacts.get(key)?.displayName()?.ifBlank { null } ?: hint?.ifBlank { null } ?: ("~" + key.take(8))
    }

    private suspend fun payloadOf(post: FeedPostEntity): Payload.FeedPost {
        val image = media.read(post.mediaPath)
        val link = post.linkUrl?.let { LinkPreviewInfo(it, post.linkTitle, post.linkDescription, media.read(post.linkImagePath)) }
        if (post.isBoost) {
            val boost = FeedBoost(post.boostAuthor!!, post.boostName.orEmpty(), post.boostId!!, post.boostAt, post.text, image, post.width, post.height, link, readMore(post))
            return Payload.FeedPost(post.id, post.at, boost = boost)
        }
        return Payload.FeedPost(post.id, post.at, post.text, image = image, width = post.width, height = post.height, link = link, images = readMore(post))
    }

    private suspend fun remove(list: List<FeedPostEntity>) {
        list.forEach { p ->
            media.delete(p.mediaPath)
            media.delete(p.linkImagePath)
            Feeds.decodeMedia(p.moreMedia).forEach { media.delete(it.path) }
            feed.delete(p.authorKey, p.id)
            if (p.authorKey == myKey) {
                feed.deleteLikes(p.id)
                // Kommentare unter einem eigenen Beitrag gehen mit.
                remove(feed.replies(myKey, p.id))
            }
        }
    }

    private fun fileName(author: String, id: String) = "feed_${author.take(8)}_$id"

    companion object {
        private const val TAG = "Feed"
        const val TIMELINE_LIMIT = 500
        private const val FOLLOW_TAG = "feed:follow"
        private const val MAX_NAME = 80
        private const val MAX_COUNT = 1_000_000
        private const val MAX_REACTION_KINDS = 24
        private const val LINK_WAIT_MS = 8_000L
        private const val STATS_DELAY_MS = 3_000L
    }
}
