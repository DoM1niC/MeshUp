package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** Ein Abbruch der Kopplung mit Grund ([PairProtocol.Reason]); [fromPeer] = die Gegenseite hat abgebrochen. */
class PairFailure(val reason: Int, val fromPeer: Boolean = false) : Exception("Kopplung abgebrochen: $reason")

/** Was eine Kopplung von der Verbindung braucht: Nachrichten und Datenstücke an das Gegenüber. */
interface PairLink {
    /** false = keine Verbindung (mehr). */
    fun send(message: PairMessage): Boolean
    fun sendData(offset: Long, bytes: ByteArray, length: Int): Boolean
}

/** Ereignisse aus der Verbindung, in der Reihenfolge ihres Eintreffens. */
sealed interface PairEvent {
    val peer: String

    data class Message(override val peer: String, val message: PairMessage) : PairEvent
    data class Data(override val peer: String, val offset: Long, val bytes: ByteArray) : PairEvent
    data class Down(override val peer: String) : PairEvent
}

/** Zeitlimits der Kopplung (ms) – in Tests kürzer. */
data class PairTimeouts(
    /** Antwort auf HELLO (das Gegenüber prüft und antwortet sofort). */
    val info: Long = 30_000,
    /** Der Nutzer am anderen Gerät bestätigt; die Datei wird gebaut. */
    val confirm: Long = 10 * 60_000,
    /** So lange ohne Fortschritt beim Übertragen, dann Abbruch. */
    val stall: Long = 60_000,
    /** Ohne Bestätigung so lange, dann ab der letzten bestätigten Stelle neu senden. */
    val resend: Long = 10_000,
    /** Entschlüsseln und Vorbereiten einer großen Datenbank. */
    val stage: Long = 10 * 60_000,
    val finish: Long = 60_000,
)

/** Gemeinsames beider Seiten: Ereignisse sammeln, auf eine Nachricht warten, abbrechen. */
abstract class PairingSession(protected val timeouts: PairTimeouts) {
    protected val events = Channel<PairEvent>(Channel.UNLIMITED)

    @Volatile
    private var cancelled = false

    /** Von der Verbindung (Netzwerk-Thread): blockiert nie. */
    fun deliver(event: PairEvent) {
        events.trySend(event)
    }

    /** Von der Oberfläche: Kopplung abbrechen (die Gegenseite bekommt CANCEL). */
    fun cancel() {
        cancelled = true
        events.trySend(PairEvent.Down(CANCEL_PEER))
    }

    /**
     * Nächste Nachricht vom Typ [type] von [peer] – andere Typen (etwa verspätete ACKs) werden übergangen. CANCEL der
     * Gegenseite, ein Verbindungsabbruch und das Zeitlimit enden mit [PairFailure].
     */
    protected suspend fun await(peer: String, type: Int, timeoutMs: Long): PairMessage {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) throw PairFailure(PairProtocol.Reason.TIMEOUT)
            val event = withTimeoutOrNull(left) { events.receive() } ?: throw PairFailure(PairProtocol.Reason.TIMEOUT)
            checkDown(event, peer)
            if (event !is PairEvent.Message || event.peer != peer) continue
            if (event.message.t == PairProtocol.Type.CANCEL) throw PairFailure(event.message.reason, fromPeer = true)
            if (event.message.t == type) return event.message
        }
    }

    /** Abbruch von außen oder Verbindung zu [peer] weg. */
    protected fun checkDown(event: PairEvent, peer: String) {
        if (event !is PairEvent.Down) return
        if (event.peer == CANCEL_PEER || cancelled) throw PairFailure(PairProtocol.Reason.CANCELLED)
        if (event.peer == peer) throw PairFailure(PairProtocol.Reason.DISCONNECTED)
    }

    private companion object {
        const val CANCEL_PEER = ""
    }
}

/** Kopplungsdatei zum Senden (Hauptgerät). */
interface PairArchive {
    val size: Long

    /** Liest ab [offset] in [buffer]; Anzahl der Bytes (> 0, solange [offset] < [size]). */
    fun read(offset: Long, buffer: ByteArray): Int
    fun close()
}

/**
 * Hauptgerät: koppelt das Gerät aus [code] (über [link] schon verbunden, Schlüssel im Handshake geprüft). Siehe
 * [PairProtocol] für den Ablauf.
 */
class PairingPrimary(
    private val code: PairCode,
    private val link: PairLink,
    /** Konto A (öffentlich). */
    private val account: ByteArray,
    /** Schlüssel dieses Geräts (auf dem Hauptgerät D0 = A). */
    private val primary: ByteArray,
    private val accountName: String,
    private val currentList: SignedDeviceList,
    private val hooks: Hooks,
    private val appVersion: String = "",
    timeouts: PairTimeouts = PairTimeouts(),
) : PairingSession(timeouts) {
    interface Hooks {
        /** Darf das Gerät hinein? null = ja, sonst [PairProtocol.Reason] (DeviceLists.refusal). */
        suspend fun precheck(kind: Int, proof: ByteArray): Int?

        /** „Gerät … hinzufügen?“ – mit App-Sperre erst Fingerabdruck oder PIN. */
        suspend fun confirm(name: String, kind: Int): Boolean

        /** Kopplungsdatei bauen (verschlüsselt an den Geräteschlüssel, ohne Kontoschlüssel). */
        suspend fun prepare(): PairArchive

        /** Neue Liste mit dem Gerät signieren (DeviceLists.addDevice). */
        suspend fun sign(kind: Int, proof: ByteArray): DeviceLists.Change

        fun progress(sent: Long, total: Long) = Unit
    }

    sealed interface State {
        data object Authenticating : State
        data class Confirm(val name: String, val kind: Int) : State
        data object Preparing : State
        data class WaitingAccept(val size: Long) : State
        data class Sending(val sent: Long, val total: Long) : State
        data object Finishing : State
        data class Done(val name: String, val list: VerifiedDeviceList, val confirmed: Boolean) : State
        data class Failed(val reason: Int, val fromPeer: Boolean) : State
    }

    private val _state = MutableStateFlow<State>(State.Authenticating)
    val state: StateFlow<State> = _state.asStateFlow()
    private val peer = code.deviceKey

    /** Läuft die ganze Kopplung; Ergebnis steht dann auch in [state]. */
    suspend fun run(): State {
        var archive: PairArchive? = null
        val result = try {
            val list = DeviceListCodec.decodeBody(currentList.body) ?: throw PairFailure(PairProtocol.Reason.FAILED)
            if (!list.account.contentEquals(account)) throw PairFailure(PairProtocol.Reason.FAILED)
            send(
                PairMessage(
                    PairProtocol.Type.HELLO,
                    mac = PairProtocol.mac(code.secret, account, primary, code.device),
                    name = accountName,
                    listBody = currentList.body,
                    listSig = currentList.sig,
                    app = appVersion,
                ),
            )
            val info = await(peer, PairProtocol.Type.INFO, timeouts.info)
            val proof = info.proof
            if (!DeviceListCodec.verifyProof(code.device, account, proof)) throw PairFailure(PairProtocol.Reason.BAD_PROOF)
            hooks.precheck(info.kind, proof!!)?.let { throw PairFailure(it) }
            val name = PairCode.clean(info.name.orEmpty()).ifBlank { code.name }
            _state.value = State.Confirm(name, info.kind)
            if (!hooks.confirm(name, info.kind)) throw PairFailure(PairProtocol.Reason.DECLINED)
            _state.value = State.Preparing
            val file = hooks.prepare().also { archive = it }
            send(PairMessage(PairProtocol.Type.OFFER, size = file.size))
            _state.value = State.WaitingAccept(file.size)
            await(peer, PairProtocol.Type.ACCEPT, timeouts.confirm)
            transfer(file)
            _state.value = State.Finishing
            await(peer, PairProtocol.Type.STAGED, timeouts.stage)
            val signed = when (val change = hooks.sign(info.kind, proof)) {
                is DeviceLists.Change.Done -> change.list
                is DeviceLists.Change.Refused -> throw PairFailure(change.reason)
            }
            send(PairMessage(PairProtocol.Type.LIST, listBody = signed.signed.body, listSig = signed.signed.sig))
            // Das Gerät steht jetzt in der Liste. Bleibt die Bestätigung aus, hat es sie vielleicht nicht bekommen – ein
            // neuer Versuch mit demselben Code holt sie (die Liste bleibt dann, wie sie ist).
            val confirmed = try {
                await(peer, PairProtocol.Type.DONE, timeouts.finish)
                true
            } catch (f: PairFailure) {
                false
            }
            State.Done(name, signed, confirmed)
        } catch (f: PairFailure) {
            if (!f.fromPeer) link.send(PairMessage.cancel(f.reason))
            State.Failed(f.reason, f.fromPeer)
        } finally {
            archive?.close()
        }
        _state.value = result
        return result
    }

    /** Fenster von [PairProtocol.WINDOW] Stücken; bei einer Lücke oder ohne Bestätigung ab der letzten bestätigten Stelle neu. */
    private suspend fun transfer(file: PairArchive) {
        val total = file.size
        val buffer = ByteArray(PairProtocol.DATA_CHUNK)
        var sent = 0L
        var acked = 0L
        var lastProgress = System.nanoTime()
        _state.value = State.Sending(0, total)
        while (acked < total) {
            while (sent < total && sent - acked < PairProtocol.WINDOW.toLong() * PairProtocol.DATA_CHUNK) {
                val n = file.read(sent, buffer)
                if (n <= 0) throw PairFailure(PairProtocol.Reason.FAILED)
                if (!link.sendData(sent, buffer, n)) throw PairFailure(PairProtocol.Reason.DISCONNECTED)
                sent += n
            }
            val event = withTimeoutOrNull(timeouts.resend) { events.receive() }
            if (event == null) {
                if ((System.nanoTime() - lastProgress) / 1_000_000 > timeouts.stall) throw PairFailure(PairProtocol.Reason.TIMEOUT)
                sent = acked
                continue
            }
            checkDown(event, peer)
            if (event !is PairEvent.Message || event.peer != peer) continue
            val m = event.message
            when (m.t) {
                PairProtocol.Type.CANCEL -> throw PairFailure(m.reason, fromPeer = true)
                PairProtocol.Type.ACK -> {
                    if (m.size > acked && m.size <= total) {
                        acked = m.size
                        lastProgress = System.nanoTime()
                        _state.value = State.Sending(acked, total)
                        hooks.progress(acked, total)
                    }
                    if (m.reason == PairProtocol.Reason.GAP && m.size in acked until sent) sent = m.size
                }
            }
        }
    }

    private fun send(message: PairMessage) {
        if (!link.send(message)) throw PairFailure(PairProtocol.Reason.DISCONNECTED)
    }
}

/** Empfangene Kopplungsdatei (neues Gerät). */
interface PairSink {
    fun write(bytes: ByteArray, offset: Int, length: Int)
    fun close()
}

/**
 * Neues Gerät: zeigt [code] und wartet auf das Hauptgerät. Nimmt nur ein HELLO an, das das Geheimnis beweist; ab dann
 * gilt nur noch diese Verbindung. Siehe [PairProtocol] für den Ablauf.
 */
class PairingSecondary(
    private val code: PairCode,
    /** Privater Teil des Geräteschlüssels aus [code] – für die Zustimmung (proof). */
    private val devicePrivateKey: ByteArray,
    private val linkTo: (peer: String) -> PairLink,
    private val hooks: Hooks,
    private val appVersion: String = "",
    timeouts: PairTimeouts = PairTimeouts(),
) : PairingSession(timeouts) {
    interface Hooks {
        /** „Mit Konto … verknüpfen?“ mit der Größe der Übertragung. */
        suspend fun confirm(accountName: String, account: String, size: Long): Boolean

        /** Platz für [size] Bytes? null = ja, sonst [PairProtocol.Reason]. */
        fun checkSpace(size: Long): Int? = null
        fun openSink(): PairSink

        /** Datei entschlüsseln und vorbereiten (noch nichts ersetzen). null = gut, sonst [PairProtocol.Reason]. */
        suspend fun stage(account: String): Int?

        /** Wechsel zum Zweitgerät vorbereiten (Geräteschlüssel, Liste); null = gut. Danach startet die App neu. */
        suspend fun finalize(list: VerifiedDeviceList): Int?

        /** Abgebrochen oder fehlgeschlagen: Reste wegräumen. */
        fun discard() = Unit
        fun progress(received: Long, total: Long) = Unit
    }

    sealed interface State {
        data object Waiting : State
        data class Connected(val accountName: String) : State
        data class Confirm(val accountName: String, val account: String, val size: Long) : State
        data class Receiving(val received: Long, val total: Long) : State
        data object Staging : State
        data class Done(val accountName: String) : State
        data class Failed(val reason: Int, val fromPeer: Boolean) : State
    }

    private val _state = MutableStateFlow<State>(State.Waiting)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Das Hauptgerät, das sich mit dem Geheimnis ausgewiesen hat; vorher null. */
    @Volatile
    var peer: String? = null
        private set

    suspend fun run(): State {
        var link: PairLink? = null
        var sink: PairSink? = null
        var finished = false
        val result = try {
            val (peer, account, accountName) = awaitHello()
            this.peer = peer
            val accountKey = account.hexToBytes()
            link = linkTo(peer)
            send(link, PairMessage(PairProtocol.Type.INFO, name = code.name, kind = code.kind, proof = DeviceListCodec.proof(devicePrivateKey, accountKey), app = appVersion))
            _state.value = State.Connected(accountName)
            val offer = await(peer, PairProtocol.Type.OFFER, timeouts.confirm)
            if (offer.size <= 0 || offer.size > PairProtocol.MAX_SIZE) throw PairFailure(PairProtocol.Reason.FAILED)
            hooks.checkSpace(offer.size)?.let { throw PairFailure(it) }
            _state.value = State.Confirm(accountName, account, offer.size)
            if (!hooks.confirm(accountName, account, offer.size)) throw PairFailure(PairProtocol.Reason.DECLINED)
            sink = hooks.openSink()
            send(link, PairMessage(PairProtocol.Type.ACCEPT))
            receive(peer, link, sink, offer.size)
            sink.close()
            sink = null
            _state.value = State.Staging
            hooks.stage(account)?.let { throw PairFailure(it) }
            send(link, PairMessage(PairProtocol.Type.STAGED))
            val signed = await(peer, PairProtocol.Type.LIST, timeouts.stage).list() ?: throw PairFailure(PairProtocol.Reason.BAD_LIST)
            val list = (DeviceListRules.check(account, signed) as? DeviceListRules.Check.Valid)?.list
                ?.takeIf { l -> l.devices.any { it.key == code.deviceKey && !it.primary } }
                ?: throw PairFailure(PairProtocol.Reason.BAD_LIST)
            hooks.finalize(list)?.let { throw PairFailure(it) }
            finished = true
            link.send(PairMessage(PairProtocol.Type.DONE))
            State.Done(accountName)
        } catch (f: PairFailure) {
            if (!f.fromPeer) link?.send(PairMessage.cancel(f.reason))
            State.Failed(f.reason, f.fromPeer)
        } finally {
            runCatching { sink?.close() }
            if (!finished) hooks.discard()
        }
        _state.value = result
        return result
    }

    /** Wartet auf ein gültiges HELLO: (Hauptgerät, Konto, Kontoname). Ungültige werden still übergangen. */
    private suspend fun awaitHello(): Triple<String, String, String> {
        while (true) {
            val event = events.receive()
            checkDown(event, peer = "-")
            if (event !is PairEvent.Message || event.message.t != PairProtocol.Type.HELLO) continue
            val m = event.message
            val signed = m.list() ?: continue
            val account = DeviceListCodec.decodeBody(signed.body)?.account?.takeIf { it.size == 32 } ?: continue
            val accountHex = account.toHex()
            val list = (DeviceListRules.check(accountHex, signed) as? DeviceListRules.Check.Valid)?.list ?: continue
            // Nur das Hauptgerät des Kontos koppelt, und nur wer den Code gesehen hat.
            if (list.devices.none { it.key == event.peer && it.primary }) continue
            if (!PairProtocol.verifyMac(code.secret, account, event.peer.hexToBytes(), code.device, m.mac)) continue
            return Triple(event.peer, accountHex, PairCode.clean(m.name.orEmpty()))
        }
    }

    /** Stücke der Reihe nach annehmen; bei einer Lücke einmal Bescheid geben, ab wo neu gesendet werden soll. */
    private suspend fun receive(peer: String, link: PairLink, sink: PairSink, total: Long) {
        var received = 0L
        var chunks = 0
        var gapReported = -1L
        _state.value = State.Receiving(0, total)
        while (received < total) {
            val event = withTimeoutOrNull(timeouts.stall) { events.receive() } ?: throw PairFailure(PairProtocol.Reason.TIMEOUT)
            checkDown(event, peer)
            if (event.peer != peer) continue
            when (event) {
                is PairEvent.Message -> if (event.message.t == PairProtocol.Type.CANCEL) throw PairFailure(event.message.reason, fromPeer = true)
                is PairEvent.Data -> {
                    when {
                        event.offset == received -> {
                            val n = minOf(event.bytes.size.toLong(), total - received).toInt()
                            if (n <= 0) continue
                            sink.write(event.bytes, 0, n)
                            received += n
                            chunks++
                            _state.value = State.Receiving(received, total)
                            hooks.progress(received, total)
                            if (chunks % PairProtocol.ACK_EVERY == 0 || received == total) send(link, PairMessage(PairProtocol.Type.ACK, size = received))
                        }
                        event.offset > received && gapReported != received -> {
                            gapReported = received
                            send(link, PairMessage(PairProtocol.Type.ACK, size = received, reason = PairProtocol.Reason.GAP))
                        }
                        // Schon da (nach einem Neuanfang): übergehen.
                        else -> Unit
                    }
                }
                is PairEvent.Down -> Unit
            }
        }
    }

    private fun send(link: PairLink, message: PairMessage) {
        if (!link.send(message)) throw PairFailure(PairProtocol.Reason.DISCONNECTED)
    }
}
