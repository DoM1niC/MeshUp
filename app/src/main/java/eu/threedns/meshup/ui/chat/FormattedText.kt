package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.text.contextmenu.builder.TextContextMenuBuilderScope
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.net.LinkFinder
import eu.threedns.meshup.ui.components.EmoticonTyping
import eu.threedns.meshup.ui.components.replaceChanged
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.TextFormat

/*
 * Formatierung wie bei WhatsApp in der App (die Regeln stehen in util/TextFormat.kt): in den Blasen, Zitaten und
 * Vorschauen ohne die Markierungen, im Eingabefeld mit schwächer gefärbten Markierungen (Live-Vorschau).
 */

/** Annotation für Zitatzeilen – der senkrechte Strich davor kommt aus [drawQuoteBars]. */
private const val QUOTE_TAG = "fmt:quote"

/** Einzug von Zitatzeilen (Platz für den Strich). */
private val QuoteIndent = 0.75.em

/** Inhalt, der wie bei WhatsApp formatiert wird: Text und Bildunterschriften – keine Dateinamen, Systemtexte o. Ä. */
fun formatsText(kind: Int?): Boolean = kind == MessageKind.TEXT || kind == MessageKind.IMAGE

private fun styleOf(style: TextFormat.Style, codeBackground: Color): SpanStyle = when (style) {
    TextFormat.Style.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
    TextFormat.Style.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
    TextFormat.Style.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
    TextFormat.Style.MONO -> SpanStyle(fontFamily = FontFamily.Monospace)
    TextFormat.Style.CODE -> SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground)
}

/** Kennung der antippbaren Erwähnungen ([LinkAnnotation.Clickable]). */
private const val MENTION_TAG = "mention"

/**
 * Erwähnung „@Name“ für [formatted]: Bereich [start, end) im Rohtext (samt Markierungszeichen, wie util.Mentions sie hält),
 * [me] = ich bin gemeint (oder alle) – stärker hervorgehoben, [onClick] = antippbar (Kontakt-Info), null = nur hervorgehoben.
 */
@androidx.compose.runtime.Immutable
class MentionMark(val start: Int, val end: Int, val me: Boolean, val onClick: (() -> Unit)? = null)

/**
 * Stil einer Erwähnung wie bei WhatsApp: in der Farbe der Links, ohne Unterstrich, halbfett; meine fett und hinterlegt.
 */
private fun mentionStyle(color: Color, me: Boolean): SpanStyle =
    if (me) SpanStyle(color = color, fontWeight = FontWeight.Bold, background = color.copy(alpha = 0.16f)) else SpanStyle(color = color, fontWeight = FontWeight.SemiBold)

/** Links im Text (LinkFinder) für [TextFormat.withLinks]. */
private val findLinks = { text: String -> LinkFinder.findAll(text).map { TextFormat.Link(it.start, it.end, it.url) } }

/**
 * Nachrichtentext formatiert wie bei WhatsApp: fett, kursiv, durchgestrichen, Monospace, Code, Zitat-, Listen- und
 * nummerierte Zeilen – ohne die Markierungen. Links (auch „3dns.eu“ ohne Schema, siehe LinkFinder) bleiben anklickbar,
 * auch in formatierten Stellen. [compact] für einzeilige Vorschauen: ohne Einzüge und Zitatstriche. [onLink]: Ein Tipp auf
 * einen Link geht hierhin statt an den UriHandler (Status-Betrachter: Meldung, wenn kein Browser da ist). [mentions]:
 * Erwähnungen ([MentionMark]) in [linkColor], auch in formatierten Stellen. [emojis]: eigene Emoji der Netze ([EmojiMark]) –
 * ihr Kurzname bekommt einen Inline-Inhalt (Text mit inlineContent aus [rememberCustomEmojiContent] zeigen); nur, wo er am
 * Stück angezeigt wird (keine Markierung darin).
 */
fun formatted(
    text: String,
    linkColor: Color,
    codeBackground: Color,
    links: Boolean = true,
    compact: Boolean = false,
    onLink: ((String) -> Unit)? = null,
    mentions: List<MentionMark> = emptyList(),
    emojis: List<EmojiMark> = emptyList(),
): AnnotatedString {
    val (parsed, found) = if (links) TextFormat.withLinks(text, findLinks) else TextFormat.parse(text) to emptyList()
    if (parsed.markers.isEmpty() && parsed.lines.isEmpty() && found.isEmpty() && mentions.isEmpty() && emojis.isEmpty()) return AnnotatedString(text)
    val shown = parsed.display
    // Compose beginnt jeden Absatz (ParagraphStyle) ohnehin auf einer neuen Zeile – der Zeilenumbruch vor und nach einer
    // Zitat- bzw. Listenzeile ergäbe sonst je eine Leerzeile. Er wird zum Leerzeichen am Ende des Absatzes davor bzw. der
    // Zeile selbst: unsichtbar, aber Vorlesen (TalkBack) trennt die Wörter weiter.
    val chars = shown.toCharArray()
    val joined = BooleanArray(shown.length)
    if (!compact) {
        for (line in parsed.lines) {
            val start = parsed.toDisplay(line.start)
            val end = parsed.toDisplay(line.end)
            if (start > 0 && shown[start - 1] == '\n') joined[start - 1] = true
            if (end < shown.length && shown[end] == '\n') joined[end] = true
        }
        for (i in chars.indices) if (joined[i]) chars[i] = ' '
    }
    return buildAnnotatedString {
        append(String(chars))
        if (!compact) {
            for (line in parsed.lines) {
                val start = parsed.toDisplay(line.start)
                val end = parsed.toDisplay(line.end)
                if (end <= start) continue
                val indent = when (line.kind) {
                    TextFormat.LineKind.QUOTE -> TextIndent(QuoteIndent, QuoteIndent)
                    // Hängender Einzug: umgebrochene Zeilen stehen unter dem Text, nicht unter „• “ bzw. „1. “.
                    TextFormat.LineKind.BULLET -> TextIndent(restLine = 0.62.em)
                    TextFormat.LineKind.NUMBERED -> TextIndent(restLine = numberIndent(shown, start))
                }
                // Das Leerzeichen anstelle des Umbruchs danach gehört zum Absatz (sonst begänne der nächste damit).
                val paragraphEnd = if (end < shown.length && joined[end]) end + 1 else end
                addStyle(ParagraphStyle(textIndent = indent), start, paragraphEnd)
                if (line.kind == TextFormat.LineKind.QUOTE) addStringAnnotation(QUOTE_TAG, "", start, end)
            }
        }
        for (span in parsed.spans) {
            val start = parsed.toDisplay(span.start)
            val end = parsed.toDisplay(span.end)
            if (end > start) addStyle(styleOf(span.style, codeBackground), start, end)
        }
        for (link in found) {
            val start = parsed.toDisplay(link.start)
            val end = parsed.toDisplay(link.end)
            if (end <= start) continue
            val listener = onLink?.let { open -> LinkInteractionListener { open(link.url) } }
            addLink(
                LinkAnnotation.Url(link.url, TextLinkStyles(style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)), listener),
                start,
                end,
            )
        }
        for (m in mentions) {
            val start = parsed.toDisplay(m.start)
            val end = parsed.toDisplay(m.end)
            if (end <= start) continue
            val style = mentionStyle(linkColor, m.me)
            val click = m.onClick
            if (click != null) addLink(LinkAnnotation.Clickable(MENTION_TAG, TextLinkStyles(style = style)) { click() }, start, end) else addStyle(style, start, end)
        }
        for (e in emojis) {
            if (e.start < 0 || e.end > text.length || e.end <= e.start) continue
            val start = parsed.toDisplay(e.start)
            val end = parsed.toDisplay(e.end)
            // Nur am Stück: Liest die Formatierung darin eine Markierung („_“ in „:a_b_c:“), bleibt der Text stehen.
            if (end - start != e.end - e.start || !shown.regionMatches(start, text, e.start, end - start)) continue
            addStringAnnotation(INLINE_CONTENT_TAG, e.id, start, end)
        }
    }
}

/** Ungefähre Breite von „12. “ für den hängenden Einzug (Ziffern ~0,56 em, Punkt und Leerzeichen ~0,55 em). */
private fun numberIndent(display: String, start: Int): TextUnit {
    var digits = 0
    while (start + digits < display.length && display[start + digits].isDigit()) digits++
    return (digits * 0.56f + 0.55f).em
}

/** Vorschau (Chatliste, Zitat, angepinnt …): formatiert, ohne Links und Einzüge – nur für Text und Bildunterschriften. */
@Composable
fun previewText(text: String, format: Boolean = true): AnnotatedString {
    val code = MeshTheme.chat.onBubble.copy(alpha = 0.08f)
    return remember(text, format, code) {
        if (format) formatted(text, Color.Unspecified, code, links = false, compact = true) else AnnotatedString(text)
    }
}

/**
 * Text eines Textstatus bzw. Bildunterschrift im Status-Betrachter: formatiert wie [previewText] (mittig: ohne Einzüge und
 * Zitatstriche, gleiche Zeichen – die Größe wird daran gemessen), aber mit anklickbaren Links in [linkColor], unterstrichen.
 * [onLink] öffnet sie.
 */
@Composable
fun storyText(text: String, linkColor: Color, onLink: (String) -> Unit, mentions: List<MentionMark> = emptyList()): AnnotatedString {
    val code = MeshTheme.chat.onBubble.copy(alpha = 0.08f)
    val open by rememberUpdatedState(onLink)
    return remember(text, linkColor, code, mentions) { formatted(text, linkColor, code, compact = true, onLink = { open(it) }, mentions = mentions) }
}

/** Annotation für gekürzte Links im Textstatus – der Grund dahinter kommt aus [drawLinkPills]. */
private const val PILL_TAG = "fmt:pill"

/** Webadressen in [text] gekürzt ([short]) und ohne Unterstrich, für [drawLinkPills]; antippbar bleiben sie mit der ganzen Adresse. */
fun linkPills(text: AnnotatedString, short: (String) -> String): AnnotatedString {
    val links = text.getLinkAnnotations(0, text.length)
        .filter { (it.item as? LinkAnnotation.Url)?.url?.startsWith("http", ignoreCase = true) == true }
        .sortedBy { it.start }
    if (links.isEmpty()) return text
    return buildAnnotatedString {
        var at = 0
        for (l in links) {
            if (l.start < at) continue
            append(text.subSequence(at, l.start))
            val link = l.item as LinkAnnotation.Url
            val style = link.styles?.style?.copy(textDecoration = TextDecoration.None)
            val start = length
            withLink(LinkAnnotation.Url(link.url, TextLinkStyles(style = style), link.linkInteractionListener)) { append(short(text.text.substring(l.start, l.end))) }
            addStringAnnotation(PILL_TAG, "", start, length)
            at = l.end
        }
        append(text.subSequence(at, text.length))
    }
}

/** Abgerundeter Grund in [color] hinter jedem Link aus [linkPills], je Zeile. */
fun DrawScope.drawLinkPills(text: AnnotatedString, layout: TextLayoutResult?, color: Color) {
    if (layout == null || layout.layoutInput.text.text != text.text) return
    val side = 4.dp.toPx()
    for (p in text.getStringAnnotations(PILL_TAG, 0, text.length)) {
        if (p.end <= p.start) continue
        for (line in layout.getLineForOffset(p.start)..layout.getLineForOffset(p.end - 1)) {
            val from = maxOf(p.start, layout.getLineStart(line))
            val to = minOf(p.end, layout.getLineEnd(line, visibleEnd = true))
            if (to <= from) continue
            val a = layout.getBoundingBox(from)
            val b = layout.getBoundingBox(to - 1)
            val left = minOf(a.left, b.left) - side
            val top = layout.getLineTop(line)
            val height = layout.getLineBottom(line) - top
            drawRoundRect(color, Offset(left, top), Size(maxOf(a.right, b.right) + side - left, height), CornerRadius(height / 2))
        }
    }
}

/** Mehrzeiliger Text außerhalb der Blase (gemerkt, geplant, Status): formatiert samt Zeilen, ohne anklickbare Links. */
@Composable
fun formattedText(text: String): AnnotatedString {
    val code = MeshTheme.chat.onBubble.copy(alpha = 0.08f)
    return remember(text, code) { formatted(text, Color.Unspecified, code, links = false) }
}

/** Senkrechte Striche vor Zitatzeilen wie bei WhatsApp – [layout] des Texts, die Zeilen aus [formatted]. */
fun DrawScope.drawQuoteBars(text: AnnotatedString, layout: TextLayoutResult?, color: Color) {
    // Nur zur passenden Messung (Links verändern die Stile, nicht den Text).
    if (layout == null || layout.layoutInput.text.text != text.text) return
    val quotes = text.getStringAnnotations(QUOTE_TAG, 0, text.length)
    if (quotes.isEmpty()) return
    val width = 3.dp.toPx()
    for (q in quotes) {
        val first = layout.getLineForOffset(q.start)
        val last = layout.getLineForOffset((q.end - 1).coerceAtLeast(q.start))
        val top = layout.getLineTop(first)
        val bottom = layout.getLineBottom(last)
        val rtl = layout.getParagraphDirection(q.start) == ResolvedTextDirection.Rtl
        val x = if (rtl) size.width - width else 0f
        drawRect(color, topLeft = Offset(x, top + 1f), size = Size(width, bottom - top - 2f))
    }
}

/**
 * Formatierter Text mit Zitatstrichen für Stellen außerhalb der Blase (gemerkte Nachrichten, geplante, Status-Text).
 * [style] wie bei Text().
 */
@Composable
fun FormattedText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = TextStyle.Default,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val layoutRef = remember { arrayOfNulls<TextLayoutResult>(1) }
    val barColor = (if (color.isSpecified) color else style.color.takeIf { it.isSpecified } ?: MeshTheme.chat.onBubble).copy(alpha = 0.35f)
    Text(
        text,
        modifier = modifier.drawBehind { drawQuoteBars(text, layoutRef[0], barColor) },
        color = color,
        style = style,
        maxLines = maxLines,
        overflow = overflow,
        onTextLayout = { layoutRef[0] = it },
    )
}

/**
 * Live-Vorschau im Eingabefeld wie bei WhatsApp: Der Text bleibt, wie er ist (Schreibmarke und Auswahl unverändert),
 * die Markierungen sind schwächer gefärbt, der Inhalt formatiert. Links zählen wie in der Blase nicht als Markierung.
 * Für das Eingabefeld mit [androidx.compose.foundation.text.input.TextFieldState] – nur Stile, der Text bleibt gleich.
 */
class FormatOutputTransformation(
    private val markerColor: Color,
    private val codeBackground: Color,
    /** Erwähnungen im Feld (Bereiche im Rohtext) und ihre Farbe – hervorgehoben wie in der Blase. */
    private val mentions: () -> List<eu.threedns.meshup.mesh.protocol.Mention> = { emptyList() },
    private val mentionColor: Color = Color.Unspecified,
) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        val raw = toString()
        // Gelesen wird der Zustand hier: Ändern sich die Erwähnungen, zeichnet das Feld neu.
        for (m in mentions()) if (m.start >= 0 && m.end <= raw.length && raw[m.start] == '@') addStyle(mentionStyle(mentionColor, me = false), m.start, m.end)
        if (raw.none { it in TextFormat.MARK_CHARS || it == '>' || it == '-' }) return
        val parsed = TextFormat.parse(raw, LinkFinder.findAll(raw).map { TextFormat.Range(it.start, it.end) })
        if (parsed.markers.isEmpty()) return
        for (span in parsed.spans) if (span.end > span.start) addStyle(styleOf(span.style, codeBackground), span.start, span.end)
        for (m in parsed.markers) if (m.end > m.start) addStyle(SpanStyle(color = markerColor), m.start, m.end)
    }

    override fun equals(other: Any?): Boolean =
        other is FormatOutputTransformation && other.markerColor == markerColor && other.codeBackground == codeBackground &&
            other.mentions === mentions && other.mentionColor == mentionColor

    override fun hashCode(): Int = (markerColor.hashCode() * 31 + codeBackground.hashCode()) * 31 + mentionColor.hashCode()
}

/** Ein Format für das Kontextmenü der Auswahl: Schlüssel, Beschriftung, Markierung. */
class FormatAction(val key: Any, val label: String, val marker: String)

private object BoldKey
private object ItalicKey
private object StrikeKey
private object MonoKey

/** „Fett / Kursiv / Durchgestrichen / Monospace“ wie bei WhatsApp (Beschriftungen in der Sprache der App). */
@Composable
fun rememberFormatActions(): List<FormatAction> {
    val bold = stringResource(R.string.format_bold)
    val italic = stringResource(R.string.format_italic)
    val strike = stringResource(R.string.format_strike)
    val mono = stringResource(R.string.format_mono)
    return remember(bold, italic, strike, mono) {
        listOf(FormatAction(BoldKey, bold, "*"), FormatAction(ItalicKey, italic, "_"), FormatAction(StrikeKey, strike, "~"), FormatAction(MonoKey, mono, "```"))
    }
}

/**
 * Formate ins Kontextmenü der Textauswahl (die schwebende Leiste von Android, wie bei WhatsApp im Überlauf-Menü) – nur,
 * solange Text markiert ist. Ein Eintrag umschließt die Auswahl bzw. entfernt die Markierung ([TextFormat.toggle]); das
 * zählt wie Getipptes ([EmoticonTyping.edit]).
 */
fun TextContextMenuBuilderScope.formatItems(actions: List<FormatAction>, typing: EmoticonTyping) {
    if (typing.state.selection.collapsed) return
    separator()
    for (action in actions) {
        item(key = action.key, label = action.label) {
            typing.edit {
                val edit = TextFormat.toggle(toString(), selection.start, selection.end, action.marker)
                replaceChanged(edit.text)
                selection = TextRange(edit.selectionStart, edit.selectionEnd)
            }
            close()
        }
    }
    separator()
}
