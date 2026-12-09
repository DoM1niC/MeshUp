package eu.threedns.meshup.desktop

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

/**
 * Takt der Ereignisse an Computer und Browser (Chatliste, offener Chat, Status, Anrufliste).
 *
 * Vorher war es `debounce(250)`: Jede Änderung startete die Wartezeit neu. Eine gesendete Nachricht (eingefügt, Chatliste,
 * dann „gesendet“) kam so erst 250 ms nach der letzten Änderung an, oft ein Mehrfaches davon. Bei Dauerfeuer (Tippen,
 * Online-Status) kam gar nichts.
 *
 * Jetzt: [SETTLE_MS] sammeln (ein Schreibvorgang ändert oft mehrere Tabellen kurz nacheinander), dann gleich senden.
 * Danach mindestens [GAP_MS] Pause, in der sich weitere Änderungen zu einem Ereignis sammeln. Die letzte Änderung kommt
 * immer an.
 */
internal object EventPacing {
    const val SETTLE_MS = 30L
    const val GAP_MS = 200L
}

/**
 * Siehe [EventPacing]: höchstens ein Wert je [gapMs], der erste nach [settleMs], immer der neueste. Was während des Sammelns
 * dazukommt, geht im selben Wert auf (kein zweites Ereignis hinterher). Der nächste Wert wartet, bis der Empfänger den
 * vorigen verarbeitet hat (Senden an den Computer).
 *
 * Im Standby: Jede Änderung hält die CPU kurz wach ([LinkAwake] aus dem Kontext der Sitzung, [LinkAwake.EVENT_MS]) – sonst
 * blieben die Wartezeiten hier im Tiefschlaf stehen und das Ereignis ginge erst mit dem nächsten Ping des Computers hinaus.
 */
internal fun <T> Flow<T>.paced(settleMs: Long = EventPacing.SETTLE_MS, gapMs: Long = EventPacing.GAP_MS): Flow<T> = channelFlow {
    val pending = Channel<T>(Channel.CONFLATED)
    val awake = currentCoroutineContext()[LinkAwake]
    launch {
        try {
            collect {
                awake?.hold(LinkAwake.EVENT_MS)
                pending.send(it)
            }
        } finally {
            pending.close()
        }
    }
    for (first in pending) {
        delay(settleMs)
        send(pending.tryReceive().getOrNull() ?: first)
        delay(gapMs)
    }
}.buffer(Channel.RENDEZVOUS)
