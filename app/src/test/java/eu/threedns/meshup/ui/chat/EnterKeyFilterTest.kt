package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.ui.chat.EnterKeyFilter.Result
import eu.threedns.meshup.ui.chat.EnterKeyFilter.Type
import org.junit.Assert.assertEquals
import org.junit.Test

class EnterKeyFilterTest {
    private fun action(enterToSend: Boolean, shift: Boolean = false, ctrl: Boolean = false, alt: Boolean = false, meta: Boolean = false) =
        EnterKeyFilter.action(enterToSend, shift, ctrl, alt, meta)

    @Test
    fun enterFollowsTheSetting() {
        assertEquals(EnterAction.SEND, action(enterToSend = true))
        // Aus: das Textfeld bricht wie bisher selbst um.
        assertEquals(EnterAction.DEFAULT, action(enterToSend = false))
    }

    @Test
    fun shiftEnterAlwaysBreaksTheLine() {
        assertEquals(EnterAction.NEW_LINE, action(enterToSend = true, shift = true))
        assertEquals(EnterAction.NEW_LINE, action(enterToSend = false, shift = true))
    }

    @Test
    fun ctrlEnterAlwaysSends() {
        assertEquals(EnterAction.SEND, action(enterToSend = true, ctrl = true))
        assertEquals(EnterAction.SEND, action(enterToSend = false, ctrl = true))
    }

    @Test
    fun otherModifiersLeaveTheFieldAlone() {
        for (enterToSend in listOf(true, false)) {
            assertEquals(EnterAction.DEFAULT, action(enterToSend, alt = true))
            assertEquals(EnterAction.DEFAULT, action(enterToSend, meta = true))
            assertEquals(EnterAction.DEFAULT, action(enterToSend, shift = true, ctrl = true))
            assertEquals(EnterAction.DEFAULT, action(enterToSend, ctrl = true, alt = true))
        }
    }

    @Test
    fun sendSwallowsDownAndUp() {
        val f = EnterKeyFilter()
        assertEquals(Result.SEND, f.onKey(enter = true, type = Type.DOWN, enterToSend = true, hasText = true))
        // Das KeyUp gehört dazu – sonst könnte es das Textfeld noch auswerten.
        assertEquals(Result.SWALLOW, f.onKey(enter = true, type = Type.UP, enterToSend = true, hasText = false))
        // Danach ist nichts mehr offen.
        assertEquals(Result.PASS, f.onKey(enter = true, type = Type.UP, enterToSend = true, hasText = false))
    }

    @Test
    fun enterOffPassesThrough() {
        val f = EnterKeyFilter()
        assertEquals(Result.PASS, f.onKey(enter = true, type = Type.DOWN, enterToSend = false, hasText = true))
        assertEquals(Result.PASS, f.onKey(enter = true, type = Type.UP, enterToSend = false, hasText = true))
    }

    @Test
    fun emptyFieldDoesNothing() {
        val f = EnterKeyFilter()
        // Kein Senden und auch kein Zeilenumbruch.
        assertEquals(Result.SWALLOW, f.onKey(enter = true, type = Type.DOWN, enterToSend = true, hasText = false))
        assertEquals(Result.SWALLOW, f.onKey(enter = true, type = Type.UP, enterToSend = true, hasText = false))
        assertEquals(Result.SWALLOW, f.onKey(enter = true, type = Type.DOWN, ctrl = true, enterToSend = false, hasText = false))
    }

    @Test
    fun heldEnterSendsOnce() {
        val f = EnterKeyFilter()
        assertEquals(Result.SEND, f.onKey(enter = true, type = Type.DOWN, enterToSend = true, hasText = true))
        assertEquals(Result.SWALLOW, f.onKey(enter = true, type = Type.DOWN, repeat = true, enterToSend = true, hasText = true))
        assertEquals(Result.SWALLOW, f.onKey(enter = true, type = Type.DOWN, repeat = true, enterToSend = true, hasText = true))
        assertEquals(Result.SWALLOW, f.onKey(enter = true, type = Type.UP, enterToSend = true, hasText = true))
    }

    @Test
    fun heldShiftEnterRepeatsLikeTyping() {
        val f = EnterKeyFilter()
        assertEquals(Result.NEW_LINE, f.onKey(enter = true, type = Type.DOWN, shift = true, enterToSend = true, hasText = false))
        assertEquals(Result.NEW_LINE, f.onKey(enter = true, type = Type.DOWN, repeat = true, shift = true, enterToSend = true, hasText = true))
        // Umschalt vor Enter losgelassen: das KeyUp kommt ohne Umschalt, gehört aber noch dazu.
        assertEquals(Result.SWALLOW, f.onKey(enter = true, type = Type.UP, enterToSend = true, hasText = true))
    }

    @Test
    fun otherKeysAreNotTouched() {
        val f = EnterKeyFilter()
        assertEquals(Result.PASS, f.onKey(enter = false, type = Type.DOWN, enterToSend = true, hasText = true))
        assertEquals(Result.PASS, f.onKey(enter = false, type = Type.DOWN, ctrl = true, enterToSend = true, hasText = true))
        assertEquals(Result.SEND, f.onKey(enter = true, type = Type.DOWN, enterToSend = true, hasText = true))
        // Eine andere Taste zwischendurch löst das ausstehende KeyUp von Enter nicht.
        assertEquals(Result.PASS, f.onKey(enter = false, type = Type.UP, enterToSend = true, hasText = true))
        assertEquals(Result.SWALLOW, f.onKey(enter = true, type = Type.UP, enterToSend = true, hasText = true))
    }

    @Test
    fun releasedModifierMidHoldHandsBackToTheField() {
        val f = EnterKeyFilter()
        assertEquals(Result.NEW_LINE, f.onKey(enter = true, type = Type.DOWN, shift = true, enterToSend = false, hasText = true))
        // Wiederholung ohne Umschalt bei „Enter sendet“ aus: das Textfeld bricht selbst um, sein KeyUp bekommt es auch.
        assertEquals(Result.PASS, f.onKey(enter = true, type = Type.DOWN, repeat = true, enterToSend = false, hasText = true))
        assertEquals(Result.PASS, f.onKey(enter = true, type = Type.UP, enterToSend = false, hasText = true))
    }

    @Test
    fun chatNeedsTextCaptionsDoNot() {
        // Chat, Status-Antwort, Antwort in der Bildansicht: nur mit Text.
        assertEquals(false, EnterKeyFilter.canSend(""))
        assertEquals(false, EnterKeyFilter.canSend(" \n "))
        assertEquals(true, EnterKeyFilter.canSend("Hallo"))
        // Bildunterschrift im Sendedialog: gesendet wird das Foto bzw. die Datei, der Text kommt nur dazu.
        assertEquals(true, EnterKeyFilter.canSend("", needsText = false))
        assertEquals(true, EnterKeyFilter.canSend("Urlaub ☀️", needsText = false))
    }

    @Test
    fun enterInAnEmptyCaptionSends() {
        val f = EnterKeyFilter()
        val empty = EnterKeyFilter.canSend("", needsText = false)
        assertEquals(Result.SEND, f.onKey(enter = true, type = Type.DOWN, enterToSend = true, hasText = empty))
        assertEquals(Result.SWALLOW, f.onKey(enter = true, type = Type.UP, enterToSend = true, hasText = empty))
        // „Enter zum Senden“ aus: Enter bricht in der Bildunterschrift um, Strg+Enter sendet trotzdem.
        assertEquals(Result.PASS, f.onKey(enter = true, type = Type.DOWN, enterToSend = false, hasText = empty))
        assertEquals(Result.PASS, f.onKey(enter = true, type = Type.UP, enterToSend = false, hasText = empty))
        assertEquals(Result.SEND, f.onKey(enter = true, type = Type.DOWN, ctrl = true, enterToSend = false, hasText = empty))
        assertEquals(Result.SWALLOW, f.onKey(enter = true, type = Type.UP, enterToSend = false, hasText = empty))
        // Umschalt+Enter: Zeilenumbruch in der Bildunterschrift.
        assertEquals(Result.NEW_LINE, f.onKey(enter = true, type = Type.DOWN, shift = true, enterToSend = true, hasText = empty))
    }
}
