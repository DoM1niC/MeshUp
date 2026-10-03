package eu.threedns.meshup.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.media3.common.C
import androidx.media3.common.Player
import eu.threedns.meshup.ui.nav.LocalContainer

/**
 * Ein Player der Oberfläche (Video, Status-Video) als Tonquelle der App ([eu.threedns.meshup.audio.AudioSources]):
 * Spielt er mit Ton, halten Musik und Sprachnachrichten an; beginnen diese, hält er an. So läuft immer nur eins.
 */
@Composable
fun SingleSoundSource(player: Player) {
    val sources = LocalContainer.current.audioSources
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Stumme Clips (ohne Tonspur) lassen Musik weiterlaufen.
                if (isPlaying && player.currentTracks.containsType(C.TRACK_TYPE_AUDIO)) sources.claim(player)
            }
        }
        player.addListener(listener)
        val unregister = sources.register(player) { player.pause() }
        onDispose {
            unregister()
            player.removeListener(listener)
        }
    }
}
