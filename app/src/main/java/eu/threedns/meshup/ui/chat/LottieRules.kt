package eu.threedns.meshup.ui.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Lottie-Sticker kommen von anderen, und wenige Zeichen genügen, damit jedes Bild den Hauptthread für Minuten beschäftigt oder
 * den Speicher füllt: „Repeater“ mit einer Milliarde Kopien, Vorkompositionen, die sich gegenseitig vervielfachen, Ebenen, die im
 * Kreis aneinander hängen. Darum vorher den Aufwand eines Bilds schätzen. Reine Logik, ohne Android – prüfbar.
 */
internal object LottieRules {
    /** Höchster Aufwand je Bild (etwa: gezeichnete Formen); übliche Animationen liegen unter 10 000. */
    const val MAX_WEIGHT = 30_000L

    /** Mehr ist „zu viel“ – so läuft beim Rechnen nichts über. */
    private const val TOO_MUCH = MAX_WEIGHT + 1

    /** So tief dürfen Gruppen und Vorkompositionen ineinander stecken, so lang Ebenen aneinander hängen. */
    private const val MAX_DEPTH = 64
    private const val MAX_PARENTS = 500

    /** Eine animierte Kopienzahl darf über ihre Werte hinausschießen – Lottie begrenzt die Kurve erst beim 75fachen. */
    private const val OVERSHOOT = 75

    /**
     * [json] zum Abspielen; null = kein JSON-Objekt (Lottie entpackte sonst auch gzip und zip ohne Grenze) oder zu aufwendig.
     * Neu geschrieben, damit Lottie genau das liest, was hier geprüft ist (etwa bei doppelten Schlüsseln).
     */
    fun playable(json: ByteArray): ByteArray? {
        val root = runCatching { Json.parseToJsonElement(json.decodeToString()) }.getOrNull() as? JsonObject ?: return null
        return if (Weigher(root).total() > MAX_WEIGHT) null else root.toString().toByteArray()
    }

    /** Geschätzter Aufwand für ein Bild, höchstens [TOO_MUCH]. */
    fun weight(json: String): Long = Weigher(Json.parseToJsonElement(json) as JsonObject).total()

    private fun plus(a: Long, b: Long) = minOf(a + b, TOO_MUCH)

    private fun times(a: Long, b: Long) = minOf(a * b, TOO_MUCH)

    private class Weigher(private val root: JsonObject) {
        private val assets = root.list("assets").filterIsInstance<JsonObject>().filter { it["layers"] is JsonArray }.groupBy { it.text("id") }
        private val known = HashMap<String?, Long>()

        /** Buchstaben als Formen: Text zeichnet je Zeichen eine davon. */
        private val glyph = root.list("chars").maxOfOrNull { c ->
            shapes(((c as? JsonObject)?.get("data") as? JsonObject)?.list("shapes").orEmpty(), 0).drawn
        } ?: 0L

        fun total(): Long = layers(root.list("layers"), 0)

        private fun layers(list: List<JsonElement>, depth: Int): Long {
            if (depth > MAX_DEPTH) return TOO_MUCH
            val layers = list.filterIsInstance<JsonObject>()
            // Wie Lottie: ohne Nummer 0, ohne Verweis keine übergeordnete Ebene.
            val parents = layers.associate { (it.number("ind") ?: 0L) to it.number("parent") }
            var sum = 0L
            for (layer in layers) {
                var chain = 0
                var parent = layer.number("parent")
                while (parent != null && parent in parents) {
                    // Ein Kreis endet nie.
                    if (++chain > MAX_PARENTS) return TOO_MUCH
                    parent = parents[parent]
                }
                val content = when (layer.number("ty")) {
                    0L -> precomp(layer.text("refId"), depth)
                    4L -> shapes(layer.list("shapes"), 0).drawn
                    5L -> plus(size(layer["t"]), times(minOf(letters(layer["t"]), TOO_MUCH), glyph))
                    else -> 0L
                }
                sum = plus(plus(sum, content), 5L + chain / 20 + size(layer["masksProperties"]) + size(layer["ef"]))
                if (sum > MAX_WEIGHT) break
            }
            return sum
        }

        private fun precomp(id: String?, depth: Int): Long {
            known[id]?.let { return it }
            // Solange offen, gilt sie als zu viel: So fällt ein Kreis auf.
            known[id] = TOO_MUCH
            val weight = assets[id].orEmpty().fold(0L) { sum, asset -> plus(sum, layers(asset.list("layers"), depth + 1)) }
            known[id] = weight
            return weight
        }

        /** [drawn] = Aufwand der Gruppe, [paths] = davon Umrisse – jede Füllung bzw. Linie dahinter zeichnet sie alle. */
        private class Shapes(val drawn: Long, val paths: Long)

        private fun shapes(list: List<JsonElement>, depth: Int): Shapes {
            if (depth > MAX_DEPTH) return Shapes(TOO_MUCH, TOO_MUCH)
            var drawn = 0L
            var paths = 0L
            for (e in list) {
                val o = e as? JsonObject ?: continue
                when (o.text("ty")) {
                    "gr" -> shapes(o.list("it"), depth + 1).let {
                        drawn = plus(drawn, it.drawn + 1)
                        paths = plus(paths, it.paths)
                    }
                    // Vervielfacht alles, was in der Gruppe vor ihm steht.
                    "rp" -> minOf(copies(o["c"]), TOO_MUCH).let {
                        drawn = plus(times(drawn, it), 1)
                        paths = times(paths, it)
                    }
                    "fl", "st" -> drawn = plus(drawn, paths + 1)
                    // Ein Verlauf legt Felder für die angegebene Zahl von Farben an.
                    "gf", "gs" -> drawn = plus(drawn, paths + 1 + highest((o["g"] as? JsonObject)?.get("p")) / 10)
                    // Vieleck bzw. Stern: Lottie rechnet jede Ecke einzeln.
                    "sr" -> (1 + size(o) + copies(o["pt"]) / 20).let {
                        drawn = plus(drawn, it)
                        paths = plus(paths, it)
                    }
                    else -> (1 + size(o)).let {
                        drawn = plus(drawn, it)
                        paths = plus(paths, it)
                    }
                }
            }
            return Shapes(drawn, paths)
        }

        /** Größter Wert einer (auch animierten) Zahl, mindestens 1. */
        private fun copies(value: JsonElement?): Long {
            val k = (value as? JsonObject)?.get("k") ?: value
            val animated = (k as? JsonArray)?.any { it is JsonObject } == true
            return if (animated) highest(k) * OVERSHOOT else highest(k)
        }

        private fun highest(value: JsonElement?): Long = when (value) {
            is JsonPrimitive -> value.content.toDoubleOrNull()?.toLong()?.coerceIn(1, Int.MAX_VALUE.toLong()) ?: 1
            is JsonArray -> value.maxOfOrNull { highest(it) } ?: 1
            // Schlüsselbild: Anfangs- und Endwert.
            is JsonObject -> maxOf(highest(value["s"]), highest(value["e"]))
            null -> 1
        }

        /** Aufwand für lange Umrisse und Texte. */
        private fun size(value: JsonElement?): Long = letters(value) / 200

        private fun letters(value: JsonElement?): Long = when (value) {
            is JsonPrimitive -> value.content.length + 1L
            is JsonArray -> value.sumOf { letters(it) }
            is JsonObject -> value.values.sumOf { letters(it) }
            null -> 0
        }
    }

    private fun JsonObject.list(name: String): List<JsonElement> = this[name] as? JsonArray ?: emptyList()

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.content

    private fun JsonObject.number(name: String): Long? = text(name)?.toDoubleOrNull()?.toLong()
}
