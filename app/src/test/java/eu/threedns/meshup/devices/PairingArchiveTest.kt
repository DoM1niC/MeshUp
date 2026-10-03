package eu.threedns.meshup.devices

import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.BackupException
import eu.threedns.meshup.backup.BackupFormat
import eu.threedns.meshup.crypto.Crypto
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
        // Mit Fotos und Sprachnachrichten in voller Größe (Phase 5a) kommen mehr Ordner mit – Schlüssel nie.
        val photo = temp("jpg", Crypto.randomBytes(4000))
        val voice = temp("ogg", Crypto.randomBytes(3000))
        val original = temp("bin", Crypto.randomBytes(6000))
        val bytes = archive(
            listOf(
                "db/meshup.db" to db,
                "files/avatars/x.jpg" to avatar,
                "files/media/m1.jpg" to photo,
                "files/voice/v1.ogg" to voice,
                "files/files/f1.bin" to original,
            ),
        )
        val map = entries(bytes)
        assertEquals(
            listOf("manifest.json", "account/settings.json", "db/meshup.db", "files/avatars/x.jpg", "files/media/m1.jpg", "files/voice/v1.ogg", "files/files/f1.bin"),
            map.keys.toList(),
        )
        assertTrue(map.keys.none { it.startsWith("keys/") || it.endsWith("identity.bin") || it.endsWith("device.bin") })
        assertTrue(map.getValue("db/meshup.db").contentEquals(db.readBytes()))
        assertTrue(map.getValue("files/voice/v1.ogg").contentEquals(voice.readBytes()))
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
        // Kontoschlüssel (Backup-Format), versiegelte Schlüssel dieses Geräts, Einstellungen, Ausbrüche aus den Ordnern.
        val forbidden = listOf(
            "keys/identity.key",
            "keys/pseudonyms.json",
            "files/identity.bin",
            "files/device.bin",
            "datastore/settings.preferences_pb",
            "files/datastore/settings.preferences_pb",
            "files/media/../identity.bin",
            "files/wallpaper/w.jpg",
            "identity.key",
        )
        for (name in forbidden) {
            assertFalse(name, PairingArchive.allowedEntry(name))
            try {
                archive(listOf(name to temp("key", ByteArray(32))))
                fail("$name in der Kopplungsdatei")
            } catch (e: IllegalArgumentException) {
                // erwartet
            }
        }
        for (name in listOf("db/meshup.db", "files/avatars/a.jpg", "files/media/m_preview.jpg", "files/voice/v.ogg", "files/files/f.bin")) {
            assertTrue(name, PairingArchive.allowedEntry(name))
        }
    }

    @Test
    fun fullSizeBringsPhotosAndVoiceButNeverVideosOrFiles() {
        val full = PairContent.FULL
        assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("media/m1-abc.jpg", MessageKind.IMAGE, full))
        assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("voice/m4.ogg", MessageKind.VOICE, full))
        // Als Original gesendete Fotos (P2P-Datei) ja, Videos und andere Dateien nie – die lädt das neue Gerät per P2P.
        assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("files/abc.bin", null, full, "image/jpeg"))
        assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("files/abc.bin", null, full, "video/mp4"))
        assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("files/abc.bin", null, full, "application/pdf"))
        assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("files/abc.bin", null, PairContent.PREVIEWS, "image/jpeg"))
        assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("media/m2_thumb.jpg", MessageKind.FILE, full))
        assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("voice/sub/x.ogg", MessageKind.VOICE, full))
        assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("voice/m4.ogg", MessageKind.TEXT, full))
        assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("wallpaper/w.jpg", null, full))
    }

    @Test
    fun sharedContactsAndEventsAlwaysComeAlong() {
        for (content in PairContent.entries) {
            assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("cards/m6-ab.vcf", MessageKind.CONTACT, content))
            assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("cards/m7-ab.ics", MessageKind.EVENT, content))
        }
        assertTrue(PairingArchive.allowedEntry("files/cards/m6-ab.vcf"))
        assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("cards/sub/x.vcf", MessageKind.CONTACT))
    }

    @Test
    fun onlyFullSizePhotosAndVoiceAreLoadedLater() {
        assertEquals(PairingArchive.MediaEntry("m1", MessageKind.IMAGE, "files/media/m1-ab.jpg"), PairingArchive.fullMediaEntry("m1", MessageKind.IMAGE, "media/m1-ab.jpg"))
        assertEquals(PairingArchive.MediaEntry("m2", MessageKind.VOICE, "files/voice/m2-ab.ogg"), PairingArchive.fullMediaEntry("m2", MessageKind.VOICE, "voice/m2-ab.ogg"))
        // Vorschauen, Video- und Linkbilder, Dateien und alles außerhalb der Ordner nicht.
        for ((kind, path) in listOf(
            MessageKind.IMAGE to "media/m1-ab_preview.jpg",
            MessageKind.FILE to "media/m3-ab_thumb.jpg",
            MessageKind.IMAGE to "media/m4-ab_link.jpg",
            MessageKind.FILE to "files/abc.bin",
            MessageKind.IMAGE to "voice/x.ogg",
            MessageKind.VOICE to "media/x.jpg",
            MessageKind.IMAGE to "media/sub/x.jpg",
        )) {
            assertEquals(path, null, PairingArchive.fullMediaEntry("x", kind, path))
        }
    }

    @Test
    fun theReloadFileOnlyUnpacksPhotosAndVoice() {
        val photo = temp("jpg", Crypto.randomBytes(5000))
        val voice = temp("ogg", Crypto.randomBytes(3000))
        val entries = listOf(
            PairingArchive.MediaEntry("m1", MessageKind.IMAGE, "files/media/m1-ab.jpg") to photo,
            PairingArchive.MediaEntry("m2", MessageKind.VOICE, "files/voice/m2-ab.ogg") to voice,
        )
        val out = ByteArrayOutputStream()
        runBlocking { PairingArchive.writeMedia(out, device.publicKey, entries) }
        val dir = kotlin.io.path.createTempDirectory("reload").toFile()
        val read = PairingArchive.readMedia(ByteArrayInputStream(out.toByteArray()), device.privateKey, dir)
        assertEquals(entries.map { it.first }, read.map { it.first })
        assertTrue(read[0].second.readBytes().contentEquals(photo.readBytes()))
        assertTrue(read[1].second.readBytes().contentEquals(voice.readBytes()))
        assertTrue(read.all { it.second.canonicalPath.startsWith(dir.canonicalPath) })
        // Nur das neue Gerät kann sie öffnen; Schlüssel kommen auch hier nicht hinein.
        try {
            PairingArchive.readMedia(ByteArrayInputStream(out.toByteArray()), KeyPair.generate().privateKey, dir)
            fail("fremder Schlüssel")
        } catch (e: BackupException) {
            assertEquals(BackupException.Reason.WRONG_PASSWORD, e.reason)
        }
        try {
            runBlocking { PairingArchive.writeMedia(ByteArrayOutputStream(), device.publicKey, listOf(PairingArchive.MediaEntry("k", 0, "files/identity.bin") to photo)) }
            fail("Schlüssel in der Nachlade-Datei")
        } catch (e: IllegalArgumentException) {
            // erwartet
        }
        dir.deleteRecursively()
    }

    @Test
    fun theSizeOfEachChoiceIsKnownBeforehand() {
        val items = listOf(
            PairingArchive.SizeItem("media/p1.jpg", MessageKind.IMAGE, 2_000_000),
            // Kleines Foto: Die Vorschau ist nicht größer als das Foto selbst.
            PairingArchive.SizeItem("media/p2.jpg", MessageKind.IMAGE, 30_000),
            PairingArchive.SizeItem("media/v_thumb.jpg", MessageKind.FILE, 50_000),
            PairingArchive.SizeItem("media/l_link.jpg", null, 20_000),
            PairingArchive.SizeItem("voice/s1.ogg", MessageKind.VOICE, 300_000),
            PairingArchive.SizeItem("files/o1.bin", null, 6_000_000, "image/jpeg"),
            PairingArchive.SizeItem("files/vid.bin", null, 50_000_000, "video/mp4"),
            PairingArchive.SizeItem("files/doc.bin", null, 9_000_000, "application/pdf"),
        )
        val sizes = PairingArchive.sizes(items, profileBytes = 100_000, profileFiles = 2, dbBytes = 1_000_000, dbRatio = 0.5)
        // Texte und Vorschaubilder: Datenbank gepackt, Profilbilder, Vorschau (geschätzt), Video- und Linkbild.
        val previews = 500_000 + 100_000 + PairingArchive.PREVIEW_ESTIMATE + 30_000 + 50_000 + 20_000
        assertTrue("${sizes.previews}", sizes.previews in previews..previews + 20_000)
        // Voller Größe: dazu das Foto statt seiner Vorschau, die Sprachnachricht und das Original-Foto – nie Video oder Datei.
        val extra = 2_000_000 - PairingArchive.PREVIEW_ESTIMATE + 300_000 + 6_000_000
        assertTrue("${sizes.full - sizes.previews}", sizes.full - sizes.previews in extra..extra + 5_000)
        assertTrue(sizes.full < 10_000_000)
        assertEquals(sizes.full, sizes.of(PairContent.FULL))
        assertEquals(sizes.previews, sizes.of(PairContent.PREVIEWS))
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
        // „Einmal ansehen“ auch nicht als P2P-Datei nachladbar.
        assertTrue(sql.contains("DELETE FROM files WHERE messageId IN (SELECT id FROM messages WHERE viewOnce = 1)"))
        assertTrue(sql.contains("fileId = NULL WHERE viewOnce = 1"))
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
