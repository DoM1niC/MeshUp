package eu.threedns.meshup.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.EventBusy
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.Away
import eu.threedns.meshup.data.Scheduling
import eu.threedns.meshup.ui.chat.ScheduleTimePicker
import eu.threedns.meshup.ui.components.AwayBanner
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsItem
import eu.threedns.meshup.ui.components.SettingsNote
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.awayMoment
import eu.threedns.meshup.ui.components.rememberAwayClock
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.launch
import java.time.ZoneId

/** Zeile auf „Erweitert“: ob und bis wann man als abwesend gilt; öffnet [AwayPage]. */
@Composable
internal fun AwayRow(onClick: () -> Unit) {
    val settings by LocalContainer.current.settings.settings.collectAsStateWithLifecycle()
    val away = settings.away.away
    val now = rememberAwayClock(away)
    SettingsRow(
        stringResource(R.string.away_title),
        awaySummary(away, now),
        Icons.Outlined.EventBusy,
        onClick = onClick,
    )
}

@Composable
private fun awaySummary(away: Away?, now: Long): String = when {
    away == null || away.overAt(now) -> stringResource(R.string.away_off)
    away.activeAt(now) -> stringResource(R.string.away_active, awayMoment(away.until))
    else -> stringResource(R.string.away_planned, awayMoment(away.from), awayMoment(away.until))
}

/**
 * Einstellungen → Erweitert → Abwesenheit (data.Away): Zeitraum und kurzer Text; bei den Kontakten steht so lange ein kleines
 * Banner im Chat. Erst „Eintragen“ gilt und geht an die Kontakte – nicht schon jede Änderung hier.
 */
@Composable
internal fun AwayPage() {
    val container = LocalContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val saved = settings.away.away
    val now = rememberAwayClock(saved)
    val current = saved?.takeUnless { it.overAt(now) }

    // Entwurf; 0 = „ab sofort“ bzw. noch kein Ende gewählt. Neu, sobald ein anderer Stand gilt (gespeichert, anderes Gerät).
    var from by rememberSaveable(settings.away.at) { mutableStateOf(current?.from ?: 0L) }
    var until by rememberSaveable(settings.away.at) { mutableStateOf(current?.until ?: 0L) }
    var text by rememberSaveable(settings.away.at) { mutableStateOf(current?.text.orEmpty()) }
    var picking by remember { mutableStateOf<Boolean?>(null) }
    val start = if (from > 0) from else now
    val draft = Away.of(start, until, text)?.takeUnless { it.overAt(now) }
    val changed = current == null || draft != current

    SettingsGroup {
        SettingsNote(awaySummary(saved, now), indent = false)
        SettingsNote(stringResource(R.string.away_explain), indent = false)
    }
    SettingsGroup(stringResource(R.string.away_period)) {
        SettingsRow(
            stringResource(R.string.away_from),
            if (from > 0) awayMoment(from) else stringResource(R.string.away_from_now),
            Icons.Outlined.Event,
            onClick = { picking = true },
            trailing = if (from > 0) {
                { TextButton(onClick = { from = 0 }) { Text(stringResource(R.string.away_from_now)) } }
            } else {
                null
            },
        )
        val order = until > 0 && until <= start
        SettingsRow(
            stringResource(R.string.away_until),
            when {
                until <= 0 -> stringResource(R.string.away_until_missing)
                order -> stringResource(R.string.away_until_before)
                else -> awayMoment(until)
            },
            Icons.Outlined.EventAvailable,
            subtitleColor = if (order) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = { picking = false },
        )
        SettingsItem {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(Away.MAX_TEXT) },
                label = { Text(stringResource(R.string.away_text)) },
                placeholder = { Text(stringResource(R.string.away_text_hint)) },
                supportingText = { Text("${text.length}/${Away.MAX_TEXT}") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    if (draft != null) {
        SettingsGroup(stringResource(R.string.away_preview)) {
            SettingsItem {
                AwayBanner(profile.name.ifBlank { stringResource(R.string.away_preview_name) }, draft, Modifier.clip(RoundedCornerShape(12.dp)))
            }
        }
    }
    Button(
        onClick = {
            // „Ab sofort“ beginnt mit dem Antippen, nicht mit dem Öffnen der Seite.
            val away = Away.of(if (from > 0) from else System.currentTimeMillis(), until, text) ?: return@Button
            scope.launch { container.repository.setAway(away) }
        },
        enabled = draft != null && changed,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp),
    ) { Text(stringResource(if (current == null) R.string.away_save else R.string.away_update)) }
    if (current != null) {
        TextButton(
            onClick = { scope.launch { container.repository.setAway(null) } },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) { Text(stringResource(R.string.away_end), color = MaterialTheme.colorScheme.error) }
    }

    picking?.let { isStart ->
        val zone = ZoneId.systemDefault()
        ScheduleTimePicker(
            initial = when {
                isStart -> from.takeIf { it > System.currentTimeMillis() }
                until > System.currentTimeMillis() -> until
                // Vorschlag fürs Ende: einen Tag nach dem Beginn, zur vollen Stunde.
                else -> Scheduling.suggestion(start + DAY_MS, zone)
            },
            confirmLabel = stringResource(R.string.chat_ok),
            onPick = {
                if (isStart) from = it else until = it
                picking = null
            },
            onDismiss = { picking = null },
            dateTitle = stringResource(if (isStart) R.string.away_pick_from else R.string.away_pick_until),
            timeTitle = stringResource(if (isStart) R.string.away_pick_from else R.string.away_pick_until),
        )
    }
}

private const val DAY_MS = 24L * 3600_000
