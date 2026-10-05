package eu.threedns.meshup.call

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Wiedergabe, solange ein Anruf den Tonweg hält, aber noch kein Gesprächston läuft: Stille, und während es beim
 * Gegenüber klingelt das Freizeichen (425 Hz, 1 s Ton, 4 s Pause).
 *
 * Dass dabei überhaupt etwas spielt, verlangt Android: Hat eine App den Kommunikationsmodus gesetzt, spielt aber
 * ein paar Sekunden lang nichts ab und nimmt nichts auf, setzt das System den Modus zurück – und mit ihm den gewählten
 * Tonweg (Lautsprecher). Ein ToneGenerator zählt dabei nicht als Wiedergabe der App: Nach zwei Ruftönen war der
 * Lautsprecher aus und das Freizeichen weg, angenommen ging es über die Hörmuschel weiter.
 */
class RingbackTone {
    /** Freizeichen hörbar (sonst Stille); beim Einschalten beginnt es mit dem Ton. */
    @Volatile var ringing = false

    @Volatile private var running = false
    private var player: Thread? = null

    fun start() {
        if (running) return
        running = true
        player = thread(name = "call-ringback", priority = Thread.MAX_PRIORITY) { play() }
    }

    /** Hält an und gibt die Wiedergabe frei, bevor der Gesprächston seine eigene öffnet. */
    fun stop() {
        running = false
        ringing = false
        player?.join(STOP_WAIT_MS)
        player = null
    }

    private fun play() {
        val track = runCatching {
            val minBuf = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minBuf, FRAME * 2 * 3))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.onFailure { Log.w(TAG, "Freizeichen nicht möglich: ${it.message}") }.getOrNull() ?: return
        val cycle = cycle()
        val frame = ShortArray(FRAME)
        var pos = 0
        var wasRinging = false
        try {
            track.play()
            while (running) {
                val on = ringing
                if (on && !wasRinging) pos = 0
                wasRinging = on
                if (on) {
                    for (i in 0 until FRAME) frame[i] = cycle[(pos + i) % cycle.size]
                    pos = (pos + FRAME) % cycle.size
                } else {
                    frame.fill(0)
                }
                // Blockiert, bis Platz im Puffer ist – gibt so den Takt vor.
                if (track.write(frame, 0, FRAME) < 0) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "Freizeichen beendet: ${e.message}")
        } finally {
            runCatching {
                track.pause()
                track.flush()
            }
            track.release()
        }
    }

    private companion object {
        const val TAG = "CallAudio"
        const val RATE = CallAudio.RATE
        const val FRAME = CallAudio.FRAME
        const val HZ = 425.0
        const val TONE_MS = 1_000
        const val PAUSE_MS = 4_000

        /** Etwa so laut wie zuvor der ToneGenerator (Lautstärke 70, rund −15 dB). */
        const val AMPLITUDE = 0.16 * Short.MAX_VALUE

        /** Weich ein- und ausblenden, sonst knackt es. */
        const val FADE_MS = 10
        const val STOP_WAIT_MS = 200L

        /** Ein Durchgang: Ton, dann Pause. */
        fun cycle(): ShortArray {
            val tone = RATE * TONE_MS / 1000
            val fade = RATE * FADE_MS / 1000
            val samples = ShortArray(RATE * (TONE_MS + PAUSE_MS) / 1000)
            for (i in 0 until tone) {
                val gain = min(1.0, min(i, tone - 1 - i).toDouble() / fade)
                samples[i] = (AMPLITUDE * gain * sin(2 * PI * HZ * i / RATE)).toInt().toShort()
            }
            return samples
        }
    }
}
