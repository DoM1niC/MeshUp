package eu.threedns.meshup.lock

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Einstellungen der gesperrten Chats, die nur zu diesem Gerät gehören: „Gesperrte Chats ausblenden“ und der Hash des
 * Geheimcodes ([ChatLockCode]). Eigene Datei statt der Einstellungen (DataStore): Die kommen ins Backup und teils zu den
 * anderen eigenen Handys – der Hash soll weder das eine noch das andere. Nach dem Wiederherstellen bzw. auf einem weiteren
 * Handy sind die gesperrten Chats also gesperrt, aber nicht ausgeblendet; der Eintrag „Gesperrte Chats“ steht dann wieder oben
 * in der Chatliste.
 */
class ChatLockPrefs private constructor(private val prefs: SharedPreferences) {
    /** [hidden]: „Gesperrte Chats“ nicht in der Chatliste, nur über den Geheimcode in der Suche; [hasCode]: ein Code ist gesetzt. */
    data class State(val hidden: Boolean, val hasCode: Boolean)

    private val _state = MutableStateFlow(read())
    val state: StateFlow<State> = _state.asStateFlow()

    private fun read(): State {
        val code = ChatLockCode.decode(prefs.getString(KEY_CODE, null)) != null
        return State(hidden = code && prefs.getBoolean(KEY_HIDDEN, false), hasCode = code)
    }

    /** Gespeicherter Hash; null = kein Code. */
    fun code(): ChatLockCode.Hashed? = ChatLockCode.decode(prefs.getString(KEY_CODE, null))

    /** Neuen Code setzen (der alte gilt nicht mehr) und die gesperrten Chats ausblenden. */
    fun setCode(hashed: ChatLockCode.Hashed) {
        prefs.edit().putString(KEY_CODE, hashed.encode()).putBoolean(KEY_HIDDEN, true).commit()
        _state.value = read()
    }

    /** Ausblenden an bzw. aus – an nur mit Code. */
    fun setHidden(hidden: Boolean) {
        prefs.edit().putBoolean(KEY_HIDDEN, hidden).commit()
        _state.value = read()
    }

    /** Code löschen; ohne Code sind gesperrte Chats nicht mehr ausgeblendet. */
    fun removeCode() {
        prefs.edit().remove(KEY_CODE).putBoolean(KEY_HIDDEN, false).commit()
        _state.value = read()
    }

    companion object {
        private const val FILE = "chat_lock"
        private const val KEY_CODE = "code"
        private const val KEY_HIDDEN = "hidden"

        @Volatile private var instance: ChatLockPrefs? = null

        /** Eine Instanz je Prozess – App, Benachrichtigungen und Computer sehen denselben Stand. */
        fun get(context: Context): ChatLockPrefs = instance ?: synchronized(this) {
            instance ?: ChatLockPrefs(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)).also { instance = it }
        }
    }
}
