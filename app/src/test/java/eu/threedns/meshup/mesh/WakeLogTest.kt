package eu.threedns.meshup.mesh

import android.content.SharedPreferences
import eu.threedns.meshup.mesh.SleepPolicy.Reason
import eu.threedns.meshup.mesh.WakeLog.Entry
import eu.threedns.meshup.mesh.WakeLog.Trigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Die letzten Wach-Phasen: Beginn, Ende, was am längsten hielt, höchstens zehn, Neustart des Prozesses. */
class WakeLogTest {
    private var now = 1_800_000_000_000L
    private val prefs = FakePrefs()
    private fun log() = WakeLog(prefs, { now }, { it / DAY })

    @Test
    fun aPhaseRecordsTriggerDurationAndWhatHeldItLongest() {
        val log = log()
        log.begin(Trigger.PUSH)
        assertTrue(log.open)
        log.hold(Reason.GRACE)
        now += 60_000
        log.hold(Reason.DESKTOP)
        now += 25 * 60_000
        log.hold(Reason.NONE)
        log.end()
        assertFalse(log.open)
        val e = log.entries.value.single()
        assertEquals(Entry(1_800_000_000_000L, Trigger.PUSH, 1_800_000_000_000L + 26 * 60_000, Reason.DESKTOP), e)
    }

    @Test
    fun anOpenPhaseIsNotReplacedByTheNextTrigger() {
        val log = log()
        log.begin(Trigger.PUSH)
        now += 5_000
        log.begin(Trigger.DESKTOP)
        assertEquals(listOf(Trigger.PUSH), log.entries.value.map { it.trigger })
        assertEquals(WakeLog.RUNNING, log.entries.value.single().end)
    }

    @Test
    fun theOpenAppCountsAndNoneHoldsNothing() {
        val log = log()
        log.begin(Trigger.APP)
        log.hold(Reason.FOREGROUND)
        now += 10 * 60_000
        log.hold(Reason.GRACE)
        now += 30_000
        log.hold(Reason.NONE)
        now += 60 * 60_000
        log.end()
        assertEquals("zehn Minuten offen, dann 30 s Schonfrist", Reason.FOREGROUND, log.entries.value.single().held)
        log.begin(Trigger.PUSH)
        log.hold(Reason.NONE)
        log.end()
        assertEquals(null, log.entries.value.first().held)
    }

    @Test
    fun aStaleEndCountsUntilTheLastSignOfLife() {
        // Die Engine schlief, ohne dass die Einschlaf-Prüfung es merkte: Ende = letzte Meldung, nicht „jetzt“.
        val log = log()
        log.begin(Trigger.RESTART)
        now += 30_000
        log.hold(Reason.GRACE)
        now += 2 * 3600_000
        log.end(stale = true)
        assertEquals(1_800_000_000_000L + 30_000, log.entries.value.single().end)
    }

    @Test
    fun onlyTheLastTenStayNewestFirst() {
        val log = log()
        repeat(12) {
            log.begin(Trigger.entries[it % Trigger.entries.size])
            now += 1_000
            log.end()
        }
        val list = log.entries.value
        assertEquals(WakeLog.MAX, list.size)
        assertTrue(list.zipWithNext().all { (a, b) -> a.at > b.at })
    }

    @Test
    fun storedLocallyAndAPhaseCutShortByTheProcessEndShowsUnknown() {
        val first = log()
        first.begin(Trigger.ALARM)
        now += 1_000
        first.end()
        first.begin(Trigger.CHECK)
        // Prozess beendet, während die Phase lief – der nächste Start liest den Stand aus den Einstellungen.
        val second = log()
        assertEquals(listOf(Trigger.CHECK, Trigger.ALARM), second.entries.value.map { it.trigger })
        assertEquals(WakeLog.UNKNOWN, second.entries.value[0].end)
        assertEquals(1_800_000_000_000L + 1_000, second.entries.value[1].end)
        assertFalse(second.open)
        assertFalse("ohne Inhalte, Namen oder Schlüssel", prefs.values.values.any { it.toString().contains("dom1nic") })
    }

    @Test
    fun todayCountsWakesAndAwakeTimeAndStartsOverTheNextDay() {
        now = 20 * DAY + 3_600_000
        val log = log()
        repeat(3) {
            log.begin(Trigger.PUSH)
            now += 60_000
            log.end()
            now += 60_000
        }
        assertEquals(WakeLog.Today(day = 20, wakes = 3, awakeMs = 3 * 60_000), log.today())
        assertEquals("übersteht einen Neustart", WakeLog.Today(20, 3, 3 * 60_000), log().today())
        now = 21 * DAY + 1_000
        assertEquals("neuer Tag: leer", WakeLog.Today(day = 21), log.today())
        log.begin(Trigger.APP)
        assertEquals(1, log.today().wakes)
    }

    @Test
    fun pureHelpers() {
        val running = Entry(10, Trigger.PUSH)
        assertEquals(listOf(running.copy(end = 20, held = Reason.GRACE)), WakeLog.end(listOf(running), 20, Reason.GRACE))
        assertEquals("ohne laufende Phase ändert sich nichts", listOf(running.copy(end = 20)), WakeLog.end(listOf(running.copy(end = 20)), 30, null))
        assertEquals("Ende nie vor dem Beginn (Uhr zurückgestellt)", 10L, WakeLog.end(listOf(running), 5, null)[0].end)
        assertEquals(listOf(running.copy(end = WakeLog.UNKNOWN)), WakeLog.afterRestart(listOf(running)))
    }

    private companion object {
        const val DAY = 24 * 3600_000L
    }

    /** SharedPreferences im Speicher – nur, was WakeLog braucht. */
    private class FakePrefs : SharedPreferences {
        val values = HashMap<String, Any?>()

        override fun getString(key: String, defValue: String?): String? = values[key] as String? ?: defValue
        override fun edit(): SharedPreferences.Editor = Editor()

        private inner class Editor : SharedPreferences.Editor {
            private val pending = HashMap<String, Any?>()

            private fun put(key: String, value: Any?): SharedPreferences.Editor {
                pending[key] = value
                return this
            }

            override fun putString(key: String, value: String?) = put(key, value)
            override fun putStringSet(key: String, values: MutableSet<String>?) = put(key, values)
            override fun putInt(key: String, value: Int) = put(key, value)
            override fun putLong(key: String, value: Long) = put(key, value)
            override fun putFloat(key: String, value: Float) = put(key, value)
            override fun putBoolean(key: String, value: Boolean) = put(key, value)
            override fun remove(key: String) = put(key, null)
            override fun clear(): SharedPreferences.Editor {
                values.clear()
                return this
            }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                values.putAll(pending)
            }
        }

        override fun getAll(): MutableMap<String, *> = values
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int) = defValue
        override fun getLong(key: String, defValue: Long) = defValue
        override fun getFloat(key: String, defValue: Float) = defValue
        override fun getBoolean(key: String, defValue: Boolean) = defValue
        override fun contains(key: String) = key in values
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
