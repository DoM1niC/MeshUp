package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Ganze Chat-Zeile zurückschreiben (Gruppenstand, Gruppenbild, Gruppe verlassen), ohne zu überschreiben, was inzwischen nur
 * hier geschah ([withLocalStateOf]).
 */
class ChatRowStateTest {
    private val group = "11111111-2222-3333-4444-555555555555"

    private val read = ConversationEntity(
        id = group,
        type = ConversationType.GROUP,
        title = "Alt",
        createdAt = 1000,
        lastActivity = 2000,
        lastMessageId = "m1",
        unreadCount = 3,
        draft = "Entwurf alt",
        groupVersion = 5,
    )

    @Test
    fun `was inzwischen hier geschah bleibt`() {
        // Seit dem Lesen: gelesen, neue Nachricht, Entwurf geändert, stumm, angeheftet, gesperrt, archiviert, Favorit, Timer.
        val now = read.copy(
            lastActivity = 3000,
            lastMessageId = "m2",
            unreadCount = 0,
            pinned = true,
            muted = true,
            draft = "Entwurf neu",
            draftMentions = "[]",
            disappearingMs = 60_000,
            favorite = true,
            locked = true,
            archived = true,
        )
        // Der neue Gruppenstand, gebaut aus der früher gelesenen Zeile.
        val state = read.copy(title = "Neu", groupVersion = 6, avatarPath = "/bild.jpg", avatarHash = "abc", announce = true, description = "Info")

        val written = state.withLocalStateOf(now)

        // Gruppenspalten aus dem Stand …
        assertEquals("Neu", written.title)
        assertEquals(6L, written.groupVersion)
        assertEquals("/bild.jpg", written.avatarPath)
        assertEquals("abc", written.avatarHash)
        assertEquals(true, written.announce)
        assertEquals("Info", written.description)
        // … alles Übrige, wie es jetzt in der Datenbank steht.
        assertEquals(now.copy(title = "Neu", groupVersion = 6, avatarPath = "/bild.jpg", avatarHash = "abc", announce = true, description = "Info"), written)
    }

    @Test
    fun `ohne Aenderung dazwischen bleibt der Stand`() {
        val state = read.copy(title = "Neu", groupVersion = 6)
        assertEquals(state, state.withLocalStateOf(read))
    }

    @Test
    fun `neue Zeile bleibt wie sie ist`() {
        val state = read.copy(title = "Neu")
        assertSame(state, state.withLocalStateOf(null))
    }
}
