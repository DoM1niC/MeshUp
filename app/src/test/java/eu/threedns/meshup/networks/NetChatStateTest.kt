package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.NetLoginEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chat-Zustand aus dem Netz (Bridge-Link 1.6): Favoriten zusammenführen, „als ungelesen markiert“, Login bei zwei Nummern. */
class NetChatStateTest {

    @Test
    fun favoriteFollowsOnlyChangesInTheNetwork() {
        // Neu im Netz Favorit → auch in MeshUp; im Netz entfernt → auch hier.
        assertTrue(NetChatState.favorite(current = false, lastNet = false, net = true))
        assertFalse(NetChatState.favorite(current = true, lastNet = true, net = false))
        // Unverändert im Netz: ein Favorit nur in MeshUp bleibt, ebenso ein hier entfernter.
        assertTrue(NetChatState.favorite(current = true, lastNet = false, net = false))
        assertFalse(NetChatState.favorite(current = false, lastNet = true, net = true))
        // Bridge kennt die Favoriten nicht (null, ältere Bridge): nichts ändern.
        assertTrue(NetChatState.favorite(current = true, lastNet = true, net = null))
        assertFalse(NetChatState.favorite(current = false, lastNet = false, net = null))
    }

    @Test
    fun markerIsCounterAboveUnreadMessages() {
        // Als ungelesen markiert (Zähler 1, keine ungelesene Nachricht) – auch, wenn danach Neues kam (1 + 2).
        assertTrue(NetChatState.hasMarker(unreadCount = 1, unreadMessages = 0))
        assertTrue(NetChatState.hasMarker(unreadCount = 3, unreadMessages = 2))
        // Nur echtes Ungelesenes bzw. nichts: keine Markierung.
        assertFalse(NetChatState.hasMarker(unreadCount = 2, unreadMessages = 2))
        assertFalse(NetChatState.hasMarker(unreadCount = 0, unreadMessages = 0))
    }

    private fun login(id: String, phone: String? = null, name: String? = null, network: String = "whatsapp") =
        NetLoginEntity(bridgeKey = "b", loginId = id, network = network, remoteName = name, remoteProfile = phone, state = "CONNECTED", updatedAt = 1)

    @Test
    fun loginLabelOnlyWithTwoLoginsOfTheNetwork() {
        val a = login("49350144044", phone = "+49350144044")
        val b = login("4935017672414", phone = "+49 3501 7672414")
        // Ein Login: keine Unterscheidung nötig.
        assertNull(NetChatState.loginLabel("49350144044", "whatsapp", listOf(a)))
        // Ein zweiter Login in einem anderen Netz zählt nicht.
        assertNull(NetChatState.loginLabel("49350144044", "whatsapp", listOf(a, login("tg1", network = "telegram"))))
        // Zwei Nummern: die letzten vier Ziffern.
        assertEquals(NetChatState.LABEL_PREFIX + "4044", NetChatState.loginLabel("49350144044", "whatsapp", listOf(a, b)))
        assertEquals(NetChatState.LABEL_PREFIX + "2414", NetChatState.loginLabel("4935017672414", "whatsapp", listOf(a, b)))
        // Ohne Kennung: Ziffern aus der Login-ID (WhatsApp: die Nummer); ganz ohne Ziffern der Name im Netz.
        assertEquals(NetChatState.LABEL_PREFIX + "2414", NetChatState.loginLabel("4935017672414", "whatsapp", listOf(a, login("4935017672414"))))
        assertEquals("Zweitkonto", NetChatState.loginLabel("x", "whatsapp", listOf(a, login("x", name = "Zweitkonto"))))
        // Login unbekannt (Status-Chat ohne netLogin).
        assertNull(NetChatState.loginLabel(null, "whatsapp", listOf(a, b)))
    }

    @Test
    fun unchangedRowsAreNotWrittenAgain() {
        data class Row(val key: String, val name: String, val admin: Boolean = false)
        val old = listOf(Row("a", "Anna", admin = true), Row("b", "Ben"))
        // Andere Reihenfolge: unverändert.
        assertFalse(NetChatState.rowsChanged(old, listOf(Row("b", "Ben"), Row("a", "Anna", admin = true))) { it.key })
        // Doppelte wie beim Upsert: der letzte zählt.
        assertFalse(NetChatState.rowsChanged(old, listOf(Row("a", "x"), Row("b", "Ben"), Row("a", "Anna", admin = true))) { it.key })
        assertTrue(NetChatState.rowsChanged(old, listOf(Row("a", "Anna"), Row("b", "Ben"))) { it.key })
        assertTrue(NetChatState.rowsChanged(old, listOf(Row("a", "Anna", admin = true))) { it.key })
        assertTrue(NetChatState.rowsChanged(emptyList(), listOf(Row("a", "Anna"))) { it.key })
        assertFalse(NetChatState.rowsChanged(emptyList<Row>(), emptyList()) { it.key })
    }
}
