package eu.threedns.meshup.push

import eu.threedns.meshup.data.db.PendingDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wen die App per Push weckt und wie lange sie danach wach bleibt: nur für Inhalte, nur kurz. */
class WakeWaitTest {
    private val now = 1_800_000_000_000L
    private val anna = "a".repeat(64)
    private val ben = "b".repeat(64)
    private val wakeable = setOf(anna, ben)

    @Test
    fun onlyAReceiptWaitingWakesNobodyAndKeepsNothingAwake() {
        // Lesebestätigung an Anna, deren Handy schläft: Sie geht beim nächsten Kontakt mit.
        val sleepers = WakeWait.sleepers(listOf(PendingDevice(anna, receiptOnly = true)), linked = emptySet(), wakeable = wakeable)
        assertTrue(sleepers.isEmpty())
        assertFalse("auch direkt nach einem Weckruf (an jemand anderen) kein Warten", WakeWait.waiting(sleepers, now - 1_000, now))
        assertNull(WakeWait.until(sleepers, now - 1_000))
    }

    @Test
    fun aRealMessageWakesAndKeepsTheAppAwakeBriefly() {
        val sleepers = WakeWait.sleepers(listOf(PendingDevice(anna, receiptOnly = false)), emptySet(), wakeable)
        assertEquals(setOf(anna), sleepers)
        val woke = now - 10_000
        assertTrue(WakeWait.waiting(sleepers, woke, now))
        assertEquals(woke + WakeWait.STAY_MS, WakeWait.until(sleepers, woke))
        assertTrue("kurz vor Ablauf noch", WakeWait.waiting(sleepers, woke, woke + WakeWait.STAY_MS - 1))
        assertFalse("danach schläft die App wieder", WakeWait.waiting(sleepers, woke, woke + WakeWait.STAY_MS))
        assertTrue("60 bis 90 s statt drei Minuten", WakeWait.STAY_MS in 60_000L..90_000L)
    }

    @Test
    fun aMessageNextToAReceiptCountsAsMessage() {
        // Die Abfrage fasst je Gerät zusammen: nur Bestätigungen → receiptOnly; sonst zählt der Inhalt.
        val pending = listOf(PendingDevice(anna, receiptOnly = false), PendingDevice(ben, receiptOnly = true))
        assertEquals(setOf(anna), WakeWait.sleepers(pending, emptySet(), wakeable))
    }

    @Test
    fun connectedOrNotWakeableDevicesAreNoSleepers() {
        val pending = listOf(PendingDevice(anna, false), PendingDevice(ben, false))
        assertEquals("verbunden: holt gerade ab", setOf(ben), WakeWait.sleepers(pending, linked = setOf(anna), wakeable = wakeable))
        assertEquals("ohne Push-Adresse weckt niemand", setOf(anna), WakeWait.sleepers(pending, emptySet(), wakeable = setOf(anna)))
    }

    @Test
    fun theBackoffStartsOverOnlyForNewContentNotForAMereConnection() {
        assertTrue("noch nie gesehen", WakeWait.freshContent(null, 100))
        assertTrue("Neues abgelegt", WakeWait.freshContent(100, 200))
        assertFalse("verbunden, aber nichts abgeholt und nichts Neues: Abstände wachsen weiter", WakeWait.freshContent(200, 200))
    }

    @Test
    fun neverWokenMeansNoWaiting() {
        assertFalse(WakeWait.waiting(setOf(anna), lastWakeSentAt = 0, now = now))
        assertFalse(WakeWait.waiting(emptySet(), lastWakeSentAt = now, now = now))
    }

    @Test
    fun rewakeGapsGrowAndAreDue() {
        // Erster Weckruf nach 30 s, danach 2, 5, 15, 30 Minuten und dann stündlich.
        assertEquals(30_000L, WakeWait.gap(0))
        assertEquals(listOf(2L, 5L, 15L, 30L, 60L, 60L), (1..6).map { WakeWait.gap(it) / 60_000L })
        val now = 10_000_000L
        assertTrue("noch nie geweckt", WakeWait.due(null, 0, now))
        assertFalse(WakeWait.due(now - 60_000L, 1, now))
        assertTrue(WakeWait.due(now - 2 * 60_000L, 1, now))
        assertFalse(WakeWait.due(now - 59 * 60_000L, 9, now))
        assertTrue(WakeWait.due(now - 60 * 60_000L, 9, now))
    }

    @Test
    fun afterADayWithoutSuccessOnlyEverySixHours() {
        val now = 100 * WakeWait.LONG_WAIT_MS
        val first = now - WakeWait.LONG_WAIT_MS - 60_000L
        assertEquals(WakeWait.LONG_GAP_MS, WakeWait.gap(9, first, now))
        assertEquals("noch kein Tag", 60 * 60_000L, WakeWait.gap(9, now - 60_000L, now))
        assertFalse(WakeWait.due(now - 2 * 60 * 60_000L, 9, now, first))
        assertTrue(WakeWait.due(now - WakeWait.LONG_GAP_MS, 9, now, first))
    }

    @Test
    fun wakeMemorySurvivesAsText() {
        val map = mapOf("a1".repeat(32) to WakeMemory(10, 2, 5, 7), "b2".repeat(32) to WakeMemory(lastWake = 20))
        assertEquals(map, WakeMemory.decode(WakeMemory.encode(map)))
        assertEquals(emptyMap<String, WakeMemory>(), WakeMemory.decode(null))
        assertEquals("Kaputtes überspringen", mapOf("k" to WakeMemory(1, 1, 1, 1)), WakeMemory.decode("k:1:1:1:1;x:y;z:1:2"))
        val many = (1..WakeMemory.MAX + 50).associate { "k$it" to WakeMemory(lastWake = it.toLong()) }
        val kept = WakeMemory.decode(WakeMemory.encode(many))
        assertEquals(WakeMemory.MAX, kept.size)
        assertTrue("die zuletzt geweckten bleiben", "k${WakeMemory.MAX + 50}" in kept)
    }
}
