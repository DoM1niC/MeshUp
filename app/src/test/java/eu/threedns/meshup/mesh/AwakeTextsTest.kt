package eu.threedns.meshup.mesh

import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.desktop.LinkPresence
import eu.threedns.meshup.mesh.SleepPolicy.Reason
import org.junit.Assert.assertEquals
import org.junit.Test

/** „Im Hintergrund wach“ im Klartext – deutsch und englisch, aus den echten Ressourcen. */
class AwakeTextsTest {
    private val de = ResourceTexts.GERMAN
    private val en = ResourceTexts.ENGLISH
    private val now = 1_800_000_000_000L
    private val minute = 60_000L

    private fun status(reason: Reason, block: AwakeStatus.() -> AwakeStatus = { this }) = AwakeStatus(reason, now).block()

    @Test
    fun waitingForTheComputerWithTheTimeLeft() {
        val s = status(Reason.DESKTOP) { copy(desktop = LinkPresence.Hold("Linux", connected = false, until = now + 11 * minute + 20_000)) }
        assertEquals("Wartet auf deinen Computer „Linux“ (noch 12 min)", AwakeTexts.status(s, de))
        assertEquals("Waiting for your computer “Linux” (12 min left)", AwakeTexts.status(s, en))
        val connected = status(Reason.DESKTOP) { copy(desktop = LinkPresence.Hold("Linux", connected = true, until = Long.MAX_VALUE)) }
        assertEquals("Mit deinem Computer „Linux“ verbunden", AwakeTexts.status(connected, de))
    }

    @Test
    fun graceAfterAWakeUpCall() {
        val s = status(Reason.GRACE) { copy(graceUntil = now + 39_500, grace = Grace.WAKE) }
        assertEquals("Schonfrist nach Weckruf (noch 40 s)", AwakeTexts.status(s, de))
        assertEquals("Grace period after a wake-up call (40 s left)", AwakeTexts.status(s, en))
        assertEquals("Schonfrist nach dem Schließen (noch 30 s)", AwakeTexts.status(s.copy(graceUntil = now + 30_000, grace = Grace.CLOSED), de))
        assertEquals("Schonfrist nach Neustart durch Android (noch 1 min)", AwakeTexts.status(s.copy(graceUntil = now + 60_000, grace = Grace.RESTART), de))
    }

    @Test
    fun waitingForWokenContacts() {
        val s = status(Reason.WOKEN_CONTACTS) { copy(woken = listOf("Anna"), wokenUntil = now + 50_000) }
        assertEquals("Wartet, dass Anna die Nachricht abholt (noch 50 s)", AwakeTexts.status(s, de))
        assertEquals("Waiting for Anna to pick up the message (50 s left)", AwakeTexts.status(s, en))
        assertEquals("Wartet, dass Anna und Ben ihre Nachrichten abholen (noch 50 s)", AwakeTexts.status(s.copy(woken = listOf("Anna", "Ben")), de))
        assertEquals("Wartet, dass Anna und andere ihre Nachrichten abholen (noch 50 s)", AwakeTexts.status(s.copy(woken = listOf("Anna", "Ben", "Cem")), de))
    }

    @Test
    fun networkReasonsAndNothing() {
        assertEquals("Kein Internet – der Dienst läuft, damit dich Geräte in der Nähe erreichen", AwakeTexts.status(status(Reason.OFFLINE), de))
        assertEquals(
            "Wartet, bis Internet und Mesh-Node stabil sind (noch 45 s)",
            AwakeTexts.status(status(Reason.SETTLING) { copy(settledAt = now + SleepPolicy.STABLE_MS) }, de),
        )
        assertEquals("Gerade nicht – nach dem Schließen schläft MeshUp ein und wird per Push geweckt", AwakeTexts.status(status(Reason.NONE), de))
        assertEquals("Gerade nicht – MeshUp schläft, sobald du es schließt", AwakeTexts.status(status(Reason.NONE) { copy(pushMode = false) }, de))
        // Jeder Grund hat einen Text (sonst fiele ein neuer Grund hier auf).
        Reason.entries.forEach { AwakeTexts.status(status(it), de) }
        Reason.entries.forEach { AwakeTexts.status(status(it), en) }
    }

    @Test
    fun historyEntries() {
        val e = WakeLog.Entry(now, WakeLog.Trigger.PUSH, end = now + 31 * minute + 59_000, held = Reason.DESKTOP)
        assertEquals("10:57 · Weckruf per Push · 31 min (Computer)", AwakeTexts.entry(e, "10:57", now, de))
        assertEquals("10:57 · Wake-up call via push · 31 min (computer)", AwakeTexts.entry(e, "10:57", now, en))
        assertEquals(
            "11:30 · Neustart durch Android · Dauer unbekannt",
            AwakeTexts.entry(WakeLog.Entry(now, WakeLog.Trigger.RESTART, end = WakeLog.UNKNOWN), "11:30", now, de),
        )
        assertEquals(
            "11:31 · App geöffnet · läuft seit 2 h 5 min",
            AwakeTexts.entry(WakeLog.Entry(now, WakeLog.Trigger.APP), "11:31", now + 125 * minute, de),
        )
        WakeLog.Trigger.entries.forEach { AwakeTexts.trigger(it, de); AwakeTexts.trigger(it, en) }
    }

    @Test
    fun today() {
        assertEquals(null, AwakeTexts.today(WakeLog.Today(day = 1), de))
        assertEquals("Heute 143× aufgewacht, zusammen 2 h 10 min wach", AwakeTexts.today(WakeLog.Today(1, 143, 130 * minute), de))
        assertEquals("Woke up 143 times today, awake for 2 h 10 min in total", AwakeTexts.today(WakeLog.Today(1, 143, 130 * minute), en))
        assertEquals("Woke up once today, awake for 1 min in total", AwakeTexts.today(WakeLog.Today(1, 1, minute), en))
    }

    @Test
    fun spans() {
        assertEquals("0 s", AwakeTexts.remaining(-5, de))
        assertEquals("1 s", AwakeTexts.remaining(1, de))
        assertEquals("1 min", AwakeTexts.remaining(60_000, de))
        assertEquals("aufgerundet", "2 min", AwakeTexts.remaining(60_001, de))
        assertEquals("1 h", AwakeTexts.remaining(60 * minute, de))
        assertEquals("23 h 59 min", AwakeTexts.remaining((23 * 60 + 58) * minute + 30_000, de))
        assertEquals("24 h", AwakeTexts.remaining(24 * 60 * minute - 1, de))
        assertEquals("abgerundet", "59 s", AwakeTexts.elapsed(59_999, de))
        assertEquals("1 h 1 min", AwakeTexts.elapsed(61 * minute + 59_000, de))
    }
}
