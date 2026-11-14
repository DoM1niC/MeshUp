package eu.threedns.meshup.devices

import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 5b: zwei eigene Geräte mit dem Lückenfüller ([GapPeer]) über eine simulierte Verbindung – jede Nachricht
 * geht kodiert und wieder dekodiert über den „Draht“. Geprüft: Fehlendes kommt in beide Richtungen, auch Älteres als die
 * 14 Tage eines Umschlags; Zustände gleichen sich nur nach vorn an; eine zweite Runde ändert nichts (idempotent);
 * „für mich gelöscht“ bleibt gelöscht und breitet sich aus; über den Mesh-Node nur Text; Grenzen; Uhren in beide Richtungen;
 * gleichzeitiger Beginn; zu schnelle Runden.
 */
class GapPeerTest {
    private val day = GapRules.DAY_MS
    private var now = 1_800_000_000_000L
    private val me = "c".repeat(64)
    private val anna = "a".repeat(64)
    private val ben = "b".repeat(64)
    private val deviceA = "1".repeat(64)
    private val deviceB = "2".repeat(64)

    /** Ein Gerät im Speicher: Nachrichten wie GapItems, Merkzeichen „für mich gelöscht“, Uhren mit Werten. */
    private inner class Device : GapStore {
        val messages = LinkedHashMap<String, GapItem>()
        val deleted = HashSet<String>()
        val clocks = HashMap<String, Long>()
        val values = HashMap<String, String>()

        /** Nie erhöht: Nachgeliefertes benachrichtigt nicht (im echten Speicher gibt es dafür keinen Weg). */
        var notifications = 0

        fun add(vararg items: GapItem) = items.forEach { messages[it.id] = it }

        override suspend fun entries(from: Long, to: Long) =
            messages.values.filter { it.sentAt in from..to && (it.expiresAt == 0L || it.expiresAt > now) }.map { GapEntry(it.id, it.chat, it.sentAt, GapRules.stateOf(it)) }

        override suspend fun deletedHere(ids: Collection<String>) = ids.filter { it in deleted }.toSet()

        override suspend fun batches(ids: List<String>, full: Boolean, text: Boolean) =
            ids.filter { id -> messages[id]?.let { !full || !text || it.deleted || GapRules.textOnly(it.kind) } == true }.chunked(40)

        override suspend fun items(ids: List<String>, full: Boolean, text: Boolean) =
            ids.mapNotNull { messages[it]?.copy(full = full, media = if (full && !text) messages[it]?.media else null) }

        override suspend fun apply(items: List<GapItem>): List<String> {
            val dropped = mutableListOf<String>()
            for (item in items) {
                if (!GapItems.valid(item, me)) continue
                val local = messages[item.id]
                if (local != null) {
                    messages[item.id] = merge(local, item)
                    continue
                }
                if (!item.full) continue
                if (item.id in deleted) {
                    dropped += item.id
                    continue
                }
                messages[item.id] = item.copy(full = true, timestamp = minOf(item.timestamp, now))
            }
            return dropped
        }

        /** Wie data.OwnGapStore.mergeState: nur nach vorn. */
        private fun merge(local: GapItem, item: GapItem): GapItem {
            var m = local
            if (item.deleted && !m.deleted) m = m.copy(deleted = true, text = null, media = null)
            if (!m.deleted && !item.deleted && item.editedAt > m.editedAt && item.text != null) m = m.copy(text = item.text, editedAt = item.editedAt)
            if (!m.outgoing && item.read) m = m.copy(read = true)
            if (!m.outgoing && item.played) m = m.copy(played = true)
            if (m.viewOnce && m.viewedAt == 0L && item.viewedAt > 0) m = m.copy(viewedAt = item.viewedAt)
            if (m.outgoing && rank(item.status) > rank(m.status)) m = m.copy(status = item.status)
            return m
        }

        private fun rank(status: Int) = when (status) {
            MessageStatus.READ -> 3
            MessageStatus.DELIVERED -> 2
            MessageStatus.SENT -> 1
            else -> 0
        }

        override suspend fun clocks(): Map<String, Long> = HashMap(clocks)

        override suspend fun events(items: Collection<String>) = items.map { "set\n$it\n${clocks[it]}\n${values[it].orEmpty()}".toByteArray() }

        override suspend fun deleteForMe(ids: List<String>) = "delete\n${ids.joinToString(",")}".toByteArray()

        override suspend fun applyEvents(events: List<ByteArray>) {
            for (e in events) {
                val parts = e.decodeToString().split("\n")
                when (parts[0]) {
                    "set" -> {
                        val at = parts[2].toLong()
                        if (LogicalClock.wins(at, clocks[parts[1]])) {
                            clocks[parts[1]] = at
                            values[parts[1]] = parts[3]
                        }
                    }
                    "delete" -> parts[1].split(",").forEach {
                        messages.remove(it)
                        deleted += it
                    }
                }
            }
        }
    }

    /** Draht zwischen zwei Geräten: Was eins sendet, liegt (kodiert) beim anderen, bis [pump] es zustellt. */
    private inner class Wire {
        val toA = ArrayDeque<suspend () -> GapMessage?>()
        val toB = ArrayDeque<suspend () -> GapMessage?>()
        var direct = true
        val sentToB = mutableListOf<GapMessage>()
        val sentToA = mutableListOf<GapMessage>()

        fun linkFor(toPeer: ArrayDeque<suspend () -> GapMessage?>) = object : GapLink {
            override val direct: Boolean get() = this@Wire.direct
            override fun send(build: suspend () -> GapMessage?): Boolean {
                toPeer.addLast(build)
                return true
            }
        }

        val a = Device()
        val b = Device()
        val peerA = GapPeer(deviceB, deviceA, a, linkFor(toB), clock = { now })
        val peerB = GapPeer(deviceA, deviceB, b, linkFor(toA), clock = { now })

        /** Alles zustellen, bis nichts mehr unterwegs ist – jede Nachricht kodiert und dekodiert. */
        fun pump() = runBlocking {
            var guard = 0
            while (toA.isNotEmpty() || toB.isNotEmpty()) {
                check(guard++ < 10_000) { "Endlosschleife" }
                toB.removeFirstOrNull()?.let { build -> wire(build)?.let { sentToB += it; peerB.receive(it) } }
                toA.removeFirstOrNull()?.let { build -> wire(build)?.let { sentToA += it; peerA.receive(it) } }
            }
        }

        private suspend fun wire(build: suspend () -> GapMessage?): GapMessage? {
            val message = build() ?: return null
            val bytes = GapProtocol.encodeFitting(message) ?: return null
            return GapProtocol.decode(bytes)
        }

        fun round(fromA: Boolean = true, text: Boolean = false) {
            runBlocking { if (fromA) peerA.start(text) else peerB.start(text) }
            pump()
        }
    }

    private fun msg(id: String, chat: String = anna, sentAt: Long = now - day, outgoing: Boolean = false, kind: Int = MessageKind.TEXT, text: String? = "Text $id", read: Boolean = true) =
        GapItem(
            id = id,
            chat = chat,
            sender = if (outgoing) me else chat,
            outgoing = outgoing,
            kind = kind,
            timestamp = sentAt + 1_000,
            sentAt = sentAt,
            text = text,
            read = read,
            status = if (outgoing) MessageStatus.SENT else MessageStatus.DELIVERED,
            media = if (kind == MessageKind.IMAGE) ByteArray(50_000) { it.toByte() } else null,
        )

    @Test
    fun missingMessagesComeBothWaysAndASecondRoundChangesNothing() {
        val w = Wire()
        val old = msg("old", sentAt = now - 40 * day)
        w.a.add(msg("1"), msg("2", outgoing = true), msg("3", ben, now - 3 * day), old, msg("photo", kind = MessageKind.IMAGE, text = null))
        w.b.add(msg("1"), msg("6", ben, now - 2 * day, read = false))
        w.round()
        // Beide haben alles – auch die Nachricht, die älter ist als die 14 Tage eines Umschlags.
        assertEquals(setOf("1", "2", "3", "old", "photo", "6"), w.a.messages.keys)
        assertEquals(w.a.messages.keys, w.b.messages.keys)
        // Wie dort: Zeit, gelesen bzw. ungelesen, Inhalt mit Medium.
        assertEquals(old.timestamp, w.b.messages.getValue("old").timestamp)
        assertFalse(w.a.messages.getValue("6").read)
        assertEquals(50_000, w.b.messages.getValue("photo").media?.size)
        assertTrue(w.peerA.stats.delivered > 0)
        assertEquals(1, w.peerA.stats.wanted)
        assertFalse(w.peerA.more)
        assertEquals(0, w.a.notifications + w.b.notifications)

        // Zweite Runde (von B aus, später): Die Tage stimmen überein – nichts wird geliefert, nichts geändert.
        now += GapRules.MIN_ANSWER_MS
        w.sentToA.clear()
        w.sentToB.clear()
        val before = w.b.messages.toMap()
        w.round(fromA = false)
        assertEquals(before, w.b.messages.toMap())
        assertEquals(GapPeer.Stats(), w.peerB.stats)
        val diff = w.sentToB.last { it.t == GapProtocol.Type.DIFF }
        assertTrue(diff.days.orEmpty().isEmpty())
        assertTrue(w.sentToA.none { it.t == GapProtocol.Type.ITEMS })
    }

    @Test
    fun statesConvergeOnlyForward() {
        val w = Wire()
        w.a.add(
            msg("r", read = true).copy(text = "neu", editedAt = now - 100),
            msg("d"),
            msg("own", outgoing = true).copy(status = MessageStatus.DELIVERED),
            msg("v", kind = MessageKind.VOICE, text = null).copy(played = true),
        )
        w.b.add(
            msg("r", read = false).copy(text = "alt", editedAt = now - 500),
            msg("d").copy(deleted = true, text = null),
            msg("own", outgoing = true).copy(status = MessageStatus.READ),
            msg("v", kind = MessageKind.VOICE, text = null),
        )
        w.round()
        for (d in listOf(w.a, w.b)) {
            val r = d.messages.getValue("r")
            assertTrue(r.read)
            assertEquals("neu", r.text)
            assertTrue(d.messages.getValue("d").deleted)
            assertNull(d.messages.getValue("d").text)
            assertEquals(MessageStatus.READ, d.messages.getValue("own").status)
            assertTrue(d.messages.getValue("v").played)
        }
        // Nichts zurückgenommen, nichts doppelt: eine weitere Runde findet keinen Unterschied.
        now += GapRules.MIN_ANSWER_MS
        w.round(fromA = false)
        assertEquals(GapPeer.Stats(), w.peerB.stats)
    }

    @Test
    fun deletedForMeStaysDeletedAndTheOtherDeviceDeletesItToo() {
        // B hat „abc“ für sich gelöscht; A zeigt sie noch (der Abgleich ging verloren). A beginnt.
        val w = Wire()
        w.a.add(msg("abc"), msg("keep"))
        w.b.add(msg("keep"))
        w.b.deleted += "abc"
        w.round()
        assertFalse("abc" in w.b.messages)
        assertFalse("abc" in w.a.messages)
        assertTrue("abc" in w.a.deleted)
        assertEquals(1, w.peerB.stats.dropped)

        // B beginnt: B fehlt „xyz“, aber B hat sie gelöscht – A soll sie löschen, statt dass B sie anfordert.
        val v = Wire()
        v.a.add(msg("xyz"))
        v.b.deleted += "xyz"
        v.round(fromA = false)
        assertFalse("xyz" in v.a.messages)
        assertFalse("xyz" in v.b.messages)
        assertEquals(0, v.peerB.stats.wanted)
    }

    @Test
    fun overTheMeshNodeOnlyTextComesTheRestOnTheNextDirectConnection() {
        val w = Wire()
        w.direct = false
        w.a.add(msg("t"), msg("p", kind = MessageKind.IMAGE, text = null), msg("v", kind = MessageKind.VOICE, text = null))
        w.round(text = true)
        assertEquals(setOf("t"), w.b.messages.keys)
        val summary = w.sentToB.first { it.t == GapProtocol.Type.SUMMARY }
        assertTrue(summary.text)
        assertTrue(now - summary.from <= (GapRules.TEXT_WINDOW_DAYS + 1) * day)
        // Später direkt verbunden: jetzt auch Foto und Sprachnachricht.
        now += GapRules.MIN_ANSWER_MS
        w.direct = true
        w.round()
        assertEquals(setOf("t", "p", "v"), w.b.messages.keys)
    }

    @Test
    fun aRoundIsCappedAndTheNextOneBringsTheRest() {
        val w = Wire()
        val many = (1..GapRules.MAX_ITEMS + 200).map { msg("m$it", sentAt = now - day - it * 1_000L) }
        w.a.add(*many.toTypedArray())
        w.round()
        assertEquals(GapRules.MAX_ITEMS, w.b.messages.size)
        assertTrue(w.peerA.more)
        // Die neuesten zuerst.
        assertTrue("m1" in w.b.messages)
        now += GapRules.MIN_ANSWER_MS
        w.round()
        assertEquals(many.size, w.b.messages.size)
        assertFalse(w.peerA.more)
    }

    @Test
    fun clocksAreComparedInChunksAndTheNewerValueWinsBothWays() {
        val w = Wire()
        // Viele Uhren (mehrere Abschnitte), dazu je eine, bei der das eine bzw. das andere Gerät neuer ist.
        for (i in 0 until GapRules.MAX_CLOCKS * 2 + 10) {
            w.a.clocks["chat:$i:muted"] = 100L + i
            w.a.values["chat:$i:muted"] = "1"
            w.b.clocks["chat:$i:muted"] = 100L + i
            w.b.values["chat:$i:muted"] = "1"
        }
        w.a.clocks["contact:x:alias"] = 10
        w.a.values["contact:x:alias"] = "Anna"
        w.b.clocks["contact:x:alias"] = 8
        w.b.values["contact:x:alias"] = "Anni"
        w.a.clocks["setting:readReceipts"] = 5
        w.a.values["setting:readReceipts"] = "1"
        w.b.clocks["setting:readReceipts"] = 9
        w.b.values["setting:readReceipts"] = "0"
        w.b.clocks["profile"] = 3
        w.b.values["profile"] = "Ich"
        w.a.clocks["chat:zzz:pinned"] = 7
        w.a.values["chat:zzz:pinned"] = "1"
        w.round()
        for (d in listOf(w.a, w.b)) {
            assertEquals("Anna", d.values["contact:x:alias"])
            assertEquals(10L, d.clocks["contact:x:alias"])
            assertEquals("0", d.values["setting:readReceipts"])
            assertEquals("Ich", d.values["profile"])
            assertEquals("1", d.values["chat:zzz:pinned"])
        }
        assertEquals(w.a.clocks, w.b.clocks)
        assertTrue(w.sentToA.count { it.t == GapProtocol.Type.CLOCKS } >= 3)
        // Danach gleiche Uhren: Die nächste Runde schickt gar keine.
        now += GapRules.MIN_ANSWER_MS
        w.sentToA.clear()
        w.round()
        assertTrue(w.sentToA.none { it.t == GapProtocol.Type.CLOCKS })
    }

    @Test
    fun whenBothStartAtOnceOnlyOneRoundRuns() {
        val w = Wire()
        w.a.add(msg("1"))
        w.b.add(msg("2"))
        runBlocking {
            w.peerA.start(false)
            w.peerB.start(false)
        }
        w.pump()
        assertEquals(setOf("1", "2"), w.a.messages.keys)
        assertEquals(setOf("1", "2"), w.b.messages.keys)
        // Es gilt die Runde des kleineren Schlüssels (A); B hat seine verworfen und nur geantwortet.
        assertEquals(1, w.sentToA.count { it.t == GapProtocol.Type.DIFF })
        assertTrue(w.sentToB.none { it.t == GapProtocol.Type.DIFF })
        assertFalse(w.peerA.waiting)
        assertFalse(w.peerB.waiting)
    }

    @Test
    fun aSummaryRightAfterTheLastOneIsAnsweredBusy() {
        val w = Wire()
        w.a.add(msg("1"))
        w.round()
        w.round()
        assertEquals(GapProtocol.Type.BUSY, w.sentToA.last().t)
        assertFalse(w.peerA.waiting)
    }

    @Test
    fun anUnansweredRoundExpiresAndNoLongerBlocksEitherDevice() {
        val w = Wire()
        w.a.add(msg("1"))
        w.b.add(msg("2"))
        // A (kleinerer Schlüssel) beginnt, die Zusammenfassung geht verloren (Verbindung gerissen).
        runBlocking { w.peerA.start(false) }
        w.toB.clear()
        assertTrue(w.peerA.waiting)
        // Solange As Runde offen ist, gilt sie: Bs Zusammenfassung bleibt unbeantwortet.
        w.round(fromA = false)
        assertTrue(w.sentToB.none { it.t == GapProtocol.Type.DIFF })
        now += GapRules.ROUND_TIMEOUT_MS
        assertFalse(w.peerA.waiting)
        assertFalse(w.peerB.waiting)
        // Danach antwortet A wieder auf die Runde von B.
        w.round(fromA = false)
        assertEquals(1, w.sentToB.count { it.t == GapProtocol.Type.DIFF })
        assertEquals(setOf("1", "2"), w.a.messages.keys)
        assertEquals(setOf("1", "2"), w.b.messages.keys)
    }

    @Test
    fun expiredMessagesAreNotCompared() {
        val w = Wire()
        w.a.add(msg("gone").copy(expiresAt = now - 1), msg("stays").copy(expiresAt = now + day))
        w.round()
        assertEquals(setOf("stays"), w.b.messages.keys)
    }
}
