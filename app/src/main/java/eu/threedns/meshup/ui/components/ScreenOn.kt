package eu.threedns.meshup.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.keepScreenOn
import androidx.media3.common.Player

/**
 * Hält das Display an, solange [active] gilt – nur, solange wirklich etwas läuft (Video, Sprachnachricht, Aufnahme),
 * nicht schon, weil ein Player oder Sucher offen ist. Pausiert oder zu Ende, geht das Display nach der eingestellten Zeit
 * wieder aus. Compose zählt die Stellen je Fenster: Wollen zwei es gleichzeitig, schaltet keine es der anderen ab.
 */
fun Modifier.keepScreenOnWhile(active: Boolean): Modifier = if (active) keepScreenOn() else this

/**
 * Läuft [player] gerade – oder lädt er, um gleich weiterzuspielen? Pausiert, zu Ende oder nach einem Fehler nicht
 * (`playWhenReady` allein bleibt auch am Ende und nach Fehlern gesetzt).
 */
@Composable
fun rememberPlayerRunning(player: Player): Boolean {
    var running by remember(player) { mutableStateOf(player.running()) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                running = player.running()
            }
        }
        player.addListener(listener)
        running = player.running()
        onDispose { player.removeListener(listener) }
    }
    return running
}

private fun Player.running(): Boolean = isPlaying || (playWhenReady && playbackState == Player.STATE_BUFFERING)
