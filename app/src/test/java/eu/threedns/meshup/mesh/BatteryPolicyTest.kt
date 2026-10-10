package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.BatteryPolicy.Answer
import eu.threedns.meshup.mesh.BatteryPolicy.Memory
import eu.threedns.meshup.mesh.BatteryPolicy.PushOffer
import eu.threedns.meshup.mesh.BatteryPolicy.ServiceNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Akku-Optimierung: wann nachgefragt wird, was angeboten wird und wie die Dienst-Benachrichtigung aussieht. */
class BatteryPolicyTest {
    private val now = 1_000_000_000L

    private fun check(memory: Memory, exempt: Boolean, background: Boolean = true, offer: PushOffer = PushOffer.PUSH, at: Long = now, onboarded: Boolean = true) =
        BatteryPolicy.check(memory, exempt, onboarded, background, offer, at)

    @Test
    fun asksOnceAfterTheExemptionIsGone() {
        val exempt = check(Memory(), exempt = true)
        assertNull("ausgenommen: nichts zu fragen", exempt.ask)
        assertEquals(true, exempt.memory.lastExempt)
        val reset = check(exempt.memory, exempt = false)
        assertEquals("Wechsel zu „optimiert“: fragen", PushOffer.PUSH, reset.ask)
        val answered = BatteryPolicy.answer(reset.memory, Answer.DISABLE_OPTIMIZATION, now)
        assertNull("beantwortet – auch wenn Android-Dialog abgelehnt", check(answered, exempt = false).ask)
        assertNull("später auch nicht", check(answered, exempt = false, at = now + 7 * BatteryPolicy.SNOOZE_MS).ask)
    }

    @Test
    fun neverExemptNeverAsks() {
        val first = check(Memory(), exempt = false)
        assertNull("frisch installiert, nie ausgenommen: nur die Zeile in den Einstellungen", first.ask)
        assertEquals(false, first.memory.lastExempt)
        assertNull(check(first.memory, exempt = false).ask)
    }

    @Test
    fun laterSnoozesForADay() {
        val pending = check(Memory(lastExempt = true), exempt = false).memory
        val later = BatteryPolicy.answer(pending, Answer.LATER, now)
        assertNull(check(later, exempt = false, at = now + 60_000).ask)
        assertNull(check(later, exempt = false, at = now + BatteryPolicy.SNOOZE_MS - 1).ask)
        assertEquals("nach einem Tag wieder", PushOffer.PUSH, check(later, exempt = false, at = now + BatteryPolicy.SNOOZE_MS).ask)
    }

    @Test
    fun everyNewChangeAsksAgain() {
        var m = check(Memory(lastExempt = true), exempt = false).memory
        m = BatteryPolicy.answer(m, Answer.USE_PUSH, now)
        assertNull(check(m, exempt = false).ask)
        m = check(m, exempt = true).memory
        assertFalse("wieder ausgenommen: alter Wechsel erledigt", m.pending)
        assertEquals("erneut zurückgesetzt: neuer Wechsel", PushOffer.PUSH, check(m, exempt = false).ask)
    }

    @Test
    fun onlyWithThePermanentService() {
        val pending = check(Memory(lastExempt = true), exempt = false, background = false)
        assertNull("„Dauerhaft verbunden“ aus: kein Dauer-Dienst, nichts zu fragen", pending.ask)
        assertTrue("der Wechsel bleibt offen", pending.memory.pending)
        assertEquals("Dauer-Dienst später wieder an: dann fragen", PushOffer.PUSH, check(pending.memory, exempt = false).ask)
        assertNull("nicht während der Einrichtung", check(Memory(lastExempt = true), exempt = false, onboarded = false).ask)
    }

    @Test
    fun pushOfferDependsOnWhatIsInstalled() {
        assertEquals(PushOffer.PUSH, BatteryPolicy.pushOffer(distributorInstalled = true, fcmAvailable = false, fcmEnabled = false))
        assertEquals(PushOffer.PUSH, BatteryPolicy.pushOffer(distributorInstalled = true, fcmAvailable = true, fcmEnabled = false))
        assertEquals("FCM schon erlaubt", PushOffer.PUSH, BatteryPolicy.pushOffer(distributorInstalled = false, fcmAvailable = true, fcmEnabled = true))
        assertEquals("nur Google: Knopf sagt es", PushOffer.GOOGLE, BatteryPolicy.pushOffer(distributorInstalled = false, fcmAvailable = true, fcmEnabled = false))
        assertEquals("ohne Google-Dienste und ohne Push-App", PushOffer.NONE, BatteryPolicy.pushOffer(distributorInstalled = false, fcmAvailable = false, fcmEnabled = true))
        val noPush = check(Memory(lastExempt = true), exempt = false, offer = PushOffer.NONE)
        assertEquals("trotzdem fragen – nur ohne Push-Knopf", PushOffer.NONE, noPush.ask)
    }

    @Test
    fun serviceNotificationFollowsTheExemption() {
        assertEquals(ServiceNotice.QUIET, BatteryPolicy.serviceNotice(sdk = 36, exempt = true, runInBackground = true))
        assertEquals(ServiceNotice.BATTERY, BatteryPolicy.serviceNotice(sdk = 36, exempt = false, runInBackground = true))
        assertEquals("nur Push: kurz geweckt, kein Hinweis", ServiceNotice.QUIET, BatteryPolicy.serviceNotice(sdk = 36, exempt = false, runInBackground = false))
        assertEquals(ServiceNotice.QUIET, BatteryPolicy.serviceNotice(sdk = 33, exempt = true, runInBackground = true))
        assertEquals("vor Android 13 wie bisher", ServiceNotice.NORMAL, BatteryPolicy.serviceNotice(sdk = 32, exempt = true, runInBackground = true))
        assertEquals(ServiceNotice.NORMAL, BatteryPolicy.serviceNotice(sdk = 26, exempt = false, runInBackground = false))
        assertEquals("Hinweis auch vor Android 13", ServiceNotice.BATTERY, BatteryPolicy.serviceNotice(sdk = 32, exempt = false, runInBackground = true))
    }

    @Test
    fun serviceLooksTheSameWithBatteryHint() {
        // Der Hinweis ist eine eigene Benachrichtigung – die des Dienstes sieht dabei aus wie mit Ausnahme.
        assertEquals(ServiceNotice.QUIET, BatteryPolicy.serviceStyle(sdk = 36, notice = ServiceNotice.BATTERY))
        assertEquals(ServiceNotice.NORMAL, BatteryPolicy.serviceStyle(sdk = 32, notice = ServiceNotice.BATTERY))
        assertEquals(ServiceNotice.QUIET, BatteryPolicy.serviceStyle(sdk = 36, notice = ServiceNotice.QUIET))
        assertEquals(ServiceNotice.NORMAL, BatteryPolicy.serviceStyle(sdk = 32, notice = ServiceNotice.NORMAL))
    }
}
