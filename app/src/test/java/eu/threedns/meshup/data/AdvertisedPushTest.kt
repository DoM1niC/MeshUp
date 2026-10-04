package eu.threedns.meshup.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Welche Push-Adresse Kontakte bekommen: hängt nur an Push, nicht an „Dauerhaft verbunden“. */
class AdvertisedPushTest {
    private val url = "https://push.example.org/up/abc"

    @Test
    fun pushOnAdvertisesWithAndWithoutBackground() {
        assertEquals(url, AppSettings(pushEnabled = true, runInBackground = true, pushEndpoint = url).advertisedPushEndpoint)
        // Früher fehlte die Adresse hier – Push weckte dann nie, obwohl eingeschaltet.
        assertEquals(url, AppSettings(pushEnabled = true, runInBackground = false, pushEndpoint = url).advertisedPushEndpoint)
    }

    @Test
    fun pushOffOrNoAddressAdvertisesNothing() {
        assertNull(AppSettings(pushEnabled = false, runInBackground = true, pushEndpoint = url).advertisedPushEndpoint)
        assertNull(AppSettings(pushEnabled = false, runInBackground = false, pushEndpoint = url).advertisedPushEndpoint)
        assertNull(AppSettings(pushEnabled = true, runInBackground = false, pushEndpoint = null).advertisedPushEndpoint)
    }
}
