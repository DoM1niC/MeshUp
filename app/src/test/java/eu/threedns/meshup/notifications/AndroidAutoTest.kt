package eu.threedns.meshup.notifications

import eu.threedns.meshup.notifications.AndroidAuto.Status
import org.junit.Assert.assertEquals
import org.junit.Test

/** Android Auto: was die Einstellungen dazu sagen – mit und ohne Google-Play-Dienste, aus Google Play oder eigener Quelle. */
class AndroidAutoTest {
    @Test
    fun `ohne Android Auto nichts zu zeigen`() {
        assertEquals(Status.ABSENT, AndroidAuto.status(autoInstalled = false, playServices = true, installer = "com.android.vending"))
        assertEquals(Status.ABSENT, AndroidAuto.status(autoInstalled = false, playServices = false, installer = null))
    }

    @Test
    fun `ohne Play-Dienste kein Android Auto`() {
        assertEquals(Status.NO_PLAY_SERVICES, AndroidAuto.status(autoInstalled = true, playServices = false, installer = "com.android.vending"))
    }

    @Test
    fun `aus Google Play gleich bereit, sonst Unbekannte Quellen`() {
        assertEquals(Status.READY, AndroidAuto.status(autoInstalled = true, playServices = true, installer = "com.android.vending"))
        assertEquals(Status.UNKNOWN_SOURCES, AndroidAuto.status(autoInstalled = true, playServices = true, installer = "eu.threedns.meshup"))
        assertEquals(Status.UNKNOWN_SOURCES, AndroidAuto.status(autoInstalled = true, playServices = true, installer = "org.fdroid.fdroid"))
        assertEquals(Status.UNKNOWN_SOURCES, AndroidAuto.status(autoInstalled = true, playServices = true, installer = null))
    }
}
