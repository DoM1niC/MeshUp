package eu.threedns.meshup.devices

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Zweitgerät: Fotos und Sprachnachrichten in voller Größe von einem eigenen Gerät nachladen, das sie hat – in der Regel
 * dem Hauptgerät (Mehrgeräte Phase 5a, Teil 4). Gedacht nach einer Kopplung mit „Texte und Vorschaubildern“ oder über
 * den Mesh-Node: Nur über eine direkte Verbindung (WLAN, Bluetooth), je Runde höchstens [PairProtocol.FETCH_MAX]
 * Nachrichten, mit derselben Übertragung und Blockprüfung wie beim Koppeln (FETCH → OFFER → ACCEPT → Daten → DONE).
 * Eine abgebrochene Runde wird beim nächsten Mal neu geholt; was schon übernommen ist, bleibt.
 */
class MediaFetch(
    private val peer: String,
    private val link: PairLink,
    private val ids: List<String>,
    private val hooks: Hooks,
    timeouts: PairTimeouts = PairTimeouts(),
) : PairingSession(timeouts) {
    interface Hooks {
        /** Senke für die Datei aus [offer]. */
        fun openSink(offer: PairOffer): PairSink

        /** Empfangene Datei entschlüsseln und die Dateien übernehmen; liefert, wie viele Nachrichten sie bekamen. */
        suspend fun apply(): Int

        /** Ende der Runde (fertig oder nicht): Reste wegräumen. */
        fun discard() = Unit
        fun progress(received: Long, total: Long) = Unit
    }

    sealed interface State {
        data object Requesting : State
        data class Receiving(val received: Long, val total: Long) : State
        data object Applying : State

        /** [applied] Nachrichten haben ihr Foto bzw. ihre Sprachnachricht bekommen (0 = das Gerät hatte nichts davon). */
        data class Done(val applied: Int) : State
        data class Failed(val reason: Int, val fromPeer: Boolean) : State
    }

    private val _state = MutableStateFlow<State>(State.Requesting)
    val state: StateFlow<State> = _state.asStateFlow()

    suspend fun run(): State {
        var sink: PairSink? = null
        val result = try {
            // Fotos in voller Größe nie über den Mesh-Node (Entscheidung 8).
            if (!link.direct) throw PairFailure(PairProtocol.Reason.RELAY_ONLY)
            send(link, PairMessage(PairProtocol.Type.FETCH, ids = ids.take(PairProtocol.FETCH_MAX)))
            val answer = awaitAny(peer, setOf(PairProtocol.Type.OFFER, PairProtocol.Type.DONE), timeouts.confirm)
            if (answer.t == PairProtocol.Type.DONE) {
                State.Done(0)
            } else {
                val offer = PairOffer.of(answer) ?: throw PairFailure(PairProtocol.Reason.FAILED)
                sink = hooks.openSink(offer)
                send(link, PairMessage(PairProtocol.Type.ACCEPT, size = sink.start))
                receiveFile(peer, link, sink, offer, sink.start) { received, total ->
                    _state.value = State.Receiving(received, total)
                    hooks.progress(received, total)
                }
                sink.close()
                sink = null
                _state.value = State.Applying
                val applied = hooks.apply()
                link.send(PairMessage(PairProtocol.Type.DONE))
                State.Done(applied)
            }
        } catch (f: PairFailure) {
            if (!f.fromPeer) link.send(PairMessage.cancel(f.reason))
            State.Failed(f.reason, f.fromPeer)
        } finally {
            runCatching { sink?.close() }
            hooks.discard()
        }
        _state.value = result
        return result
    }
}

/**
 * Gegenstück zu [MediaFetch] auf dem Gerät mit den Dateien: beantwortet [request] (FETCH) eines eigenen Geräts mit einer
 * Datei der Fotos und Sprachnachrichten in voller Größe, verschlüsselt an dessen Geräteschlüssel – oder gleich mit DONE,
 * wenn nichts davon da ist. Ob das Gerät dazugehört, prüft der Aufrufer (eigene Geräteliste, direkte Verbindung).
 */
class MediaServe(
    private val peer: String,
    private val link: PairLink,
    private val request: PairMessage,
    private val hooks: Hooks,
    timeouts: PairTimeouts = PairTimeouts(),
) : PairingSession(timeouts) {
    interface Hooks {
        /** Datei mit den Fotos und Sprachnachrichten zu [ids] bauen; null = nichts davon da. */
        suspend fun prepare(ids: List<String>): PairArchive?

        fun release(archive: PairArchive) = archive.close()
    }

    sealed interface State {
        data object Preparing : State
        data class Sending(val sent: Long, val total: Long) : State
        data class Done(val size: Long) : State
        data class Failed(val reason: Int, val fromPeer: Boolean) : State
    }

    private val _state = MutableStateFlow<State>(State.Preparing)
    val state: StateFlow<State> = _state.asStateFlow()

    suspend fun run(): State {
        var archive: PairArchive? = null
        val result = try {
            if (!link.direct) throw PairFailure(PairProtocol.Reason.RELAY_ONLY)
            val ids = request.ids.orEmpty().distinct().take(PairProtocol.FETCH_MAX)
            val file = if (ids.isEmpty()) null else hooks.prepare(ids)
            if (file == null) {
                send(link, PairMessage(PairProtocol.Type.DONE))
                State.Done(0)
            } else {
                archive = file
                send(
                    link,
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
                val accept = await(peer, PairProtocol.Type.ACCEPT, timeouts.confirm)
                sendFile(link, peer, file, accept.size.coerceIn(0, file.size), directOnly = true) { sent, total, _ -> _state.value = State.Sending(sent, total) }
                await(peer, PairProtocol.Type.DONE, timeouts.stage)
                State.Done(file.size)
            }
        } catch (f: PairFailure) {
            if (!f.fromPeer) link.send(PairMessage.cancel(f.reason))
            State.Failed(f.reason, f.fromPeer)
        } finally {
            archive?.let { hooks.release(it) }
        }
        _state.value = result
        return result
    }
}
