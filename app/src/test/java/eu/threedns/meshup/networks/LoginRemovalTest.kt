package eu.threedns.meshup.networks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginRemovalTest {
    @Test
    fun latecomersAfterRemovalAreIgnored() {
        // Beim Abmelden schickt die Bridge noch Zustände – sie dürfen das Konto nicht wieder anlegen.
        assertTrue(LoginRemoval.ignore(known = false, state = "TRANSIENT_DISCONNECT", removedAt = 1_000, now = 5_000))
        assertTrue(LoginRemoval.ignore(known = false, state = "LOGGED_OUT", removedAt = 1_000, now = 5_000))
    }

    @Test
    fun newLoginOfSameAccountComesBackLater() {
        // Dasselbe Konto später neu verbunden (gleiche ID): wieder da.
        assertFalse(LoginRemoval.ignore(known = false, state = "CONNECTED", removedAt = 1_000, now = 1_000 + LoginRemoval.QUIET_MS))
    }

    @Test
    fun unknownLoginThatOnlyReportsLoggedOutIsGone() {
        assertTrue(LoginRemoval.ignore(known = false, state = "LOGGED_OUT", removedAt = null, now = 0))
        assertTrue(LoginRemoval.ignore(known = false, state = "DELETED", removedAt = null, now = 0))
        // Ausgesperrt (BAD_CREDENTIALS) gibt es bei der Bridge noch – anzeigen, damit man neu verbinden oder entfernen kann.
        assertFalse(LoginRemoval.ignore(known = false, state = "BAD_CREDENTIALS", removedAt = null, now = 0))
        // Bekannte Logins bekommen jeden Zustand, auch „abgemeldet“.
        assertFalse(LoginRemoval.ignore(known = true, state = "LOGGED_OUT", removedAt = null, now = 0))
        assertFalse(LoginRemoval.ignore(known = false, state = "CONNECTED", removedAt = null, now = 0))
    }
}
