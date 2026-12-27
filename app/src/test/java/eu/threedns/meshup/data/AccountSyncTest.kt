package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.OwnSettingInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 4: Konto-Einstellungen im Abgleich – genau die, die auch beim Koppeln mitkommen; was je Gerät bleibt,
 * hat keinen Namen. Je Name gewinnt die letzte Änderung.
 */
class AccountSyncTest {
    private val anna = KeyPair.generate().publicKey.toHex()
    private val ben = KeyPair.generate().publicKey.toHex()

    @Test
    fun everyAccountSettingRoundTrips() {
        val changed = AppSettings(
            readReceipts = false,
            typingIndicators = false,
            profilePhotoVisibility = Visibility.CONTACTS,
            aboutVisibility = Visibility.NOBODY,
            lastSeenVisibility = Visibility.NOBODY,
            onlineVisibility = OnlineVisibility.SAME_AS_LAST_SEEN,
            groupsAddPolicy = Visibility.CONTACTS,
            silenceUnknownCallers = true,
            defaultDisappearingMs = 7 * 24 * 3600_000L,
            linkPreviews = false,
            mapPreviews = false,
            storyPrivacy = StoryPrivacy.EXCEPT,
            storyExcept = setOf(anna, ben),
            storyOnly = setOf(ben),
            storyAllowSave = false,
            storyMuted = setOf(anna),
            away = OwnAway(Away(1_000, 2_000, "Weg, bis bald"), 5),
        )
        var target = AppSettings()
        for (key in AccountSync.KEYS + AccountSync.storyMutedKey(anna)) {
            val value = AccountSync.encode(changed, key)!!
            target = AccountSync.decode(target, key, value)!!
        }
        assertEquals(changed, target)
    }

    @Test
    fun theSyncedSetIsExactlyWhatPairingTransfers() {
        // Alles, was AccountSettings (Koppeln) an Einstellungen trägt, außer Profil und Push-Adresse des Hauptgeräts.
        val pairing = setOf(
            "readReceipts", "typingIndicators", "profilePhotoVisibility", "aboutVisibility", "lastSeenVisibility", "onlineVisibility",
            "groupsAddPolicy", "silenceUnknownCallers", "defaultDisappearingMs", "linkPreviews", "mapPreviews", "storyPrivacy",
            "storyExcept", "storyOnly", "storyAllowSave", "away",
        )
        assertEquals(pairing, AccountSync.KEYS.toSet())
        assertTrue(AccountSync.isSynced(AccountSync.storyMutedKey(anna)))
    }

    @Test
    fun deviceSettingsStayOnTheirDevice() {
        // Transporte, Hintergrund und Push, Benachrichtigungen, Design, Medienqualität, App-Sperre, Computer, Funk, Notruf.
        val local = listOf(
            "lanEnabled", "bluetoothEnabled", "relayEnabled", "meshNodesEnabled", "runInBackground", "pushEnabled", "fcmEnabled",
            "notifications", "theme", "accentColor", "dynamicColor", "wallpaperPath", "mediaQuality", "appLock", "appLockAfterMs",
            "desktopKeepConnected", "radioEnabled", "sosEnabled", "emergencyContacts", "enterToSend",
            "reactionNotificationsDirect", "widgetPreviews", "discoveryPhone",
        )
        for (key in local) {
            assertFalse(key, AccountSync.isSynced(key))
            assertNull(key, AccountSync.encode(AppSettings(), key))
            assertNull(key, AccountSync.decode(AppSettings(), key, "1"))
        }
        // Ein unbekannter Name von einer späteren Version: überlesen.
        val applied = AccountSync.apply(AppSettings(), listOf(OwnSettingInfo("future", "1", 5), OwnSettingInfo("theme", "2", 5)), clock = { null })
        assertEquals(AppSettings(), applied.settings)
        assertTrue(applied.won.isEmpty())
    }

    @Test
    fun invalidValuesAreIgnored() {
        val s = AppSettings()
        assertNull(AccountSync.decode(s, AccountSync.READ_RECEIPTS, "ja"))
        assertNull(AccountSync.decode(s, AccountSync.PHOTO_VISIBILITY, "3"))
        assertNull(AccountSync.decode(s, AccountSync.GROUPS_ADD, "2"))
        assertNull(AccountSync.decode(s, AccountSync.DEFAULT_TIMER, "-1"))
        assertNull(AccountSync.decode(s, AccountSync.DEFAULT_TIMER, (IncomingHandler.MAX_TIMER_MS + 1).toString()))
        assertNull(AccountSync.decode(s, AccountSync.STORY_EXCEPT, "abc,def"))
        assertNull(AccountSync.decode(s, AccountSync.storyMutedKey("kein-schluessel"), "1"))
        assertEquals(emptySet<String>(), AccountSync.decode(s.copy(storyOnly = setOf(anna)), AccountSync.STORY_ONLY, "")!!.storyOnly)
    }

    @Test
    fun theLatestChangeWinsPerSetting() {
        val clocks = mutableMapOf(AccountSync.READ_RECEIPTS to 100L)
        // Älter als die gespeicherte: bleibt. Neuer: gilt. Doppelt im selben Abgleich: die neuere.
        val applied = AccountSync.apply(
            AppSettings(),
            listOf(
                OwnSettingInfo(AccountSync.READ_RECEIPTS, "0", 90),
                OwnSettingInfo(AccountSync.LINK_PREVIEWS, "0", 120),
                OwnSettingInfo(AccountSync.LINK_PREVIEWS, "1", 110),
            ),
            clock = { clocks[it] },
        )
        assertTrue(applied.settings.readReceipts)
        assertFalse(applied.settings.linkPreviews)
        assertEquals(mapOf(AccountSync.LINK_PREVIEWS to 120L), applied.won)
        // Derselbe Abgleich noch einmal mit der gemerkten Uhr: nichts.
        clocks.putAll(applied.won)
        assertTrue(AccountSync.apply(applied.settings, listOf(OwnSettingInfo(AccountSync.LINK_PREVIEWS, "0", 120)), clock = { clocks[it] }).won.isEmpty())
    }

    @Test
    fun mutingStoriesOfDifferentContactsOnTwoDevicesKeepsBoth() {
        // A schaltet Anna stumm, B zur selben Zeit Ben – je Kontakt ein eigener Eintrag, beide gelten überall.
        val fromA = OwnSettingInfo(AccountSync.storyMutedKey(anna), "1", 10)
        val fromB = OwnSettingInfo(AccountSync.storyMutedKey(ben), "1", 10)
        val onA = AccountSync.apply(AppSettings(storyMuted = setOf(anna)), listOf(fromB), clock = { null }).settings
        val onB = AccountSync.apply(AppSettings(storyMuted = setOf(ben)), listOf(fromA), clock = { null }).settings
        assertEquals(setOf(anna, ben), onA.storyMuted)
        assertEquals(onA.storyMuted, onB.storyMuted)
        // Wieder laut auf einem Gerät: nur dieser Kontakt.
        val unmuted = AccountSync.apply(onA, listOf(OwnSettingInfo(AccountSync.storyMutedKey(anna), "0", 11)), clock = { null }).settings
        assertEquals(setOf(ben), unmuted.storyMuted)
    }
}
