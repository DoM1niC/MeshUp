package eu.threedns.meshup.networks

import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.data.OnlineVisibility
import eu.threedns.meshup.data.Visibility
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.NetPresence
import eu.threedns.meshup.mesh.protocol.NetWatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Online-Status über eine Bridge (Bridge-Link 1.4): wann ausgetauscht wird, was der Kopf eines Netz-Einzelchats zeigt und
 * wie „schaut hin“ an- und abgemeldet wird.
 */
class NetPresenceRulesTest {
    private val everyone = AppSettings()

    @Test
    fun exchangeFollowsTheSwitchAndOwnPrivacy() {
        assertTrue("Standard an", NetPresenceRules.allowed(everyone))
        assertFalse(NetPresenceRules.allowed(everyone.copy(netPresence = false)))
        // „Zuletzt online“ niemand, „online“ wie „zuletzt online“: in MeshUp nie online – dann auch im Netz nicht.
        assertFalse(NetPresenceRules.allowed(everyone.copy(lastSeenVisibility = Visibility.NOBODY, onlineVisibility = OnlineVisibility.SAME_AS_LAST_SEEN)))
        // „Zuletzt online“ niemand, „online“ für alle: online zeigen ja.
        assertTrue(NetPresenceRules.allowed(everyone.copy(lastSeenVisibility = Visibility.NOBODY, onlineVisibility = OnlineVisibility.EVERYONE)))
        assertTrue(NetPresenceRules.allowed(everyone.copy(lastSeenVisibility = Visibility.CONTACTS)))
    }

    @Test
    fun headerLineLikeMeshUpContacts() {
        val online = NetPresenceView(online = true, lastSeen = 0, at = 1000)
        val seen = NetPresenceView(online = false, lastSeen = 1_791_090_720_000, at = 1000)
        val hidden = NetPresenceView(online = false, lastSeen = 0, at = 1000)
        assertEquals(NetPresenceRules.Line.Online(), NetPresenceRules.line(online, 0, everyone))
        assertEquals(NetPresenceRules.Line.LastSeen(1_791_090_720_000), NetPresenceRules.line(seen, 5, everyone))
        // Bekannt, aber verborgen: nichts – nicht das alte gemerkte „zuletzt online“.
        assertEquals(NetPresenceRules.Line.Nothing, NetPresenceRules.line(hidden, 1_700_000_000_000, everyone))
        // Unbekannt (noch keine Meldung): das gemerkte „zuletzt online“ des Kontakts.
        assertEquals(NetPresenceRules.Line.LastSeen(1_700_000_000_000), NetPresenceRules.line(null, 1_700_000_000_000, everyone))
        assertEquals(NetPresenceRules.Line.Nothing, NetPresenceRules.line(null, 0, everyone))
        // Gegenseitig: Wer „zuletzt online“ verbirgt, sieht es auch hier nicht – „online“ nur mit „online“ für alle.
        val noLastSeen = everyone.copy(lastSeenVisibility = Visibility.NOBODY, onlineVisibility = OnlineVisibility.EVERYONE)
        assertEquals(NetPresenceRules.Line.Online(), NetPresenceRules.line(online, 0, noLastSeen))
        assertEquals(NetPresenceRules.Line.Nothing, NetPresenceRules.line(seen, 0, noLastSeen))
        val nothing = noLastSeen.copy(onlineVisibility = OnlineVisibility.SAME_AS_LAST_SEEN)
        assertEquals(NetPresenceRules.Line.Nothing, NetPresenceRules.line(online, 0, nothing))
    }

    @Test
    fun storedLastSeenOnlyWithoutLivePresence() {
        // Netz mit Live-Status (WhatsApp, Steam): bis zur ersten Meldung nichts – kein womöglich veraltetes „zuletzt online“.
        assertEquals(0L, NetPresenceRules.stored(1_700_000_000_000, live = true))
        assertEquals(NetPresenceRules.Line.Nothing, NetPresenceRules.line(null, NetPresenceRules.stored(1_700_000_000_000, live = true), everyone))
        // Ohne Live-Status bleibt das gemerkte.
        assertEquals(1_700_000_000_000, NetPresenceRules.stored(1_700_000_000_000, live = false))
    }

    @Test
    fun onlyWatchedPeersInNetworksWithoutPresenceForAll() {
        // Steam (presenceAll): immer.
        assertTrue(NetPresenceRules.accept(all = true, watched = false))
        // WhatsApp: nur, solange jemand in den Chat schaut – sonst bliebe ein „online“ ohne „offline“ stehen.
        assertTrue(NetPresenceRules.accept(all = false, watched = true))
        assertFalse(NetPresenceRules.accept(all = false, watched = false))
        // Netz (noch) unbekannt: annehmen.
        assertTrue(NetPresenceRules.accept(all = null, watched = false))
    }

    @Test
    fun lostBridgeForgetsItsPresence() {
        val view = NetPresenceView(online = true, lastSeen = 0, at = 1000, status = "away", activity = "Counter-Strike 2")
        val steam = "0f755c84aa" + "0".repeat(54)
        val other = "1a2b3c4d" + "0".repeat(56)
        val m = mapOf(
            NetIds.ghost(steam, "steam", "@steam_1:bridge.meshup.invalid") to view,
            NetIds.ghost(other, "whatsapp", "@whatsapp_lid-1:bridge.meshup.invalid") to view,
        )
        assertEquals(setOf(NetIds.ghost(other, "whatsapp", "@whatsapp_lid-1:bridge.meshup.invalid")), NetPresenceRules.withoutBridge(m, steam).keys)
        // Nichts von dieser Bridge: dieselbe Map (kein neuer Stand für die Oberfläche).
        val rest = NetPresenceRules.withoutBridge(m, steam)
        assertTrue(rest === NetPresenceRules.withoutBridge(rest, steam))
    }

    @Test
    fun listDotOnlyWhenTheHeaderSaysOnline() {
        val online = NetPresenceView(online = true, lastSeen = 0, at = 1000)
        assertTrue(NetPresenceRules.isOnline(online, everyone))
        assertFalse("unbekannt", NetPresenceRules.isOnline(null, everyone))
        assertFalse("offline", NetPresenceRules.isOnline(online.copy(online = false, lastSeen = 5), everyone))
        // Austausch aus bzw. eigener Online-Status verborgen: auch kein Punkt.
        assertFalse(NetPresenceRules.isOnline(online, everyone.copy(netPresence = false)))
        assertFalse(NetPresenceRules.isOnline(online, everyone.copy(lastSeenVisibility = Visibility.NOBODY, onlineVisibility = OnlineVisibility.SAME_AS_LAST_SEEN)))
        assertTrue(NetPresenceRules.isOnline(online, everyone.copy(lastSeenVisibility = Visibility.NOBODY, onlineVisibility = OnlineVisibility.EVERYONE)))
    }

    @Test
    fun incomingPresenceIsClamped() {
        val now = 1_791_090_800_000
        val ghost = "@whatsapp_lid-227100908883975:bridge.meshup.invalid"
        // Online trägt keine Zeit; Zeiten aus der Zukunft gibt es nicht; ohne Zeitpunkt der Bridge gilt jetzt.
        assertEquals(NetPresenceView(true, 0, 1_791_090_700_000), NetPresenceRules.view(NetPresence(ghost, online = true, lastSeen = 5, at = 1_791_090_700_000), now))
        assertEquals(NetPresenceView(false, now, now), NetPresenceRules.view(NetPresence(ghost, lastSeen = now + 60_000, at = now + 1), now))
        assertEquals(NetPresenceView(false, 0, now), NetPresenceRules.view(NetPresence(ghost), now))
    }

    @Test
    fun watchPlanStartsAndStops() {
        val a = "x:0f755c84:chatA"
        val b = "x:0f755c84:chatB"
        assertEquals(NetPresenceRules.Plan(listOf(a), emptyList()), NetPresenceRules.plan(emptyMap(), mapOf(a to 1)))
        assertEquals(NetPresenceRules.Plan(emptyList(), emptyList()), NetPresenceRules.plan(mapOf(a to 1), mapOf(a to 1)))
        assertEquals(NetPresenceRules.Plan(listOf(b), listOf(a)), NetPresenceRules.plan(mapOf(a to 1), mapOf(b to 2)))
        // Anderes Ziel (etwa eine andere Bridge): ab- und neu melden.
        assertEquals(NetPresenceRules.Plan(listOf(a), listOf(a)), NetPresenceRules.plan(mapOf(a to 1), mapOf(a to 2)))
        assertEquals(NetPresenceRules.Plan(emptyList(), listOf(a, b)), NetPresenceRules.plan(mapOf(a to 1, b to 2), emptyMap<String, Int>()))
    }

    @Test
    fun framesRoundTrip() {
        val w = NetWatch("!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid", watching = false)
        assertEquals(w, Codec.cbor.decodeFromByteArray(NetWatch.serializer(), Codec.cbor.encodeToByteArray(NetWatch.serializer(), w)))
        val p = NetPresence("@whatsapp_lid-1:bridge.meshup.invalid", lastSeen = 42, at = 43)
        assertEquals(p, Codec.cbor.decodeFromByteArray(NetPresence.serializer(), Codec.cbor.encodeToByteArray(NetPresence.serializer(), p)))
    }

    @Test
    fun steamTellsTheGameAndAwayOnlyWhileOnline() {
        val playing = NetPresence("@steam_1:bridge.meshup.invalid", online = true, at = 5, status = "away", activity = "  Counter-Strike 2 ")
        val view = NetPresenceRules.view(playing, now = 10)
        assertEquals("Counter-Strike 2", view.activity)
        assertEquals("away", view.status)
        assertEquals(NetPresenceRules.Line.Online("away", "Counter-Strike 2"), NetPresenceRules.line(view, 0, everyone))
        val offline = NetPresenceRules.view(NetPresence("@steam_1:bridge.meshup.invalid", lastSeen = 3, status = "busy", activity = "Dota 2"), now = 10)
        assertEquals(null, offline.activity)
        assertEquals(null, offline.status)
        val odd = NetPresenceRules.view(NetPresence("@steam_1:bridge.meshup.invalid", online = true, status = "weird", activity = " "), now = 10)
        assertEquals(null, odd.status)
        assertEquals(null, odd.activity)
    }

    @Test
    fun awayHasNoOnlineDotUnlessPlaying() {
        // Steam „abwesend“: im Chat „abwesend“, in der Chatliste kein Punkt „online“ – außer beim Spielen; beschäftigt bleibt online.
        fun view(status: String?, activity: String? = null) =
            NetPresenceRules.view(NetPresence("@steam_1:bridge.meshup.invalid", online = true, at = 5, status = status, activity = activity), now = 10)
        assertFalse(NetPresenceRules.isOnline(view("away"), everyone))
        assertEquals(NetPresenceRules.Line.Online("away"), NetPresenceRules.line(view("away"), 0, everyone))
        assertTrue(NetPresenceRules.isOnline(view("away", "Counter-Strike 2"), everyone))
        assertTrue(NetPresenceRules.isOnline(view("busy"), everyone))
        assertTrue(NetPresenceRules.isOnline(view(null), everyone))
    }

    @Test
    fun steamInfoTextOnlyWhileOnline() {
        val playing = NetPresenceView(online = true, lastSeen = 0, at = 5, activity = "Killing Floor 3")
        val online = NetPresenceView(online = true, lastSeen = 0, at = 5)
        val offline = NetPresenceView(online = false, lastSeen = 1_791_090_720_000, at = 5)
        // Offline, unbekannt bzw. ohne Austausch: kein Spiel von gestern.
        assertEquals(null, NetPresenceRules.about("steam", "Spielt Killing Floor 3", offline, everyone))
        assertEquals(null, NetPresenceRules.about("steam", "Spielt Killing Floor 3", null, everyone))
        assertEquals(null, NetPresenceRules.about("steam", "Im Hauptmenü", online, everyone.copy(netPresence = false)))
        // Online: nicht, was die Zeile darüber schon sagt („spielt Killing Floor 3“) – mehr dazu schon.
        assertEquals(null, NetPresenceRules.about("steam", "Spielt Killing Floor 3", playing, everyone))
        assertEquals(null, NetPresenceRules.about("steam", "killing floor 3", playing, everyone))
        assertEquals("Killing Floor 3 – Welle 4 von 10", NetPresenceRules.about("steam", "Killing Floor 3 – Welle 4 von 10", playing, everyone))
        assertEquals("Im Hauptmenü", NetPresenceRules.about("steam", "Im Hauptmenü", online, everyone))
        // Andere Netze: der Info-Text, wie er ist – auch offline.
        assertEquals("Hey there!", NetPresenceRules.about("whatsapp", "Hey there!", offline, everyone))
        assertEquals("Hey there!", NetPresenceRules.about("telegram", "Hey there!", null, everyone.copy(netPresence = false)))
        assertEquals(null, NetPresenceRules.about("whatsapp", "  ", null, everyone))
    }
}
