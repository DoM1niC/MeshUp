package eu.threedns.meshup.notifications

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.notifications.NotificationRefresh.Action
import org.junit.Assert.assertEquals
import org.junit.Test

/** Gelöschte Nachrichten verschwinden aus den Benachrichtigungen – still, und nichts Weggewischtes kommt zurück. */
class NotificationRefreshTest {
    private fun msg(id: String, time: Long, outgoing: Boolean = false, read: Boolean = false, deleted: Boolean = false) = MessageEntity(
        id = id,
        conversationId = "c",
        senderKey = if (outgoing) "ich" else "anna",
        outgoing = outgoing,
        kind = MessageKind.TEXT,
        text = if (deleted) null else "Text $id",
        timestamp = time,
        sentAt = time,
        read = read,
        deleted = deleted,
    )

    @Test
    fun chatShowingTheDeletedMessageIsRebuiltWithTheRest() {
        assertEquals(Action.Update(listOf("a", "c")), NotificationRefresh.chat(true, listOf("a", "b", "c"), setOf("b"), listOf("a", "c")))
    }

    @Test
    fun chatWithNothingLeftIsRemoved() {
        assertEquals(Action.Remove, NotificationRefresh.chat(true, listOf("b"), setOf("b"), emptyList()))
    }

    @Test
    fun dismissedOrUnaffectedNotificationsStayAsTheyAre() {
        // Weggewischt: nicht zurückholen – auch wenn sie den gelöschten Text gezeigt hätte.
        assertEquals(Action.Keep, NotificationRefresh.chat(false, listOf("b"), setOf("b"), listOf("a")))
        // Zeigt keine der gelöschten Nachrichten (etwa „Anna hat dich hinzugefügt“ ohne Nachricht): bleibt.
        assertEquals(Action.Keep, NotificationRefresh.chat(true, listOf("a"), setOf("z"), listOf("a")))
        assertEquals(Action.Keep, NotificationRefresh.chat(true, emptyList(), setOf("z"), emptyList()))
    }

    @Test
    fun unknownContentIsRebuiltToBeSafe() {
        // Noch von einer älteren Version gezeigt: was darin steht, ist unbekannt.
        assertEquals(Action.Update(listOf("a")), NotificationRefresh.chat(true, null, setOf("b"), listOf("a")))
        assertEquals(Action.Remove, NotificationRefresh.chat(true, null, setOf("b"), emptyList()))
    }

    @Test
    fun reactionToADeletedMessageDisappears() {
        assertEquals(Action.Remove, NotificationRefresh.reaction(true, "b", setOf("b")))
        assertEquals(Action.Keep, NotificationRefresh.reaction(true, "a", setOf("b")))
        assertEquals(Action.Keep, NotificationRefresh.reaction(false, "b", setOf("b")))
        assertEquals(Action.Remove, NotificationRefresh.reaction(true, null, setOf("b")))
    }

    @Test
    fun hiddenNotificationOnlyChangesItsCount() {
        assertEquals(Action.Update(emptyList()), NotificationRefresh.hidden(true, 2))
        assertEquals(Action.Remove, NotificationRefresh.hidden(true, 0))
        assertEquals(Action.Keep, NotificationRefresh.hidden(false, 2))
    }

    @Test
    fun remainingKeepsTheRestInOrderWithoutDeletedOnes() {
        val shown = listOf(msg("a", 1), msg("b", 2, deleted = true), msg("c", 3))
        // Ungelesene kommen ohnehin neueste zuerst aus der Datenbank.
        val unread = listOf(msg("c", 3), msg("a", 1))
        assertEquals(listOf("a", "c"), NotificationRefresh.remaining(shown, unread, setOf("b"), 8).map { it.id })
        // Auch ohne Löschmarke (für mich gelöscht: die Zeile ist schon weg, die ID genügt).
        assertEquals(listOf("a"), NotificationRefresh.remaining(listOf(msg("a", 1), msg("c", 3)), emptyList(), setOf("c"), 8).map { it.id })
    }

    @Test
    fun remainingAfterAReplyKeepsTheConversation() {
        // Nach einer Antwort aus der Benachrichtigung zeigt sie gelesene und eigene Nachrichten.
        val shown = listOf(msg("a", 1, read = true), msg("b", 2, read = true), msg("r", 3, outgoing = true))
        assertEquals(listOf("a", "r"), NotificationRefresh.remaining(shown, emptyList(), setOf("b"), 8).map { it.id })
    }

    @Test
    fun remainingFillsUpWithOlderUnreadMessages() {
        // Zehn ungelesene, die Benachrichtigung zeigt die acht neuesten; eine davon wird gelöscht.
        val all = (1..10).map { msg("m$it", it.toLong()) }
        val shown = all.takeLast(8)
        val unread = all.filter { it.id != "m7" }.asReversed().take(8)
        val result = NotificationRefresh.remaining(shown, unread, setOf("m7"), 8).map { it.id }
        assertEquals(listOf("m2", "m3", "m4", "m5", "m6", "m8", "m9", "m10"), result)
    }

    @Test
    fun editedMessageIsShownSilentlyWithTheSameMessages() {
        // Zeigt die bearbeitete Nachricht: still neu aufbauen, mit denselben Nachrichten (und dem neuen Text).
        assertEquals(Action.Update(listOf("a", "b")), NotificationRefresh.edited(true, listOf("a", "b"), setOf("b"), listOf("a", "b")))
        // Weggewischt oder ohne die bearbeitete Nachricht: nichts tun – vor allem nicht neu klingeln.
        assertEquals(Action.Keep, NotificationRefresh.edited(false, listOf("b"), setOf("b"), listOf("b")))
        assertEquals(Action.Keep, NotificationRefresh.edited(true, listOf("a"), setOf("z"), listOf("a", "z")))
        // Unbekannter Inhalt (ältere Version): aus den Ungelesenen, falls die bearbeitete dabei ist.
        assertEquals(Action.Update(listOf("a", "b")), NotificationRefresh.edited(true, null, setOf("b"), listOf("a", "b")))
        assertEquals(Action.Keep, NotificationRefresh.edited(true, null, setOf("z"), listOf("a", "b")))
    }

    @Test
    fun replyKeepsTheShownMessagesAndAddsOnlyTheOwnAnswer() {
        // Wie bei WhatsApp: was die Benachrichtigung zeigte, dahinter die Antwort – keine älteren, schon gelesenen Nachrichten.
        assertEquals(listOf("a", "b", "ich1"), NotificationRefresh.replied(listOf("a", "b"), "ich1", 8))
        // Zweite Antwort: die erste bleibt stehen.
        assertEquals(listOf("a", "b", "ich1", "ich2"), NotificationRefresh.replied(listOf("a", "b", "ich1"), "ich2", 8))
        // Nichts gesendet (leere Eingabe): unverändert; nur ein Hinweis ohne Nachricht bzw. unbekannt: nur die Antwort.
        assertEquals(listOf("a"), NotificationRefresh.replied(listOf("a"), null, 8))
        assertEquals(listOf("ich1"), NotificationRefresh.replied(emptyList(), "ich1", 8))
        assertEquals(listOf("ich1"), NotificationRefresh.replied(null, "ich1", 8))
        // Höchstens die neuesten.
        assertEquals(listOf("c", "ich1"), NotificationRefresh.replied(listOf("a", "b", "c"), "ich1", 2))
    }

    @Test
    fun readingAChatNeitherRingsAgainNorRemovesTheNotificationBeingAnswered() {
        // Gelesen (nichts Ungelesenes, kein Hinweis): nichts Neues – die gemeinsamen Benachrichtigungen bleiben still.
        assertEquals(true, NotificationRefresh.nothingNew(0, force = false))
        // Neue Nachricht bzw. erzwungener Hinweis („… hat dich zur Gruppe hinzugefügt“): meldet sich wie bisher.
        assertEquals(false, NotificationRefresh.nothingNew(2, force = false))
        assertEquals(false, NotificationRefresh.nothingNew(0, force = true))
        // Gelesen: Benachrichtigung weg – außer es wird gerade aus ihr geantwortet (Netz-Chats), dann bleibt sie für die Antwort.
        assertEquals(true, NotificationRefresh.removeWhenRead(replying = false))
        assertEquals(false, NotificationRefresh.removeWhenRead(replying = true))
    }

    @Test
    fun aDismissedNotificationIsGoneEvenWhileJustPosted() {
        val settling = { id: Int -> id == 1 || id == 2 }
        // Eben gesendet und vom System noch nicht gemeldet: zählt als gezeigt.
        assertEquals(emptyList<Int>(), NotificationRefresh.gone(listOf(1, 2), active = emptySet(), dismissed = emptySet(), settling))
        // Weggewischt: sofort weg – keine stille Auffrischung holt sie zurück.
        assertEquals(listOf(1), NotificationRefresh.gone(listOf(1, 2), active = emptySet(), dismissed = setOf(1), settling))
        // Ohne Schonfrist zählt nur, was das System zeigt.
        assertEquals(listOf(3), NotificationRefresh.gone(listOf(3, 4), active = setOf(4), dismissed = emptySet(), settling))
        // Nach dem Wegwischen neu gekommen und gezeigt: nicht weg.
        assertEquals(emptyList<Int>(), NotificationRefresh.gone(listOf(1), active = setOf(1), dismissed = setOf(1), settling))
    }
}
