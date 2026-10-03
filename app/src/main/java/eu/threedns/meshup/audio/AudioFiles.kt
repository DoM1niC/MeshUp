package eu.threedns.meshup.audio

import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.ui.components.Format
import java.util.Locale

/**
 * Musik und andere Tondateien als Datei-Nachricht (MP3, WAV, M4A/AAC, Ogg/Opus, FLAC …): erkennen – am MIME, fehlt der,
 * an der Endung; die ersten Bytes prüft [eu.threedns.meshup.files.MediaSniffer] –, beschriften und für „Speichern“
 * benennen. Rein, ohne Android (geprüft in AudioFilesTest). Sprachnachrichten, auch lange als Datei gekommene, zeigt die
 * App weiter als Sprachnachricht.
 */
object AudioFiles {
    /** Hier landet „Speichern“ (MediaStore, relativ zum gemeinsamen Speicher): Musik/MeshUp. */
    const val SAVE_FOLDER = "Music/MeshUp"

    /** Endung → MIME der Formate, die der Player kennt. */
    private val EXTENSIONS = mapOf(
        "mp3" to "audio/mpeg",
        "mp2" to "audio/mpeg",
        "mpga" to "audio/mpeg",
        "wav" to "audio/x-wav",
        "wave" to "audio/x-wav",
        "m4a" to "audio/mp4",
        "m4b" to "audio/mp4",
        "aac" to "audio/aac",
        "ogg" to "audio/ogg",
        "oga" to "audio/ogg",
        "opus" to "audio/ogg",
        "flac" to "audio/flac",
        "amr" to "audio/amr",
        "awb" to "audio/amr-wb",
        "3ga" to "audio/3gpp",
        "mka" to "audio/x-matroska",
        "weba" to "audio/webm",
    )

    /** MIME (auch Schreibweisen anderer Apps) → kurzer Typ und übliche Endung. */
    private val TYPES = mapOf(
        "audio/mpeg" to ("MP3" to "mp3"),
        "audio/mp3" to ("MP3" to "mp3"),
        "audio/mpeg3" to ("MP3" to "mp3"),
        "audio/x-mpeg" to ("MP3" to "mp3"),
        "audio/x-wav" to ("WAV" to "wav"),
        "audio/wav" to ("WAV" to "wav"),
        "audio/wave" to ("WAV" to "wav"),
        "audio/vnd.wave" to ("WAV" to "wav"),
        "audio/mp4" to ("M4A" to "m4a"),
        "audio/x-m4a" to ("M4A" to "m4a"),
        "audio/m4a" to ("M4A" to "m4a"),
        "audio/aac" to ("AAC" to "aac"),
        "audio/x-aac" to ("AAC" to "aac"),
        "audio/aac-adts" to ("AAC" to "aac"),
        "audio/ogg" to ("OGG" to "ogg"),
        "application/ogg" to ("OGG" to "ogg"),
        "audio/vorbis" to ("OGG" to "ogg"),
        "audio/opus" to ("OPUS" to "opus"),
        "audio/flac" to ("FLAC" to "flac"),
        "audio/x-flac" to ("FLAC" to "flac"),
        "audio/amr" to ("AMR" to "amr"),
        "audio/amr-wb" to ("AMR" to "awb"),
        "audio/3gpp" to ("3GP" to "3ga"),
        "audio/webm" to ("WEBM" to "weba"),
        "audio/x-matroska" to ("MKA" to "mka"),
    )

    /** „audio/…“, aber keine Tondatei: Wiedergabelisten. */
    private val PLAYLISTS = setOf("audio/x-mpegurl", "audio/mpegurl", "audio/x-scpls", "audio/scpls")

    /** Eine Tondatei? Am MIME; ist der unbrauchbar („application/octet-stream“, leer), an der Endung. */
    fun isAudio(mime: String?, name: String?): Boolean {
        val m = normalized(mime)
        return when {
            m in PLAYLISTS -> false
            m.startsWith("audio/") -> true
            m == "application/ogg" || m == "application/x-ogg" -> true
            else -> isVague(m) && extensionMime(name) != null
        }
    }

    /** Sagt der MIME nichts über den Inhalt? Dann entscheiden Endung bzw. die ersten Bytes. */
    fun isVague(mime: String?): Boolean {
        val m = normalized(mime)
        return m.isEmpty() || m.endsWith("octet-stream") || m.contains('*') || m == "application/unknown"
    }

    /** MIME zur Endung (nur Tonformate), sonst null. */
    fun extensionMime(name: String?): String? = extension(name)?.let { EXTENSIONS[it] }

    /** Kurzer Typ für die Blase: „MP3“, „WAV“, „FLAC“ … – nach der Endung, sonst nach dem MIME. */
    fun typeLabel(name: String?, mime: String?): String {
        val ext = extension(name)
        if (ext != null && ext in EXTENSIONS) return ext.uppercase(Locale.ROOT)
        TYPES[normalized(mime)]?.let { return it.first }
        return ext?.takeIf { it.length <= 5 }?.uppercase(Locale.ROOT) ?: "AUDIO"
    }

    /** Titel aus den Tags, sonst der Dateiname ohne Endung. */
    fun title(tagTitle: String?, fileName: String?): String {
        clean(tagTitle)?.let { return it }
        val name = fileName.orEmpty().trim()
        return baseName(name).ifBlank { name }
    }

    /** Interpret aus den Tags (sonst der Album-Interpret); null, wenn keiner drinsteht. */
    fun artist(artist: String?, albumArtist: String? = null): String? = clean(artist) ?: clean(albumArtist)

    /**
     * Eine Zeile für Chatliste, Benachrichtigung und Zitat: „Titel – Interpret“; ohne Interpret nur der Titel, ohne Tags
     * der Dateiname ohne Endung ([title]).
     */
    fun label(tagTitle: String?, artist: String?, fileName: String?): String {
        val title = title(tagTitle, fileName)
        val by = clean(artist) ?: return title
        return if (title.isEmpty()) by else "$title – $by"
    }

    /** „0:42“, „3:45“, ab einer Stunde „1:02:03“. */
    fun duration(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) {
            String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        } else {
            String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
        }
    }

    /** Während der Wiedergabe „1:23 / 3:45“; ohne bekannte Dauer nur die Stelle. */
    fun progress(positionMs: Long, durationMs: Long): String =
        if (durationMs > 0) duration(positionMs) + " / " + duration(durationMs) else duration(positionMs)

    /** „MP3 · 4,2 MB“ – Typ und Größe klein unter der Blase. */
    fun details(name: String?, mime: String?, size: Long, texts: TextSource = AppTexts): String =
        typeLabel(name, mime) + " · " + Format.bytes(size, texts)

    /** Wohin und unter welchem Namen „Speichern“ eine Tondatei legt. */
    data class SaveTarget(val folder: String, val name: String, val mime: String)

    /**
     * Ziel für „Speichern“ unter [SAVE_FOLDER]: der Dateiname, wie er kam – fehlt eine Ton-Endung, kommt die des Formats
     * dazu –, und der Typ zur Endung. MediaStore verlangt, dass beide zusammenpassen, sonst hängt es selbst eine Endung an
     * oder lehnt ab. [systemMime]: MIME des Systems zur Endung (MimeTypeMap) – genau das, was MediaStore erwartet.
     */
    fun saveTarget(name: String, mime: String, systemMime: (String) -> String? = { null }): SaveTarget {
        val clean = name.trim().ifBlank { "Audio" }
        val ext = extension(clean)
        if (ext != null && ext in EXTENSIONS) {
            val type = systemMime(ext)?.takeIf { it.startsWith("audio/") } ?: EXTENSIONS.getValue(ext)
            return SaveTarget(SAVE_FOLDER, clean, type)
        }
        val m = normalized(mime)
        val known = TYPES[m]
        if (known != null) {
            val type = systemMime(known.second)?.takeIf { it.startsWith("audio/") } ?: EXTENSIONS[known.second] ?: m
            return SaveTarget(SAVE_FOLDER, clean + "." + known.second, type)
        }
        // Unbekannter Ton-Typ: so lassen, wie er kam (das System ergänzt notfalls die Endung).
        return SaveTarget(SAVE_FOLDER, clean, m.takeIf { it.startsWith("audio/") && !it.contains('*') } ?: "audio/mpeg")
    }

    /** Endung in Kleinbuchstaben; null ohne (auch bei „.versteckt“). */
    fun extension(name: String?): String? {
        val n = name?.trim().orEmpty()
        val dot = n.lastIndexOf('.')
        if (dot <= 0 || dot == n.length - 1) return null
        return n.substring(dot + 1).lowercase(Locale.ROOT)
    }

    /** Dateiname ohne kurze Endung („Lied.mp3“ → „Lied“; „a.b.flac“ → „a.b“). */
    private fun baseName(name: String): String {
        val ext = extension(name) ?: return name
        return if (ext.length <= 5) name.substring(0, name.length - ext.length - 1) else name
    }

    private fun clean(text: String?): String? = text?.trim()?.replace(WHITESPACE, " ")?.takeIf { it.isNotEmpty() }

    private fun normalized(mime: String?): String = mime?.lowercase(Locale.ROOT)?.substringBefore(';')?.trim().orEmpty()

    private val WHITESPACE = Regex("\\s+")
}
