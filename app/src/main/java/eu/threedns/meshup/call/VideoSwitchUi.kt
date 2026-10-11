package eu.threedns.meshup.call

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts

/*
 * Im laufenden Sprachanruf zu Video wechseln – die Teile der Anrufansicht ([CallUpgrade], CallManager.requestVideo): der
 * Knopf „Video“, die Anfrage beim Angefragten („Wechseln“ / „Ablehnen“) und „Warte auf …“ mit „Abbrechen“ beim Anfragenden.
 */

/**
 * „Video“ im Sprachanruf: im 1:1-Anruf die Anfrage zum Wechsel, im Gruppenanruf die Kamera einschalten (macht ohne Rückfrage
 * einen Gruppen-Videoanruf). Geht es gerade nicht – älteres MeshUp beim Gegenüber, Netz ohne Video, Bluetooth, zu viele
 * Teilnehmer –, ist der Knopf ausgegraut und sagt beim Antippen, warum.
 */
@Composable
internal fun VideoSwitchButton(s: CallState, modifier: Modifier = Modifier) {
    val option = CallUpgrade.option(s)
    // Fragt das Gegenüber gerade selbst, nimmt „Video“ an (wie „Wechseln“ in der Karte).
    if (!CallUpgrade.available(option) && option != VideoSwitch.ANSWER) {
        VideoUnavailableButton(modifier, hint = CallUpgrade.hint(s, option, AppTexts))
        return
    }
    val actions = LocalCallActions.current
    CallButton(
        icon = Icons.Filled.Videocam,
        label = stringResource(R.string.video_action),
        description = stringResource(if (option == VideoSwitch.CAMERA) R.string.video_camera_on else R.string.call_video_switch_accept_desc),
        enabled = s.phase != CallPhase.ENDED,
        modifier = modifier,
        onClick = if (option == VideoSwitch.ANSWER) ({ actions.answerVideo(true) }) else actions.video,
    )
}

/**
 * Beim Angefragten: „<Name> möchte zu einem Videoanruf wechseln“ mit „Ablehnen“ und „Wechseln“ – als Karte über der
 * Anrufansicht (die Knöpfe darunter bleiben bedienbar). Aus der Leiste oben in der App geht es ebenso (OngoingCallBar).
 */
@Composable
internal fun VideoRequestCard(s: CallState, modifier: Modifier = Modifier) {
    val actions = LocalCallActions.current
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .padding(horizontal = 24.dp)
            .widthIn(max = 420.dp),
        shape = RoundedCornerShape(28.dp),
        color = scheme.surfaceContainerHighest,
        shadowElevation = 12.dp,
    ) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Filled.Videocam,
                null,
                tint = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(CallColors.accept)
                    .padding(10.dp)
                    .size(24.dp),
            )
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.call_video_switch_incoming, s.name.ifBlank { "…" }),
                color = scheme.onSurface,
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                OutlinedButton(onClick = { actions.answerVideo(false) }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.call_video_switch_decline), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(
                    onClick = { actions.answerVideo(true) },
                    colors = ButtonDefaults.buttonColors(containerColor = CallColors.accept, contentColor = Color.White),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.call_video_switch_accept), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Beim Anfragenden über der eigenen Vorschau: „Warte auf <Name> …“ mit „Abbrechen“ (es bleibt beim Ton). */
@Composable
internal fun VideoRequestWaiting(s: CallState, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(24.dp))
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.call_video_switch_waiting, s.name.ifBlank { "…" }),
            color = Color.White,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        TextButton(onClick = onCancel) { Text(stringResource(R.string.call_video_switch_cancel), color = Color.White, fontWeight = FontWeight.Medium) }
    }
}
