package eu.threedns.meshup.notifications

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import eu.threedns.meshup.util.TextFormat

/**
 * Nachrichtentext für Benachrichtigungen: formatiert wie im Chat (fett, kursiv, durchgestrichen, Monospace), soweit
 * Android es dort zeigt – die Markierungszeichen selbst nie (siehe [TextFormat]). Aufzählungen mit „• “.
 */
internal fun notificationText(text: String): CharSequence {
    val parsed = TextFormat.parse(text)
    if (parsed.markers.isEmpty()) return text
    val out = SpannableString(parsed.display)
    for (span in parsed.spans) {
        val start = parsed.toDisplay(span.start)
        val end = parsed.toDisplay(span.end)
        if (end <= start) continue
        val style: Any = when (span.style) {
            TextFormat.Style.BOLD -> StyleSpan(Typeface.BOLD)
            TextFormat.Style.ITALIC -> StyleSpan(Typeface.ITALIC)
            TextFormat.Style.STRIKE -> StrikethroughSpan()
            TextFormat.Style.MONO, TextFormat.Style.CODE -> TypefaceSpan("monospace")
        }
        out.setSpan(style, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return out
}
