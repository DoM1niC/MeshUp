package eu.threedns.meshup.data

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Höchstens [max] Bytes aus dem Strom lesen (weniger, wenn er vorher endet) – von Hand statt InputStream.readNBytes(int): Das
 * gibt es erst ab Android 13 (API 33), ohne Desugaring scheiterte es auf Android 10–12 mit NoSuchMethodError. Schließt den Strom
 * nicht.
 */
internal fun InputStream.readAtMost(max: Int): ByteArray {
    if (max <= 0) return ByteArray(0)
    val out = ByteArrayOutputStream(minOf(max, 16 * 1024))
    val buffer = ByteArray(minOf(max, 16 * 1024))
    var left = max
    while (left > 0) {
        val n = read(buffer, 0, minOf(buffer.size, left))
        if (n < 0) break
        out.write(buffer, 0, n)
        left -= n
    }
    return out.toByteArray()
}
