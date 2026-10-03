package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.LocalIdentity
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
import java.util.Collections

/**
 * Hauptgerät übertragen (Mehrgeräte Phase 8) über eine Verbindung im Speicher, mit echter Ablage beider Seiten
 * ([HandoverStore]) und echten Gerätelisten: Erfolg, Ablehnung, nicht direkt verbunden, falscher Schlüssel – und ein
 * Abbruch in jedem Schritt (vorbereitet, übertragen, bestätigt), danach das Klären beim nächsten Verbinden. Nach jedem
 * Fall gibt es genau ein Hauptgerät.
 */
class HandoverSessionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val account = KeyPair.generate()
    private val accountId = account.publicKey.toHex()
    private val n = KeyPair.generate()
    private val nId = n.publicKey.toHex()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val fast = PairTimeouts(info = 1_500, confirm = 2_000, finish = 1_500)
    private val hStore = MemoryDeviceListStore()
    private val nStore = MemoryDeviceListStore()
    private val h = DeviceLists(hStore, LocalIdentity.primary(account), DeviceKind.PHONE, scope, send = { _, _, _ -> true })
    private val nLists = DeviceLists(nStore, LocalIdentity.secondary(account.publicKey, n), DeviceKind.TABLET, scope, send = { _, _, _ -> true })

    /** Ein Gerät, gekoppelt als Zweitgerät (Tablet). */
    private fun paired() = runBlocking {
        h.ensureOwn()
        val change = h.addDevice(nId, DeviceKind.TABLET, DeviceListCodec.proof(n.privateKey, account.publicKey)) as DeviceLists.Change.Done
        assertTrue(nLists.adoptOwn(change.list.signed))
    }

    /** Bisheriges Hauptgerät: Ablage wie in der App (ohne Keystore). */
    private inner class OldSide(val id: ByteArray = Crypto.randomBytes(Handover.ID_SIZE)) {
        val files = HandoverStore(tmp.newFolder(), { it }, { it })
        var fresh: KeyPair? = null

        fun hooks() = object : HandoverPrimary.Hooks {
            override suspend fun prepare(): HandoverPrimary.Prepared {
                val k = KeyPair.generate()
                fresh = k
                val list = h.transferList(nId, k.publicKey, DeviceListCodec.proof(k.privateKey, account.publicKey))!!
                files.saveOutgoing(
                    HandoverStore.Outgoing(
                        id.toHex(), accountId, nId, "Tablet", Handover.OldPhase.PENDING, list.signed.body.toHex(), list.signed.sig.toHex(),
                        list.version, k.publicKey.toHex(), files.sealKey(k.privateKey), at = 1,
                    ),
                )
                return HandoverPrimary.Prepared(list.signed, account.privateKey.copyOf(), extra = null, push = "push-h")
            }

            override suspend fun commit(push: String?) {
                val o = files.outgoing()!!
                files.saveOutgoing(o.copy(phase = Handover.OldPhase.COMMITTED, push = push))
            }

            override suspend fun abort(forget: Boolean) {
                val o = files.outgoing() ?: return
                if (forget) files.dropOutgoing() else files.saveOutgoing(o.copy(phase = Handover.OldPhase.ABORTED))
            }
        }
    }

    /** Zielgerät: Rückfrage, Ablage der Kopie. */
    private inner class NewSide {
        val files = HandoverStore(tmp.newFolder(), { it }, { it })
        var confirm = true
        var confirmDelay = 0L
        var stageDelay = 0L

        fun hooks(id: ByteArray) = object : HandoverTarget.Hooks {
            override suspend fun confirm(): Boolean {
                if (confirmDelay > 0) delay(confirmDelay)
                return confirm
            }
            override fun ownVersion() = nLists.ownVersion()

            override suspend fun stage(accountKey: KeyPair, list: VerifiedDeviceList, newKey: String, extra: String?, push: String?): Int? {
                if (stageDelay > 0) delay(stageDelay)
                files.saveIncoming(
                    HandoverStore.Incoming(
                        id.toHex(), accountId, "Pixel", newKey, nId, list.signed.body.toHex(), list.signed.sig.toHex(), list.version,
                        files.sealKey(accountKey.privateKey), extra, push, at = 1,
                    ),
                )
                return null
            }

            override fun push() = "push-n"

            override suspend fun commit() {
                files.saveIncoming(files.incoming()!!.copy(committed = true))
            }

            override suspend fun discard() {
                files.dropIncoming()
            }
        }
    }

    /** Wie auf der Leitung: kodiert und wieder gelesen (eine Kopie, wie sie beim Gegenüber ankommt). */
    private fun wire(m: PairMessage): PairMessage = PairProtocol.decode(PairProtocol.encode(m))!!

    /** Verbindung im Speicher: Bei einem Nachrichtentyp [cutOn] reißt sie ab (die Nachricht geht verloren). */
    private inner class Wire(val cutOn: Int = -1, var direct: Boolean = true, val tamperKey: Boolean = false) {
        lateinit var old: HandoverPrimary
        lateinit var new: HandoverTarget
        val sent: MutableList<Int> = Collections.synchronizedList(ArrayList())

        @Volatile
        var down = false

        private fun cut() {
            down = true
            old.deliver(PairEvent.Down(nId))
            new.deliver(PairEvent.Down(accountId))
        }

        val toNew = object : PairLink {
            override val direct: Boolean get() = this@Wire.direct

            override fun send(message: PairMessage): Boolean {
                if (down) return false
                sent += message.t
                if (message.t == cutOn) {
                    cut()
                    return true
                }
                // Das Angebot nimmt in der App HandoverManager an und startet damit das Ziel – hier läuft es schon.
                if (message.t == PairProtocol.Type.HANDOVER_OFFER) return true
                val m = if (tamperKey && message.t == PairProtocol.Type.HANDOVER_KEY) message.copy(key = KeyPair.generate().privateKey) else message
                new.deliver(PairEvent.Message(accountId, wire(m)))
                return true
            }

            override fun sendData(offset: Long, bytes: ByteArray, length: Int) = false
        }

        val toOld = object : PairLink {
            override val direct: Boolean get() = this@Wire.direct

            override fun send(message: PairMessage): Boolean {
                if (down) return false
                sent += message.t
                if (message.t == cutOn) {
                    cut()
                    return true
                }
                old.deliver(PairEvent.Message(nId, wire(message)))
                return true
            }

            override fun sendData(offset: Long, bytes: ByteArray, length: Int) = false
        }
    }

    private val old by lazy { OldSide() }
    private val new by lazy { NewSide() }

    /** Beide Seiten bis zum Ende; [onRunning] läuft nebenher (etwa „Abbrechen“ drücken). */
    private fun go(w: Wire = Wire(), onRunning: suspend (HandoverPrimary) -> Unit = {}): Pair<HandoverPrimary.State, HandoverTarget.State> = runBlocking {
        w.old = HandoverPrimary(old.id, nId, w.toNew, h.own!!.signed, "Anna", old.hooks(), fast)
        w.new = HandoverTarget(old.id, accountId, accountId, nId, h.own!!, w.toOld, new.hooks(old.id), fast)
        withTimeout(15_000) {
            val target = async(Dispatchers.Default) { w.new.run() }
            val primary = async(Dispatchers.Default) { w.old.run() }
            val side = async(Dispatchers.Default) { onRunning(w.old) }
            val result = primary.await() to target.await()
            side.cancel()
            result
        }
    }

    /** Wer nach dem nächsten Start Hauptgerät ist: das bisherige, bis es COMMITTED hält; das Ziel, sobald es abgeschlossen hat. */
    private fun primaries(): List<String> = listOfNotNull(
        "alt".takeIf { old.files.outgoing()?.phase != Handover.OldPhase.COMMITTED },
        "neu".takeIf { new.files.incoming()?.committed == true },
    )

    /** Wer den Kontoschlüssel hält (auch als noch nicht bestätigte Kopie) – nie niemand. */
    private fun holders(): List<String> = listOfNotNull(
        "alt".takeIf { old.files.outgoing()?.phase != Handover.OldPhase.COMMITTED },
        "neu".takeIf { new.files.incoming() != null },
    )

    /**
     * Neu verbunden, wie in HandoverManager: Das bisherige Hauptgerät fragt (PENDING), bricht ab (ABORTED) oder meldet DONE;
     * das Ziel fragt mit seiner Kopie. Antworten laufen, bis nichts mehr hin und her geht.
     */
    private fun settle(): Boolean {
        var lost = false
        val queue = ArrayDeque<Pair<Boolean, PairMessage>>()
        old.files.outgoing()?.let { o ->
            val t = when (o.phase) {
                Handover.OldPhase.PENDING -> PairProtocol.Type.HANDOVER_QUERY
                Handover.OldPhase.ABORTED -> PairProtocol.Type.HANDOVER_ABORT
                Handover.OldPhase.COMMITTED -> PairProtocol.Type.HANDOVER_DONE
            }
            queue += true to PairMessage(t, sid = o.id.hexToBytes())
        }
        new.files.incoming()?.takeIf { !it.committed }?.let { queue += false to PairMessage(PairProtocol.Type.HANDOVER_QUERY, sid = it.id.hexToBytes()) }
        var rounds = 0
        while (queue.isNotEmpty()) {
            assertTrue("Klären hört nicht auf", rounds++ < 20)
            val (toNew, m) = queue.removeFirst()
            val sid = m.sid!!
            if (toNew) {
                val i = new.files.incoming()
                when (Handover.newReply(i != null && !i.committed, i?.id == sid.toHex(), m.t)) {
                    Handover.Reply.COMMIT -> new.files.saveIncoming(i!!.copy(committed = true))
                    Handover.Reply.DISCARD_AND_ABORT -> {
                        new.files.dropIncoming()
                        queue += false to PairMessage(PairProtocol.Type.HANDOVER_ABORT, sid = sid)
                    }
                    Handover.Reply.STAGED -> queue += false to PairMessage(PairProtocol.Type.HANDOVER_STAGED, sid = sid, push = "push-n")
                    Handover.Reply.ABORT -> queue += false to PairMessage(PairProtocol.Type.HANDOVER_ABORT, sid = sid)
                    else -> Unit
                }
            } else {
                val o = old.files.outgoing()
                when (Handover.oldReply(o?.phase, o?.id == sid.toHex(), m.t)) {
                    Handover.Reply.COMMIT_AND_DONE -> {
                        old.files.saveOutgoing(o!!.copy(phase = Handover.OldPhase.COMMITTED, push = m.push))
                        queue += true to PairMessage(PairProtocol.Type.HANDOVER_DONE, sid = sid)
                    }
                    Handover.Reply.DONE -> queue += true to PairMessage(PairProtocol.Type.HANDOVER_DONE, sid = sid)
                    Handover.Reply.ABORT -> queue += true to PairMessage(PairProtocol.Type.HANDOVER_ABORT, sid = sid)
                    Handover.Reply.FORGET -> old.files.dropOutgoing()
                    Handover.Reply.LOST -> lost = true
                    else -> Unit
                }
            }
        }
        return lost
    }

    /** Rollenwechsel beim Start, aufgezeichnet. */
    private class Roles : RoleFiles {
        var primary: ByteArray? = null
        var secondary: Pair<ByteArray, ByteArray>? = null
        override fun switchToPrimary(sealedAccount: ByteArray) {
            primary = sealedAccount
        }

        override fun switchToSecondary(account: ByteArray, sealedDevice: ByteArray) {
            secondary = account to sealedDevice
        }
    }

    @Test
    fun handingOverMakesTheTargetPrimaryAndTheOldOneASecondary() = runBlocking {
        paired()
        val (p, t) = go()
        assertEquals(HandoverPrimary.State.Done(confirmed = true), p)
        assertEquals(HandoverTarget.State.Done, t)
        assertEquals(listOf("neu"), primaries())
        val o = old.files.outgoing()!!
        assertEquals("push-n", o.push)
        // Beim nächsten Start: Das Ziel wird Hauptgerät mit A …
        val nRoles = Roles()
        assertTrue(new.files.applyIdentity(nRoles))
        assertArrayEquals(account.privateKey, nRoles.primary)
        // … das bisherige Zweitgerät mit dem frischen Schlüssel, ohne A.
        val hRoles = Roles()
        assertTrue(old.files.applyIdentity(hRoles))
        assertArrayEquals(account.publicKey, hRoles.secondary!!.first)
        assertArrayEquals(old.fresh!!.privateKey, hRoles.secondary!!.second)
        assertNull(hRoles.primary)
        // Ein zweiter Start wechselt nichts mehr.
        assertFalse(new.files.applyIdentity(Roles()))
        assertFalse(old.files.applyIdentity(Roles()))

        // Nach dem Neustart: Ziel als Hauptgerät (D0 = A) übernimmt die neue Liste und ist darin Hauptgerät (Tablet).
        val newPrimary = DeviceLists(nStore, LocalIdentity.primary(account), DeviceKind.TABLET, scope, send = { _, _, _ -> true })
        newPrimary.load()
        newPrimary.ensureOwn()
        assertTrue(newPrimary.adoptOwn(new.files.incoming()!!.list()))
        assertEquals(3L, newPrimary.ownVersion())
        assertEquals(DeviceKind.TABLET, newPrimary.ownDevices().single { it.primary }.kind)
        assertTrue(newPrimary.isRevokedDevice(nId))
        // Das bisherige Hauptgerät als Zweitgerät mit dem frischen Schlüssel – nicht „entfernt“.
        val oldSecondary = DeviceLists(hStore, LocalIdentity.secondary(account.publicKey, old.fresh!!), DeviceKind.PHONE, scope, send = { _, _, _ -> true })
        oldSecondary.load()
        assertTrue(oldSecondary.adoptOwn(o.list()))
        assertFalse(oldSecondary.removed.value)
        assertEquals(accountId, oldSecondary.primaryDevice())
        assertTrue(oldSecondary.otherOwnDevices().contains(accountId))
    }

    @Test
    fun declinedOnTheTargetNothingChanges() = runBlocking {
        paired()
        new.confirm = false
        val (p, t) = go()
        assertEquals(HandoverPrimary.State.Failed(PairProtocol.Reason.DECLINED, fromPeer = true), p)
        assertTrue(t is HandoverTarget.State.Failed)
        assertNull(old.files.outgoing())
        assertNull(new.files.incoming())
        assertEquals(listOf("alt"), primaries())
    }

    @Test
    fun onlyOverADirectConnection() = runBlocking {
        paired()
        val w = Wire(direct = false)
        val (p, _) = go(w)
        assertEquals(HandoverPrimary.State.Failed(PairProtocol.Reason.RELAY_ONLY, fromPeer = false), p)
        assertFalse(PairProtocol.Type.HANDOVER_KEY in w.sent)
        assertNull(old.files.outgoing())
        assertEquals(listOf("alt"), primaries())
    }

    @Test
    fun aWrongKeyIsRefusedAndTheOldPrimaryStays() = runBlocking {
        paired()
        val (p, t) = go(Wire(tamperKey = true))
        assertEquals(HandoverPrimary.State.Failed(PairProtocol.Reason.BAD_LIST, fromPeer = true), p)
        assertEquals(HandoverTarget.State.Failed(PairProtocol.Reason.BAD_LIST, fromPeer = false), t)
        assertNull(old.files.outgoing())
        assertNull(new.files.incoming())
        assertEquals(listOf("alt"), primaries())
    }

    @Test
    fun cancelledWhileOfferingNothingChanges() = runBlocking {
        paired()
        // Die Rückfrage am Ziel ist noch offen – am Hauptgerät „Abbrechen“.
        new.confirmDelay = 500
        val (p, t) = go { primary ->
            delay(100)
            primary.cancel(keep = false)
        }
        assertEquals(HandoverPrimary.State.Failed(PairProtocol.Reason.CANCELLED, fromPeer = false), p)
        assertEquals(HandoverTarget.State.Failed(PairProtocol.Reason.CANCELLED, fromPeer = true), t)
        assertNull(old.files.outgoing())
        assertNull(new.files.incoming())
        assertEquals(listOf("alt"), primaries())
    }

    @Test
    fun connectionLostBeforeTheKeyNothingChanges() = runBlocking {
        paired()
        val (p, _) = go(Wire(cutOn = PairProtocol.Type.HANDOVER_ACCEPT))
        assertEquals(HandoverPrimary.State.Failed(PairProtocol.Reason.DISCONNECTED, fromPeer = false), p)
        assertNull(old.files.outgoing())
        assertEquals(listOf("alt"), primaries())
    }

    @Test
    fun keyLostOnTheWaySettlesWithTheOldPrimary() = runBlocking {
        paired()
        val (p, t) = go(Wire(cutOn = PairProtocol.Type.HANDOVER_KEY))
        assertEquals(HandoverPrimary.State.Unresolved(PairProtocol.Reason.DISCONNECTED), p)
        assertTrue(t is HandoverTarget.State.Failed)
        // Noch offen: Das bisherige Hauptgerät bleibt es, bis geklärt ist.
        assertEquals(Handover.OldPhase.PENDING, old.files.outgoing()!!.phase)
        assertEquals(listOf("alt"), primaries())
        assertFalse(settle())
        assertNull(old.files.outgoing())
        assertNull(new.files.incoming())
        assertEquals(listOf("alt"), primaries())
    }

    @Test
    fun confirmationLostSettlesWithTheTarget() = runBlocking {
        paired()
        val (p, t) = go(Wire(cutOn = PairProtocol.Type.HANDOVER_STAGED))
        assertEquals(HandoverPrimary.State.Unresolved(PairProtocol.Reason.DISCONNECTED), p)
        assertEquals(HandoverTarget.State.Unresolved, t)
        // Beide halten fest: alt PENDING (noch Hauptgerät), neu STAGED (noch nicht) – weiterhin genau eins.
        assertEquals(listOf("alt"), primaries())
        assertEquals(listOf("alt", "neu"), holders())
        assertFalse(settle())
        assertEquals(Handover.OldPhase.COMMITTED, old.files.outgoing()!!.phase)
        assertEquals(listOf("neu"), primaries())
    }

    @Test
    fun doneLostSettlesWithTheTarget() = runBlocking {
        paired()
        val (p, t) = go(Wire(cutOn = PairProtocol.Type.HANDOVER_DONE))
        assertTrue(p is HandoverPrimary.State.Done)
        assertEquals(HandoverTarget.State.Unresolved, t)
        // Das bisherige ist schon Zweitgerät, das Ziel hält die Kopie und wird es beim nächsten Verbinden (DONE) – oder
        // an der neuen Liste bzw. am frischen Schlüssel des bisherigen; nie zwei, und A ist nie weg.
        assertEquals(emptyList<String>(), primaries())
        assertEquals(listOf("neu"), holders())
        assertFalse(settle())
        assertEquals(listOf("neu"), primaries())
    }

    @Test
    fun cancelledAfterTheKeyWentOutTheTargetDiscardsItsCopy() = runBlocking {
        paired()
        new.stageDelay = 600
        val (p, _) = go { primary ->
            // Warten, bis der Schlüssel unterwegs ist, dann „Abbrechen“.
            while (primary.state.value !is HandoverPrimary.State.Transferring) delay(10)
            primary.cancel(keep = false)
        }
        assertEquals(HandoverPrimary.State.Failed(PairProtocol.Reason.CANCELLED, fromPeer = false), p)
        assertEquals(listOf("alt"), primaries())
        // Was auch immer noch unterwegs war: Klären lässt das Ziel verwerfen, das bisherige bleibt Hauptgerät.
        assertFalse(settle())
        assertNull(new.files.incoming())
        assertNull(old.files.outgoing())
        assertEquals(listOf("alt"), primaries())
    }

    @Test
    fun aStaleQueryNeverMakesTheTargetPrimary() = runBlocking {
        paired()
        // Kein Stand am bisherigen Hauptgerät (etwa nach „vergessen“): Eine Rückfrage des Ziels bekommt ABORT.
        new.files.saveIncoming(
            HandoverStore.Incoming("00".repeat(16), accountId, "", "11".repeat(32), nId, "00", "00", 9, "00", at = 1),
        )
        assertFalse(settle())
        assertNull(new.files.incoming())
        assertEquals(listOf("alt"), primaries())
    }
}
