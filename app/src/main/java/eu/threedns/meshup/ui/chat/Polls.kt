package eu.threedns.meshup.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.times
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.threedns.meshup.R
import eu.threedns.meshup.data.Polls
import eu.threedns.meshup.data.choiceSet
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.PollEntity
import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.data.optionList
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.theme.MeshTheme

/** Wer abgestimmt hat – Name, Profilbild, Farbschlüssel und Name für die Initialen (bei „Du" der eigene). */
data class PollPerson(val name: String, val avatarPath: String?, val colorKey: String, val avatarName: String = name)

/** Umfrage in der Blase: Frage, Antworten mit Anzahl, Balken und den Profilbildern der Wähler. */
@Composable
fun PollContent(
    row: MessageRow,
    poll: PollEntity?,
    votes: List<PollVoteEntity>,
    selfKey: String,
    person: (String) -> PollPerson,
    onVote: (Set<Int>) -> Unit,
    onDetails: () -> Unit,
) {
    val m = row.message
    val colors = MeshTheme.chat
    val accent = MeshTheme.accent
    val options = poll?.optionList().orEmpty()
    val multiple = poll?.multiple ?: true
    val active = votes.filter { it.choiceSet().isNotEmpty() }
    val mine = votes.firstOrNull { it.voterKey == selfKey }?.choiceSet().orEmpty()
    Column(
        Modifier
            .width(290.dp)
            .padding(start = 8.dp, end = 8.dp, top = 6.dp),
    ) {
        Text(m.text.orEmpty(), color = colors.onBubble, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.padding(top = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (multiple) Icons.Filled.DoneAll else Icons.Filled.Done, null, tint = colors.metaIn, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                stringResource(if (multiple) R.string.poll_select_multiple else R.string.poll_select_one),
                color = colors.metaIn,
                fontSize = 12.sp,
            )
        }
        options.forEachIndexed { index, option ->
            val chosenBy = active.filter { index in it.choiceSet() }.sortedByDescending { it.at }
            PollOptionRow(
                text = option,
                selected = index in mine,
                multiple = multiple,
                count = chosenBy.size,
                fraction = if (active.isEmpty()) 0f else chosenBy.size / active.size.toFloat(),
                voters = chosenBy.take(3).map { person(it.voterKey) },
                onClick = {
                    onVote(
                        when {
                            index in mine -> mine - index
                            multiple -> mine + index
                            else -> setOf(index)
                        },
                    )
                },
            )
        }
        Box(Modifier.fillMaxWidth().padding(top = 2.dp), contentAlignment = Alignment.CenterEnd) {
            MessageMeta(row)
        }
        HorizontalDivider(color = colors.metaIn.copy(alpha = 0.25f))
        Box(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onDetails)
                .padding(vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.poll_view_votes), color = accent.a500, fontWeight = FontWeight.Medium, fontSize = 15.sp)
        }
    }
}

@Composable
private fun PollOptionRow(
    text: String,
    selected: Boolean,
    multiple: Boolean,
    count: Int,
    fraction: Float,
    voters: List<PollPerson>,
    onClick: () -> Unit,
) {
    val colors = MeshTheme.chat
    val accent = MeshTheme.accent
    val animated by animateFloatAsState(fraction, label = "poll")
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        ChoiceMark(selected, multiple, accent.a500, colors.metaIn)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text, color = colors.onBubble, fontSize = 15.sp, modifier = Modifier.weight(1f))
                if (voters.isNotEmpty()) {
                    VoterStack(voters)
                    Spacer(Modifier.width(6.dp))
                }
                Text(count.toString(), color = colors.metaIn, fontSize = 13.sp)
            }
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(colors.metaIn.copy(alpha = 0.2f)),
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(animated.coerceIn(0f, 1f))
                        .clip(RoundedCornerShape(50))
                        .background(accent.a500),
                )
            }
        }
    }
}

/** Kreis (eine Antwort) bzw. Kreis mit Haken (mehrere) – ausgefüllt, wenn gewählt. */
@Composable
private fun ChoiceMark(selected: Boolean, multiple: Boolean, accent: Color, idle: Color) {
    Box(
        Modifier
            .padding(top = 1.dp)
            .size(22.dp)
            .clip(CircleShape)
            .then(if (selected) Modifier.background(accent) else Modifier.border(2.dp, idle.copy(alpha = 0.7f), CircleShape)),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(if (multiple) 16.dp else 14.dp))
    }
}

/** Bis zu drei Profilbilder, leicht übereinander. */
@Composable
private fun VoterStack(voters: List<PollPerson>) {
    val size = 18.dp
    Box(Modifier.width(size + (voters.size - 1) * 10.dp).height(size)) {
        voters.reversed().forEachIndexed { i, p ->
            val index = voters.size - 1 - i
            Avatar(
                p.avatarPath,
                size,
                modifier = Modifier
                    .offset(x = (index * 10).dp)
                    .border(1.dp, MeshTheme.chat.wallpaper, CircleShape),
                name = p.avatarName,
                colorKey = p.colorKey,
            )
        }
    }
}

/** Wer hat was gewählt – je Antwort die Wähler mit Zeitpunkt (neueste zuerst). */
@Composable
fun PollDetailsSheet(
    question: String,
    poll: PollEntity,
    votes: List<PollVoteEntity>,
    person: (String) -> PollPerson,
    onDismiss: () -> Unit,
) {
    val options = poll.optionList()
    val active = votes.filter { it.choiceSet().isNotEmpty() }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
            item {
                Text(
                    stringResource(R.string.poll_details),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
                Text(
                    question,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
            itemsIndexed(options) { index, option ->
                val chosenBy = active.filter { index in it.choiceSet() }.sortedByDescending { it.at }
                Column(
                    Modifier
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                        .padding(vertical = 10.dp),
                ) {
                    Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(option, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Text(
                            pluralStringResource(R.plurals.poll_votes, chosenBy.size, chosenBy.size),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (chosenBy.isEmpty()) {
                        Text(
                            stringResource(R.string.poll_no_votes),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                    chosenBy.forEach { vote ->
                        val p = person(vote.voterKey)
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(p.avatarPath, 36.dp, name = p.avatarName, colorKey = p.colorKey)
                            Spacer(Modifier.width(12.dp))
                            Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(
                                Format.listTime(vote.at),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** „Umfrage erstellen" wie bei WhatsApp: Frage, Antworten (neue Zeile erscheint beim Tippen), mehrere erlauben. */
@Composable
fun CreatePollDialog(onSend: (question: String, options: List<String>, multiple: Boolean) -> Unit, onDismiss: () -> Unit) {
    var question by remember { mutableStateOf("") }
    val options = remember { mutableStateListOf("", "") }
    var multiple by remember { mutableStateOf(true) }
    val clean = Polls.cleanOptions(options)
    val canSend = question.isNotBlank() && clean != null
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // Eigenes Fenster: eigener Tastatur-Abstand, der ebenso hängen bleiben könnte.
        eu.threedns.meshup.ui.components.ImeInsetsGuard()
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding(),
            topBar = {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, stringResource(R.string.poll_close)) } },
                    title = { Text(stringResource(R.string.poll_create)) },
                )
            },
            floatingActionButton = {
                if (canSend) {
                    FloatingActionButton(
                        onClick = { onSend(question.trim(), clean!!, multiple) },
                        containerColor = MeshTheme.accent.a500,
                        contentColor = Color.White,
                    ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.poll_send)) }
                }
            },
        ) { padding ->
            LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item { SectionLabel(stringResource(R.string.poll_question)) }
                item {
                    PollField(
                        value = question,
                        onValueChange = { question = it.take(Polls.MAX_QUESTION) },
                        placeholder = stringResource(R.string.poll_question_hint),
                    )
                }
                item { SectionLabel(stringResource(R.string.poll_options)) }
                itemsIndexed(options, key = { index, _ -> index }) { index, value ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PollField(
                            value = value,
                            onValueChange = { text ->
                                options[index] = text.take(Polls.MAX_OPTION)
                                // Wie bei WhatsApp: wer in der letzten Zeile tippt, bekommt eine neue.
                                if (index == options.lastIndex && text.isNotBlank() && options.size < Polls.MAX_OPTIONS) options.add("")
                            },
                            placeholder = stringResource(R.string.poll_option_hint),
                            modifier = Modifier.weight(1f),
                        )
                        if (options.size > Polls.MIN_OPTIONS && value.isNotEmpty()) {
                            IconButton(onClick = { options.removeAt(index) }) {
                                Icon(Icons.Filled.Close, stringResource(R.string.poll_remove_option), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { multiple = !multiple }
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.poll_multiple), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Switch(checked = multiple, onCheckedChange = { multiple = it })
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 4.dp),
    )
}

@Composable
private fun PollField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder) },
        singleLine = false,
        maxLines = 3,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = MeshTheme.accent.a500,
        ),
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp),
    )
}
