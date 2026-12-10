package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** Was beim Umzug mitkommt: Fotos, Sprachnachrichten und Dateien ([media]), dazu Videos ([videos], nur mit [media]). */
data class MoveOptions(val media: Boolean = true, val videos: Boolean = true) {
    val wire: Int get() = MoveProtocol.wire(media, videos)

    companion object {
        fun of(wire: Int) = MoveOptions(media = wire and MoveProtocol.MEDIA != 0, videos = wire and MoveProtocol.VIDEOS != 0)
    }
}

/** Ungefähre Größe der Umzugsdatei: alles ([full]), davon Videos ([videos]), nur Texte und Profilbilder ([bare]). */
data class MoveSizes(val full: Long, val videos: Long, val bare: Long) {
    fun of(options: MoveOptions): Long = when {
        !options.media -> bare
        options.videos -> full
        else -> full - videos
    }
}

/**
 * Altes Handy (A, Hauptgerät): zieht das Konto auf das neue Handy [device] um, über [link] schon verbunden (Schlüssel im
 * Handshake geprüft). Ein Lauf ist ein Versuch über eine Verbindung; nach einer Unterbrechung startet der Verwalter
 * (MoveManager) einen neuen mit [resume] – dann ohne neue Rückfrage, mit derselben Datei. Ablauf siehe [MoveProtocol].
 */
class MoveSender(
    private val device: ByteArray,
    /** Konto A (öffentlich) – auf dem Hauptgerät zugleich der Schlüssel dieses Geräts. */
    private val account: ByteArray,
    private val auth: Auth,
    private val link: PairLink,
    private val accountName: String,
    /** Name dieses Geräts – das neue Handy zeigt, von wem das Konto kommt. */
    private val ownName: String,
    /** Name des neuen Handys aus Code bzw. Suche, bis INFO ihn nennt. */
    private val deviceName: String,
    private val hooks: Hooks,
    private val resume: Resume? = null,
    private val appVersion: String = "",
    timeouts: PairTimeouts = PairTimeouts(),
) : PairingSession(timeouts) {
    /** Wie sich A ausweist: QR-Code ([Code]), Zahl ([Number]) oder gar nicht, weil N es schon kennt ([Known], erneut verbunden). */
    sealed interface Auth {
        class Code(val secret: ByteArray) : Auth
        data object Number : Auth
        data object Known : Auth
    }

    /** Aus einem früheren Versuch: bestätigte Auswahl und, falls schon gebaut, die Datei (A nimmt seither nichts mehr an). */
    class Resume(val options: MoveOptions, val archive: PairArchive?)

    interface Hooks {
        /** Weg per Zahl: was man vom neuen Handy abgetippt hat (Versuch [attempt], ab 1); null = abgebrochen. */
        suspend fun number(attempt: Int): String?

        suspend fun estimate(): MoveSizes

        /** „Konto auf … umziehen?“ samt Auswahl – mit Bildschirmsperre. null = abgelehnt. */
        suspend fun confirm(name: String, kind: Int, sizes: MoveSizes): MoveOptions?

        /** Ab jetzt keine Nachrichten mehr annehmen, quittieren oder senden – nur noch mit dem neuen Handy sprechen. */
        fun hold()

        /** Kontodatei bauen, verschlüsselt an das neue Handy; [progress] 0..1. */
        suspend fun prepare(options: MoveOptions, progress: (Float) -> Unit): PairArchive

        /** STAGED: Umzug festhalten – danach werden die Kontodaten hier gelöscht. false = ging nicht. */
        fun commit(): Boolean

        fun progress(sent: Long, total: Long) = Unit
    }

    sealed interface State {
        data object Authenticating : State

        /** Zahl vom neuen Handy eintippen; [wrong] = der vorige Versuch passte nicht. */
        data class Number(val attempt: Int, val wrong: Boolean) : State
        data class Confirm(val name: String, val kind: Int, val sizes: MoveSizes) : State
        data class Preparing(val fraction: Float) : State
        data class WaitingAccept(val size: Long) : State

        /** [waitingDirect] = nur noch über den Mesh-Node verbunden: Pause bis WLAN oder Bluetooth wieder da ist. */
        data class Sending(val sent: Long, val total: Long, val waitingDirect: Boolean = false) : State
        data object Finishing : State
        data class Done(val name: String) : State

        /** [unsure] = alles übertragen, aber keine Antwort mehr, ob das neue Handy es angenommen hat. */
        data class Failed(val reason: Int, val fromPeer: Boolean, val unsure: Boolean = false) : State
    }

    private val _state = MutableStateFlow<State>(State.Authenticating)
    val state: StateFlow<State> = _state.asStateFlow()
    private val peer = device.toHex()

    /** Nach dem Lauf: bestätigte Auswahl und gebaute Datei – für einen neuen Versuch (der Verwalter räumt sie weg). */
    @Volatile
    var options: MoveOptions? = resume?.options
        private set

    @Volatile
    var archive: PairArchive? = resume?.archive
        private set

    /** Name des neuen Handys, wie es sich gemeldet hat. */
    @Volatile
    var name: String = deviceName
        private set

    /** Das Ausweisen hat geklappt – ein neuer Versuch braucht weder Code noch Zahl. */
    @Volatile
    var verified: Boolean = false
        private set

    override fun expects(event: PairEvent): Boolean = event.peer == peer

    suspend fun run(): State {
        var sentAll = false
        var commitFailed = false
        val result = try {
            val accountNonce = if (auth == Auth.Number) Crypto.randomBytes(MoveProtocol.NONCE_SIZE) else null
            send(
                PairMessage(
                    MoveProtocol.Type.HELLO,
                    mac = (auth as? Auth.Code)?.let { MoveProtocol.mac(it.secret, account, device) },
                    commit = accountNonce?.let { MoveProtocol.commit(account, device, it) },
                    name = accountName,
                    extra = ownName,
                    app = appVersion,
                ),
            )
            if (accountNonce != null) verifyNumber(accountNonce)
            // Nach einer Unterbrechung kann N schon fertig vorbereitet haben – dann gleich STAGED statt INFO.
            val info = awaitAny(peer, setOf(MoveProtocol.Type.INFO, MoveProtocol.Type.STAGED), timeouts.info)
            verified = true
            if (info.t == MoveProtocol.Type.STAGED) {
                // Neuer Anlauf ohne Rückfrage in diesem Lauf (N hatte schon alles): ab jetzt nichts mehr annehmen.
                if (options == null) hooks.hold()
                finish { commitFailed = true }
            } else {
                name = PairCode.clean(info.name.orEmpty()).ifBlank { deviceName }
                val chosen = options ?: run {
                    val sizes = hooks.estimate()
                    if (isCancelled) throw PairFailure(PairProtocol.Reason.CANCELLED)
                    _state.value = State.Confirm(name, info.kind, sizes)
                    val wanted = hooks.confirm(name, info.kind, sizes) ?: throw PairFailure(PairProtocol.Reason.DECLINED)
                    if (isCancelled) throw PairFailure(PairProtocol.Reason.CANCELLED)
                    options = wanted
                    hooks.hold()
                    wanted
                }
                val file = archive ?: run {
                    _state.value = State.Preparing(0f)
                    hooks.prepare(chosen) { _state.value = State.Preparing(it.coerceIn(0f, 1f)) }.also { archive = it }
                }
                if (isCancelled) throw PairFailure(PairProtocol.Reason.CANCELLED)
                send(
                    PairMessage(
                        PairProtocol.Type.OFFER,
                        size = file.size,
                        sid = file.snapshot,
                        at = file.createdAt,
                        block = file.blocks.blockSize,
                        hashes = file.blocks.hashes,
                        media = chosen.wire,
                    ),
                )
                _state.value = State.WaitingAccept(file.size)
                val accept = await(peer, PairProtocol.Type.ACCEPT, timeouts.confirm)
                // Das ganze Konto nur über WLAN oder Bluetooth, nie durch den Mesh-Node.
                sendFile(link, peer, file, accept.size.coerceIn(0, file.size), directOnly = true) { sent, total, waiting ->
                    _state.value = State.Sending(sent, total, waiting)
                    if (!waiting) hooks.progress(sent, total)
                }
                sentAll = true
                _state.value = State.Finishing
                await(peer, MoveProtocol.Type.STAGED, timeouts.stage)
                finish { commitFailed = true }
            }
        } catch (f: PairFailure) {
            // Nur ein endgültiges Aus geht als CANCEL hinüber. Nach Zeitüberschreitung oder Verbindungsabriss folgt ein neuer
            // Anlauf – ein CANCEL dafür läse N womöglich erst nach dem Vorbereiten und verwürfe das Konto, während A auf sein
            // STAGED hin festhält.
            if (!f.fromPeer && !PairProtocol.Reason.resumable(f.reason)) link.send(PairMessage.cancel(f.reason))
            // Scheitert das Festhalten selbst, weiß N per CANCEL Bescheid – keine offene Frage.
            State.Failed(f.reason, f.fromPeer, unsure = sentAll && !commitFailed && !f.fromPeer && f.reason != PairProtocol.Reason.CANCELLED)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Datei, Speicher, Schätzung: N soll nicht ewig warten.
            link.send(PairMessage.cancel(PairProtocol.Reason.FAILED))
            State.Failed(PairProtocol.Reason.FAILED, false)
        }
        _state.value = result
        return result
    }

    /** Zufallszahl von N holen, die eigene aufdecken und die abgetippte Zahl prüfen (höchstens [MoveProtocol.NUMBER_TRIES] Mal). */
    private suspend fun verifyNumber(accountNonce: ByteArray) {
        val deviceNonce = await(peer, MoveProtocol.Type.NONCE, timeouts.info).nonce?.takeIf { it.size == MoveProtocol.NONCE_SIZE }
            ?: throw PairFailure(PairProtocol.Reason.FAILED)
        send(PairMessage(MoveProtocol.Type.REVEAL, nonce = accountNonce))
        val expected = MoveProtocol.number(account, device, accountNonce, deviceNonce)
        var attempt = 1
        while (true) {
            _state.value = State.Number(attempt, wrong = attempt > 1)
            val typed = hooks.number(attempt) ?: throw PairFailure(PairProtocol.Reason.CANCELLED)
            if (isCancelled) throw PairFailure(PairProtocol.Reason.CANCELLED)
            if (MoveProtocol.matches(typed, expected)) break
            if (attempt >= MoveProtocol.NUMBER_TRIES) throw PairFailure(MoveProtocol.WRONG_NUMBER)
            attempt++
        }
        _state.value = State.Authenticating
        send(PairMessage(MoveProtocol.Type.VERIFIED))
    }

    /** N hat alles vorbereitet: festlegen, dann DONE. */
    private fun finish(onCommitFailed: () -> Unit): State {
        if (!hooks.commit()) {
            onCommitFailed()
            throw PairFailure(PairProtocol.Reason.FAILED)
        }
        // Nach dem Festlegen gibt es kein Zurück: Kommt DONE nicht an, startet N trotzdem mit dem Konto.
        link.send(PairMessage(MoveProtocol.Type.DONE))
        return State.Done(name)
    }

    private fun send(message: PairMessage) = send(link, message)
}

/** So lange wartet N höchstens, bis die gezeigte Zahl am alten Handy abgetippt ist. */
private const val NUMBER_WAIT_MS = 3 * 60_000L

/**
 * Neues Handy (N, frisch installiert): zeigt [code] und wartet auf das alte Handy – per QR-Code oder Zahl. Nach dem
 * Ausweisen gilt nur noch dieses Gerät; reißt die Verbindung ab, wartet N weiter und setzt beim nächsten HELLO fort.
 * Ablauf und Festhalten siehe [MoveProtocol].
 */
class MoveReceiver(
    private val code: MoveCode,
    private val linkTo: (peer: String) -> PairLink,
    private val hooks: Hooks,
    private val appVersion: String = "",
    timeouts: PairTimeouts = PairTimeouts(),
) : PairingSession(timeouts) {
    interface Hooks {
        /** Teilstand eines abgebrochenen Versuchs mit Konto [account], falls vorhanden. */
        fun partial(account: String): PairPartial? = null

        /** „Konto … übernehmen?“ – von Gerät [from], mit Größe und Auswahl ([options]). */
        suspend fun confirm(accountName: String, from: String, offer: PairOffer, options: MoveOptions): Boolean

        /** Platz für [size] Byte? null = ja, sonst [PairProtocol.Reason]. */
        fun checkSpace(size: Long): Int? = null

        fun openSink(account: String, accountName: String, offer: PairOffer): PairSink

        /** Datei entschlüsseln und vorbereiten (noch nichts ersetzt); null = gut, sonst Grund. */
        suspend fun stage(account: String): Int?

        /** Vorbereitetes verwerfen – A hat nach STAGED abgebrochen oder nie bestätigt. */
        fun unstage() = Unit

        /** Abgebrochen: [keep] = Teilstand für einen neuen Anlauf behalten, sonst wegräumen. */
        fun discard(keep: Boolean) = Unit
        fun progress(received: Long, total: Long) = Unit
    }

    sealed interface State {
        data object Waiting : State

        /** Diese Zahl zeigen – man tippt sie am alten Handy [from] ein. */
        data class Number(val number: String, val from: String) : State
        data class Connected(val accountName: String, val from: String) : State
        data class Confirm(val accountName: String, val from: String, val offer: PairOffer, val options: MoveOptions) : State
        data class Receiving(val received: Long, val total: Long) : State
        data object Staging : State

        /** Vorbereitet, wartet auf die Bestätigung des alten Handys. */
        data object Finishing : State
        data class Done(val accountName: String) : State
        data class Failed(val reason: Int, val fromPeer: Boolean) : State

        /** Unterbrochen: wartet, bis das alte Handy neu verbindet ([received] von [total] da). */
        data class Interrupted(val accountName: String, val received: Long, val total: Long, val reason: Int) : State
    }

    private val _state = MutableStateFlow<State>(State.Waiting)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Das alte Handy dieses Laufs, sobald es sich gemeldet hat. */
    @Volatile
    var peer: String? = null
        private set

    /** Hat sich ausgewiesen (Code oder Zahl) – dessen HELLO braucht keinen Beweis mehr. */
    @Volatile
    private var verified: String? = null

    /** Wie sich ein HELLO ausweist. */
    private enum class Proof { CODE, NUMBER, KNOWN }

    private class Hello(val peer: String, val account: String, val accountName: String, val from: String, val proof: Proof, val commit: ByteArray?)

    private class Rehello(val hello: Hello) : Exception()

    private var accountName = ""
    private var from = ""
    private var received = 0L
    private var total = 0L

    /** In diesem Lauf bestätigter Schnappschuss – beim Fortsetzen nicht noch einmal fragen. */
    private var confirmed: ByteArray? = null

    /** Datei entschlüsselt und vorbereitet bzw. STAGED mindestens einmal hinausgegangen. */
    private var staged = false
    private var stagedSent = false

    /** Was ankommt: alles vom alten Handy dieses Laufs, dazu jedes HELLO (geprüft wird beim Lesen). */
    override fun expects(event: PairEvent): Boolean =
        event.peer == peer || event.peer == verified || (event is PairEvent.Message && event.message.t == MoveProtocol.Type.HELLO)

    /** Bis zum Ende (umgezogen, abgelehnt, abgebrochen); Unterbrechungen und fremde Versuche überbrückt es selbst. */
    suspend fun run(): State {
        var next: Hello? = null
        while (true) {
            val hello = next ?: try {
                awaitHello()
            } catch (f: PairFailure) {
                // Abbrechen gedrückt, während N wartet.
                hooks.discard(keep = false)
                return State.Failed(f.reason, false).also { _state.value = it }
            }
            next = null
            val outcome = try {
                attempt(hello)
            } catch (r: Rehello) {
                next = r.hello
                continue
            }
            _state.value = outcome
            if (outcome !is State.Interrupted && outcome !is State.Waiting) return outcome
        }
    }

    private suspend fun attempt(hello: Hello): State {
        peer = hello.peer
        accountName = hello.accountName
        from = hello.from
        val link = linkTo(hello.peer)
        var sink: PairSink? = null
        var keep = true
        var finished = false
        try {
            if (hello.proof == Proof.NUMBER) showNumber(hello, link)
            verified = hello.peer
            if (staged) {
                finished = true
                return afterStage(link)
            }
            val partial = hooks.partial(hello.account)
            send(
                link,
                PairMessage(
                    MoveProtocol.Type.INFO,
                    name = code.name,
                    kind = code.kind,
                    app = appVersion,
                    sid = partial?.snapshot,
                    size = partial?.have ?: 0,
                ),
            )
            _state.value = State.Connected(accountName, from)
            val m = await(hello.peer, PairProtocol.Type.OFFER, timeouts.confirm)
            val offer = PairOffer.of(m, MoveProtocol.MAX_SIZE) ?: throw PairFailure(PairProtocol.Reason.FAILED)
            val options = MoveOptions.of(m.media)
            hooks.checkSpace(offer.size)?.let { throw PairFailure(it) }
            sink = hooks.openSink(hello.account, accountName, offer)
            val shown = offer.copy(have = sink.start.coerceIn(0, offer.size))
            received = shown.have
            total = offer.size
            if (confirmed?.let { offer.snapshot?.contentEquals(it) } != true) {
                _state.value = State.Confirm(accountName, from, shown, options)
                if (!hooks.confirm(accountName, from, shown, options)) throw PairFailure(PairProtocol.Reason.DECLINED)
                confirmed = offer.snapshot
            }
            send(link, PairMessage(PairProtocol.Type.ACCEPT, size = shown.have))
            receiveFile(hello.peer, link, sink, offer, shown.have, ::report)
            sink.close()
            sink = null
            _state.value = State.Staging
            hooks.stage(hello.account)?.let {
                keep = false
                throw PairFailure(it)
            }
            staged = true
            finished = true
            return afterStage(link)
        } catch (f: PairFailure) {
            if (!f.fromPeer) link.send(PairMessage.cancel(f.reason))
            // Noch nicht ausgewiesen (Zahl falsch, abgebrochen, Verbindung weg): weiter auf ein altes Handy warten.
            if (verified != hello.peer && !isCancelled) {
                peer = null
                return State.Waiting
            }
            keep = keep && PairProtocol.Reason.resumable(f.reason)
            if (keep && !isCancelled) return State.Interrupted(accountName, received, total, f.reason)
            return State.Failed(f.reason, f.fromPeer)
        } finally {
            runCatching { sink?.close() }
            if (!finished) hooks.discard(keep)
        }
    }

    /** Zufallszahl schicken, die Festlegung von A prüfen und die gemeinsame Zahl zeigen, bis A sie bestätigt. */
    private suspend fun showNumber(hello: Hello, link: PairLink) {
        val nonce = Crypto.randomBytes(MoveProtocol.NONCE_SIZE)
        send(link, PairMessage(MoveProtocol.Type.NONCE, nonce = nonce))
        val reveal = await(hello.peer, MoveProtocol.Type.REVEAL, timeouts.info)
        val account = hello.account.hexToBytes()
        if (!MoveProtocol.verifyCommit(account, code.device, reveal.nonce, hello.commit)) throw PairFailure(PairProtocol.Reason.FAILED)
        _state.value = State.Number(MoveProtocol.number(account, code.device, reveal.nonce!!, nonce), hello.from)
        // Abtippen dauert Sekunden – ein Gerät, das nie bestätigt, soll N nicht lange belegen.
        await(hello.peer, MoveProtocol.Type.VERIFIED, minOf(timeouts.confirm, NUMBER_WAIT_MS))
    }

    /**
     * Vorbereitet: STAGED schicken und auf DONE warten. Hat A es bekommen können (STAGED ging hinaus), startet N danach auf
     * jeden Fall mit dem Konto – außer A bricht ausdrücklich ab. Reißt die Verbindung ab, wartet N noch bis
     * [PairTimeouts.finish] auf ein neues HELLO und schickt STAGED dann noch einmal.
     */
    private suspend fun afterStage(link: PairLink): State {
        _state.value = State.Finishing
        if (link.send(PairMessage(MoveProtocol.Type.STAGED))) stagedSent = true
        val deadline = System.nanoTime() + timeouts.finish * 1_000_000
        while (true) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) break
            val event = withTimeoutOrNull(left) { nextEvent() } ?: break
            if (event is PairEvent.Down) {
                // Abbrechen geht nur, solange A von nichts weiß.
                if (isCancelled && !stagedSent) {
                    hooks.unstage()
                    return State.Failed(PairProtocol.Reason.CANCELLED, false)
                }
                continue
            }
            if (event !is PairEvent.Message) continue
            val m = event.message
            if (m.t == MoveProtocol.Type.HELLO) {
                val again = validHello(event)
                if (again != null && again.peer == verified) {
                    peer = again.peer
                    if (linkTo(again.peer).send(PairMessage(MoveProtocol.Type.STAGED))) stagedSent = true
                }
                continue
            }
            if (event.peer != verified) continue
            when (m.t) {
                MoveProtocol.Type.DONE -> return State.Done(accountName)
                PairProtocol.Type.CANCEL -> {
                    // Zeitüberschreitung oder Abriss eines früheren Anlaufs (während hier vorbereitet wurde): A kommt wieder
                    // und hält auf STAGED hin fest – nicht verwerfen.
                    if (PairProtocol.Reason.resumable(m.reason)) continue
                    hooks.unstage()
                    return State.Failed(m.reason, fromPeer = true)
                }
            }
        }
        if (stagedSent) return State.Done(accountName)
        hooks.unstage()
        return State.Failed(PairProtocol.Reason.DISCONNECTED, false)
    }

    private suspend fun awaitHello(): Hello {
        while (true) {
            val event = nextEvent()
            checkDown(event, peer = "-")
            if (event is PairEvent.Message) validHello(event)?.let { return it }
        }
    }

    /**
     * HELLO eines alten Handys, das sich ausweist: mit dem Geheimnis aus dem Code, mit einer Festlegung für den Weg per Zahl
     * (geprüft wird dann die Zahl) oder schon ausgewiesen ([verified]). Sonst null.
     */
    private fun validHello(event: PairEvent.Message): Hello? {
        val m = event.message
        if (m.t != MoveProtocol.Type.HELLO) return null
        val account = runCatching { event.peer.hexToBytes() }.getOrNull()?.takeIf { it.size == PairCode.KEY_SIZE } ?: return null
        val proof = when {
            m.mac != null -> if (MoveProtocol.verifyMac(code.secret, account, code.device, m.mac)) Proof.CODE else return null
            m.commit != null -> if (m.commit.size == 32) Proof.NUMBER else return null
            event.peer == verified -> Proof.KNOWN
            else -> return null
        }
        return Hello(event.peer, event.peer, PairCode.clean(m.name.orEmpty()), PairCode.clean(m.extra.orEmpty()), proof, m.commit)
    }

    /**
     * Ein neues HELLO mitten in einem Versuch: vom selben alten Handy (neuer Anlauf) oder mit dem Code – dann geht es damit
     * weiter. Ein fremdes Gerät per Zahl, während schon eines dran ist, bekommt BUSY.
     */
    override fun intercept(event: PairEvent) {
        if (event !is PairEvent.Message || event.message.t != MoveProtocol.Type.HELLO) return
        val hello = validHello(event) ?: return
        val current = peer
        // Mit dem Code geht es einem Gerät vor, das noch an der Zahl hängt – aber nicht mehr, sobald eines ausgewiesen ist.
        if (current == null || hello.peer == current || hello.peer == verified || (hello.proof == Proof.CODE && verified == null)) throw Rehello(hello)
        linkTo(hello.peer).send(PairMessage.cancel(MoveProtocol.BUSY))
    }

    private fun report(at: Long, size: Long) {
        received = at
        total = size
        _state.value = State.Receiving(at, size)
        hooks.progress(at, size)
    }
}
