package eu.threedns.meshup.data

import eu.threedns.meshup.data.LocationRequests.Check
import eu.threedns.meshup.data.LocationRequests.Shown
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.RequestState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bitte um den Live-Standort: Stände, wer antworten darf, eine offene je Chat, Ablauf und die Texte. */
class LocationRequestsTest {
    private val anna = "a".repeat(64)
    private val ben = "b".repeat(64)
    private val now = 1_700_000_000_000L
    private val hour = 3_600_000L

    /** Anfrage im Einzelchat mit Ben – eigene ([outgoing]) oder von ihm. */
    private fun request(outgoing: Boolean, state: Int = RequestState.OPEN, until: Long = now + hour, deleted: Boolean = false) = MessageEntity(
        id = "r1",
        conversationId = ben,
        senderKey = if (outgoing) anna else ben,
        outgoing = outgoing,
        kind = MessageKind.LOCATION_REQUEST,
        text = "📍 …",
        timestamp = now - hour,
        sentAt = now - hour,
        deleted = deleted,
        requestState = state,
        requestUntil = until,
    )

    @Test
    fun statesOpenSharedDeclinedExpired() {
        assertEquals(Shown.OPEN, LocationRequests.shown(RequestState.OPEN, now + 1, now))
        assertEquals(Shown.SHARED, LocationRequests.shown(RequestState.SHARED, now + hour, now))
        assertEquals(Shown.DECLINED, LocationRequests.shown(RequestState.DECLINED, now + hour, now))
        // Offen, aber die Zeit ist um: abgelaufen – ohne dass jemand etwas tun muss.
        assertEquals(Shown.EXPIRED, LocationRequests.shown(RequestState.OPEN, now, now))
        assertEquals(Shown.EXPIRED, LocationRequests.shown(RequestState.OPEN, now - 1, now))
        // Geteilt bzw. abgelehnt bleibt es auch nach dem Ablauf.
        assertEquals(Shown.SHARED, LocationRequests.shown(RequestState.SHARED, now - hour, now))
        assertEquals(Shown.DECLINED, LocationRequests.shown(RequestState.DECLINED, now - hour, now))
        // Von einer neueren Anfrage abgelöst: wie abgelaufen.
        assertEquals(Shown.EXPIRED, LocationRequests.shown(RequestState.REPLACED, now + hour, now))
    }

    @Test
    fun onlyOpenIncomingRequestsCanBeAnswered() {
        assertTrue(LocationRequests.canAnswer(request(outgoing = false), now))
        assertFalse("die eigene", LocationRequests.canAnswer(request(outgoing = true), now))
        assertFalse("abgelaufen", LocationRequests.canAnswer(request(outgoing = false, until = now), now))
        assertFalse("schon geteilt", LocationRequests.canAnswer(request(outgoing = false, state = RequestState.SHARED), now))
        assertFalse("abgelehnt", LocationRequests.canAnswer(request(outgoing = false, state = RequestState.DECLINED), now))
        assertFalse("abgelöst", LocationRequests.canAnswer(request(outgoing = false, state = RequestState.REPLACED), now))
        assertFalse("für alle gelöscht", LocationRequests.canAnswer(request(outgoing = false, deleted = true), now))
        assertFalse("keine Anfrage", LocationRequests.canAnswer(request(outgoing = false).copy(kind = MessageKind.TEXT), now))
    }

    @Test
    fun answersOnlyFromTheAskedAccount() {
        val mine = request(outgoing = true)
        assertTrue(LocationRequests.acceptsAnswer(mine, ben))
        // Ein anderes Konto (oder ein Geräteschlüssel statt des Kontos) beantwortet Bens Anfrage nicht.
        assertFalse(LocationRequests.acceptsAnswer(mine, anna))
        assertFalse(LocationRequests.acceptsAnswer(mine, "c".repeat(64)))
        // „Abgelehnt“ gilt auch nach dem Ablauf …
        assertTrue(LocationRequests.acceptsAnswer(request(outgoing = true, until = now - hour), ben))
        // … aber nie für fremde, gelöschte oder andere Nachrichten.
        assertFalse(LocationRequests.acceptsAnswer(request(outgoing = false), ben))
        assertFalse(LocationRequests.acceptsAnswer(request(outgoing = true, deleted = true), ben))
        assertFalse(LocationRequests.acceptsAnswer(request(outgoing = true).copy(kind = MessageKind.LOCATION), ben))
    }

    @Test
    fun oneOpenRequestPerChatAndNotWithBlockedContacts() {
        assertEquals(Check.OK, LocationRequests.check(ConversationType.DIRECT, blocked = false, openRequest = false, peerSharing = false))
        assertEquals(Check.ALREADY_OPEN, LocationRequests.check(ConversationType.DIRECT, blocked = false, openRequest = true, peerSharing = false))
        assertEquals(Check.BLOCKED, LocationRequests.check(ConversationType.DIRECT, blocked = true, openRequest = false, peerSharing = false))
        // Blockiert geht vor: Man sieht dort nicht einmal die offene Anfrage als Grund.
        assertEquals(Check.BLOCKED, LocationRequests.check(ConversationType.DIRECT, blocked = true, openRequest = true, peerSharing = true))
        // Teilt er schon, braucht es keine Anfrage.
        assertEquals(Check.ALREADY_SHARING, LocationRequests.check(ConversationType.DIRECT, blocked = false, openRequest = false, peerSharing = true))
        // Gruppen und Broadcast-Listen nicht.
        assertEquals(Check.NOT_DIRECT, LocationRequests.check(ConversationType.GROUP, blocked = false, openRequest = false, peerSharing = false))
        assertEquals(Check.NOT_DIRECT, LocationRequests.check(ConversationType.BROADCAST, blocked = false, openRequest = false, peerSharing = false))
    }

    @Test
    fun incomingRequestsRunFromReceiptAtMostOneDay() {
        val sentAt = now - 5 * 60_000L
        // Restlaufzeit laut Absender ab Empfang – seine Uhr darf falsch gehen.
        assertEquals(now + LocationRequests.TTL_MS, LocationRequests.localUntil(sentAt + LocationRequests.TTL_MS, sentAt, now))
        assertEquals(now + hour, LocationRequests.localUntil(sentAt + hour, sentAt, now))
        // Mehr als einen Tag gibt es nicht, und ein Ende vor dem Senden heißt: schon abgelaufen.
        assertEquals(now + LocationRequests.TTL_MS, LocationRequests.localUntil(sentAt + 30 * LocationRequests.TTL_MS, sentAt, now))
        assertEquals(now, LocationRequests.localUntil(sentAt - 1, sentAt, now))
        assertEquals(Shown.EXPIRED, LocationRequests.shown(RequestState.OPEN, LocationRequests.localUntil(sentAt - 1, sentAt, now), now))
    }

    @Test
    fun durationsLikeTheLiveLocationDialog() {
        assertEquals(listOf(15 * 60_000L, hour, 8 * hour), LocationRequests.DURATIONS)
        assertTrue(LocationRequests.validDuration(LocationRequests.DEFAULT_DURATION))
        assertFalse(LocationRequests.validDuration(24 * hour))
        assertFalse(LocationRequests.validDuration(0))
    }

    @Test
    fun fallbackTextForOlderVersionsIsUnderstandable() {
        val de = LocationRequests.fallbackText(ResourceTexts.GERMAN)
        assertTrue(de, de.startsWith("📍"))
        assertTrue(de, de.contains("Live-Standort"))
        // Der Weg in älteren Versionen: Anhang → Standort → Live-Standort teilen.
        assertTrue(de, de.contains("Anhang") && de.contains("Standort") && de.contains("Live-Standort teilen"))
        val en = LocationRequests.fallbackText(ResourceTexts.ENGLISH)
        assertTrue(en, en.contains("live location") && en.contains("Share live location"))
    }

    @Test
    fun previews() {
        assertEquals("📍 bittet um deinen Live-Standort", LocationRequests.preview(outgoing = false, texts = ResourceTexts.GERMAN))
        assertEquals("📍 Live-Standort angefragt", LocationRequests.preview(outgoing = true, texts = ResourceTexts.GERMAN))
        assertEquals("📍 is asking for your live location", LocationRequests.preview(outgoing = false, texts = ResourceTexts.ENGLISH))
        assertEquals("📍 Live location requested", LocationRequests.preview(outgoing = true, texts = ResourceTexts.ENGLISH))
    }
}
