package eu.threedns.meshup.lock

import android.app.Activity
import android.os.Build
import java.util.WeakHashMap

/**
 * Vorschaubild der App in „Zuletzt verwendet“: aus mit der App-Sperre und solange ein gesperrter Chat zu sehen ist. Beim
 * Wechsel zwischen zwei Seiten desselben Chats (Chat → Medien) meldet sich die neue, bevor die alte geht – darum zählen alle,
 * die es gerade verbergen, nicht der letzte Aufruf.
 */
class RecentsPreview {
    private val owners = HashSet<Any>()

    /** App-Sperre eingeschaltet. */
    var appLock = false

    val hidden: Boolean get() = appLock || owners.isNotEmpty()

    fun hide(owner: Any) {
        owners += owner
    }

    fun release(owner: Any) {
        owners -= owner
    }

    /** Stand an Android geben (ab Android 13; davor schützt MainActivity das Bild beim Verlassen mit FLAG_SECURE). */
    fun apply(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) activity.setRecentsScreenshotEnabled(!hidden)
    }

    companion object {
        private val perActivity = WeakHashMap<Activity, RecentsPreview>()

        /** Nur auf dem Hauptthread. */
        fun of(activity: Activity): RecentsPreview = perActivity.getOrPut(activity) { RecentsPreview() }
    }
}
