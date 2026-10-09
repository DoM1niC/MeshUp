package eu.threedns.meshup.ui.chat

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.call.CallActivity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.notifications.MissedCallActions
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * „Anrufen“ in der Benachrichtigung eines verpassten Anrufs (MainActivity): Der Chat des Anrufs geht mit der Nummer des
 * Auftrags auf (Chat.callBack) und führt ihn aus, sobald er zu sehen ist – also erst nach der App-Sperre. Ein Auftrag gilt
 * einmal (danach null) und nur [MAX_AGE_MS] lang: Wer unter der App-Sperre abbricht und die App erst viel später wieder
 * entsperrt, ruft nicht mehr ungewollt zurück – der Chat bleibt nur offen. Nach einem Neustart des Prozesses ist er ohnehin
 * weg.
 */
internal object MissedCallBackRequests {
    /**
     * [conversationId] = Chat des verpassten Anrufs (Einzelchat = Schlüssel des Gegenübers, sonst die Gruppe bzw. der Netz-Chat
     * eines Anrufs über eine Bridge); [postedAt] =
     * Zeitpunkt des Antippens (SystemClock.elapsedRealtime, läuft auch im Tiefschlaf weiter).
     */
    data class Request(val id: Long, val conversationId: String, val video: Boolean, val group: Boolean, val postedAt: Long)

    /** So lange nach dem Antippen wird noch zurückgerufen – genug zum Entsperren der App, auch mit PIN. */
    const val MAX_AGE_MS = 60_000L

    val pending = MutableStateFlow<Request?>(null)
    // Ab der Uhrzeit: Nummern eines früheren Prozesses (in einem wiederhergestellten Chat-Eintrag) kommen nicht wieder vor.
    private val ids = AtomicLong(System.currentTimeMillis())

    /** Neuer Auftrag; ein älterer, noch nicht ausgeführter verfällt. */
    fun post(conversationId: String, video: Boolean, group: Boolean, now: Long = SystemClock.elapsedRealtime()): Request =
        Request(ids.incrementAndGet(), conversationId, video, group, now).also { pending.value = it }

    /**
     * Den Auftrag [id] für den Chat [conversationId] übernehmen: danach ist er weg. Null, wenn gerade ein anderer (oder keiner)
     * ansteht – der bleibt liegen – oder wenn er älter als [MAX_AGE_MS] ist; dann verfällt er.
     */
    fun take(id: Long, conversationId: String, now: Long = SystemClock.elapsedRealtime()): Request? {
        val request = pending.value ?: return null
        if (request.id != id || request.conversationId != conversationId) return null
        if (!pending.compareAndSet(request, null)) return null
        return request.takeIf { now - it.postedAt <= MAX_AGE_MS }
    }
}

/**
 * Führt den Rückruf [callBack] (Nummer des Auftrags, 0 = keiner) aus der Benachrichtigung im Chat [conversationId] aus – auf
 * den Wegen, die die App ohnehin geht ([MissedCallActions.callBack]): ein Einzelanruf wie der Knopf in der Anrufliste (fehlen
 * Mikrofon bzw. Kamera, fragt der Anrufbildschirm wie sonst nach), in Gruppen wie im Chat – [onJoin] tritt dem laufenden
 * Anruf bei (Mikrofon vorher), [onStartGroup] öffnet „Gruppenanruf starten“. Hinweise (besetzt, blockiert, kein Mitglied,
 * Fehler) gehen an [onMessage].
 */
@Composable
internal fun MissedCallBack(
    conversationId: String,
    callBack: Long,
    onJoin: () -> Unit,
    onStartGroup: () -> Unit,
    onMessage: (String) -> Unit,
) {
    if (callBack == 0L) return
    val container = LocalContainer.current
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val join by rememberUpdatedState(onJoin)
    val startGroup by rememberUpdatedState(onStartGroup)
    val message by rememberUpdatedState(onMessage)
    LaunchedEffect(conversationId, callBack, lifecycle) {
        // Erst im Vordergrund (RESUMED): Unter der App-Sperre bleibt der Auftrag liegen, bis entsperrt ist.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            MissedCallBackRequests.pending.collect { pending ->
                if (pending == null) return@collect
                // Zu lange her (etwa die App-Sperre erst viel später gelöst): nur der Chat, kein Anruf.
                val request = MissedCallBackRequests.take(callBack, conversationId) ?: return@collect
                val calls = container.calls
                // Gelöschter Chat bzw. verlassene Gruppe: kein Absturz, nur ein Hinweis (Einzelanrufe brauchen den Chat nicht).
                val conv = if (request.group) runCatching { container.db.conversations().get(conversationId) }.getOrNull() else null
                val blocked = !request.group && runCatching { container.db.contacts().get(conversationId)?.blocked }.getOrNull() == true
                val step = MissedCallActions.callBack(
                    group = request.group,
                    video = request.video,
                    inCall = calls.state.value != null,
                    blocked = blocked,
                    groupMember = conv != null && conv.type == ConversationType.GROUP && conv.active && conv.selfKey == null,
                    ongoingGroupCall = calls.ongoingGroupCalls.value[conversationId] != null,
                )
                when (step) {
                    is MissedCallActions.CallBack.Call -> {
                        // Verpasster Anruf aus einem Netz (WhatsApp …): über die Bridge zurück, nur Sprache – geht das (nicht mehr),
                        // sagt startNetCall warum.
                        val error = if (NetIds.isExternal(conversationId)) calls.startNetCall(conversationId) else calls.startCall(conversationId, step.video)
                        if (error != null) message(error) else context.startActivity(CallActivity.intent(context, null))
                    }
                    MissedCallActions.CallBack.Join -> join()
                    MissedCallActions.CallBack.StartGroup -> startGroup()
                    MissedCallActions.CallBack.Busy -> message(Strings.get(R.string.call_error_already_in_call))
                    MissedCallActions.CallBack.Blocked -> message(Strings.get(R.string.call_back_blocked))
                    MissedCallActions.CallBack.NotInGroup ->
                        message(Strings.get(if (conv?.selfKey != null) R.string.call_error_group_pseudonym else R.string.call_error_group_not_member))
                }
            }
        }
    }
}
