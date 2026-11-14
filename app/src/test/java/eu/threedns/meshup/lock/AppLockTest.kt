package eu.threedns.meshup.lock

import eu.threedns.meshup.data.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTest {
    private var now = 1_000_000L
    private var secure = true
    private val settings = MutableStateFlow(AppSettings(appLock = true))

    private fun TestScope.newLock(): AppLock = AppLock(settings, backgroundScope, { now }, { secure })

    private fun AppLock.unlockNow() {
        onPromptStarted()
        onPromptFinished(true)
    }

    @Test
    fun startsLockedOnlyWithLockAndScreenLock() = runTest {
        assertTrue(newLock().locked.value)
        secure = false
        assertFalse(newLock().locked.value)
        secure = true
        settings.value = AppSettings(appLock = false)
        assertFalse(newLock().locked.value)
    }

    @Test
    fun immediatelyLocksWhenLeaving() = runTest {
        val lock = newLock()
        lock.unlockNow()
        assertFalse(lock.locked.value)
        lock.onBackground()
        assertTrue(lock.locked.value)
    }

    @Test
    fun afterOneMinuteOnlyWhenAwayLongEnough() = runTest {
        settings.value = AppSettings(appLock = true, appLockAfterMs = 60_000)
        val lock = newLock()
        lock.unlockNow()
        lock.onBackground()
        assertFalse(lock.locked.value)
        now += 30_000
        lock.onForeground()
        assertFalse(lock.locked.value)
        lock.onBackground()
        now += 61_000
        lock.onForeground()
        assertTrue(lock.locked.value)
    }

    @Test
    fun ownPickerOrShareSheetIsAShortTrip() = runTest {
        val lock = newLock()
        lock.unlockNow()
        lock.onExternalLaunch()
        now += 1_000
        lock.onBackground()
        assertFalse(lock.locked.value)
        now += 60_000
        lock.onForeground()
        assertFalse(lock.locked.value)
        // Bleibt man länger weg, sperrt sie trotzdem.
        lock.onExternalLaunch()
        now += 1_000
        lock.onBackground()
        now += AppLock.EXTERNAL_GRACE_MS + 1
        lock.onForeground()
        assertTrue(lock.locked.value)
    }

    @Test
    fun oldExternalLaunchDoesNotCount() = runTest {
        val lock = newLock()
        lock.unlockNow()
        lock.onExternalLaunch()
        now += 60_000
        lock.onBackground()
        assertTrue(lock.locked.value)
    }

    @Test
    fun pinScreenOfThePromptIsNotLeaving() = runTest {
        val lock = newLock()
        lock.onPromptStarted()
        lock.onBackground()
        now += 10_000
        lock.onPromptFinished(true)
        lock.onForeground()
        assertFalse(lock.locked.value)
    }

    @Test
    fun cancelledPromptStaysLocked() = runTest {
        val lock = newLock()
        lock.onPromptStarted()
        lock.onPromptFinished(false)
        assertTrue(lock.locked.value)
    }

    /** Home während einer Abfrage (etwa „Chat exportieren“): Die App gilt seit dem Verlassen als im Hintergrund. */
    @Test
    fun leavingDuringAPromptCountsAsLeaving() = runTest {
        settings.value = AppSettings(appLock = true, appLockAfterMs = 60_000)
        val lock = newLock()
        lock.unlockNow()
        lock.unlockChats()
        lock.onPromptStarted()
        lock.onBackground()
        now += 1_000
        // Android bricht die Abfrage ab, die App ist schon im Hintergrund.
        lock.onPromptFinished(false)
        assertFalse(lock.authenticating)
        now += 120_000
        lock.onForeground()
        assertTrue(lock.locked.value)
        assertFalse(lock.chatsUnlocked.value)
    }

    @Test
    fun leavingDuringAPromptClosesLockedChatsEvenBeforeTheLockIsDue() = runTest {
        settings.value = AppSettings(appLock = true, appLockAfterMs = 60_000)
        val lock = newLock()
        lock.unlockNow()
        lock.unlockChats()
        lock.onPromptStarted()
        lock.onBackground()
        now += 1_000
        lock.onPromptFinished(false)
        now += 20_000
        lock.onForeground()
        assertFalse(lock.locked.value)
        assertFalse(lock.chatsUnlocked.value)
        // Danach gelten wieder die gewöhnlichen Regeln.
        lock.onBackground()
        now += 61_000
        lock.onForeground()
        assertTrue(lock.locked.value)
    }

    @Test
    fun leavingDuringAPromptLocksImmediatelyWithoutDelay() = runTest {
        val lock = newLock()
        lock.unlockNow()
        lock.onPromptStarted()
        lock.onBackground()
        lock.onPromptFinished(false)
        now += AppLock.PROMPT_RETURN_MS
        lock.onForeground()
        assertTrue(lock.locked.value)
    }

    /** PIN-Bildschirm abgebrochen: Die App kommt gleich nach dem Scheitern zurück – das ist kein Verlassen. */
    @Test
    fun cancelledPinScreenIsNotLeaving() = runTest {
        val lock = newLock()
        lock.unlockNow()
        lock.unlockChats()
        lock.onPromptStarted()
        lock.onBackground()
        now += 8_000
        lock.onPromptFinished(false)
        now += 500
        lock.onForeground()
        assertFalse(lock.locked.value)
        assertTrue(lock.chatsUnlocked.value)
        // Kam die App schon vor dem Ergebnis zurück, ebenso.
        lock.onPromptStarted()
        lock.onBackground()
        now += 8_000
        lock.onForeground()
        lock.onPromptFinished(false)
        assertFalse(lock.locked.value)
        assertTrue(lock.chatsUnlocked.value)
        now += 60_000
        lock.onForeground()
        assertFalse(lock.locked.value)
    }

    @Test
    fun turningOffUnlocks() = runTest {
        val lock = newLock()
        runCurrent()
        assertTrue(lock.locked.value)
        settings.value = settings.value.copy(appLock = false)
        runCurrent()
        assertFalse(lock.locked.value)
        lock.onBackground()
        assertFalse(lock.locked.value)
    }

    @Test
    fun withoutScreenLockNeverLocks() = runTest {
        val lock = newLock()
        lock.unlockNow()
        secure = false
        lock.onBackground()
        assertFalse(lock.locked.value)
    }
}
