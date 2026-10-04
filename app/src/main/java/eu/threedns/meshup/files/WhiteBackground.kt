package eu.threedns.meshup.files

import android.graphics.Bitmap

/**
 * JPEG kennt keine Transparenz: Durchsichtige Flächen einer PNG, WebP oder GIF (Logo, Bildschirmfoto mit Schatten,
 * Grafik mit dunkler Schrift) würden beim Umrechnen schwarz – die Schrift darauf unlesbar. Deshalb vor dem Kodieren
 * auf Weiß legen, wie bei Linkvorschauen: Chat-Fotos, Vorschaubilder und Foto-Status (Editor und Senden). Bilder ohne
 * Alphakanal kommen als dasselbe Objekt zurück.
 *
 * Gerechnet wird zeilenweise mit [WhiteBackground.blendRow] (rein, damit prüfbar) – so braucht es neben dem Ergebnis nur
 * eine Zeile Puffer. Das Ergebnis ist als deckend markiert: ein zweiter Aufruf (Editor, dann Senden) kostet nichts.
 */
fun Bitmap.withWhiteBackground(): Bitmap {
    if (!hasAlpha()) return this
    val opaque = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val row = IntArray(width)
    for (y in 0 until height) {
        // Farben kommen nicht vormultipliziert und in sRGB (auch bei F16-Bitmaps), siehe Bitmap.getPixels.
        getPixels(row, 0, width, 0, y, width, 1)
        WhiteBackground.blendRow(row)
        opaque.setPixels(row, 0, width, 0, y, width, 1)
    }
    opaque.setHasAlpha(false)
    return opaque
}

/** Pixel auf Weiß legen – ohne Android. */
object WhiteBackground {
    const val WHITE: Int = -1 // 0xFFFFFFFF

    /** Ein Pixel (ARGB, nicht vormultipliziert) deckend auf Weiß: jede Farbe nach ihrer Deckkraft mit Weiß gemischt. */
    fun blend(argb: Int): Int {
        val a = argb ushr 24
        if (a == 0xFF) return argb
        if (a == 0) return WHITE
        val rest = 0xFF * (0xFF - a)
        val r = ((argb shr 16 and 0xFF) * a + rest + 127) / 0xFF
        val g = ((argb shr 8 and 0xFF) * a + rest + 127) / 0xFF
        val b = ((argb and 0xFF) * a + rest + 127) / 0xFF
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** [blend] für eine ganze Zeile, an Ort und Stelle. */
    fun blendRow(row: IntArray) {
        for (i in row.indices) row[i] = blend(row[i])
    }
}
