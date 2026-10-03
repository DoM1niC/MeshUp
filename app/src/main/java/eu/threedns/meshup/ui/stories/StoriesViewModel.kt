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

/** Status eines Kontakts für die Liste: alle aktuellen, ob noch ungesehene dabei sind, der neueste. */
data class AuthorStories(val key: String, val stories: List<StoryEntity>, val unseen: Boolean, val latest: Long)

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

    /** Wie bei WhatsApp: nur Status gespeicherter, nicht blockierter Kontakte – gelöschte verschwinden. */
    val authors: StateFlow<List<AuthorStories>> = combine(stories, savedContacts) { list, saved ->
        val visible = saved.mapTo(HashSet()) { it.key }
        list.filter { it.authorKey != myKey && it.authorKey in visible }
            .groupBy { it.authorKey }
            .map { (key, own) -> AuthorStories(key, own.sortedBy { it.createdAt }, own.any { !it.viewed }, own.maxOf { it.createdAt }) }
            .sortedByDescending { it.latest }
    }.state(emptyList())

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

    fun reply(story: StoryEntity, text: String, onDone: (Boolean) -> Unit) = viewModelScope.launch {
        onDone(runCatching { c.repository.sendStoryReply(story.authorKey, story.id, text) }.getOrNull() != null)
    }

    fun setPrivacy(mode: Int, keys: Set<String>) = viewModelScope.launch { c.settings.setStoryPrivacy(mode, keys) }

    // Senden läuft im App-Bereich weiter, auch wenn man den Editor schon verlassen hat.
    fun postImage(bitmap: Bitmap, caption: String?) = c.appScope.launch { post { repo.postImage(bitmap, caption) } }

    fun postVideo(uri: Uri, overlay: Bitmap?, caption: String?) = c.appScope.launch { post { repo.postVideo(uri, overlay, caption) } }

    fun postText(text: String, background: Int, font: Int) = c.appScope.launch { post { repo.postText(text, background, font) } }

    private suspend fun post(block: suspend () -> String?) {
        val ok = runCatching { block() }.onFailure { Log.w("Stories", "Senden fehlgeschlagen", it) }.getOrNull() != null
        if (!ok) withContext(Dispatchers.Main) { Toast.makeText(c.app, R.string.story_post_failed, Toast.LENGTH_LONG).show() }
    }
}
