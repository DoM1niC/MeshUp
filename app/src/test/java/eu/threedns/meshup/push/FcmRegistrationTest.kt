package eu.threedns.meshup.push

import eu.threedns.meshup.BuildConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Einwilligung und Widerruf: Token holen und daraus die Adresse bilden, Token löschen – nur wenn eins da ist. */
class FcmRegistrationTest {
    private val gateway = "https://mesh-node1.3xd.eu/fcm"
    private val token = "dXk3c1RfTgS:APA91b" + "Gx-_7".repeat(28)

    /** Nachgebautes FCM: zählt Aufrufe, kann scheitern (etwa SERVICE_NOT_AVAILABLE ohne Play-Dienste). */
    private class FakeBackend(var token: String, var fail: Exception? = null) : FcmBackend {
        var tokens = 0
        var deletes = 0
        var autoInit = false
        override val configured = true
        override fun available() = true
        override suspend fun token(): String {
            tokens++
            fail?.let { throw it }
            autoInit = true
            return token
        }

        override suspend fun delete() {
            deletes++
            fail?.let { throw it }
            autoInit = false
        }
    }

    private class Store {
        var held = false
    }

    private fun registration(backend: FakeBackend, store: Store) =
        FcmRegistration({ backend }, gateway, held = { store.held }, setHeld = { store.held = it })

    @Test
    fun consentGivesAddressAtTheGateway() = runTest {
        val backend = FakeBackend(token)
        val store = Store()
        val result = registration(backend, store).start()
        assertEquals(FcmRegistration.Result.Ok("$gateway/$token"), result)
        assertTrue("Token gemerkt, damit der Widerruf es löscht", store.held)
        assertTrue("automatische Erneuerung erst nach Einwilligung", backend.autoInit)
        assertEquals(1, backend.tokens)
    }

    @Test
    fun revokeDeletesTokenAndStopsAutoInit() = runTest {
        val backend = FakeBackend(token)
        val store = Store()
        val reg = registration(backend, store)
        reg.start()
        assertTrue(reg.stop())
        assertEquals(1, backend.deletes)
        assertFalse(backend.autoInit)
        assertFalse(store.held)
    }

    @Test
    fun withoutTokenFirebaseStaysUntouched() = runTest {
        val backend = FakeBackend(token)
        val reg = registration(backend, Store())
        assertTrue(reg.stop())
        assertEquals("ohne Token kein Aufruf – Firebase startet nicht ohne Einwilligung", 0, backend.deletes)
        assertTrue(reg.stop(force = true))
        assertEquals(1, backend.deletes)
    }

    @Test
    fun failedDeleteIsRetriedLater() = runTest {
        val backend = FakeBackend(token)
        val store = Store()
        val reg = registration(backend, store)
        reg.start()
        backend.fail = IOException("offline")
        assertFalse(reg.stop())
        assertTrue("Token gilt weiter als vorhanden", store.held)
        backend.fail = null
        assertTrue(reg.stop())
        assertFalse(store.held)
    }

    @Test
    fun noPlayServicesFailsCleanly() = runTest {
        val backend = FakeBackend(token, fail = IOException("SERVICE_NOT_AVAILABLE"))
        val store = Store()
        val result = registration(backend, store).start()
        assertEquals(FcmRegistration.Result.Failed("SERVICE_NOT_AVAILABLE"), result)
        assertFalse(store.held)
    }

    @Test
    fun refreshedTokenGivesNewAddress() = runTest {
        val reg = registration(FakeBackend(token), Store())
        assertEquals("$gateway/neuesToken:APA91b-_0123456789", reg.onNewToken("neuesToken:APA91b-_0123456789"))
        assertNull("kein FCM-Token", reg.onNewToken("kurz"))
        assertNull(reg.onNewToken("mit/schrägstrich-und-lang-genug-12345"))
    }

    @Test
    fun recognisesItsOwnAddresses() {
        val reg = registration(FakeBackend(token), Store())
        assertTrue(reg.isAddress("$gateway/$token"))
        assertFalse(reg.isAddress("https://push-gateway.messenger.3dns.eu/upAbC?up=1"))
        assertFalse(reg.isAddress(null))
    }

    @Test
    fun gatewayIsTheUsersMeshNode() {
        assertEquals("https://mesh-node1.3xd.eu/fcm", BuildConfig.FCM_GATEWAY)
        assertEquals("$gateway/$token", FcmConfig.address(BuildConfig.FCM_GATEWAY, token))
        assertEquals("$gateway/$token", FcmConfig.address("$gateway/", token))
    }

    @Test
    fun unusableTokensGiveNoAddress() {
        assertNull(FcmConfig.address(gateway, "zu-kurz"))
        assertNull(FcmConfig.address(gateway, "mit leerzeichen und genug zeichen"))
        assertNull(FcmConfig.address(gateway, "x".repeat(1100)))
        // Über 512 Zeichen nimmt keine Gegenstelle die Adresse an (PushManager.validEndpoint, desktop/wake.js).
        assertNull(FcmConfig.address(gateway, "a".repeat(500)))
    }
}
