package eu.threedns.meshup.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R

/**
 * Suchfeld „Mitglieder suchen“ über der Mitgliederliste einer Gruppeninfo (ab util.MemberSearch.MIN_MEMBERS Mitgliedern,
 * MeshUp- und Netz-Gruppen): filtert live beim Tippen, das Kreuz leert es.
 */
@Composable
fun MemberSearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = query,
        onValueChange = { onQueryChange(it.filterNot { c -> c == '\n' }.take(MAX_QUERY)) },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = if (query.isNotEmpty()) {
            { IconButton(onClick = { onQueryChange("") }) { Icon(Icons.Filled.Close, stringResource(R.string.chat_cancel)) } }
        } else {
            null
        },
        placeholder = { Text(stringResource(R.string.member_search_hint)) },
        singleLine = true,
        shape = RoundedCornerShape(24.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        textStyle = MaterialTheme.typography.bodyLarge,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

/** „Keine Mitglieder gefunden“ unter einem Suchfeld ohne Treffer. */
@Composable
fun MemberSearchEmpty(modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.member_search_none),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
    )
}

private const val MAX_QUERY = 64
