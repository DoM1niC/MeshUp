package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.ui.components.Avatar

/** Die sechs schnellen Reaktionen wie bei WhatsApp. */
val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

/** Auswahl für das Eingabefeld: Gesichter, Gesten, Herzen, Dinge. */
val EMOJI_PALETTE = listOf(
    "😀", "😃", "😄", "😁", "😆", "😅", "🤣", "😂", "🙂", "🙃", "😉", "😊", "😇", "🥰", "😍", "🤩",
    "😘", "😗", "😚", "😋", "😛", "😜", "🤪", "😝", "🤑", "🤗", "🤭", "🤫", "🤔", "🤐", "🤨", "😐",
    "😑", "😶", "😏", "😒", "🙄", "😬", "😮‍💨", "🤥", "😌", "😔", "😪", "🤤", "😴", "😷", "🤒", "🤕",
    "🤢", "🤮", "🥵", "🥶", "🥴", "😵", "🤯", "🤠", "🥳", "😎", "🤓", "🧐", "😕", "😟", "🙁", "😮",
    "😯", "😲", "😳", "🥺", "😦", "😧", "😨", "😰", "😥", "😢", "😭", "😱", "😖", "😣", "😞", "😓",
    "😩", "😫", "🥱", "😤", "😡", "😠", "🤬", "😈", "💀", "💩", "🤡", "👻", "👽", "🤖", "😺", "🙈",
    "👍", "👎", "👌", "✌️", "🤞", "🤟", "🤘", "🤙", "👈", "👉", "👆", "👇", "☝️", "✋", "🤚", "🖐️",
    "👋", "🤝", "🙏", "👏", "🙌", "👐", "🤲", "💪", "🫶", "✍️", "💅", "👀", "🧠", "🫡", "🤷", "🤦",
    "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "🤎", "💔", "❤️‍🔥", "💕", "💞", "💓", "💗", "💯",
    "🔥", "✨", "⭐", "🌟", "💫", "🎉", "🎊", "🎁", "🎂", "🍻", "🥂", "🍾", "☕", "🍕", "🍔", "🍟",
    "⚽", "🏀", "🎮", "🎵", "🎶", "📷", "📍", "🚗", "✈️", "🚀", "🏖️", "⛰️", "🌈", "☀️", "🌙", "⚡",
    "✅", "❌", "⚠️", "❓", "❗", "💡", "📌", "🔒", "🕒", "📅", "💬", "👑", "🇩🇪", "🇦🇹", "🇨🇭", "🇸🇪",
)

private val MORE_REACTIONS = listOf(
    "👍", "❤️", "😂", "😮", "😢", "🙏", "👎", "🔥", "🎉", "👏", "😍", "🥰", "😘", "😊", "😁", "🤣",
    "😅", "😉", "😎", "🤔", "🙄", "😏", "😴", "🤯", "😱", "😡", "🥺", "😭", "🤗", "🤝", "💪", "🙌",
    "👀", "💯", "✅", "❌", "⭐", "💡", "🎂", "🍻", "☕", "🍕", "⚽", "🚀", "🌈", "☀️", "🌙", "💔",
    "💚", "💙", "💜", "🧡", "🤍", "🖤", "🤞", "✌️", "👌", "🫶", "🙈", "🥳", "😬", "🤷",
)

/** Leiste mit schnellen Reaktionen; das eigene Emoji ist hinterlegt, „+" öffnet die Auswahl. */
@Composable
fun ReactionBar(current: String?, onPick: (String) -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
    ) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            QUICK_REACTIONS.forEach { emoji ->
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(if (emoji == current) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable { onPick(emoji) },
                    contentAlignment = Alignment.Center,
                ) { Text(emoji, fontSize = 26.sp) }
            }
            Box(
                Modifier
                    .padding(start = 2.dp)
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .clickable(onClick = onMore),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Add, "Weitere Reaktionen", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** Alle Emojis zur Auswahl. */
@Composable
fun EmojiPickerSheet(onPick: (String) -> Unit, onDismiss: () -> Unit, emojis: List<String> = MORE_REACTIONS) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(52.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .navigationBarsPadding()
                .padding(horizontal = 12.dp),
        ) {
            items(emojis) { emoji ->
                Box(
                    Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .clickable { onPick(emoji) },
                    contentAlignment = Alignment.Center,
                ) { Text(emoji, fontSize = 28.sp) }
            }
        }
    }
}

/** Wer hat wie reagiert; die eigene Reaktion lässt sich hier zurücknehmen. */
@Composable
fun ReactionsSheet(
    reactions: List<ReactionEntity>,
    isMine: (String) -> Boolean,
    nameOf: suspend (String) -> String,
    avatarOf: suspend (String) -> String?,
    onRemoveMine: () -> Unit,
    onDismiss: () -> Unit,
) {
    val people by produceState(emptyMap<String, Pair<String, String?>>(), reactions) {
        value = reactions.associate { it.reactorKey to ((if (isMine(it.reactorKey)) "Du" else nameOf(it.reactorKey)) to avatarOf(it.reactorKey)) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                "${reactions.size} ${if (reactions.size == 1) "Reaktion" else "Reaktionen"}",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            reactions.sortedByDescending { isMine(it.reactorKey) }.forEach { r ->
                val mine = isMine(r.reactorKey)
                val (name, avatar) = people[r.reactorKey] ?: ("…" to null)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = mine) { onRemoveMine() }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(avatar, 42.dp, name = name, colorKey = r.reactorKey)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, fontWeight = FontWeight.Medium)
                        if (mine) Text("Zum Entfernen tippen", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(r.emoji, fontSize = 24.sp)
                }
            }
        }
    }
}
