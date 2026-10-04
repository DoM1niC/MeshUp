package eu.threedns.meshup.ui.components

import android.view.KeyEvent
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Lautstärketasten für die Oberfläche: MainActivity meldet jeden Druck hierher, ohne ihn zu verbrauchen – die Lautstärke
 * ändert sich wie immer. So hebt etwa „lauter“ im Status-Betrachter die Stummschaltung auf (wie bei Instagram).
 */
object VolumeKeys {
    private val listeners = CopyOnWriteArrayList<(up: Boolean) -> Unit>()

    /** Aus Activity.dispatchKeyEvent: nur das erste Drücken zählt, nicht das Wiederholen beim Halten. */
    fun dispatch(event: KeyEvent) {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return
        val up = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> true
            KeyEvent.KEYCODE_VOLUME_DOWN -> false
            else -> return
        }
        listeners.forEach { runCatching { it(up) } }
    }

    /** [listener] bekommt true für „lauter“, false für „leiser“; das Ergebnis meldet ihn wieder ab. */
    fun listen(listener: (up: Boolean) -> Unit): () -> Unit {
        listeners += listener
        return { listeners -= listener }
    }
}
