package eu.threedns.meshup.net

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.security.NetworkSecurityPolicy
import android.util.Log
import eu.threedns.meshup.files.OrientedImages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.IDN
import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/** Host einer absoluten URL: klein geschrieben, ohne Benutzer, Port und Punkt am Ende. */
internal fun hostOf(url: String): String? {
    val start = url.indexOf("://").takeIf { it > 0 }?.plus(3) ?: return null
    val end = url.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) url.length else it }
    val hostAndPort = url.substring(start, end).substringAfterLast('@')
    val host = if (hostAndPort.startsWith('[')) hostAndPort.substringBefore(']') + ']' else hostAndPort.substringBefore(':')
    return host.trimEnd('.').lowercase().ifEmpty { null }
}

/**
 * Link-Vorschau wie bei WhatsApp: Der Absender lädt die Seite und schickt das
 * Ergebnis mit der Nachricht; Empfänger laden nie selbst etwas nach.
 *
 * [url] ist der Link wie im Text (nicht das Ziel von Weiterleitungen), [image]
 * ein kleines JPEG — längste Seite höchstens [MAX_IMAGE_SIDE] px, höchstens
 * [MAX_IMAGE_BYTES] Bytes.
 */
data class LinkPreview(
    val url: String,
    val title: String?,
    val description: String?,
    val siteName: String?,
    val image: ByteArray?,
) {
    // Eigene equals/hashCode: Ein ByteArray vergleicht sonst nur die Referenz.
    override fun equals(other: Any?): Boolean =
        this === other || other is LinkPreview && url == other.url && title == other.title &&
            description == other.description && siteName == other.siteName && image contentEquals other.image

    override fun hashCode(): Int {
        var result = url.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + description.hashCode()
        result = 31 * result + siteName.hashCode()
        result = 31 * result + image.contentHashCode()
        return result
    }

    companion object {
        const val MAX_TITLE_LENGTH = 200
        const val MAX_DESCRIPTION_LENGTH = 300
        const val MAX_SITE_NAME_LENGTH = 100
        const val MAX_IMAGE_SIDE = 400
        const val MAX_IMAGE_BYTES = 48 * 1024
    }
}

/** Ergebnis von [LinkPreviewParser.parse]; [imageUrl] ist absolut und http(s). */
data class ParsedPage(val title: String?, val description: String?, val siteName: String?, val imageUrl: String?)

/**
 * Liest Titel, Beschreibung, Seitenname und Bild aus HTML (Open Graph, Twitter
 * Cards, Standard-Tags). Bewusst ohne DOM, damit kaputtes Markup nicht stört,
 * und ohne Android-Abhängigkeiten, damit es in JVM-Tests läuft.
 */
object LinkPreviewParser {
    private val TITLE_KEYS = listOf("og:title", "twitter:title")
    private val DESCRIPTION_KEYS = listOf("og:description", "twitter:description", "description")
    private val SITE_NAME_KEYS = listOf("og:site_name")

    // og:image:url ist ein Synonym für og:image; itemprop="image" (schema.org) nutzt etwa Google.
    private val IMAGE_KEYS = listOf("og:image:secure_url", "og:image", "og:image:url", "twitter:image", "twitter:image:src", "image", "thumbnailurl")
    private val KEY_ATTRIBUTES = listOf("property", "name", "itemprop")

    /**
     * Titel von Sperr- und Prüfseiten (Cloudflare, Akamai, Amazon …): Das ist keine Vorschau der Seite, sondern ein
     * „Bist du ein Mensch?“ – lieber gar keine Vorschau bzw. ein zweiter Versuch.
     */
    private val BLOCKED_PREFIXES = listOf(
        "just a moment", "attention required", "access denied", "pardon our interruption", "robot check", "are you a robot",
        "verifying you are human", "ddos-guard", "bot verification", "zugriff verweigert",
    )

    /** Allgemeine Wörter zählen nur als ganzer Titel („Forbidden Planet“ ist eine Seite). */
    private val BLOCKED_TITLES = setOf(
        "forbidden", "403 forbidden", "error 403", "request blocked", "security check", "one more step", "please wait", "captcha",
        "sicherheitsüberprüfung", "einen moment", "bitte warten", "zugriff verweigert",
    )
    private val OEMBED_JSON = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Attribut mit Wert in "…", '…' oder ohne Anführungszeichen. */
    private val ATTRIBUTE = Regex("""([^\s"'<>/=]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'<>`=]+)))?""")
    private val ENTITY = Regex("""&(?:#(\d{1,7})|#[xX]([0-9a-fA-F]{1,6})|([A-Za-z][A-Za-z0-9]{1,31}));""")
    private val TAG = Regex("""<[^>]*>""")
    private val WHITESPACE = Regex("""[\s\p{Z}\p{Cc}]+""")
    private val INVISIBLE = Regex("[\u00AD\u200B\u2060\uFEFF]")
    private val CHARSET_PARAM = Regex("""charset\s*=\s*["']?([A-Za-z0-9._:\-]+)""", RegexOption.IGNORE_CASE)
    private val SCHEME_AND_SLASHES = Regex("""^(?:[A-Za-z][A-Za-z0-9+.-]*:)?//""")
    private val HTTP_SCHEMES = setOf("http", "https")
    private val WINDOWS_1252: Charset? = runCatching { Charset.forName("windows-1252") }.getOrNull()
    private const val HEX = "0123456789ABCDEF"

    private val NAMED_ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0", "shy" to "\u00AD",
        "auml" to "ä", "ouml" to "ö", "uuml" to "ü", "Auml" to "Ä", "Ouml" to "Ö", "Uuml" to "Ü", "szlig" to "ß",
        "ndash" to "–", "mdash" to "—", "hellip" to "…", "laquo" to "«", "raquo" to "»",
        "bdquo" to "„", "ldquo" to "“", "rdquo" to "”", "sbquo" to "‚", "lsquo" to "‘", "rsquo" to "’",
        "euro" to "€", "copy" to "©", "reg" to "®", "trade" to "™", "middot" to "·", "bull" to "•",
    )

    // Obergrenzen, damit auch absichtlich kaputtes HTML nicht ewig dauert.
    private const val MAX_TAGS = 1000
    private const val MAX_TAG_LENGTH = 16 * 1024
    private const val MAX_TITLE_SOURCE = 4 * 1024
    private const val CHARSET_SCAN_BYTES = 8 * 1024

    fun parse(html: String, pageUrl: String): ParsedPage {
        val doc = withoutScriptsAndComments(html)
        val meta = metaContents(doc)

        fun text(keys: List<String>): String? =
            keys.firstNotNullOfOrNull { key -> meta[key]?.firstNotNullOfOrNull { clean(it).ifEmpty { null } } }

        val imageUrl = IMAGE_KEYS.firstNotNullOfOrNull { key ->
            meta[key]?.firstNotNullOfOrNull { httpUrl(decodeEntities(it).trim(), base = pageUrl) }
        } ?: imageSourceLink(doc, pageUrl)
        val siteName = text(SITE_NAME_KEYS) ?: hostOf(pageUrl)?.let { IDN.toUnicode(it).removePrefix("www.") }
        return ParsedPage(
            title = (text(TITLE_KEYS) ?: titleTag(doc))?.shorten(LinkPreview.MAX_TITLE_LENGTH),
            description = text(DESCRIPTION_KEYS)?.shorten(LinkPreview.MAX_DESCRIPTION_LENGTH),
            siteName = siteName?.shorten(LinkPreview.MAX_SITE_NAME_LENGTH),
            imageUrl = imageUrl,
        )
    }

    /**
     * Antwort eines oEmbed-Endpunkts (etwa YouTube: Titel, Kanal, Vorschaubild) als [ParsedPage]; null, wenn sie keinen
     * Titel hat. Beschreibung ist der Urheber (Kanal), Seitenname der Anbieter.
     */
    fun parseOEmbed(json: String, pageUrl: String): ParsedPage? {
        val obj = try {
            OEMBED_JSON.parseToJsonElement(json).jsonObject
        } catch (e: Exception) {
            return null
        }
        fun field(name: String) = (obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { clean(it) }?.ifEmpty { null }
        val title = field("title") ?: return null
        return ParsedPage(
            title = title.shorten(LinkPreview.MAX_TITLE_LENGTH),
            description = field("author_name")?.shorten(LinkPreview.MAX_DESCRIPTION_LENGTH),
            siteName = (field("provider_name") ?: hostOf(pageUrl)?.removePrefix("www."))?.shorten(LinkPreview.MAX_SITE_NAME_LENGTH),
            imageUrl = field("thumbnail_url")?.let { httpUrl(it, base = pageUrl) },
        )
    }

    /** Sieht [page] wie eine Sperr- bzw. Prüfseite aus statt wie die Seite selbst? */
    fun looksBlocked(page: ParsedPage): Boolean {
        val title = page.title?.lowercase()?.trim()?.trimEnd('.', '…', '!', ' ') ?: return false
        return title in BLOCKED_TITLES || BLOCKED_PREFIXES.any { title.startsWith(it) }
    }

    /** <link rel="image_src" href="…"> – älterer Vorschau-Hinweis (Facebook vor Open Graph), manche Seiten haben nur den. */
    private fun imageSourceLink(doc: String, pageUrl: String): String? {
        forEachTag(doc, "link") { attributes ->
            val rel = attributes["rel"]?.lowercase()?.split(' ', '\t', '\n') ?: return@forEachTag
            if ("image_src" in rel) attributes["href"]?.let { httpUrl(decodeEntities(it).trim(), base = pageUrl) }?.let { return it }
        }
        return null
    }

    /**
     * Zeichensatz einer Seite: aus dem Content-Type-Header, sonst aus <meta charset>
     * oder http-equiv in den ersten Bytes, sonst UTF-8. ISO-8859-1 und ASCII liest
     * der Browser als Windows-1252 — hier genauso.
     */
    internal fun charsetOf(contentType: String?, body: ByteArray): Charset {
        contentType?.let { CHARSET_PARAM.find(it) }?.let { charsetNamed(it.groupValues[1]) }?.let { return it }
        val head = String(body, 0, minOf(body.size, CHARSET_SCAN_BYTES), Charsets.ISO_8859_1)
        forEachTag(withoutScriptsAndComments(head), "meta") { attributes ->
            val declared = attributes["charset"]
                ?: attributes["content"]
                    ?.takeIf { attributes["http-equiv"].equals("content-type", ignoreCase = true) }
                    ?.let { CHARSET_PARAM.find(it)?.groupValues?.get(1) }
            val charset = declared?.let { charsetNamed(it) }
            // Als UTF-16 ließe sich dieses <meta> gar nicht lesen — gemeint ist dann UTF-8.
            if (charset != null) return if (charset.name().startsWith("UTF-16")) Charsets.UTF_8 else charset
        }
        return Charsets.UTF_8
    }

    /** [url] — relativ zu [base], falls angegeben — als absolute http(s)-URL in ASCII-Form, sonst null. */
    internal fun httpUrl(url: String, base: String? = null): String? = try {
        var uri = URI(asciiUrl(url))
        if (base != null) {
            var baseUri = URI(asciiUrl(base))
            // Ältere URI-Implementierungen (Android) machen aus „https://a.de“ + „b.jpg“ sonst „https://a.deb.jpg“.
            if (baseUri.rawPath.isNullOrEmpty()) baseUri = baseUri.resolve("/")
            uri = baseUri.resolve(uri)
        }
        if (uri.scheme?.lowercase() in HTTP_SCHEMES && !uri.rawAuthority.isNullOrEmpty()) uri.toString() else null
    } catch (e: URISyntaxException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /**
     * Bringt eine URL in eine Form, die java.net.URI annimmt: internationaler Host
     * als Punycode; Leerzeichen, Umlaute, „|“, „[]“ im Pfad usw. prozentkodiert.
     * Gültige %-Sequenzen bleiben unverändert.
     */
    internal fun asciiUrl(url: String): String {
        val s = url.trim()
        val prefix = SCHEME_AND_SLASHES.find(s) ?: return escape(s)
        val authorityStart = prefix.range.last + 1
        val authorityEnd = s.indexOfAny(charArrayOf('/', '?', '#'), authorityStart).let { if (it < 0) s.length else it }
        val authority = s.substring(authorityStart, authorityEnd)
        val userInfoEnd = authority.lastIndexOf('@') + 1
        val hostAndPort = authority.substring(userInfoEnd)
        val portStart = hostAndPort.lastIndexOf(':').takeIf { it > hostAndPort.lastIndexOf(']') } ?: hostAndPort.length
        val host = hostAndPort.substring(0, portStart)
        val asciiHost = if (host.all { it.code < 0x80 }) host else runCatching { IDN.toASCII(host, IDN.ALLOW_UNASSIGNED) }.getOrDefault(host)
        return s.substring(0, authorityStart) + escape(authority.substring(0, userInfoEnd)) + asciiHost +
            hostAndPort.substring(portStart) + escape(s.substring(authorityEnd))
    }

    /** Prozentkodiert alles außer erlaubten ASCII-Zeichen, gültigen %-Sequenzen und dem ersten „#“. */
    private fun escape(part: String): String {
        val out = StringBuilder(part.length + 16)
        var fragment = false
        var i = 0
        while (i < part.length) {
            val c = part[i]
            val keep = when {
                c == '%' -> i + 2 < part.length && isHex(part[i + 1]) && isHex(part[i + 2])
                c == '#' -> !fragment
                c.code < 0x80 -> c.isLetterOrDigit() || c in "-._~:/?@!$&'()*+,;="
                else -> false
            }
            if (c == '#') fragment = true
            val length = if (Character.isHighSurrogate(c) && i + 1 < part.length) 2 else 1
            if (keep) {
                out.append(c)
            } else {
                for (b in part.substring(i, i + length).toByteArray(Charsets.UTF_8)) {
                    out.append('%').append(HEX[(b.toInt() shr 4) and 0xF]).append(HEX[b.toInt() and 0xF])
                }
            }
            i += length
        }
        return out.toString()
    }

    private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    /** Inhalte aller <meta>-Tags nach property/name/itemprop (klein geschrieben), in Dokumentreihenfolge. */
    private fun metaContents(doc: String): Map<String, List<String>> {
        val result = HashMap<String, MutableList<String>>()
        forEachTag(doc, "meta") { attributes ->
            val content = attributes["content"] ?: return@forEachTag
            for (attribute in KEY_ATTRIBUTES) {
                val key = attributes[attribute]?.trim()?.lowercase() ?: continue
                result.getOrPut(key) { ArrayList() }.add(content)
            }
        }
        return result
    }

    /** Text des ersten <title> vor <body> — ein <title> in einem SVG im Inhalt zählt nicht. */
    private fun titleTag(doc: String): String? {
        val body = indexOfTag(doc, "body", 0)
        val head = if (body >= 0) doc.substring(0, body) else doc
        val start = indexOfTag(head, "title", 0)
        if (start < 0) return null
        val open = tagEnd(head, start + "<title".length)
        if (open < 0) return null
        val close = head.indexOf("</title", open + 1, ignoreCase = true).let { if (it < 0) head.length else it }
        val raw = head.substring(open + 1, minOf(close, open + 1 + MAX_TITLE_SOURCE))
        return clean(raw.replace(TAG, " ")).ifEmpty { null }
    }

    /** Ruft [action] mit den Attributen jedes Start-Tags [name] auf. */
    private inline fun forEachTag(doc: String, name: String, action: (Map<String, String>) -> Unit) {
        var from = 0
        repeat(MAX_TAGS) {
            val start = indexOfTag(doc, name, from)
            if (start < 0) return
            val attributesStart = start + 1 + name.length
            val end = tagEnd(doc, attributesStart)
            if (end < 0) return
            action(attributes(doc.substring(attributesStart, end)))
            from = end + 1
        }
    }

    /** Index von „<name“ als ganzes Tag (also nicht „<metadata“) ab [from], sonst -1. */
    private fun indexOfTag(s: String, name: String, from: Int): Int {
        var i = s.indexOf("<$name", from, ignoreCase = true)
        while (i >= 0 && !isTagAt(s, i, name)) i = s.indexOf("<$name", i + 1, ignoreCase = true)
        return i
    }

    private fun isTagAt(s: String, i: Int, name: String): Boolean {
        if (!s.regionMatches(i + 1, name, 0, name.length, ignoreCase = true)) return false
        val next = s.getOrNull(i + 1 + name.length)
        return next == null || next.isWhitespace() || next == '>' || next == '/'
    }

    /**
     * Index des „>“, das ein Start-Tag schließt; „>“ in Attributwerten mit
     * Anführungszeichen zählt nicht. -1, wenn das Dokument vorher endet.
     */
    private fun tagEnd(s: String, from: Int): Int {
        var quote: Char? = null
        var previous = ' '
        for (i in from until minOf(s.length, from + MAX_TAG_LENGTH)) {
            val c = s[i]
            when {
                quote != null -> if (c == quote) {
                    quote = null
                    previous = c
                }
                c == '>' -> return i
                (c == '"' || c == '\'') && previous == '=' -> quote = c
                !c.isWhitespace() -> previous = c
            }
        }
        // Zu lang oder offenes Anführungszeichen: beim nächsten „>“ schließen.
        return s.indexOf('>', from)
    }

    private fun attributes(raw: String): Map<String, String> {
        val result = HashMap<String, String>()
        for (match in ATTRIBUTE.findAll(raw)) {
            val value = match.groups[2]?.value ?: match.groups[3]?.value ?: match.groups[4]?.value ?: ""
            // Doppelte Attribute: wie im Browser gilt das erste.
            result.getOrPut(match.groupValues[1].lowercase()) { value }
        }
        return result
    }

    /** Ohne Kommentare und Inhalt von <script>/<style> — dort stehen Meta-Tags oft als bloßer Text. */
    private fun withoutScriptsAndComments(html: String): String {
        val out = StringBuilder(html.length)
        var i = 0
        while (i < html.length) {
            val lt = html.indexOf('<', i)
            if (lt < 0) {
                out.append(html, i, html.length)
                break
            }
            out.append(html, i, lt)
            i = when {
                html.startsWith("<!--", lt) -> html.indexOf("-->", lt + 4).let { if (it < 0) html.length else it + 3 }
                isTagAt(html, lt, "script") -> skipElement(html, lt, "script")
                isTagAt(html, lt, "style") -> skipElement(html, lt, "style")
                else -> {
                    out.append('<')
                    lt + 1
                }
            }
        }
        return out.toString()
    }

    /** Position hinter dem schließenden Tag des Elements [name], das bei [start] beginnt. */
    private fun skipElement(html: String, start: Int, name: String): Int {
        val close = html.indexOf("</$name", start + 1 + name.length, ignoreCase = true)
        if (close < 0) return html.length
        val end = html.indexOf('>', close)
        return if (end < 0) html.length else end + 1
    }

    /** Entitäten auflösen, unsichtbare Zeichen entfernen, Leerraum zusammenfassen. */
    private fun clean(raw: String): String =
        decodeEntities(raw).replace(INVISIBLE, "").replace(WHITESPACE, " ").trim()

    internal fun decodeEntities(text: String): String {
        if ('&' !in text) return text
        return ENTITY.replace(text) { match ->
            val (decimal, hex, name) = match.destructured
            when {
                decimal.isNotEmpty() -> fromCodePoint(decimal.toInt())
                hex.isNotEmpty() -> fromCodePoint(hex.toInt(16))
                else -> NAMED_ENTITIES[name] ?: match.value
            }
        }
    }

    private fun fromCodePoint(code: Int): String = when {
        // Wie im Browser: 0x80–0x9F meint Windows-1252 („&#150;“ = „–“).
        code in 0x80..0x9F && WINDOWS_1252 != null -> String(byteArrayOf(code.toByte()), WINDOWS_1252)
        code == 0 || code in 0xD800..0xDFFF || code > 0x10FFFF -> "\uFFFD"
        else -> String(Character.toChars(code))
    }

    private fun charsetNamed(name: String): Charset? {
        val charset = try {
            Charset.forName(name.trim())
        } catch (e: IllegalArgumentException) {
            return null
        }
        return if (charset == Charsets.ISO_8859_1 || charset == Charsets.US_ASCII) WINDOWS_1252 ?: charset else charset
    }

    /** Kürzt auf höchstens [max] Zeichen — möglichst an einer Wortgrenze — mit „…“. */
    private fun String.shorten(max: Int): String {
        if (length <= max) return this
        val space = lastIndexOf(' ', max - 1)
        var cut = if (space >= max / 2) substring(0, space) else substring(0, max - 1)
        if (cut.lastOrNull()?.isHighSurrogate() == true) cut = cut.dropLast(1)
        return cut.trimEnd(' ', ',', ';', ':', '.', '…', '-', '–', '—') + "…"
    }
}


/**
 * Lädt eine Seite und baut daraus eine [LinkPreview] — nur auf dem Gerät des Absenders, ohne Drittdienste. Folgt
 * Weiterleitungen selbst (höchstens fünf, auch zwischen http und https), liest HTML (gzip) nur bis zum Ende von
 * `<head>` und höchstens 1 MB, Bilder bis 3 MB.
 *
 * Kennung: [userAgent] nennt MeshUp zuerst und trägt dazu „WhatsApp/…“ – viele Seiten (YouTube, Reddit, TikTok, Zeit
 * Online …) liefern ihre Vorschau-Tags nur bekannten Vorschau-Abrufern und sonst eine Skript-Seite ohne Titel bzw. 403;
 * Signal macht es ebenso. Sperrt eine Seite trotzdem (401/403/429/503 oder eine Prüfseite), folgt ein zweiter Versuch
 * mit [fallbackUserAgent] (Browser-Kennung, ebenfalls mit MeshUp darin). YouTube-Videos kommen über deren oEmbed
 * ([oEmbedUrl]: Titel, Kanal, Vorschaubild), sonst wie jede Seite.
 *
 * Ins eigene Netz geht es nur, wenn schon der eingegebene Link dorthin zeigt: Eine fremde Seite darf den Abruf weder per
 * Weiterleitung noch über ihr Vorschaubild auf Geräte im WLAN oder auf das Handy selbst lenken ([isLocalTarget]).
 */
class LinkPreviewFetcher(
    private val userAgent: String = USER_AGENT,
    private val fallbackUserAgent: String? = FALLBACK_USER_AGENT,
    /** oEmbed-Abfrage für eine Seite (nur wenige große Dienste, beim Dienst selbst) oder null. */
    private val oEmbedUrl: (pageUrl: String) -> String? = ::youTubeOEmbedUrl,
    /** Zeigt der Rechnername ins eigene Netz oder auf dieses Gerät? */
    private val localTarget: (host: String) -> Boolean = ::isLocalTarget,
) {

    /**
     * Vorschau für [url] oder null, wenn die Seite weder Titel noch Beschreibung
     * hat oder nicht erreichbar ist. Wirft nie — nur ein Abbruch der Coroutine
     * kommt als CancellationException durch. Fehler beim Bild kosten nur das Bild.
     */
    suspend fun fetch(url: String): LinkPreview? = withContext(Dispatchers.IO) {
        try {
            val parsed = withTimeoutOrNull(PAGE_TIMEOUT_MS) { loadParsed(url) } ?: throw IOException("Zeitlimit überschritten")
            val image = parsed.imageUrl?.let { loadImage(it, origin = url) }
            Log.d(TAG, "Vorschau für ${hostOf(url)}: Titel ${yesNo(parsed.title)}, Beschreibung ${yesNo(parsed.description)}, Bild ${image?.let { "${it.size} Bytes" } ?: "nein"}")
            LinkPreview(url, parsed.title, parsed.description, parsed.siteName, image)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Keine Vorschau für ${hostOf(url) ?: url.take(60)}: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    private fun yesNo(text: String?) = if (text != null) "ja" else "nein"

    /** Status einer Antwort, die keine Seite war (für den zweiten Versuch). */
    private class HttpStatusException(val status: Int) : IOException("HTTP $status")

    private class Page(val url: String, val html: String)

    /** Titel, Beschreibung, Bild – über oEmbed, sonst aus dem HTML; bei Sperre ein zweiter Versuch mit [fallbackUserAgent]. */
    private suspend fun loadParsed(url: String): ParsedPage {
        oEmbedUrl(url)?.let { endpoint ->
            try {
                LinkPreviewParser.parseOEmbed(loadText(endpoint, url, userAgent, ACCEPT_JSON, MAX_OEMBED_BYTES).html, url)?.let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "oEmbed für ${hostOf(url)} gescheitert (${e.message ?: e.javaClass.simpleName}) – lade die Seite")
            }
        }
        val first = try {
            parsePage(loadPage(url, userAgent))
        } catch (e: HttpStatusException) {
            if (fallbackUserAgent == null || e.status !in RETRY_STATUS) throw e
            Log.d(TAG, "${hostOf(url)}: HTTP ${e.status} – zweiter Versuch mit Browser-Kennung")
            return usable(parsePage(loadPage(url, fallbackUserAgent)))
        }
        if (isUsable(first) || fallbackUserAgent == null) return usable(first)
        Log.d(TAG, "${hostOf(url)}: ${if (LinkPreviewParser.looksBlocked(first)) "Prüfseite" else "ohne Titel"} – zweiter Versuch mit Browser-Kennung")
        val second = try {
            parsePage(loadPage(url, fallbackUserAgent))
        } catch (e: IOException) {
            null
        }
        return second?.takeIf(::isUsable) ?: usable(first)
    }

    private fun isUsable(page: ParsedPage) = !LinkPreviewParser.looksBlocked(page) && (page.title != null || page.description != null)

    /** [page], wenn sie eine Vorschau hergibt; sonst eine Ausnahme mit dem Grund. */
    private fun usable(page: ParsedPage): ParsedPage {
        if (LinkPreviewParser.looksBlocked(page)) throw IOException("Prüfseite statt Inhalt („${page.title}“)")
        if (page.title == null && page.description == null) throw IOException("weder Titel noch Beschreibung")
        return page
    }

    private fun parsePage(page: Page): ParsedPage = LinkPreviewParser.parse(page.html, page.url)

    private suspend fun loadPage(url: String, agent: String): Page = loadText(url, url, agent, ACCEPT_HTML, MAX_HTML_BYTES, html = true)

    /** Text einer Antwort (gzip entpackt, Zeichensatz aus Header bzw. Seite); [html]: nur HTML, nur bis `</head>`. */
    private suspend fun loadText(url: String, origin: String, agent: String, accept: String, limit: Int, html: Boolean = false): Page {
        val (connection, finalUrl) = open(url, origin, accept, agent)
        try {
            val contentType = connection.contentType.orEmpty()
            val mime = contentType.substringBefore(';').trim().lowercase()
            if (html && mime != "text/html" && mime != "application/xhtml+xml") throw IOException("kein HTML: ${mime.ifEmpty { "ohne Typ" }}")
            val raw = connection.inputStream
            val stream = if (connection.contentEncoding.equals("gzip", ignoreCase = true)) GZIPInputStream(raw) else raw
            val body = stream.use { if (html) it.readHead(limit) else it.readAtMost(limit) }
            return Page(finalUrl, String(body, LinkPreviewParser.charsetOf(contentType, body)))
        } finally {
            connection.disconnect()
        }
    }

    /** Vorschaubild als kleines JPEG; jeder Fehler kostet nur das Bild. */
    private suspend fun loadImage(url: String, origin: String): ByteArray? = try {
        withTimeoutOrNull(IMAGE_TIMEOUT_MS) { LinkPreviewImages.fit(download(url, origin)) } ?: throw IOException("Zeitlimit überschritten")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.d(TAG, "Vorschau ohne Bild (${hostOf(url)}): ${e.message ?: e.javaClass.simpleName}")
        null
    } catch (e: OutOfMemoryError) {
        Log.d(TAG, "Vorschau ohne Bild (${hostOf(url)}): zu wenig Speicher")
        null
    }

    private suspend fun download(url: String, origin: String): ByteArray {
        val (connection, _) = open(url, origin, ACCEPT_IMAGE, userAgent)
        try {
            val type = connection.contentType.orEmpty().lowercase()
            if (type.startsWith("text/") || "svg" in type) throw IOException("kein Rasterbild: $type")
            val length = connection.contentLengthLong
            if (length > MAX_IMAGE_DOWNLOAD) throw IOException("Bild zu groß: $length Bytes")
            val bytes = connection.inputStream.use { it.readAtMost(MAX_IMAGE_DOWNLOAD + 1) }
            if (bytes.size > MAX_IMAGE_DOWNLOAD) throw IOException("Bild größer als $MAX_IMAGE_DOWNLOAD Bytes")
            return bytes
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Öffnet [url] bis zu einer Antwort 2xx und liefert Verbindung und endgültige
     * URL; der Aufrufer schließt die Verbindung. Weiterleitungen folgt es selbst:
     * höchstens fünf, auch zwischen http und https, relative Ziele aufgelöst. [origin]
     * = der eingegebene Link: Nur wenn er selbst lokal ist, darf es ins eigene Netz gehen.
     */
    private suspend fun open(url: String, origin: String, accept: String, agent: String): Pair<HttpURLConnection, String> {
        var target = LinkPreviewParser.httpUrl(url) ?: throw IOException("keine http(s)-URL")
        repeat(MAX_REDIRECTS + 1) {
            currentCoroutineContext().ensureActive()
            target = withoutBlockedCleartext(target)
            if (isLocal(target) && !isLocal(origin)) throw IOException("Ziel im eigenen Netz")
            val connection = NetProxy.open(URI(target).toURL()) as HttpURLConnection
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", agent)
            connection.setRequestProperty("Accept", accept)
            connection.setRequestProperty("Accept-Language", ACCEPT_LANGUAGE)
            // Selbst gesetzt (und selbst entpackt), damit es auf Android und in JVM-Tests gleich läuft.
            if (accept != ACCEPT_IMAGE) connection.setRequestProperty("Accept-Encoding", "gzip")
            val status = try {
                connection.untilCancelled { responseCode }
            } catch (e: Exception) {
                connection.disconnect()
                throw e
            }
            if (status in 200..299) return connection to target
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            if (status !in REDIRECT_STATUS) throw HttpStatusException(status)
            target = location?.let { LinkPreviewParser.httpUrl(it, base = target) } ?: throw IOException("Weiterleitung ohne http(s)-Ziel")
        }
        throw IOException("mehr als $MAX_REDIRECTS Weiterleitungen")
    }

    private fun isLocal(url: String): Boolean = hostOf(url)?.let { localTarget(it.removeSurrounding("[", "]")) } ?: false

    /**
     * Blockierender Aufruf an der Verbindung; läuft das Zeitlimit ab, wird sie geschlossen und er kommt frei – ein Server, der
     * seine Kopfzeilen Byte für Byte schickt, hielte den Thread sonst trotz [READ_TIMEOUT_MS] fest.
     */
    private suspend fun <T> HttpURLConnection.untilCancelled(block: HttpURLConnection.() -> T): T = coroutineScope {
        val done = AtomicBoolean(false)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!done.get()) runCatching { disconnect() }
            }
        }
        try {
            block()
        } finally {
            done.set(true)
            watcher.cancel()
        }
    }

    /** Android sperrt Klartext-HTTP standardmäßig — dann gleich per https anfragen. */
    private fun withoutBlockedCleartext(url: String): String {
        if (!url.startsWith("http://", ignoreCase = true)) return url
        val host = hostOf(url)?.removeSurrounding("[", "]") ?: return url
        // In JVM-Tests liefert die Android-Attrappe null: dann ist Klartext erlaubt.
        val policy: NetworkSecurityPolicy? = NetworkSecurityPolicy.getInstance()
        val permitted = policy?.isCleartextTrafficPermitted(host) ?: true
        return if (permitted) url else "https://" + url.substring("http://".length)
    }

    /** Liest höchstens [limit] Bytes und bricht zwischendurch ab, wenn die Coroutine abgebrochen wurde. */
    private suspend fun InputStream.readAtMost(limit: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(limit, 64 * 1024))
        val buffer = ByteArray(16 * 1024)
        while (out.size() < limit) {
            currentCoroutineContext().ensureActive()
            val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * Wie [readAtMost], hört aber hinter `</head>` auf: Open Graph, Titel und Beschreibung stehen im Kopf; der Rest
     * großer Seiten (YouTube, Reddit: oft mehrere hundert KB Skripte davor) wäre nur Ballast.
     */
    private suspend fun InputStream.readHead(limit: Int): ByteArray {
        var data = ByteArray(minOf(limit, 64 * 1024))
        var size = 0
        while (size < limit) {
            currentCoroutineContext().ensureActive()
            if (size == data.size) data = data.copyOf(minOf(limit, data.size * 2))
            val n = read(data, size, minOf(16 * 1024, data.size - size))
            if (n < 0) break
            val from = maxOf(0, size - HEAD_END.length)
            size += n
            val end = headEnd(data, from, size)
            if (end >= 0) return data.copyOf(end)
        }
        return data.copyOf(size)
    }

    companion object {
        /**
         * So meldet sich die App beim Abruf einer Vorschau: MeshUp zuerst, dazu „WhatsApp/…“ für Seiten, die ihre
         * Vorschau-Tags nur bekannten Vorschau-Abrufern zeigen (siehe Klassenkommentar).
         */
        const val USER_AGENT = "MeshUp-Linkvorschau/0.2 (+https://git.3dns.eu/dom1nic/meshup) WhatsApp/2.24.20.89 A"

        /** Zweiter Versuch, wenn eine Seite die erste Kennung sperrt (idealo u. a.): Browser-Kennung mit MeshUp darin. */
        const val FALLBACK_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; MeshUp-Linkvorschau/0.2) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0 Mobile Safari/537.36"

        private const val TAG = "LinkPreview"

        // Mobil eher großzügig: Verbindungsaufbau im Funkloch dauert.
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 10_000

        // Gesamtgrenzen: Ein Server, der Byte für Byte tröpfelt, hält sonst ewig auf.
        private const val PAGE_TIMEOUT_MS = 20_000L
        private const val IMAGE_TIMEOUT_MS = 12_000L
        private const val MAX_REDIRECTS = 5
        internal const val MAX_HTML_BYTES = 1024 * 1024
        private const val MAX_OEMBED_BYTES = 64 * 1024
        private const val MAX_IMAGE_DOWNLOAD = 3 * 1024 * 1024
        private const val ACCEPT_HTML = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        private const val ACCEPT_JSON = "application/json,*/*;q=0.5"
        private const val ACCEPT_IMAGE = "image/webp,image/jpeg,image/png,image/*;q=0.8"
        private const val ACCEPT_LANGUAGE = "de-DE,de;q=0.9,en;q=0.8"
        private val REDIRECT_STATUS = setOf(301, 302, 303, 307, 308)

        /**
         * Zeigt [host] ins eigene Netz oder auf dieses Gerät? Ohne Proxy zählt, wohin der Name auflöst (den Namen fragt die
         * Verbindung gleich danach ohnehin ab); mit Proxy nur die Adresse selbst – aufgelöst wird dann allein dort.
         */
        internal fun isLocalTarget(host: String): Boolean {
            if (NetProxy.isLocalLiteral(host)) return true
            if (NetProxy.current != null) return false
            val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: return false
            return addresses.any { it.isAnyLocalAddress || it.isMulticastAddress || NetProxy.isLocalLiteral(it.hostAddress.orEmpty().substringBefore('%')) }
        }

        /** Antworten, nach denen sich ein zweiter Versuch mit anderer Kennung lohnt. */
        private val RETRY_STATUS = setOf(401, 403, 405, 406, 429, 503)
        private const val HEAD_END = "</head"

        /** Index hinter `</head` in den ersten [size] Bytes von [bytes] ab [from] (Groß- und Kleinschreibung egal), sonst -1. */
        internal fun headEnd(bytes: ByteArray, from: Int, size: Int = bytes.size): Int {
            val n = HEAD_END.length
            var i = from
            while (i + n <= size) {
                var k = 0
                while (k < n && (bytes[i + k].toInt() and 0xFF).toChar().lowercaseChar() == HEAD_END[k]) k++
                if (k == n) return i + n
                i++
            }
            return -1
        }
    }
}

/** YouTube-Hosts, deren Videos über oEmbed kommen. */
private val YOUTUBE_HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be", "www.youtu.be")

/**
 * oEmbed-Abfrage bei YouTube selbst für ein Video (watch, youtu.be, shorts, live), sonst null. Liefert Titel, Kanal und
 * Vorschaubild zuverlässig – auch wenn die Seite selbst eine Zustimmungs- oder Skript-Seite zeigt.
 */
internal fun youTubeOEmbedUrl(pageUrl: String): String? {
    val url = LinkPreviewParser.httpUrl(pageUrl) ?: return null
    val host = hostOf(url) ?: return null
    if (host !in YOUTUBE_HOSTS) return null
    val uri = try {
        URI(url)
    } catch (e: URISyntaxException) {
        return null
    }
    val path = uri.rawPath.orEmpty()
    val video = when {
        host.endsWith("youtu.be") -> path.trim('/').isNotEmpty()
        path == "/watch" -> uri.rawQuery.orEmpty().split('&').any { it.startsWith("v=") && it.length > 2 }
        else -> path.startsWith("/shorts/") || path.startsWith("/live/") || path.startsWith("/embed/")
    }
    if (!video) return null
    return "https://www.youtube.com/oembed?format=json&url=" + URLEncoder.encode(url, "UTF-8")
}

/** Vorschaubilder auf das Format der Vorschau bringen (Android). */
object LinkPreviewImages {
    /**
     * Längste Seite höchstens 400 px, JPEG ab Qualität 80 abwärts (bis 40), bis es in 48 KB passt. Richtig gedreht
     * (EXIF-Orientierung wie im Browser), schon beim Dekodieren verkleinert – ein 8000-px-Bild sprengt sonst den Speicher.
     */
    fun fit(bytes: ByteArray): ByteArray {
        val decoded = OrientedImages.decode(bytes, LinkPreview.MAX_IMAGE_SIDE) ?: throw IOException("Bild nicht lesbar")
        val bitmap = decoded.onWhite()
        var quality = 80
        var jpeg = bitmap.toJpeg(quality)
        while (jpeg.size > LinkPreview.MAX_IMAGE_BYTES && quality > 40) {
            quality -= 10
            jpeg = bitmap.toJpeg(quality)
        }
        if (jpeg.size > LinkPreview.MAX_IMAGE_BYTES) throw IOException("Bild auch bei Qualität 40 zu groß")
        return jpeg
    }

    /** Wie [fit], aber null statt eines Fehlers (empfangene Vorschaubilder aus einem Netz). */
    fun fitOrNull(bytes: ByteArray): ByteArray? = try {
        fit(bytes)
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    /** JPEG kennt keine Transparenz — durchsichtige Flächen würden sonst schwarz. */
    private fun Bitmap.onWhite(): Bitmap {
        if (!hasAlpha()) return this
        val opaque = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(opaque).apply {
            drawColor(Color.WHITE)
            drawBitmap(this@onWhite, 0f, 0f, null)
        }
        return opaque
    }

    private fun Bitmap.toJpeg(quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        if (!compress(Bitmap.CompressFormat.JPEG, quality, out)) throw IOException("JPEG-Kodierung fehlgeschlagen")
        return out.toByteArray()
    }
}
