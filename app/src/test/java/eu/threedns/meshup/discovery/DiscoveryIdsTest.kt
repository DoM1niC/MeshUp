package eu.threedns.meshup.discovery

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Normalisierung und Prüfsummen für das Verzeichnis – auf allen Geräten gleich (siehe meshup_node/README.md). */
class DiscoveryIdsTest {
    private fun phone(raw: String, iso: String? = "de") = DiscoveryIds.normalizePhone(raw, iso)

    @Test
    fun phoneNumbersBecomeE164() {
        assertEquals("+4915123456789", phone("+49 151 23456789"))
        assertEquals("+4915123456789", phone("0049 (151) 234-567-89"))
        assertEquals("+4915123456789", phone("0151 23456789"))
        assertEquals("+4915123456789", phone("+49 (0)151 23456789"))
        assertEquals("+4915123456789", phone("+49 151 23456789;ext=12"))
        assertEquals("+43664123456", phone("0664 123456", "at"))
        assertEquals("+41791234567", phone("079 123 45 67", "ch"))
        // NANP: Verkehrsausscheidungsziffer 1, auch die erfundenen 555-Nummern des Emulators.
        assertEquals("+15555215604", phone("(555) 521-5604", "us"))
        assertEquals("+15555215604", phone("1-555-521-5604", "us"))
        assertEquals("+15555215604", phone("+1 555 521 5604", "de"))
        // Italien behält die führende Null.
        assertEquals("+390612345678", phone("06 1234 5678", "it"))
        // Ohne bekanntes Land nur internationale Schreibweise.
        assertEquals("+4915123456789", phone("+4915123456789", null))
        assertNull(phone("015123456789", null))
        assertNull(phone("015123456789", "zz"))
    }

    @Test
    fun implausibleNumbersAreRejected() {
        assertNull(phone(""))
        assertNull(phone("112"))
        assertNull(phone("+49 12"))
        assertNull(phone("0800-FLOWERS", "us"))
        assertNull(phone("+0123456789"))
        assertNull(phone("+1234567890123456"))
    }

    @Test
    fun androidFormatterWinsWhenItKnowsTheNumber() {
        val seen = mutableListOf<Pair<String, String>>()
        val e164 = { number: String, iso: String ->
            seen += number to iso
            "+49 1512 3456789"
        }
        assertEquals("+4915123456789", DiscoveryIds.normalizePhone("01512 3456789", "de", e164))
        assertEquals(listOf("01512 3456789" to "DE"), seen)
        // Liefert er Unsinn oder nichts, gelten die einfachen Regeln.
        assertEquals("+4915123456789", DiscoveryIds.normalizePhone("0151 23456789", "de") { _, _ -> "abc" })
        assertEquals("+4915123456789", DiscoveryIds.normalizePhone("0151 23456789", "de") { _, _ -> error("kaputt") })
    }

    @Test
    fun emailAddressesAreTrimmedAndLowercase() {
        assertEquals("max.mustermann@example.org", DiscoveryIds.normalizeEmail("  Max.Mustermann@Example.ORG "))
        assertNull(DiscoveryIds.normalizeEmail("max@"))
        assertNull(DiscoveryIds.normalizeEmail("@example.org"))
        assertNull(DiscoveryIds.normalizeEmail("max mustermann@example.org"))
        assertNull(DiscoveryIds.normalizeEmail("max@localhost"))
        assertEquals("mail:max@example.org", DiscoveryIds.emailInput("max@example.org"))
        assertEquals("tel:+4915123456789", DiscoveryIds.phoneInput("+4915123456789"))
    }

    /** Dieselben Werte prüft meshup_node/internal/directory gegen OpenSSL. */
    @Test
    fun argon2idVectors() {
        val hasher = DiscoveryIds.Hasher()
        assertEquals("8352cc0250e64575405d96cc0018ed12af3dbb325e8d7cb06d5a6d7faf7780ef", hasher.hash("tel:+4915123456789"))
        assertEquals("2980f696979e571043c68225a1aed968cec659de8620ddeecbe35fd6b1276885", hasher.hash("mail:max.mustermann@example.org"))
        // Wiederverwendetes Rechenwerk rechnet gleich.
        assertEquals("8352cc0250e64575405d96cc0018ed12af3dbb325e8d7cb06d5a6d7faf7780ef", hasher.hash("tel:+4915123456789"))
        assertEquals("c7e4bb56f8d36be9b74a2cff01abae8f56d66999fc2b172dd23ee8842273759f", DiscoveryIds.Hasher().hash("tel:+15555215604"))
    }

    @Test
    fun parallelHashingMatchesSequential() = runTest {
        val inputs = (0 until 12).map { "tel:+49151000000$it" }
        var progress = 0
        val parallel = DiscoveryIds.hashAll(inputs + inputs.first(), workers = 3) { progress = maxOf(progress, it) }
        val hasher = DiscoveryIds.Hasher()
        assertEquals(inputs.associateWith { hasher.hash(it) }, parallel)
        assertEquals(12, progress)
        assertEquals(emptyMap<String, String>(), DiscoveryIds.hashAll(emptyList()))
    }

    @Test
    fun workerCountLeavesACoreAndSavesMemory() {
        assertEquals(1, DiscoveryIds.workerCount(cores = 1, maxMemory = 512L shl 20))
        assertEquals(3, DiscoveryIds.workerCount(cores = 4, maxMemory = 512L shl 20))
        assertEquals(4, DiscoveryIds.workerCount(cores = 8, maxMemory = 512L shl 20))
        // Je Rechenwerk 8 MiB, zusammen höchstens ein Achtel des Heaps (192 MB beim 2-GB-Emulator → 3).
        assertEquals(3, DiscoveryIds.workerCount(cores = 8, maxMemory = 192L shl 20))
        assertEquals(2, DiscoveryIds.workerCount(cores = 8, maxMemory = 128L shl 20))
        assertEquals(1, DiscoveryIds.workerCount(cores = 8, maxMemory = 32L shl 20))
    }
}

/** Adressbuch → Eingaben → Treffer der Nodes → Vorschläge. */
class DirectoryMatchingTest {
    private val anna = "a".repeat(64)
    private val ben = "b".repeat(64)
    private val evil = "e".repeat(64)
    private val me = "f".repeat(64)

    private val entries = listOf(
        AddressEntry("Anna", phones = listOf("0151 1111111", "+49 151 1111111"), emails = listOf("Anna@Example.org")),
        AddressEntry("Ben", phones = listOf("0152 2222222")),
        AddressEntry("Ich", phones = listOf("0157 9999999")),
        AddressEntry("Anna (Arbeit)", emails = listOf("anna@example.org")),
        AddressEntry("Kaputt", phones = listOf("112"), emails = listOf("nix")),
    )

    @Test
    fun inputsAreNormalizedDedupedAndWithoutOwnIds() {
        val inputs = DirectoryMatching.inputs(entries, "de", own = setOf("tel:+491579999999"))
        assertEquals(
            mapOf(
                "tel:+491511111111" to setOf(0),
                "mail:anna@example.org" to setOf(0, 3),
                "tel:+491522222222" to setOf(1),
            ),
            inputs,
        )
    }

    @Test
    fun matchesCarryAddressBookNamesAndFlagConflicts() {
        val inputs = DirectoryMatching.inputs(entries, "de")
        val hashes = inputs.keys.associateWith { "h-$it" }
        val found = mapOf(
            "h-tel:+491511111111" to setOf(anna),
            "h-mail:anna@example.org" to setOf(anna),
            // Zwei Nodes melden Verschiedenes für Bens Nummer: beide zeigen, mit Warnung.
            "h-tel:+491522222222" to setOf(ben, evil),
            // Eigener Schlüssel und Unsinn fallen weg.
            "h-tel:+491579999999" to setOf(me, "kein-schlüssel"),
        )
        val matches = DirectoryMatching.merge(entries, inputs, hashes, found, me)
        assertEquals(
            listOf(
                DirectoryMatch(anna, "Anna", ambiguous = false),
                DirectoryMatch(ben, "Ben", ambiguous = true),
                DirectoryMatch(evil, "Ben", ambiguous = true),
            ),
            matches,
        )
        assertTrue(DirectoryMatching.merge(entries, inputs, hashes, emptyMap(), me).isEmpty())
    }
}

/** strings_discovery.xml: Englisch und Deutsch mit denselben Schlüsseln und Platzhaltern; Profil-Feld abwärtskompatibel. */
class DiscoveryStringsTest {
    @Test
    fun sameKeysAndPlaceholders() {
        val en = load("values")
        val de = load("values-de")
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix discovery_", it.startsWith("discovery_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
    }

    @Test
    fun profileFlagIsOptional() {
        val plain = Payload.Profile(name = "Anna", version = 1, intro = true)
        val found = plain.copy(viaDirectory = true)
        // Ohne das Feld kodiert wie bisher (ältere Apps lesen es gar nicht erst), mit dem Feld überlesen sie es.
        assertFalse(Codec.encodePayload(plain).decodeToString(throwOnInvalidSequence = false).contains("viaDirectory"))
        assertEquals(found, Codec.decodePayload(Codec.encodePayload(found)))
        assertEquals(plain, Codec.decodePayload(Codec.encodePayload(plain)))
    }

    private fun placeholders(text: String) = PLACEHOLDER.findAll(text).map { it.value }.sorted().toList()

    /** Strings und Plurale (je Form als name/quantity). */
    private fun load(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_discovery.xml")).documentElement
        val strings = root.getElementsByTagName("string").let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
            .associate { it.getAttribute("name") to it.textContent.trim() }
        val plurals = root.getElementsByTagName("plurals").let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
            .flatMap { p ->
                val items = p.getElementsByTagName("item")
                (0 until items.length).map { items.item(it) as Element }.map { "${p.getAttribute("name")}/${it.getAttribute("quantity")}" to it.textContent.trim() }
            }
        return strings + plurals
    }

    private companion object {
        val PLACEHOLDER = Regex("""%(\d+\$)?[a-z]""")
    }
}
