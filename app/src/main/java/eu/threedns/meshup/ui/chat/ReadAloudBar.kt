package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.settings.serverProblem

/**
 * Leiste oben im Chat, solange eine Nachricht vorgelesen wird (integrations.ReadAloud): Stand und „Beenden“, nach einem Fehler der
 * Grund. Wer den Chat verlässt, beendet das Vorlesen – sonst spräche das Handy weiter, ohne dass zu sehen ist, warum.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ReadAloudBar(conversationId: String) {
    val reader = LocalContainer.current.readAloud
    val state by reader.state.collectAsStateWithLifecycle()
    DisposableEffect(conversationId) { onDispose { if (reader.state.value?.conversationId == conversationId) reader.stop() } }
    val s = state?.takeIf { it.conversationId == conversationId } ?: return
    val container = if (s.failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val content = if (s.failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Row(
        Modifier
            .fillMaxWidth()
            .background(container)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when {
            s.failed -> Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(20.dp), tint = content)
            s.loading -> CircularWavyProgressIndicator(Modifier.size(20.dp), color = content)
            else -> Icon(Icons.AutoMirrored.Outlined.VolumeUp, null, Modifier.size(20.dp), tint = content)
        }
        Text(
            when {
                s.failed -> serverProblem(s.failure, s.detail)
                s.loading -> stringResource(R.string.speak_preparing)
                else -> stringResource(R.string.speak_running)
            },
            Modifier
                .weight(1f)
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = content,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = reader::stop) { Icon(Icons.Filled.Close, stringResource(R.string.speak_stop), tint = content) }
    }
}
