package eu.threedns.meshup.call

import android.content.Context
import android.net.Uri
import android.telecom.DisconnectCause
import android.util.Log
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlResult
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallEndpointCompat
import androidx.core.telecom.CallsManager
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioRoute
import eu.threedns.meshup.audio.RouteOption
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Anrufe bei Android anmelden (Jetpack Core-Telecom, ohne Google-Dienste): Dann weiß das System, dass in MeshUp telefoniert
 * wird. Ein Anruf über das Telefon oder eine andere angemeldete App (WhatsApp, Signal …) klingelt nicht mehr laut dazwischen,
 * sondern klopft an; Android bietet „halten und annehmen“ an und hält dann diesen Anruf ([SystemCallEvents.onSystemHold]).
 * Annehmen, Auflegen und Stummschalten gehen auch über Headset, Auto und Uhr. Den Tonweg führt Android, solange der Anruf
 * angemeldet ist ([ready]) – sonst wie bisher der AudioRouter; während die Anmeldung läuft ([pending]), keiner von beiden.
 *
 * Alles hier ist eine Zugabe: Gibt es Telecom nicht (Gerät ohne, Test-Instanzen), scheitert die Anmeldung oder lässt sich ein
 * Anruf nicht aktiv setzen, läuft er unangemeldet weiter wie bisher. Nur im Hauptthread.
 */
class SystemCalls(private val context: Context, private val enabled: Boolean) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val manager: CallsManager? by lazy { if (enabled) create() else null }

    private var session: Session? = null

    /** Anrufe lassen sich hier bei Android anmelden (Telecom vorhanden, App dort bekannt). */
    val available: Boolean get() = manager != null

    private val _ready = MutableStateFlow<Session?>(null)

    /** Angemeldeter Anruf, dessen Tonweg Android führt; null = keiner (dann der AudioRouter). */
    val ready: StateFlow<Session?> = _ready.asStateFlow()

    /** Anruf, dessen Anmeldung noch läuft. */
    private var registering: Session? = null

    private val _pending = MutableStateFlow(false)

    /**
     * Eine Anmeldung läuft: Gleich führt Android den Tonweg ([ready]) – oder sie scheitert. Bis dahin fasst die App den
     * Tonweg nicht selbst an: Android übernimmt Modus und Gerät schon mit der Anmeldung und wertet jeden Eingriff einer
     * App in dieser Zeit als Störung seines Tonwegs.
     */
    val pending: StateFlow<Boolean> = _pending.asStateFlow()

    /** Ein angemeldeter Anruf. */
    inner class Session(val call: SystemCall, val events: SystemCallEvents) {
        internal var control: CallControlScope? = null
        internal var job: Job? = null

        /** Android führt ihn als laufend (angenommen, verbunden, fortgesetzt) – nicht gehalten. */
        internal var active = false

        /** Der CallManager meldet ihn verbunden – gilt, sobald Android ihn angelegt hat. */
        internal var wantActive = false

        /** Beendet (von hier oder von Android); kommt die Anmeldung erst danach durch, wird er gleich wieder abgemeldet. */
        internal var ended = false
        internal var missed = false

        private val _endpoint = MutableStateFlow<CallEndpointCompat?>(null)
        private val _endpoints = MutableStateFlow<List<CallEndpointCompat>>(emptyList())

        /** Tonweg, den Android gerade nutzt. */
        val endpoint: StateFlow<CallEndpointCompat?> = _endpoint.asStateFlow()

        /** Mögliche Tonwege. */
        val endpoints: StateFlow<List<CallEndpointCompat>> = _endpoints.asStateFlow()

        /** Gewünschter Tonweg, der (noch) nicht verfügbar war – etwa ein Headset, das sich gerade erst meldet. */
        private var wanted: AudioRoute? = null

        /** Tonweg wählen; ist er noch nicht da, sobald er auftaucht. */
        fun select(route: AudioRoute) {
            wanted = route
            applyWanted()
        }

        internal fun onEndpoint(endpoint: CallEndpointCompat) {
            _endpoint.value = endpoint
        }

        internal fun onEndpoints(list: List<CallEndpointCompat>) {
            _endpoints.value = list
            applyWanted()
        }

        private fun applyWanted() {
            val route = wanted ?: return
            val control = control ?: return
            val target = _endpoints.value.firstOrNull { routeOf(it) == route } ?: return
            wanted = null
            if (_endpoint.value?.identifier == target.identifier) return
            scope.launch {
                val result = runCatching { control.requestEndpointChange(target) }.getOrNull()
                if (result !is CallControlResult.Success) Log.w(TAG, "Tonweg $route nicht setzbar: $result")
            }
        }
    }

    /** Anruf anmelden. Antworten von Android kommen an [events]. */
    fun start(call: SystemCall, events: SystemCallEvents) {
        val m = manager ?: return
        session?.let {
            if (it.call.callId == call.callId) return
            end(it.call.callId, missed = false)
        }
        val s = Session(call, events)
        session = s
        registering = s
        _pending.value = true
        val attributes = CallAttributesCompat(
            displayName = call.name,
            address = Uri.fromParts(SCHEME, call.peerKey.take(ADDRESS_CHARS), null),
            direction = if (call.incoming) CallAttributesCompat.DIRECTION_INCOMING else CallAttributesCompat.DIRECTION_OUTGOING,
            callType = callType(call),
            callCapabilities = CallAttributesCompat.SUPPORTS_SET_INACTIVE,
        )
        s.job = scope.launch {
            try {
                m.addCall(
                    attributes,
                    onAnswer = {
                        s.active = true
                        events.onSystemAnswer(call.callId)
                    },
                    onDisconnect = {
                        s.ended = true
                        events.onSystemDisconnect(call.callId)
                    },
                    onSetActive = {
                        s.active = true
                        events.onSystemHold(call.callId, false)
                    },
                    onSetInactive = {
                        s.active = false
                        events.onSystemHold(call.callId, true)
                    },
                ) {
                    s.control = this
                    // Die Flüsse von Core-Telecom vertragen nur einen Sammler – hier einmal, dann als StateFlow weiter.
                    launch { currentCallEndpoint.collect { s.onEndpoint(it) } }
                    launch { availableEndpoints.collect { s.onEndpoints(it) } }
                    // Stummschalten im Auto, an der Uhr oder am Headset gilt auch in MeshUp. Nur Wechsel: Android beginnt jeden
                    // Anruf mit „an“ – meldet es das, bliebe ein schon in MeshUp stummgeschalteter Anruf sonst nicht stumm.
                    launch {
                        var last = false
                        isMuted.collect { muted ->
                            if (muted == last) return@collect
                            last = muted
                            events.onSystemMute(call.callId, muted)
                        }
                    }
                    launch { onRegistered(s) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Anruf ${call.callId.take(8)} nicht bei Android angemeldet: $e")
            } finally {
                s.control = null
                s.ended = true
                if (session === s) session = null
                if (_ready.value === s) _ready.value = null
                settled(s)
            }
        }
    }

    /** Das Gespräch läuft: bei Android aktiv setzen (eingehend: angenommen). */
    fun activate(callId: String) {
        val s = session?.takeIf { it.call.callId == callId } ?: return
        s.wantActive = true
        val control = s.control ?: return
        if (!s.active) scope.launch { setActive(s, control) }
    }

    /** Gehaltenen Anruf fortsetzen – Android hält dafür das andere Gespräch an. Ohne Anmeldung steht nichts im Weg. */
    fun resume(callId: String, done: (Boolean) -> Unit) {
        val s = session?.takeIf { it.call.callId == callId }
        val control = s?.control
        if (s == null || control == null) return done(true)
        scope.launch {
            val result = runCatching { control.setActive() }.getOrNull()
            if (result is CallControlResult.Success) {
                s.active = true
                done(true)
            } else {
                Log.w(TAG, "Fortsetzen abgelehnt: $result")
                done(false)
            }
        }
    }

    /** Anruf zu Ende: abmelden. */
    fun end(callId: String, missed: Boolean) {
        val s = session?.takeIf { it.call.callId == callId } ?: return
        session = null
        if (_ready.value === s) _ready.value = null
        settled(s)
        val wasEnded = s.ended
        s.ended = true
        s.missed = missed
        val control = s.control ?: return
        if (wasEnded) {
            s.job?.cancel()
            return
        }
        scope.launch { disconnect(s, control) }
    }

    /** Android hat den Anruf angelegt: Was inzwischen geschah, nachholen. */
    private suspend fun onRegistered(s: Session) {
        val control = s.control ?: return
        if (s.ended || session !== s) {
            settled(s)
            disconnect(s, control)
            return
        }
        Log.i(TAG, "Anruf ${s.call.callId.take(8)} bei Android angemeldet (" + (if (s.call.incoming) "eingehend" else "ausgehend") + ")")
        // Erst [ready], dann [pending]: Wer beide beobachtet, sieht nie „weder angemeldet noch unterwegs“.
        _ready.value = s
        settled(s)
        if (s.wantActive && !s.active) setActive(s, control)
    }

    /** Die Anmeldung von [s] ist entschieden (angemeldet, gescheitert oder der Anruf schon vorbei). */
    private fun settled(s: Session) {
        if (registering !== s) return
        registering = null
        _pending.value = false
    }

    private suspend fun setActive(s: Session, control: CallControlScope) {
        val result = runCatching { if (s.call.incoming) control.answer(callType(s.call)) else control.setActive() }.getOrNull()
        if (result is CallControlResult.Success) {
            s.active = true
            return
        }
        // Etwa ein Telefonat, das sich nicht halten lässt: Der Anruf läuft unangemeldet weiter (Tonweg wieder selbst).
        Log.w(TAG, "Anruf ${s.call.callId.take(8)} nicht aktiv setzbar ($result) – weiter ohne Android")
        if (session === s) session = null
        if (_ready.value === s) _ready.value = null
        s.ended = true
        disconnect(s, control)
    }

    private suspend fun disconnect(s: Session, control: CallControlScope) {
        val cause = DisconnectCause(if (s.missed) DisconnectCause.MISSED else DisconnectCause.LOCAL)
        runCatching { control.disconnect(cause) }.onFailure { Log.w(TAG, "Abmelden: $it") }
        s.job?.cancel()
    }

    private fun create(): CallsManager? {
        val pm = context.packageManager
        // Telecom gibt es auf Handys immer; auf manchen Tablets, Uhren und Fernsehern nicht.
        if (!pm.hasSystemFeature(FEATURE_TELECOM) && !pm.hasSystemFeature(FEATURE_CONNECTION_SERVICE)) {
            Log.i(TAG, "Kein Telecom auf diesem Gerät – Anrufe ohne Anmeldung bei Android")
            return null
        }
        return runCatching {
            CallsManager(context).apply {
                registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE or CallsManager.CAPABILITY_SUPPORTS_VIDEO_CALLING)
            }
        }.onFailure { Log.w(TAG, "Anmeldung bei Telecom nicht möglich: $it") }.getOrNull()
    }

    companion object {
        private const val TAG = "SystemCalls"
        private const val SCHEME = "meshup"

        /** Adresse für Android: Anfang des Schlüssels genügt (taucht höchstens in Protokollen des Systems auf). */
        private const val ADDRESS_CHARS = 16
        private const val FEATURE_TELECOM = "android.software.telecom"
        private const val FEATURE_CONNECTION_SERVICE = "android.software.connectionservice"

        private fun callType(call: SystemCall) =
            if (call.video) CallAttributesCompat.CALL_TYPE_VIDEO_CALL else CallAttributesCompat.CALL_TYPE_AUDIO_CALL

        /** Tonweg von Android als [AudioRoute]; null = keiner, den die Anrufansicht kennt (Streaming). */
        fun routeOf(endpoint: CallEndpointCompat?): AudioRoute? = when (endpoint?.type) {
            CallEndpointCompat.TYPE_EARPIECE -> AudioRoute.EARPIECE
            CallEndpointCompat.TYPE_SPEAKER -> AudioRoute.SPEAKER
            CallEndpointCompat.TYPE_BLUETOOTH -> AudioRoute.BLUETOOTH
            CallEndpointCompat.TYPE_WIRED_HEADSET -> AudioRoute.WIRED
            else -> null
        }

        /** Auswahl für die Anrufansicht in derselben Reihenfolge wie beim AudioRouter: Telefon, Lautsprecher, Kabel, Bluetooth. */
        fun options(endpoints: List<CallEndpointCompat>): List<RouteOption> {
            val order = listOf(AudioRoute.EARPIECE, AudioRoute.SPEAKER, AudioRoute.WIRED, AudioRoute.BLUETOOTH)
            return order.mapNotNull { route ->
                val endpoint = endpoints.firstOrNull { routeOf(it) == route } ?: return@mapNotNull null
                val name = endpoint.name.toString().takeIf { it.isNotBlank() }
                val label = when (route) {
                    AudioRoute.EARPIECE -> Strings.get(R.string.audio_phone)
                    AudioRoute.SPEAKER -> Strings.get(R.string.audio_speaker)
                    AudioRoute.WIRED -> name ?: Strings.get(R.string.audio_headphones)
                    AudioRoute.BLUETOOTH -> name ?: "Bluetooth"
                }
                RouteOption(route, label)
            }
        }
    }
}
