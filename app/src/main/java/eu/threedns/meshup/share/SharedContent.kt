package eu.threedns.meshup.share

import android.net.Uri
import java.util.Locale

/** Wie ein geteilter Inhalt gesendet wird. */
enum class ShareKind {
    /** Foto: komprimiert (Qualitätswahl) oder als Original-Datei. */
    IMAGE,

    /** Video: komprimiert in der gewählten Stufe, P2P in Blöcken. */
    VIDEO,

    /** Alles andere (PDF, Audio, Kontakte, Archive …): als Datei, P2P in Blöcken. */
    FILE,
}

/**
 * Ein an MeshUp geteiltes Medium bzw. eine Datei. [uri] zeigt auf eine Kopie im eigenen Cache
 * (FileProvider) – sie bleibt lesbar, auch wenn die teilende App ihr Leserecht zurückzieht.
 */
data class SharedItem(val uri: Uri, val name: String, val mime: String, val size: Long, val kind: ShareKind)

/**
 * Was an MeshUp geteilt wurde: [text] (Text oder Link; bei Dateien die Bildunterschrift des ersten
 * Teils) und die [items]. [skipped] zählt, was nicht übernommen werden konnte (zu groß, nicht
 * lesbar, über der Höchstzahl).
 */
data class SharedContent(val text: String?, val items: List<SharedItem>, val skipped: Int = 0) {
    /** Fotos und Videos – sie gehen über den Sendedialog mit Vorschau und Qualitätswahl. */
    val media: List<SharedItem> get() = items.filter { it.kind != ShareKind.FILE }

    /** Dokumente und andere Dateien. */
    val files: List<SharedItem> get() = items.filter { it.kind == ShareKind.FILE }

    val isTextOnly: Boolean get() = items.isEmpty() && !text.isNullOrBlank()

    /** Als eigener Status möglich: nur Text oder nur Fotos/Videos. */
    val canPostStatus: Boolean get() = ShareRules.canPostStatus(!text.isNullOrBlank(), items.map { it.kind })

    /** Auch an Pseudonym-Chats (anonyme Gruppen): dort gehen nur Texte und Fotos. */
    val allowsAnonymous: Boolean get() = ShareRules.allowsAnonymous(items.map { it.kind })
}

/** Reine Regeln fürs Teilen an MeshUp – ohne Android, damit sie prüfbar bleiben. */
object ShareRules {
    /** Höchstens so viele Teile auf einmal (wie bei Alben im Chat). */
    const val MAX_ITEMS = 30

    private const val OCTET = "application/octet-stream"

    /** Bilder, die MeshUp als Foto senden kann (Android dekodiert sie); alles andere „image/…“ geht als Datei. */
    private val PHOTO_TYPES = setOf(
        "image/jpeg", "image/jpg", "image/pjpeg", "image/png", "image/webp", "image/heic", "image/heif",
        "image/gif", "image/bmp", "image/x-ms-bmp", "image/avif",
    )

    /** Häufige Endungen – falls weder die teilende App noch der Intent einen Typ nennt. */
    private val EXTENSIONS = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp",
        "heic" to "image/heic", "heif" to "image/heif", "gif" to "image/gif", "bmp" to "image/bmp", "avif" to "image/avif",
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime", "3gp" to "video/3gpp", "mkv" to "video/x-matroska",
        "webm" to "video/webm", "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "ogg" to "audio/ogg",
        "opus" to "audio/ogg", "wav" to "audio/wav", "flac" to "audio/flac", "pdf" to "application/pdf", "txt" to "text/plain",
        "vcf" to "text/x-vcard", "zip" to "application/zip", "apk" to "application/vnd.android.package-archive",
    )

    /**
     * MIME-Typ eines geteilten Stroms. Vorrang hat, was der Anbieter der Datei sagt ([resolverType]),
     * dann die Dateiendung von [name], dann ein eindeutiger Typ aus dem Intent ([intentType]). Ein
     * Platzhalter für eine ganze Art (etwa „alle Bilder“) aus dem Intent bleibt als Hinweis
     * erhalten. [lookup] fragt in der App zusätzlich Androids MimeTypeMap nach unbekannten Endungen.
     */
    fun mimeOf(resolverType: String?, intentType: String?, name: String?, lookup: (String) -> String? = { null }): String {
        val resolved = resolverType?.lowercase(Locale.ROOT)?.trim()
        if (!resolved.isNullOrEmpty() && resolved != OCTET && !resolved.contains('*')) return resolved
        val ext = name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() && it.length <= 8 }
        ext?.let { e -> (EXTENSIONS[e] ?: lookup(e))?.let { return it } }
        val declared = intentType?.lowercase(Locale.ROOT)?.trim()?.takeIf { it.isNotEmpty() && it != "*/*" }
        if (declared != null && !declared.contains('*')) return declared
        if (declared != null && declared.endsWith("/*")) return declared
        return resolved?.takeIf { it.isNotEmpty() } ?: OCTET
    }

    /** Wie der Teil gesendet wird: Foto, Video oder Datei. */
    fun kindOf(mime: String): ShareKind {
        val m = mime.lowercase(Locale.ROOT)
        return when {
            m in PHOTO_TYPES || m == "image/*" -> ShareKind.IMAGE
            m.startsWith("video/") -> ShareKind.VIDEO
            else -> ShareKind.FILE
        }
    }

    /** Status: Text allein oder nur Fotos/Videos (mit Text als Bildunterschrift) – keine Dateien. */
    fun canPostStatus(hasText: Boolean, kinds: List<ShareKind>): Boolean =
        if (kinds.isEmpty()) hasText else kinds.none { it == ShareKind.FILE }

    /** In Pseudonym-Chats gehen keine großen Dateien (P2P würde das Gerät verraten): nur Texte und Fotos. */
    fun allowsAnonymous(kinds: List<ShareKind>): Boolean = kinds.all { it == ShareKind.IMAGE }

    /**
     * Text eines Teilens: [text] getrimmt; fehlt er, der Betreff ([subject]). Viele Apps schicken
     * den Seitentitel als Betreff und den Link als Text – dann bleibt es beim Link (die
     * Linkvorschau zeigt den Titel ohnehin). Mit Dateien ([hasFiles]) zählt der Betreff nicht: Der
     * Text würde zur Bildunterschrift, und als Betreff kommt dort nur ein Titel, den der Nutzer
     * nicht geschrieben hat (Androids Screenshot „Screenshot (12.12.2026 …)“, Galerien den
     * Dateinamen). Die Bildunterschrift bleibt dann leer, bis er selbst etwas tippt.
     */
    fun textOf(text: CharSequence?, subject: String?, hasFiles: Boolean = false, maxLength: Int = 8000): String? {
        val t = text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: subject?.takeUnless { hasFiles }?.trim()?.takeIf { it.isNotEmpty() }
        return t?.take(maxLength)
    }

    /**
     * Sicherer Dateiname für die Kopie: ohne Pfad und Steuerzeichen, höchstens 120 Zeichen; ohne
     * brauchbaren Namen [fallback]. Fehlt die Endung, kommt die zum Typ passende dazu – daran
     * erkennt der FileProvider später den Typ. [extensionOf] fragt in der App Androids MimeTypeMap.
     */
    fun fileName(display: String?, mime: String, fallback: String, extensionOf: (String) -> String? = { null }): String {
        val base = display?.substringAfterLast('/')?.substringAfterLast('\\')
            ?.filter { it >= ' ' && it !in "<>:\"|?*" }
            ?.trim()?.trim('.')
            ?.takeIf { it.isNotEmpty() }
            ?: fallback
        val ext = base.substringAfterLast('.', "").takeIf { base.contains('.') && it.length in 1..10 && !it.contains(' ') }
        val known = EXTENSIONS.entries.firstOrNull { it.value == mime.lowercase(Locale.ROOT) }?.key ?: extensionOf(mime)
        val named = if (ext != null || known == null) base else "$base.$known"
        if (named.length <= 120) return named
        val keep = (ext ?: known)?.let { ".$it" } ?: ""
        return named.take(120 - keep.length) + keep
    }

    /**
     * Ist das Bild in ClipData nur das Vorschaubild fürs Teilen-Menü? Apps, die einen Link teilen (Typ „text/…“ mit Text),
     * hängen dort ein Miniaturbild an, das Android über der Auswahl zeigt – gemeint ist nur der Link, nicht ein Foto dazu.
     * Die Linkvorschau im Chat zeigt ohnehin ein Bild. Echte Anhänge kommen über EXTRA_STREAM bzw. ohne Text.
     */
    fun clipIsPreview(intentType: String?, hasText: Boolean): Boolean =
        hasText && intentType?.trim()?.startsWith("text/", ignoreCase = true) == true

    /** Nur Inhalte über einen ContentProvider: „file://“ könnte auf eigene, private Dateien zeigen. */
    fun acceptsScheme(scheme: String?): Boolean = scheme.equals("content", ignoreCase = true)

    /**
     * Zeigt [authority] einer content-Adresse auf den eigenen FileProvider ([own])? MeshUp liest dort mit eigenen Rechten auch
     * das, worauf die teilende App keine hat. Vor dem Namen darf eine Benutzernummer stehen („0@…“) – Android nimmt sie weg.
     */
    fun ownFile(authority: String?, own: String): Boolean = authority?.substringAfterLast('@').equals(own, ignoreCase = true)
}
