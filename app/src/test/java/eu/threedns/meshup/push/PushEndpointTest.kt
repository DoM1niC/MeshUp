package eu.threedns.meshup.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Push-Adressen: nur https mit richtigem Hostnamen – die FCM-Adresse des Mesh-Nodes eingeschlossen. */
class PushEndpointTest {
    @Test
    fun fcmAddressOfTheMeshNodeIsValid() {
        val url = "https://mesh-node1.3xd.eu/fcm/dXk3c1RfTgS:APA91b" + "Gx-_7".repeat(28)
        assertEquals(url, PushManager.validEndpoint(url))
    }

    @Test
    fun ntfyAddressStaysValid() {
        val url = "https://push-gateway.messenger.3dns.eu/upAbC123?up=1"
        assertEquals(url, PushManager.validEndpoint(url))
    }

    @Test
    fun rejectsAddressesIntoTheLocalNetwork() {
        assertNull(PushManager.validEndpoint("http://mesh-node1.3xd.eu/fcm/abc"))
        assertNull(PushManager.validEndpoint("https://localhost/fcm/abc"))
        assertNull(PushManager.validEndpoint("https://router.local/fcm/abc"))
        assertNull(PushManager.validEndpoint("https://192.168.1.2/fcm/abc"))
        assertNull(PushManager.validEndpoint("https://[::1]/fcm/abc"))
        assertNull(PushManager.validEndpoint("https://user:pw@mesh-node1.3xd.eu/fcm/abc"))
        assertNull(PushManager.validEndpoint("https://intranet/fcm/abc"))
        assertNull(PushManager.validEndpoint("https://mesh-node1.3xd.eu/fcm/" + "x".repeat(600)))
        assertNull(PushManager.validEndpoint(null))
    }
}
