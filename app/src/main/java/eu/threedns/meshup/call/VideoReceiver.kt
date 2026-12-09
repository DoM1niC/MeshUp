package eu.threedns.meshup.call

import android.os.SystemClock
import android.util.Log
import android.view.Surface
import eu.threedns.meshup.mesh.protocol.CallSignal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bild eines Absenders: Fragmente zusammensetzen → Decoder → Anzeigefläche. Im 1:1-Anruf einer, im
 * Gruppen-Videoanruf einer je Teilnehmer. Empfang im Netzwerk-Thread (nur zusammensetzen, blockiert
 * nie), Dekodieren im Thread des [H264Decoder].
 */
class VideoReceiver(
    /** Signal an den Absender (KEYFRAME, VIDEO_SLOW). */
    private val sendSignal: (Int) -> Unit,
    /** Kein Decoder funktioniert auf diesem Gerät. */
    private val onFailure: () -> Unit,
) {
    @Volatile private var released = false
    private val reassembler = VideoReassembler()
    private val delays = VideoDelayMonitor()

    /** Wann ein Bild zu zeigen ist: im Takt des Absenders, nicht im Takt der Ankunft (nur unter [delays]). */
    private val playout = VideoPlayout()

    /** Tonvorlauf (Jitterpuffer) desselben Absenders in ms – das Bild wartet entsprechend ([VideoPlayout.syncFor]). */
    @Volatile var audioBufferMs: () -> Long = { 0L }
    private val _remote = MutableStateFlow<RemoteVideo?>(null)

    /** Was gerade von diesem Absender zu sehen ist; null = (noch) kein Bild. */
    val remote: StateFlow<RemoteVideo?> = _remote.asStateFlow()

    private val decoder = H264Decoder(
        onRendered = { _remote.value = it },
        onNeedKeyframe = { synchronized(reassembler) { reassembler.needKeyframe() } },
        onFailure = {
            Log.e(TAG, "Kein H.264-Decoder nutzbar")
            onFailure()
        },
    )

    /** Ein Paket von der Leitung (Netzwerk-Thread). */
    fun receive(packet: ByteArray) {
        if (released) return
        val (frame, request) = synchronized(reassembler) { reassembler.accept(packet) to reassembler.takeKeyframeRequest() }
        if (frame != null) {
            val now = SystemClock.elapsedRealtime()
            val sync = VideoPlayout.syncFor(audioBufferMs())
            val (slow, due) = synchronized(delays) { delays.onFrame(frame.timestampMs) to playout.dueAt(frame.timestampMs, now, sync) }
            if (slow) sendSignal(CallSignal.VIDEO_SLOW)
            decoder.submit(frame, due)
        }
        if (request) sendSignal(CallSignal.KEYFRAME)
    }

    /** Der Absender hat seine Kamera aus- oder auf Pause geschaltet (oder wechselt das Gerät). */
    fun remoteStopped() {
        synchronized(reassembler) { reassembler.reset() }
        synchronized(delays) {
            delays.reset()
            playout.reset()
        }
        decoder.reset()
        _remote.value = null
    }

    /** Der Absender ist dem Anruf erneut beigetreten und zählt seine Bilder wieder ab 0. */
    fun senderRestarted() {
        synchronized(reassembler) { reassembler.restart() }
        synchronized(delays) {
            delays.reset()
            playout.reset()
        }
        decoder.reset()
        _remote.value = null
    }

    /** Anzeigefläche für dieses Bild. */
    fun setSurface(surface: Surface) {
        decoder.setSurface(surface)
    }

    /** Die Anzeigefläche verschwindet; kehrt erst zurück, wenn der Decoder sie losgelassen hat. */
    fun detachSurface(surface: Surface) {
        decoder.detachSurface(surface)
    }

    /** Anrufbildschirm sichtbar? Sonst wird nichts dekodiert. */
    fun setVisible(visible: Boolean) {
        decoder.setActive(visible)
    }

    fun release() {
        if (released) return
        released = true
        decoder.release()
        _remote.value = null
    }

    private companion object {
        const val TAG = "CallVideo"
    }
}
