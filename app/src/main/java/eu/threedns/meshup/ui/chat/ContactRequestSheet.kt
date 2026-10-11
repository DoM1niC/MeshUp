package eu.threedns.meshup.ui.chat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.MemberSheet
import eu.threedns.meshup.ui.components.MemberSheetAction

/**
 * Mitglied einer MeshUp-Gruppe angetippt (Erwähnung, Bild am Absender), das kein gespeicherter Kontakt ist
 * (data.ContactRequests): Profilbild, Name wie in der Gruppe, „Nicht in deinen Kontakten“ und darunter „Kontaktanfrage senden“
 * ([onRequest]), „Nachricht schreiben“ ([onMessage]) und „Kontakt-Info“ ([onInfo]) – als Bottom Sheet wie die Aktionen an
 * einem Mitglied in der Gruppeninfo ([MemberSheet]: Eine Aktion schließt das Blatt erst und läuft danach).
 */
@Composable
fun ContactRequestSheet(
    name: String,
    picture: String?,
    colorKey: String,
    onRequest: () -> Unit,
    onMessage: () -> Unit,
    onInfo: () -> Unit,
    onDismiss: () -> Unit,
) {
    MemberSheet(
        name = name,
        subtitle = stringResource(R.string.chat_not_in_contacts),
        picture = picture,
        colorKey = colorKey,
        actions = listOf(
            MemberSheetAction(stringResource(R.string.chat_contact_request_send), Icons.Outlined.PersonAdd, onClick = onRequest),
            MemberSheetAction(stringResource(R.string.chat_contact_request_message), Icons.AutoMirrored.Outlined.Chat, onClick = onMessage),
            MemberSheetAction(stringResource(R.string.chat_contact_request_info), Icons.Outlined.Info, onClick = onInfo),
        ),
        onDismiss = onDismiss,
    )
}
