package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.R
import eu.threedns.meshup.data.MentionPerson
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryViewEntity
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.files.MediaExport
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.util.Mentions
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Status eines Kontakts für die Liste: alle aktuellen, ob noch ungesehene dabei sind, der neueste, ob stummgeschaltet. */
data class AuthorStories(val key: String, val stories: List<StoryEntity>, val unseen: Boolean, val latest: Long, val muted: Boolean = false) {
    /** Netz der Status (P6: Kontakt in einem anderen Netz über eine Bridge, etwa „whatsapp“); null = MeshUp. */
    val network: String? get() = stories.firstNotNullOfOrNull { it.network }
}

/**
 * Wer zu einem Status gehört (Verfasser bzw. Betrachter): Name und Profilbild – ein MeshUp-Kontakt oder (P6) ein Kontakt
 * in einem anderen Netz, dann mit [network] für die Plakette „über …“.
 */
data class StoryPerson(val name: String, val avatarPath: String?, val network: String? = null)

/** Abschnitte der Statusliste wie bei WhatsApp: neue, angesehene und ganz unten die stummgeschalteten. */
data class StorySections(
    val recent: List<AuthorStories> = emptyList(),
    val viewed: List<AuthorStories> = emptyList(),
    val muted: List<AuthorStories> = emptyList(),
) {
    /** Punkt am Tab „Aktuelles“: neue Status – stummgeschaltete zählen nicht. */
    val hasNew: Boolean get() = recent.isNotEmpty()
}

/** Ordnung der Statusliste, ohne Android – für Tests. */
object StoryLists {
    /**
     * Wie bei WhatsApp nur Status gespeicherter, nicht blockierter Kontakte ([visible]) – gelöschte verschwinden;
     * je Verfasser, der mit dem neuesten Status zuerst. [muted]: stummgeschaltete Kontakte. Status aus einem anderen Netz
     * über eine Bridge (P6, x:-IDs) gehören immer dazu: Die Bridge bekommt nur die Status der Kontakte im Netz.
     */
    fun authors(stories: List<StoryEntity>, myKey: String, visible: Set<String>, muted: Set<String>): List<AuthorStories> =
        stories.filter { it.authorKey != myKey && visibleAuthor(it.authorKey, visible) }
            .groupBy { it.authorKey }
            .map { (key, own) -> AuthorStories(key, own.sortedBy { it.createdAt }, own.any { !it.viewed }, own.maxOf { it.createdAt }, key in muted) }
            .sortedByDescending { it.latest }

    /** Stummgeschaltete kommen – gesehen oder nicht – in ihren eigenen Abschnitt. */
    fun sections(authors: List<AuthorStories>): StorySections = StorySections(
        recent = authors.filter { it.unseen && !it.muted },
        viewed = authors.filter { !it.unseen && !it.muted },
        muted = authors.filter { it.muted },
    )

    /** Gehört [key] in die Statusliste? Gespeicherte Kontakte ([visible]) und Kontakte in anderen Netzen. */
    fun visibleAuthor(key: String, visible: Set<String>): Boolean = key in visible || NetIds.isExternal(key)

    /**
     * Nur ein Teil der Statusliste (P6, Filter über der Liste): [filter] null = alle, [MESHUP] = nur MeshUp-Kontakte, sonst
     * nur die Kontakte dieses Netzes.
     */
    fun filtered(authors: List<AuthorStories>, filter: String?): List<AuthorStories> = when (filter) {
        null -> authors
        MESHUP -> authors.filter { it.network == null }
        else -> authors.filter { it.network == filter }
    }

    /** Filter „nur MeshUp“. */
    const val MESHUP = "meshup"

    /** Wer nach [key] automatisch weiterläuft: die übrigen neuen – stummgeschaltete nie. */
    fun queueAfter(sections: StorySections, key: String): List<String> =
        sections.recent.map { it.key }.dropWhile { it != key }.drop(1)

    /** Wer in der Liste vor [key] steht (in Reihenfolge) – „Zurück“ auf dem ersten Status führt dorthin; leer, wenn [key] fehlt. */
    fun queueBefore(keys: List<String>, key: String): List<String> = keys.indexOf(key).let { i -> if (i <= 0) emptyList() else keys.take(i) }

    /** Wer nach [key] in der Liste [keys] steht; leer, wenn [key] fehlt. */
    fun queueAfter(keys: List<String>, key: String): List<String> = keys.indexOf(key).let { i -> if (i < 0) emptyList() else keys.drop(i + 1) }

    /**
     * Ring um das Profilbild in der Chatliste (und im Widget): laufende Status je Kontakt (gesehen?, zeitlich
     * geordnet) – wie im Status-Tab nur gespeicherte, nicht blockierte ([visible]). Stummgeschaltete ([muted])
     * bekommen wie bei WhatsApp keinen Ring, auch keinen grauen: Ihre Status stehen nur noch eingeklappt
     * unter „Stummgeschaltet“, ein Ring in der Chatliste machte wieder auf sie aufmerksam (und grau hieße
     * „schon gesehen“, was nicht stimmt).
     */
    fun rings(stories: List<StoryEntity>, visible: Set<String>, muted: Set<String>, now: Long): Map<String, List<Boolean>> =
        stories.filter { it.expiresAt > now && visibleAuthor(it.authorKey, visible) && it.authorKey !in muted }
            .groupBy { it.authorKey }
            .mapValues { (_, list) -> list.sortedBy { it.createdAt }.map { it.viewed } }
}

/**
 * Laufende Status je Kontakt (Schlüssel → gesehen?, zeitlich geordnet) für den Ring um das Profilbild – in der Chatliste, im
 * Chat-Kopf und in der Kontaktinfo. Regeln wie [StoryLists.rings]; abgelaufene fallen spätestens nach einer Minute weg.
 */
fun observeStoryRings(c: AppContainer): Flow<Map<String, List<Boolean>>> = combine(
    c.stories.observeAll(),
    c.db.contacts().observeSaved(),
    c.settings.settings.map { it.storyMuted }.distinctUntilChanged(),
    flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(60_000)
        }
    },
) { stories, saved, muted, now ->
    StoryLists.rings(stories, saved.filter { !it.blocked }.mapTo(HashSet()) { it.key }, muted, now)
}

class StoriesViewModel(private val c: AppContainer) : ViewModel() {
    private val repo = c.stories
    val myKey: String = repo.myKey

    private fun <T> Flow<T>.state(initial: T): StateFlow<T> = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

    /** Läuft ein Status während der Anzeige ab, soll er auch ohne neue Daten verschwinden. */
    private val clock = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(30_000)
        }
    }

    /**
     * Null, bis die Datenbank geantwortet hat – der Betrachter soll nicht vorher schließen. Schaut niemand
     * mehr zu, verfällt der Stand (zurück auf null): Sonst sähe ein später geöffneter Betrachter (etwa aus
     * der Chatliste) eine veraltete Liste ohne den neuen Status und schlösse sich sofort.
     */
    val loadedStories: StateFlow<List<StoryEntity>?> =
        combine(repo.observeAll(), clock) { list, now -> list.filter { it.expiresAt > now } }
            .onEach { everLoaded.value = true }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), null)

    val stories: StateFlow<List<StoryEntity>> = loadedStories.map { it.orEmpty() }.state(emptyList())

    /** Einmal geladen? Bleibt wahr, auch wenn [loadedStories] verfällt – der Reiter zeigt vorher den Ladeindikator. */
    private val everLoaded = MutableStateFlow(false)
    val storiesLoaded: StateFlow<Boolean> = everLoaded

    val mine: StateFlow<List<StoryEntity>> = stories.map { list -> list.filter { it.authorKey == myKey } }.state(emptyList())

    val savedContacts: StateFlow<List<ContactEntity>> =
        c.db.contacts().observeSaved().map { list -> list.filter { !it.blocked } }.state(emptyList())

    /** Filter der Statusliste (P6): null = alle, [StoryLists.MESHUP] bzw. ein Netz. */
    val filter = MutableStateFlow<String?>(null)

    private val authors: StateFlow<List<AuthorStories>> = combine(stories, savedContacts, c.settings.settings) { list, saved, s ->
        StoryLists.authors(list, myKey, saved.mapTo(HashSet()) { it.key }, s.storyMuted)
    }.state(emptyList())

    /** Netze, aus denen gerade Status da sind (P6) – nur dann zeigt die Liste ihre Filter. */
    val storyNetworks: StateFlow<List<String>> = authors.map { list -> list.mapNotNull { it.network }.distinct().sorted() }.state(emptyList())

    /** Neue, angesehene und stummgeschaltete Status – nur von gespeicherten, nicht blockierten Kontakten. */
    val sections: StateFlow<StorySections> = combine(authors, filter) { list, f ->
        StoryLists.sections(StoryLists.filtered(list, f))
    }.state(StorySections())

    val contacts: StateFlow<Map<String, ContactEntity>> =
        c.repository.allContacts().map { list -> list.associateBy { it.key } }.state(emptyMap())

    /**
     * Kontakte in anderen Netzen, die Status zeigen bzw. eigene ansahen (P6). Fehlt ein Profilbild, holt die App es
     * (NetCommand „avatar“).
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val extPeople = combine(stories, repo.observeOwnViews()) { list, views ->
        (list.map { it.authorKey } + views.map { it.viewerKey }).filter { NetIds.isExternal(it) }.distinct().sorted()
    }.distinctUntilChanged().flatMapLatest { ids ->
        if (ids.isEmpty()) flowOf(emptyList()) else c.db.net().observeExtContactsIn(ids)
    }

    /** Name und Profilbild je Schlüssel bzw. x:-ID – MeshUp-Kontakte und (P6) Kontakte in anderen Netzen. */
    val people: StateFlow<Map<String, StoryPerson>> = combine(contacts, extPeople) { meshup, ext ->
        meshup.mapValues { (_, c) -> StoryPerson(c.displayName(), c.avatarPath) } +
            ext.associate { x ->
                val phone = c.networks.identifiersOf(x).firstOrNull { it.startsWith("tel:") }?.removePrefix("tel:")
                x.id to StoryPerson(x.name?.takeIf { it.isNotBlank() } ?: phone ?: Strings.get(R.string.net_unknown_contact), x.avatarPath, x.network)
            }
    }.state(emptyMap())

    /** Wohin eigene Status auch gehen können (P6): die Bridge, deren Netz Status senden darf; null = keine. */
    val netStatusTarget: StateFlow<Networks.StatusTarget?> = c.networks.statusTargets.map { it.firstOrNull() }.state(c.networks.statusTargets.value.firstOrNull())

    /** Eigene Status, die das Netz nicht annahm (Hinweis). */
    val statusProblems: SharedFlow<String> = c.networks.statusProblems

    /** Name eines Netzes für die Plakette „über …“. */
    fun networkName(network: String?): String = c.networks.displayName(network)

    /** Eigener, im Netz gepostet (status.own): über welche eigene Nummer – nur bei mehreren Logins des Netzes, sonst null. */
    suspend fun netAccount(story: StoryEntity): String? = if (story.network == null) null else c.networks.loginLabel(story.netChatId)

    init {
        // Profilbilder der Kontakte in anderen Netzen, die in der Statusliste stehen, nachholen.
        viewModelScope.launch {
            extPeople.collect { list -> list.filter { it.avatar != null && it.avatarPath == null }.forEach { c.networks.ensureAvatar(it) } }
        }
    }

    /** Wer meine Status angesehen hat, je Status (neueste zuerst), samt Likes. */
    val views: StateFlow<Map<String, List<StoryViewEntity>>> =
        repo.observeOwnViews().map { list -> list.groupBy { it.storyId } }.state(emptyMap())

    /** Fremde Status, denen ich ein Like gegeben habe (Herz im Betrachter). */
    val liked: StateFlow<Set<String>> = repo.observeMyLikes().state(emptySet())

    val profile = c.settings.profile
    val settings = c.settings.settings
    val uploading: StateFlow<Float?> = repo.uploading

    fun markViewed(id: String) = viewModelScope.launch { repo.markViewed(id) }

    // Im App-Bereich: Das Löschen im Netz geht auch raus, wenn der Betrachter gleich danach schließt.
    fun delete(id: String) = c.appScope.launch { repo.delete(id) }

    /**
     * Lässt sich ein eigener, im Netz geposteter Status (status.own) dort gerade mit löschen? Die Bridge kennt ihn und kann
     * in diesem Netz Status senden (gekoppelt, Login aktiv).
     */
    fun deletesInNet(story: StoryEntity): Boolean =
        story.netEventId != null && story.netChatId != null && c.networks.statusTargets.value.any { it.network == story.network }

    // Im App-Bereich: Das Like geht auch raus, wenn der Betrachter gleich danach schließt.
    fun setLiked(id: String, liked: Boolean) = c.appScope.launch { repo.setLiked(id, liked) }

    /** Status eines Kontakts stummschalten bzw. wieder zeigen – rein lokal. */
    fun setMuted(key: String, muted: Boolean) = c.appScope.launch { c.settings.setStoryMuted(key, muted) }

    /** Chat mit dem Verfasser von [story] öffnen (Kopfzeile bzw. Menü des Betrachters); [onResult] mit der Chat-ID oder null. */
    fun chatFor(story: StoryEntity, onResult: (String?) -> Unit) = viewModelScope.launch {
        val id = runCatching { c.repository.chatForStory(story.authorKey, story.id) }.onFailure { Log.w("Stories", "Chat zum Status", it) }.getOrNull()
        onResult(id)
    }

    /** Chat mit einem Betrachter des eigenen Status [storyId] öffnen („Gesehen von“); [onResult] mit der Chat-ID oder null. */
    fun chatForViewer(storyId: String, viewerKey: String, onResult: (String?) -> Unit) = viewModelScope.launch {
        val id = runCatching { c.repository.chatForViewer(storyId, viewerKey) }.onFailure { Log.w("Stories", "Chat zum Betrachter", it) }.getOrNull()
        onResult(id)
    }

    // Status aus einem anderen Netz (P6): ChatRepository schickt die Antwort mit Status-Zitat über die Bridge.
    fun reply(story: StoryEntity, text: String, onDone: (Boolean) -> Unit) = viewModelScope.launch {
        val sent = runCatching { c.repository.sendStoryReply(story.authorKey, story.id, text) }.onFailure { Log.w("Stories", "Antwort auf Status", it) }.getOrNull()
        onDone(sent != null)
    }

    /**
     * Status in der Galerie ablegen ([StorySaver]) – läuft im App-Bereich weiter, auch wenn der Betrachter schon zu ist (ein
     * Video auf Abruf kann noch laden). [onWaiting]: Es lädt noch; [onDone]: Meldung zum Schluss. Der Verfasser erfährt nichts.
     */
    fun save(story: StoryEntity, textImage: Bitmap?, onWaiting: () -> Unit, onDone: (String) -> Unit) = c.appScope.launch {
        val result = runCatching {
            StorySaver(c.transfers, c.mediaExport).save(story, textImage) { withContext(Dispatchers.Main) { onWaiting() } }
        }.onFailure { Log.w("Stories", "Speichern fehlgeschlagen", it) }.getOrDefault(StorySaver.Result.Failed)
        val message = when (result) {
            is StorySaver.Result.Saved -> MediaExport.savedMessage(result.folder)
            StorySaver.Result.NotLoaded -> Strings.get(R.string.story_save_not_loaded)
            StorySaver.Result.Failed -> Strings.get(R.string.files_save_failed)
        }
        withContext(Dispatchers.Main) { onDone(message) }
    }

    fun setPrivacy(mode: Int, keys: Set<String>) = viewModelScope.launch { c.settings.setStoryPrivacy(mode, keys) }

    fun setAllowSave(allow: Boolean) = viewModelScope.launch { c.settings.setStoryAllowSave(allow) }

    /** Linkvorschau im Editor (Text-Status bzw. Bildunterschrift) – nur mit eingeschalteten Linkvorschauen. */
    val linkDraft = StoryLinkDraft(viewModelScope, enabled = { c.settings.settings.value.linkPreviews })

    /**
     * Gewählte Musik (3DNS Music): Aus dem Status wird damit ein Video mit Ton. Die Karte mit Cover und Titel zeichnen die Editoren
     * vor dem Posten ins Bild ([MusicCard]).
     */
    val music = MutableStateFlow<StoryMusic?>(null)

    // Senden läuft im App-Bereich weiter, auch wenn man den Editor schon verlassen hat.
    // [alsoNet] (P6): auch als Status im Netz einer Bridge (Schalter „Auch als WhatsApp-Status“). Die Linkvorschau aus dem
    // Editor geht mit; lädt sie noch, holt das Repository sie vor dem Verteilen (kurz).
    // [mentions]: Erwähnungen im Text, wie getippt (Bereiche im ungekürzten Text) – das Repository kürzt und prüft sie.
    /** [linkCard]: false = ohne Linkvorschau, der Link steht dann nur in der Bildunterschrift. */
    fun postImage(bitmap: Bitmap, caption: String?, alsoNet: Boolean = false, mentions: List<Mention> = emptyList(), linkCard: Boolean = true) {
        val link = if (linkCard) linkDraft.take(caption.orEmpty()) else StoryLinkDraft.Pick(null, fetch = false)
        val sound = music.value?.sound
        c.appScope.launch {
            post {
                if (sound != null) {
                    repo.postStill(bitmap, sound, caption, alsoNet, link.link, link.fetch, mentions)
                } else {
                    repo.postImage(bitmap, caption, alsoNet, link.link, link.fetch, mentions)
                }
            }
        }
    }

    /** [clip]: im Editor gewählter Ausschnitt (höchstens [eu.threedns.meshup.data.Stories.MAX_VIDEO_MS]); null = wie bisher. */
    fun postVideo(
        uri: Uri,
        overlay: Bitmap?,
        caption: String?,
        alsoNet: Boolean = false,
        clip: eu.threedns.meshup.files.ClipRange? = null,
        mentions: List<Mention> = emptyList(),
    ) {
        val link = linkDraft.take(caption.orEmpty())
        val sound = music.value?.sound
        c.appScope.launch { post { repo.postVideo(uri, overlay, caption, alsoNet, link.link, link.fetch, clip, mentions, sound) } }
    }

    fun postText(text: String, background: Int, font: Int, textScale: Float, alsoNet: Boolean = false, mentions: List<Mention> = emptyList()) {
        val link = linkDraft.take(text)
        c.appScope.launch { post { repo.postText(text, background, font, textScale, alsoNet, link.link, link.fetch, mentions) } }
    }

    /** Wen man in einem eigenen Status erwähnen kann: wer ihn sehen darf (Status-Datenschutz), mit Namen und Bild. */
    suspend fun mentionable(): Map<String, MentionPerson> = peopleOf(repo.recipients())

    /** Erwähnte in einem Status – mit dem Namen, unter dem ich sie kenne; Antippen öffnet gespeicherte Kontakte. */
    suspend fun mentionPeople(ids: List<String>): Map<String, MentionPerson> = peopleOf(ids.filter { it != myKey }.distinct())

    private suspend fun peopleOf(keys: List<String>): Map<String, MentionPerson> {
        if (keys.isEmpty()) return emptyMap()
        return c.db.contacts().getMany(keys).associate { contact ->
            val name = contact.displayName()
            contact.key to MentionPerson(contact.key, Mentions.label(name), known = name, avatar = contact.avatarPath, openable = contact.saved)
        }
    }

    private suspend fun post(block: suspend () -> String?) {
        val ok = runCatching { block() }.onFailure { Log.w("Stories", "Senden fehlgeschlagen", it) }.getOrNull() != null
        if (!ok) withContext(Dispatchers.Main) { Toast.makeText(c.app, R.string.story_post_failed, Toast.LENGTH_LONG).show() }
    }
}

/**
 * Verfasser im Status-Betrachter: [current], die davor ([past], der letzte ist der vorige – schon gezeigte bzw. in der Liste
 * davor stehende) und die danach ([next]). „Weiter“ nach dem letzten Status geht zum nächsten, „Zurück“ auf dem ersten zum
 * vorigen – dort beim letzten Status, wie am Computer.
 */
data class StoryAuthors(val current: String, val past: List<String>, val next: List<String>) {
    /** Zum nächsten Verfasser; null = keiner mehr (der Betrachter schließt). */
    fun forward(): StoryAuthors? = next.firstOrNull()?.let { StoryAuthors(it, past + current, next.drop(1)) }

    /**
     * Zum vorigen Verfasser, der noch Status hat ([hasStories] – inzwischen abgelaufene bzw. gelöschte fallen weg); null =
     * keiner (dann beginnt der erste Status von vorn).
     */
    fun backward(hasStories: (String) -> Boolean): StoryAuthors? {
        val i = past.indexOfLast(hasStories)
        if (i < 0) return null
        return StoryAuthors(past[i], past.take(i), listOf(current) + next)
    }
}
