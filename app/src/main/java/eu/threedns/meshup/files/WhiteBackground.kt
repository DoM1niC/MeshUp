package eu.threedns.meshup.files

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color

/**
 * JPEG kennt keine Transparenz: Durchsichtige Flächen einer PNG, WebP oder GIF (Logo, Bildschirmfoto mit Schatten,
 * Grafik mit dunkler Schrift) würden beim Umrechnen schwarz – die Schrift darauf unlesbar. Deshalb vor dem Kodieren
 * auf Weiß legen, wie bei Linkvorschauen. Bilder ohne Alphakanal kommen als dasselbe Objekt zurück.
 */
fun Bitmap.withWhiteBackground(): Bitmap {
    if (!hasAlpha()) return this
    val opaque = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    Canvas(opaque).apply {
        drawColor(Color.WHITE)
        drawBitmap(this@withWhiteBackground, 0f, 0f, null)
    }
    return opaque
}
