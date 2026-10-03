package eu.threedns.meshup.devices

import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.BackupException
import eu.threedns.meshup.backup.BackupFormat
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.data.AccountSettings
import eu.threedns.meshup.data.db.MessageKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Übertragung der Kontodaten beim Koppeln: an den Geräteschlüssel verschlüsselt, ohne Kontoschlüssel und Pseudonyme,
 * nur Konto-Einstellungen, bereinigte Datenbank, Bilder als Vorschau.
 */
class PairingArchiveTest {
    private val device = KeyPair.generate()

    private fun manifest() = AccountBackup.Manifest(
        format = AccountBackup.FORMAT,
        createdAt = 1,
        publicKey = "a".repeat(64),
        name = "Anna",
        filesDir = "/data/user/0/eu.threedns.meshup/files",
        media = false,
        dbVersion = 14,
        mode = AccountBackup.MODE_PAIR,
    )

    private fun temp(name: String, bytes: ByteArray): File = File.createTempFile("pair", name).apply {
        writeBytes(bytes)
        deleteOnExit()
    }

    private fun archive(files: List<Pair<String, File>>): ByteArray {
        val out = ByteArrayOutputStream()
        runBlocking { PairingArchive.write(out, device.publicKey, manifest(), PairingArchive.PendingSettings(AccountSettings(name = "Anna"), "/x", mapOf("k" to "Pixel")), files) }
        return out.toByteArray()
    }

    private fun entries(bytes: ByteArray, key: ByteArray = device.privateKey): Map<String, ByteArray> {
        val plain = BackupFormat.open(ByteArrayInputStream(bytes)).decryptWith(key)
        val map = LinkedHashMap<String, ByteArray>()
        ZipInputStream(plain).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                map[e.name] = zip.readBytes()
            }
        }
        return map
    }

    @Test
    fun theArchiveIsForTheNewDeviceOnlyAndHasNoAccountKey() {
        val db = temp("db", ByteArray(5000) { it.toByte() })
        val avatar = temp("jpg", byteArrayOf(1, 2, 3))
        val bytes = archive(listOf("db/meshup.db" to db, "files/avatars/x.jpg" to avatar))
        val map = entries(bytes)
        assertEquals(listOf("manifest.json", "account/settings.json", "db/meshup.db", "files/avatars/x.jpg"), map.keys.toList())
        assertTrue(map.keys.none { it.startsWith("keys/") })
        assertTrue(map.getValue("db/meshup.db").contentEquals(db.readBytes()))
        val m = AccountBackup.json.decodeFromString(AccountBackup.Manifest.serializer(), map.getValue("manifest.json").decodeToString())
        assertEquals(AccountBackup.MODE_PAIR, m.mode)
        val pending = AccountBackup.json.decodeFromString(PairingArchive.PendingSettings.serializer(), map.getValue("account/settings.json").decodeToString())
        assertEquals("Anna", pending.account.name)
        assertEquals(mapOf("k" to "Pixel"), pending.names)
        // Mit einem anderen Schlüssel lässt sie sich nicht öffnen.
        try {
            entries(bytes, KeyPair.generate().privateKey)
            fail("fremder Schlüssel")
        } catch (e: BackupException) {
            assertEquals(BackupException.Reason.WRONG_PASSWORD, e.reason)
        }
    }

    @Test
    fun keysNeverGoIntoTheArchive() {
        try {
            archive(listOf("keys/identity.key" to temp("key", ByteArray(32))))
            fail("Kontoschlüssel in der Kopplungsdatei")
        } catch (e: IllegalArgumentException) {
            // erwartet
        }
    }

    @Test
    fun onlyAccountSettingsComeAlong() {
        val fields = AccountSettings.serializer().descriptor.let { d -> (0 until d.elementsCount).map { d.getElementName(it) } }.toSet()
        // Laut Design „Wird abgeglichen“: Profil, Lesebestätigungen, Sichtbarkeiten, Standard-Timer, Linkvorschauen …
        assertTrue(fields.containsAll(listOf("name", "about", "avatarPath", "profileVersion", "readReceipts", "profilePhotoVisibility", "lastSeenVisibility", "defaultDisappearingMs", "linkPreviews", "storyPrivacy")))
        // … aber nichts, was je Gerät bleibt (Transporte, Push, Design, App-Sperre, Benachrichtigungen, Verzeichnis, Computer).
        val perDevice = listOf(
            "onboarded", "relayEnabled", "lanEnabled", "bluetoothEnabled", "meshNodes", "manualPeers", "runInBackground", "pushEnabled",
            "notifications", "theme", "accentColor", "wallpaperPath", "mediaQuality", "appLock", "appLockAfterMs", "discoveryPhone",
            "discoveryEmail", "linkedDesktops", "desktopKeepConnected", "multiDevicePreview", "radioEnabled", "sosEnabled",
        )
        assertTrue(perDevice.none { it in fields })
    }

    @Test
    fun theSnapshotLosesWhatBelongsToThisDevice() {
        val sql = PairingArchive.CLEANUP.joinToString("\n")
        // Pseudonyme und ihre anonymen Gruppen, Umschläge, Quittungsgeheimnisse, Wecker, Notrufe, Status.
        for (table in listOf("identities", "envelopes", "tombstones", "scheduled_messages", "sos_alerts", "sos_responses", "stories", "story_views")) {
            assertTrue(table, sql.contains("DELETE FROM $table"))
        }
        assertTrue(sql.contains("DELETE FROM conversations WHERE selfKey IS NOT NULL"))
        assertTrue(sql.contains("SET draft = NULL"))
        assertTrue(sql.contains("SET starredAt = 0"))
        assertTrue(sql.contains("viewOnce = 1"))
        // Kontakte (Alias, Blockierungen), Gruppen, Verlauf und Gerätelisten bleiben – Mitglieder nur anonymer Gruppen nicht.
        for (kept in listOf("contacts", "device_lists", "devices", "calls", "messages", "group_members")) {
            val deletes = PairingArchive.CLEANUP.filter { it.startsWith("DELETE FROM $kept ") || it == "DELETE FROM $kept" }
            assertTrue(kept, deletes.all { it.contains("selfKey IS NOT NULL") })
        }
    }

    @Test
    fun imagesComeAsPreviews() {
        assertEquals(PairingArchive.MediaCopy.PREVIEW, PairingArchive.mediaCopy("media/m1-abc.jpg", MessageKind.IMAGE))
        assertEquals("media/m1-abc_preview.jpg", PairingArchive.previewName("media/m1-abc.jpg"))
        assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("media/m2-abc_thumb.jpg", MessageKind.FILE))
        assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("media/m3-abc_link.jpg", null))
        assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("media/m1-abc_preview.jpg", MessageKind.IMAGE))
        // Sprachnachrichten, große Dateien und alles außerhalb von media/ bleiben hier.
        assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("voice/m4.ogg", MessageKind.VOICE))
        assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("files/video.mp4", MessageKind.FILE))
        assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("media/sub/x.jpg", MessageKind.IMAGE))
        assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("media/m5.jpg", MessageKind.TEXT))
    }
}
