package eu.threedns.meshup.ui.stories

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import eu.threedns.meshup.ui.components.VolumeKeys

/**
 * Ton der Video-Status wie bei WhatsApp:
 *  - Handy lautlos oder auf Vibration: immer stumm – bis man aufs Lautsprecher-Symbol tippt oder die Lauter-Taste drückt.
 *    Das gilt nur, solange der Betrachter offen ist, und wird nicht gemerkt.
 *  - Handy laut: die gemerkte Wahl (anfangs mit Ton). Nur hier wird Umschalten gemerkt ([StorySoundPrefs]) – auch über
 *    Neustarts.
 * Früher gab es dazu „Ton automatisch (nach Klingelmodus)“ samt „Bitte nicht stören“ und Medienlautstärke – das entfällt.
 * Reine Entscheidung ohne Android, für Tests.
 */
object StorySound {
    /** Klingelmodus des Handys (AudioManager.RINGER_MODE_*). */
    enum class Ringer { NORMAL, VIBRATE, SILENT }

    /** Lautlos oder Vibration: Status-Videos fangen stumm an. */
    fun quiet(ringer: Ringer): Boolean = ringer != Ringer.NORMAL

    /**
     * Wahl des Tons: [saved] = gemerkt für ein lautes Handy (true = stumm), [session] = in diesem Betrachter bei lautlosem
     * Handy (null = noch nichts gewählt, also stumm).
     */
    data class Choice(val saved: Boolean, val session: Boolean? = null)

    fun muted(ringer: Ringer, choice: Choice): Boolean = if (quiet(ringer)) choice.session ?: true else choice.saved

    /** Symbol angetippt: das Gegenteil von dem, was gerade gilt – gemerkt nur bei lautem Handy. */
    fun toggled(ringer: Ringer, choice: Choice): Choice =
        if (quiet(ringer)) choice.copy(session = !muted(ringer, choice)) else choice.copy(saved = !choice.saved)

    /** Lauter-Taste: hebt eine Stummschaltung auf (bei lautem Handy gemerkt), sonst bleibt alles. */
    fun afterVolumeUp(ringer: Ringer, choice: Choice): Choice = when {
        !muted(ringer, choice) -> choice
        quiet(ringer) -> choice.copy(session = false)
        else -> choice.copy(saved = false)
    }

    fun ringer(mode: Int): Ringer = when (mode) {
        AudioManager.RINGER_MODE_SILENT -> Ringer.SILENT
        AudioManager.RINGER_MODE_VIBRATE -> Ringer.VIBRATE
        else -> Ringer.NORMAL
    }

    /** Gespeicherte Wahl (SharedPreferences): „off“ = stumm, sonst mit Ton – auch die frühere „automatisch“ (kein Eintrag). */
    fun parse(stored: String?): Boolean = stored == OFF

    fun stored(muted: Boolean): String = if (muted) OFF else ON

    private const val ON = "on"
    private const val OFF = "off"
}

/** Gemerkte Wahl für den Ton der Video-Status bei lautem Handy – übersteht einen Neustart (wie der Filter der Chatliste). */
class StorySoundPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("story_viewer", Context.MODE_PRIVATE)

    var muted: Boolean
        get() = StorySound.parse(prefs.getString(SOUND, null))
        set(value) = prefs.edit { putString(SOUND, StorySound.stored(value)) }

    private companion object {
        const val SOUND = "sound"
    }
}

/** Klingelmodus lesen – ohne Berechtigung. */
fun readRinger(context: Context): StorySound.Ringer {
    val audio = runCatching { context.getSystemService(AudioManager::class.java) }.getOrNull()
    return StorySound.ringer(runCatching { audio?.ringerMode }.getOrNull() ?: AudioManager.RINGER_MODE_NORMAL)
}

/** Ton der Video-Status im Betrachter: gemerkte Wahl, Wahl dieses Betrachters bei lautlosem Handy und der Klingelmodus. */
@Stable
class StorySoundState(private val prefs: StorySoundPrefs, ringer: StorySound.Ringer) {
    var choice by mutableStateOf(StorySound.Choice(saved = prefs.muted))
        private set
    var ringer by mutableStateOf(ringer)
        internal set

    val muted: Boolean get() = StorySound.muted(ringer, choice)

    /** Symbol angetippt (bei lautem Handy gemerkt, sonst nur bis der Betrachter zugeht). */
    fun toggle() = apply(StorySound.toggled(ringer, choice))

    fun volumeUp() = apply(StorySound.afterVolumeUp(ringer, choice))

    /** Neuer Video-Status: Klingelmodus frisch lesen (falls eine Änderung ohne Rundruf kam). */
    fun refresh(context: Context) {
        ringer = readRinger(context)
    }

    private fun apply(next: StorySound.Choice) {
        if (next.saved != choice.saved) prefs.muted = next.saved
        choice = next
    }
}

/**
 * Ton der Video-Status, solange der Betrachter offen ist: Der Klingelmodus wird live übernommen (lautlos bzw. Vibration →
 * stumm), die Lauter-Taste hebt eine Stummschaltung auf ([VolumeKeys]).
 */
@Composable
fun rememberStorySound(): StorySoundState {
    val context = LocalContext.current.applicationContext
    val state = remember { StorySoundState(StorySoundPrefs(context), readRinger(context)) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                state.ringer = readRinger(context)
            }
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        val unlisten = VolumeKeys.listen { up -> if (up) state.volumeUp() }
        onDispose {
            unlisten()
            if (registered) runCatching { context.unregisterReceiver(receiver) }
        }
    }
    return state
}
