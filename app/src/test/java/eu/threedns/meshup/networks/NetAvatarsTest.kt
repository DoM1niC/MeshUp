package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.ExtContactEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Profilbilder in WhatsApp-Gruppen (Fehlerbericht „Schweden 2026“: Tom, Max und Steven nur mit Initialen): Die Bilder der
 * Teilnehmer liegen bei den Kontakten im Netz (ext_contacts), Gruppeninfo und Verlauf müssen sie dort finden und holen.
 */
class NetAvatarsTest {
    private val bridge = "0f755c8482a01c7614362811728c17161c11c1c6c8c8bdadd37d091410e81030"
    private val me = "ab".repeat(32)
    private val tom = NetIds.ghost(bridge, "whatsapp", "@whatsapp_lid-152321115852933:bridge.meshup.invalid")
    private val max = NetIds.ghost(bridge, "whatsapp", "@whatsapp_lid-125744059527177:bridge.meshup.invalid")
    private val steven = NetIds.ghost(bridge, "whatsapp", "@whatsapp_lid-26963838279911:bridge.meshup.invalid")

    private fun ghost(id: String, avatar: String? = "mxc://bridge.meshup.invalid/d_gk$id", path: String? = null) =
        ExtContactEntity(id = id, bridgeKey = bridge, network = "whatsapp", remoteUserId = id, name = id, avatar = avatar, avatarPath = path, updatedAt = 1)

    @Test
    fun netGroupSendersGetTheMembersPictures() {
        val members = NetAvatars.merge(emptyMap(), mapOf(tom to ghost(tom, path = "/a/tom.jpg"), max to ghost(max, path = "/a/max.jpg")))
        // Netz-Gruppe: Chat über die Bridge ohne Gegenüber – das Bild steht am Absender wie in MeshUp-Gruppen.
        val shown = NetAvatars.senderAvatars(ConversationType.NETWORK, null, members, null)
        assertEquals("/a/tom.jpg", shown[tom])
        assertEquals("/a/max.jpg", shown[max])
        // MeshUp-Gruppe wie bisher, Einzelchats (auch im Netz) zeigen das Gegenüber.
        assertEquals(members, NetAvatars.senderAvatars(ConversationType.GROUP, null, members, null))
        assertEquals(mapOf(tom to "/a/tom.jpg"), NetAvatars.senderAvatars(ConversationType.NETWORK, tom, members, "/a/tom.jpg"))
        assertEquals(mapOf("" to null), NetAvatars.senderAvatars(ConversationType.DIRECT, null, members, null))
    }

    @Test
    fun picturesOfContactsInTheNetworkCount() {
        val contacts = mapOf(me to "/a/me.jpg", "cd".repeat(32) to null)
        val merged = NetAvatars.merge(contacts, mapOf(tom to ghost(tom, path = "/a/tom.jpg"), steven to ghost(steven)))
        assertEquals("/a/tom.jpg", merged[tom])
        assertTrue(steven in merged)
        assertNull(merged[steven])
        assertEquals("/a/me.jpg", merged[me])
        // Ohne Kontakte im Netz bleibt alles wie bisher.
        assertEquals(contacts, NetAvatars.merge(contacts, emptyMap()))
        // Hat ein Schlüssel beides, gilt das MeshUp-Bild – fehlt es dort, das aus dem Netz.
        assertEquals("/a/me.jpg", NetAvatars.merge(mapOf(me to "/a/me.jpg"), mapOf(me to ghost(me, path = "/a/x.jpg")))[me])
        assertEquals("/a/x.jpg", NetAvatars.merge(mapOf(me to null), mapOf(me to ghost(me, path = "/a/x.jpg")))[me])
    }

    @Test
    fun onlyMissingPicturesAreFetched() {
        val exists = { path: String -> path == "/a/da.jpg" }
        assertTrue(NetAvatars.missing(ghost(tom), exists))
        // Datei weg (etwa Speicher geleert): neu holen.
        assertTrue(NetAvatars.missing(ghost(tom, path = "/a/weg.jpg"), exists))
        assertFalse(NetAvatars.missing(ghost(tom, path = "/a/da.jpg"), exists))
        // Ohne Bild im Netz bzw. mit fremder URI gibt es nichts zu holen.
        assertFalse(NetAvatars.missing(ghost(tom, avatar = null), exists))
        assertFalse(NetAvatars.missing(ghost(tom, avatar = "https://example.org/x.jpg"), exists))
    }

    @Test
    fun netIdsSkipMeshUpKeysAndDuplicates() {
        assertEquals(listOf(max, steven, tom).sorted(), NetAvatars.netIds(listOf(tom, me, max, tom, steven, me)))
        assertEquals(emptyList<String>(), NetAvatars.netIds(listOf(me)))
        assertTrue(NetAvatars.isNetGroup(ConversationType.NETWORK, null))
        assertFalse(NetAvatars.isNetGroup(ConversationType.NETWORK, tom))
        assertFalse(NetAvatars.isNetGroup(ConversationType.GROUP, null))
        assertFalse(NetAvatars.isNetGroup(null, null))
    }

    /**
     * Der Fall aus dem Fehlerbericht: Tom, Max und Steven sind nur Mitglieder der Gruppe (kein Einzelchat) – sie stehen als
     * Ghosts in ext_contacts, die Bilder hat die App schon geholt. Gruppeninfo (App und Computer) und Verlauf (App:
     * ChatViewModel.memberAvatars → ChatScreen, Computer: senderAvatarsOf) zeigen sie.
     */
    @Test
    fun pureGroupMembersGetTheirPicturesEverywhere() {
        val members = listOf(me, tom, max, steven)
        val ext = listOf(ghost(tom, path = "/a/tom.jpg"), ghost(max, path = "/a/max.jpg"), ghost(steven)).associateBy { it.id }
        val isMine = { key: String -> key == me }
        // Gruppeninfo (NetInfoScreen, DesktopApi.netChatInfo): Bild je Teilnehmer, bei sich selbst das eigene.
        val info = NetAvatars.memberPictures(members, isMine, "/a/me.jpg", ext)
        assertEquals(mapOf(me to "/a/me.jpg", tom to "/a/tom.jpg", max to "/a/max.jpg", steven to null), info)
        // Ohne eigenes Profilbild bzw. ohne Ghost (noch nicht gemeldet): Initialen.
        assertNull(NetAvatars.memberPictures(members, isMine, null, ext)[me])
        assertNull(NetAvatars.memberPictures(members, isMine, "/a/me.jpg", emptyMap())[tom])

        // Verlauf in der App: die Kontakte im Netz der Mitglieder und Absender (keine MeshUp-Kontakte) …
        val ids = NetAvatars.netIds(members + listOf(tom, max))
        assertEquals(listOf(max, steven, tom).sorted(), ids)
        val memberAvatars = NetAvatars.merge(emptyMap(), ids.mapNotNull { ext[it] }.associateBy { it.id })
        // … und am Absender jeder Nachricht der Netz-Gruppe ihr Bild.
        val shown = NetAvatars.senderAvatars(ConversationType.NETWORK, null, memberAvatars, null)
        assertEquals("/a/tom.jpg", shown[tom])
        assertEquals("/a/max.jpg", shown[max])
        assertNull(shown[steven])

        // Verlauf am Computer: nur Absender mit Bild, MeshUp-Kontakte wie bisher aus den Kontakten.
        val meshUp = "cd".repeat(32)
        val desktop = NetAvatars.senderPictures(listOf(tom, max, steven, meshUp), mapOf(meshUp to "/a/cd.jpg"), ext)
        assertEquals(mapOf(tom to "/a/tom.jpg", max to "/a/max.jpg", meshUp to "/a/cd.jpg"), desktop)
    }

    @Test
    fun pictureOfPrefersOwnProfileThenMeshUpContactThenNetwork() {
        val x = ghost(tom, path = "/a/tom.jpg")
        assertEquals("/a/me.jpg", NetAvatars.pictureOf(true, "/a/me.jpg", "/a/c.jpg", x))
        // Anonym in einer Gruppe: kein eigenes Bild (der Aufrufer gibt dann keins mit), auch kein fremdes.
        assertNull(NetAvatars.pictureOf(true, null, "/a/c.jpg", x))
        assertEquals("/a/c.jpg", NetAvatars.pictureOf(false, "/a/me.jpg", "/a/c.jpg", x))
        assertEquals("/a/tom.jpg", NetAvatars.pictureOf(false, "/a/me.jpg", null, x))
        assertNull(NetAvatars.pictureOf(false, "/a/me.jpg", null, ghost(tom)))
        assertNull(NetAvatars.pictureOf(false, "/a/me.jpg", null, null))
    }

    /** Neue Nachricht einer Netz-Gruppe: Bild des Absenders nur holen, wenn eine Benachrichtigung es zeigen kann. */
    @Test
    fun senderPictureOnArrivalOnlyWhereItIsNotified() {
        assertTrue(NetAvatars.fetchOnArrival(group = true, fromMe = false, quiet = false, muted = false))
        // Stumm (in MeshUp bzw. laut Bridge still), Verlauf, eigene Nachrichten, Einzelchats: nicht.
        assertFalse(NetAvatars.fetchOnArrival(group = true, fromMe = false, quiet = false, muted = true))
        assertFalse(NetAvatars.fetchOnArrival(group = true, fromMe = false, quiet = true, muted = false))
        assertFalse(NetAvatars.fetchOnArrival(group = true, fromMe = true, quiet = false, muted = false))
        assertFalse(NetAvatars.fetchOnArrival(group = false, fromMe = false, quiet = false, muted = false))
    }

    @Test
    fun largeGroupsAreQueriedInChunks() = runTest {
        val ids = (1..1100).map { NetIds.ghost(bridge, "whatsapp", "@whatsapp_lid-$it:bridge.meshup.invalid") }.sorted()
        val asked = mutableListOf<List<String>>()
        val list = NetAvatars.observe(ids) { chunk ->
            asked += chunk
            flowOf(chunk.map { ghost(it) })
        }.first()
        assertEquals(ids, list.map { it.id })
        assertTrue(asked.all { it.size <= NetAvatars.QUERY_CHUNK })
        assertEquals(3, asked.size)
        assertEquals(emptyList<ExtContactEntity>(), NetAvatars.observe(emptyList()) { error("keine Abfrage ohne IDs") }.first())
    }
}
