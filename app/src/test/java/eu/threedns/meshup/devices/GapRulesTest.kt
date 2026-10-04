package eu.threedns.meshup.devices

import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 5b: Regeln des Lückenfüllers – Zusammenfassung je Chat und Tag, Vergleich, Plan (liefern, anfordern,
 * Zustand, gelöscht), Grenzen (Zeitraum, Tage, Menge, Rate), Uhren in Abschnitten.
 */
class GapRulesTest {
    private val day = GapRules.DAY_MS
    private val now = 1_800_000_000_000L
    private val anna = "a".repeat(64)
    private val ben = "b".repeat(64)

    private fun e(id: String, chat: String = anna, sentAt: Long = now - day, state: Long = 0) = GapEntry(id, chat, sentAt, state)

    @Test
    fun theSummaryCountsAndHashesPerChatAndDayRegardlessOfOrder() {
        val window = GapRules.window(now, text = false)
        val one = GapRules.summarize(listOf(e("1"), e("2"), e("3", ben), e("4", sentAt = now - 3 * day)), window)
        val other = GapRules.summarize(listOf(e("4", sentAt = now - 3 * day), e("3", ben), e("2"), e("1")), window)
        assertEquals(3, one.days.size)
        assertEquals(setOf(anna, ben), one.chats.toSet())
        val yesterday = one.byKey.getValue(GapRules.DayKey(anna, GapRules.dayOf(now - day)))
        assertEquals(2, yesterday.count)
        // Dieselben Nachrichten in anderer Reihenfolge: dieselbe Prüfsumme.
        for ((key, d) in one.byKey) assertArrayEquals(d.hash, other.byKey.getValue(key).hash)
        assertTrue(GapRules.mismatched(one.byKey, other.byKey).isEmpty())
    }

    @Test
    fun aChangedStateOrAMissingMessageChangesTheDay() {
        val window = GapRules.window(now, text = false)
        val mine = GapRules.summarize(listOf(e("1"), e("2")), window).byKey
        val read = GapRules.summarize(listOf(e("1"), e("2", state = 2)), window).byKey
        val missing = GapRules.summarize(listOf(e("1")), window).byKey
        val key = GapRules.DayKey(anna, GapRules.dayOf(now - day))
        assertNotEquals(mine.getValue(key).hash.toList(), read.getValue(key).hash.toList())
        assertEquals(setOf(key), GapRules.mismatched(mine, read))
        assertEquals(setOf(key), GapRules.mismatched(mine, missing))
        // Ein Tag nur auf einer Seite weicht auch ab – in beide Richtungen.
        val other = GapRules.summarize(listOf(e("1"), e("2"), e("9", ben)), window).byKey
        assertEquals(setOf(GapRules.DayKey(ben, GapRules.dayOf(now - day))), GapRules.mismatched(mine, other))
        assertEquals(setOf(GapRules.DayKey(ben, GapRules.dayOf(now - day))), GapRules.mismatched(other, mine))
    }

    @Test
    fun theDayCountsByTheSendersClockSoBothDevicesAgree() {
        // Gesendet laut Absender steht auf allen Geräten gleich – auch wenn eins die Nachricht Tage später bekam.
        val sentAt = now - 10 * day + 5_000
        assertEquals(GapRules.dayOf(sentAt), GapRules.dayOf(sentAt + 1))
        assertEquals(GapRules.dayOf(sentAt) - 1, GapRules.dayOf(sentAt - day))
        assertEquals(-1, GapRules.dayOf(-1))
    }

    @Test
    fun theWindowIsNinetyDaysFromDayStartAndThirtyOverTheMeshNode() {
        val full = GapRules.window(now, text = false)
        val text = GapRules.window(now, text = true)
        assertEquals(0, full.from % day)
        assertEquals(0, text.from % day)
        assertTrue(now - full.from in GapRules.WINDOW_DAYS * day..(GapRules.WINDOW_DAYS + 1) * day)
        assertTrue(now - text.from in GapRules.TEXT_WINDOW_DAYS * day..(GapRules.TEXT_WINDOW_DAYS + 1) * day)
        assertEquals(now + day, full.to)
        // Älteres zählt nicht mit.
        val s = GapRules.summarize(listOf(e("old", sentAt = full.from - 1), e("new")), full)
        assertEquals(1, s.days.single().count)
    }

    @Test
    fun aCappedSummaryKeepsWholeDaysAndMovesItsStart() {
        val window = GapRules.window(now, text = false)
        // Fünf Tage mit je zwei Chats, höchstens fünf Tage-Einträge: die neuesten zwei Tage ganz, vom dritten keiner halb.
        val entries = (1..5).flatMap { d -> listOf(e("a$d", anna, now - d * day), e("b$d", ben, now - d * day)) }
        val s = GapRules.summarize(entries, window, maxDays = 5)
        assertEquals(4, s.days.size)
        assertEquals(GapRules.dayOf(now - 2 * day).toLong() * day, s.from)
        assertTrue(s.days.all { it.day >= GapRules.dayOf(now - 2 * day) })
        // Ohne Deckel alles.
        assertEquals(10, GapRules.summarize(entries, window).days.size)
    }

    @Test
    fun thePlanDeliversWantsComparesAndDeletesNewestFirst() {
        val mine = listOf(e("1", sentAt = now - 3 * day), e("2", sentAt = now - day), e("3", state = 5), e("4"))
        val theirs = listOf(e("3", state = 1), e("4"), e("5", sentAt = now - 2 * day), e("6", sentAt = now - 1), e("7"))
        val plan = GapRules.plan(mine, theirs, deletedHere = setOf("7"))
        assertEquals(listOf("2", "1"), plan.deliver)
        assertEquals(listOf("6", "5"), plan.want)
        assertEquals(listOf("3"), plan.states)
        assertEquals(listOf("7"), plan.deleted)
        assertFalse(plan.more)
    }

    @Test
    fun thePlanIsCappedAndSaysSo() {
        val mine = (1..10).map { e("m$it", sentAt = now - it) }
        val plan = GapRules.plan(mine, emptyList(), emptySet(), maxItems = 4)
        assertEquals(listOf("m1", "m2", "m3", "m4"), plan.deliver)
        assertTrue(plan.more)
        val states = GapRules.plan(mine, mine.map { it.copy(state = 1) }, emptySet(), maxStates = 3)
        assertEquals(3, states.states.size)
        assertTrue(states.more)
        val diffCap = GapRules.entriesIn(mine, setOf(GapRules.DayKey(anna, GapRules.dayOf(now))), max = 2)
        assertEquals(listOf("m1", "m2"), diffCap.first.map { it.id })
        assertTrue(diffCap.second)
    }

    @Test
    fun aRoundIsDueRightAfterPairingThenEverySixHoursAndOverTheNodeLessOften() {
        val h = 3600_000L
        // Noch nie: sofort.
        assertTrue(GapRules.due(now, 0, 0, 0, direct = true))
        // Eben gekoppelt: sofort, auch wenn kurz vorher eine Runde lief.
        assertTrue(GapRules.due(now, now - h, 0, pairedAt = now - 10_000, direct = true))
        // Sonst höchstens alle sechs Stunden.
        assertFalse(GapRules.due(now, now - h, 0, pairedAt = now - 2 * h, direct = true))
        assertTrue(GapRules.due(now, now - 7 * h, 0, 0, direct = true))
        // Uhr zurückgestellt (letzte Runde „in der Zukunft“): lieber eine Runde.
        assertTrue(GapRules.due(now, now + h, 0, 0, direct = true))
        // Über den Mesh-Node: nur Text, höchstens alle zwölf Stunden – auch eine vollständige Runde zählt.
        assertFalse(GapRules.due(now, now - 7 * h, 0, 0, direct = false))
        assertFalse(GapRules.due(now, 0, now - 7 * h, 0, direct = false))
        assertTrue(GapRules.due(now, 0, now - 13 * h, 0, direct = false))
        assertTrue(GapRules.due(now, 0, 0, 0, direct = false))
    }

    @Test
    fun theStateOnlyCountsWhatConvergesBetweenOwnDevices() {
        fun s(outgoing: Boolean = false, kind: Int = MessageKind.TEXT, deleted: Boolean = false, edited: Long = 0, read: Boolean = false, played: Boolean = false, viewOnce: Boolean = false, viewedAt: Long = 0, status: Int = MessageStatus.DELIVERED) =
            GapRules.state(outgoing, kind, deleted, edited, read, played, viewOnce, viewedAt, status)
        assertNotEquals(s(), s(read = true))
        assertNotEquals(s(), s(deleted = true))
        assertNotEquals(s(), s(edited = now))
        assertNotEquals(s(edited = now), s(edited = now + 1))
        // Abgespielt zählt nur bei eingehenden Sprachnachrichten, geöffnet nur bei „Einmal ansehen“.
        assertEquals(s(), s(played = true))
        assertNotEquals(s(kind = MessageKind.VOICE), s(kind = MessageKind.VOICE, played = true))
        assertEquals(s(), s(viewedAt = now))
        assertNotEquals(s(viewOnce = true), s(viewOnce = true, viewedAt = now))
        // Eigene: gelesen ist immer gesetzt und zählt nicht; „unterwegs“ und „gesendet“ zählen gleich, zugestellt und gelesen nicht.
        assertEquals(s(outgoing = true, status = MessageStatus.PENDING), s(outgoing = true, status = MessageStatus.SENT, read = true))
        assertEquals(s(outgoing = true, status = MessageStatus.FAILED), s(outgoing = true, status = MessageStatus.SENT))
        assertNotEquals(s(outgoing = true, status = MessageStatus.SENT), s(outgoing = true, status = MessageStatus.DELIVERED))
        assertNotEquals(s(outgoing = true, status = MessageStatus.DELIVERED), s(outgoing = true, status = MessageStatus.READ))
    }

    @Test
    fun clocksGoInChunksThatTogetherCoverEveryName() {
        val clocks = (1..10).associate { "contact:$it" to it.toLong() }
        val chunks = GapRules.clockChunks(clocks, max = 4)
        assertEquals(3, chunks.size)
        assertNull(chunks.first().first)
        assertNull(chunks.last().second)
        // Jeder Name liegt in genau einem Abschnitt.
        for (item in clocks.keys) assertEquals(1, chunks.count { (after, upTo, _) -> GapRules.inRange(item, after, upTo) })
        assertEquals(clocks.size, chunks.sumOf { it.third.size })
        // Ein Name, den nur ich kenne, liegt im Abschnitt des anderen – ich bin dort neuer.
        val theirs = chunks[1].third.associate { it.item to it.at } - "contact:4"
        val mine = clocks + ("contact:4" to 99L)
        val newer = GapRules.newerClocks(mine, theirs, chunks[1].first, chunks[1].second)
        assertTrue("contact:4" in newer)
        assertTrue(newer.all { GapRules.inRange(it, chunks[1].first, chunks[1].second) })
        // Gleich alt ist nicht neuer.
        assertTrue(GapRules.newerClocks(clocks, clocks, null, null).isEmpty())
    }

    @Test
    fun theClockDigestOnlyDependsOnTheContent() {
        val a = mapOf("profile" to 5L, "setting:readReceipts" to 7L)
        val b = linkedMapOf("setting:readReceipts" to 7L, "profile" to 5L)
        assertArrayEquals(GapRules.clockDigest(a), GapRules.clockDigest(b))
        assertFalse(GapRules.clockDigest(a).contentEquals(GapRules.clockDigest(a + ("profile" to 6L))))
    }

    @Test
    fun eventsAreSplitIntoFramesBySize() {
        val events = List(5) { ByteArray(300) }
        val frames = GapRules.eventFrames(events, maxBytes = 700)
        assertEquals(listOf(2, 2, 1), frames.map { it.size })
        // Ein einzelnes großes Ereignis bekommt seinen eigenen Frame.
        assertEquals(1, GapRules.eventFrames(listOf(ByteArray(2000)), maxBytes = 700).size)
    }

    @Test
    fun overTheMeshNodeOnlyTextGoes() {
        assertTrue(GapRules.textOnly(MessageKind.TEXT))
        assertTrue(GapRules.textOnly(MessageKind.LOCATION))
        assertTrue(GapRules.textOnly(MessageKind.POLL))
        assertTrue(GapRules.textOnly(MessageKind.CONTACT))
        assertFalse(GapRules.textOnly(MessageKind.IMAGE))
        assertFalse(GapRules.textOnly(MessageKind.VOICE))
        assertFalse(GapRules.textOnly(MessageKind.FILE))
    }

    @Test
    fun deletedForMeIsRememberedAtLeastAsLongAsTheGapFillerLooksBack() {
        assertTrue(OwnPending.DELETED_TTL_MS >= GapRules.WINDOW_DAYS * day)
        assertTrue(OwnPending.DELETED_TTL_MS > OwnPending.TTL_MS)
    }
}
