package eu.threedns.meshup.call

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Ein Objektiv einer Seite (vorn bzw. hinten), wie Android es als eigene Kamera anbietet. [base] = sein Bildausschnitt
 * gegenüber der Hauptkamera dieser Seite (0,6 = Weitwinkel, 1 = Hauptkamera, 3 = Tele), [min]..[max] = sein eigener
 * Zoombereich. Manche Handys (Pixel) haben je Seite nur eine solche Kamera, die Weitwinkel und Tele über ihren Zoombereich
 * selbst umschaltet (dann [min] unter 1); andere (A063) bieten das Weitwinkel als zweite Kamera an.
 */
data class Lens(val id: Int, val base: Float, val min: Float, val max: Float) {
    /** Kleinster bzw. größter Zoom gegenüber der Hauptkamera. */
    val widest: Float get() = base * min
    val longest: Float get() = base * max
}

/**
 * Zoom der eigenen Kamera im Videoanruf, immer gegenüber der Hauptkamera der Seite: 1 = Hauptkamera, darunter Weitwinkel,
 * darüber Tele bzw. Ausschnitt. Welches Objektiv dafür läuft und mit welchem eigenen Zoom, sagt [pick]; die Stufen zum
 * Antippen [steps].
 */
object CameraZoom {
    /** Weiter hinein lohnt im Anruf nicht: Das Bild wird ohnehin nur mit bis zu 1280 Punkten Breite gesendet. */
    const val MAX = 10f

    /** Objektive, deren Ausschnitt sich um weniger unterscheidet, gelten als dasselbe (Zweitkamera für Tiefe, Makro …). */
    private const val SAME_LENS = 0.08f

    /** Stufen, die näher beieinander liegen, wären doppelt. */
    private const val SAME_STEP = 0.15f

    /**
     * Brauchbare Objektive aus dem, was Android meldet: je Ausschnitt eines – bei gleichen das mit dem größeren
     * Zoombereich, sonst das zuerst genannte (die Standardkamera). Aufsteigend vom Weitwinkel zum Tele.
     */
    fun lenses(raw: List<Lens>): List<Lens> {
        val kept = mutableListOf<Lens>()
        raw.filter { it.base > 0f && it.base.isFinite() && it.min > 0f && it.max >= it.min }.forEach { lens ->
            val i = kept.indexOfFirst { abs(it.base - lens.base) <= SAME_LENS * max(it.base, lens.base) }
            when {
                i < 0 -> kept += lens
                lens.max / lens.min > kept[i].max / kept[i].min * 1.01f -> kept[i] = lens
            }
        }
        return kept.sortedBy { it.base }
    }

    /**
     * Stufen zum Antippen: jedes Objektiv ([optical]: auch die, zwischen denen eine Kamera selbst umschaltet), die
     * Hauptkamera und 2× als Ausschnitt. Leer, wenn es nichts zu wählen gibt.
     */
    fun steps(lenses: List<Lens>, optical: List<Float> = emptyList()): List<Float> {
        if (lenses.isEmpty()) return emptyList()
        val lo = lenses.minOf { it.widest }
        val hi = min(lenses.maxOf { it.longest }, MAX)
        val wanted = buildList {
            lenses.forEach {
                if (it.min < 1f) add(it.widest)
                add(it.base * 1f.coerceIn(it.min, it.max))
            }
            addAll(optical)
            add(1f)
            add(2f)
        }
        val steps = mutableListOf<Float>()
        wanted.filter { it.isFinite() && it >= lo * 0.99f && it <= hi * 1.01f }
            .map { if (abs(it - 1f) <= 0.05f) 1f else it }
            // Die Hauptkamera zuerst: Liegt eine Stufe dicht daneben, bleibt „1×“.
            .sortedBy { abs(it - 1f) }
            .forEach { step -> if (steps.none { abs(it - step) <= SAME_STEP * max(it, step) }) steps += step }
        return if (steps.size < 2) emptyList() else steps.sorted()
    }

    /**
     * Objektiv und dessen eigener Zoom für [zoom]: das längste Objektiv, das den Ausschnitt noch ganz zeigt (so viel Optik
     * wie möglich, so wenig Ausschnitt wie nötig).
     */
    fun pick(lenses: List<Lens>, zoom: Float): Pair<Lens, Float>? {
        val lens = lenses.filter { it.widest <= zoom * 1.01f }.maxByOrNull { it.base } ?: lenses.minByOrNull { it.widest } ?: return null
        return lens to (zoom / lens.base).coerceIn(lens.min, lens.max)
    }

    /** Die Stufe, die [zoom] am nächsten liegt (im Verhältnis, nicht im Abstand). */
    fun nearest(steps: List<Float>, zoom: Float): Float? =
        steps.minByOrNull { if (it > zoom) it / zoom else zoom / it }

    /** „0,6×“, „1×“, „5×“ – unter 1 und zwischen ganzen Stufen mit einer Nachkommastelle. */
    fun label(step: Float, locale: Locale = Locale.getDefault()): String {
        val whole = step.roundToInt()
        val value = if (step >= 0.95f && abs(step - whole) <= 0.12f) whole.toFloat() else (step * 10).roundToInt() / 10f
        return DecimalFormat("0.#", DecimalFormatSymbols.getInstance(locale)).format(value.toDouble()) + "×"
    }
}
