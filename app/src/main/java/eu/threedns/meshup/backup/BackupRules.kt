package eu.threedns.meshup.backup

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ln

/**
 * Mindestanforderungen an das Backup-Passwort. Ein Backup enthält die privaten Schlüssel und
 * liegt womöglich in einer Cloud – wer die Datei hat, kann offline raten. Argon2id bremst jeden
 * Versuch, gegen ein kurzes oder naheliegendes Passwort hilft das trotzdem nicht.
 */
object BackupPassword {
    const val MIN_LENGTH = 10

    enum class Problem { TOO_SHORT, ONLY_DIGITS, TOO_SIMPLE }

    /** Was dem Passwort fehlt; leer = erfüllt die Mindestanforderungen. */
    fun problems(password: CharSequence): Set<Problem> {
        val result = mutableSetOf<Problem>()
        if (Character.codePointCount(password, 0, password.length) < MIN_LENGTH) result += Problem.TOO_SHORT
        if (password.isNotEmpty() && password.all { it.isDigit() }) result += Problem.ONLY_DIGITS
        if (password.isNotEmpty() && isSimple(password.toString())) result += Problem.TOO_SIMPLE
        return result
    }

    /**
     * Grobe Stärke für die Anzeige: 0 = erfüllt die Anforderungen nicht, 1 = ausreichend, 2 = gut,
     * 3 = stark. Geschätzt aus Länge und Zeichenvorrat (Kleinbuchstaben, Großbuchstaben, Ziffern,
     * Sonderzeichen, Umlaute und andere Schriften).
     */
    fun strength(password: CharSequence): Int {
        if (problems(password).isNotEmpty()) return 0
        var pool = 0
        if (password.any { it in 'a'..'z' }) pool += 26
        if (password.any { it in 'A'..'Z' }) pool += 26
        if (password.any { it in '0'..'9' }) pool += 10
        if (password.any { it.code in 0x20..0x7e && !it.isLetterOrDigit() }) pool += 33
        if (password.any { it.code > 0x7e }) pool += 40
        val bits = password.length * ln(pool.coerceAtLeast(2).toDouble()) / ln(2.0)
        return when {
            bits < 55 -> 1
            bits < 80 -> 2
            else -> 3
        }
    }

    /** Wenige verschiedene Zeichen, eine Tastatur- oder Zahlenfolge, Wiederholung oder ein Allerweltswort. */
    private fun isSimple(password: String): Boolean {
        val lower = password.lowercase(Locale.ROOT)
        if (lower.toSet().size < 5) return true
        if (SEQUENCES.any { it.contains(lower) || it.reversed().contains(lower) }) return true
        if (isRepetition(lower)) return true
        val core = lower.trim { !it.isLetter() }
        return core in COMMON
    }

    /** „abcabcabcabc“: das Ganze ist ein kurzer Baustein, mehrfach hintereinander. */
    private fun isRepetition(s: String): Boolean =
        (1..s.length / 2).any { unit -> s.length % unit == 0 && s.chunked(unit).toSet().size == 1 }

    private val SEQUENCES = listOf(
        "abcdefghijklmnopqrstuvwxyz",
        "01234567890123456789",
        "qwertzuiopüasdfghjklöäyxcvbnm",
        "qwertyuiopasdfghjklzxcvbnm",
        "azertyuiopqsdfghjklmwxcvbn",
    )

    private val COMMON = setOf(
        "passwort", "password", "meshup", "backup", "geheim", "secret", "qwertz", "qwerty",
        "hallo", "hello", "letmein", "iloveyou", "sommer", "summer", "winter", "admin",
        "passwortpasswort", "passwordpassword", "meshupbackup", "backupmeshup",
        // Die Beispiele aus dem Tipp im Dialog (strings_backup.xml) – die probiert man zuerst.
        "wolke tinte fahrrad salz", "cloud ink bicycle salt",
    )
}

/** Wie oft automatisch gesichert wird. */
enum class BackupFrequency(val days: Int) {
    OFF(0),
    DAILY(1),
    WEEKLY(7),
    ;

    val periodMillis: Long get() = days * 24L * 3600_000L

    /**
     * Spielraum des JobSchedulers: der Job startet irgendwann im letzten Viertel jedes Zeitraums,
     * zwei Läufe liegen also mindestens drei Viertel auseinander.
     */
    val flexMillis: Long get() = periodMillis / 4

    /**
     * Ist ein automatisches Backup fällig? Nach dem letzten erfolgreichen ([lastSuccess]) muss
     * gut ein Zeitraum vergangen sein – mit Spielraum für den Startzeitpunkt des Jobs, aber nicht
     * so viel, dass „Jetzt sichern“ und der nächste Job zwei Backups kurz hintereinander machen.
     * Eine zurückgestellte Uhr (letztes Backup „in der Zukunft“) zählt als fällig.
     */
    fun isDue(lastSuccess: Long, now: Long): Boolean = this != OFF &&
        (lastSuccess <= 0 || now < lastSuccess || now - lastSuccess >= periodMillis - flexMillis - DUE_SLACK_MS)

    companion object {
        /** Der Job darf etwas früher als nach drei Vierteln starten (Uhr, Ungenauigkeit des Systems). */
        private const val DUE_SLACK_MS = 3600_000L

        fun of(days: Int): BackupFrequency = entries.firstOrNull { it.days == days } ?: OFF
    }
}

/**
 * Dateinamen der automatischen Backups und welche beim Aufräumen gehen. Der Name trägt eine
 * kurze Kennung des Geräts – nicht die Kurz-ID –, damit sich zwei Geräte im selben Ordner nicht
 * gegenseitig ihre Backups löschen: auch zwei Geräte desselben Kontos (Mehrgeräte, Entscheidung 12)
 * und ein Gerät, auf dem ein Backup des Hauptgeräts wiederhergestellt wurde, während das alte noch
 * sichert (Risiko R8). Aufgeräumt wird nur, was die eigene Kennung trägt.
 */
object BackupNames {
    const val EXTENSION = "meshup"
    private const val PREFIX = "MeshUp-Backup-"
    private const val PART = ".part"
    private const val STALE_PART_MS = 24 * 3600_000L
    private val TAG = Regex("^[0-9a-f]{8}$")

    /** Acht Hex-Zeichen aus einem Schlüssel. */
    fun tag(publicKey: ByteArray): String = Crypto.sha256("MeshUp-Backup-Name".toByteArray(), publicKey).copyOf(4).toHex()

    /**
     * Kennung dieses Geräts, wenn es noch keine hat (sie gilt dann für immer – auch wenn sich mit der Rolle der
     * Geräteschlüssel ändert): wie bisher aus dem Geräteschlüssel [deviceKey], damit ein Gerät nach dem Update seine
     * alten Backups weiter aufräumt. Direkt nach dem Wiederherstellen ([restored]) zufällig – dann hat dieses Gerät
     * denselben Schlüssel wie das, von dem das Backup stammt, und dieselbe Kennung ließe beide die Backups des
     * anderen löschen.
     */
    fun initialTag(deviceKey: ByteArray, restored: Boolean, random: () -> ByteArray = { Crypto.randomBytes(4) }): String =
        if (restored) random().copyOf(4).toHex() else tag(deviceKey)

    /** Gespeicherte Kennung brauchbar? */
    fun validTag(tag: String?): Boolean = tag != null && TAG.matches(tag)

    /** „MeshUp-Backup-1a2b3c4d-20261003-143005.meshup“ – sortiert sich nach dem Zeitpunkt. */
    fun automatic(tag: String, time: Long): String =
        PREFIX + tag + "-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(time)) + "." + EXTENSION

    /** Vorschlag beim Speichern von Hand: „MeshUp-Backup-2026-10-03.meshup“. */
    fun manual(time: Long): String = PREFIX + SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(time)) + "." + EXTENSION

    /** Während des Schreibens: erst nach Erfolg wird umbenannt. */
    fun partial(name: String): String = name + PART

    fun isAutomatic(name: String, tag: String): Boolean = name.startsWith("$PREFIX$tag-") && name.endsWith(".$EXTENSION")

    /** Irgendein MeshUp-Backup bzw. eine Kontoübertragung (zum Anbieten beim Wiederherstellen). */
    fun isBackup(name: String): Boolean = name.endsWith(".$EXTENSION")

    /**
     * Welche Dateien beim Aufräumen gelöscht werden: von den automatischen Backups dieses Kontos
     * alle bis auf die [keep] neuesten, dazu liegen gebliebene Teil-Dateien (Abbruch mitten im
     * Schreiben), die älter als einen Tag sind. [files] = Name zu letzter Änderung.
     */
    fun toDelete(files: Map<String, Long>, tag: String, keep: Int, now: Long): List<String> {
        val complete = files.keys.filter { isAutomatic(it, tag) }.sortedDescending()
        val stale = files.filter { (name, modified) ->
            name.endsWith(PART) && isAutomatic(name.removeSuffix(PART), tag) && now - modified > STALE_PART_MS
        }.keys
        return complete.drop(keep.coerceAtLeast(1)) + stale.sorted()
    }
}
