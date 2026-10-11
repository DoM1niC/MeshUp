package eu.threedns.meshup.lock

import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Geheimcode für ausgeblendete gesperrte Chats (wie bei WhatsApp): Wer ihn in die Suche der Chatliste tippt, sieht und öffnet
 * „Gesperrte Chats“. Gespeichert wird nur ein gesalzener, langsamer Hash (PBKDF2 mit HMAC-SHA256), nie der Code selbst – und nur
 * auf diesem Gerät ([ChatLockPrefs]): nicht im Backup, nicht im Abgleich mit den eigenen Handys. Ein kurzer Code ließe sich aus
 * einem Hash sonst in Ruhe durchprobieren.
 *
 * Verglichen wird ohne Rücksicht auf Groß- und Kleinschreibung und Leerraum außen ([normalize]) – in der Suche schreibt die
 * Tastatur den ersten Buchstaben gern groß.
 */
object ChatLockCode {
    /** So lang muss ein Code mindestens sein (Zeichen nach [normalize]). */
    const val MIN_LENGTH = 4

    /** Länger prüft die Suche nicht. */
    const val MAX_LENGTH = 32

    /** Runden von PBKDF2 – auf einem Handy etwa 50–100 ms je Prüfung. */
    const val ITERATIONS = 60_000

    private const val SALT_BYTES = 16
    private const val HASH_BITS = 256
    private const val VERSION = "v1"

    /** Gespeicherter Hash: Version, Runden, Salz und Ergebnis (Hex), durch „:“ getrennt. */
    data class Hashed(val iterations: Int, val salt: ByteArray, val hash: ByteArray) {
        fun encode(): String = listOf(VERSION, iterations.toString(), salt.hex(), hash.hex()).joinToString(":")

        override fun equals(other: Any?): Boolean =
            other is Hashed && iterations == other.iterations && salt.contentEquals(other.salt) && hash.contentEquals(other.hash)

        override fun hashCode(): Int = 31 * (31 * iterations + salt.contentHashCode()) + hash.contentHashCode()
    }

    /** Wie getippt → wie verglichen: Leerraum außen weg, kleingeschrieben, Unicode zusammengesetzt (NFC). */
    fun normalize(code: String): String = Normalizer.normalize(code.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT)

    /** Lang genug und nicht zu lang? Kürzere bzw. längere Eingaben in der Suche prüft niemand. */
    fun valid(code: String): Boolean = normalize(code).codePointCount().let { it in MIN_LENGTH..MAX_LENGTH }

    fun hash(code: String, random: SecureRandom = SecureRandom(), iterations: Int = ITERATIONS): Hashed {
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        return Hashed(iterations, salt, derive(normalize(code), salt, iterations))
    }

    /** Passt [code] zu [stored]? Vergleich in konstanter Zeit. */
    fun matches(code: String, stored: Hashed): Boolean {
        if (!valid(code)) return false
        return MessageDigest.isEqual(derive(normalize(code), stored.salt, stored.iterations), stored.hash)
    }

    /** Gespeicherten Hash lesen; null bei fehlendem bzw. unbekanntem Format. */
    fun decode(text: String?): Hashed? {
        val parts = text?.split(':') ?: return null
        if (parts.size != 4 || parts[0] != VERSION) return null
        val iterations = parts[1].toIntOrNull()?.takeIf { it in 1..10_000_000 } ?: return null
        val salt = parts[2].unhex() ?: return null
        val hash = parts[3].unhex()?.takeIf { it.size == HASH_BITS / 8 } ?: return null
        return Hashed(iterations, salt, hash)
    }

    private fun derive(normalized: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(normalized.toCharArray(), salt, iterations, HASH_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun String.codePointCount(): Int = codePointCount(0, length)

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    private fun String.unhex(): ByteArray? {
        if (length % 2 != 0 || isEmpty()) return null
        return ByteArray(length / 2) { i -> substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: return null }
    }
}
