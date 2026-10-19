package eu.threedns.meshup.ui.nav

import androidx.compose.animation.EnterExitState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlin.math.abs

/**
 * Seitenübergänge: Berührungen nur für einen Bildschirm, der an seinem Platz steht – nicht für einen, der gerade geht (zurück
 * bzw. die Zurück-Geste, oder ein neuer schiebt sich darüber), und nicht für einen, der noch hereinfährt. Sonst startete ein
 * Tipp mitten im Übergang – doppelt auf eine Chatzeile, zweimal „zurück“, gleich nach „zurück“ der nächste Chat – einen
 * weiteren: Die Seite, die gerade unterwegs war, blieb dann auf halbem Weg stehen und lag unter der neuen, bis alles durch war.
 *
 * Ebenso die Zurück-Geste, solange die Seite noch hereinfährt: Sie wird ein gewöhnliches „zurück“ ohne mitlaufende Vorschau.
 * Die Vorschau setzte NavDisplay mitten im Übergang auf und verzählte sich dabei in der Stapelfolge (zIndex): Der nächste
 * Bildschirm – etwa derselbe Chat gleich noch einmal – fuhr dann unter der Startseite herein statt über ihr.
 */
@Composable
fun <T : Any> rememberTransitionInputGuard(): NavEntryDecorator<T> = remember {
    NavEntryDecorator { entry ->
        val transition = LocalNavAnimatedContentScope.current.transition
        val leaving = transition.targetState == EnterExitState.PostExit
        val arriving = transition.targetState == EnterExitState.Visible && transition.currentState != EnterExitState.Visible
        val navigator = LocalNavigator.current
        // Vor dem Inhalt angemeldet: Eigene Zurück-Handler der Seite (Suche zu, Auswahl aufheben …) gehen weiterhin vor, dieser
        // nur vor dem von NavDisplay.
        NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = arriving, onBackCompleted = { navigator.back() })
        // Hereinfahrend: noch seitlich verschoben. Die Feder braucht für den letzten Pixel länger, als man sieht – ab ein paar
        // dp gilt die Seite als angekommen.
        val inPlace = with(LocalDensity.current) { IN_PLACE.toPx() }
        var moving by remember { mutableStateOf(false) }
        Box(Modifier.onGloballyPositioned { moving = abs(it.positionInRoot().x) > inPlace }, propagateMinConstraints = true) {
            entry.Content()
            // Liegt über dem Inhalt: Berührungen erreichen ihn gar nicht erst (Geschwister teilen sie nicht).
            if (leaving || moving) {
                Box(
                    Modifier.matchParentSize().pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    },
                )
            }
        }
    }
}

private val IN_PLACE = 8.dp
