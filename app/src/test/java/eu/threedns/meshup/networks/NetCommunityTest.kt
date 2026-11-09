package eu.threedns.meshup.networks

import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.share.ChatFixtures
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Communitys (community.v1, NetCommunity): Übersicht aus Spaces und Chatliste, Ankündigungsgruppe (defaultSub bzw. „+cag“),
 * „nur Admins senden“, Gruppen zum Verknüpfen, Antwort auf community_groups, Befehle, Namen und Fehler.
 */
class NetCommunityTest {
    private val bridge = "bbbbbbbb"

    private fun space(id: String, title: String, activity: Long = 0, admin: Boolean = false, login: String? = "l1") = ConversationEntity(
        id = "x:$bridge:$id", type = ConversationType.NETWORK, title = title, createdAt = 0, lastActivity = activity, network = "whatsapp",
        bridgeKey = ChatFixtures.BRIDGE, remoteChatId = "!$id:bridge", netKind = "space", netSelfAdmin = admin, netLogin = login,
    )

    private fun child(chat: String, parent: ConversationEntity?, activity: Long, title: String, transform: (ConversationEntity) -> ConversationEntity = { it }): ChatListRow {
        val r = ChatFixtures.netGroup(chat, activity, title)
        return r.copy(conversation = transform(r.conversation.copy(parentId = parent?.id, netLogin = "l1")))
    }

    @Test
    fun overviewGroupsChildrenUnderTheirCommunity() {
        val a = space("a", "Verein", activity = 10)
        val b = space("b", "Nachbarn")
        val ann = child("a-ann", a, 50, "Verein") { it.copy(netDefaultSub = true, netAnnounce = true) }
        val g1 = child("a-g1", a, 40, "Training")
        val g2 = child("a-g2", a, 60, "Vorstand")
        val g3 = child("a-g3", a, 30, "Fahrten")
        val g4 = child("a-g4", a, 20, "Archiv")
        val locked = child("a-g5", a, 70, "Geheim") { it.copy(locked = true) }
        val other = child("x", null, 100, "Ohne Community")
        val bGroup = child("b-g1", b, 5, "Hof")
        val blocks = NetCommunity.overview(listOf(a, b), listOf(other, g1, ann, g2, g3, g4, locked, bGroup))
        assertEquals(listOf("Verein", "Nachbarn"), blocks.map { it.space.title })
        val verein = blocks[0]
        assertEquals(ann.conversation.id, verein.announcements?.conversation?.id)
        assertEquals("ohne Ankündigungen, neueste zuerst, ohne gesperrte", listOf("Vorstand", "Training", "Fahrten", "Archiv"), verein.groups.map { it.conversation.title })
        assertEquals(listOf("Vorstand", "Training", "Fahrten"), verein.preview.map { it.conversation.title })
        assertEquals(60L, verein.lastActivity)
        assertNull(blocks[1].announcements)
        assertEquals(listOf("Hof"), blocks[1].groups.map { it.conversation.title })
        // Eine gesperrte Community selbst bleibt draußen; ohne Spaces gibt es nichts.
        assertEquals(listOf("Nachbarn"), NetCommunity.overview(listOf(a.copy(locked = true), b), listOf(bGroup)).map { it.space.title })
        assertTrue(NetCommunity.overview(emptyList(), listOf(g1)).isEmpty())
        assertEquals("Verein", NetCommunity.block(listOf(a, b), listOf(g1), a.id)?.space?.title)
    }

    @Test
    fun announcementGroupFromDefaultSubOrCagCaps() {
        val base = ChatFixtures.netGroup("g", 0, "G").conversation
        assertFalse(NetCommunity.isAnnouncement(base))
        assertTrue(NetCommunity.isAnnouncement(base.copy(netDefaultSub = true)))
        // Ältere Bridge ohne defaultSub: mautrix-whatsapp gibt Ankündigungsgruppen Fähigkeiten mit der ID „…+cag“.
        assertTrue(NetCommunity.isAnnouncement(base.copy(capabilities = """{"id":"fi.mau.whatsapp.capabilities.2025_01_01+cag","reply":2}""")))
        assertFalse(NetCommunity.isAnnouncement(base.copy(capabilities = """{"id":"fi.mau.whatsapp.capabilities.2025_01_01","reply":2}""")))
        assertFalse(NetCommunity.isAnnouncement(base.copy(capabilities = "kaputt")))
    }

    @Test
    fun onlyAdminsSendHidesTheInputForMembers() {
        val g = ChatFixtures.netGroup("g", 0, "G").conversation
        assertFalse(NetCommunity.sendLocked(g))
        assertTrue(NetCommunity.sendLocked(g.copy(netAnnounce = true)))
        assertFalse("Admins dürfen", NetCommunity.sendLocked(g.copy(netAnnounce = true, netSelfAdmin = true)))
        assertTrue("jede Ankündigungsgruppe", NetCommunity.sendLocked(g.copy(netDefaultSub = true)))
        assertFalse(NetCommunity.sendLocked(g.copy(netDefaultSub = true, netSelfAdmin = true)))
        assertFalse("Einzelchats nie", NetCommunity.sendLocked(g.copy(peerKey = "x:bbbbbbbb:whatsapp:lid-1", netAnnounce = true)))
        assertFalse(NetCommunity.sendLocked(g.copy(type = ConversationType.GROUP, netAnnounce = true)))
        assertFalse(NetCommunity.sendLocked(null))
    }

    @Test
    fun linkableGroupsAreOwnAdminGroupsOfTheSameLogin() {
        val s = space("s", "Verein", admin = true)
        val ok = child("ok", null, 0, "Beta") { it.copy(netSelfAdmin = true) }
        val alsoOk = child("ok2", null, 0, "Alpha") { it.copy(netSelfAdmin = true, netLogin = null) }
        val notAdmin = child("na", null, 0, "Kein Admin")
        val inCommunity = child("in", s, 0, "Schon drin") { it.copy(netSelfAdmin = true) }
        val otherLogin = child("ol", null, 0, "Andere Nummer") { it.copy(netSelfAdmin = true, netLogin = "l2") }
        val announcement = child("an", null, 0, "Ankündigung") { it.copy(netSelfAdmin = true, netDefaultSub = true) }
        val gone = child("gone", null, 0, "Verlassen") { it.copy(netSelfAdmin = true, active = false) }
        val matrix = child("mx", null, 0, "Matrix") { it.copy(netSelfAdmin = true, network = "matrix") }
        val list = NetCommunity.linkable(s, listOf(ok, alsoOk, notAdmin, inCommunity, otherLogin, announcement, gone, matrix).map { it.conversation } + s)
        assertEquals(listOf("Alpha", "Beta"), list.map { it.title })
    }

    @Test
    fun communityGroupsAnswer() {
        val data = Json.parseToJsonElement(
            """{"groups":[{"id":"120363@g.us","chatId":"!ann:bridge","name":"Verein","defaultSub":true,"joined":true},""" +
                """{"id":"120364@g.us","name":"Training","joined":false},{"name":"ohne ID"},{"id":"120364@g.us","name":"doppelt"}]}""",
        ).jsonObject
        val groups = NetCommunity.parseGroups(data, ChatFixtures.BRIDGE)
        assertEquals(2, groups.size)
        assertEquals(NetCommunity.RemoteGroup("120363@g.us", NetIds.chat(ChatFixtures.BRIDGE, "!ann:bridge"), "Verein", true, true), groups[0])
        assertEquals(NetCommunity.RemoteGroup("120364@g.us", null, "Training", false, false), groups[1])
        assertTrue(NetCommunity.parseGroups(null, ChatFixtures.BRIDGE).isEmpty())

        // Auf der Seite: Beigetretene zuerst (Ankündigungen oben), dann nicht beigetretene – nichts doppelt.
        val s = space("s", "Verein")
        val ann = child("ann", s, 10, "Verein") { it.copy(id = NetIds.chat(ChatFixtures.BRIDGE, "!ann:bridge"), netDefaultSub = true) }
        val joined = child("j", s, 20, "Vorstand")
        val block = NetCommunity.overview(listOf(s), listOf(ann, joined)).single()
        val entries = NetCommunity.entries(block, groups, "Gruppe") { it.conversation.title.orEmpty() }
        assertEquals(listOf("Verein", "Vorstand", "Training"), entries.map { it.title })
        assertEquals(listOf(true, false, false), entries.map { it.announcement })
        assertEquals(listOf(true, true, false), entries.map { it.joined })
        assertEquals("120364@g.us", entries[2].remote?.id)
        // Ohne Antwort der Bridge nur die beigetretenen.
        assertEquals(2, NetCommunity.entries(block, null, "Gruppe") { it.conversation.title.orEmpty() }.size)
    }

    @Test
    fun commandArguments() {
        assertEquals("""{"name":"Verein","description":"Alles zum Verein","network":"whatsapp","login":"l1"}""", NetCommunity.createArgs("Verein", "Alles zum Verein", "whatsapp", "l1").toString())
        assertEquals("""{"name":"Verein"}""", NetCommunity.createArgs("Verein", " ", null, null).toString())
        val group = NetCommunity.createGroupArgs("Training", listOf("@a:b", "@c:d", "@a:b"), "!s:bridge", null)
        assertEquals(listOf("@a:b", "@c:d"), group["participants"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("!s:bridge", group["parent"]!!.jsonPrimitive.content)
        assertEquals("""{"parent":"!s:bridge","chatId":"!g:bridge"}""", NetCommunity.linkArgs("!s:bridge", "!g:bridge").toString())
        assertEquals("""{"chatId":"!s:bridge"}""", NetCommunity.groupsArgs("!s:bridge").toString())
        assertEquals("""{"parent":"!s:bridge","id":"120364@g.us"}""", NetCommunity.joinArgs("!s:bridge", "120364@g.us").toString())
        assertEquals("""{"chatId":"!g:bridge","announce":true}""", NetCommunity.settingsArgs("!g:bridge", true, null).toString())
        assertEquals("""{"chatId":"!g:bridge","locked":false}""", NetCommunity.settingsArgs("!g:bridge", null, false).toString())
        assertEquals("""{"chatId":"!g:bridge","description":""}""", NetCommunity.infoArgs("!g:bridge", null, "").toString())
        assertEquals("!x:bridge", NetCommunity.chatIdOf(Json.parseToJsonElement("""{"chatId":"!x:bridge"}""").jsonObject))
        assertNull(NetCommunity.chatIdOf(Json.parseToJsonElement("""{"chatId":""}""").jsonObject))
    }

    @Test
    fun namesAndDescriptions() {
        // WhatsApp: höchstens 25 Zeichen (whatsmeow ReqCreateGroup), Emojis bleiben ganz.
        assertEquals(25, NetCommunity.maxName("whatsapp"))
        assertEquals(100, NetCommunity.maxName("matrix"))
        assertEquals("Verein Nord", NetCommunity.cleanName("  Verein\n  Nord ", "whatsapp"))
        assertEquals("a".repeat(25), NetCommunity.cleanName("a".repeat(40), "whatsapp"))
        assertEquals("😀".repeat(25), NetCommunity.cleanName("😀".repeat(30), "whatsapp"))
        assertNull(NetCommunity.cleanName("   ", "whatsapp"))
        assertNull(NetCommunity.cleanName(null, "whatsapp"))
        assertEquals("Text", NetCommunity.cleanDescription("  Text \n"))
        assertEquals(NetCommunity.MAX_TOPIC, NetCommunity.cleanDescription("x".repeat(5000)).length)
    }

    @Test
    fun manageableOnlyWithFeatureAndNetworkCaps() {
        // Vertrag: community.v1 im NetHello (für alle Bridges zusammen) und caps.community des Netzes.
        assertTrue(NetCommunity.supported(listOf("member.v1", NetCommunity.FEATURE), """{"community":true,"statusSend":true}"""))
        assertFalse(NetCommunity.supported(listOf("member.v1"), """{"community":true}"""))
        assertFalse("ohne caps.community nur die Anzeige", NetCommunity.supported(listOf(NetCommunity.FEATURE), null))
        assertFalse(NetCommunity.supported(listOf(NetCommunity.FEATURE), """{"community":false}"""))
        assertFalse(NetCommunity.supported(listOf(NetCommunity.FEATURE), "kaputt"))
        assertTrue(NetCommunity.canCreate(listOf(NetCommunity.FEATURE), """{"community":true}"""))
        // Beitreten: bei WhatsApp nie (whatsmeow nur per Einladungslink) – nur mit community_join in caps.communityCmds.
        assertFalse(NetCommunity.canJoin(listOf(NetCommunity.FEATURE), """{"community":true}"""))
        assertFalse("das alte communityJoin zählt nicht mehr", NetCommunity.canJoin(listOf(NetCommunity.FEATURE), """{"community":true,"communityJoin":true}"""))
        assertTrue(NetCommunity.canJoin(listOf(NetCommunity.FEATURE), """{"community":true,"communityCmds":["community_groups","community_join"]}"""))
    }

    @Test
    fun commandsTheNetworkCanDo() {
        val f = listOf(NetCommunity.FEATURE)
        // Ohne Liste: alles außer community_join (WhatsApp heute).
        assertNull(NetCommunity.commands("""{"community":true}"""))
        assertTrue(NetCommunity.can(NetCommunity.LINK, f, """{"community":true}"""))
        assertFalse(NetCommunity.can(NetCommunity.JOIN, f, """{"community":true}"""))
        // Mit Liste (etwa Matrix-Spaces): nur, was darin steht; Unbekanntes fällt weg.
        val matrix = """{"community":true,"communityCmds":["community_groups","community_join","group_info","quatsch"]}"""
        assertEquals(setOf(NetCommunity.GROUPS, NetCommunity.JOIN, NetCommunity.INFO), NetCommunity.commands(matrix))
        assertTrue(NetCommunity.can(NetCommunity.INFO, f, matrix))
        assertFalse(NetCommunity.can(NetCommunity.LINK, f, matrix))
        assertFalse(NetCommunity.can(NetCommunity.PROMOTE, f, matrix))
        assertFalse(NetCommunity.canCreate(f, matrix))
        assertTrue(NetCommunity.canJoin(f, matrix))
        // Leere Liste: nichts; ohne community.v1 bzw. caps.community: nie.
        assertFalse(NetCommunity.can(NetCommunity.INFO, f, """{"community":true,"communityCmds":[]}"""))
        assertFalse(NetCommunity.can(NetCommunity.INFO, emptyList(), matrix))
        assertFalse(NetCommunity.can(NetCommunity.INFO, f, """{"communityCmds":["group_info"]}"""))
    }

    @Test
    fun meshUpCommunitiesInTheOverview() {
        val c = ConversationEntity(id = "c0ffee00-0000-8000-8000-000000000001", type = ConversationType.COMMUNITY, title = "Sportverein", createdAt = 0, lastActivity = 5, description = "Alles rund um den Verein")
        val annId = "a0000000-0000-8000-8000-000000000001"
        val g1Id = "a0000000-0000-8000-8000-000000000002"
        val g2Id = "a0000000-0000-8000-8000-000000000003"
        fun group(id: String, activity: Long, title: String, parent: String? = c.id, active: Boolean = true) = ChatFixtures.netGroup(id, activity, title).let { r ->
            r.copy(conversation = r.conversation.copy(id = id, type = ConversationType.GROUP, network = null, bridgeKey = null, remoteChatId = null, netKind = null, parentId = parent, active = active))
        }
        val ann = group(annId, 30, "Sportverein")
        val g1 = group(g1Id, 20, "Fußball")
        val stray = group("a0000000-0000-8000-8000-000000000009", 99, "Behauptet nur", parent = c.id)
        val entries = listOf(
            eu.threedns.meshup.data.db.CommunityGroupEntity(c.id, annId, "Sportverein", "", 3, announcement = true, position = 0),
            eu.threedns.meshup.data.db.CommunityGroupEntity(c.id, g1Id, "Fußball", "", 2, announcement = false, position = 1),
            eu.threedns.meshup.data.db.CommunityGroupEntity(c.id, g2Id, "Tennis", "", 7, announcement = false, position = 2),
        )
        val blocks = NetCommunity.overview(emptyList(), listOf(stray, g1, ann), listOf(c), entries)
        assertEquals(1, blocks.size)
        assertEquals(annId, blocks[0].announcements?.conversation?.id)
        assertEquals("nur Gruppen, die beide Seiten nennen", listOf("Fußball"), blocks[0].groups.map { it.conversation.title })
        assertTrue(NetCommunity.isMesh(blocks[0].space))
        assertEquals("Alles rund um den Verein", NetCommunity.topicOf(blocks[0].space))
        // Seite: beigetretene aus der Chatliste, nicht beigetretene laut Community-Stand (mit Mitgliederzahl), Angefragtes erkennbar.
        val pending = g2Id to ConversationEntity(id = g2Id, type = ConversationType.GROUP, createdAt = 0, lastActivity = 0, groupVersion = 0, active = false)
        val chats = mapOf(annId to ann.conversation.copy(groupVersion = 5), g1Id to g1.conversation.copy(groupVersion = 5), pending)
        val remote = NetCommunity.meshGroups(entries, chats)
        assertEquals(listOf(true, true, false), remote.map { it.joined })
        assertTrue(remote[2].pending)
        val list = NetCommunity.entries(blocks[0], remote, "Gruppe") { it.conversation.title.orEmpty() }
        assertEquals(listOf(annId, g1Id, "r:$g2Id"), list.map { it.key })
        assertTrue(list[0].announcement)
        assertEquals(7, list[2].remote?.members)
    }

    @Test
    fun pictureForGroupInfo() {
        val jpeg = java.util.Base64.getEncoder().encodeToString(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2))
        val png = java.util.Base64.getEncoder().encodeToString(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10))
        assertTrue(NetCommunity.avatarOk(jpeg))
        assertTrue(NetCommunity.avatarOk(png))
        assertTrue("leer = entfernen", NetCommunity.avatarOk(""))
        assertFalse(NetCommunity.avatarOk(java.util.Base64.getEncoder().encodeToString("GIF89a".toByteArray())))
        assertFalse(NetCommunity.avatarOk("kein base64!"))
        val big = ByteArray(NetCommunity.MAX_AVATAR_BYTES + 1).also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte() }
        assertFalse("höchstens 512 KiB", NetCommunity.avatarOk(java.util.Base64.getEncoder().encodeToString(big)))
        assertEquals("""{"chatId":"!g:b","avatar":""}""", NetCommunity.infoArgs("!g:b", null, null, "").toString())
        assertEquals(R.string.community_error_too_large, NetCommunity.errorText("too_large", "zu groß")?.res)
    }

    @Test
    fun errorsOfTheBridge() {
        assertEquals(R.string.community_error_unsupported, NetCommunity.errorText("unsupported", null)?.res)
        assertEquals(R.string.community_error_not_admin, NetCommunity.errorText("not_admin", "")?.res)
        assertEquals("Nur Admins der Community", NetCommunity.errorText("not_admin", "Nur Admins der Community")?.bridgeMessage)
        // Die Meldung des Gateways für eine Bridge ohne Feature nicht wörtlich.
        assertNull(NetCommunity.errorText("unsupported", "Bridge kann das nicht (community.v1)")?.bridgeMessage)
        assertEquals(R.string.community_error_not_found, NetCommunity.errorText("not_found", null)?.res)
        assertEquals(R.string.community_error_failed, NetCommunity.errorText("bad_request", null)?.res)
        assertNull(NetCommunity.errorText("rate_limited", null))
    }

    @Test
    fun promoteAndDemoteMembers() {
        val caps = NetCaps.parse("""{"member_actions":{"invite":2,"kick":2}}""")
        val o = NetMembers.options(supported = true, group = true, active = true, caps = caps, role = NetMembers.Role.ADMIN, community = true)
        assertTrue(o.admins)
        assertEquals(listOf("kick", "invite", "revoke", "promote", "demote"), o.list())
        assertEquals(listOf("promote", "kick"), NetMembers.actionsFor(o, mine = false, banned = false, admin = false))
        assertEquals(listOf("demote", "kick"), NetMembers.actionsFor(o, mine = false, banned = false, admin = true))
        assertTrue(NetMembers.actionsFor(o, mine = true, banned = false, admin = true).isEmpty())
        // Ohne community.v1 bzw. als einfaches Mitglied nicht; „promote“ in member_actions geht auch ohne.
        assertFalse(NetMembers.options(true, true, true, caps, NetMembers.Role.ADMIN).admins)
        assertFalse(NetMembers.options(true, true, true, caps, NetMembers.Role.MEMBER, community = true).admins)
        assertTrue(NetMembers.options(true, true, true, NetCaps.parse("""{"member_actions":{"promote":2}}"""), NetMembers.Role.UNKNOWN).admins)
        assertFalse("braucht member.v1", NetMembers.options(false, true, true, caps, NetMembers.Role.ADMIN, community = true).admins)
        assertTrue(NetMembers.isAction("promote") && NetMembers.isAction("demote"))
        assertTrue(NetMembers.settled(NetMembers.PROMOTE, "a", setOf("a"), emptySet(), admins = setOf("a")))
        assertFalse(NetMembers.settled(NetMembers.PROMOTE, "a", setOf("a"), emptySet(), admins = emptySet()))
        assertTrue(NetMembers.settled(NetMembers.DEMOTE, "a", setOf("a"), emptySet(), admins = emptySet()))
        assertEquals(R.string.net_member_promote_failed, NetMembers.failedRes(NetMembers.PROMOTE))
        assertEquals(R.string.net_member_demote_failed, NetMembers.failedRes(NetMembers.DEMOTE))
        assertEquals(R.string.net_member_error_not_allowed, NetMembers.errorText(NetMembers.PROMOTE, "not_admin", null)?.res)
        assertEquals(
            """{"chatId":"!g:b","member":"@x:y","action":"promote"}""",
            NetMembers.args("!g:b", "@x:y", NetMembers.PROMOTE).toString(),
        )
    }

    // ---------------------------------------------------------------- Bridge-Link 1.29 / DB 55

    @Test
    fun removeOnlyWhereTheNetworkNamesIt() {
        val f = listOf(NetCommunity.FEATURE)
        // Ohne communityCmds (WhatsApp): kein Entfernen aus der Community – whatsmeow hat keinen belastbaren Weg.
        assertFalse(NetCommunity.can(NetCommunity.REMOVE, f, """{"community":true}"""))
        // Matrix nennt „remove“ ab 1.29.
        assertTrue(NetCommunity.can(NetCommunity.REMOVE, f, """{"community":true,"communityCmds":["community_groups","remove"]}"""))
        assertEquals(setOf(NetCommunity.REMOVE), NetCommunity.commands("""{"community":true,"communityCmds":["remove"]}"""))
        // Ohne community.v1 nie.
        assertFalse(NetCommunity.can(NetCommunity.REMOVE, emptyList(), """{"community":true,"communityCmds":["remove"]}"""))
    }

    @Test
    fun groupPicturesOfGroupsIAmNotIn() {
        val data = Json.parseToJsonElement(
            """{"groups":[{"id":"!a:x","name":"Lauftreff","joined":false,"avatar":"mxc://meshup.local/abc"},""" +
                """{"id":"!b:x","name":"ohne Bild","joined":false},{"id":"!c:x","name":"kaputt","joined":false,"avatar":"https://x/y.jpg"}]}""",
        ).jsonObject
        val groups = NetCommunity.parseGroups(data, ChatFixtures.BRIDGE)
        assertEquals(listOf("mxc://meshup.local/abc", null, null), groups.map { it.avatar })
        // MeshUp: der Pfad des Vorschaubilds aus dem Community-Stand.
        val entry = eu.threedns.meshup.data.db.CommunityGroupEntity("c", "g", "Lauftreff", "", 4, announcement = false, position = 1, avatarHash = "ab".repeat(16), avatarPath = "/x/cg_c_g_abc.jpg")
        assertEquals("/x/cg_c_g_abc.jpg", NetCommunity.meshGroups(listOf(entry), emptyMap()).single().avatar)
    }
}
