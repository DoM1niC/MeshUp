package eu.threedns.meshup.ui.stories

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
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
 * Ton der Video-Status wie bei Instagram/WhatsApp: Das Lautsprecher-Symbol oben im Betrachter schaltet ihn aus und an.
 * Diese eigene Wahl gilt für alle folgenden Video-Status und übersteht Neustarts ([StorySoundPrefs]), bis man wieder
 * umschaltet – oder zurück auf automatisch stellt (langer Druck aufs Symbol, im Menü ⋮ „Ton automatisch“). Automatisch
 * richtet er sich nach dem Handy: lautlos, Vibration, „Bitte nicht stören“ oder Medienlautstärke 0 – dann stumm. Reine
 * Entscheidung ohne Android, für Tests.
 */
object StorySound {
    /** Klingelmodus des Handys (AudioManager.RINGER_MODE_*). */
    enum class Ringer { NORMAL, VIBRATE, SILENT }

    /** Was das Handy gerade vorgibt. */
    data class Phone(val ringer: Ringer, val doNotDisturb: Boolean, val mediaVolume: Int) {
        /** Ohne eigene Wahl stumm: nur bei „laut“, ohne „Bitte nicht stören“ und mit Medienlautstärke gibt es Ton. */
        val quiet: Boolean get() = ringer != Ringer.NORMAL || doNotDisturb || mediaVolume <= 0
    }

    /** Stumm? [manual]: eigene Wahl (true = stumm, false = mit Ton) oder null = automatisch nach [phone]. */
    fun muted(manual: Boolean?, phone: Phone): Boolean = manual ?: phone.quiet

    /** Eigene Wahl nach dem Antippen des Symbols: das Gegenteil von dem, was gerade gilt. */
    fun toggled(manual: Boolean?, phone: Phone): Boolean = !muted(manual, phone)

    /** Eigene Wahl nach der Lauter-Taste (wie bei Instagram): hebt eine Stummschaltung auf, sonst bleibt alles. */
    fun afterVolumeUp(manual: Boolean?, phone: Phone): Boolean? = if (muted(manual, phone)) false else manual

    /**
     * „Ton automatisch (nach Klingelmodus)“ angehakt ([automatic] = true): eigene Wahl vergessen, der Ton folgt wieder dem
     * Handy. Abgehakt: was gerade gilt, wird zur eigenen Wahl – am Ton ändert sich dabei nichts.
     */
    fun withAutomatic(automatic: Boolean, manual: Boolean?, phone: Phone): Boolean? = if (automatic) null else manual ?: phone.quiet

    fun ringer(mode: Int): Ringer = when (mode) {
        AudioManager.RINGER_MODE_SILENT -> Ringer.SILENT
        AudioManager.RINGER_MODE_VIBRATE -> Ringer.VIBRATE
        else -> Ringer.NORMAL
    }

    /** „Bitte nicht stören“ an (NotificationManager.INTERRUPTION_FILTER_*): nur Wichtiges, nur Wecker oder gar nichts. */
    fun doNotDisturb(filter: Int): Boolean = filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY ||
        filter == NotificationManager.INTERRUPTION_FILTER_NONE ||
        filter == NotificationManager.INTERRUPTION_FILTER_ALARMS

    /** Gespeicherter Wert der eigenen Wahl (SharedPreferences) – „off“ = stumm, „on“ = mit Ton, sonst automatisch. */
    fun parse(stored: String?): Boolean? = when (stored) {
        OFF -> true
        ON -> false
        else -> null
    }

    fun stored(manual: Boolean): String = if (manual) OFF else ON

    private const val ON = "on"
    private const val OFF = "off"
}

/** Eigene Wahl für den Ton der Video-Status – übersteht einen Neustart (wie der Filter der Chatliste). */
class StorySoundPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("story_viewer", Context.MODE_PRIVATE)

    var manual: Boolean?
        get() = StorySound.parse(prefs.getString(SOUND, null))
        set(value) = prefs.edit { if (value == null) remove(SOUND) else putString(SOUND, StorySound.stored(value)) }

    private companion object {
        const val SOUND = "sound"
    }
}

/**
 * Klingelmodus, „Bitte nicht stören“ und Medienlautstärke lesen – alles ohne Berechtigung (nur das Ändern von
 * „Bitte nicht stören“ bräuchte eine).
 */
fun readPhoneSound(context: Context): StorySound.Phone {
    val audio = runCatching { context.getSystemService(AudioManager::class.java) }.getOrNull()
    val notifications = runCatching { context.getSystemService(NotificationManager::class.java) }.getOrNull()
    return StorySound.Phone(
        ringer = StorySound.ringer(runCatching { audio?.ringerMode }.getOrNull() ?: AudioManager.RINGER_MODE_NORMAL),
        doNotDisturb = StorySound.doNotDisturb(
            runCatching { notifications?.currentInterruptionFilter }.getOrNull() ?: NotificationManager.INTERRUPTION_FILTER_ALL,
        ),
        mediaVolume = runCatching { audio?.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: 1,
    )
}

/** Ton der Video-Status im Betrachter: eigene Wahl (gemerkt) und der Stand des Handys. */
@Stable
class StorySoundState(private val prefs: StorySoundPrefs, phone: StorySound.Phone) {
    var manual by mutableStateOf(prefs.manual)
        private set
    var phone by mutableStateOf(phone)
        internal set

    val muted: Boolean get() = StorySound.muted(manual, phone)

    /** Ohne eigene Wahl: Ton nach Klingelmodus, „Bitte nicht stören“ und Medienlautstärke. */
    val automatic: Boolean get() = manual == null

    /** Symbol angetippt: gilt ab jetzt für alle Video-Status, bis wieder umgeschaltet wird. */
    fun toggle() = choose(StorySound.toggled(manual, phone))

    /** Zurück auf automatisch ([on] = true; langer Druck aufs Symbol, Menü) bzw. den Stand als eigene Wahl festhalten. */
    fun setAutomatic(on: Boolean) = choose(StorySound.withAutomatic(on, manual, phone))

    fun volumeUp() {
        StorySound.afterVolumeUp(manual, phone)?.let { if (it != manual) choose(it) }
    }

    /** Neuer Video-Status: Stand des Handys frisch lesen (falls eine Änderung ohne Rundruf kam). */
    fun refresh(context: Context) {
        phone = readPhoneSound(context)
    }

    private fun choose(value: Boolean?) {
        manual = value
        prefs.manual = value
    }
}

/**
 * Ton der Video-Status, solange der Betrachter offen ist: Klingelmodus, „Bitte nicht stören“ und Lautstärke werden live
 * übernommen (gilt nur ohne eigene Wahl), die Lauter-Taste hebt eine Stummschaltung auf ([VolumeKeys]).
 */
@Composable
fun rememberStorySound(): StorySoundState {
    val context = LocalContext.current.applicationContext
    val state = remember { StorySoundState(StorySoundPrefs(context), readPhoneSound(context)) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                state.phone = readPhoneSound(context)
            }
        }
        val filter = IntentFilter().apply {
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            // Nicht öffentlich, aber seit Jahren vom System gesendet: Lautstärke geändert (etwa über den Regler). Kommt er
            // nicht, gilt der neue Stand ab dem nächsten Video-Status bzw. Tastendruck.
            addAction(VOLUME_CHANGED_ACTION)
        }
        val registered = runCatching { ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }.isSuccess
        val main = Handler(Looper.getMainLooper())
        val unlisten = VolumeKeys.listen { up ->
            if (up) state.volumeUp()
            // Die Taste ändert die Lautstärke erst gleich danach.
            main.postDelayed({ state.phone = readPhoneSound(context) }, 200)
        }
        onDispose {
            unlisten()
            main.removeCallbacksAndMessages(null)
            if (registered) runCatching { context.unregisterReceiver(receiver) }
        }
    }
    return state
}

private const val VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"
