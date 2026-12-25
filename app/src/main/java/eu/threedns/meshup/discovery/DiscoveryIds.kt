package eu.threedns.meshup.discovery

import eu.threedns.meshup.crypto.toHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Kennungen für das Verzeichnis der Mesh-Nodes (siehe meshup_node/README.md): Telefonnummer im
 * E.164-Format und E-Mail-Adresse, normalisiert und als langsame Prüfsumme – nur die verlässt das
 * Gerät, nie die Nummer oder Adresse selbst. Hier steht nichts, was Android braucht: Die Regeln
 * sind so in Unit-Tests prüfbar und auf allen Geräten gleich.
 *
 * Prüfsumme (Version 1): Argon2id v1.3 über `tel:+4915123456789` bzw. `mail:max@example.org`,
 * festes Salz [SALT], 8 MiB, 2 Durchläufe, Parallelität 1, 32 Byte. So prüft ein Handy die rund
 * 500 Einträge eines Adressbuchs in wenigen Sekunden, Durchprobieren aller Nummern kostet aber
 * je Versuch Speicher und Zeit. Ändern sich die Werte, braucht es eine neue Version im Salz.
 */
object DiscoveryIds {
    const val SALT = "MeshUp-directory/v1"
    const val MEMORY_KIB = 8 * 1024
    const val ITERATIONS = 2
    const val PARALLELISM = 1
    const val HASH_BYTES = 32

    /** E.164: „+“ und 7 bis 15 Ziffern, ohne führende Null in der Ländervorwahl. */
    private val E164 = Regex("""\+[1-9]\d{6,14}""")
    private val EMAIL = Regex("""[^\s@]+@[^\s@]+\.[^\s@]+""")

    /** Eingabe der Prüfsumme für eine Nummer in E.164. */
    fun phoneInput(e164: String): String = "tel:$e164"

    /** Eingabe der Prüfsumme für eine normalisierte E-Mail-Adresse. */
    fun emailInput(email: String): String = "mail:$email"

    /** E-Mail ohne Leerraum am Rand und klein geschrieben; null, wenn es keine Adresse ist. */
    fun normalizeEmail(raw: String): String? {
        val email = raw.trim().lowercase(Locale.ROOT)
        return email.takeIf { it.length <= 254 && EMAIL.matches(it) }
    }

    /**
     * Telefonnummer → E.164 (`+4915123456789`). [countryIso] (z. B. „de“) gilt für Nummern ohne
     * Ländervorwahl. [e164] ist Androids Formatierer (PhoneNumberUtils, prüft die Nummer gegen die
     * Regeln des Landes); kann er nichts damit anfangen – erfundene Nummern, Emulator –, greifen
     * einfache Regeln: „+“ bzw. „00“ am Anfang oder Verkehrsausscheidungsziffer weg und Ländervorwahl
     * davor. Null, wenn keine plausible Nummer herauskommt.
     */
    fun normalizePhone(raw: String, countryIso: String?, e164: (String, String) -> String? = { _, _ -> null }): String? {
        // „;“ und „,“ leiten Durchwahl bzw. Pause ein; „+49 (0)151 …“ schreibt die Null nur zur Erinnerung.
        val text = raw.substringBefore(';').substringBefore(',').replace("(0)", "").trim()
        if (text.isEmpty() || text.any { it.isLetter() }) return null
        val iso = countryIso?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length == 2 }
        if (iso != null) {
            runCatching { e164(text, iso.uppercase(Locale.ROOT)) }.getOrNull()?.let { formatted ->
                val clean = "+" + formatted.filter { it.isDigit() }
                if (E164.matches(clean)) return clean
            }
        }
        val digits = text.filter { it.isDigit() }
        val candidate = when {
            text.startsWith("+") -> "+$digits"
            digits.startsWith("00") -> "+" + digits.drop(2)
            else -> {
                val country = COUNTRIES[iso] ?: return null
                val national = country.trunk?.let { trunk -> if (digits.startsWith(trunk)) digits.drop(trunk.length) else digits } ?: digits
                "+" + country.code + national
            }
        }
        return candidate.takeIf { E164.matches(it) }
    }

    /** Ländervorwahl und Verkehrsausscheidungsziffer (Trunk-Präfix) – nur für die einfachen Regeln oben. */
    private data class Country(val code: String, val trunk: String?)

    private val COUNTRIES: Map<String?, Country> = buildMap {
        fun put(code: String, trunk: String?, vararg isos: String) = isos.forEach { put(it, Country(code, trunk)) }
        put("1", "1", "us", "ca")
        put("7", "8", "ru", "kz")
        put("30", null, "gr")
        put("31", "0", "nl")
        put("32", "0", "be")
        put("33", "0", "fr")
        put("34", null, "es")
        put("36", "06", "hu")
        put("39", null, "it")
        put("40", "0", "ro")
        put("41", "0", "ch")
        put("43", "0", "at")
        put("44", "0", "gb")
        put("45", null, "dk")
        put("46", "0", "se")
        put("47", null, "no")
        put("48", null, "pl")
        put("49", "0", "de")
        put("61", "0", "au")
        put("64", "0", "nz")
        put("90", "0", "tr")
        put("91", "0", "in")
        put("351", null, "pt")
        put("352", null, "lu")
        put("353", "0", "ie")
        put("358", "0", "fi")
        put("359", "0", "bg")
        put("380", "0", "ua")
        put("381", "0", "rs")
        put("385", "0", "hr")
        put("386", "0", "si")
        put("420", null, "cz")
        put("421", "0", "sk")
        put("423", null, "li")
    }

    private fun parameters(): Argon2Parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
        .withVersion(Argon2Parameters.ARGON2_VERSION_13)
        .withSalt(SALT.toByteArray(Charsets.UTF_8))
        .withMemoryAsKB(MEMORY_KIB)
        .withIterations(ITERATIONS)
        .withParallelism(PARALLELISM)
        .build()

    /**
     * Ein Rechenwerk: belegt seinen Speicher (8 MiB) einmal und verwendet ihn für jede Prüfsumme
     * wieder. Nicht threadsicher – je Thread ein eigenes.
     */
    class Hasher {
        private val generator = Argon2BytesGenerator().apply { init(parameters()) }

        /** Prüfsumme als 64 Hex-Zeichen. */
        fun hash(input: String): String {
            val out = ByteArray(HASH_BYTES)
            generator.generateBytes(input.toByteArray(Charsets.UTF_8), out)
            return out.toHex()
        }
    }

    /**
     * Wie viele Rechenwerke gleichzeitig: einen Kern frei lassen, höchstens vier – und zusammen
     * höchstens ein Achtel des Heaps (je [MEMORY_KIB]), damit der Rest der App genug Luft hat.
     */
    fun workerCount(cores: Int = Runtime.getRuntime().availableProcessors(), maxMemory: Long = Runtime.getRuntime().maxMemory()): Int {
        val byCores = (cores - 1).coerceIn(1, 4)
        val byMemory = (maxMemory / 8 / (MEMORY_KIB * 1024L)).toInt().coerceAtLeast(1)
        return minOf(byCores, byMemory)
    }

    /** Prüfsummen für alle Eingaben, parallel; [onProgress] bekommt die Zahl der fertigen. */
    suspend fun hashAll(inputs: Collection<String>, workers: Int = workerCount(), onProgress: (Int) -> Unit = {}): Map<String, String> {
        val list = inputs.distinct()
        if (list.isEmpty()) return emptyMap()
        val done = AtomicInteger()
        return withContext(Dispatchers.Default) {
            coroutineScope {
                list.chunked((list.size + workers - 1) / workers).map { chunk ->
                    async {
                        val hasher = Hasher()
                        chunk.map { input ->
                            ensureActive()
                            (input to hasher.hash(input)).also { onProgress(done.incrementAndGet()) }
                        }
                    }
                }.awaitAll().flatten().toMap()
            }
        }
    }
}
