package eu.threedns.meshup.ui.nav

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import org.junit.Assert.assertEquals
import org.junit.Test

/** Stapel der Bildschirme: Öffnen, Zurück. */
class NavigatorTest {
    @Test
    fun `doppelt angetippt öffnet nur einmal`() {
        val stack = NavBackStack<NavKey>(Home)
        val nav = Navigator(stack)
        nav.open(Chat("a"))
        nav.open(Chat("a"))
        assertEquals(listOf(Home, Chat("a")), stack.toList())
        // Anderes Ziel bzw. derselbe Chat mit Sprung: ein neuer Eintrag.
        nav.open(Chat("a", jumpTo = "m1"))
        nav.open(ContactInfo("k"))
        assertEquals(listOf(Home, Chat("a"), Chat("a", jumpTo = "m1"), ContactInfo("k")), stack.toList())
        nav.back()
        nav.back()
        assertEquals(listOf(Home, Chat("a")), stack.toList())
    }
}
