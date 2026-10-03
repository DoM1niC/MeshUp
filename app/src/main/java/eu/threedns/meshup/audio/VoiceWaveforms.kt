package eu.threedns.meshup.audio

import android.util.Log
import eu.threedns.meshup.data.db.MessageDao
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Wellenformen nachrechnen: Sprachnachrichten ohne brauchbare Wellenform (ältere Versionen, vom
 * Computer ohne Pegel, das alte Format, siehe [VoiceWaveform.needsAnalysis]) bekommen sie aus der
 * eigenen Tondatei. Das Ergebnis steht danach in der Datenbank – die Blase zeichnet sich neu, und
 * verknüpfte Computer bekommen es mit der nächsten Liste.
 *
 * Je Nachricht höchstens einmal je Prozess (auch wenn die Datei still ist und wieder nur Nullen
 * liefert), höchstens zwei Dateien gleichzeitig.
 */
class VoiceWaveforms(private val messages: MessageDao) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = Semaphore(2)
    private val requested = ConcurrentHashMap.newKeySet<String>()

    /** Startet die Berechnung im Hintergrund, falls [m] eine braucht. */
    fun request(m: MessageEntity) {
        if (m.kind != MessageKind.VOICE || m.deleted || !VoiceWaveform.needsAnalysis(m.waveform)) return
        val path = m.mediaPath ?: return
        if (!requested.add(m.id)) return
        scope.launch {
            running.withPermit {
                val waveform = VoiceAnalyzer.analyze(File(path)) ?: return@withPermit
                messages.setWaveform(m.id, waveform)
                Log.d(TAG, "Wellenform für ${m.id} aus der Tondatei berechnet")
            }
        }
    }

    fun requestAll(list: List<MessageEntity>) = list.forEach(::request)

    private companion object {
        const val TAG = "VoiceWaveforms"
    }
}
