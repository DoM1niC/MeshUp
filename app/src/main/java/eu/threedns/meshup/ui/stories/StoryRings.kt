package eu.threedns.meshup.ui.stories

import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.nav.LocalContainer

/**
 * Status-Ring für [key] wie in der Chatliste ([observeStoryRings]): gesehen? je laufendem Status, zeitlich geordnet. null = kein
 * Ring – kein laufender Status, stummgeschaltet, blockiert oder kein gespeicherter Kontakt.
 */
@Composable
fun rememberStoryRing(key: String?): List<Boolean>? {
    val container = LocalContainer.current
    val rings by remember(container) { observeStoryRings(container) }.collectAsStateWithLifecycle(emptyMap())
    return key?.let { rings[it] }?.takeIf { it.isNotEmpty() }
}

/**
 * Profilbild mit Status-Ring in einer Info antippen: Hat der Kontakt auch ein Bild, fragt dieses Menü, was aufgehen soll –
 * sein Status oder das Bild. Ohne Bild öffnet der Aufrufer gleich den Status.
 */
@Composable
fun StoryOrPhotoMenu(expanded: Boolean, onDismiss: () -> Unit, onStory: () -> Unit, onPhoto: () -> Unit) {
    MeshDropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text(stringResource(R.string.story_view_status)) }, onClick = { onDismiss(); onStory() })
        DropdownMenuItem(text = { Text(stringResource(R.string.story_view_photo)) }, onClick = { onDismiss(); onPhoto() })
    }
}
