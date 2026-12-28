package eu.threedns.meshup.lock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vorschaubild in „Zuletzt verwendet“: bleibt aus, solange irgendeine Seite einen gesperrten Chat zeigt. */
class RecentsPreviewTest {
    @Test
    fun staysHiddenWhileChangingPagesOfALockedChat() {
        val preview = RecentsPreview()
        assertFalse(preview.hidden)
        preview.hide("chat")
        // Chat → Medien: Die neue Seite meldet sich, bevor die alte nach der Animation geht.
        preview.hide("media")
        preview.release("chat")
        assertTrue(preview.hidden)
        preview.release("media")
        assertFalse(preview.hidden)
    }

    @Test
    fun appLockKeepsItHidden() {
        val preview = RecentsPreview()
        preview.appLock = true
        preview.hide("chat")
        preview.release("chat")
        assertTrue(preview.hidden)
        preview.appLock = false
        assertFalse(preview.hidden)
        // Sperre ausgeschaltet, während ein gesperrter Chat offen ist: Er bleibt verborgen.
        preview.hide("chat")
        preview.appLock = true
        preview.appLock = false
        assertTrue(preview.hidden)
    }
}
