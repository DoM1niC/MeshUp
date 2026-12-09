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
import org.bouncycastle.crypto.digests.SHA256Digest

/** Ein Abbruch der Kopplung mit Grund ([PairProtocol.Reason]); [fromPeer] = die Gegenseite hat abgebrochen. */
class PairFailure(val reason: Int, val fromPeer: Boolean = false) : Exception("Kopplung abgebrochen: $reason")

/** Was eine Kopplung von der Verbindung braucht: Nachrichten und Datenstücke an das Gegenüber. */
interface PairLink {
    /** false = keine Verbindung (mehr). */
    fun send(message: PairMessage): Boolean
    fun sendData(offset: Long, bytes: ByteArray, length: Int): Boolean

    /** Direkt verbunden (WLAN, Bluetooth); false = nur über einen Tunnel des Mesh-Nodes. */
    val direct: Boolean get() = true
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
    /** Fotos in voller Größe, aber nur noch über den Mesh-Node verbunden: so lange auf WLAN oder Bluetooth warten. */
    val direct: Long = 45_000,
)

/** Gemeinsames beider Seiten: Ereignisse sammeln, auf eine Nachricht warten, abbrechen. */
abstract class PairingSession(protected val timeouts: PairTimeouts) {
    /** Wartende Nachrichten und Datenstücke (ohne [PairEvent.Down]) – begrenzt auf [MAX_QUEUED]. */
    private val queued = java.util.concurrent.atomic.AtomicInteger()

    // Unbegrenzt nur für [PairEvent.Down] (Abbruch geht nie verloren); alles andere begrenzt [deliver] auf [MAX_QUEUED].
    protected val events = Channel<PairEvent>(Channel.UNLIMITED, onUndeliveredElement = { if (it !is PairEvent.Down) queued.decrementAndGet() })

    @Volatile
    private var cancelled = false

    @Volatile
    private var cancelReason = PairProtocol.Reason.CANCELLED

    /** Von außen beendet ([cancel]). */
    protected val isCancelled: Boolean get() = cancelled

    /**
     * Von der Verbindung (Netzwerk-Thread): blockiert nie. Nur, was zu diesem Ablauf gehört ([expects]), und nie mehr als
     * [MAX_QUEUED] auf einmal: Solange niemand liest (Rückfrage, Datei wird gebaut), füllte sonst jedes verbundene Gerät den
     * Speicher. Was darüber hinausgeht, fällt weg – beim Übertragen fordert die Gegenseite es neu an (Lücke).
     */
    fun deliver(event: PairEvent) {
        if (event is PairEvent.Down) {
            events.trySend(event)
            return
        }
        if (!expects(event)) return
        if (queued.incrementAndGet() > MAX_QUEUED) {
            queued.decrementAndGet()
            return
        }
        events.trySend(event)
    }

    /** Gehört [event] (Nachricht oder Datenstück) zu diesem Ablauf? Sonst wird es gar nicht erst eingereiht. */
    protected open fun expects(event: PairEvent): Boolean = true

    /** Nächstes Ereignis aus der Warteschlange. */
    protected suspend fun nextEvent(): PairEvent = events.receive().also { if (it !is PairEvent.Down) queued.decrementAndGet() }

    /**
     * Von der Oberfläche: Kopplung beenden, die Gegenseite bekommt CANCEL. [keep] = nur unterbrechen
     * ([PairProtocol.Reason.PAUSED]): Beide Seiten behalten ihren Teil, ein neuer Versuch setzt fort. Sonst abbrechen
     * ([PairProtocol.Reason.CANCELLED]): Beide Seiten löschen ihn.
     */
    fun cancel(keep: Boolean = false) {
        cancelReason = if (keep) PairProtocol.Reason.PAUSED else PairProtocol.Reason.CANCELLED
        cancelled = true
        events.trySend(PairEvent.Down(CANCEL_PEER))
    }

    /** Sieht jedes Ereignis, auf das ein Schritt wartet – das neue Gerät erkennt darin einen neuen Anlauf des Hauptgeräts. */
    protected open fun intercept(event: PairEvent) = Unit

    /**
     * Nächste Nachricht vom Typ [type] von [peer] – andere Typen (etwa verspätete ACKs) werden übergangen. CANCEL der
     * Gegenseite, ein Verbindungsabbruch und das Zeitlimit enden mit [PairFailure].
     */
    protected suspend fun await(peer: String, type: Int, timeoutMs: Long): PairMessage = awaitAny(peer, setOf(type), timeoutMs)

    /** Wie [await], die erste Nachricht eines der [types]. */
    protected suspend fun awaitAny(peer: String, types: Set<Int>, timeoutMs: Long): PairMessage {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) throw PairFailure(PairProtocol.Reason.TIMEOUT)
            val event = withTimeoutOrNull(left) { nextEvent() } ?: throw PairFailure(PairProtocol.Reason.TIMEOUT)
            checkDown(event, peer)
            intercept(event)
            if (event !is PairEvent.Message || event.peer != peer) continue
            if (event.message.t == PairProtocol.Type.CANCEL) throw PairFailure(event.message.reason, fromPeer = true)
            if (event.message.t in types) return event.message
        }
    }

    /** Wie [awaitAny], aber nur Nachrichten des Versuchs [sid] (Übertragung des Hauptgeräts); andere werden übergangen. */
    protected suspend fun awaitSid(peer: String, sid: ByteArray, types: Set<Int>, timeoutMs: Long): PairMessage {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) throw PairFailure(PairProtocol.Reason.TIMEOUT)
            val m = awaitAny(peer, types, left)
            if (m.sid?.contentEquals(sid) == true) return m
        }
    }

    /** Beendet von außen oder Verbindung zu [peer] weg. */
    protected fun checkDown(event: PairEvent, peer: String) {
        if (event !is PairEvent.Down) return
        if (event.peer == CANCEL_PEER || cancelled) throw PairFailure(cancelReason)
        if (event.peer == peer) throw PairFailure(PairProtocol.Reason.DISCONNECTED)
    }

    protected fun send(link: PairLink, message: PairMessage) {
        if (!link.send(message)) throw PairFailure(PairProtocol.Reason.DISCONNECTED)
    }

    /**
     * [file] ab [start] (so viel hat die Gegenseite schon) an [peer] senden, im Fenster von [PairProtocol.WINDOW]
     * Stücken; bei einer Lücke, einem falschen Block oder ohne Bestätigung ab der letzten bestätigten Stelle neu.
     * [directOnly] = nur über WLAN oder Bluetooth: Bleibt nur der Mesh-Node, pausiert es höchstens [PairTimeouts.direct]
     * lang und endet dann mit [PairProtocol.Reason.RELAY_ONLY]. [onProgress] = bestätigt, gesamt, wartet auf WLAN/Bluetooth.
     */
    protected suspend fun sendFile(
        link: PairLink,
        peer: String,
        file: PairArchive,
        start: Long,
        directOnly: Boolean,
        onProgress: (sent: Long, total: Long, waitingDirect: Boolean) -> Unit,
    ) {
        val total = file.size
        val buffer = ByteArray(PairProtocol.DATA_CHUNK)
        var sent = start
        var acked = start
        var lastProgress = System.nanoTime()
        onProgress(acked, total, false)
        while (acked < total) {
            if (directOnly && !link.direct) {
                awaitDirect(link, peer) { onProgress(acked, total, it) }
                sent = acked
                lastProgress = System.nanoTime()
            }
            while (sent < total && sent - acked < PairProtocol.WINDOW.toLong() * PairProtocol.DATA_CHUNK) {
                val n = file.read(sent, buffer)
                if (n <= 0) throw PairFailure(PairProtocol.Reason.FAILED)
                if (!link.sendData(sent, buffer, n)) throw PairFailure(PairProtocol.Reason.DISCONNECTED)
                sent += n
            }
            val event = withTimeoutOrNull(timeouts.resend) { nextEvent() }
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
                    val moved = when {
                        // Lücke oder falscher Block: Die Gegenseite hat genau m.size Byte – ab dort neu.
                        m.reason == PairProtocol.Reason.GAP && m.size in 0..sent -> {
                            sent = m.size
                            acked = m.size
                            true
                        }
                        m.reason != PairProtocol.Reason.GAP && m.size > acked && m.size <= total -> {
                            acked = m.size
                            true
                        }
                        else -> false
                    }
                    if (moved) {
                        lastProgress = System.nanoTime()
                        onProgress(acked, total, false)
                    }
                }
            }
        }
    }

    /** Nur noch über den Mesh-Node verbunden: warten, bis WLAN oder Bluetooth wieder da ist, höchstens [PairTimeouts.direct]. */
    private suspend fun awaitDirect(link: PairLink, peer: String, waiting: (Boolean) -> Unit) {
        waiting(true)
        val deadline = System.nanoTime() + timeouts.direct * 1_000_000
        while (!link.direct) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) throw PairFailure(PairProtocol.Reason.RELAY_ONLY)
            val event = withTimeoutOrNull(minOf(left, DIRECT_POLL_MS)) { nextEvent() } ?: continue
            checkDown(event, peer)
            if (event is PairEvent.Message && event.peer == peer && event.message.t == PairProtocol.Type.CANCEL) {
                throw PairFailure(event.message.reason, fromPeer = true)
            }
        }
        waiting(false)
    }

    /**
     * Die Datei aus [offer] ab [start] von [peer] annehmen und Block für Block prüfen; bei einer Lücke einmal Bescheid
     * geben, ab wo neu gesendet werden soll, bei einem falschen Block ab dessen Anfang. [onProgress] = empfangen, gesamt.
     */
    protected suspend fun receiveFile(peer: String, link: PairLink, sink: PairSink, offer: PairOffer, start: Long, onProgress: (received: Long, total: Long) -> Unit) {
        val size = offer.size
        val blocks = offer.blocks
        val digest = SHA256Digest()
        val hash = ByteArray(PairBlocks.HASH)
        var at = start
        var chunks = 0
        var gapReported = -1L
        onProgress(at, size)
        while (at < size) {
            val event = withTimeoutOrNull(timeouts.stall) { nextEvent() } ?: throw PairFailure(PairProtocol.Reason.TIMEOUT)
            checkDown(event, peer)
            intercept(event)
            if (event.peer != peer) continue
            when (event) {
                is PairEvent.Message -> if (event.message.t == PairProtocol.Type.CANCEL) throw PairFailure(event.message.reason, fromPeer = true)
                is PairEvent.Data -> when {
                    event.offset == at -> {
                        val n = minOf(event.bytes.size.toLong(), size - at).toInt()
                        if (n <= 0) continue
                        var pos = 0
                        var bad = -1L
                        while (pos < n) {
                            val end = blocks?.end(blocks.indexOf(at)) ?: size
                            val take = minOf((n - pos).toLong(), end - at).toInt()
                            sink.write(event.bytes, pos, take)
                            digest.update(event.bytes, pos, take)
                            at += take
                            pos += take
                            if (blocks != null && at == end) {
                                digest.doFinal(hash, 0)
                                val index = blocks.indexOf(end - 1)
                                if (!blocks.matches(index, hash)) {
                                    bad = blocks.start(index)
                                    break
                                }
                                sink.commit(at)
                            }
                        }
                        if (bad >= 0) {
                            // Falscher Block: verwerfen und ab seinem Anfang neu holen.
                            sink.rewind(bad)
                            digest.reset()
                            at = bad
                            gapReported = bad
                            onProgress(at, size)
                            send(link, PairMessage(PairProtocol.Type.ACK, size = bad, reason = PairProtocol.Reason.GAP))
                            continue
                        }
                        chunks++
                        onProgress(at, size)
                        if (chunks % PairProtocol.ACK_EVERY == 0 || at == size) send(link, PairMessage(PairProtocol.Type.ACK, size = at))
                    }
                    event.offset > at && gapReported != at -> {
                        gapReported = at
                        send(link, PairMessage(PairProtocol.Type.ACK, size = at, reason = PairProtocol.Reason.GAP))
                    }
                    // Schon da (nach einem Neuanfang): übergehen.
                    else -> Unit
                }
                is PairEvent.Down -> Unit
            }
        }
    }

    private companion object {
        const val CANCEL_PEER = ""

        /** Übertragen wird im Fenster von [PairProtocol.WINDOW] Stücken – das hier ist reichlich darüber (höchstens rund 8 MB). */
        const val MAX_QUEUED = 256
        const val DIRECT_POLL_MS = 500L
    }
}

/** Kopplungsdatei zum Senden (Hauptgerät): ein Schnappschuss mit Kennung und Prüfsummen je Block. */
interface PairArchive {
    val size: Long

    /** Kennung des Schnappschusses ([PairProtocol.SNAPSHOT_SIZE] Byte) – jeder neu gebaute bekommt eine neue. */
    val snapshot: ByteArray

    /** Zeitpunkt des Schnappschusses (ms). */
    val createdAt: Long
    val content: PairContent
    val blocks: PairBlocks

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

        /** Kopplungsdatei eines abgebrochenen Versuchs mit diesem Gerät, solange sie taugt (nicht zu alt). */
        suspend fun stored(): PairArchive? = null

        /** Ungefähre Größe je Auswahl – für die Rückfrage. */
        suspend fun estimate(): PairSizes = PairSizes(0, 0)

        /**
         * „Gerät … hinzufügen?“ samt Auswahl, was mitkommt – mit App-Sperre erst Fingerabdruck oder PIN.
         * null = abgelehnt.
         */
        suspend fun confirm(name: String, kind: Int, request: PairRequest): PairContent?

        /** Neue Kopplungsdatei mit [content] bauen (verschlüsselt an den Geräteschlüssel, ohne Kontoschlüssel). */
        suspend fun prepare(content: PairContent): PairArchive

        /** Neue Liste mit dem Gerät signieren (DeviceLists.addDevice). */
        suspend fun sign(kind: Int, proof: ByteArray): DeviceLists.Change

        /** Fertig mit [archive]: [keep] = für einen neuen Versuch aufheben (Abbruch ohne Absicht), sonst löschen. */
        fun release(archive: PairArchive, keep: Boolean) = archive.close()

        fun progress(sent: Long, total: Long) = Unit
    }

    sealed interface State {
        data object Authenticating : State
        data class Confirm(val name: String, val kind: Int, val request: PairRequest) : State
        data object Preparing : State
        data class WaitingAccept(val size: Long, val content: PairContent) : State

        /** [waitingDirect] = Fotos in voller Größe, aber nur noch über den Mesh-Node verbunden: Pause bis WLAN/Bluetooth. */
        data class Sending(val sent: Long, val total: Long, val waitingDirect: Boolean = false) : State
        data object Finishing : State

        /** [snapshotAt] = Zeitpunkt des Schnappschusses (OFFER.at): Was danach am Hauptgerät geschah, kommt nach (Phase 5b). */
        data class Done(val name: String, val list: VerifiedDeviceList, val confirmed: Boolean, val snapshotAt: Long = 0) : State
        data class Failed(val reason: Int, val fromPeer: Boolean) : State
    }

    private val _state = MutableStateFlow<State>(State.Authenticating)
    val state: StateFlow<State> = _state.asStateFlow()
    private val peer = code.deviceKey

    /** Nur vom neuen Gerät aus dem Code – andere Verbundene haben mit dieser Kopplung nichts zu tun. */
    override fun expects(event: PairEvent): Boolean = event.peer == peer

    /** Läuft die ganze Kopplung; Ergebnis steht dann auch in [state]. */
    suspend fun run(): State {
        var archive: PairArchive? = null
        // Endet der Ablauf unerwartet (Fehler, Prozess beendet), bleibt die Datei – die Prüfsummen zeigen, was taugt.
        var keep = true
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
            // Abgebrochener Versuch: fortsetzbar, wenn das neue Gerät einen Teil genau dieses Schnappschusses hat – sonst
            // taugt die alte Datei nicht mehr (neu mit frischem Schnappschuss).
            val stored = hooks.stored()
            val resumable = stored?.takeIf { s -> info.sid?.contentEquals(s.snapshot) == true }
            if (stored != null && resumable == null) hooks.release(stored, keep = false)
            archive = resumable
            val request = PairRequest(
                sizes = hooks.estimate(),
                relay = !link.direct,
                resume = resumable?.let { PairResume(it.content, info.size.coerceIn(0, it.size), it.size) },
            )
            _state.value = State.Confirm(name, info.kind, request)
            val wanted = hooks.confirm(name, info.kind, request) ?: throw PairFailure(PairProtocol.Reason.DECLINED)
            // Über den Mesh-Node nur Texte und Vorschaubilder (Entscheidung 8): Eine neue Datei mit Fotos in voller Größe gibt
            // es dort nicht. Eine schon begonnene (neu verbunden, nur über den Mesh-Node) wird nicht still zu Vorschauen –
            // sie wartet beim Senden auf WLAN oder Bluetooth und endet sonst mit RELAY_ONLY, fortsetzbar.
            val content = if (link.direct || resumable?.content == wanted) wanted else PairContent.PREVIEWS
            val file = resumable?.takeIf { it.content == content } ?: run {
                resumable?.let { hooks.release(it, keep = false) }
                archive = null
                _state.value = State.Preparing
                hooks.prepare(content).also { archive = it }
            }
            send(
                PairMessage(
                    PairProtocol.Type.OFFER,
                    size = file.size,
                    sid = file.snapshot,
                    at = file.createdAt,
                    block = file.blocks.blockSize,
                    hashes = file.blocks.hashes,
                    media = file.content.wire,
                ),
            )
            _state.value = State.WaitingAccept(file.size, file.content)
            val accept = await(peer, PairProtocol.Type.ACCEPT, timeouts.confirm)
            // Fotos in voller Größe nur über WLAN oder Bluetooth, nie über den Mesh-Node.
            sendFile(link, peer, file, accept.size.coerceIn(0, file.size), directOnly = file.content == PairContent.FULL) { sent, total, waiting ->
                _state.value = State.Sending(sent, total, waiting)
                if (!waiting) hooks.progress(sent, total)
            }
            _state.value = State.Finishing
            await(peer, PairProtocol.Type.STAGED, timeouts.stage)
            val signed = when (val change = hooks.sign(info.kind, proof)) {
                is DeviceLists.Change.Done -> change.list
                is DeviceLists.Change.Refused -> throw PairFailure(change.reason)
            }
            send(PairMessage(PairProtocol.Type.LIST, listBody = signed.signed.body, listSig = signed.signed.sig))
            // Das Gerät steht jetzt in der Liste. Bleibt die Bestätigung aus, hat es sie vielleicht nicht bekommen – ein
            // neuer Versuch mit demselben Code holt sie (die Liste bleibt dann, wie sie ist), ohne die Datei noch einmal zu
            // schicken: Sie bleibt dafür liegen.
            val confirmed = try {
                await(peer, PairProtocol.Type.DONE, timeouts.finish)
                true
            } catch (f: PairFailure) {
                false
            }
            keep = !confirmed
            State.Done(name, signed, confirmed, file.createdAt)
        } catch (f: PairFailure) {
            keep = PairProtocol.Reason.resumable(f.reason)
            if (!f.fromPeer) link.send(PairMessage.cancel(f.reason))
            State.Failed(f.reason, f.fromPeer)
        } finally {
            archive?.let { hooks.release(it, keep) }
        }
        _state.value = result
        return result
    }

    private fun send(message: PairMessage) = send(link, message)
}

/** Empfangene Kopplungsdatei (neues Gerät). */
interface PairSink {
    /** Hier geht es weiter: Ende der geprüften Blöcke eines Teilstands desselben Schnappschusses, sonst 0. */
    val start: Long get() = 0

    fun write(bytes: ByteArray, offset: Int, length: Int)

    /** Bis [offset] geprüft: Gepuffertes ans System, damit es ein Beenden der App übersteht. */
    fun commit(offset: Long) = Unit

    /** Ab [offset] verwerfen (der Block dort passte nicht zu seiner Prüfsumme). */
    fun rewind(offset: Long)
    fun close()
}

/**
 * Neues Gerät: zeigt [code] und wartet auf das Hauptgerät. Nimmt nur ein HELLO an, das das Geheimnis beweist; ab dann
 * gilt nur noch diese Verbindung. Reißt sie ab ([PairProtocol.Reason.resumable]), wartet es mit demselben Code weiter
 * ([State.Interrupted]) und setzt beim nächsten HELLO an der letzten geprüften Stelle fort – ohne erneute Rückfrage,
 * wenn es derselbe, schon bestätigte Schnappschuss ist. Siehe [PairProtocol] für den Ablauf.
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
        /** Teilstand eines abgebrochenen Versuchs mit Konto [account] über Hauptgerät [primary], falls vorhanden. */
        fun partial(account: String, primary: String): PairPartial? = null

        /** „Mit Konto … verknüpfen?“ mit Größe und Inhalt der Übertragung ([PairOffer.have] = schon da). */
        suspend fun confirm(accountName: String, account: String, offer: PairOffer): Boolean

        /** Platz für [size] Bytes? null = ja, sonst [PairProtocol.Reason]. */
        fun checkSpace(size: Long): Int? = null

        /** Senke für [offer]: setzt einen Teilstand desselben Schnappschusses fort ([PairSink.start]) oder beginnt neu. */
        fun openSink(account: String, primary: String, accountName: String, offer: PairOffer): PairSink

        /** Datei entschlüsseln und vorbereiten (noch nichts ersetzen). null = gut, sonst [PairProtocol.Reason]. */
        suspend fun stage(account: String): Int?

        /** Wechsel zum Zweitgerät vorbereiten (Geräteschlüssel, Liste); null = gut. Danach startet die App neu. */
        suspend fun finalize(list: VerifiedDeviceList): Int?

        /** Abgebrochen oder fehlgeschlagen: [keep] = Teilstand für einen neuen Versuch behalten, sonst alles wegräumen. */
        fun discard(keep: Boolean) = Unit
        fun progress(received: Long, total: Long) = Unit
    }

    sealed interface State {
        data object Waiting : State
        data class Connected(val accountName: String) : State
        data class Confirm(val accountName: String, val account: String, val offer: PairOffer) : State
        data class Receiving(val received: Long, val total: Long) : State
        data object Staging : State
        data class Done(val accountName: String) : State
        data class Failed(val reason: Int, val fromPeer: Boolean) : State

        /** Unterbrochen: wartet mit demselben Code auf das Hauptgerät und setzt dann fort ([received] von [total] da). */
        data class Interrupted(val accountName: String, val received: Long, val total: Long, val reason: Int) : State
    }

    private val _state = MutableStateFlow<State>(State.Waiting)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Das Hauptgerät, das sich mit dem Geheimnis ausgewiesen hat; vorher null. */
    @Volatile
    var peer: String? = null
        private set

    /**
     * Vor dem HELLO kennt das neue Gerät sein Gegenüber noch nicht: bis dahin nur HELLO (von jedem – geprüft wird es mit dem
     * Geheimnis), danach alles vom Hauptgerät; ein HELLO zählt weiter (neuer Anlauf, [intercept]).
     */
    override fun expects(event: PairEvent): Boolean =
        event.peer == peer || (event is PairEvent.Message && event.message.t == PairProtocol.Type.HELLO)

    private data class Hello(val peer: String, val account: String, val accountName: String)

    /** Ein neues gültiges HELLO mitten in einem Versuch: Das Hauptgerät hat neu angesetzt. */
    private class Rehello(val hello: Hello) : Exception()

    private sealed interface Outcome {
        data class Finished(val state: State) : Outcome
        data class Interrupted(val state: State.Interrupted) : Outcome
        data class Again(val hello: Hello) : Outcome
    }

    /** In diesem Lauf bestätigt: Schnappschuss von Hauptgerät – beim Fortsetzen nicht noch einmal fragen. */
    private var confirmed: Pair<String, ByteArray>? = null
    private var received = 0L
    private var total = 0L

    /** Bis zum Ende (fertig gekoppelt, abgelehnt, abgebrochen); Unterbrechungen überbrückt es selbst. */
    suspend fun run(): State {
        var hello: Hello? = null
        while (true) {
            when (val outcome = attempt(hello)) {
                is Outcome.Finished -> {
                    _state.value = outcome.state
                    return outcome.state
                }
                is Outcome.Interrupted -> {
                    _state.value = outcome.state
                    hello = null
                }
                is Outcome.Again -> hello = outcome.hello
            }
        }
    }

    private suspend fun attempt(first: Hello?): Outcome {
        var link: PairLink? = null
        var sink: PairSink? = null
        var finished = false
        // Endet der Versuch unerwartet (Fehler, Prozess beendet), bleibt der Teilstand – die Prüfsummen zeigen, was taugt.
        var keep = true
        var accountName = ""
        try {
            val (peer, account, name) = first ?: awaitHello()
            accountName = name
            this.peer = peer
            val accountKey = account.hexToBytes()
            link = linkTo(peer)
            val partial = hooks.partial(account, peer)
            send(
                link,
                PairMessage(
                    PairProtocol.Type.INFO,
                    name = code.name,
                    kind = code.kind,
                    proof = DeviceListCodec.proof(devicePrivateKey, accountKey),
                    app = appVersion,
                    sid = partial?.snapshot,
                    size = partial?.have ?: 0,
                ),
            )
            _state.value = State.Connected(name)
            val offer = PairOffer.of(await(peer, PairProtocol.Type.OFFER, timeouts.confirm)) ?: throw PairFailure(PairProtocol.Reason.FAILED)
            hooks.checkSpace(offer.size)?.let { throw PairFailure(it) }
            sink = hooks.openSink(account, peer, name, offer)
            val shown = offer.copy(have = sink.start.coerceIn(0, offer.size))
            received = shown.have
            total = offer.size
            val known = confirmed?.let { (who, snapshot) -> who == peer && offer.snapshot?.contentEquals(snapshot) == true } == true
            if (!known) {
                _state.value = State.Confirm(name, account, shown)
                if (!hooks.confirm(name, account, shown)) throw PairFailure(PairProtocol.Reason.DECLINED)
                offer.snapshot?.let { confirmed = peer to it }
            }
            send(link, PairMessage(PairProtocol.Type.ACCEPT, size = shown.have))
            receiveFile(peer, link, sink, offer, shown.have, ::report)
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
            return Outcome.Finished(State.Done(name))
        } catch (r: Rehello) {
            keep = true
            return Outcome.Again(r.hello)
        } catch (f: PairFailure) {
            keep = PairProtocol.Reason.resumable(f.reason)
            if (!f.fromPeer) link?.send(PairMessage.cancel(f.reason))
            if (keep && !isCancelled) return Outcome.Interrupted(State.Interrupted(accountName, received, total, f.reason))
            return Outcome.Finished(State.Failed(f.reason, f.fromPeer))
        } finally {
            runCatching { sink?.close() }
            if (!finished) hooks.discard(keep)
        }
    }

    /** Wartet auf ein gültiges HELLO; ungültige werden still übergangen. */
    private suspend fun awaitHello(): Hello {
        while (true) {
            val event = nextEvent()
            checkDown(event, peer = "-")
            if (event is PairEvent.Message) validHello(event)?.let { return it }
        }
    }

    /** HELLO vom Hauptgerät des Kontos, das das Geheimnis beweist (nur wer den Code gesehen hat) – sonst null. */
    private fun validHello(event: PairEvent.Message): Hello? {
        val m = event.message
        if (m.t != PairProtocol.Type.HELLO) return null
        val signed = m.list() ?: return null
        val account = DeviceListCodec.decodeBody(signed.body)?.account?.takeIf { it.size == 32 } ?: return null
        val accountHex = account.toHex()
        val list = (DeviceListRules.check(accountHex, signed) as? DeviceListRules.Check.Valid)?.list ?: return null
        if (list.devices.none { it.key == event.peer && it.primary }) return null
        if (!PairProtocol.verifyMac(code.secret, account, event.peer.hexToBytes(), code.device, m.mac)) return null
        return Hello(event.peer, accountHex, PairCode.clean(m.name.orEmpty()))
    }

    override fun intercept(event: PairEvent) {
        if (event is PairEvent.Message && event.message.t == PairProtocol.Type.HELLO) validHello(event)?.let { throw Rehello(it) }
    }

    private fun report(at: Long, size: Long) {
        received = at
        total = size
        _state.value = State.Receiving(at, size)
        hooks.progress(at, size)
    }

}
