package eu.threedns.meshup.networks

import eu.threedns.meshup.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kontakte im Netz blockieren (Bridge-Link 1.21, block.v1, Vertrag link-1.21 §1): Was die App in einem Netz-Einzelchat anbietet
 * (Feature der Bridge, caps.block/blockSpam des Netzes, no_unblock des Chats), wie der Befehl aussieht, was die Antwort sagt und
 * wie Fehler erklärt werden.
 */
class NetBlockTest {

    /** NetNetwork.caps wie in den hellos der Bridges: WhatsApp blockiert, meldet aber nicht; Telegram beides. */
    private val whatsapp = """{"block":true,"presence":true,"contacts":true}"""
    private val telegram = """{"block":true,"blockSpam":true,"search":true}"""
    private val snapchat = """{"contacts":true}"""

    private val dmCaps = NetCaps.parse("""{"reply":2,"reaction":2}""")
    private val noUnblock = NetCaps.parse("""{"reply":2,"no_unblock":true}""")

    @Test
    fun capsOfTheNetworkAndTheChat() {
        assertTrue(NetCaps.block(whatsapp))
        assertFalse(NetCaps.blockSpam(whatsapp))
        assertTrue(NetCaps.block(telegram))
        assertTrue(NetCaps.blockSpam(telegram))
        // Fehlt die Angabe, kann das Netz es nicht.
        assertFalse(NetCaps.block(snapchat))
        assertFalse(NetCaps.block(null))
        assertFalse(NetCaps.blockSpam(""))
        // no_unblock aus den RoomFeatures (als Wahrheitswert; zur Sicherheit auch als Stufe), sonst geht Freigeben.
        assertTrue(noUnblock.noUnblock)
        assertTrue(NetCaps.parse("""{"no_unblock":2}""").noUnblock)
        assertFalse(dmCaps.noUnblock)
        assertFalse(NetCaps.parse(null).noUnblock)
        assertFalse(NetCaps.parse("""{"no_unblock":false}""").noUnblock)
    }

    @Test
    fun offeredOnlyInDirectChatsOfNetworksThatCanBlock() {
        val wa = NetBlock.options(supported = true, networkCaps = whatsapp, dm = true, blocked = false, chat = dmCaps)
        assertEquals(NetBlock.Options(block = true, unblock = true, spam = false, blocked = false), wa)
        assertTrue(wa.action)
        assertFalse(wa.notice)
        // Telegram: „Auch melden“.
        assertTrue(NetBlock.options(true, telegram, dm = true, blocked = false, chat = dmCaps).spam)
        // Bridge ohne block.v1, Netz ohne block, Gruppe: nichts.
        assertEquals(NetBlock.Options.NONE, NetBlock.options(false, whatsapp, dm = true, blocked = false, chat = dmCaps))
        assertEquals(NetBlock.Options.NONE, NetBlock.options(true, snapchat, dm = true, blocked = false, chat = dmCaps))
        assertEquals(NetBlock.Options.NONE, NetBlock.options(true, whatsapp, dm = false, blocked = true, chat = dmCaps))
    }

    @Test
    fun blockedShowsTheNoticeAndUnblockUnlessNoUnblock() {
        val blocked = NetBlock.options(true, whatsapp, dm = true, blocked = true, chat = dmCaps)
        assertTrue(blocked.blocked)
        assertTrue(blocked.notice)
        assertTrue(blocked.unblock)
        assertTrue(blocked.action)
        // no_unblock: Hinweis ja, Freigeben nein – auch kein Menüeintrag.
        val fixed = NetBlock.options(true, telegram, dm = true, blocked = true, chat = noUnblock)
        assertTrue(fixed.notice)
        assertFalse(fixed.unblock)
        assertFalse(fixed.action)
        // Blockieren bleibt in so einem Chat möglich, solange er nicht blockiert ist.
        assertTrue(NetBlock.options(true, telegram, dm = true, blocked = false, chat = noUnblock).action)
        // Ohne Feature (etwa nach einem Wechsel der Bridge): der Hinweis bleibt, nur ohne Freigeben.
        val old = NetBlock.options(false, whatsapp, dm = true, blocked = true, chat = dmCaps)
        assertTrue(old.notice)
        assertFalse(old.action)
    }

    @Test
    fun directChatsOnly() {
        assertTrue(NetBlock.isDm("dm", "x:abcd1234:whatsapp:lid-1"))
        assertTrue(NetBlock.isDm(null, "x:abcd1234:whatsapp:lid-1"))
        assertFalse(NetBlock.isDm("dm", null))
        assertFalse(NetBlock.isDm("group", null))
        assertFalse(NetBlock.isDm("channel", "x:abcd1234:telegram:1"))
    }

    @Test
    fun commandArgsLikeTheContract() {
        assertEquals("""{"chatId":"!dm:bridge.meshup.invalid","block":true}""", NetBlock.args("!dm:bridge.meshup.invalid", true).toString())
        assertEquals("""{"chatId":"!dm:bridge.meshup.invalid","block":true,"reportSpam":true}""", NetBlock.args("!dm:bridge.meshup.invalid", true, reportSpam = true).toString())
        // Beim Freigeben nie melden.
        assertEquals("""{"chatId":"!dm:bridge.meshup.invalid","block":false}""", NetBlock.args("!dm:bridge.meshup.invalid", false, reportSpam = true).toString())
        assertEquals("block", NetBlock.CMD)
        assertEquals("block.v1", NetBlock.FEATURE)
    }

    @Test
    fun resultOfTheBridge() {
        fun data(s: String) = Json.parseToJsonElement(s).jsonObject
        assertEquals(true, NetBlock.resultBlocked(data("""{"chatId":"!dm:x","blocked":true}""")))
        assertEquals(false, NetBlock.resultBlocked(data("""{"chatId":"!dm:x","blocked":false}""")))
        assertNull(NetBlock.resultBlocked(data("""{"chatId":"!dm:x"}""")))
        assertNull(NetBlock.resultBlocked(data("""{"blocked":"ja"}""")))
        assertNull(NetBlock.resultBlocked(null))
    }

    @Test
    fun errorsWithTheMessageOfTheBridge() {
        val spam = NetBlock.errorText("unsupported", "WhatsApp nimmt keine Spam-Meldung an – nicht blockiert")!!
        assertEquals(R.string.net_block_error_unsupported, spam.res)
        assertEquals("WhatsApp nimmt keine Spam-Meldung an – nicht blockiert", spam.bridgeMessage)
        // Die Meldung des Gateways für eine Bridge ohne Feature ist nichts für Menschen.
        assertNull(NetBlock.errorText("unsupported", "Das kann die Bridge nicht (block.v1)")!!.bridgeMessage)
        assertEquals(R.string.net_block_error_not_found, NetBlock.errorText("not_found", null)!!.res)
        assertEquals(R.string.net_block_error_not_allowed, NetBlock.errorText("not_allowed", " ")!!.res)
        // not_logged_in, timeout …: der allgemeine Text.
        assertNull(NetBlock.errorText("not_logged_in", "Bei WhatsApp nicht angemeldet"))
        assertNull(NetBlock.errorText(null, null))
    }
}
