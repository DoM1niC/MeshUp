package eu.threedns.meshup.audio

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlaybackState(
    val messageId: String? = null,
    val playing: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    val speed: Float = 1f,
    /** Wiedergabe läuft gerade über die Hörmuschel. */
    val earpiece: Boolean = false,
)

/**
 * Spielt Sprachnachrichten ab. Wie bei WhatsApp: hält man das Handy ans Ohr,
 * meldet der Näherungssensor „nah", der Bildschirm geht aus und die Wiedergabe
 * springt eine Sekunde zurück und läuft über die Hörmuschel weiter. Nimmt man
 * es weg, geht es über den Lautsprecher weiter. Mit Headset wird nicht umgeschaltet.
 */
class VoicePlayer(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val am = context.getSystemService(AudioManager::class.java)
    private val router = AudioRouter(context)
    private val screenLock = ProximityScreenLock(context)
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val proximity: Sensor? = sensors?.getDefaultSensor(Sensor.TYPE_PROXIMITY)

    private var player: MediaPlayer? = null
    private var path: String? = null
    private var ticker: Job? = null
    private var focus: AudioFocusRequest? = null
    private var sensorRegistered = false

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    /** Wird nach dem Start einer Nachricht aufgerufen (zum Markieren als abgespielt). */
    var onStarted: ((String) -> Unit)? = null

    /** Wird am Ende einer Nachricht aufgerufen (für automatisches Weiterspielen). */
    var onCompleted: ((String) -> Unit)? = null

    fun toggle(messageId: String, filePath: String, durationHint: Int) {
        val s = _state.value
        when {
            s.messageId == messageId && s.playing -> pause()
            s.messageId == messageId && player != null -> resume()
            else -> play(messageId, filePath, durationHint, startAt = 0)
        }
    }

    fun seek(messageId: String, fraction: Float, filePath: String, durationHint: Int) {
        val s = _state.value
        if (s.messageId != messageId || player == null) {
            play(messageId, filePath, durationHint, startAt = (fraction * durationHint).toInt())
            return
        }
        val target = (fraction * s.durationMs).toInt().coerceIn(0, s.durationMs)
        player?.seekTo(target)
        _state.update { it.copy(positionMs = target) }
    }

    /** Aktuelle Nachricht anhalten bzw. fortsetzen (Medien-Benachrichtigung, Kopfhörer-Taste). */
    fun playPause() {
        if (_state.value.playing) pause() else resumeCurrent()
    }

    fun pauseCurrent() {
        if (_state.value.playing) pause()
    }

    fun resumeCurrent() {
        if (!_state.value.playing && player != null) resume()
    }

    /** Spulen in der aktuellen Nachricht (Millisekunden). */
    fun seekTo(positionMs: Int) {
        val mp = player ?: return
        val target = positionMs.coerceIn(0, _state.value.durationMs.coerceAtLeast(0))
        mp.seekTo(target)
        _state.update { it.copy(positionMs = target) }
    }

    fun cycleSpeed() {
        val next = when (_state.value.speed) {
            1f -> 1.5f
            1.5f -> 2f
            else -> 1f
        }
        _state.update { it.copy(speed = next) }
        player?.takeIf { _state.value.playing }?.let { applySpeed(it, next) }
    }

    fun stop() {
        ticker?.cancel()
        player?.release()
        player = null
        path = null
        leaveEarpiece()
        unregisterSensor()
        abandonFocus()
        _state.update { PlaybackState(speed = it.speed) }
    }

    private fun play(messageId: String, filePath: String, durationHint: Int, startAt: Int) {
        stop()
        path = filePath
        _state.update { it.copy(messageId = messageId, durationMs = durationHint, positionMs = startAt) }
        if (!requestFocus()) Log.d(TAG, "Kein Audiofokus, spiele trotzdem")
        if (!startPlayer(filePath, earpiece = false, positionMs = startAt)) {
            stop()
            return
        }
        registerSensor()
        onStarted?.invoke(messageId)
    }

    private fun startPlayer(filePath: String, earpiece: Boolean, positionMs: Int): Boolean {
        val usage = if (earpiece) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA
        val mp = MediaPlayer()
        return try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            mp.setDataSource(filePath)
            mp.prepare()
            mp.setOnCompletionListener { onComplete() }
            if (positionMs > 0) mp.seekTo(positionMs.coerceAtMost(mp.duration))
            applySpeed(mp, _state.value.speed)
            mp.start()
            player = mp
            _state.update { it.copy(playing = true, durationMs = mp.duration.takeIf { d -> d > 0 } ?: it.durationMs, earpiece = earpiece) }
            startTicker()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Wiedergabe fehlgeschlagen", e)
            mp.release()
            false
        }
    }

    private fun applySpeed(mp: MediaPlayer, speed: Float) {
        runCatching { mp.playbackParams = mp.playbackParams.setSpeed(speed) }
    }

    private fun pause() {
        player?.pause()
        ticker?.cancel()
        leaveEarpiece()
        unregisterSensor()
        _state.update { it.copy(playing = false, earpiece = false) }
    }

    private fun resume() {
        val mp = player ?: return
        val p = path ?: return
        // Fokus erneut holen: nach einer Unterbrechung (anderer Player, Anruf) ist er weg.
        abandonFocus()
        if (!requestFocus()) Log.d(TAG, "Kein Audiofokus, spiele trotzdem")
        if (_state.value.earpiece) {
            mp.start()
        } else {
            // Nach Pause immer über den Lautsprecher fortsetzen (Player neu, falls er auf Hörmuschel lief).
            val pos = mp.currentPosition
            mp.release()
            player = null
            if (!startPlayer(p, earpiece = false, positionMs = pos)) return
        }
        registerSensor()
        _state.update { it.copy(playing = true) }
        startTicker()
    }

    private fun onComplete() {
        val id = _state.value.messageId
        stop()
        if (id != null) onCompleted?.invoke(id)
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                player?.let { mp -> runCatching { mp.currentPosition }.getOrNull()?.let { pos -> _state.update { it.copy(positionMs = pos) } } }
                delay(50)
            }
        }
    }

    // ---------------------------------------------------------------- Näherungssensor

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val sensor = proximity ?: return
            val near = event.values[0] < minOf(5f, sensor.maximumRange)
            val s = _state.value
            if (!s.playing || near == s.earpiece) return
            if (near && router.headsetConnected()) return
            switchOutput(near)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun switchOutput(earpiece: Boolean) {
        val mp = player ?: return
        val p = path ?: return
        val pos = runCatching { mp.currentPosition }.getOrDefault(0)
        mp.release()
        player = null
        if (earpiece) {
            router.start(AudioRoute.EARPIECE)
            screenLock.acquire()
        } else {
            leaveEarpiece()
        }
        // Beim Wechsel ans Ohr eine Sekunde zurück, damit nichts verloren geht.
        val resumeAt = if (earpiece) (pos - 1000).coerceAtLeast(0) else pos
        if (!startPlayer(p, earpiece, resumeAt)) stop()
    }

    private fun leaveEarpiece() {
        router.stop()
        screenLock.release()
    }

    private fun registerSensor() {
        val sensor = proximity ?: return
        if (sensorRegistered) return
        sensorRegistered = sensors?.registerListener(sensorListener, sensor, SensorManager.SENSOR_DELAY_NORMAL) == true
    }

    private fun unregisterSensor() {
        if (!sensorRegistered) return
        sensors?.unregisterListener(sensorListener)
        sensorRegistered = false
    }

    // ---------------------------------------------------------------- Audiofokus

    private fun requestFocus(): Boolean {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    if (_state.value.playing) pause()
                }
            }
            .build()
        focus = request
        return am.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        focus?.let { am.abandonAudioFocusRequest(it) }
        focus = null
    }

    companion object {
        private const val TAG = "VoicePlayer"
    }
}
