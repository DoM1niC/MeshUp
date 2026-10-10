package eu.threedns.meshup.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class UpdateRulesTest {
    private val sha = "3f".repeat(32)
    private val signer = "A1".repeat(32)

    /** So schreibt die Nightly-CI die Datei (jq -n …). */
    private val ciJson = """
        {
          "versionCode": 62,
          "versionName": "0.1.62",
          "commit": "3f2a1b9",
          "apk": "meshup-nightly-0.1.62.apk",
          "size": 8326561,
          "sha256": "$sha",
          "signer": "$signer",
          "date": "2026-10-02T20:04:20Z"
        }
    """.trimIndent()

    private fun json(vararg fields: Pair<String, String>): String {
        val base = linkedMapOf(
            "versionCode" to "62",
            "versionName" to "\"0.1.62\"",
            "apk" to "\"meshup-nightly-0.1.62.apk\"",
            "size" to "8326561",
            "sha256" to "\"$sha\"",
        )
        fields.forEach { (key, value) -> if (value.isEmpty()) base.remove(key) else base[key] = value }
        return base.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
    }

    @Test
    fun parsesCiJson() {
        val info = UpdateRules.parse(ciJson)!!
        assertEquals(62L, info.versionCode)
        assertEquals("0.1.62", info.versionName)
        assertEquals("3f2a1b9", info.commit)
        assertEquals("meshup-nightly-0.1.62.apk", info.apk)
        assertEquals(8326561L, info.size)
        assertEquals(sha, info.sha256)
        // Prüfsummen immer klein geschrieben.
        assertEquals(signer.lowercase(), info.signer)
        assertEquals(1790971460000L, info.dateMillis)
    }

    @Test
    fun toleratesExtrasAndNumbersAsText() {
        val info = UpdateRules.parse(json("versionCode" to "\"63\"", "size" to "\"1000\"", "minSdk" to "29", "notes" to "\"neu\""))!!
        assertEquals(63L, info.versionCode)
        assertEquals(1000L, info.size)
        assertNull(info.commit)
        assertNull(info.signer)
        assertNull(info.dateMillis)
        // Ohne versionName gilt das Schema der Gradle-Datei.
        assertEquals("0.1.62", UpdateRules.parse(json("versionName" to ""))!!.versionName)
        assertEquals("ABCDEF0".lowercase(), UpdateRules.parse(json("commit" to "\"ABCDEF0\""))!!.commit)
    }

    @Test
    fun rejectsBrokenOrImplausibleInfo() {
        assertNull(UpdateRules.parse(""))
        assertNull(UpdateRules.parse("<html>404</html>"))
        assertNull(UpdateRules.parse("[1,2,3]"))
        assertNull(UpdateRules.parse(json("versionCode" to "")))
        assertNull(UpdateRules.parse(json("versionCode" to "0")))
        assertNull(UpdateRules.parse(json("versionCode" to "-5")))
        assertNull(UpdateRules.parse(json("versionCode" to "\"neu\"")))
        assertNull(UpdateRules.parse(json("size" to "0")))
        assertNull(UpdateRules.parse(json("size" to "${UpdateRules.MAX_APK_BYTES + 1}")))
        assertNull(UpdateRules.parse(json("sha256" to "\"abc\"")))
        assertNull(UpdateRules.parse(json("sha256" to "\"${"g".repeat(64)}\"")))
        assertNull(UpdateRules.parse(json("sha256" to "")))
        // Ungültige optionale Angaben fallen weg, statt die Version zu verwerfen.
        assertNull(UpdateRules.parse(json("signer" to "\"kaputt\""))!!.signer)
        assertNull(UpdateRules.parse(json("commit" to "\"; rm -rf\""))!!.commit)
    }

    @Test
    fun apkMustBeAPlainFileName() {
        for (bad in listOf(
            "../meshup.apk",
            "nightly/meshup.apk",
            "https://example.com/meshup.apk",
            "//example.com/meshup.apk",
            "meshup.apk?x=1",
            "meshup.apk#x",
            ".meshup.apk",
            "meshup.zip",
            "meshup.APK",
            "",
        )) {
            assertNull(bad, UpdateRules.parse(json("apk" to "\"$bad\"")))
        }
        assertNotNull(UpdateRules.parse(json("apk" to "\"meshup-nightly_0.1.62.apk\"")))
    }

    @Test
    fun compressedApkAndDexMetadataAreOptional() {
        // Ohne die neuen Felder (ältere CI): wie bisher nur die APK.
        val plain = UpdateRules.parse(ciJson)!!
        assertNull(plain.gz)
        assertEquals(emptyList<UpdateInfo.DexMetadata>(), plain.dm)
        // So schreibt die CI sie jetzt (jq: gz-Objekt und dm-Liste).
        val gzSha = "AB".repeat(32)
        val dmSha = "cd".repeat(32)
        val info = UpdateRules.parse(
            json(
                "gz" to """{"file":"meshup-nightly.apk.gz","size":4100000,"sha256":"$gzSha"}""",
                "dm" to """[{"file":"meshup-nightly-api28.dm","minApi":28,"maxApi":30,"size":9000,"sha256":"$dmSha"},
                    {"file":"meshup-nightly-api31.dm","minApi":31,"maxApi":2147483647,"size":9100,"sha256":"$dmSha"}]""",
            ),
        )!!
        assertEquals(UpdateInfo.Packed("meshup-nightly.apk.gz", 4_100_000, gzSha.lowercase()), info.gz)
        assertEquals(2, info.dm.size)
        assertNull(UpdateRules.dexMetadataFor(info, 27))
        assertEquals("meshup-nightly-api28.dm", UpdateRules.dexMetadataFor(info, 29)!!.file)
        assertEquals("meshup-nightly-api31.dm", UpdateRules.dexMetadataFor(info, 36)!!.file)
    }

    @Test
    fun brokenOptionalFieldsAreDroppedNotTheUpdate() {
        val ok = """{"file":"meshup-nightly.apk.gz","size":10,"sha256":"$sha"}"""
        assertNotNull(UpdateRules.parse(json("gz" to ok))!!.gz)
        for (bad in listOf(
            """{"file":"../evil.apk.gz","size":10,"sha256":"$sha"}""",
            """{"file":"meshup.apk","size":10,"sha256":"$sha"}""",
            """{"file":"meshup-nightly.apk.gz","size":0,"sha256":"$sha"}""",
            """{"file":"meshup-nightly.apk.gz","size":10,"sha256":"kaputt"}""",
            "\"meshup-nightly.apk.gz\"",
        )) {
            val info = UpdateRules.parse(json("gz" to bad))
            assertNotNull(bad, info)
            assertNull(bad, info!!.gz)
        }
        val dm = UpdateRules.parse(
            json(
                "dm" to """[{"file":"https://evil/x.dm","minApi":28,"size":10,"sha256":"$sha"},
                    {"file":"a.dm","minApi":31,"size":${UpdateRules.MAX_DM_BYTES + 1},"sha256":"$sha"},
                    {"file":"b.dm","minApi":31,"size":10,"sha256":"$sha"}, 5]""",
            ),
        )!!.dm
        // Nur der gültige Eintrag bleibt; ohne maxApi gilt er nach oben offen.
        assertEquals(listOf(UpdateInfo.DexMetadata("b.dm", 31, Int.MAX_VALUE, 10, sha)), dm)
    }

    @Test
    fun extraFilesLieNextToTheInfoToo() {
        val url = "https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-nightly.json"
        val base = "https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/"
        assertEquals(base + "meshup-nightly.apk.gz", UpdateRules.fileUrl(url, "meshup-nightly.apk.gz"))
        assertEquals(base + "meshup-nightly-api31.dm", UpdateRules.fileUrl(url, "meshup-nightly-api31.dm"))
        assertEquals(base + "meshup-nightly.apk", UpdateRules.fileUrl(url, "meshup-nightly.apk"))
        for (bad in listOf("../x.dm", "x.json", "https://evil/x.apk.gz", "")) {
            assertTrue(bad, runCatching { UpdateRules.fileUrl(url, bad) }.isFailure)
        }
    }

    @Test
    fun comparesVersionCodes() {
        val info = UpdateRules.parse(ciJson)!!
        assertTrue(UpdateRules.isNewer(info, 1))
        assertTrue(UpdateRules.isNewer(info, 61))
        assertFalse(UpdateRules.isNewer(info, 62))
        assertFalse(UpdateRules.isNewer(info, 63))
    }

    @Test
    fun signerMustMatchWhenKnown() {
        val info = UpdateRules.parse(ciJson)!!
        assertTrue(UpdateRules.sameSigner(info, setOf(signer.lowercase())))
        assertTrue(UpdateRules.sameSigner(info, setOf("00".repeat(32), signer.lowercase())))
        assertFalse(UpdateRules.sameSigner(info, setOf("00".repeat(32))))
        // Ohne Angabe entscheidet erst die Prüfung der geladenen APK.
        assertTrue(UpdateRules.sameSigner(info, emptySet()))
        assertTrue(UpdateRules.sameSigner(info.copy(signer = null), setOf("00".repeat(32))))
    }

    @Test
    fun apkLiesNextToTheInfo() {
        val url = "https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-nightly.json"
        assertEquals(
            "https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-nightly-0.1.62.apk",
            UpdateRules.apkUrl(url, "meshup-nightly-0.1.62.apk"),
        )
        assertEquals("http://10.0.2.2:8765/meshup-1.apk", UpdateRules.apkUrl("http://10.0.2.2:8765/meshup-nightly.json?x=1", "meshup-1.apk"))
        assertEquals("https://git.3dns.eu/dom1nic/meshup/releases/tag/nightly", UpdateRules.releasePage(url))
        assertEquals("http://10.0.2.2:8765/", UpdateRules.releasePage("http://10.0.2.2:8765/meshup-nightly.json"))
        assertEquals("git.3dns.eu", UpdateRules.hostOf(url))
    }

    @Test(expected = IllegalArgumentException::class)
    fun apkUrlRefusesPaths() {
        UpdateRules.apkUrl("https://git.3dns.eu/x/meshup-nightly.json", "../../evil.apk")
    }

    @Test
    fun checksAtMostEverySixHours() {
        val now = 1_800_000_000_000L
        val hour = 3600_000L
        assertTrue(UpdateRules.isCheckDue(now, 0))
        assertFalse(UpdateRules.isCheckDue(now, now - 5 * hour))
        assertFalse(UpdateRules.isCheckDue(now, now - 6 * hour + 1))
        assertTrue(UpdateRules.isCheckDue(now, now - 6 * hour))
        assertTrue(UpdateRules.isCheckDue(now, now - 30 * 24 * hour))
        // Uhr zurückgestellt: lieber prüfen als ewig warten.
        assertTrue(UpdateRules.isCheckDue(now, now + hour))
    }

    @Test
    fun openingChecksMoreOftenThanTheBackground() {
        val now = 1_800_000_000_000L
        val minute = 60_000L
        assertFalse(UpdateRules.isCheckDue(now, now - 14 * minute, UpdateRules.OPEN_CHECK_INTERVAL_MS))
        assertTrue(UpdateRules.isCheckDue(now, now - 15 * minute, UpdateRules.OPEN_CHECK_INTERVAL_MS))
        assertFalse(UpdateRules.isCheckDue(now, now - 15 * minute))
    }

    @Test
    fun laterSnoozesForSixHours() {
        val now = 1_800_000_000_000L
        val hour = 3600_000L
        assertFalse(UpdateRules.isSnoozed(now, 0))
        val until = now + UpdateRules.SNOOZE_MS
        assertEquals(6 * hour, UpdateRules.SNOOZE_MS)
        assertTrue(UpdateRules.isSnoozed(now, until))
        assertTrue(UpdateRules.isSnoozed(now + 5 * hour, until))
        assertFalse(UpdateRules.isSnoozed(until, until))
        assertFalse(UpdateRules.isSnoozed(until + 1, until))
        // Uhr zurückgestellt (Ende liegt weiter als 6 Stunden voraus): nicht ewig ausgesetzt.
        assertFalse(UpdateRules.isSnoozed(now - 24 * hour, until))
    }

    @Test
    fun progressIsClamped() {
        assertEquals(0f, UpdateRules.progress(0, 100), 0f)
        assertEquals(0.5f, UpdateRules.progress(50, 100), 0f)
        assertEquals(1f, UpdateRules.progress(150, 100), 0f)
        assertEquals(0f, UpdateRules.progress(10, 0), 0f)
    }

    /** strings_update.xml: Englisch und Deutsch mit denselben Schlüsseln und Platzhaltern. */
    @Test
    fun textsInBothLanguages() {
        val en = strings("values")
        val de = strings("values-de")
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix update_", it.startsWith("update_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
        // Jeder Fehler hat einen Text.
        UpdateError.entries.forEach { assertTrue(it.name, en.keys.any { key -> key == "update_error_" + it.name.lowercase() }) }
    }

    private fun placeholders(text: String) = Regex("""%(\d+\$)?[a-z]""").findAll(text).map { it.value }.sorted().toList()

    private fun strings(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_update.xml")).documentElement
        val nodes = root.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent.trim() }
    }
}
