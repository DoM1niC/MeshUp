package eu.threedns.meshup.contact

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Community-Links (meshup://community?…): eigenes Präfix, Rundreise, kaputte Links und das Auffinden in einem Text. */
class CommunityInviteTest {
    private val admin = KeyPair.generate().publicKey
    private val communityId = CommunityCodec.communityId(admin, ByteArray(16) { 1 })
    private val groupId = GroupStateCodec.groupId(admin, ByteArray(16) { 2 })
    private val invite = CommunityInvite(communityId, groupId, "ab".repeat(16), admin.toHex(), "Sportverein & Co.")

    @Test
    fun roundTrip() {
        val uri = invite.toUri()
        assertEquals(true, uri.startsWith("meshup://community?c="))
        assertEquals(invite, CommunityInvite.parse(uri))
        assertEquals(GroupInvite(groupId, "ab".repeat(16), admin.toHex(), "Sportverein & Co."), CommunityInvite.parse(uri)!!.group)
    }

    @Test
    fun linksDoNotMix() {
        assertNull("ein Gruppenlink ist kein Community-Link", CommunityInvite.parse(invite.group.toUri()))
        assertNull("ein Community-Link ist kein Gruppenlink", GroupInvite.parse(invite.toUri()))
    }

    @Test
    fun brokenLinks() {
        val uri = invite.toUri()
        assertNull(CommunityInvite.parse("meshup://community?g=$groupId"))
        assertNull(CommunityInvite.parse(uri.replace("c=$communityId", "c=0b6e1d0c-1c33-4f2b-9a77-2f3c1d4e5f60")))
        assertNull(CommunityInvite.parse(uri.replace("g=$groupId", "g=kaputt")))
        assertNull(CommunityInvite.parse(uri.replace("g=$groupId", "g=$communityId")))
        assertNull(CommunityInvite.parse(uri.replace(Regex("s=[^&]+"), "s=AAAA")))
        assertNull(CommunityInvite.parse(uri.replace(Regex("a=[^&]+"), "a=AAAA")))
        assertNull(CommunityInvite.parse("https://example.org/?c=$communityId"))
    }

    @Test
    fun nameIsShortenedAndOptional() {
        val long = invite.copy(name = "x".repeat(200))
        assertEquals(64, CommunityInvite.parse(long.toUri())!!.name.length)
        val uri = invite.toUri().substringBefore("&n=")
        assertEquals("", CommunityInvite.parse(uri)!!.name)
    }

    @Test
    fun findsTheLinkInText() {
        val text = "Komm dazu!\n${invite.toUri()}\nBis bald"
        assertEquals(invite, CommunityInvite.find(text))
        assertNull(CommunityInvite.find("nur ${invite.group.toUri()}"))
    }
}
