package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections

/**
 * Konto umziehen: altes und neues Handy über eine Verbindung im Speicher, mit echter Ablage des empfangenen Teils
 * ([PairingStore]) – QR-Code, Zahl (richtig, falsch, wieder richtig), Ablehnen, Abbruch mit Fortsetzen, verlorene
 * Bestätigung (das neue Handy startet trotzdem mit dem Konto), Abbruch nach dem Vorbereiten und ein zweites Gerät per Zahl.
 */
class MoveSessionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val account = KeyPair.generate()
    private val accountId = account.publicKey.toHex()
    private val device = KeyPair.generate()
    private val deviceId = device.publicKey.toHex()
    private val secret = Crypto.randomBytes(16)
    private val code = MoveCode(device.publicKey, secret, emptyList(), "Neues Handy")
    private val fast = PairTimeouts(info = 1_000, confirm = 3_000, stall = 3_000, resend = 1_000, stage = 2_000, finish = 1_000, direct = 600)
    private val size = 2 * PairProtocol.MIN_BLOCK + 300_000

    /** Läuft neben dem Test weiter (runBlocking wartete sonst auf das Ende). */
    private val bg = CoroutineScope(Dispatchers.Default)

    /** Altes Handy: Antworten, gebaute Datei, Festhalten. */
    private inner class OldSide {
        val dir: File = tmp.newFolder()
        val store = PairingStore(dir, { it }, { it })
        var typed: suspend (Int) -> String? = { null }
        var options: MoveOptions? = MoveOptions(media = true, videos = false)
        var holds = 0
        var prepared = 0
        var commits = 0
        var commitOk = true
        var data = ByteArray(0)

        fun hooks() = object : MoveSender.Hooks {
            override suspend fun number(attempt: Int) = typed(attempt)
            override suspend fun estimate() = MoveSizes(size.toLong(), 100, 1_000)
            override suspend fun confirm(name: String, kind: Int, sizes: MoveSizes) = options

            override fun hold() {
                holds++
            }

            override suspend fun prepare(options: MoveOptions, progress: (Float) -> Unit): PairArchive {
                prepared++
                data = Crypto.randomBytes(size)
                val file = File(dir, "out.meshup").apply { writeBytes(data) }
                return store.oneOff(file, PairContent.FULL)
            }

            override fun commit(): Boolean {
                commits++
                return commitOk
            }
        }
    }

    /** Neues Handy: Rückfrage, Teilstand in der Ablage, was es vorbereiten würde. */
    private inner class NewSide {
        val store = PairingStore(tmp.newFolder(), { it }, { it })
        var accept = true
        var stageResult: Int? = null
        val confirms: MutableList<MoveOptions> = Collections.synchronizedList(ArrayList())
        val accounts: MutableList<String> = Collections.synchronizedList(ArrayList())
        var staged: ByteArray? = null
        var unstaged = 0

        fun hooks() = object : MoveReceiver.Hooks {
            override fun partial(account: String) = store.partial(account, account)

            override suspend fun confirm(accountName: String, from: String, offer: PairOffer, options: MoveOptions): Boolean {
                confirms += options
                accounts += "$accountName/$from"
                return accept
            }

            override fun openSink(account: String, accountName: String, offer: PairOffer): PairSink =
                store.openSink(account, account, accountName, offer, secret)

            override suspend fun stage(account: String): Int? {
                staged = store.inFile.readBytes()
                return stageResult
            }

            override fun unstage() {
                unstaged++
            }

            override fun discard(keep: Boolean) {
                if (!keep) store.dropIncoming()
            }
        }
    }

    /** Verbindung im Speicher zwischen [from] (altes Handy) und dem neuen; mit Störungen. */
    private inner class Wire(
        val from: KeyPair = account,
        /** Nach so vielen Datenstücken reißt sie ab. */
        val cutAfter: Int = -1,
        /** STAGED geht hinaus, kommt aber nie an – gleich danach reißt die Verbindung ab. */
        val loseStaged: Boolean = false,
    ) {
        val fromId = from.publicKey.toHex()
        lateinit var sender: MoveSender
        lateinit var receiver: MoveReceiver
        val accepts: MutableList<Long> = Collections.synchronizedList(ArrayList())
        val cancels: MutableList<Int> = Collections.synchronizedList(ArrayList())

        @Volatile
        private var down = false
        private var chunks = 0

        private fun cut() {
            down = true
            sender.deliver(PairEvent.Down(deviceId))
            receiver.deliver(PairEvent.Down(fromId))
        }

        val toNew = object : PairLink {
            override fun send(message: PairMessage): Boolean {
                if (down) return false
                receiver.deliver(PairEvent.Message(fromId, message))
                return true
            }

            override fun sendData(offset: Long, bytes: ByteArray, length: Int): Boolean {
                if (down) return false
                chunks++
                if (cutAfter in 0 until chunks) {
                    cut()
                    return true
                }
                receiver.deliver(PairEvent.Data(fromId, offset, bytes.copyOf(length)))
                return true
            }
        }

        val toOld = object : PairLink {
            override fun send(message: PairMessage): Boolean {
                if (down) return false
                if (message.t == PairProtocol.Type.ACCEPT) accepts += message.size
                if (message.t == PairProtocol.Type.CANCEL) cancels += message.reason
                if (loseStaged && message.t == MoveProtocol.Type.STAGED) {
                    cut()
                    return true
                }
                sender.deliver(PairEvent.Message(deviceId, message))
                return true
            }

            override fun sendData(offset: Long, bytes: ByteArray, length: Int) = false
        }
    }

    /** Ein neues Handy (ein Lauf); alte Handys verbinden sich nacheinander über neue Leitungen. */
    private inner class Move(val old: OldSide = OldSide(), val new: NewSide = NewSide()) {
        @Volatile
        var wire = Wire()
        val wires = HashMap<String, Wire>()
        val receiver = MoveReceiver(code, linkTo = { wires[it]?.toOld ?: wire.toOld }, hooks = new.hooks(), timeouts = fast)

        fun sender(
            w: Wire = Wire(),
            auth: MoveSender.Auth = MoveSender.Auth.Code(secret),
            resume: MoveSender.Resume? = null,
            hooks: MoveSender.Hooks = old.hooks(),
        ): MoveSender {
            w.receiver = receiver
            w.sender = MoveSender(
                device = device.publicKey,
                account = w.from.publicKey,
                auth = auth,
                link = w.toNew,
                accountName = "Anna",
                ownName = "Altes Handy",
                deviceName = code.name,
                hooks = hooks,
                resume = resume,
                timeouts = fast,
            )
            wire = w
            wires[w.fromId] = w
            return w.sender
        }

        fun startReceiver(): Deferred<MoveReceiver.State> = bg.async { receiver.run() }
    }

    private fun <T> run(block: suspend () -> T): T = runBlocking { withTimeout(20_000) { block() } }

    /** Die Zahl, die das neue Handy gerade zeigt (wartet kurz darauf). */
    private suspend fun shownNumber(receiver: MoveReceiver): String {
        repeat(200) {
            (receiver.state.value as? MoveReceiver.State.Number)?.let { return it.number }
            delay(10)
        }
        error("keine Zahl gezeigt")
    }

    @Test
    fun qrCodeMovesTheAccountAndCommitsOnlyAfterStaged() {
        val move = Move()
        val r = move.startReceiver()
        val s = move.sender()
        val result = run { s.run() }
        val received = run { r.await() }
        assertTrue("$result", result is MoveSender.State.Done)
        assertEquals(MoveReceiver.State.Done("Anna"), received)
        assertArrayEquals(move.old.data, move.new.staged)
        assertEquals(1, move.old.holds)
        assertEquals(1, move.old.commits)
        assertEquals(listOf(MoveOptions(media = true, videos = false)), move.new.confirms)
        assertEquals(listOf("Anna/Altes Handy"), move.new.accounts)
        assertEquals(0, move.new.unstaged)
    }

    @Test
    fun wrongSecretIsIgnoredAndNothingIsHeld() {
        val move = Move()
        val r = move.startReceiver()
        val s = move.sender(auth = MoveSender.Auth.Code(Crypto.randomBytes(16)))
        val result = run { s.run() }
        assertEquals(PairProtocol.Reason.TIMEOUT, (result as MoveSender.State.Failed).reason)
        assertFalse(s.verified)
        assertEquals(0, move.old.holds)
        assertEquals(MoveReceiver.State.Waiting, move.receiver.state.value)
        move.receiver.cancel()
        assertTrue(run { r.await() } is MoveReceiver.State.Failed)
    }

    @Test
    fun numberMatchesOnBothSidesAndMovesTheAccount() {
        val move = Move()
        val r = move.startReceiver()
        move.old.typed = { shownNumber(move.receiver).chunked(3).joinToString(" ") }
        val s = move.sender(auth = MoveSender.Auth.Number)
        val result = run { s.run() }
        assertTrue("$result", result is MoveSender.State.Done)
        assertTrue(run { r.await() } is MoveReceiver.State.Done)
        assertEquals(1, move.old.commits)
    }

    @Test
    fun wrongNumberFailsAfterThreeTriesAndTheNewPhoneKeepsWaiting() {
        val move = Move()
        val r = move.startReceiver()
        val tries = ArrayList<Int>()
        move.old.typed = { attempt ->
            tries += attempt
            val shown = shownNumber(move.receiver)
            ((shown.toInt() + 1) % 1_000_000).toString().padStart(6, '0')
        }
        val first = run { move.sender(auth = MoveSender.Auth.Number).run() }
        assertEquals(MoveProtocol.WRONG_NUMBER, (first as MoveSender.State.Failed).reason)
        assertEquals(listOf(1, 2, 3), tries)
        assertEquals(0, move.old.holds)
        // Das neue Handy wartet weiter – ein neuer Versuch mit der richtigen Zahl klappt.
        run { while (move.receiver.state.value !is MoveReceiver.State.Waiting) delay(10) }
        move.old.typed = { shownNumber(move.receiver) }
        val second = run { move.sender(auth = MoveSender.Auth.Number).run() }
        assertTrue("$second", second is MoveSender.State.Done)
        assertTrue(run { r.await() } is MoveReceiver.State.Done)
    }

    @Test
    fun declineOnTheNewPhoneLeavesTheOldOneUncommitted() {
        val move = Move()
        move.new.accept = false
        val r = move.startReceiver()
        val result = run { move.sender().run() }
        val failed = result as MoveSender.State.Failed
        assertEquals(PairProtocol.Reason.DECLINED, failed.reason)
        assertTrue(failed.fromPeer)
        assertFalse(failed.unsure)
        assertEquals(0, move.old.commits)
        assertEquals(1, move.old.holds)
        assertEquals(MoveReceiver.State.Failed(PairProtocol.Reason.DECLINED, false), run { r.await() })
        assertNull(move.new.staged)
    }

    @Test
    fun declineOnTheOldPhoneNeverHolds() {
        val move = Move()
        move.old.options = null
        val r = move.startReceiver()
        val result = run { move.sender().run() }
        assertEquals(PairProtocol.Reason.DECLINED, (result as MoveSender.State.Failed).reason)
        assertEquals(0, move.old.holds)
        assertEquals(0, move.old.prepared)
        assertEquals(MoveReceiver.State.Failed(PairProtocol.Reason.DECLINED, true), run { r.await() })
    }

    @Test
    fun interruptedTransferResumesWithoutNewQuestionsOrFile() {
        val move = Move()
        val r = move.startReceiver()
        val first = move.sender(Wire(cutAfter = 50))
        val cut = run { first.run() }
        assertEquals(PairProtocol.Reason.DISCONNECTED, (cut as MoveSender.State.Failed).reason)
        assertTrue(first.verified)
        run { while (move.receiver.state.value !is MoveReceiver.State.Interrupted) delay(10) }
        val again = Wire()
        val second = move.sender(again, auth = MoveSender.Auth.Known, resume = MoveSender.Resume(first.options!!, first.archive))
        val result = run { second.run() }
        assertTrue("$result", result is MoveSender.State.Done)
        assertTrue(run { r.await() } is MoveReceiver.State.Done)
        assertEquals(1, move.old.prepared)
        assertEquals(1, move.old.holds)
        assertEquals(1, move.new.confirms.size)
        assertTrue("fortgesetzt ab ${again.accepts}", again.accepts.single() > 0)
        assertArrayEquals(move.old.data, move.new.staged)
    }

    @Test
    fun lostStagedLeavesTheOldPhoneUnsureButTheNewOneStartsWithTheAccount() {
        val move = Move()
        val r = move.startReceiver()
        val result = run { move.sender(Wire(loseStaged = true)).run() }
        val failed = result as MoveSender.State.Failed
        assertTrue("$failed", failed.unsure)
        assertEquals(0, move.old.commits)
        // STAGED ging hinaus: A könnte sich festgelegt haben – das neue Handy startet mit dem Konto.
        assertEquals(MoveReceiver.State.Done("Anna"), run { r.await() })
        assertEquals(0, move.new.unstaged)
    }

    @Test
    fun reconnectAfterLostStagedGetsStagedAgainAndCommits() {
        val move = Move()
        val slowFinish = fast.copy(finish = 5_000)
        val receiver = MoveReceiver(code, linkTo = { move.wire.toOld }, hooks = move.new.hooks(), timeouts = slowFinish)
        val r = bg.async { receiver.run() }
        fun sender(w: Wire, auth: MoveSender.Auth, resume: MoveSender.Resume?): MoveSender {
            w.receiver = receiver
            w.sender = MoveSender(device.publicKey, account.publicKey, auth, w.toNew, "Anna", "Altes Handy", code.name, move.old.hooks(), resume, timeouts = fast)
            move.wire = w
            return w.sender
        }
        val first = sender(Wire(loseStaged = true), MoveSender.Auth.Code(secret), null)
        val lost = run { first.run() }
        assertTrue((lost as MoveSender.State.Failed).unsure)
        val second = sender(Wire(), MoveSender.Auth.Known, MoveSender.Resume(first.options!!, first.archive))
        val result = run { second.run() }
        assertTrue("$result", result is MoveSender.State.Done)
        assertEquals(1, move.old.commits)
        assertEquals(1, move.old.prepared)
        assertTrue(run { r.await() } is MoveReceiver.State.Done)
    }

    @Test
    fun staleTimeoutCancelAfterStagingDoesNotDropTheAccount() {
        val move = Move()
        val receiver = MoveReceiver(code, linkTo = { move.wire.toOld }, hooks = move.new.hooks(), timeouts = fast.copy(finish = 5_000))
        val r = bg.async { receiver.run() }
        fun sender(w: Wire, auth: MoveSender.Auth, resume: MoveSender.Resume?): MoveSender {
            w.receiver = receiver
            w.sender = MoveSender(device.publicKey, account.publicKey, auth, w.toNew, "Anna", "Altes Handy", code.name, move.old.hooks(), resume, timeouts = fast)
            move.wire = w
            return w.sender
        }
        val first = sender(Wire(loseStaged = true), MoveSender.Auth.Code(secret), null)
        assertTrue((run { first.run() } as MoveSender.State.Failed).unsure)
        // Ein CANCEL wegen Zeitüberschreitung aus einem früheren Anlauf trifft erst nach dem Vorbereiten ein.
        receiver.deliver(PairEvent.Message(accountId, PairMessage.cancel(PairProtocol.Reason.TIMEOUT)))
        val second = sender(Wire(), MoveSender.Auth.Known, MoveSender.Resume(first.options!!, first.archive))
        val result = run { second.run() }
        assertTrue("$result", result is MoveSender.State.Done)
        assertEquals(1, move.old.commits)
        assertEquals(MoveReceiver.State.Done("Anna"), run { r.await() })
        assertEquals(0, move.new.unstaged)
    }

    @Test
    fun timeoutIsNotSentAsCancel() {
        val move = Move()
        val r = move.startReceiver()
        // Falsches Geheimnis: N antwortet nicht, A läuft in die Zeitüberschreitung – ohne CANCEL an N.
        val w = Wire()
        val result = run { move.sender(w, auth = MoveSender.Auth.Code(Crypto.randomBytes(16))).run() }
        assertEquals(PairProtocol.Reason.TIMEOUT, (result as MoveSender.State.Failed).reason)
        assertEquals(MoveReceiver.State.Waiting, move.receiver.state.value)
        move.receiver.cancel()
        run { r.await() }
    }

    @Test
    fun failedStagingCancelsAndTheOldPhoneStays() {
        val move = Move()
        move.new.stageResult = MoveProtocol.OTHER_ACCOUNT
        val r = move.startReceiver()
        val result = run { move.sender().run() }
        val failed = result as MoveSender.State.Failed
        assertEquals(MoveProtocol.OTHER_ACCOUNT, failed.reason)
        assertTrue(failed.fromPeer)
        assertFalse(failed.unsure)
        assertEquals(0, move.old.commits)
        assertEquals(MoveReceiver.State.Failed(MoveProtocol.OTHER_ACCOUNT, false), run { r.await() })
    }

    @Test
    fun commitFailureCancelsAndTheNewPhoneDropsWhatItPrepared() {
        val move = Move()
        move.old.commitOk = false
        val r = move.startReceiver()
        val result = run { move.sender().run() }
        assertEquals(PairProtocol.Reason.FAILED, (result as MoveSender.State.Failed).reason)
        // N weiß per CANCEL Bescheid – keine Frage „Umzug fertig?“, die A doch noch löschen könnte.
        assertFalse(result.unsure)
        assertEquals(MoveReceiver.State.Failed(PairProtocol.Reason.FAILED, true), run { r.await() })
        assertEquals(1, move.new.unstaged)
    }

    @Test
    fun secondPhoneByNumberGetsBusyWhileTheFirstIsBeingVerified() {
        val move = Move()
        val r = move.startReceiver()
        val intruder = KeyPair.generate()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        move.old.typed = {
            val shown = shownNumber(move.receiver)
            gate.await()
            shown
        }
        val first = move.sender(auth = MoveSender.Auth.Number)
        val running = bg.async { first.run() }
        run { shownNumber(move.receiver) }
        // Ein zweites Gerät meldet sich per Zahl, während die erste Zahl offen ist.
        val other = Wire(from = intruder)
        val otherHooks = OldSide().also { it.typed = { "000000" } }.hooks()
        val second = move.sender(other, auth = MoveSender.Auth.Number, hooks = otherHooks)
        val busy = run { second.run() }
        assertEquals(MoveProtocol.BUSY, (busy as MoveSender.State.Failed).reason)
        gate.complete(Unit)
        val result = run { running.await() }
        assertTrue("$result", result is MoveSender.State.Done)
        assertTrue(run { r.await() } is MoveReceiver.State.Done)
    }

    @Test
    fun numberIsBoundToKeysAndNonces() {
        val a = Crypto.randomBytes(32)
        val b = Crypto.randomBytes(32)
        val na = Crypto.randomBytes(32)
        val nb = Crypto.randomBytes(32)
        val n = MoveProtocol.number(a, b, na, nb)
        assertEquals(6, n.length)
        assertTrue(n.all { it.isDigit() })
        assertEquals(n, MoveProtocol.number(a, b, na, nb))
        assertTrue(MoveProtocol.matches("${n.take(3)} ${n.drop(3)}", n))
        assertTrue(MoveProtocol.matches("${n.take(3)}-${n.drop(3)}", n))
        assertFalse(MoveProtocol.matches(n.dropLast(1), n))
        val others = (0 until 20).map { MoveProtocol.number(a, b, na, Crypto.randomBytes(32)) }.toSet()
        assertTrue("Zahlen hängen von der Zufallszahl ab", others.size > 15)
        assertTrue(MoveProtocol.verifyCommit(a, b, na, MoveProtocol.commit(a, b, na)))
        assertFalse(MoveProtocol.verifyCommit(a, b, nb, MoveProtocol.commit(a, b, na)))
        assertFalse(MoveProtocol.verifyCommit(b, a, na, MoveProtocol.commit(a, b, na)))
    }
}
