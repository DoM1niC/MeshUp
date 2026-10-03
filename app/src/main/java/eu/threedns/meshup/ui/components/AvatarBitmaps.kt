package eu.threedns.meshup.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.theme.InitialsLight

/**
 * Profilbilder als Bitmap – für Benachrichtigungen, App-Shortcuts und Widgets, wo kein Compose
 * zeichnet. Wie [Avatar]: Foto rund ausgeschnitten, sonst Initialen auf der festen Farbe des
 * Kontakts (helle Palette), Gruppen ohne Bild mit Gruppensymbol.
 */
object AvatarBitmaps {
    /** Grauer Platzhalter für Gruppen ohne Bild (wie avatarPlaceholder im hellen Design). */
    private const val PLACEHOLDER = 0xFFDFE5E7.toInt()

    /** Foto aus [path], so verkleinert, dass die kürzere Seite noch mindestens [minSide] Pixel hat. */
    fun decode(path: String, minSide: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= minSide) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    /** Foto rund ausgeschnitten (außen durchsichtig), [size] Pixel; null ohne lesbares Bild. */
    fun circle(path: String, size: Int = 192): Bitmap? {
        val src = decode(path, size) ?: return null
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(src, centerSquare(src), Rect(0, 0, size, size), paint)
        return out
    }

    /** Initialen auf der Kontaktfarbe, rund; null ohne brauchbare Initialen (z. B. „~1a2b…“). */
    fun initials(name: String?, colorKey: String, size: Int = 128): Bitmap? {
        val initials = initialsOf(name) ?: return null
        val (bg, fg) = palette(colorKey)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        drawInitials(canvas, initials, fg, size / 2f, size / 2f, size.toFloat())
        return out
    }

    /** Für Personen in Benachrichtigungen: Foto oder Initialen. */
    fun person(name: String?, colorKey: String, path: String?): Bitmap? =
        path?.let { circle(it, 128) } ?: initials(name, colorKey, 128)

    /**
     * Adaptives Symbol für App-Shortcuts: [size] Pixel für 108 dp. Der Launcher schneidet es in seine
     * Form (meist einen Kreis von 72 dp) – Foto bzw. Initialen liegen deshalb im sicheren Bereich,
     * damit das ganze Gesicht zu sehen ist.
     */
    fun adaptive(context: Context, name: String?, colorKey: String, path: String?, group: Boolean, size: Int): Bitmap {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val photo = path?.let { decode(it, size) }
        when {
            photo != null -> {
                // Außerhalb des sichtbaren Bereichs (nur bei Animationen zu sehen): die mittlere Farbe des Fotos.
                canvas.drawColor(Bitmap.createScaledBitmap(photo, 1, 1, true).getPixel(0, 0) or 0xFF000000.toInt())
                val inner = size * SAFE_PHOTO / 108f
                val offset = (size - inner) / 2f
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(photo, centerSquare(photo), RectF(offset, offset, offset + inner, offset + inner), paint)
            }
            group || initialsOf(name) == null -> {
                canvas.drawColor(PLACEHOLDER)
                val icon = ContextCompat.getDrawable(context, if (group) R.drawable.ic_avatar_group else R.drawable.ic_avatar_person)
                if (icon != null) {
                    val side = (size * 46f / 108f).toInt()
                    val left = (size - side) / 2
                    icon.setBounds(left, left, left + side, left + side)
                    icon.draw(canvas)
                }
            }
            else -> {
                val (bg, fg) = palette(colorKey)
                canvas.drawColor(bg)
                drawInitials(canvas, initialsOf(name)!!, fg, size / 2f, size / 2f, size * 72f / 108f)
            }
        }
        return out
    }

    private fun palette(colorKey: String): Pair<Int, Int> =
        InitialsLight[Math.floorMod(colorKey.hashCode(), InitialsLight.size)].let { (bg, fg) -> bg.toArgb() to fg.toArgb() }

    /** Initialen mittig um ([cx], [cy]) in einem Kreis vom Durchmesser [diameter]. */
    private fun drawInitials(canvas: Canvas, text: String, color: Int, cx: Float, cy: Float, diameter: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = diameter * if (text.length > 1) 0.38f else 0.46f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(text, cx, cy - (paint.descent() + paint.ascent()) / 2, paint)
    }

    private fun centerSquare(src: Bitmap): Rect {
        val side = minOf(src.width, src.height)
        val left = (src.width - side) / 2
        val top = (src.height - side) / 2
        return Rect(left, top, left + side, top + side)
    }

    /** Kantenlänge des Fotos im adaptiven Symbol (von 108 dp): etwas größer als der sichtbare Kreis von 72 dp. */
    private const val SAFE_PHOTO = 80f
}
