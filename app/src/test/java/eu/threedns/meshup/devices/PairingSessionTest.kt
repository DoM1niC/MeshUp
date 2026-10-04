package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.LocalIdentity
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections

/**
 * Kopplungsprotokoll: Hauptgerät und neues Gerät über eine Verbindung im Speicher, mit echter Ablage des Teilstands
 * ([PairingStore]) – Erfolg, Rückfragen, Obergrenze, Widerruf, falsches Geheimnis, Lücken im Datenstrom, falsche Blöcke,
 * Auswahl, nur über den Mesh-Node, Abbruch und Fortsetzen (auch nach einem Neustart beider Seiten, mit veraltetem
 * Schnappschuss), Abbrechen und Unterbrechen.
 */
class PairingSessionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val account = KeyPair.generate()
    private val accountId = account.publicKey.toHex()
    private val store = MemoryDeviceListStore()
    private val lists = DeviceLists(store, LocalIdentity.primary(account), DeviceKind.PHONE, CoroutineScope(Dispatchers.Unconfined), send = { _, _, _ -> true })
    private val device = KeyPair.generate()
    private val deviceId = device.publicKey.toHex()
    private val secret = Crypto.randomBytes(16)
    private val code = PairCode(device.publicKey, secret, emptyList(), "Handy B")
    private val fast = PairTimeouts(info = 1_000, confirm = 2_000, stall = 3_000, resend = 1_000, stage = 2_000, finish = 1_000, direct = 600)
    private val block = PairProtocol.MIN_BLOCK.toLong()

    /** Größe der Kopplungsdatei im Test: drei Blöcke (1 MiB, 1 MiB, Rest). */
    private val size = 2 * PairProtocol.MIN_BLOCK + 300_000

    /** Hauptgerät: Auswahl, gebaute und aufgehobene Dateien – die Ablage übersteht einen „Neustart“. */
    private inner class PrimarySide {
        var now = System.currentTimeMillis()
        val dir: File = tmp.newFolder()
        val pairingStore = PairingStore(dir, { it }, { it }, clock = { now })
        var answer: PairContent? = PairContent.PREVIEWS
        var confirmPrimary = true
        val requests: MutableList<PairRequest> = Collections.synchronizedList(ArrayList())
        val prepared: MutableList<PairContent> = Collections.synchronizedList(ArrayList())
        val releases: MutableList<Boolean> = Collections.synchronizedList(ArrayList())
        var data = ByteArray(0)

        fun hooks() = object : PairingPrimary.Hooks {
            override suspend fun precheck(kind: Int, proof: ByteArray) = lists.refusal(deviceId, kind, proof)

            override suspend fun stored(): PairArchive? = pairingStore.outgoing()?.takeIf { it.device == deviceId }?.let { pairingStore.archive(it) }

            override suspend fun estimate() = PairSizes(previews = 300_000, full = size.toLong())

            override suspend fun confirm(name: String, kind: Int, request: PairRequest): PairContent? {
                requests += request
                return if (confirmPrimary) answer else null
            }

            override suspend fun prepare(content: PairContent): PairArchive {
                prepared += content
                pairingStore.dropOutgoing()
                data = Crypto.randomBytes(size)
                dir.mkdirs()
                pairingStore.outFile.writeBytes(data)
                val meta = pairingStore.describeOutgoing(code, accountId, now, content, Crypto.randomBytes(PairProtocol.SNAPSHOT_SIZE))
                pairingStore.saveOutgoing(meta)
                return pairingStore.archive(meta)
            }

            override suspend fun sign(kind: Int, proof: ByteArray) = lists.addDevice(deviceId, kind, proof)

            override fun release(archive: PairArchive, keep: Boolean) {
                archive.close()
                releases += keep
                if (!keep) pairingStore.dropOutgoing()
            }
        }
    }

    /** Neues Gerät: Rückfragen, Teilstand in der Ablage, was es am Ende entschlüsseln würde. */
    private inner class SecondarySide {
        val pairingStore = PairingStore(tmp.newFolder(), { it }, { it })
        var confirmAnswer = true
        var shownAccount = ""
        val offers: MutableList<PairOffer> = Collections.synchronizedList(ArrayList())
        var staged: ByteArray? = null
        var finalized: VerifiedDeviceList? = null
        var discarded = 0
        var kept = 0

        fun hooks() = object : PairingSecondary.Hooks {
            override fun partial(account: String, primary: String) = pairingStore.partial(account, primary)

            override suspend fun confirm(accountName: String, account: String, offer: PairOffer): Boolean {
                shownAccount = accountName
                offers += offer
                return confirmAnswer
            }

            override fun openSink(account: String, primary: String, accountName: String, offer: PairOffer): PairSink =
                pairingStore.openSink(account, primary, accountName, offer, code.secret)

            override suspend fun stage(account: String): Int? {
                staged = pairingStore.inFile.readBytes()
                return null
            }

            override suspend fun finalize(list: VerifiedDeviceList): Int? {
                finalized = list
                pairingStore.dropIncoming()
                return null
            }

            override fun discard(keep: Boolean) {
                if (keep) {
                    kept++
                } else {
                    discarded++
                    pairingStore.dropIncoming()
                }
            }
        }
    }

    /** Eine Verbindung im Speicher, mit Störungen. */
    private inner class Wire(
        /** Nach so vielen Datenstücken reißt sie ab (beide Seiten merken es). */
        val cutAfter: Int = -1,
        /** Nach so vielen Datenstücken nur noch über den Mesh-Node. */
        val relayAfter: Int = -1,
        /** Datenstücke unterwegs verlieren (einmal je Offset). */
        val dropData: (Long) -> Boolean = { false },
        /** Das Stück mit diesem Offset einmal verfälschen. */
        val corruptAt: Long = -1,
        val tamperList: Boolean = false,
        /** Nach so vielen Datenstücken einmal aufgerufen (etwa zum Abbrechen). */
        val onChunk: (Int) -> Unit = {},
        var direct: Boolean = true,
    ) {
        lateinit var primary: PairingPrimary
        lateinit var secondary: PairingSecondary

        /** Gültig vom Konto signiert, aber ohne das neue Gerät – für eine manipulierte LIST. */
        private val before = lists.own?.signed
        val offsets: MutableList<Long> = Collections.synchronizedList(ArrayList())
        val accepts: MutableList<Long> = Collections.synchronizedList(ArrayList())
        val infos: MutableList<PairMessage> = Collections.synchronizedList(ArrayList())
        private val dropped = HashSet<Long>()
        private var corrupted = false
        private var chunks = 0

        @Volatile
        private var down = false

        val toSecondary = object : PairLink {
            override val direct: Boolean get() = this@Wire.direct

            override fun send(message: PairMessage): Boolean {
                if (down) return false
                val m = if (tamperList && message.t == PairProtocol.Type.LIST) message.copy(listBody = before!!.body, listSig = before.sig) else message
                secondary.deliver(PairEvent.Message(accountId, m))
                return true
            }

            override fun sendData(offset: Long, bytes: ByteArray, length: Int): Boolean {
                if (down) return false
                chunks++
                onChunk(chunks)
                if (chunks == relayAfter) this@Wire.direct = false
                if (cutAfter in 0 until chunks) {
                    down = true
                    primary.deliver(PairEvent.Down(deviceId))
                    secondary.deliver(PairEvent.Down(accountId))
                    return true
                }
                offsets += offset
                if (dropData(offset) && dropped.add(offset)) return true
                val copy = bytes.copyOf(length)
                if (offset == corruptAt && !corrupted) {
                    corrupted = true
                    copy[100] = (copy[100] + 1).toByte()
                }
                secondary.deliver(PairEvent.Data(accountId, offset, copy))
                return true
            }
        }

        val toPrimary = object : PairLink {
            override fun send(message: PairMessage): Boolean {
                if (down) return false
                if (message.t == PairProtocol.Type.INFO) infos += message
                if (message.t == PairProtocol.Type.ACCEPT) accepts += message.size
                primary.deliver(PairEvent.Message(deviceId, message))
                return true
            }

            override fun sendData(offset: Long, bytes: ByteArray, length: Int) = false
        }
    }

    /** Ein neues Gerät (ein Prozess) mit seiner Ablage; Hauptgeräte verbinden sich nacheinander über neue Leitungen. */
    private inner class Pairing(val primarySide: PrimarySide = PrimarySide(), val secondarySide: SecondarySide = SecondarySide()) {
        @Volatile
        var wire = Wire()
        val secondary = PairingSecondary(code, device.privateKey, linkTo = { wire.toPrimary }, hooks = secondarySide.hooks(), timeouts = fast)

        fun primary(w: Wire = Wire(), primarySecret: ByteArray = secret): PairingPrimary {
            w.secondary = secondary
            w.primary = PairingPrimary(
                code = code.copy(secret = primarySecret),
                link = w.toSecondary,
                account = account.publicKey,
                primary = account.publicKey,
                accountName = "Anna",
                currentList = lists.own!!.signed,
                timeouts = fast,
                hooks = primarySide.hooks(),
            )
            wire = w
            return w.primary
        }

        /** Beide Seiten gleichzeitig bis zum Ende. */
        fun go(w: Wire = Wire()): Pair<PairingPrimary.State, PairingSecondary.State> = runBlocking {
            val p = primary(w)
            withTimeout(15_000) {
                val s = async(Dispatchers.Default) { secondary.run() }
                val r = async(Dispatchers.Default) { p.run() }
                r.await() to s.await()
            }
        }
    }

    private fun ensureOwn() = runBlocking { lists.ensureOwn() }

    @Test
    fun pairingTransfersTheDataAndAddsTheDeviceWithItsProof() {
        ensureOwn()
        val run = Pairing()
        val (p, s) = run.go()
        assertTrue("$p", p is PairingPrimary.State.Done)
        assertTrue("$s", s is PairingSecondary.State.Done)
        assertEquals("Handy B", (p as PairingPrimary.State.Done).name)
        assertTrue(p.confirmed)
        assertArrayEquals(run.primarySide.data, run.secondarySide.staged)
        val offer = run.secondarySide.offers.single()
        assertEquals(size.toLong(), offer.size)
        assertEquals(PairContent.PREVIEWS, offer.content)
        // Phase 5b: Der Zeitpunkt des Schnappschusses (OFFER.at) kommt beim Hauptgerät im Ergebnis an – es merkt ihn sich.
        assertTrue(p.snapshotAt > 0)
        assertEquals(offer.createdAt, p.snapshotAt)
        assertTrue(offer.resumable)
        assertEquals("Anna", run.secondarySide.shownAccount)
        // Größe je Auswahl stand vorher da; direkt verbunden, nichts fortzusetzen.
        val request = run.primarySide.requests.single()
        assertEquals(PairSizes(300_000, size.toLong()), request.sizes)
        assertFalse(request.relay)
        assertNull(request.resume)
        // Die neue Liste: Version 2, das Gerät mit eigener Zustimmung, nicht Hauptgerät – und das neue Gerät hat sie.
        assertEquals(2L, lists.ownVersion())
        val finalized = run.secondarySide.finalized!!
        assertEquals(2L, finalized.version)
        assertTrue(finalized.devices.any { it.key == deviceId && !it.primary })
        assertEquals(0, run.secondarySide.discarded)
        // Fertig: Auf beiden Seiten bleibt nichts liegen.
        assertEquals(listOf(false), run.primarySide.releases)
        assertNull(run.primarySide.pairingStore.outgoing())
        assertNull(run.secondarySide.pairingStore.incoming())
    }

    @Test
    fun primaryDeclines() {
        ensureOwn()
        val run = Pairing(PrimarySide().apply { confirmPrimary = false })
        val (p, s) = run.go()
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.DECLINED, false), p)
        assertEquals(PairingSecondary.State.Failed(PairProtocol.Reason.DECLINED, true), s)
        assertEquals(1L, lists.ownVersion())
        assertTrue(run.secondarySide.discarded > 0)
    }

    @Test
    fun newDeviceDeclinesAndTheKeyStaysUsable() {
        ensureOwn()
        val first = Pairing(secondarySide = SecondarySide().apply { confirmAnswer = false })
        val (p, s) = first.go()
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.DECLINED, true), p)
        assertEquals(PairingSecondary.State.Failed(PairProtocol.Reason.DECLINED, false), s)
        assertEquals(1L, lists.ownVersion())
        // Abgelehnt ist gewollt: Die Datei kommt weg.
        assertEquals(listOf(false), first.primarySide.releases)
        // Nichts verbraucht: der nächste Versuch mit demselben Schlüssel gelingt.
        val (p2, s2) = Pairing().go()
        assertTrue(p2 is PairingPrimary.State.Done)
        assertTrue(s2 is PairingSecondary.State.Done)
    }

    @Test
    fun atMostFourHandhelds() {
        ensureOwn()
        runBlocking {
            repeat(3) {
                val d = KeyPair.generate()
                lists.addDevice(d.publicKey.toHex(), DeviceKind.PHONE, DeviceListCodec.proof(d.privateKey, account.publicKey))
            }
        }
        val (p, s) = Pairing().go()
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.LIMIT, false), p)
        assertEquals(PairingSecondary.State.Failed(PairProtocol.Reason.LIMIT, true), s)
    }

    @Test
    fun aRemovedKeyCannotComeBack() {
        ensureOwn()
        assertTrue(Pairing().go().first is PairingPrimary.State.Done)
        runBlocking { lists.removeDevice(deviceId) }
        val (p, s) = Pairing().go()
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.REVOKED, false), p)
        assertEquals(PairingSecondary.State.Failed(PairProtocol.Reason.REVOKED, true), s)
    }

    @Test
    fun withoutTheSecretTheNewDeviceDoesNotAnswer() {
        ensureOwn()
        val run = Pairing()
        val p = runBlocking {
            val primary = run.primary(primarySecret = Crypto.randomBytes(16))
            withTimeout(10_000) {
                val s = async(Dispatchers.Default) { run.secondary.run() }
                val p = primary.run()
                // Das neue Gerät wartet weiter auf das richtige Hauptgerät – bis es jemand abbricht.
                run.secondary.cancel()
                s.await()
                p
            }
        }
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.TIMEOUT, false), p)
        assertEquals(1L, lists.ownVersion())
    }

    @Test
    fun lostChunksAreSentAgain() {
        ensureOwn()
        val run = Pairing()
        val (p, s) = run.go(Wire(dropData = { it % (PairProtocol.DATA_CHUNK * 3L) == PairProtocol.DATA_CHUNK.toLong() }))
        assertTrue("$p", p is PairingPrimary.State.Done)
        assertTrue("$s", s is PairingSecondary.State.Done)
        assertArrayEquals(run.primarySide.data, run.secondarySide.staged)
    }

    @Test
    fun aCorruptBlockIsFetchedAgainFromItsStart() {
        ensureOwn()
        val run = Pairing()
        // Ein Stück mitten im zweiten Block kommt verfälscht an: Das fällt erst am Blockende auf.
        val (p, s) = run.go(Wire(corruptAt = block + 10L * PairProtocol.DATA_CHUNK))
        assertTrue("$p", p is PairingPrimary.State.Done)
        assertTrue("$s", s is PairingSecondary.State.Done)
        assertArrayEquals(run.primarySide.data, run.secondarySide.staged)
        // Der ganze Block kam ein zweites Mal, ab seinem Anfang.
        assertEquals(2, run.wire.offsets.count { it == block })
        assertEquals(1, run.wire.offsets.count { it == 0L })
    }

    @Test
    fun aListWithoutTheNewDeviceIsRefused() {
        ensureOwn()
        val run = Pairing()
        val (_, s) = run.go(Wire(tamperList = true))
        assertEquals(PairingSecondary.State.Failed(PairProtocol.Reason.BAD_LIST, false), s)
        assertTrue(run.secondarySide.discarded > 0)
    }

    @Test
    fun fullSizeCanBeChosenOverADirectLink() {
        ensureOwn()
        val run = Pairing(PrimarySide().apply { answer = PairContent.FULL })
        val (p, s) = run.go()
        assertTrue("$p", p is PairingPrimary.State.Done)
        assertTrue("$s", s is PairingSecondary.State.Done)
        assertEquals(listOf(PairContent.FULL), run.primarySide.prepared)
        assertEquals(PairContent.FULL, run.secondarySide.offers.single().content)
    }

    @Test
    fun overTheMeshNodeOnlyTextsAndPreviewsComeAlong() {
        ensureOwn()
        val run = Pairing(PrimarySide().apply { answer = PairContent.FULL })
        val (p, s) = run.go(Wire(direct = false))
        assertTrue("$p", p is PairingPrimary.State.Done)
        assertTrue("$s", s is PairingSecondary.State.Done)
        // Gewählt war „voller Größe“ – über den Mesh-Node kommen trotzdem nur Texte und Vorschaubilder.
        assertTrue(run.primarySide.requests.single().relay)
        assertEquals(listOf(PairContent.PREVIEWS), run.primarySide.prepared)
        assertEquals(PairContent.PREVIEWS, run.secondarySide.offers.single().content)
    }

    @Test
    fun anAbortedTransferResumesAtTheLastCheckedBlock() = runBlocking {
        ensureOwn()
        val run = Pairing()
        val s = async(Dispatchers.Default) { run.secondary.run() }
        // 50 Stücke = gut 1,5 MiB: der erste Block ist geprüft, der zweite nicht.
        val first = withTimeout(10_000) { run.primary(Wire(cutAfter = 50)).run() }
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.DISCONNECTED, false), first)
        // Das neue Gerät wartet mit demselben Code; beide Seiten behalten ihren Teil.
        val interrupted = withTimeout(5_000) { run.secondary.state.first { it is PairingSecondary.State.Interrupted } } as PairingSecondary.State.Interrupted
        assertEquals(PairProtocol.Reason.DISCONNECTED, interrupted.reason)
        assertEquals(size.toLong(), interrupted.total)
        assertTrue(interrupted.received in block until 2 * block)
        assertEquals(listOf(true), run.primarySide.releases)
        assertNotNull(run.primarySide.pairingStore.outgoing())
        assertNotNull(run.secondarySide.pairingStore.incoming())
        // Wieder verbunden: weiter hinter dem ersten Block, ohne erneute Rückfrage, mit derselben Datei.
        val again = run.primary(Wire())
        val second = withTimeout(10_000) { again.run() }
        assertTrue("$second", second is PairingPrimary.State.Done)
        assertTrue(withTimeout(10_000) { s.await() } is PairingSecondary.State.Done)
        assertEquals(listOf(block), run.wire.accepts)
        assertTrue(run.wire.offsets.all { it >= block })
        assertEquals(((size - block + PairProtocol.DATA_CHUNK - 1) / PairProtocol.DATA_CHUNK).toInt(), run.wire.offsets.distinct().size)
        assertEquals(1, run.secondarySide.offers.size)
        assertEquals(listOf(PairContent.PREVIEWS), run.primarySide.prepared)
        assertArrayEquals(run.primarySide.data, run.secondarySide.staged)
        assertEquals(listOf(true, false), run.primarySide.releases)
        // Die Rückfrage am Hauptgerät nannte den Teil, der schon da ist (ganze Blöcke).
        assertEquals(PairResume(PairContent.PREVIEWS, block, size.toLong()), run.primarySide.requests.last().resume)
    }

    @Test
    fun afterARestartOfBothSidesTheTransferResumes() = runBlocking {
        ensureOwn()
        val primarySide = PrimarySide()
        val secondarySide = SecondarySide()
        val first = Pairing(primarySide, secondarySide)
        val s1 = async(Dispatchers.Default) { first.secondary.run() }
        // 70 Stücke = knapp 2,2 MiB: zwei Blöcke geprüft.
        withTimeout(10_000) { first.primary(Wire(cutAfter = 70)).run() }
        withTimeout(5_000) { first.secondary.state.first { it is PairingSecondary.State.Interrupted } }
        // App auf beiden Seiten beendet: nichts wird gelöscht.
        s1.cancel()
        s1.join()
        assertEquals(0, secondarySide.discarded)
        val stored = primarySide.pairingStore.outgoing()!!
        val have = secondarySide.pairingStore.partial(accountId, accountId)!!.have
        assertTrue("$have", have >= block && have % block == 0L)
        // Neuer Prozess auf beiden Seiten, dieselbe Ablage: Das neue Gerät nennt seinen Teil, das Hauptgerät setzt fort.
        val second = Pairing(primarySide, secondarySide)
        val (p, s) = second.go()
        assertTrue("$p", p is PairingPrimary.State.Done)
        assertTrue("$s", s is PairingSecondary.State.Done)
        val info = second.wire.infos.single()
        assertEquals(stored.snapshot, info.sid!!.toHex())
        assertEquals(have, info.size)
        assertEquals(listOf(have), second.wire.accepts)
        assertEquals(PairResume(PairContent.PREVIEWS, have, size.toLong()), primarySide.requests.last().resume)
        // Ein neuer Prozess fragt wieder – mit dem, was schon da ist.
        assertEquals(2, secondarySide.offers.size)
        assertEquals(have, secondarySide.offers.last().have)
        assertEquals(listOf(PairContent.PREVIEWS), primarySide.prepared)
        assertArrayEquals(primarySide.data, secondarySide.staged)
    }

    @Test
    fun aStaleSnapshotStartsOverWithAFreshOne() = runBlocking {
        ensureOwn()
        val run = Pairing()
        val s = async(Dispatchers.Default) { run.secondary.run() }
        withTimeout(10_000) { run.primary(Wire(cutAfter = 70)).run() }
        withTimeout(5_000) { run.secondary.state.first { it is PairingSecondary.State.Interrupted } }
        val oldData = run.primarySide.data
        // Zwei Tage später: Der Schnappschuss am Hauptgerät ist veraltet – neu, mit frischem Schnappschuss.
        run.primarySide.now += PairProtocol.RESUME_MAX_AGE_MS + 1
        val p = withTimeout(10_000) { run.primary(Wire()).run() }
        assertTrue("$p", p is PairingPrimary.State.Done)
        assertTrue(withTimeout(10_000) { s.await() } is PairingSecondary.State.Done)
        assertEquals(listOf(PairContent.PREVIEWS, PairContent.PREVIEWS), run.primarySide.prepared)
        assertNull(run.primarySide.requests.last().resume)
        // Das neue Gerät verwirft seinen Teil und fragt neu (anderer Schnappschuss), ab 0.
        assertEquals(listOf(0L), run.wire.accepts)
        assertEquals(2, run.secondarySide.offers.size)
        assertEquals(0L, run.secondarySide.offers.last().have)
        assertFalse(oldData.contentEquals(run.primarySide.data))
        assertArrayEquals(run.primarySide.data, run.secondarySide.staged)
    }

    @Test
    fun anotherChoiceStartsOver() = runBlocking {
        ensureOwn()
        val run = Pairing()
        val s = async(Dispatchers.Default) { run.secondary.run() }
        withTimeout(10_000) { run.primary(Wire(cutAfter = 70)).run() }
        withTimeout(5_000) { run.secondary.state.first { it is PairingSecondary.State.Interrupted } }
        // Beim nächsten Mal doch mit Fotos in voller Größe: neue Datei, von vorn.
        run.primarySide.answer = PairContent.FULL
        val p = withTimeout(10_000) { run.primary(Wire()).run() }
        assertTrue("$p", p is PairingPrimary.State.Done)
        assertTrue(withTimeout(10_000) { s.await() } is PairingSecondary.State.Done)
        assertEquals(listOf(PairContent.PREVIEWS, PairContent.FULL), run.primarySide.prepared)
        assertEquals(listOf(0L), run.wire.accepts)
        assertArrayEquals(run.primarySide.data, run.secondarySide.staged)
    }

    @Test
    fun fullSizePhotosWaitForADirectLinkAndResumeThere() = runBlocking {
        ensureOwn()
        val run = Pairing(PrimarySide().apply { answer = PairContent.FULL })
        val s = async(Dispatchers.Default) { run.secondary.run() }
        val primary = run.primary(Wire(relayAfter = 40))
        val seen: MutableList<PairingPrimary.State> = Collections.synchronizedList(ArrayList())
        val watch = launch(Dispatchers.Default) { primary.state.collect { seen += it } }
        // Nach 40 Stücken nur noch über den Mesh-Node: Pause, dann Abbruch mit Teilstand.
        val first = withTimeout(10_000) { primary.run() }
        watch.cancel()
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.RELAY_ONLY, false), first)
        assertTrue(seen.any { it is PairingPrimary.State.Sending && it.waitingDirect })
        val interrupted = withTimeout(5_000) { run.secondary.state.first { it is PairingSecondary.State.Interrupted } } as PairingSecondary.State.Interrupted
        assertEquals(PairProtocol.Reason.RELAY_ONLY, interrupted.reason)
        assertEquals(listOf(true), run.primarySide.releases)
        // Wieder im selben WLAN: weiter hinter dem ersten geprüften Block, Fotos in voller Größe.
        val p = withTimeout(10_000) { run.primary(Wire()).run() }
        assertTrue("$p", p is PairingPrimary.State.Done)
        assertTrue(withTimeout(10_000) { s.await() } is PairingSecondary.State.Done)
        assertEquals(listOf(PairContent.FULL), run.primarySide.prepared)
        assertEquals(listOf(block), run.wire.accepts)
        assertArrayEquals(run.primarySide.data, run.secondarySide.staged)
    }

    @Test
    fun aResumedFullSizeTransferWaitsForWlanInsteadOfTurningIntoPreviews() = runBlocking {
        ensureOwn()
        val run = Pairing(PrimarySide().apply { answer = PairContent.FULL })
        val s = async(Dispatchers.Default) { run.secondary.run() }
        withTimeout(10_000) { run.primary(Wire(cutAfter = 70)).run() }
        withTimeout(5_000) { run.secondary.state.first { it is PairingSecondary.State.Interrupted } }
        // Neu verbunden, aber nur über den Mesh-Node: Die angefangene Datei bleibt die mit Fotos in voller Größe und wartet.
        val relay = withTimeout(10_000) { run.primary(Wire(direct = false)).run() }
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.RELAY_ONLY, false), relay)
        val request = run.primarySide.requests.last()
        assertTrue(request.relay)
        assertEquals(PairContent.FULL, request.resume?.content)
        assertEquals(listOf(PairContent.FULL), run.primarySide.prepared)
        withTimeout(5_000) { run.secondary.state.first { it is PairingSecondary.State.Interrupted && it.reason == PairProtocol.Reason.RELAY_ONLY } }
        // Wieder im selben WLAN: weiter mit derselben Datei.
        val p = withTimeout(10_000) { run.primary(Wire()).run() }
        assertTrue("$p", p is PairingPrimary.State.Done)
        assertTrue(withTimeout(10_000) { s.await() } is PairingSecondary.State.Done)
        assertEquals(listOf(PairContent.FULL), run.primarySide.prepared)
        assertArrayEquals(run.primarySide.data, run.secondarySide.staged)
    }

    @Test
    fun cancellingDeletesBothSides() {
        ensureOwn()
        val run = Pairing()
        val (p, s) = run.go(Wire(onChunk = { if (it == 40) run.wire.primary.cancel() }))
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.CANCELLED, false), p)
        assertEquals(PairingSecondary.State.Failed(PairProtocol.Reason.CANCELLED, true), s)
        assertEquals(listOf(false), run.primarySide.releases)
        assertNull(run.primarySide.pairingStore.outgoing())
        assertNull(run.secondarySide.pairingStore.incoming())
        assertFalse(run.secondarySide.pairingStore.inFile.exists())
    }

    @Test
    fun leavingThePageOnlyPauses() {
        ensureOwn()
        val run = Pairing()
        val (p, s) = run.go(Wire(onChunk = { if (it == 40) run.secondary.cancel(keep = true) }))
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.PAUSED, true), p)
        assertEquals(PairingSecondary.State.Failed(PairProtocol.Reason.PAUSED, false), s)
        // Beide behalten ihren Teil für einen neuen Versuch.
        assertEquals(listOf(true), run.primarySide.releases)
        assertNotNull(run.primarySide.pairingStore.outgoing())
        assertNotNull(run.secondarySide.pairingStore.incoming())
        assertEquals(0, run.secondarySide.discarded)
    }
}
