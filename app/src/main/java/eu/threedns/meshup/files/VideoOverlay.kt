package eu.threedns.meshup.files

import android.graphics.Bitmap

/**
 * Ebenenbild für ein Video in der Größe [targetWidth]×[targetHeight], mit Farben ohne eingerechnete Deckkraft.
 *
 * Android speichert Bitmaps mit der Deckkraft schon in den Farben, der Shader von Media3 1.11 (OverlayEffect) rechnet sie beim
 * Mischen aber selbst ein: `rgb · a + video · (1 − a)`. Unverändert übergeben zählte sie doppelt – Deckendes stimmt dann, alles
 * Durchscheinende (Marker, Neonschein, Schatten, Karten, weiche Kanten) würde im fertigen Video zu dunkel.
 *
 * Erst skalieren, dann umrechnen: Mit einem solchen Bitmap kann ein Canvas nichts mehr anfangen.
 */
fun Bitmap.asVideoOverlay(targetWidth: Int, targetHeight: Int): Bitmap {
    val scaled = Bitmap.createScaledBitmap(this, targetWidth, targetHeight, true)
    val straight = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
    straight.isPremultiplied = false
    val row = IntArray(targetWidth)
    for (y in 0 until targetHeight) {
        // getPixels liefert die Farben schon ohne Deckkraft, setPixels legt sie hier unverändert ab.
        scaled.getPixels(row, 0, targetWidth, 0, y, targetWidth, 1)
        straight.setPixels(row, 0, targetWidth, 0, y, targetWidth, 1)
    }
    return straight
}
