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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Kopplungsprotokoll: Hauptgerät und neues Gerät über eine Verbindung im Speicher – Erfolg, Rückfragen, Obergrenze,
 * Widerruf, falsches Geheimnis, Lücken im Datenstrom, Abbruch und erneuter Versuch mit demselben Schlüssel.
 */
class PairingSessionTest {
    private val account = KeyPair.generate()
    private val accountId = account.publicKey.toHex()
    private val store = MemoryDeviceListStore()
    private val lists = DeviceLists(store, LocalIdentity.primary(account), DeviceKind.PHONE, CoroutineScope(Dispatchers.Unconfined), send = { _, _, _ -> true })
    private val device = KeyPair.generate()
    private val deviceId = device.publicKey.toHex()
    private val secret = Crypto.randomBytes(16)
    private val code = PairCode(device.publicKey, secret, emptyList(), "Handy B")
    private val data = Crypto.randomBytes(300_000)
    private val fast = PairTimeouts(info = 1_000, confirm = 2_000, stall = 2_000, resend = 200, stage = 2_000, finish = 1_000)

    /** Was das neue Gerät erlebt. */
    private class SecondarySide {
        val received = ByteArrayOutputStream()
        var finalized: VerifiedDeviceList? = null
        var discarded = false
        var confirmAnswer = true
        var shownSize = 0L
        var shownAccount = ""
    }

    private inner class Run(
        val confirmPrimary: Boolean = true,
        val side: SecondarySide = SecondarySide(),
        /** Datenstücke unterwegs verlieren (einmal je Offset). */
        val dropData: (Long) -> Boolean = { false },
        /** Nach so vielen Datenstücken bricht die Verbindung zum Hauptgerät ab. */
        val disconnectAfter: Int = -1,
        val primarySecret: ByteArray = secret,
        val tamperList: Boolean = false,
    ) {
        lateinit var primary: PairingPrimary
        lateinit var secondary: PairingSecondary
        private val dropped = HashSet<Long>()
        private var chunks = 0

        fun build() {
            // Gültig vom Konto signiert, aber ohne das neue Gerät – für eine manipulierte LIST.
            val before = lists.own!!.signed
            val toSecondary = object : PairLink {
                override fun send(message: PairMessage): Boolean {
                    val m = if (tamperList && message.t == PairProtocol.Type.LIST) message.copy(listBody = before.body, listSig = before.sig) else message
                    secondary.deliver(PairEvent.Message(accountId, m))
                    return true
                }

                override fun sendData(offset: Long, bytes: ByteArray, length: Int): Boolean {
                    chunks++
                    if (disconnectAfter in 0 until chunks) {
                        primary.deliver(PairEvent.Down(deviceId))
                        return true
                    }
                    if (dropData(offset) && dropped.add(offset)) return true
                    secondary.deliver(PairEvent.Data(accountId, offset, bytes.copyOf(length)))
                    return true
                }
            }
            val toPrimary = object : PairLink {
                override fun send(message: PairMessage): Boolean {
                    primary.deliver(PairEvent.Message(deviceId, message))
                    return true
                }

                override fun sendData(offset: Long, bytes: ByteArray, length: Int) = false
            }
            primary = PairingPrimary(
                code = code.copy(secret = primarySecret),
                link = toSecondary,
                account = account.publicKey,
                primary = account.publicKey,
                accountName = "Anna",
                currentList = lists.own!!.signed,
                timeouts = fast,
                hooks = object : PairingPrimary.Hooks {
                    override suspend fun precheck(kind: Int, proof: ByteArray) = lists.refusal(deviceId, kind, proof)
                    override suspend fun confirm(name: String, kind: Int) = confirmPrimary
                    override suspend fun prepare(): PairArchive = MemoryArchive(data)
                    override suspend fun sign(kind: Int, proof: ByteArray) = lists.addDevice(deviceId, kind, proof)
                },
            )
            secondary = PairingSecondary(
                code = code,
                devicePrivateKey = device.privateKey,
                linkTo = { toPrimary },
                timeouts = fast,
                hooks = object : PairingSecondary.Hooks {
                    override suspend fun confirm(accountName: String, account: String, size: Long): Boolean {
                        side.shownAccount = accountName
                        side.shownSize = size
                        return side.confirmAnswer
                    }

                    override fun openSink(): PairSink = object : PairSink {
                        override fun write(bytes: ByteArray, offset: Int, length: Int) = side.received.write(bytes, offset, length)
                        override fun close() = Unit
                    }

                    override suspend fun stage(account: String): Int? = if (side.received.toByteArray().contentEquals(data)) null else PairProtocol.Reason.FAILED
                    override suspend fun finalize(list: VerifiedDeviceList): Int? {
                        side.finalized = list
                        return null
                    }

                    override fun discard() {
                        side.discarded = true
                    }
                },
            )
        }

        fun go(): Pair<PairingPrimary.State, PairingSecondary.State> = runBlocking {
            build()
            withTimeout(10_000) {
                val s = async(Dispatchers.Default) { secondary.run() }
                val p = async(Dispatchers.Default) { primary.run() }
                p.await() to s.await()
            }
        }
    }

    private class MemoryArchive(private val bytes: ByteArray) : PairArchive {
        override val size = bytes.size.toLong()
        override fun read(offset: Long, buffer: ByteArray): Int {
            val n = minOf(buffer.size.toLong(), size - offset).toInt()
            System.arraycopy(bytes, offset.toInt(), buffer, 0, n)
            return n
        }

        override fun close() = Unit
    }

    private fun ensureOwn() = runBlocking { lists.ensureOwn() }

    @Test
    fun pairingTransfersTheDataAndAddsTheDeviceWithItsProof() {
        ensureOwn()
        val run = Run()
        val (p, s) = run.go()
        assertTrue("$p", p is PairingPrimary.State.Done)
        assertTrue("$s", s is PairingSecondary.State.Done)
        assertEquals("Handy B", (p as PairingPrimary.State.Done).name)
        assertTrue(p.confirmed)
        assertArrayEquals(data, run.side.received.toByteArray())
        assertEquals(data.size.toLong(), run.side.shownSize)
        assertEquals("Anna", run.side.shownAccount)
        // Die neue Liste: Version 2, das Gerät mit eigener Zustimmung, nicht Hauptgerät – und das neue Gerät hat sie.
        assertEquals(2L, lists.ownVersion())
        val finalized = run.side.finalized!!
        assertEquals(2L, finalized.version)
        assertTrue(finalized.devices.any { it.key == deviceId && !it.primary })
        assertFalse(run.side.discarded)
    }

    @Test
    fun primaryDeclines() {
        ensureOwn()
        val run = Run(confirmPrimary = false)
        val (p, s) = run.go()
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.DECLINED, false), p)
        assertEquals(PairingSecondary.State.Failed(PairProtocol.Reason.DECLINED, true), s)
        assertEquals(1L, lists.ownVersion())
        assertTrue(run.side.discarded)
    }

    @Test
    fun newDeviceDeclinesAndTheKeyStaysUsable() {
        ensureOwn()
        val first = Run(side = SecondarySide().apply { confirmAnswer = false })
        val (p, s) = first.go()
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.DECLINED, true), p)
        assertEquals(PairingSecondary.State.Failed(PairProtocol.Reason.DECLINED, false), s)
        assertEquals(1L, lists.ownVersion())
        // Nichts verbraucht: der nächste Versuch mit demselben Schlüssel gelingt.
        val (p2, s2) = Run().go()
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
        val (p, s) = Run().go()
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.LIMIT, false), p)
        assertEquals(PairingSecondary.State.Failed(PairProtocol.Reason.LIMIT, true), s)
    }

    @Test
    fun aRemovedKeyCannotComeBack() {
        ensureOwn()
        assertTrue(Run().go().first is PairingPrimary.State.Done)
        runBlocking { lists.removeDevice(deviceId) }
        val (p, s) = Run().go()
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.REVOKED, false), p)
        assertEquals(PairingSecondary.State.Failed(PairProtocol.Reason.REVOKED, true), s)
    }

    @Test
    fun withoutTheSecretTheNewDeviceDoesNotAnswer() {
        ensureOwn()
        val run = Run(primarySecret = Crypto.randomBytes(16))
        val (p, _) = runBlocking {
            run.build()
            withTimeout(10_000) {
                val s = async(Dispatchers.Default) { run.secondary.run() }
                val p = run.primary.run()
                // Das neue Gerät wartet weiter auf das richtige Hauptgerät – bis es jemand abbricht.
                run.secondary.cancel()
                p to s.await()
            }
        }
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.TIMEOUT, false), p)
        assertEquals(1L, lists.ownVersion())
    }

    @Test
    fun lostChunksAreSentAgain() {
        ensureOwn()
        val run = Run(dropData = { it % (PairProtocol.DATA_CHUNK * 3L) == PairProtocol.DATA_CHUNK.toLong() })
        val (p, s) = run.go()
        assertTrue("$p", p is PairingPrimary.State.Done)
        assertTrue("$s", s is PairingSecondary.State.Done)
        assertArrayEquals(data, run.side.received.toByteArray())
    }

    @Test
    fun anAbortedTransferCanBeRetried() {
        ensureOwn()
        val (p, s) = Run(disconnectAfter = 3).go()
        assertEquals(PairingPrimary.State.Failed(PairProtocol.Reason.DISCONNECTED, false), p)
        assertTrue("$s", s is PairingSecondary.State.Failed)
        // Die Liste änderte sich nicht (erst nach STAGED) – derselbe Schlüssel geht beim nächsten Versuch.
        assertEquals(1L, lists.ownVersion())
        val retry = Run()
        val (p2, s2) = retry.go()
        assertTrue(p2 is PairingPrimary.State.Done)
        assertTrue(s2 is PairingSecondary.State.Done)
        assertEquals(2L, lists.ownVersion())
        assertArrayEquals(data, retry.side.received.toByteArray())
    }

    @Test
    fun aListWithoutTheNewDeviceIsRefused() {
        ensureOwn()
        val run = Run(tamperList = true)
        val (_, s) = run.go()
        assertEquals(PairingSecondary.State.Failed(PairProtocol.Reason.BAD_LIST, false), s)
        assertTrue(run.side.discarded)
    }
}
