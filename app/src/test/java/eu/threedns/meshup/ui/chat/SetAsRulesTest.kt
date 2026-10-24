package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.ui.components.CropShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** „Festlegen als …“ im Bildbetrachter: wann es im Menü steht, welche Ziele es gibt und wie zugeschnitten wird. */
class SetAsRulesTest {
    @Test
    fun onlyForStillPhotosThatAreComplete() {
        assertTrue(SetAsRules.offered(animated = false, viewOnce = false, sticker = false, deleted = false, fileReady = true))
        assertFalse(SetAsRules.offered(animated = true, viewOnce = false, sticker = false, deleted = false, fileReady = true))
        assertFalse(SetAsRules.offered(animated = false, viewOnce = true, sticker = false, deleted = false, fileReady = true))
        assertFalse(SetAsRules.offered(animated = false, viewOnce = false, sticker = true, deleted = false, fileReady = true))
        assertFalse(SetAsRules.offered(animated = false, viewOnce = false, sticker = false, deleted = true, fileReady = true))
        // Originalqualität, noch am Laden: Der Betrachter zeigt erst das Vorschaubild.
        assertFalse(SetAsRules.offered(animated = false, viewOnce = false, sticker = false, deleted = false, fileReady = false))
    }

    @Test
    fun groupImagesOnlyForAdminsOfActiveMeshUpGroups() {
        assertTrue(SetAsRules.canEditGroup(ConversationType.GROUP, network = null, active = true, admin = true))
        assertFalse(SetAsRules.canEditGroup(ConversationType.GROUP, network = null, active = true, admin = false))
        assertFalse(SetAsRules.canEditGroup(ConversationType.GROUP, network = null, active = false, admin = true))
        // Gruppen der Netze haben ihr Bild im Netz.
        assertFalse(SetAsRules.canEditGroup(ConversationType.GROUP, network = "whatsapp", active = true, admin = true))
        assertFalse(SetAsRules.canEditGroup(ConversationType.DIRECT, network = null, active = true, admin = true))
        assertFalse(SetAsRules.canEditGroup(ConversationType.BROADCAST, network = null, active = true, admin = true))
    }

    @Test
    fun targetsDependOnChatAndRole() {
        assertEquals(
            listOf(SetAsTarget.PROFILE_PHOTO, SetAsTarget.PROFILE_BANNER, SetAsTarget.CHAT_WALLPAPER, SetAsTarget.ALL_WALLPAPER),
            SetAsRules.targets(inChat = true, groupAdmin = false),
        )
        assertEquals(SetAsTarget.entries.toList(), SetAsRules.targets(inChat = true, groupAdmin = true))
        // Ohne Chat (etwa ein Profilbild im Betrachter): kein „dieser Chat“ und keine Gruppe.
        assertEquals(
            listOf(SetAsTarget.PROFILE_PHOTO, SetAsTarget.PROFILE_BANNER, SetAsTarget.ALL_WALLPAPER),
            SetAsRules.targets(inChat = false, groupAdmin = true),
        )
    }

    @Test
    fun cropShapeFitsTheTarget() {
        assertEquals(CropShape.AVATAR, SetAsTarget.PROFILE_PHOTO.shape)
        assertEquals(CropShape.AVATAR, SetAsTarget.GROUP_PHOTO.shape)
        assertEquals(CropShape.BANNER, SetAsTarget.PROFILE_BANNER.shape)
        assertEquals(CropShape.BANNER, SetAsTarget.GROUP_BANNER.shape)
        assertEquals(CropShape.WALLPAPER, SetAsTarget.CHAT_WALLPAPER.shape)
        assertEquals(CropShape.WALLPAPER, SetAsTarget.ALL_WALLPAPER.shape)
    }
}
