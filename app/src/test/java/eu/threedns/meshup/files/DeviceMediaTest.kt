package eu.threedns.meshup.files

import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VIDEO
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import eu.threedns.meshup.ui.chat.videoDuration
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Anhänge-Blatt: Berechtigungen je Android-Version, Seiten aus dem MediaStore, Videodauer, Texte. */
class DeviceMediaTest {
    private fun access(sdk: Int, vararg granted: String) = DeviceMediaStore.accessFor(sdk) { it in granted }

    @Test
    fun asksForTheRightPermissionsPerVersion() {
        assertArrayEquals(arrayOf(READ_EXTERNAL_STORAGE), DeviceMediaStore.permissionsFor(29))
        assertArrayEquals(arrayOf(READ_EXTERNAL_STORAGE), DeviceMediaStore.permissionsFor(32))
        assertArrayEquals(arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO), DeviceMediaStore.permissionsFor(33))
        val withPartial = arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED)
        assertArrayEquals(withPartial, DeviceMediaStore.permissionsFor(34))
        assertArrayEquals(withPartial, DeviceMediaStore.permissionsFor(37))
    }

    @Test
    fun accessFollowsTheGrantedPermissions() {
        assertEquals(MediaAccess.NONE, access(36))
        assertEquals(MediaAccess.FULL, access(36, READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED))
        assertEquals(MediaAccess.FULL, access(34, READ_MEDIA_IMAGES, READ_MEDIA_VIDEO))
        // „Nur ausgewählte Fotos“ (Android 14+): nur die Teilfreigabe ist erteilt.
        assertEquals(MediaAccess.PARTIAL, access(34, READ_MEDIA_VISUAL_USER_SELECTED))
        // Android 13 kennt keine Teilfreigabe, Android 12 und älter nur den Speicherzugriff.
        assertEquals(MediaAccess.NONE, access(33, READ_MEDIA_VISUAL_USER_SELECTED))
        assertEquals(MediaAccess.FULL, access(33, READ_MEDIA_IMAGES))
        assertEquals(MediaAccess.FULL, access(30, READ_EXTERNAL_STORAGE))
        assertEquals(MediaAccess.NONE, access(30, READ_MEDIA_IMAGES))
        assertEquals(MediaAccess.NONE, access(34, READ_EXTERNAL_STORAGE))
    }

    @Test
    fun pagesContinueAfterTheLastItemOfThePreviousPage() {
        val (first, noArgs) = DeviceMediaStore.selectionFor(imagesOnly = false, afterAddedSec = null, afterId = 0)
        assertEquals("media_type IN (1, 3)", first)
        assertNull(noArgs)
        // Gleiche Zeit (z. B. viele Fotos in derselben Sekunde gespeichert): weiter nach ID.
        val (next, args) = DeviceMediaStore.selectionFor(imagesOnly = true, afterAddedSec = 1_700_000_000, afterId = 42)
        assertEquals("media_type = 1 AND (date_added < ? OR (date_added = ? AND _id < ?))", next)
        assertArrayEquals(arrayOf("1700000000", "1700000000", "42"), args)
    }

    @Test
    fun videoDurationsLikeInTheGallery() {
        assertEquals("0:00", videoDuration(0))
        assertEquals("0:07", videoDuration(7_400))
        assertEquals("12:30", videoDuration(750_000))
        assertEquals("1:02:03", videoDuration(3_723_000))
    }

    @Test
    fun drawerTextsExistInBothLanguagesWithTheSamePlaceholders() {
        val en = texts("values")
        val de = texts("values-de")
        assertTrue(en.keys.containsAll(listOf("chat_attach_media_allow", "chat_attach_media_partial", "chat_attach_media_more", "chat_attach_selected#one")))
        assertEquals(en.keys, de.keys)
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
    }

    private fun placeholders(text: String) = Regex("""%(\d+\$)?[a-z]""").findAll(text).map { it.value }.sorted().toList()

    /** Texte des Anhänge-Blatts (chat_attach_…) aus strings_chat.xml, Pluralformen als „name#one“. */
    private fun texts(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_chat.xml")).documentElement
        fun elements(parent: Element, tag: String) = parent.getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
        val strings = elements(root, "string").associate { it.getAttribute("name") to it.textContent.trim() }
        val plurals = elements(root, "plurals").flatMap { p ->
            elements(p, "item").map { "${p.getAttribute("name")}#${it.getAttribute("quantity")}" to it.textContent.trim() }
        }
        return (strings + plurals).filterKeys { it.startsWith("chat_attach_") }
    }
}
