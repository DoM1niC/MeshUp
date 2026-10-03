package eu.threedns.meshup.cards

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/** Kontaktfotos und Zeitzonen auf Android – was der reine Kern ([Cards], [ICal]) nicht selbst kann. */
object CardPhotos {
    /**
     * Foto fürs Teilen: mittig quadratisch zugeschnitten, [Cards.PHOTO_PX] Pixel, JPEG – meist 3–8 KB. null = nicht
     * lesbar (dann ohne Foto).
     */
    fun shrink(bytes: ByteArray): ByteArray? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= Cards.PHOTO_PX) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val side = minOf(bitmap.width, bitmap.height)
        val square = Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
        val scaled = if (side > Cards.PHOTO_PX) Bitmap.createScaledBitmap(square, Cards.PHOTO_PX, Cards.PHOTO_PX, true) else square
        ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }.getOrNull()

    /** Windows-Zonenname (Outlook) → IANA: erst die eigene Tabelle, dann ICU des Systems. */
    fun windowsZone(id: String): String? = WindowsZones.iana(id)
        ?: runCatching { android.icu.util.TimeZone.getIDForWindowsID(id, "001") }.getOrNull()?.takeIf { it.isNotEmpty() }
}
