package eu.threedns.meshup.data

import eu.threedns.meshup.R
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * [TextSource] aus den echten Ressourcendateien ([FILES]) – für Unit-Tests ohne Context.
 * Formatiert wie Android (String.format mit der Sprache) und wählt Pluralformen nach den Regeln für
 * Deutsch und Englisch: „one“ nur bei genau 1.
 */
class ResourceTexts private constructor(private val locale: Locale, folder: String, files: List<String> = FILES) : TextSource {
    val strings: Map<String, String>
    val plurals: Map<String, Map<String, String>>

    init {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val roots = files.map { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/$it")).documentElement }
        strings = roots.flatMap { root -> root.elements("string").map { it.getAttribute("name") to unescape(it.textContent) } }.toMap()
        plurals = roots.flatMap { root ->
            root.elements("plurals").map { p ->
                p.getAttribute("name") to p.elements("item").associate { it.getAttribute("quantity") to unescape(it.textContent) }
            }
        }.toMap()
    }

    override fun get(id: Int, vararg args: Any): String =
        String.format(locale, strings.getValue(nameOf(R.string::class.java, id)), *args)

    override fun plural(id: Int, count: Int, vararg args: Any): String {
        val forms = plurals.getValue(nameOf(R.plurals::class.java, id))
        return String.format(locale, forms[if (count == 1) "one" else "other"] ?: forms.getValue("other"), *args)
    }

    companion object {
        /**
         * Texte der Datenschicht, der Chat-Extras (Anpinnen, Einmal ansehen, geplante Nachrichten), der Broadcast-Listen, der
         * Geräte, der Bitte um den Live-Standort, der Karten, des Vorbereitens von Medien, von „Im Hintergrund wach“ und des
         * Verzeichnisses (Hinweis zu einer Kontaktanfrage, data.ContactRequests).
         */
        val FILES = listOf(
            "strings_data.xml", "strings_chatextras.xml", "strings_broadcast.xml", "strings_devices.xml", "strings_locreq.xml", "strings_cards.xml",
            "strings_mediaprep.xml", "strings_awake.xml", "strings_discovery.xml",
        )
        val ENGLISH by lazy { ResourceTexts(Locale.ENGLISH, "values") }
        val GERMAN by lazy { ResourceTexts(Locale.GERMAN, "values-de") }

        private fun Element.elements(tag: String): List<Element> {
            val nodes = getElementsByTagName(tag)
            return (0 until nodes.length).map { nodes.item(it) as Element }
        }

        /** Ressourcen-ID → Name über die R-Klasse. */
        private fun nameOf(type: Class<*>, id: Int): String =
            type.fields.firstOrNull { it.type == Int::class.javaPrimitiveType && it.getInt(null) == id }?.name
                ?: error("Keine Ressource mit ID $id in ${type.simpleName}")

        /** Wie aapt2: Leerraum zusammenfassen, dann \n, \t, \', \", \\ und \uXXXX auflösen. */
        private fun unescape(raw: String): String {
            val text = raw.trim().replace(Regex("\\s+"), " ")
            val out = StringBuilder()
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c != '\\' || i + 1 == text.length) {
                    out.append(c)
                    i++
                    continue
                }
                when (val next = text[i + 1]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'u' -> {
                        out.append(text.substring(i + 2, i + 6).toInt(16).toChar())
                        i += 4
                    }
                    else -> out.append(next)
                }
                i += 2
            }
            return out.toString()
        }

        /** Wie [ENGLISH] bzw. [GERMAN], aber aus anderen Dateien (z. B. strings_delivery.xml). */
        fun english(vararg files: String): ResourceTexts = ResourceTexts(Locale.ENGLISH, "values", files.toList())

        fun german(vararg files: String): ResourceTexts = ResourceTexts(Locale.GERMAN, "values-de", files.toList())
    }
}
