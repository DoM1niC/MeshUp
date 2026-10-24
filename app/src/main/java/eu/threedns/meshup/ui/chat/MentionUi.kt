package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.MentionPeople
import eu.threedns.meshup.data.MentionPerson
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.EmoticonTyping
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Mentions

/*
 * Erwähnungen in Gruppen wie bei WhatsApp (die Regeln stehen in util/Mentions.kt, wer sich erwähnen lässt in data/MentionPeople.kt):
 * die Vorschläge über dem Eingabefeld ([MentionSuggestions]) bzw. über einer Bildunterschrift ([FieldMentionSuggestions]) und
 * die Hervorhebung in den Blasen ([MentionLookup]).
 */


/**
 * Hervorhebung der Erwähnungen in den Blasen eines Chats: [people] aus [MentionPeople.of], [isMe] = bin ich mit der ID gemeint
 * (util.Mentions.isMe), [onOpen] öffnet die Kontakt-Info zu einer ID. Unbekannte IDs bleiben gewöhnlicher Text.
 */
@Stable
class MentionLookup(
    private val people: Map<String, MentionPerson>,
    private val isMe: (String) -> Boolean,
    private val onOpen: (String) -> Unit,
) {
    /**
     * Text samt Erwähnungen zur Anzeige ([MentionText]) – null, wenn nichts hervorzuheben ist. [outgoing] = eigene Nachricht:
     * Darin bin ich nie „gemeint“ (auch nicht mit „@alle“), alle Erwähnungen sehen gleich aus.
     */
    fun shown(text: String?, encoded: String?, outgoing: Boolean = false): MentionText? {
        if (text.isNullOrEmpty() || encoded.isNullOrEmpty()) return null
        val known = Mentions.clean(Mentions.decode(encoded), text).filter { it.id == Mention.ALL || isMe(it.id) || people.containsKey(it.id) }
        if (known.isEmpty()) return null
        // Wie bei WhatsApp der Name, unter dem ich die Person kenne – nicht bei mir und nicht bei „@alle“.
        val shown = Mentions.display(text, known) { id -> people[id]?.takeIf { !it.me && !isMe(id) }?.known }
        val marks = shown.mentions.map { m ->
            val me = !outgoing && (m.id == Mention.ALL || isMe(m.id))
            val open = people[m.id]?.takeIf { it.openable && !me }?.let { { onOpen(m.id) } }
            MentionMark(m.start, m.end, me, open)
        }
        return MentionText(shown.text, marks, known, shown.mentions)
    }
}

/**
 * Anzuzeigender Text mit seinen Erwähnungen ([MentionMark] im Rohtext samt Markierungen). [from] und [to] = dieselben
 * Erwähnungen im gesendeten bzw. angezeigten Text – damit rücken andere Bereiche (eigene Emoji der Netze, data.CustomEmojis.shift)
 * mit.
 */
@Immutable
data class MentionText(val text: String, val marks: List<MentionMark>, val from: List<Mention> = emptyList(), val to: List<Mention> = emptyList())

/**
 * Vorschläge zur angefangenen Erwähnung im Feld [typing] ([MentionSuggestions]) aus [people] – für Felder neben dem
 * Eingabefeld des Chats: Bildunterschrift im Sendedialog (mit „@alle“ zuerst, [allLabel]) und im Status (ohne, [allLabel] =
 * null). Gewählt steht „@Name “ im Feld ([EmoticonTyping.insertMention]). Leer, solange kein „@“ getippt ist oder niemand passt.
 */
@Composable
fun FieldMentionSuggestions(typing: EmoticonTyping, people: Map<String, MentionPerson>, allLabel: String?, modifier: Modifier = Modifier) {
    val query by remember(typing) {
        derivedStateOf {
            val sel = typing.state.selection
            if (sel.collapsed) Mentions.query(typing.state.text.toString(), sel.start, typing.mentions) else null
        }
    }
    val items = remember(query, people, allLabel) {
        query?.let { q -> MentionPeople.suggestions(people.values, q.text, allLabel.orEmpty(), all = allLabel != null) }.orEmpty()
    }
    if (items.isEmpty()) return
    MentionSuggestions(
        items,
        onPick = { s ->
            val q = query ?: return@MentionSuggestions
            val p = s.person
            when {
                p != null -> typing.insertMention(q, p.id, p.label)
                allLabel != null -> typing.insertMention(q, Mention.ALL, allLabel)
            }
        },
        modifier = modifier,
    )
}

/**
 * Vorschläge zum Erwähnen über dem Eingabefeld wie bei WhatsApp: eine abgerundete Karte in der Farbe des Felds, so breit wie
 * dieses; zuerst „alle“ mit Gruppensymbol und der Erklärung, dann die Mitglieder mit Profilbild (bzw. Initialen), Name und
 * gegebenenfalls Nummer. Höchstens viereinhalb Zeilen hoch, darunter scrollt sie.
 */
@Composable
fun MentionSuggestions(items: List<MentionPeople.Suggestion>, onPick: (MentionPeople.Suggestion) -> Unit, modifier: Modifier = Modifier) {
    val colors = MeshTheme.chat
    val label = stringResource(R.string.mention_suggestions)
    val all = "@" + stringResource(R.string.mention_all)
    val allHint = stringResource(R.string.mention_all_hint)
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.inputBar,
        shadowElevation = 3.dp,
        modifier = modifier.semantics { contentDescription = label },
    ) {
        LazyColumn(Modifier.heightIn(max = 252.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 6.dp)) {
            items(items, key = { it.person?.id ?: Mention.ALL }) { s ->
                val p = s.person
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onPick(s) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (p == null) Avatar(null, 40.dp, group = true) else Avatar(p.avatar, 40.dp, name = p.shown, colorKey = p.id)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                        Text(
                            if (p == null) all else p.shown,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val detail = if (p == null) allHint else p.detail
                        if (detail != null) {
                            Text(
                                detail,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
