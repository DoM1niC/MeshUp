package eu.threedns.meshup.ui.chat

import android.content.Context
import android.net.Uri
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.ui.components.SingleSoundSource
import kotlinx.coroutines.delay

/**
 * Wiedergabe eines Videos im Sendedialog, bevor es verschickt wird (wie bei WhatsApp): Abspielen, Anhalten, Spulen.
 *
 * Es gibt höchstens einen Player – für die gerade gezeigte Seite ([bind]) – und den erst, wenn der Nutzer abspielt oder an
 * der Zeitleiste zieht. Beim Wechsel der Seite und beim Schließen wird er freigegeben. Gespielt wird die Galerie- bzw.
 * geteilte Uri direkt, ohne Kopie – zugeschnitten ([clip]) nur der Ausschnitt, die Zeitleiste reicht dann von dessen
 * Anfang bis zu dessen Ende.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Stable
class PreviewVideoState internal constructor(private val context: Context) {
    /** Das Video der gezeigten Seite, oder null (Foto). */
    var uri by mutableStateOf<Uri?>(null)
        private set

    /** Zugeschnitten: nur dieser Ausschnitt (ms der Quelle); null = das ganze Video. */
    var clip by mutableStateOf<ClipRange?>(null)
        private set

    /** Der Player, sobald der Nutzer abgespielt oder gespult hat; sonst null (das Vorschaubild steht). */
    var player by mutableStateOf<ExoPlayer?>(null)
        private set

    /** Soll laufen (auch während es noch puffert). */
    var playing by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
        private set

    /** Das erste Bild ist gezeichnet – bis dahin bleibt das Vorschaubild darüber (kein schwarzes Aufblitzen). */
    var firstFrame by mutableStateOf(false)
        private set
    var position by mutableLongStateOf(0L)
        private set
    private var playerDuration by mutableLongStateOf(0L)

    /** Länge aus der Analyse des Videos, solange es noch keinen Player gibt. */
    var knownDuration by mutableLongStateOf(0L)
    val duration: Long get() = playerDuration.takeIf { it > 0 } ?: knownDuration

    /** Während des Ziehens an der Zeitleiste der gezogene Anteil, sonst null. */
    var seeking by mutableStateOf<Float?>(null)
        private set
    val seekBar = SliderState()

    /** Fehlermeldung (Fehlercode), wenn das Video sich nicht abspielen lässt. */
    var error by mutableStateOf<String?>(null)
        private set

    private var softwareDecoder = false
    private var resumeAfterSeek = false

    /** Gezeigte Seite: ein anderes Video (oder keins) bzw. ein anderer Ausschnitt gibt den bisherigen Player frei. */
    fun bind(uri: Uri?, clip: ClipRange? = null) {
        if (uri == this.uri && clip == this.clip) return
        release()
        this.uri = uri
        this.clip = clip
        softwareDecoder = false
        error = null
        position = 0L
        playerDuration = 0L
        seekBar.value = 0f
    }

    /** Abspielen bzw. anhalten; am Ende beginnt es wieder von vorn. */
    fun toggle() {
        if (playing) {
            pause()
            return
        }
        val p = ensurePlayer() ?: return
        error = null
        if (VideoTime.restartFromBeginning(p.playbackState == Player.STATE_ENDED, p.currentPosition, duration)) p.seekTo(0)
        p.play()
        playing = true
    }

    fun pause() {
        player?.pause()
        playing = false
        resumeAfterSeek = false
    }

    /** Ziehen an der Zeitleiste: hält an und zeigt laufend das Bild an der gezogenen Stelle. */
    fun seekTo(fraction: Float) {
        val p = ensurePlayer() ?: return
        if (seeking == null) {
            resumeAfterSeek = playing
            p.pause()
            playing = false
            // Grob und schnell an den nächsten Schlüsselbild springen, solange gezogen wird.
            p.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        }
        seeking = fraction
        seekBar.value = fraction
        if (duration > 0) p.seekTo(VideoTime.target(fraction, duration))
    }

    /** Zeitleiste losgelassen: genau an die Stelle springen und weiterspielen, wenn es vorher lief. */
    fun seekFinished() {
        val fraction = seeking ?: return
        seeking = null
        val p = player ?: return
        p.setSeekParameters(SeekParameters.EXACT)
        val target = VideoTime.target(fraction, duration)
        p.seekTo(target)
        position = target
        if (resumeAfterSeek) {
            p.play()
            playing = true
        }
        resumeAfterSeek = false
    }

    /** Zeit und Länge nachführen (alle paar hundert ms, solange es einen Player gibt). */
    internal fun tick() {
        val p = player ?: return
        if (seeking == null) {
            position = p.currentPosition
            p.duration.takeIf { it > 0 && it != C.TIME_UNSET }?.let { playerDuration = it }
            seekBar.value = VideoTime.fraction(position, duration)
        }
    }

    fun release() {
        player?.release()
        player = null
        playing = false
        buffering = false
        firstFrame = false
        seeking = null
        resumeAfterSeek = false
    }

    private fun ensurePlayer(): ExoPlayer? {
        player?.let { return it }
        val u = uri ?: return null
        return create(u, startAt = 0L)
    }

    private fun create(uri: Uri, startAt: Long): ExoPlayer {
        firstFrame = false
        val p = ExoPlayer.Builder(context, videoRenderers(context, softwareDecoder))
            .setAudioAttributes(PREVIEW_AUDIO, true)
            .build()
        p.addListener(Listener(p))
        val item = MediaItem.Builder().setUri(uri).apply {
            clip?.let { c -> setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.startMs).setEndPositionMs(c.endMs).build()) }
        }.build()
        p.setMediaItem(item, startAt)
        p.prepare()
        player = p
        return p
    }

    private inner class Listener(private val p: ExoPlayer) : Player.Listener {
        override fun onRenderedFirstFrame() {
            if (player === p) firstFrame = true
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Etwa Audiofokus verloren (Anruf): dann steht es auch in der Bedienung.
            if (player === p && seeking == null) playing = playWhenReady && p.playbackState != Player.STATE_ENDED
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (player !== p) return
            buffering = playbackState == Player.STATE_BUFFERING
            if (playbackState == Player.STATE_ENDED) {
                playing = false
                p.pause()
                tick()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (player !== p) return
            val decoderProblem = error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
            val u = uri
            if (decoderProblem && !softwareDecoder && u != null) {
                // Hardware-Decoder scheitert: mit Software-Decoder an derselben Stelle neu.
                val at = p.currentPosition
                val resume = playing
                softwareDecoder = true
                p.release()
                player = null
                create(u, at).also { if (resume) it.play() }
            } else {
                this@PreviewVideoState.error = error.errorCodeName
                playing = false
            }
        }
    }

    private companion object {
        val PREVIEW_AUDIO: AudioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
    }
}

/**
 * Wiedergabe für das Video der gezeigten Seite ([uri], null bei Fotos), zugeschnitten nur [clip]; [knownDuration] aus der
 * Analyse (beim Ausschnitt dessen Länge), solange noch nicht abgespielt wurde. Hält an, wenn die App in den Hintergrund
 * geht, und gibt den Player beim Schließen frei.
 */
@Composable
fun rememberPreviewVideo(uri: Uri?, knownDuration: Long, clip: ClipRange? = null): PreviewVideoState {
    val context = LocalContext.current.applicationContext
    val state = remember { PreviewVideoState(context) }
    // Erst nach dem Zusammensetzen umschalten: kein Freigeben des Players mitten in der Komposition.
    SideEffect {
        state.bind(uri, clip)
        state.knownDuration = knownDuration
    }
    DisposableEffect(state) {
        onDispose { state.release() }
    }
    LifecycleResumeEffect(state) {
        onPauseOrDispose { state.pause() }
    }
    val player = state.player
    if (player != null) {
        // Immer nur eine Tonquelle: Musik und Sprachnachrichten halten an, solange das Video mit Ton läuft.
        SingleSoundSource(player)
        LaunchedEffect(player) {
            while (true) {
                state.tick()
                delay(if (state.playing) 100 else 250)
            }
        }
    }
    return state
}
