package eu.threedns.meshup.audio

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.P2PDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Stand der Musik-Wiedergabe (eine Tondatei aus einer Datei-Nachricht). */
data class MusicState(
    val messageId: String? = null,
    val fileId: String? = null,
    /** Dateiname – für die Benachrichtigung, solange die Tags noch nicht gelesen sind. */
    val fileName: String? = null,
    /** Soll spielen – auch solange noch Daten fehlen ([buffering]) oder kurz ein anderer Ton Vorrang hat. */
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Int = 0,
    /** 0 = noch unbekannt. */
    val durationMs: Int = 0,
    val speed: Float = 1f,
)

/** Abspielen ging schief; [unsupported]: Format bzw. Codec kann dieses Gerät nicht. */
data class MusicError(val messageId: String, val fileId: String, val unsupported: Boolean, val code: String)

/**
 * Spielt Musik und andere Tondateien aus Datei-Nachrichten mit ExoPlayer: MP3, WAV (PCM bis 32 Bit, auch 24 Bit/48 kHz),
 * M4A/AAC, Ogg (Opus, Vorbis), FLAC – je nachdem, welche Decoder das Gerät hat; was nicht geht, meldet [errors] und merkt
 * sich [unplayable]. Gelesen wird über [P2PDataSource] direkt aus dem verschlüsselten Datei-Speicher – auch während die
 * Datei noch lädt (fehlende Blöcke werden vorgezogen).
 *
 * Immer nur eine Tonquelle ([AudioSources]): Beginnt die Musik, enden Sprachnachrichten und Videos halten an; beginnen
 * diese, hält die Musik an. Gegenüber anderen Apps: Audiofokus (vorübergehender Verlust hält an bzw. dämpft und spielt
 * danach weiter) und „Kopfhörer abgezogen“ hält an – beides erledigt ExoPlayer. Im Hintergrund hält
 * [VoiceMediaSession] die App mit Medien-Benachrichtigung im Vordergrund. Nur auf dem Hauptthread benutzen.
 */
class MusicPlayer(
    private val context: Context,
    private val transfers: FileTransfers,
    private val sources: AudioSources,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var ticker: Job? = null

    private val _state = MutableStateFlow(MusicState())
    val state: StateFlow<MusicState> = _state.asStateFlow()

    private val _errors = MutableSharedFlow<MusicError>(extraBufferCapacity = 4)

    /** Fehler beim Abspielen – der offene Chat zeigt sie an. */
    val errors: SharedFlow<MusicError> = _errors.asSharedFlow()

    private val _unplayable = MutableStateFlow<Set<String>>(emptySet())

    /** Dateien (IDs), die dieses Gerät nicht abspielen kann – nur im Speicher. */
    val unplayable: StateFlow<Set<String>> = _unplayable.asStateFlow()

    init {
        sources.register(this) { pause() }
    }

    /** Antippen in der Blase: abspielen, anhalten oder weiterspielen. */
    fun toggle(messageId: String, fileId: String, fileName: String?, durationHint: Int) {
        val s = _state.value
        when {
            s.messageId == messageId && s.playing -> pause()
            s.messageId == messageId && player != null -> play()
            else -> start(messageId, fileId, fileName, durationHint, startAt = 0)
        }
    }

    /** Auf der Leiste gespult: in der laufenden Datei, sonst diese ab der Stelle abspielen. */
    fun seek(messageId: String, fileId: String, fileName: String?, fraction: Float, durationHint: Int) {
        val s = _state.value
        val f = fraction.coerceIn(0f, 1f)
        if (s.messageId != messageId || player == null) {
            start(messageId, fileId, fileName, durationHint, startAt = (f * durationHint).toLong())
            return
        }
        val duration = s.durationMs.takeIf { it > 0 } ?: durationHint
        seekTo((f * duration).toLong())
    }

    fun play() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
        sources.claim(this)
        p.play()
        sync(p)
    }

    fun pause() {
        val p = player ?: return
        p.pause()
        sync(p)
    }

    /** Medien-Benachrichtigung, Kopfhörer-Taste. */
    fun playPause() {
        if (_state.value.playing) pause() else play()
    }

    /** Spulen in der laufenden Datei (Millisekunden). */
    fun seekTo(positionMs: Long) {
        val p = player ?: return
        val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: _state.value.durationMs.toLong()
        val target = if (duration > 0) positionMs.coerceIn(0, duration) else positionMs.coerceAtLeast(0)
        p.seekTo(target)
        _state.update { it.copy(positionMs = target.toInt()) }
    }

    fun cycleSpeed() {
        val next = when (_state.value.speed) {
            1f -> 1.5f
            1.5f -> 2f
            else -> 1f
        }
        player?.setPlaybackSpeed(next)
        _state.update { it.copy(speed = next) }
    }

    /** Ganz aufhören (Benachrichtigung weggewischt, Datei gelöscht, Ende); die Geschwindigkeit bleibt. */
    fun stop() {
        ticker?.cancel()
        ticker = null
        player?.let {
            it.removeListener(listener)
            it.release()
        }
        player = null
        _state.update { MusicState(speed = it.speed) }
    }

    private fun start(messageId: String, fileId: String, fileName: String?, durationHint: Int, startAt: Long) {
        stop()
        val speed = _state.value.speed
        val p = ExoPlayer.Builder(context)
            .setAudioAttributes(ATTRIBUTES, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        p.addListener(listener)
        val source = ProgressiveMediaSource.Factory(P2PDataSource.Factory(transfers, fileId), extractors())
            .createMediaSource(MediaItem.fromUri("meshup-file://$fileId"))
        p.setMediaSource(source, startAt.coerceAtLeast(0))
        p.setPlaybackSpeed(speed)
        p.prepare()
        player = p
        _state.value = MusicState(
            messageId = messageId,
            fileId = fileId,
            fileName = fileName,
            playing = true,
            buffering = true,
            positionMs = startAt.toInt(),
            durationMs = durationHint.coerceAtLeast(0),
            speed = speed,
        )
        // Erst die anderen Quellen anhalten, dann loslegen – sonst überlappt der Ton kurz.
        sources.claim(this)
        p.playWhenReady = true
        startTicker()
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val p = player ?: return
            if (playbackState == Player.STATE_ENDED) finished() else sync(p)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            player?.let(::sync)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            player?.let(::sync)
        }

        override fun onPlayerError(error: PlaybackException) = failed(error)
    }

    private fun sync(p: ExoPlayer) {
        _state.update {
            it.copy(
                playing = p.playWhenReady,
                buffering = p.playWhenReady && p.playbackState == Player.STATE_BUFFERING,
                positionMs = p.currentPosition.coerceAtLeast(0).toInt(),
                durationMs = p.duration.takeIf { d -> d != C.TIME_UNSET && d > 0 }?.toInt() ?: it.durationMs,
            )
        }
        if (p.playWhenReady) startTicker() else ticker?.cancel()
    }

    /** Am Ende wie bei Sprachnachrichten: aufhören, die Blase steht wieder am Anfang. */
    private fun finished() = stopLater()

    private fun failed(error: PlaybackException) {
        val s = _state.value
        Log.w(TAG, "Wiedergabe von ${s.fileId} fehlgeschlagen: ${error.errorCodeName}", error)
        stopLater()
        val messageId = s.messageId ?: return
        val fileId = s.fileId ?: return
        val unsupported = error.errorCode in UNSUPPORTED
        if (unsupported) _unplayable.update { it + fileId }
        _errors.tryEmit(MusicError(messageId, fileId, unsupported, error.errorCodeName))
    }

    /** Aus einem Rückruf des Players heraus: erst danach freigeben – und nur, wenn inzwischen nichts Neues läuft. */
    private fun stopLater() {
        val ending = player
        _state.update { it.copy(playing = false, buffering = false) }
        main.post { if (player === ending) stop() }
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                player?.let { p ->
                    _state.update {
                        it.copy(
                            positionMs = p.currentPosition.coerceAtLeast(0).toInt(),
                            buffering = p.playWhenReady && p.playbackState == Player.STATE_BUFFERING,
                        )
                    }
                }
                delay(TICK_MS)
            }
        }
    }

    private companion object {
        const val TAG = "MusicPlayer"
        const val TICK_MS = 200L

        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        /** Diese Fehler heißen: Das Gerät kann Format oder Codec nicht (oder die Datei ist kein lesbarer Ton). */
        val UNSUPPORTED = setOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        )

        /** MP3 und ADTS-AAC ohne Inhaltsverzeichnis lassen sich trotzdem spulen (nach der mittleren Bitrate). */
        fun extractors() = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
    }
}
