package eu.threedns.meshup.widget

import eu.threedns.meshup.R
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.share.ChatFixtures
import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetLogicTest {
    private val fx = ChatFixtures

    /** Texte wie in der deutschen Oberfläche – nur, was die Vorschau braucht. */
    private val texts = object : TextSource {
        override fun get(id: Int, vararg args: Any): String = when (id) {
            R.string.home_photo -> "Foto"
            R.string.home_voice_message -> "Sprachnachricht"
            R.string.home_file, R.string.data_file -> "Datei"
            R.string.home_location -> "Standort"
            R.string.home_group -> "Gruppe"
            R.string.net_unknown_contact -> "Unbekannt"
            R.string.home_you_deleted_message -> "Du hast diese Nachricht gelöscht"
            R.string.home_message_deleted -> "Diese Nachricht wurde gelöscht"
            R.string.home_search_you -> "Du: %1\$s".format(*args)
            R.string.home_draft -> "Entwurf: %1\$s".format(*args)
            R.string.poll_preview -> "📊 %1\$s".format(*args)
            else -> error("unerwartet: $id")
        }

        override fun plural(id: Int, count: Int, vararg args: Any): String = when (id) {
            R.plurals.widget_new_messages -> if (count == 1) "1 neue Nachricht" else "$count neue Nachrichten"
            else -> error("unerwartet: $id")
        }
    }

    private fun chat(id: String, time: Long, pinned: Boolean = false, favorite: Boolean = false, unread: Int = 0) =
        WidgetChat(id, id, null, false, "", time, unread, pinned, favorite, StoryRing.NONE)

    @Test
    fun cardShowsChatListOrder() {
        val chats = listOf(chat("a", 100), chat("b", 300), chat("c", 200, pinned = true), chat("d", 50))
        assertEquals(listOf("c", "b", "a"), WidgetPicks.recent(chats, 3).map { it.id })
    }

    @Test
    fun rowPutsFavoritesFirst() {
        val chats = listOf(chat("a", 100), chat("b", 300), chat("c", 200, favorite = true), chat("d", 50, favorite = true), chat("e", 400))
        assertEquals(listOf("c", "d", "e", "b"), WidgetPicks.row(chats, 4).map { it.id })
    }

    @Test
    fun moreRowsAndColumnsWhenBigger() {
        // Sehr flach: Schnellknöpfe im Kopf, damit wenigstens ein Chat Platz hat.
        assertEquals(true, WidgetPicks.compact(110f))
        assertEquals(1, WidgetPicks.rowsFor(110f))
        // Übliches 4×2 (rund 180 dp): zwei Chats und die Schnellknöpfe unten.
        assertEquals(false, WidgetPicks.compact(183f))
        assertEquals(2, WidgetPicks.rowsFor(183f))
        assertEquals(4, WidgetPicks.rowsFor(280f))
        assertEquals(6, WidgetPicks.rowsFor(420f))
        assertEquals(6, WidgetPicks.rowsFor(2000f))
        assertEquals(3, WidgetPicks.columnsFor(150f))
        assertEquals(4, WidgetPicks.columnsFor(300f))
        assertEquals(6, WidgetPicks.columnsFor(900f))
    }

    @Test
    fun storyRings() {
        assertEquals(StoryRing.NONE, WidgetPicks.ring(null))
        assertEquals(StoryRing.NONE, WidgetPicks.ring(emptyList()))
        assertEquals(StoryRing.SEEN, WidgetPicks.ring(listOf(true, true)))
        assertEquals(StoryRing.UNSEEN, WidgetPicks.ring(listOf(true, false)))
        val now = 10_000L
        fun story(id: String, author: String, created: Long, expires: Long, viewed: Boolean) =
            StoryEntity(id = id, authorKey = author, kind = 0, createdAt = created, sentAt = created, expiresAt = expires, viewed = viewed)
        val stories = listOf(
            story("1", "anna", 1, now + 1, viewed = true),
            story("2", "anna", 2, now + 1, viewed = false),
            story("3", "ben", 1, now - 1, viewed = false),
            story("4", "blockiert", 1, now + 1, viewed = false),
        )
        val rings = WidgetPicks.rings(stories, visibleAuthors = setOf("anna", "ben"), now = now)
        // Abgelaufene Status und solche von Unsichtbaren zählen nicht.
        assertEquals(mapOf("anna" to listOf(true, false)), rings)
        // Stummgeschaltete ohne Ring, wie in der Chatliste.
        assertEquals(emptyMap<String, List<Boolean>>(), WidgetPicks.rings(stories, setOf("anna", "ben"), now, muted = setOf("anna")))
    }

    @Test
    fun badgesAndNames() {
        assertEquals("7", WidgetPicks.badge(7))
        assertEquals("99", WidgetPicks.badge(99))
        assertEquals("99+", WidgetPicks.badge(100))
        assertEquals("Anna", WidgetPicks.shortName(" Anna Berg "))
        assertEquals("Familie", WidgetPicks.shortName("Familie"))
    }

    @Test
    fun previewLikeTheChatList() {
        val text = fx.direct('a', 1, "Anna")
        assertEquals("Hallo", WidgetTexts.preview(text, previews = true, texts = texts))
        val mine = text.copy(lastOutgoing = true, lastText = "Bis\n gleich")
        assertEquals("Du: Bis gleich", WidgetTexts.preview(mine, true, texts))
        val photo = text.copy(lastKind = MessageKind.IMAGE, lastText = null)
        assertEquals("📷 Foto", WidgetTexts.preview(photo, true, texts))
        val video = text.copy(lastKind = MessageKind.FILE, lastText = null, lastFileName = "Urlaub.mp4", lastFileMime = "video/mp4")
        assertEquals("🎬 Urlaub.mp4", WidgetTexts.preview(video, true, texts))
        val music = text.copy(lastKind = MessageKind.FILE, lastText = null, lastFileName = "Bohemian Rhapsody.mp3", lastFileMime = "audio/mpeg")
        assertEquals("🎵 Bohemian Rhapsody", WidgetTexts.preview(music, true, texts))
        val doc = text.copy(lastKind = MessageKind.FILE, lastText = null, lastFileName = "Rechnung.pdf", lastFileMime = "application/pdf")
        assertEquals("📎 Rechnung.pdf", WidgetTexts.preview(doc, true, texts))
        val deleted = text.copy(lastDeleted = true)
        assertEquals("Diese Nachricht wurde gelöscht", WidgetTexts.preview(deleted, true, texts))
        val group = fx.group("g", 1, "Familie").copy(lastSenderName = "Ben", lastKind = MessageKind.VOICE)
        assertEquals("Ben: 🎤 Sprachnachricht", WidgetTexts.preview(group, true, texts))
        val empty = fx.direct('b', 1, "Ben").copy(lastKind = null, conversation = fx.direct('b', 1, "Ben").conversation.copy(draft = "Hi"))
        assertEquals("Entwurf: Hi", WidgetTexts.preview(empty, true, texts))
    }

    @Test
    fun withoutPreviewsOnlyTheCount() {
        val unread = fx.direct('a', 1, "Anna", unread = 3)
        assertEquals("3 neue Nachrichten", WidgetTexts.preview(unread, previews = false, texts = texts))
        assertEquals("", WidgetTexts.preview(fx.direct('b', 1, "Ben"), previews = false, texts = texts))
    }

    @Test
    fun titles() {
        assertEquals("Anna", WidgetTexts.title(fx.direct('a', 1, "Anna"), texts))
        assertEquals("Annchen", WidgetTexts.title(fx.direct('a', 1, "Anna").copy(peerAlias = "Annchen"), texts))
        val noName = fx.direct('a', 1, "").copy(peerName = null)
        assertEquals("~aaaaaaaa", WidgetTexts.title(noName, texts))
        val untitled = fx.group("g", 1, "x").let { it.copy(conversation = it.conversation.copy(title = null)) }
        assertEquals("Gruppe", WidgetTexts.title(untitled, texts))
        // Netz-Chats: Name laut Bridge statt einer Kurzkennung der x:-ID.
        assertEquals("Anna WA", WidgetTexts.title(fx.netDm("dm1", fx.ghost("1"), 1, "Anna WA"), texts))
        assertEquals("Wandergruppe", WidgetTexts.title(fx.netGroup("g1", 1, "Wandergruppe"), texts))
        val unnamed = fx.netGroup("g2", 1, "x").let { it.copy(conversation = it.conversation.copy(title = null)) }
        assertEquals("Gruppe", WidgetTexts.title(unnamed, texts))
        // Einzelchat im Netz ohne Namen der Bridge (Discord): der Name des Kontakts im Netz.
        val dm = fx.netDm("d1", fx.ghost("7"), 1, "x").let { it.copy(conversation = it.conversation.copy(title = ""), peerName = "Mia") }
        assertEquals("Mia", WidgetTexts.title(dm, texts))
        assertEquals("Unbekannt", WidgetTexts.title(dm.copy(peerName = null), texts))
    }

    @Test
    fun stampIsStableAndDaily() {
        val a = WidgetSnapshot(listOf(WidgetChat("c", "Anna", null, false, "Hallo", 5, 1, false, false, StoryRing.UNSEEN)), 1, previews = true)
        val same = a.copy(chats = a.chats.map { it.copy() })
        // Gleicher Inhalt, gleiche Prüfsumme (über Neustarts gleich: keine Objekt-Kennungen) – nur der Tag zählt mit.
        assertEquals(WidgetPicks.stamp(a, day = 7), WidgetPicks.stamp(same, day = 7))
        org.junit.Assert.assertNotEquals(WidgetPicks.stamp(a, day = 7), WidgetPicks.stamp(a, day = 8))
        org.junit.Assert.assertNotEquals(WidgetPicks.stamp(a, day = 7), WidgetPicks.stamp(a.copy(unreadChats = 2), day = 7))
        org.junit.Assert.assertNotEquals(
            WidgetPicks.stamp(a, day = 7),
            WidgetPicks.stamp(a.copy(chats = a.chats.map { it.copy(ring = StoryRing.SEEN) }), day = 7),
        )
    }
}
