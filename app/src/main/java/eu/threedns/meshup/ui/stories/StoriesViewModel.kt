package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryViewEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Status eines Kontakts für die Liste: alle aktuellen, ob noch ungesehene dabei sind, der neueste, ob stummgeschaltet. */
data class AuthorStories(val key: String, val stories: List<StoryEntity>, val unseen: Boolean, val latest: Long, val muted: Boolean = false)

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
     * je Verfasser, der mit dem neuesten Status zuerst. [muted]: stummgeschaltete Kontakte.
     */
    fun authors(stories: List<StoryEntity>, myKey: String, visible: Set<String>, muted: Set<String>): List<AuthorStories> =
        stories.filter { it.authorKey != myKey && it.authorKey in visible }
            .groupBy { it.authorKey }
            .map { (key, own) -> AuthorStories(key, own.sortedBy { it.createdAt }, own.any { !it.viewed }, own.maxOf { it.createdAt }, key in muted) }
            .sortedByDescending { it.latest }

    /** Stummgeschaltete kommen – gesehen oder nicht – in ihren eigenen Abschnitt. */
    fun sections(authors: List<AuthorStories>): StorySections = StorySections(
        recent = authors.filter { it.unseen && !it.muted },
        viewed = authors.filter { !it.unseen && !it.muted },
        muted = authors.filter { it.muted },
    )

    /** Wer nach [key] automatisch weiterläuft: die übrigen neuen – stummgeschaltete nie. */
    fun queueAfter(sections: StorySections, key: String): List<String> =
        sections.recent.map { it.key }.dropWhile { it != key }.drop(1)

    /**
     * Ring um das Profilbild in der Chatliste (und im Widget): laufende Status je Kontakt (gesehen?, zeitlich
     * geordnet) – wie im Status-Tab nur gespeicherte, nicht blockierte ([visible]). Stummgeschaltete ([muted])
     * bekommen wie bei WhatsApp keinen Ring, auch keinen grauen: Ihre Status stehen nur noch eingeklappt
     * unter „Stummgeschaltet“, ein Ring in der Chatliste machte wieder auf sie aufmerksam (und grau hieße
     * „schon gesehen“, was nicht stimmt).
     */
    fun rings(stories: List<StoryEntity>, visible: Set<String>, muted: Set<String>, now: Long): Map<String, List<Boolean>> =
        stories.filter { it.expiresAt > now && it.authorKey in visible && it.authorKey !in muted }
            .groupBy { it.authorKey }
            .mapValues { (_, list) -> list.sortedBy { it.createdAt }.map { it.viewed } }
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
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), null)

    val stories: StateFlow<List<StoryEntity>> = loadedStories.map { it.orEmpty() }.state(emptyList())

    val mine: StateFlow<List<StoryEntity>> = stories.map { list -> list.filter { it.authorKey == myKey } }.state(emptyList())

    val savedContacts: StateFlow<List<ContactEntity>> =
        c.db.contacts().observeSaved().map { list -> list.filter { !it.blocked } }.state(emptyList())

    /** Neue, angesehene und stummgeschaltete Status – nur von gespeicherten, nicht blockierten Kontakten. */
    val sections: StateFlow<StorySections> = combine(stories, savedContacts, c.settings.settings) { list, saved, s ->
        StoryLists.sections(StoryLists.authors(list, myKey, saved.mapTo(HashSet()) { it.key }, s.storyMuted))
    }.state(StorySections())

    val contacts: StateFlow<Map<String, ContactEntity>> =
        c.repository.allContacts().map { list -> list.associateBy { it.key } }.state(emptyMap())

    /** Wer meine Status angesehen hat, je Status (neueste zuerst), samt Likes. */
    val views: StateFlow<Map<String, List<StoryViewEntity>>> =
        repo.observeOwnViews().map { list -> list.groupBy { it.storyId } }.state(emptyMap())

    /** Fremde Status, denen ich ein Like gegeben habe (Herz im Betrachter). */
    val liked: StateFlow<Set<String>> = repo.observeMyLikes().state(emptySet())

    val profile = c.settings.profile
    val settings = c.settings.settings
    val uploading: StateFlow<Float?> = repo.uploading

    fun markViewed(id: String) = viewModelScope.launch { repo.markViewed(id) }

    fun delete(id: String) = viewModelScope.launch { repo.delete(id) }

    // Im App-Bereich: Das Like geht auch raus, wenn der Betrachter gleich danach schließt.
    fun setLiked(id: String, liked: Boolean) = c.appScope.launch { repo.setLiked(id, liked) }

    /** Status eines Kontakts stummschalten bzw. wieder zeigen – rein lokal. */
    fun setMuted(key: String, muted: Boolean) = c.appScope.launch { c.settings.setStoryMuted(key, muted) }

    fun reply(story: StoryEntity, text: String, onDone: (Boolean) -> Unit) = viewModelScope.launch {
        onDone(runCatching { c.repository.sendStoryReply(story.authorKey, story.id, text) }.getOrNull() != null)
    }

    fun setPrivacy(mode: Int, keys: Set<String>) = viewModelScope.launch { c.settings.setStoryPrivacy(mode, keys) }

    // Senden läuft im App-Bereich weiter, auch wenn man den Editor schon verlassen hat.
    fun postImage(bitmap: Bitmap, caption: String?) = c.appScope.launch { post { repo.postImage(bitmap, caption) } }

    fun postVideo(uri: Uri, overlay: Bitmap?, caption: String?) = c.appScope.launch { post { repo.postVideo(uri, overlay, caption) } }

    fun postText(text: String, background: Int, font: Int, textScale: Float) = c.appScope.launch { post { repo.postText(text, background, font, textScale) } }

    private suspend fun post(block: suspend () -> String?) {
        val ok = runCatching { block() }.onFailure { Log.w("Stories", "Senden fehlgeschlagen", it) }.getOrNull() != null
        if (!ok) withContext(Dispatchers.Main) { Toast.makeText(c.app, R.string.story_post_failed, Toast.LENGTH_LONG).show() }
    }
}
