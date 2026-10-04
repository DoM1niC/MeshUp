package eu.threedns.meshup.share

import org.junit.Assert.assertEquals
import org.junit.Test

/** Wohin ein Hinweis zum Teilen geht: im Vordergrund in die App, sonst als Benachrichtigung – oder beim nächsten Öffnen. */
class ShareHintsTest {
    @Test
    fun visibleAppShowsItInTheApp() {
        assertEquals(ShareHints.Route.IN_APP, ShareHints.route(visible = true, canNotify = true))
        assertEquals(ShareHints.Route.IN_APP, ShareHints.route(visible = true, canNotify = false))
    }

    @Test
    fun inTheBackgroundANotificationInsteadOfASuppressedToast() {
        assertEquals(ShareHints.Route.NOTIFICATION, ShareHints.route(visible = false, canNotify = true))
        // Ohne Benachrichtigungen verwirft Android auch den Toast („Suppressing toast“): dann beim nächsten Öffnen.
        assertEquals(ShareHints.Route.LATER, ShareHints.route(visible = false, canNotify = false))
    }
}
