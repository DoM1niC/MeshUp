package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ChatWallpaperEntity
import eu.threedns.meshup.devices.MemoryClocks
import eu.threedns.meshup.devices.OwnEvents
import eu.threedns.meshup.devices.OwnStateRules
import eu.threedns.meshup.devices.PairingArchive
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.share.ChatFixtures
import eu.threedns.meshup.share.ChatTargets
import eu.threedns.meshup.share.ShortcutPicks
import eu.threedns.meshup.share.TargetGroup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Chats sperren (data.ChatLocks) ohne Android: Abgleich mit den eigenen Handys, was eine Auswahl, Shortcuts und Widgets
 * weglassen, der Hinweis für den Computer – und die Regeln des Hintergrunds je Chat (data.ChatWallpapers).
 */
class ChatLockTest {
    private val fx = ChatFixtures

    private fun ChatListRow.locked() = copy(conversation = conversation.copy(locked = true))

    private fun titles(groups: List<TargetGroup>) = groups.flatMap { g -> g.targets.map { it.title } }

    // ---------------------------------------------------------------- Abgleich mit den eigenen Handys

    @Test
    fun lockingFollowsTheLatestChangeOnOwnDevices() = runBlocking {
        val clocks = MemoryClocks()
        val chat = fx.key('a')
        val lock = Payload.OwnChat(chat, at = 20, locked = true)
        val u = OwnStateRules.chatUpdate(lock, clocks)!!
        assertEquals(true, u.locked)
        assertNull(u.muted)
        assertNull(u.pinned)
        assertFalse(u.clear)
        assertEquals(setOf(OwnStateRules.chatItem(chat, OwnStateRules.LOCKED)), u.items)
        clocks.set(u.items, lock.at)
        // Doppelt bzw. älter: nichts. Neueres Entsperren: gilt.
        assertNull(OwnStateRules.chatUpdate(lock, clocks))
        assertNull(OwnStateRules.chatUpdate(Payload.OwnChat(chat, at = 19, locked = false), clocks))
        assertEquals(false, OwnStateRules.chatUpdate(Payload.OwnChat(chat, at = 21, locked = false), clocks)!!.locked)
        // Andere Schalter ändern die Sperre nicht.
        assertNull(OwnStateRules.chatUpdate(Payload.OwnChat(chat, at = 30, muted = true), clocks)!!.locked)
    }

    @Test
    fun lockEventsGoOutOnlyWithOtherDevices() = runBlocking {
        val clocks = MemoryClocks()
        assertNull(OwnEvents(clocks, hasOthers = { false }).chat(fx.key('a'), locked = true))
        val event = OwnEvents(clocks, hasOthers = { true }, now = { 500 }).chat(fx.key('a'), locked = true)!!
        assertEquals(true, event.locked)
        assertNull(event.pinned)
        assertEquals(500L, clocks.map[OwnStateRules.chatItem(fx.key('a'), OwnStateRules.LOCKED)])
    }

    @Test
    fun olderVersionsReadTheEventWithoutTheLock() {
        // Ohne Sperre dieselben Bytes wie bisher; mit Sperre liest ein älteres Gerät den Rest (ignoreUnknownKeys).
        val plain = Payload.OwnChat("c", at = 1, muted = true)
        assertEquals(plain, Codec.decodePayload(Codec.encodePayload(plain)))
        val locked = Payload.OwnChat("c", at = 2, locked = true)
        assertEquals(locked, Codec.decodePayload(Codec.encodePayload(locked)))
    }

    // ---------------------------------------------------------------- Was gesperrte Chats nicht verrät

    @Test
    fun pickersLeaveLockedChatsOutUntilUnlocked() {
        val chats = listOf(
            fx.direct('a', 300, "Anna").locked(),
            fx.direct('b', 200, "Ben"),
            fx.group("g", 100, "Geheimgruppe").locked(),
        )
        val contacts = listOf(fx.contact('a', "Anna"), fx.contact('b', "Ben"), fx.contact('c', "Carla"))
        // Anna fehlt auch als gespeicherter Kontakt (ihr Einzelchat hat ihre ID).
        val share = ChatTargets.forShare(chats, contacts, "", allowAnonymous = false, groupLabel = "Gruppe", titleOf = fx::title)
        assertEquals(setOf("Ben", "Carla"), titles(share).toSet())
        val forward = ChatTargets.forForward(chats, contacts, "", "Gruppe", fx::title)
        assertEquals(setOf("Ben", "Carla"), titles(forward).toSet())
        val story = ChatTargets.forStoryShare(chats, contacts, "", "Gruppe", fx::title)
        assertEquals(setOf("Ben", "Carla"), titles(story).toSet())
        // Entsperrt: alle wieder da.
        val open = ChatTargets.forShare(chats, contacts, "", allowAnonymous = false, groupLabel = "Gruppe", titleOf = fx::title, includeLocked = true)
        assertEquals(setOf("Anna", "Ben", "Carla", "Geheimgruppe"), titles(open).toSet())
        assertTrue(ChatTargets.hasLocked(chats))
        assertFalse(ChatTargets.hasLocked(chats.filter { !it.conversation.locked }))
    }

    @Test
    fun aLockedNetworkChatDoesNotComeBackAsAContactWithoutChat() {
        val dm = fx.netDm("anna", fx.ghost("1"), 100, "Anna WA").locked()
        val net = eu.threedns.meshup.share.NetPicks(people = listOf(fx.netPerson("1", "Anna WA")), names = mapOf("whatsapp" to "WhatsApp"))
        val forward = ChatTargets.forForward(listOf(dm), emptyList(), "", "Gruppe", fx::title, net = net)
        assertTrue(titles(forward).isEmpty())
    }

    @Test
    fun noShortcutsOrWidgetsForLockedChats() {
        val rows = listOf(fx.direct('a', 300, "Anna").locked(), fx.direct('b', 200, "Ben"))
        assertFalse(ShortcutPicks.eligible(rows[0], emptySet()))
        assertTrue(ShortcutPicks.eligible(rows[1], emptySet()))
        assertEquals(listOf("Ben"), ShortcutPicks.pick(rows, emptySet(), 5).map { fx.title(it) })
    }

    @Test
    fun theComputerHintsOnlyAtVisibleLockedChats() {
        assertTrue(ChatLocks.desktopHint(lockedCount = 2, hidden = false))
        // Ausgeblendet: Auch der Hinweis verriete, dass es welche gibt.
        assertFalse(ChatLocks.desktopHint(lockedCount = 2, hidden = true))
        assertFalse(ChatLocks.desktopHint(lockedCount = 0, hidden = false))
    }

    @Test
    fun pairingKeepsTheLockButNotTheWallpapers() {
        val cleanup = PairingArchive.CLEANUP.joinToString("\n")
        assertTrue(cleanup.contains("DELETE FROM chat_wallpapers"))
        assertFalse(cleanup.contains("locked"))
    }

    // ---------------------------------------------------------------- Hintergrund je Chat

    @Test
    fun withoutOwnWallpaperTheSettingsApply() {
        val shown = ChatWallpaperRules.shown(null, null, "/w/global.jpg", globalPattern = false, globalDim = 40)
        assertEquals(ChatWallpaperRules.Shown("/w/global.jpg", null, false, 0.4f), shown)
    }

    @Test
    fun ownWallpaperReplacesTheSettings() {
        val image = ChatWallpaperEntity("c", image = "c_1.jpg", color = null, pattern = true, dim = 20, updatedAt = 1)
        assertEquals(
            ChatWallpaperRules.Shown("/w/chats/c_1.jpg", null, true, 0.2f),
            ChatWallpaperRules.shown(image, "/w/chats/c_1.jpg", "/w/global.jpg", globalPattern = false, globalDim = 40),
        )
        // Farbe: ohne Bild – auch wenn in den Einstellungen eins gewählt ist.
        val color = ChatWallpaperEntity("c", color = 0xFF27394A.toInt(), pattern = false, dim = 90, updatedAt = 1)
        assertEquals(
            ChatWallpaperRules.Shown(null, 0xFF27394A.toInt(), false, 0.8f),
            ChatWallpaperRules.shown(color, null, "/w/global.jpg", globalPattern = true, globalDim = 30),
        )
    }

    @Test
    fun changesStartFromTheChatOrTheSettings() {
        val base = ChatWallpaperRules.base("c", null, globalPattern = false, globalDim = 55)
        assertEquals(ChatWallpaperEntity("c", pattern = false, dim = 55, updatedAt = 0), base)
        val own = ChatWallpaperEntity("c", color = 1, pattern = true, dim = 10, updatedAt = 5)
        assertEquals(own, ChatWallpaperRules.base("c", own, globalPattern = false, globalDim = 55))
        // Grenzen: Abdunkeln höchstens 80 %, ein Bild schließt die Farbe aus.
        assertEquals(80, ChatWallpaperRules.clean(own.copy(dim = 200)).dim)
        assertEquals(0, ChatWallpaperRules.clean(own.copy(dim = -5)).dim)
        assertNull(ChatWallpaperRules.clean(own.copy(image = "x.jpg")).color)
        assertTrue(ChatWallpaperRules.COLORS.size >= 8)
        assertEquals(ChatWallpaperRules.COLORS.size, ChatWallpaperRules.COLORS.toSet().size)
    }
}
