package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Nachladen von Fotos und Sprachnachrichten in voller Größe (Phase 5a, Teil 4): Zweitgerät und Hauptgerät über eine
 * Verbindung im Speicher – mit Datei, ohne passende Dateien, nur über den Mesh-Node, höchstens eine Runde je FETCH.
 */
class MediaFetchTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val fast = PairTimeouts(info = 1_000, confirm = 2_000, stall = 3_000, resend = 1_000, stage = 2_000, finish = 1_000, direct = 600)
    private val primaryKey = "a".repeat(64)
    private val deviceKey = "b".repeat(64)

    private inner class Run(
        /** Das Hauptgerät hat die Dateien (null = nichts davon). */
        val data: ByteArray? = Crypto.randomBytes(PairProtocol.MIN_BLOCK + 70_000),
        val fetchDirect: Boolean = true,
        val serveDirect: Boolean = true,
        val ids: List<String> = listOf("m1", "m2", "m3"),
    ) {
        val store = PairingStore(tmp.newFolder(), { it }, { it })
        val serveFile = File(tmp.newFolder(), "out.meshup")
        val fetchFile = File(tmp.newFolder(), "in.meshup")
        var requested: List<String> = emptyList()
        var applied: ByteArray? = null
        var opened = false
        var discarded = false
        lateinit var fetch: MediaFetch
        lateinit var serve: MediaServe

        @Volatile
        var started = false

        private val toPrimary = object : PairLink {
            override val direct get() = fetchDirect

            override fun send(message: PairMessage): Boolean {
                // Das Hauptgerät beginnt mit dem FETCH (wie PairingManager.serve); alles Weitere geht an diesen Dienst.
                if (message.t == PairProtocol.Type.FETCH) {
                    serve = MediaServe(deviceKey, toDevice, message, serveHooks, fast)
                    started = true
                } else if (this@Run::serve.isInitialized) {
                    serve.deliver(PairEvent.Message(deviceKey, message))
                }
                return true
            }

            override fun sendData(offset: Long, bytes: ByteArray, length: Int) = false
        }

        private val toDevice = object : PairLink {
            override val direct get() = serveDirect

            override fun send(message: PairMessage): Boolean {
                fetch.deliver(PairEvent.Message(primaryKey, message))
                return true
            }

            override fun sendData(offset: Long, bytes: ByteArray, length: Int): Boolean {
                fetch.deliver(PairEvent.Data(primaryKey, offset, bytes.copyOf(length)))
                return true
            }
        }

        private val serveHooks = object : MediaServe.Hooks {
            override suspend fun prepare(ids: List<String>): PairArchive? {
                requested = ids
                val bytes = data ?: return null
                serveFile.writeBytes(bytes)
                return store.oneOff(serveFile, PairContent.FULL)
            }

            override fun release(archive: PairArchive) {
                archive.close()
                serveFile.delete()
            }
        }

        fun go(): Pair<MediaFetch.State, MediaServe.State?> = runBlocking {
            fetch = MediaFetch(
                primaryKey,
                toPrimary,
                ids,
                hooks = object : MediaFetch.Hooks {
                    override fun openSink(offer: PairOffer): PairSink {
                        opened = true
                        return store.oneOffSink(fetchFile)
                    }

                    override suspend fun apply(): Int {
                        applied = fetchFile.readBytes()
                        return ids.size
                    }

                    override fun discard() {
                        discarded = true
                        fetchFile.delete()
                    }
                },
                timeouts = fast,
            )
            withTimeout(10_000) {
                val f = async(Dispatchers.Default) { fetch.run() }
                // Der Dienst am Hauptgerät startet erst mit dem FETCH.
                while (!started && f.isActive) delay(5)
                val s = if (started) async(Dispatchers.Default) { serve.run() } else null
                f.await() to s?.await()
            }
        }
    }

    @Test
    fun photosAndVoiceComeInFullSize() {
        val run = Run()
        val (f, s) = run.go()
        assertEquals(MediaFetch.State.Done(3), f)
        assertTrue("$s", s is MediaServe.State.Done)
        assertEquals(listOf("m1", "m2", "m3"), run.requested)
        assertArrayEquals(run.data, run.applied)
        // Die Datei der Runde ist danach auf beiden Seiten weg.
        assertTrue(run.discarded)
        assertFalse(run.fetchFile.exists())
        assertFalse(run.serveFile.exists())
    }

    @Test
    fun nothingThereEndsWithoutATransfer() {
        val run = Run(data = null)
        val (f, s) = run.go()
        assertEquals(MediaFetch.State.Done(0), f)
        assertEquals(MediaServe.State.Done(0), s)
        assertFalse(run.opened)
    }

    @Test
    fun neverOverTheMeshNode() {
        // Das Zweitgerät fragt über den Mesh-Node gar nicht erst an …
        val (f, _) = Run(fetchDirect = false).go()
        assertEquals(MediaFetch.State.Failed(PairProtocol.Reason.RELAY_ONLY, false), f)
        // … und das Hauptgerät liefert über den Mesh-Node nicht.
        val (f2, s2) = Run(serveDirect = false).go()
        assertEquals(MediaFetch.State.Failed(PairProtocol.Reason.RELAY_ONLY, true), f2)
        assertEquals(MediaServe.State.Failed(PairProtocol.Reason.RELAY_ONLY, false), s2)
    }

    @Test
    fun oneRoundHasAtMostTheLimit() {
        val run = Run(ids = (1..250).map { "m$it" })
        val (f, _) = run.go()
        assertTrue("$f", f is MediaFetch.State.Done)
        assertEquals(PairProtocol.FETCH_MAX, run.requested.size)
    }
}
