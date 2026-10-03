package eu.threedns.meshup.push

import eu.threedns.meshup.push.PushRoute.Via
import org.junit.Assert.assertEquals
import org.junit.Test

/** Rangfolge: ntfy (UnifiedPush) vor FCM vor nichts. */
class PushRouteTest {
    private fun route(up: Boolean = false, upFailed: Boolean = false, consent: Boolean = false, available: Boolean = false) =
        PushRoute.choose(up, upFailed, consent, available)

    @Test
    fun ntfyBeatsFcm() {
        assertEquals(Via.UNIFIED_PUSH, route(up = true))
        assertEquals(Via.UNIFIED_PUSH, route(up = true, consent = true, available = true))
    }

    @Test
    fun fcmOnlyWithConsentAndPlayServices() {
        assertEquals(Via.FCM, route(consent = true, available = true))
        assertEquals("ohne Einwilligung kein FCM", Via.NONE, route(consent = false, available = true))
        assertEquals("ohne Play-Dienste kein FCM", Via.NONE, route(consent = true, available = false))
    }

    @Test
    fun nothingWithoutEither() {
        assertEquals(Via.NONE, route())
    }

    @Test
    fun fcmStepsInWhileNtfyFails() {
        assertEquals(Via.FCM, route(up = true, upFailed = true, consent = true, available = true))
        // Ohne FCM bleibt es bei ntfy („fehlgeschlagen“, zum Wiederholen tippen).
        assertEquals(Via.UNIFIED_PUSH, route(up = true, upFailed = true))
        assertEquals(Via.UNIFIED_PUSH, route(up = true, upFailed = true, consent = true, available = false))
    }
}
