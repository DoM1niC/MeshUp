package eu.threedns.meshup.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.media3.common.C
import androidx.media3.common.Player
import eu.threedns.meshup.ui.nav.LocalContainer

/**
 * Ein Player der Oberfläche (Video, Status-Video) als Tonquelle der App ([eu.threedns.meshup.audio.AudioSources]):
 * Spielt er mit Ton, halten Musik und Sprachnachrichten an; beginnen diese, hält er an. So läuft immer nur eins.
 * [muted] (stummes Status-Video): keine Tonquelle – Musik läuft weiter, und das Video läuft weiter, wenn Musik beginnt.
 */
@Composable
fun SingleSoundSource(player: Player, muted: Boolean = false) {
    val sources = LocalContainer.current.audioSources
    val silent by rememberUpdatedState(muted)
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Stumme Clips (ohne Tonspur) lassen Musik weiterlaufen.
                if (isPlaying && !silent && player.currentTracks.containsType(C.TRACK_TYPE_AUDIO)) sources.claim(player)
            }
        }
        player.addListener(listener)
        val unregister = sources.register(player) { if (!silent) player.pause() }
        onDispose {
            unregister()
            player.removeListener(listener)
        }
    }
    // Ton eingeschaltet, während es schon läuft: jetzt halten die anderen an.
    LaunchedEffect(player, muted) {
        if (!muted && player.isPlaying && player.currentTracks.containsType(C.TRACK_TYPE_AUDIO)) sources.claim(player)
    }
}
