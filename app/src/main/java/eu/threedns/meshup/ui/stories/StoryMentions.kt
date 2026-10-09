package eu.threedns.meshup.ui.stories

import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import eu.threedns.meshup.data.MentionPeople
import eu.threedns.meshup.data.MentionPerson
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.ui.chat.MentionSuggestions
import eu.threedns.meshup.ui.components.EmoticonTyping
import eu.threedns.meshup.util.Mentions

/*
 * Erwähnungen in Status wie bei WhatsApp: In der Bildunterschrift bzw. im Textstatus öffnet „@“ die Vorschläge – alle, die
 * den Status sehen dürfen (Status-Datenschutz, StoriesViewModel.mentionable). Wer erwähnt ist, bekommt eine Benachrichtigung
 * (Notifier.notifyStoryMention); im Betrachter sind Erwähnungen hervorgehoben und führen zur Kontakt-Info. Die Regeln stehen
 * in data.Stories (outgoingMentions, receivedMentions), Tippen und Einsetzen wie in Gruppen (ui.components.EmoticonTyping).
 */

/**
 * Vorschläge zur angefangenen Erwähnung im Feld [typing] aus [people] – über dem Feld; ohne „@alle“. Leer, solange kein „@“
 * getippt ist oder niemand passt.
 */
@Composable
fun StoryMentionSuggestions(typing: EmoticonTyping, people: Map<String, MentionPerson>, modifier: Modifier = Modifier) {
    val query by remember(typing) {
        derivedStateOf {
            val sel = typing.state.selection
            if (sel.collapsed) Mentions.query(typing.state.text.toString(), sel.start, typing.mentions) else null
        }
    }
    val items = remember(query, people) { query?.let { q -> MentionPeople.suggestions(people.values, q.text, "", all = false) }.orEmpty() }
    if (items.isEmpty()) return
    MentionSuggestions(
        items,
        onPick = { s ->
            val q = query ?: return@MentionSuggestions
            val p = s.person ?: return@MentionSuggestions
            typing.insertMention(q, p.id, p.label)
        },
        modifier = modifier,
    )
}

/**
 * Erwähnungen im Eingabefeld eines Status hervorgehoben: in der Schriftfarbe, fett und leicht hinterlegt – lesbar auf Fotos
 * und auf jedem Hintergrund eines Textstatus.
 */
class StoryMentionOutput(private val mentions: () -> List<Mention>, private val color: Color = Color.White) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        val raw = toString()
        // Gelesen wird der Zustand hier: Ändern sich die Erwähnungen, zeichnet das Feld neu.
        for (m in mentions()) {
            if (m.start >= 0 && m.end <= raw.length && raw[m.start] == '@') {
                addStyle(SpanStyle(fontWeight = FontWeight.Bold, background = color.copy(alpha = 0.2f)), m.start, m.end)
            }
        }
    }

    override fun equals(other: Any?): Boolean = other is StoryMentionOutput && other.mentions === mentions && other.color == color

    override fun hashCode(): Int = color.hashCode()
}
