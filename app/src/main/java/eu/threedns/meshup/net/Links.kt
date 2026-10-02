package eu.threedns.meshup.net

import java.util.Locale

/** Ein Link im Text: Zeichenbereich [start, end) und das Ziel mit Schema. */
data class TextLink(val start: Int, val end: Int, val url: String)

/**
 * Findet Links in Chat-Texten wie WhatsApp: mit Schema („https://…“, „meshup://…“), mit
 * „www.“ oder als nackte Domain mit bekannter Endung („3dns.eu“, „example.com/pfad“).
 * Satz- und Anführungszeichen am Ende gehören nicht dazu, eine „)“ nur, wenn sie eine
 * „(“ im Link schließt. Ohne Schema wird „https://“ ergänzt.
 */
object LinkFinder {
    /**
     * Mit Schema. Fremde Schemata (ftp://, xhttps://) werden mitgefunden, damit nichts aus
     * ihrem Inneren — etwa eine Domain im Namen eines meshup://-Links — als eigener Link gilt.
     */
    private val SCHEME = Regex(
        """(?<![\p{L}\p{N}+.-])([a-z][a-z0-9+.-]*)://[^\s\p{Z}\p{Cc}\p{Cf}\p{So}<>"]+""",
        RegexOption.IGNORE_CASE,
    )

    /** Domain ohne Schema: Labels mit Punkt, dann die Endung; danach optional Port und Pfad. */
    private val BARE = Regex(
        """(?<![\p{L}\p{N}@._/-])((?:[\p{L}\p{N}](?:[\p{L}\p{N}-]{0,61}[\p{L}\p{N}])?\.)+(\p{L}{2,24}))(?![\p{L}\p{N}@-])""" +
            """(?::\d{1,5})?(?:[/?#][^\s\p{Z}\p{Cc}\p{Cf}\p{So}<>"]*)?""",
    )

    /** Schemata, die anklickbar werden; andere werden nur übersprungen. */
    private val CLICKABLE = setOf("http", "https", "meshup")

    /** Zeichen am Ende, die fast nie zum Link gehören. */
    private const val TRAILING_PUNCTUATION = ".,!?:;'\"»«“”„‘’‚‹›…"

    /**
     * Bekannte Endungen: alle Länderkürzel (ISO 3166) plus gängige allgemeine Endungen.
     * So bleiben „z.B.“, „bild.jpg“ oder „v1.2“ normaler Text.
     */
    val TLDS: Set<String> = Locale.getISOCountries().map { it.lowercase(Locale.ROOT) }.toSet() + setOf(
        "uk", "eu", "su",
        "com", "net", "org", "info", "biz", "edu", "gov", "int", "mil", "name", "pro", "mobi", "aero", "asia", "cat",
        "coop", "jobs", "museum", "travel", "app", "dev", "page", "xyz", "online", "site", "website", "web", "shop",
        "store", "tech", "cloud", "blog", "news", "wiki", "live", "digital", "email", "media", "social", "games",
        "design", "agency", "studio", "services", "solutions", "network", "systems", "software", "support", "center",
        "company", "group", "club", "today", "world", "life", "family", "art", "photo", "photography", "music",
        "video", "events", "academy", "school", "berlin", "hamburg", "koeln", "cologne", "bayern", "nrw", "ruhr",
        "saarland", "wien", "tirol", "swiss", "gmbh", "top", "vip", "one", "ltd", "inc", "llc", "eco", "bio",
        "green", "space", "zone", "link", "click", "chat", "love", "fun", "team", "work", "works", "run", "host",
        "hosting", "server", "domains", "systems", "codes", "computer", "technology", "consulting", "energy",
        "health", "care", "law", "legal", "bank", "finance", "money", "insurance", "immo", "haus", "auto", "car",
        "bike", "taxi", "hotel", "restaurant", "bar", "pizza", "cafe", "beer", "wine", "kitchen", "garden", "tours",
        "camp", "land", "city", "town", "earth", "global", "international", "foundation", "charity", "ngo", "church",
        "porn", "sex", "xxx", "onion",
    )

    fun findAll(text: String): List<TextLink> {
        val links = ArrayList<TextLink>()
        val schemeRanges = ArrayList<IntRange>()
        for (match in SCHEME.findAll(text)) {
            schemeRanges += match.range
            val scheme = match.groupValues[1].lowercase(Locale.ROOT)
            if (scheme !in CLICKABLE) continue
            val raw = trimTrailing(match.value)
            val url = scheme + raw.substring(scheme.length)
            // „https://...“ oder „https://“ allein sind keine Links.
            if (scheme != "meshup" && hostOf(url)?.any { it.isLetterOrDigit() } != true) continue
            links += TextLink(match.range.first, match.range.first + raw.length, url)
        }
        for (match in BARE.findAll(text)) {
            if (schemeRanges.any { match.range.first in it }) continue
            val tld = match.groupValues[2].lowercase(Locale.ROOT)
            if (tld !in TLDS) continue
            val raw = trimTrailing(match.value)
            links += TextLink(match.range.first, match.range.first + raw.length, "https://$raw")
        }
        return links.sortedBy { it.start }
    }

    /** Entfernt Satzzeichen am Ende; „)“ und „]“ nur, wenn sie im Link nichts schließen. */
    internal fun trimTrailing(candidate: String): String {
        var extraParens = candidate.count { it == ')' } - candidate.count { it == '(' }
        var extraBrackets = candidate.count { it == ']' } - candidate.count { it == '[' }
        var end = candidate.length
        while (end > 0) {
            when (candidate[end - 1]) {
                in TRAILING_PUNCTUATION -> Unit
                ')' -> if (extraParens > 0) extraParens-- else break
                ']' -> if (extraBrackets > 0) extraBrackets-- else break
                else -> break
            }
            end--
        }
        return candidate.substring(0, end)
    }
}

/**
 * Erste Web-Adresse in einem Chattext — für die Linkvorschau. „www.example.com“ und
 * „3dns.eu“ werden zu „https://…“; meshup://-Links und andere Schemata zählen nicht.
 */
fun firstUrl(text: String): String? =
    LinkFinder.findAll(text).firstOrNull { it.url.startsWith("http://", ignoreCase = true) || it.url.startsWith("https://", ignoreCase = true) }?.url
