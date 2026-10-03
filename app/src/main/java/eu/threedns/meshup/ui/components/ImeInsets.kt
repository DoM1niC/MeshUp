package eu.threedns.meshup.ui.components

import android.os.Build
import android.view.View
import android.view.WindowInsetsAnimation
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** Länger als jede Tastatur-Animation: so lange darf der gemerkte Abstand vom Stand der Tastatur abweichen. */
private const val SETTLE_MS = 700L

/**
 * Hält den Tastatur-Abstand (imePadding) ehrlich. Compose merkt sich die Höhe der Tastatur in seltenen
 * Fällen über ihr Verschwinden hinaus: wenn sie zugeht, ohne dass Compose das Ende der Animation
 * mitbekommt – etwa weil die App gerade in den Hintergrund geht, der Bildschirm ausgeht oder ein
 * anderes Fenster (App-Sperre, Antworten aus der Benachrichtigung) die Tastatur übernimmt. Dann stünde
 * das Eingabefeld mitten im Bild, bis die App neu startet.
 *
 * Deshalb: beim Zurückkommen und wenn das Fenster wieder im Vordergrund ist, die Abstände neu
 * anfordern; und weicht der gemerkte Abstand länger als jede Animation vom Ziel der Tastatur ab (offen
 * oder zu), das verpasste Ende der Animation nachreichen. Einmal je Fenster, ganz oben einbinden.
 */
@Composable
fun ImeInsetsGuard() {
    val view = LocalView.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    // Das Ziel aktualisiert Compose mit jedem neuen Stand vom System – auch wenn es den Abstand selbst festhält.
    val target = WindowInsets.imeAnimationTarget
    LaunchedEffect(view, density) {
        snapshotFlow { ime.getBottom(density) to (target.getBottom(density) > 0) }
            .collectLatest { (bottom, wanted) ->
                if ((bottom > 0) == wanted) return@collectLatest
                // Läuft eine Animation, ändert sich der Abstand mit jedem Bild – dann bricht collectLatest ab.
                delay(SETTLE_MS)
                repairImeInsets(view)
            }
    }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(view, focused) {
        if (focused) view.requestApplyInsets()
    }
    LifecycleResumeEffect(view) {
        view.requestApplyInsets()
        onPauseOrDispose { }
    }
}

/**
 * Compose übernimmt neue Abstände nicht, solange es eine Tastatur-Animation für laufend hält. Hat es
 * deren Ende verpasst, wird es hier nachgereicht (nur ab Android 11 gibt es diese Animationen
 * wirklich); danach schickt das System den aktuellen Stand neu.
 */
private fun repairImeInsets(view: View) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        view.dispatchWindowInsetsAnimationEnd(WindowInsetsAnimation(android.view.WindowInsets.Type.ime(), null, 1))
    }
    view.requestApplyInsets()
}
