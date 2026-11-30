package eu.threedns.meshup.ui.feed

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.data.MyProfile
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.FeedFollowState
import eu.threedns.meshup.data.db.FeedPersonEntity
import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.mesh.protocol.FeedRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Wer zu einem Beitrag gehört: Name und Profilbild. */
data class FeedPerson(val key: String, val name: String, val avatarPath: String?)

/** Ordnung der Personenlisten des Feeds, ohne Android – für Tests. */
object FeedLists {
    /** Name und Bild zu [key]: ich selbst, ein Kontakt, sonst [hint] (Name laut Beitrag) bzw. die Kurz-ID. */
    fun person(key: String, myKey: String, me: MyProfile, contacts: Map<String, ContactEntity>, hint: String? = null): FeedPerson {
        if (key == myKey) return FeedPerson(key, me.name.ifBlank { shortId(key) }, me.avatarPath)
        val c = contacts[key]
        val name = c?.displayName()?.ifBlank { null } ?: hint?.ifBlank { null } ?: shortId(key)
        return FeedPerson(key, name, c?.avatarPath)
    }

    fun shortId(key: String) = "~" + key.take(8)

    /** Wem ich folge (auch angefragt), nach Namen. */
    fun following(people: Collection<FeedPersonEntity>): List<String> = people.filter { it.following != FeedFollowState.NONE }.map { it.key }

    fun followers(people: Collection<FeedPersonEntity>): List<String> = people.filter { it.follower }.map { it.key }

    /** Offene Folge-Anfragen, neueste zuerst. */
    fun requests(people: Collection<FeedPersonEntity>): List<String> = people.filter { it.requestAt > 0 && !it.follower }.sortedByDescending { it.requestAt }.map { it.key }

    /** Konten, deren Beiträge ich ausgeblendet habe. */
    fun muted(people: Collection<FeedPersonEntity>): List<String> = people.filter { it.muted }.map { it.key }

    /** Beiträge aus [posts] mit dem Hashtag [tag] (klein geschrieben, ohne „#“); null = alle. */
    fun withTag(posts: List<FeedPostEntity>, tag: String?): List<FeedPostEntity> =
        if (tag == null) posts else posts.filter { tag in eu.threedns.meshup.data.Feeds.tags(it.text) }

    /** Gespeicherte, nicht blockierte Kontakte als Vorschläge – wem ich noch nicht folge zuerst. */
    fun suggestions(contacts: Collection<ContactEntity>, people: Map<String, FeedPersonEntity>, myKey: String): List<String> =
        contacts.filter { it.saved && !it.blocked && it.key != myKey && !it.key.startsWith("x:") }
            .sortedWith(compareBy<ContactEntity>({ (people[it.key]?.following ?: FeedFollowState.NONE) != FeedFollowState.NONE }, { it.displayName().lowercase() }))
            .map { it.key }
}

class FeedViewModel(private val c: AppContainer) : ViewModel() {
    private val repo = c.feeds
    val myKey: String = repo.myKey
    val profile: StateFlow<MyProfile> = c.settings.profile

    private fun <T> stateOf(flow: Flow<T>, initial: T): StateFlow<T> = flow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), initial)

    /** Die Zeitleiste; null = die Datenbank hat noch nicht geantwortet. */
    private val limit = kotlinx.coroutines.flow.MutableStateFlow(eu.threedns.meshup.data.FeedRepository.TIMELINE_PAGE)

    /** Filter der Zeitleiste: Hashtag (klein, ohne „#“) und Suchtext – beides fragt die Datenbank. */
    val tag = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val query = kotlinx.coroutines.flow.MutableStateFlow("")

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val timeline: StateFlow<List<FeedPostEntity>?> = stateOf(
        kotlinx.coroutines.flow.combine(limit, tag, query) { l, t, q -> Triple(l, t, q.trim()) }
            .flatMapLatest { (l, t, q) -> if (t == null && q.isEmpty()) repo.observeTimeline(l) else repo.observeFiltered(t, q.ifEmpty { null }, l) },
        null,
    )

    /** Die häufigsten Hashtags der neuesten Beiträge. */
    val topTags: StateFlow<List<String>> = stateOf(repo.observeTopTags(), emptyList())

    /** Einstellungen des Feeds (Aufbewahrung, Videos, Benachrichtigungen). */
    val prefs: StateFlow<eu.threedns.meshup.data.FeedPrefs> = repo.prefs

    fun setPrefs(change: (eu.threedns.meshup.data.FeedPrefs) -> eu.threedns.meshup.data.FeedPrefs) = repo.setPrefs(change)

    /** Ende der Liste erreicht: die nächste Seite dazu (bis zur Obergrenze). */
    fun loadMore() {
        val shown = timeline.value?.size ?: return
        if (shown >= limit.value && limit.value < eu.threedns.meshup.data.FeedRepository.TIMELINE_LIMIT) {
            limit.value = (limit.value + eu.threedns.meshup.data.FeedRepository.TIMELINE_PAGE).coerceAtMost(eu.threedns.meshup.data.FeedRepository.TIMELINE_LIMIT)
        }
    }

    /** Wer mir folgen darf (FeedRepository.FOLLOW_EVERYONE bzw. FOLLOW_CONTACTS). */
    val followPolicy: StateFlow<Int> = repo.followPolicy

    fun setFollowPolicy(policy: Int) = repo.setFollowPolicy(policy)
    val contacts: StateFlow<Map<String, ContactEntity>> = stateOf(c.repository.allContacts().map { list -> list.associateBy { it.key } }, emptyMap())
    val people: StateFlow<Map<String, FeedPersonEntity>> = stateOf(repo.observePeople().map { list -> list.associateBy { it.key } }, emptyMap())
    val chats: StateFlow<List<ChatListRow>> = stateOf(c.repository.sharedChatList, emptyList())
    val newPosts: StateFlow<Int> = stateOf(repo.observeNew(), 0)

    private val _messages = MutableSharedFlow<Int>(extraBufferCapacity = 4)

    /** Kurze Hinweise (String-Ressourcen) für einen Toast. */
    val messages: SharedFlow<Int> = _messages

    fun postsOf(author: String): Flow<List<FeedPostEntity>> = repo.observeByAuthor(author)

    fun post(author: String, id: String): Flow<FeedPostEntity?> = repo.observePost(author, id)

    fun replies(author: String, id: String): Flow<List<FeedPostEntity>> = repo.observeReplies(author, id)

    fun likers(id: String): Flow<List<eu.threedns.meshup.data.db.FeedLikeEntity>> = repo.observeLikers(id)

    /** Der Beitrag oder ein Abbild davon (geteilt), wie er hier liegt. */
    suspend fun find(author: String, id: String): FeedPostEntity? = repo.resolve(author, id)

    fun markSeen() = repo.markSeen()

    // Im App-Bereich: Posten, Herzen und Folgen gehen auch raus, wenn die Seite gleich danach schließt.

    /** Reaktion [emoji] setzen; dieselbe noch einmal (bzw. null) nimmt sie zurück. */
    fun react(post: FeedPostEntity, emoji: String?) = c.appScope.launch { repo.setReaction(post, emoji?.takeIf { it != post.myReaction }) }

    /** Im eigenen Feed teilen, auf Wunsch mit eigenem [comment] darüber. */
    fun boost(post: FeedPostEntity, comment: String? = null) = c.appScope.launch {
        _messages.tryEmit(if (repo.boost(post, comment) != null) eu.threedns.meshup.R.string.feed_boosted else eu.threedns.meshup.R.string.feed_boost_failed)
    }

    /** Offene Folge-Anfrage annehmen bzw. ablehnen. */
    fun answerRequest(key: String, accept: Boolean) = c.appScope.launch { repo.answerRequest(key, accept) }

    /** Konto blockieren (wie im Chat): Es folgt nicht mehr, seine Beiträge und Kommentare verschwinden. */
    fun block(key: String) = c.appScope.launch { runCatching { c.repository.setBlocked(key, true) } }

    fun draft(): String = repo.draft()

    fun saveDraft(text: String) = repo.saveDraft(text)

    /** Geplante eigene Beiträge, der nächste zuerst (ohne die, die gerade gepostet werden). */
    val scheduled: StateFlow<List<eu.threedns.meshup.data.db.FeedScheduledEntity>> = stateOf(repo.scheduled, emptyList())

    /**
     * Beitrag für [at] planen – mit Fotos ([images]) oder einem Video bzw. GIF ([video], [gif], [clip]) und auf Wunsch einer
     * Umfrage ([pollOptions], [pollDays] Tage ab dem Posten; 0 = ohne Ende). [onDone] mit true, wenn er geplant ist.
     */
    fun schedule(
        text: String,
        at: Long,
        images: List<Uri> = emptyList(),
        video: Uri? = null,
        gif: Boolean = false,
        clip: eu.threedns.meshup.files.ClipRange? = null,
        mentions: List<eu.threedns.meshup.mesh.protocol.Mention> = emptyList(),
        pollOptions: List<String> = emptyList(),
        pollDays: Int = 0,
        pollMulti: Boolean = false,
        /** Bearbeiten: Dieser geplante Beitrag wird ersetzt (FeedRepository.schedule). */
        replaces: String? = null,
        onDone: (Boolean) -> Unit = {},
    ) {
        c.appScope.launch {
            val ok = runCatching { repo.schedule(text, at, images, video, gif, clip, mentions, pollOptions, pollDays, pollMulti, replaces) != null }
                .onFailure { Log.w("Feed", "Beitrag nicht geplant", it) }
                .getOrDefault(false)
            _messages.tryEmit(if (ok) eu.threedns.meshup.R.string.feed_schedule_done else eu.threedns.meshup.R.string.feed_schedule_failed)
            viewModelScope.launch { onDone(ok) }
        }
    }

    fun cancelScheduled(id: String) = c.appScope.launch { repo.cancelScheduled(id) }

    /** Geplanten Beitrag zum Bearbeiten laden; null = gibt es nicht mehr bzw. geht gerade raus. */
    suspend fun scheduledDraft(id: String) = repo.scheduledDraft(id)

    /** Wer an meinem Beitrag wie abgestimmt hat (nur der Verfasser). */
    fun votes(id: String): Flow<List<eu.threedns.meshup.data.db.FeedVoteEntity>> = repo.observeVotes(id)

    /** Umfrage an meinem Beitrag vorzeitig beenden. */
    fun endPoll(id: String) = c.appScope.launch { runCatching { repo.endPoll(id) }.onFailure { Log.w("Feed", "Umfrage nicht beendet", it) } }

    /** „Jetzt posten“ für einen geplanten Beitrag. */
    fun postScheduledNow(id: String) = c.appScope.launch { repo.postScheduledNow(id) }

    /** Vorschaubild eines geplanten Beitrags (Pfad) oder null. */
    fun scheduledThumb(id: String): String? = repo.scheduledThumb(id)

    /** Dürfen exakte Wecker gestellt werden? Sonst postet ein geplanter Beitrag bis zu 10 Minuten später. */
    fun canScheduleExact(): Boolean = c.scheduler.canScheduleExact()

    /** In der Umfrage an [post] abstimmen; dieselbe Antwort noch einmal nimmt die Stimme zurück. */
    fun vote(post: FeedPostEntity, option: Int) = c.appScope.launch {
        runCatching { repo.vote(post, eu.threedns.meshup.data.Feeds.toggle(post.myVote, option, post.pollMulti)) }.onFailure { Log.w("Feed", "Stimme nicht abgegeben", it) }
    }

    /** Mein „Folge mir“-Link: die Kontaktkarte mit dem Zusatz, nach dem Hinzufügen gleich zu folgen. */
    fun followLink(): String {
        val s = c.settings.settings.value
        return eu.threedns.meshup.contact.ContactCard(
            myKey, c.settings.profile.value.name, eu.threedns.meshup.mesh.NodeHints.advertised(s.meshNodesEnabled, s.meshNodes), follow = true,
        ).toUri()
    }

    /** Eigenen Beitrag bzw. Kommentar löschen – oder einen fremden Kommentar unter einem eigenen Beitrag entfernen. */
    fun delete(post: FeedPostEntity) = c.appScope.launch { if (post.authorKey == myKey) repo.delete(post.id) else repo.removeComment(post) }

    /** Text eines eigenen Beitrags ändern; [onDone] mit true, wenn es geklappt hat (oder nichts zu ändern war). */
    fun edit(id: String, text: String, mentions: List<eu.threedns.meshup.mesh.protocol.Mention> = emptyList(), onDone: (Boolean) -> Unit) {
        c.appScope.launch {
            val ok = runCatching { repo.edit(id, text, mentions); true }.onFailure { Log.w("Feed", "Beitrag nicht geändert", it) }.getOrDefault(false)
            if (!ok) _messages.tryEmit(eu.threedns.meshup.R.string.feed_post_failed)
            viewModelScope.launch { onDone(ok) }
        }
    }

    fun follow(key: String) = c.appScope.launch { repo.follow(key) }

    fun unfollow(key: String) = c.appScope.launch { repo.unfollow(key) }

    fun removeFollower(key: String) = c.appScope.launch { repo.removeFollower(key) }

    /** Beiträge von [key] in der Zeitleiste ausblenden bzw. wieder zeigen. */
    fun setMuted(key: String, muted: Boolean) = c.appScope.launch {
        repo.setMuted(key, muted)
        if (muted) _messages.tryEmit(eu.threedns.meshup.R.string.feed_muted_done)
    }

    /** Neuer Beitrag bzw. Kommentar; [onDone] mit true, wenn er gepostet ist. */
    fun send(
        text: String,
        images: List<Uri>,
        reply: FeedRef?,
        video: Uri? = null,
        quote: FeedRef? = null,
        /** [video] ist eine GIF-Datei. */
        gif: Boolean = false,
        /** Gewählter Ausschnitt des Videos. */
        clip: eu.threedns.meshup.files.ClipRange? = null,
        /** Erwähnungen im Text (nur bei Text- und Foto-Beiträgen). */
        mentions: List<eu.threedns.meshup.mesh.protocol.Mention> = emptyList(),
        /** Umfrage: die Antworten (leer = keine) und die Laufzeit in Tagen (0 = ohne Ende). */
        pollOptions: List<String> = emptyList(),
        pollDays: Int = 0,
        pollMulti: Boolean = false,
        onDone: (Boolean) -> Unit,
    ) {
        c.appScope.launch {
            val ok = runCatching {
                val poll = if (pollOptions.isEmpty()) null else requireNotNull(eu.threedns.meshup.data.Feeds.newPoll(pollOptions, pollDays, System.currentTimeMillis(), pollMulti))
                val id = when {
                    video != null && gif -> repo.postGif(text, video, reply, quote, mentions, poll)
                    video != null -> repo.postVideo(text, video, reply, quote, clip, mentions, poll)
                    else -> repo.post(text, images, reply = reply, quote = quote, mentions = mentions, poll = poll)
                }
                id != null
            }
                .onFailure { Log.w("Feed", "Beitrag nicht gepostet", it) }
                .getOrDefault(false)
            if (!ok) _messages.tryEmit(eu.threedns.meshup.R.string.feed_post_failed)
            viewModelScope.launch { onDone(ok) }
        }
    }

    /** [post] als Nachricht mit Karte in die Chats [conversationIds]. */
    fun share(post: FeedPostEntity, conversationIds: List<String>) = c.appScope.launch {
        val (text, link) = repo.shareMessage(post)
        var sent = 0
        conversationIds.forEach { id ->
            runCatching { c.repository.sendText(id, text, link = link, latePreview = false, keepDraft = true) }
                .onSuccess { if (it != null) sent++ }
                .onFailure { Log.w("Feed", "Teilen in einen Chat fehlgeschlagen", it) }
        }
        if (sent > 0) _messages.tryEmit(eu.threedns.meshup.R.string.feed_share_done)
    }
}
