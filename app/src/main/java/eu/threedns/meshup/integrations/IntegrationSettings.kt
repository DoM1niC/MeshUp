package eu.threedns.meshup.integrations

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import eu.threedns.meshup.data.IdentityStore
import eu.threedns.meshup.data.db.MessageEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/** Eigene Datei (`datastore/integrations.preferences_pb`), nicht `settings`: Zugänge gehören zu diesem Gerät, nicht ins Backup. */
private val Context.integrationStore: DataStore<Preferences> by preferencesDataStore(name = "integrations")

/** Zugang zu 3DNS Music; [url] ist normalisiert ([ServerUrl.normalize]), leer = nicht eingetragen. */
data class MusicPrefs(val enabled: Boolean = false, val url: String = "", val token: String = "") {
    val complete: Boolean get() = url.isNotEmpty() && token.isNotEmpty()
    val active: Boolean get() = enabled && complete
}

/** Wetterkarte im Status ([WeatherServer]); ab Werk an, denn gefragt wird erst, wenn jemand einen Ort wählt. */
data class WeatherPrefs(val enabled: Boolean = true, val places: List<WeatherPlace> = emptyList())

/** Wann der Assistent in einem Chat antwortet. */
enum class AssistantMode(val id: String) {
    OFF("aus"),

    /** Nur wenn ihn jemand anspricht: „@ki …“ oder als Antwort auf eine seiner Nachrichten. */
    CALLED("zuruf"),

    /** Auf jede Text- und, wenn das Umwandeln an ist, Sprachnachricht der Gegenseite – nur in Einzelchats. */
    EVERY("alle"),
}

/**
 * Wie gründlich das Modell vor der Antwort nachdenkt (`reasoning_effort`). [value] = Wert der Schnittstelle, null = der Server
 * entscheidet; [patienceMs] = so lange darf eine Antwort dann dauern.
 */
enum class AssistantEffort(val id: String, val value: String?, val patienceMs: Int) {
    AUTO("auto", null, 150_000),
    OFF("off", "none", 150_000),
    LOW("low", "low", 150_000),
    MEDIUM("medium", "medium", 150_000),
    HIGH("high", "high", 300_000),
    XHIGH("xhigh", "xhigh", 480_000),
    ;

    companion object {
        fun of(id: String?): AssistantEffort = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/** Zugang zum Sprachmodell, wie der Assistent antwortet und was der Server sonst noch tut (Sprachnachrichten in Text, Vorlesen). */
data class AssistantPrefs(
    val enabled: Boolean = false,
    val url: String = "",
    val token: String = "",
    val model: String = "",
    /** Eigene Anweisungen des Nutzers (Ton, was er nicht sagen soll …), zusätzlich zu den festen Regeln. */
    val instructions: String = "",
    /** Websuche und andere öffentliche Werkzeuge des Servers erlauben (`werkzeuge` von 3DNS LLM; andere Server überlesen es). */
    val web: Boolean = false,
    val effort: AssistantEffort = AssistantEffort.AUTO,
    /** Bilder im Chat mitschicken, wenn er antwortet ([AssistantRules.pictures]). */
    val pictures: Boolean = true,
    /** Knopf an Sprachnachrichten, der sie in Text umwandelt ([Transcripts]); der Assistent antwortet dann auch auf sie. */
    val transcribe: Boolean = false,
    /** Seit wann das an ist – auf Sprachnachrichten davor antwortet er nicht. */
    val transcribeSince: Long = 0,
    /** „Vorlesen“ bei Nachrichten ([ReadAloud]). */
    val speak: Boolean = false,
    /** Stimme zum Vorlesen; leer = die erste des Servers. */
    val voice: String = "",
    /** Seit wann er eingeschaltet ist – auf Nachrichten davor antwortet er nicht. */
    val since: Long = 0,
    /** Chats mit Assistent (nach Kennung); alle anderen sind aus. */
    val chats: Map<String, AssistantChat> = emptyMap(),
) {
    /** Ohne Token geht auch: ein eigener Server hinter VPN braucht oft keins. */
    val complete: Boolean get() = url.isNotEmpty()
    val active: Boolean get() = enabled && complete

    /** Beides braucht nur den Server, nicht den Assistenten – und geht auf jedem Gerät. */
    val canTranscribe: Boolean get() = complete && transcribe
    val canSpeak: Boolean get() = complete && speak

    /** Darf der Assistent auf die Sprachnachricht [m] antworten? */
    fun hears(m: MessageEntity): Boolean = canTranscribe && m.timestamp >= transcribeSince

    /** Der Assistent in diesem Chat; null = aus. */
    fun chat(conversationId: String): AssistantChat? =
        if (active) chats[conversationId]?.let { it.copy(since = maxOf(it.since, since)) } else null

    fun mode(conversationId: String): AssistantMode = chat(conversationId)?.mode ?: AssistantMode.OFF
}

/**
 * Dienste unter Einstellungen → Erweitert: Wetter und 3DNS Music (beides im Status) und der KI-Assistent. Je Gerät, ohne
 * Abgleich und nicht im Backup; die Token liegen mit dem Keystore-Schlüssel versiegelt ([IdentityStore.encrypt]).
 */
class IntegrationSettings(context: Context, scope: CoroutineScope, private val vault: IdentityStore) {
    private val store = context.integrationStore

    private object Keys {
        val weatherOn = booleanPreferencesKey("weather_on")
        val weatherPlaces = stringPreferencesKey("weather_places")
        val musicOn = booleanPreferencesKey("music_on")
        val musicUrl = stringPreferencesKey("music_url")
        val musicToken = stringPreferencesKey("music_token")
        val aiOn = booleanPreferencesKey("ai_on")
        val aiUrl = stringPreferencesKey("ai_url")
        val aiToken = stringPreferencesKey("ai_token")
        val aiModel = stringPreferencesKey("ai_model")
        val aiInstructions = stringPreferencesKey("ai_instructions")
        val aiWeb = booleanPreferencesKey("ai_web")
        val aiEffort = stringPreferencesKey("ai_effort")
        val aiPictures = booleanPreferencesKey("ai_pictures")
        val aiTranscribe = booleanPreferencesKey("ai_transcribe")
        val aiTranscribeSince = longPreferencesKey("ai_transcribe_since")
        val aiSpeak = booleanPreferencesKey("ai_speak")
        val aiVoice = stringPreferencesKey("ai_voice")
        val aiChats = stringPreferencesKey("ai_chats")
        val aiSince = longPreferencesKey("ai_since")
    }

    val weather: StateFlow<WeatherPrefs> = store.data
        .map { WeatherPrefs(it[Keys.weatherOn] ?: true, WeatherPlaces.decode(it[Keys.weatherPlaces])) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.Eagerly, WeatherPrefs())

    /** Ausschalten vergisst auch die zuletzt gewählten Orte. */
    suspend fun setWeatherEnabled(on: Boolean) = edit {
        it[Keys.weatherOn] = on
        if (!on) it.remove(Keys.weatherPlaces)
    }

    suspend fun addWeatherPlace(place: WeatherPlace) = edit {
        it[Keys.weatherPlaces] = WeatherPlaces.encode(WeatherPlaces.add(WeatherPlaces.decode(it[Keys.weatherPlaces]), place))
    }

    // Erst nach dem Start gelesen (Keystore): Bis dahin gelten beide als aus.
    val music: StateFlow<MusicPrefs> = store.data
        .map { MusicPrefs(it[Keys.musicOn] ?: false, it[Keys.musicUrl].orEmpty(), it[Keys.musicToken].orEmpty()) }
        .distinctUntilChanged()
        .map { it.copy(token = open(it.token)) }
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.Eagerly, MusicPrefs())

    val assistant: StateFlow<AssistantPrefs> = store.data
        .map {
            AssistantPrefs(
                enabled = it[Keys.aiOn] ?: false,
                url = it[Keys.aiUrl].orEmpty(),
                token = it[Keys.aiToken].orEmpty(),
                model = it[Keys.aiModel].orEmpty(),
                instructions = it[Keys.aiInstructions].orEmpty(),
                web = it[Keys.aiWeb] ?: false,
                effort = AssistantEffort.of(it[Keys.aiEffort]),
                pictures = it[Keys.aiPictures] ?: true,
                transcribe = it[Keys.aiTranscribe] ?: false,
                transcribeSince = it[Keys.aiTranscribeSince] ?: 0,
                speak = it[Keys.aiSpeak] ?: false,
                voice = it[Keys.aiVoice].orEmpty(),
                since = it[Keys.aiSince] ?: 0,
                chats = AssistantChats.decode(it[Keys.aiChats]),
            )
        }
        .distinctUntilChanged()
        .map { it.copy(token = open(it.token)) }
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.Eagerly, AssistantPrefs())

    /** Zugang speichern; leere Adresse entfernt ihn samt Token und schaltet aus. */
    suspend fun saveMusic(url: String, token: String, enabled: Boolean) = edit {
        it[Keys.musicOn] = enabled && url.isNotEmpty() && token.isNotEmpty()
        it[Keys.musicUrl] = url
        it[Keys.musicToken] = seal(token)
    }

    suspend fun setMusicEnabled(on: Boolean) = edit { it[Keys.musicOn] = on }

    /** Zugang speichern; leere Adresse entfernt ihn samt Token, Modell und Chats und schaltet alles aus, was ihn braucht. */
    suspend fun saveAssistant(url: String, token: String, model: String, enabled: Boolean) = edit {
        val before = it[Keys.aiUrl].orEmpty()
        switchAssistant(it, enabled && url.isNotEmpty())
        it[Keys.aiUrl] = url
        it[Keys.aiToken] = seal(token)
        it[Keys.aiModel] = model
        // Stimmen gehören zum Server.
        if (url != before) it.remove(Keys.aiVoice)
        if (url.isEmpty()) listOf(Keys.aiChats, Keys.aiTranscribe, Keys.aiSpeak).forEach { key -> it.remove(key) }
    }

    suspend fun setAssistantEnabled(on: Boolean) = edit { switchAssistant(it, on) }

    private fun switchAssistant(prefs: MutablePreferences, on: Boolean) {
        if (on && prefs[Keys.aiOn] != true) prefs[Keys.aiSince] = System.currentTimeMillis()
        prefs[Keys.aiOn] = on
    }

    suspend fun setAssistantModel(model: String) = edit { it[Keys.aiModel] = model }
    suspend fun setAssistantInstructions(text: String) = edit { it[Keys.aiInstructions] = text.trim().take(AssistantRules.MAX_INSTRUCTIONS) }
    suspend fun setAssistantWeb(on: Boolean) = edit { it[Keys.aiWeb] = on }
    suspend fun setAssistantEffort(effort: AssistantEffort) = edit { it[Keys.aiEffort] = effort.id }
    suspend fun setAssistantPictures(on: Boolean) = edit { it[Keys.aiPictures] = on }
    suspend fun setTranscribe(on: Boolean) = edit {
        if (on && it[Keys.aiTranscribe] != true) it[Keys.aiTranscribeSince] = System.currentTimeMillis()
        it[Keys.aiTranscribe] = on
    }
    suspend fun setSpeak(on: Boolean) = edit { it[Keys.aiSpeak] = on }
    suspend fun setVoice(voice: String) = edit { it[Keys.aiVoice] = voice }

    suspend fun setAssistantMode(conversationId: String, mode: AssistantMode) = edit {
        val chats = AssistantChats.decode(it[Keys.aiChats])
        it[Keys.aiChats] = AssistantChats.encode(
            if (mode == AssistantMode.OFF) chats - conversationId else chats + (conversationId to AssistantChat(mode, System.currentTimeMillis())),
        )
    }

    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        withContext(Dispatchers.IO) { store.edit { block(it) } }
    }

    private fun seal(token: String): String =
        if (token.isEmpty()) "" else Base64.encodeToString(vault.encrypt(token.encodeToByteArray()), Base64.NO_WRAP)

    /** Nicht lesbar (Keystore zurückgesetzt): wie nicht eingetragen – die Seite fragt dann wieder danach. */
    private fun open(sealed: String): String = if (sealed.isEmpty()) "" else try {
        vault.decrypt(Base64.decode(sealed, Base64.NO_WRAP)).decodeToString()
    } catch (e: Exception) {
        Log.w("Integrations", "Token nicht lesbar", e)
        ""
    }
}

/** Welche Chats den Assistenten haben, als Text: je Zeile „Modus Zeit Kennung“ (Kennungen von Netz-Chats enthalten Doppelpunkte). */
object AssistantChats {
    fun encode(chats: Map<String, AssistantChat>): String =
        chats.filterValues { it.mode != AssistantMode.OFF }.toSortedMap().entries.joinToString("\n") { "${it.value.mode.id} ${it.value.since} ${it.key}" }

    fun decode(text: String?): Map<String, AssistantChat> = text.orEmpty().lineSequence().mapNotNull { line ->
        val parts = line.split(' ', limit = 3)
        if (parts.size < 3 || parts[2].isEmpty()) return@mapNotNull null
        val mode = AssistantMode.entries.firstOrNull { it.id == parts[0] && it != AssistantMode.OFF } ?: return@mapNotNull null
        parts[2] to AssistantChat(mode, parts[1].toLongOrNull() ?: return@mapNotNull null)
    }.toMap()
}
