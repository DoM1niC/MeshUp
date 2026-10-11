package eu.threedns.meshup.notifications

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.TextFormat

/**
 * Nachrichtentext für Benachrichtigungen: formatiert wie im Chat (fett, kursiv, durchgestrichen, Monospace), soweit
 * Android es dort zeigt – die Markierungszeichen selbst nie (siehe [TextFormat]). Aufzählungen mit „• “. Erwähnungen
 * ([mentions], im Text ab [offset] – etwa hinter „📷 “) fett wie im Chat.
 */
internal fun notificationText(text: String, mentions: List<Mention> = emptyList(), offset: Int = 0): CharSequence {
    val parsed = TextFormat.parse(text)
    if (parsed.markers.isEmpty() && mentions.isEmpty()) return text
    val out = SpannableString(parsed.display)
    for (m in mentions) {
        val start = parsed.toDisplay((m.start + offset).coerceIn(0, text.length))
        val end = parsed.toDisplay((m.end + offset).coerceIn(0, text.length))
        if (end > start) out.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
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

/**
 * Worauf jemand reagiert hat – für „Laura hat mit ❤️ auf „…“ reagiert“: Text ohne Markierungszeichen der Formatierung bzw.
 * die Art der Nachricht (Foto, Sprachnachricht …). MeshUp- und Netz-Chats gleich.
 */
internal fun reactionPreview(m: eu.threedns.meshup.data.db.MessageEntity): String = if (m.sticker != null) {
    eu.threedns.meshup.data.Stickers.label(eu.threedns.meshup.data.Stickers.decode(m.sticker), eu.threedns.meshup.util.Strings.get(eu.threedns.meshup.R.string.sticker_label))
} else when (m.kind) {
    eu.threedns.meshup.data.db.MessageKind.IMAGE -> m.text?.let(TextFormat::plain) ?: eu.threedns.meshup.util.Strings.get(eu.threedns.meshup.R.string.data_photo)
    eu.threedns.meshup.data.db.MessageKind.VOICE -> eu.threedns.meshup.util.Strings.get(eu.threedns.meshup.R.string.data_voice_message)
    eu.threedns.meshup.data.db.MessageKind.LOCATION -> eu.threedns.meshup.util.Strings.get(eu.threedns.meshup.R.string.data_location)
    eu.threedns.meshup.data.db.MessageKind.FILE -> m.text ?: eu.threedns.meshup.util.Strings.get(eu.threedns.meshup.R.string.data_file)
    eu.threedns.meshup.data.db.MessageKind.CONTACT, eu.threedns.meshup.data.db.MessageKind.EVENT ->
        eu.threedns.meshup.cards.Cards.preview(m.kind, m.text, eu.threedns.meshup.data.AppTexts).orEmpty()
    eu.threedns.meshup.data.db.MessageKind.TEXT -> TextFormat.plain(m.text ?: "")
    else -> m.text ?: ""
}
