package eu.threedns.meshup.networks

import eu.threedns.meshup.data.AccountSync
import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.data.db.StoryNetLinkEntity
import eu.threedns.meshup.ui.stories.StoryLists
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Status über eine Bridge (P6): IDs, Ablauf, Gestaltung, wann eigene Status ins Netz dürfen, Statusliste, Stummschalten. */
class NetStoriesTest {
    private val bridge = "0f755c8482a01c7614362811728c17161c11c1c6c8c8bdadd37d091410e81030"
    private val ghost = NetIds.ghost(bridge, "whatsapp", "@whatsapp_lid-227100908883975:bridge.meshup.invalid")

    @Test
    fun storyIdsAreStableAndLookLikeOtherStoryIds() {
        val id = NetStories.storyId(bridge, "\$U3RhdHVz:bridge.meshup.invalid")
        assertEquals(id, NetStories.storyId(bridge, "\$U3RhdHVz:bridge.meshup.invalid"))
        assertNotEquals(id, NetStories.storyId(bridge, "\$anderer:bridge.meshup.invalid"))
        assertNotEquals(id, NetStories.storyId("1$bridge".take(64), "\$U3RhdHVz:bridge.meshup.invalid"))
        // Wie andere Status-IDs (StoryRepository.ID): Buchstaben, Ziffern, höchstens 64 Zeichen.
        assertTrue(Regex("^[A-Za-z0-9-]{1,64}$").matches(id))
        assertEquals(32, id.length)
    }

    @Test
    fun expiryCountsFromTheNetworkTime() {
        val now = 2_000_000_000_000L
        assertEquals(now - 3_600_000 + Stories.TTL_MS, NetStories.expiresAt(now - 3_600_000, now))
        // Uhr des Netzes in der Zukunft bzw. unbekannt: ab jetzt.
        assertEquals(now + Stories.TTL_MS, NetStories.expiresAt(now + 60_000, now))
        assertEquals(now + Stories.TTL_MS, NetStories.expiresAt(0, now))
        // Vor mehr als 24 h: schon abgelaufen.
        assertTrue(NetStories.expiresAt(now - Stories.TTL_MS - 1, now) <= now)
    }

    @Test
    fun anyOpaqueBackgroundAndKnownFonts() {
        assertEquals(0xFF1F7A72.toInt(), NetStories.background(0xFF1F7A72.toInt()))
        // WhatsApp kennt mehr Farben als MeshUp – bleiben, aber immer deckend.
        assertEquals(0xFF123456.toInt(), NetStories.background(0x00123456))
        assertEquals(Stories.BACKGROUNDS.first(), NetStories.background(0))
        assertEquals(2, NetStories.font(2))
        assertEquals(0, NetStories.font(7))
        assertEquals(0, NetStories.font(-1))
    }

    @Test
    fun ownStatusOnlyWhereTheBridgeMaySendIt() {
        val caps = """{"disappearingMessages":true,"ffmpeg":false,"statusReceive":true,"statusSend":true}"""
        val features = listOf("media.v1", "status.v1")
        assertTrue(NetStories.canSend(true, features, caps, listOf("CONNECTED")))
        // Unterbrochen kann noch senden (das Gateway wartet), abgemeldet bzw. gesperrt nicht.
        assertTrue(NetStories.canSend(true, features, caps, listOf("TRANSIENT_DISCONNECT")))
        assertFalse(NetStories.canSend(true, features, caps, listOf("LOGGED_OUT")))
        assertFalse(NetStories.canSend(true, features, caps, listOf("BAD_CREDENTIALS")))
        assertFalse(NetStories.canSend(true, features, caps, emptyList()))
        assertFalse(NetStories.canSend(false, features, caps, listOf("CONNECTED")))
        // Ältere Bridge (ohne status.v1 bzw. ohne Angabe) oder Senden abgeschaltet.
        assertFalse(NetStories.canSend(true, listOf("media.v1"), caps, listOf("CONNECTED")))
        assertFalse(NetStories.canSend(true, features, """{"statusReceive":true,"statusSend":false}""", listOf("CONNECTED")))
        assertFalse(NetStories.canSend(true, features, null, listOf("CONNECTED")))
        assertTrue(NetCaps.statusReceive(caps))
        assertFalse(NetCaps.statusSend("kaputt"))
    }

    @Test
    fun ghostIdsCanBeRecovered() {
        assertEquals("@whatsapp_lid-227100908883975:bridge.meshup.invalid", NetIds.ghostIdOf(ghost))
        assertNull(NetIds.ghostIdOf("a".repeat(64)))
        assertNull(NetIds.ghostIdOf(NetIds.chat(bridge, "!raum:bridge.meshup.invalid")))
        // Ungewöhnliche IDs stehen nur als Prüfsumme da – die lässt sich nicht umkehren.
        assertNull(NetIds.ghostIdOf(NetIds.ghost(bridge, "whatsapp", "@whatsapp_mit leerzeichen:bridge.meshup.invalid")))
    }

    @Test
    fun networkAuthorsAppearInTheStatusListAndCanBeFiltered() {
        val me = "0".repeat(64)
        val anna = "a".repeat(64)
        fun story(id: String, author: String, at: Long, network: String? = null) =
            StoryEntity(id = id, authorKey = author, kind = StoryKind.TEXT, text = "x", createdAt = at, sentAt = at, expiresAt = at + 1_000_000, network = network)
        val list = listOf(story("s1", anna, 100), story("s2", ghost, 300, "whatsapp"), story("s3", me, 400), story("s4", "b".repeat(64), 500))
        val authors = StoryLists.authors(list, me, visible = setOf(anna), muted = emptySet())
        // Kontakte im Netz gehören dazu (die Bridge bekommt nur die Status der Kontakte dort), Unbekannte aus MeshUp nicht.
        assertEquals(listOf(ghost, anna), authors.map { it.key })
        assertEquals("whatsapp", authors.first().network)
        assertEquals(listOf(anna), StoryLists.filtered(authors, StoryLists.MESHUP).map { it.key })
        assertEquals(listOf(ghost), StoryLists.filtered(authors, "whatsapp").map { it.key })
        assertEquals(2, StoryLists.filtered(authors, null).size)
        // Stummgeschaltet wie MeshUp-Kontakte: in den eigenen Abschnitt, ohne Ring in der Chatliste.
        val muted = StoryLists.sections(StoryLists.authors(list, me, setOf(anna), muted = setOf(ghost)))
        assertEquals(listOf(ghost), muted.muted.map { it.key })
        assertEquals(setOf(anna), StoryLists.rings(list, setOf(anna), setOf(ghost), 200).keys)
        assertEquals(setOf(anna, ghost), StoryLists.rings(list, setOf(anna), emptySet(), 200).keys)
    }

    @Test
    fun ownStatusPostedInTheNetworkIsMineButNoMeshUpStatus() {
        val me = "a".repeat(64)
        val at = 1_000_000L
        // Am Handy in WhatsApp gepostet (status.own): eigener Verfasser, mit Netz und Ereignis-ID der Bridge.
        val phone = StoryEntity(id = NetStories.storyId(bridge, "\$handy:bridge.meshup.invalid"), authorKey = me, kind = StoryKind.TEXT, text = "Gruß vom Handy",
            createdAt = at, sentAt = at, expiresAt = at + Stories.TTL_MS, viewed = true, network = "whatsapp", netChatId = "x:0f755c84:status", netEventId = "\$handy:bridge.meshup.invalid")
        // Aus MeshUp, auch als WhatsApp-Status: ohne Netz, nur mit dem Status-Chat.
        val alsoNet = phone.copy(id = "s-meshup", network = null, netEventId = "\$echo:bridge.meshup.invalid")
        assertTrue(Stories.postedInNet(phone))
        assertFalse(Stories.postedInNet(alsoNet))
        // Er steht unter „Mein Status“, nicht bei den Kontakten, und bekommt keinen Ring.
        assertTrue(StoryLists.authors(listOf(phone, alsoNet), me, visible = emptySet(), muted = emptySet()).isEmpty())
        assertTrue(StoryLists.rings(listOf(phone), emptySet(), emptySet(), at).isEmpty())
    }

    @Test
    fun mutingANetworkContactSyncsAcrossOwnDevices() {
        val key = AccountSync.storyMutedKey(ghost)
        assertTrue(AccountSync.isSynced(key))
        val muted = AccountSync.decode(AppSettings(), key, "1")
        assertEquals(setOf(ghost), muted?.storyMuted)
        assertEquals("1", AccountSync.encode(muted!!, key))
        // Nur echte Kontakt-IDs: Chats im Netz und Unsinn nicht.
        assertFalse(AccountSync.isSynced(AccountSync.storyMutedKey(NetIds.chat(bridge, "!raum:bridge.meshup.invalid"))))
        assertFalse(AccountSync.isSynced(AccountSync.storyMutedKey("x:zz:whatsapp:1")))
    }

    // --- Eigene Status über alle eigenen Nummern (story_net_links) ---

    @Test
    fun everyNumberGetsItsOwnTxn() {
        val story = "6f1c2a7e-0b5d-4c1e-9a33-2f0d6c4b8e11"
        assertEquals(story, NetStories.statusTxn(story, null))
        val second = NetStories.statusTxn(story, "4935017672414")
        assertNotEquals(story, second)
        assertEquals(story, NetStories.storyOfTxn(story))
        assertEquals(story, NetStories.storyOfTxn(second))
        assertNotEquals(second, NetStories.statusTxn(story, "49350144044"))
    }

    @Test
    fun statusChatPerLogin() {
        fun chat(id: String, login: String?) = ConversationEntity(
            id = NetIds.chat(bridge, id), type = ConversationType.NETWORK, createdAt = 0, lastActivity = 0,
            network = "whatsapp", bridgeKey = bridge, remoteChatId = id, netKind = NetStories.KIND_STATUS, netLogin = login,
        )
        val main = chat("!haupt:bridge.meshup.invalid", "49350144044")
        val test = chat("!test:bridge.meshup.invalid", "4935017672414")
        val unnamed = chat("!alt:bridge.meshup.invalid", null)
        assertEquals(main, NetStories.statusChatFor(listOf(test, main), "49350144044", 2))
        assertEquals(test, NetStories.statusChatFor(listOf(test, main), "4935017672414", 2))
        // Zwei Nummern: ein Chat ohne genannten Login gehört keiner sicher – die Bridge muss ihn nennen.
        assertNull(NetStories.statusChatFor(listOf(unnamed, main), "4935017672414", 2))
        // Eine Nummer: dann ist es ihrer.
        assertEquals(unnamed, NetStories.statusChatFor(listOf(unnamed), "49350144044", 1))
        assertNull(NetStories.statusChatFor(emptyList(), "49350144044", 1))
    }

    @Test
    fun primaryLinkPrefersTheFirstConfirmedSend() {
        val story = "6f1c2a7e-0b5d-4c1e-9a33-2f0d6c4b8e11"
        val first = StoryNetLinkEntity(story, "x:a:!haupt", story)
        val second = StoryNetLinkEntity(story, "x:a:!test", NetStories.statusTxn(story, "4935017672414"))
        assertNull(NetStories.primaryLink(story, emptyList()))
        assertEquals(first, NetStories.primaryLink(story, listOf(second, first)))
        // Nur die zweite bestätigt: sie trägt Chat und Ereignis-ID, bis die erste auch da ist.
        val secondOk = second.copy(netEventId = "\$zwei")
        assertEquals(secondOk, NetStories.primaryLink(story, listOf(first, secondOk)))
        val firstOk = first.copy(netEventId = "\$eins")
        assertEquals(firstOk, NetStories.primaryLink(story, listOf(secondOk, firstOk)))
        // Die erste abgelehnt (Zeile weg): die zweite bleibt.
        assertEquals(second, NetStories.primaryLink(story, listOf(second)))
    }

    @Test
    fun loggedOutNumbersGetNoStatus() {
        assertTrue(NetStories.loginCanSend("CONNECTED"))
        assertTrue(NetStories.loginCanSend("TRANSIENT_DISCONNECT"))
        assertFalse(NetStories.loginCanSend("LOGGED_OUT"))
        assertFalse(NetStories.loginCanSend("BAD_CREDENTIALS"))
    }
}
