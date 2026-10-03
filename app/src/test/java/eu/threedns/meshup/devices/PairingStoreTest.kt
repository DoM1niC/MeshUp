package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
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

/**
 * Ablage des Teilstands (Phase 5a): versiegelt, an Konto, Hauptgerät, Schnappschuss und Prüfsummen gebunden; nur
 * geprüfte Blöcke zählen; veraltetes verschwindet.
 */
class PairingStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var now = 1_000_000_000L

    /** Versiegeln wie mit dem Keystore: hier nur umgedreht, damit nichts im Klartext liegt. */
    private val seal: (ByteArray) -> ByteArray = { bytes -> bytes.map { (it.toInt() xor 0x5a).toByte() }.toByteArray() }
    private val dir: File by lazy { tmp.newFolder() }
    private val store by lazy { PairingStore(dir, seal, seal, clock = { now }) }

    private val account = KeyPair.generate().publicKey.toHex()
    private val primary = account
    private val code = PairCode(KeyPair.generate().publicKey, Crypto.randomBytes(16), listOf("10.0.2.15:4000"), "Pixel", 1)
    private val block = PairProtocol.MIN_BLOCK
    private val data = Crypto.randomBytes(2 * block + 5000)

    private fun offer(bytes: ByteArray = data, snapshot: ByteArray = Crypto.randomBytes(16), content: PairContent = PairContent.PREVIEWS): PairOffer {
        val blocks = PairBlocks.of(bytes.size.toLong()) { offset, buffer, count ->
            val n = minOf(count.toLong(), bytes.size - offset).toInt()
            System.arraycopy(bytes, offset.toInt(), buffer, 0, n)
            n
        }
        return PairOffer(bytes.size.toLong(), snapshot, now, blocks, content)
    }

    private fun receive(sink: PairSink, from: Int, to: Int, bytes: ByteArray = data) {
        var at = from
        while (at < to) {
            val n = minOf(PairProtocol.DATA_CHUNK, to - at)
            sink.write(bytes, at, n)
            at += n
            if (at % block == 0) sink.commit(at.toLong())
        }
    }

    @Test
    fun theSenderKeepsFileSnapshotAndCode() {
        dir.mkdirs()
        store.outFile.writeBytes(data)
        val snapshot = Crypto.randomBytes(16)
        val meta = store.describeOutgoing(code, account, now, PairContent.FULL, snapshot)
        store.saveOutgoing(meta)
        val read = store.outgoing()!!
        assertEquals(meta, read)
        // Mit dem gespeicherten Code geht es nach einem Neustart ohne neuen Scan weiter.
        val again = read.code()!!
        assertEquals(code.deviceKey, again.deviceKey)
        assertArrayEquals(code.secret, again.secret)
        assertEquals(code.addresses, again.addresses)
        assertEquals(code.name, again.name)
        assertEquals(code.kind, again.kind)
        val archive = store.archive(read)
        assertEquals(data.size.toLong(), archive.size)
        assertArrayEquals(snapshot, archive.snapshot)
        assertEquals(PairContent.FULL, archive.content)
        assertEquals(3, archive.blocks.count)
        val buffer = ByteArray(PairProtocol.DATA_CHUNK)
        assertEquals(PairProtocol.DATA_CHUNK, archive.read(block.toLong(), buffer))
        assertArrayEquals(data.copyOfRange(block, block + PairProtocol.DATA_CHUNK), buffer)
        archive.close()
        // Die Angaben liegen nicht im Klartext (auch nicht das Geheimnis des Codes).
        val raw = File(dir, "out.state").readBytes().decodeToString()
        assertFalse(raw.contains(code.secret.toHex()))
        assertFalse(raw.contains("snapshot"))
    }

    @Test
    fun anOldOrIncompleteFileIsNotOfferedAgain() {
        dir.mkdirs()
        store.outFile.writeBytes(data)
        store.saveOutgoing(store.describeOutgoing(code, account, now, PairContent.PREVIEWS, Crypto.randomBytes(16)))
        assertNotNull(store.outgoing())
        now += PairProtocol.RESUME_MAX_AGE_MS + 1
        assertNull(store.outgoing())
        store.cleanup()
        assertFalse(store.outFile.exists())
        // Datei kürzer als angegeben (beschädigt): auch nicht.
        now -= PairProtocol.RESUME_MAX_AGE_MS + 1
        store.outFile.writeBytes(data)
        store.saveOutgoing(store.describeOutgoing(code, account, now, PairContent.PREVIEWS, Crypto.randomBytes(16)))
        store.outFile.writeBytes(data.copyOf(100))
        assertNull(store.outgoing())
    }

    @Test
    fun theReceiverResumesAfterTheLastCheckedBlock() {
        val offer = offer()
        val first = store.openSink(account, primary, "Anna", offer, code.secret)
        assertEquals(0L, first.start)
        // Gut anderthalb Blöcke, dann Abbruch.
        receive(first, 0, block + block / 2)
        first.close()
        // INFO nennt Schnappschuss und ungefähr, was da ist (ganze Blöcke) – nur für dasselbe Konto und Hauptgerät.
        val partial = store.partial(account, primary)!!
        assertArrayEquals(offer.snapshot, partial.snapshot)
        assertEquals(block.toLong(), partial.have)
        assertNull(store.partial(account, KeyPair.generate().publicKey.toHex()))
        // Derselbe Schnappschuss: weiter hinter dem ersten Block (der halbe zweite zählt nicht).
        val second = store.openSink(account, primary, "Anna", offer, code.secret)
        assertEquals(block.toLong(), second.start)
        receive(second, block, data.size)
        second.close()
        assertArrayEquals(data, store.inFile.readBytes())
        // Das Geheimnis des gezeigten Codes bleibt – nach einem Neustart erscheint derselbe Code.
        assertEquals(code.secret.toHex(), store.incoming()!!.secret)
        assertEquals("Anna", store.incoming()!!.accountName)
    }

    @Test
    fun aDamagedPartIsFetchedAgainFromTheBrokenBlock() {
        val offer = offer()
        val sink = store.openSink(account, primary, "Anna", offer, code.secret)
        receive(sink, 0, data.size)
        sink.close()
        // Ein Byte im zweiten Block kaputt (Speicher, Abbruch beim Schreiben): ab dort neu.
        val bytes = store.inFile.readBytes().also { it[block + 10] = (it[block + 10] + 1).toByte() }
        store.inFile.writeBytes(bytes)
        val again = store.openSink(account, primary, "Anna", offer, code.secret)
        assertEquals(block.toLong(), again.start)
        again.close()
        assertEquals(block.toLong(), store.inFile.length())
    }

    @Test
    fun anotherSnapshotStartsANewPart() {
        val sink = store.openSink(account, primary, "Anna", offer(), code.secret)
        receive(sink, 0, 2 * block)
        sink.close()
        // Neuer Schnappschuss (veraltet, andere Auswahl …): Der alte Teil wird verworfen.
        val fresh = offer(Crypto.randomBytes(data.size), content = PairContent.FULL)
        val next = store.openSink(account, primary, "Anna", fresh, code.secret)
        assertEquals(0L, next.start)
        next.close()
        assertEquals(0L, store.inFile.length())
        assertEquals(fresh.snapshot!!.toHex(), store.incoming()!!.snapshot)
        assertEquals(PairContent.FULL.wire, store.incoming()!!.content)
    }

    @Test
    fun aRewoundBlockIsCutOff() {
        val sink = store.openSink(account, primary, "Anna", offer(), code.secret)
        receive(sink, 0, block + 1000)
        sink.rewind(block.toLong())
        sink.close()
        assertEquals(block.toLong(), store.inFile.length())
    }

    @Test
    fun withoutSnapshotNothingIsKeptForLater() {
        // Hauptgerät mit Phase 2: kein Schnappschuss, keine Prüfsummen – empfangen ja, fortsetzen nein.
        val legacy = PairOffer(data.size.toLong(), null, 0, null, PairContent.PREVIEWS)
        val sink = store.openSink(account, primary, "Anna", legacy, code.secret)
        assertEquals(0L, sink.start)
        receive(sink, 0, data.size)
        sink.close()
        assertNull(store.incoming())
        assertNull(store.partial(account, primary))
        assertTrue(store.inFile.length() == data.size.toLong())
    }

    @Test
    fun anOldPartIsCleanedUp() {
        val sink = store.openSink(account, primary, "Anna", offer(), code.secret)
        receive(sink, 0, block)
        sink.close()
        assertNotNull(store.incoming())
        now += PairProtocol.RESUME_MAX_AGE_MS + 1
        assertNull(store.incoming())
        store.cleanup()
        assertFalse(store.inFile.exists())
    }
}
