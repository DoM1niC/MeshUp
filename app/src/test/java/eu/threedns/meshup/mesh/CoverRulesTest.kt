package eu.threedns.meshup.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Tarnabruf über den Mesh-Node mit Grenzen: einheitlich für eigene und fremde Pseudonyme, im Mobilfunk nichts Großes. */
class CoverRulesTest {
    private val me = "m".repeat(32)
    private val myPseudonym = "p".repeat(32)
    private fun offer(i: Int, tag: String, size: Int?) = CoverRules.Offer("%032x".format(i), tag, size)

    @Test
    fun withoutPseudonymsOnlyOwnTag() {
        val offers = listOf(offer(1, me, 300), offer(2, "x".repeat(32), 300))
        assertEquals(listOf(offers[0].id), CoverRules.select(offers, setOf(me), cover = false, metered = false, budgetLeft = Long.MAX_VALUE))
    }

    @Test
    fun meteredSkipsLargeEnvelopesUniformly() {
        // Foto an 255 Mitglieder einer anonymen Gruppe: 254 fremde, einer an unser Pseudonym – alle 250 KB.
        val photo = 250 * 1024
        val offers = List(254) { offer(it, "%032x".format(1000 + it), photo) } + offer(999, myPseudonym, photo) + offer(1000, me, photo)
        val mobile = CoverRules.select(offers, setOf(me), cover = true, metered = true, budgetLeft = CoverRules.METERED_DAILY, random = Random(1))
        // Nur der an das Gerät selbst – auch das eigene Pseudonym-Foto wartet aufs WLAN (sonst verriete die Auswahl es).
        assertEquals(listOf(offers.last().id), mobile)
        // Kleines (Text an Pseudonyme) geht im Mobilfunk weiter vollständig, das eigene ist nicht herauszulesen.
        val texts = List(254) { offer(it, "%032x".format(1000 + it), 420) } + offer(999, myPseudonym, 420)
        assertEquals(255, CoverRules.select(texts, setOf(me), cover = true, metered = true, budgetLeft = CoverRules.METERED_DAILY).size)
    }

    @Test
    fun unmeteredTakesAllWithinDailyBudget() {
        val photo = 250 * 1024
        val offers = List(300) { offer(it, "%032x".format(1000 + it), photo) }
        val wlan = CoverRules.select(offers, setOf(me), cover = true, metered = false, budgetLeft = CoverRules.UNMETERED_DAILY)
        // 64 MB / 250 KB = 262 – der Rest kommt am nächsten Tag (oder in der Nähe).
        assertEquals((CoverRules.UNMETERED_DAILY / photo).toInt(), wlan.size)
        // Budget aufgebraucht: nichts mehr für Pseudonyme, das eigene Gerät bekommt weiter seins.
        val mine = offer(5000, me, photo)
        assertEquals(listOf(mine.id), CoverRules.select(offers + mine, setOf(me), cover = true, metered = false, budgetLeft = 0))
    }

    @Test
    fun unknownSizesFromOlderSendersOnlyAFewOnMobile() {
        val offers = List(100) { offer(it, "%032x".format(1000 + it), null) }
        val mobile = CoverRules.select(offers, setOf(me), cover = true, metered = true, budgetLeft = CoverRules.METERED_DAILY, random = Random(7))
        assertEquals(CoverRules.UNKNOWN_PER_INVENTORY, mobile.size)
        // Zufällig: eine andere Runde wählt andere – über mehrere Verbindungen kommt alles (Fremdes wird nie erneut geholt).
        val other = CoverRules.select(offers, setOf(me), cover = true, metered = true, budgetLeft = CoverRules.METERED_DAILY, random = Random(8))
        assertTrue(mobile.toSet() != other.toSet())
        assertEquals(100, CoverRules.select(offers, setOf(me), cover = true, metered = false, budgetLeft = CoverRules.UNMETERED_DAILY).size)
    }

    @Test
    fun budgetRollsOverPerDayAndNetwork() {
        val budget = CoverRules.Budget(meteredDaily = 1000, unmeteredDaily = 5000)
        val day = 24 * 3600_000L
        budget.spend(isMetered = true, bytes = 800, now = 10 * day + 5)
        assertEquals(200, budget.left(isMetered = true, now = 10 * day + 6))
        assertEquals(5000, budget.left(isMetered = false, now = 10 * day + 6))
        assertEquals(1000, budget.left(isMetered = true, now = 11 * day))
    }
}
