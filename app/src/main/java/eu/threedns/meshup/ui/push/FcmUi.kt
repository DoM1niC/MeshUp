package eu.threedns.meshup.ui.push

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.discovery.DiscoveryBadge
import eu.threedns.meshup.ui.discovery.PrivacyNote
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Firebase Cloud Messaging als Ausweg zum Wecken, wenn keine UnifiedPush-App (ntfy) installiert ist:
 * die Frage in der Einrichtung, der einmalige Hinweis in der Chatliste für bestehende Nutzer und der
 * Schalter in den Einstellungen. Alles nur, wenn FCM hier verfügbar ist – eingerichtet (google-services.json)
 * und mit Google-Play-Diensten bzw. microG. Ohne Google-Dienste fragt MeshUp gar nicht erst.
 */

/**
 * Zuletzt gesehene Antworten der langsamen Abfragen (PackageManager, Einstellungen von UnifiedPush) – als Startwert, bis die
 * nächste Abfrage im Hintergrund fertig ist. So springt die Anzeige beim Wiederkommen nicht.
 */
private object PushUiCache {
    @Volatile var fcmAvailable: Boolean? = null

    @Volatile var current: DistributorInfo? = null
}

/** Ein UnifiedPush-Verteiler (etwa ntfy): Paketname und Name der App. */
data class DistributorInfo(val pkg: String, val label: String)

/**
 * FCM verfügbar (eingerichtet, Google-Play-Dienste bzw. microG)? Im Hintergrund geprüft – die Abfrage beim PackageManager
 * gehört nicht in die Zusammensetzung (wie früher der Klingelton-Hänger). Bis dahin der letzte bekannte Stand bzw. false.
 */
@Composable
fun rememberFcmAvailable(): Boolean {
    val push = LocalContainer.current.push
    return produceState(PushUiCache.fcmAvailable ?: false, push) {
        value = withContext(Dispatchers.IO) { push.fcmAvailable() }.also { PushUiCache.fcmAvailable = it }
    }.value
}

/** Gerade genutzter Verteiler samt Namen; neu gelesen, wenn sich [key] ändert (etwa der Stand von Push). null = keiner bzw. noch unbekannt. */
@Composable
fun rememberCurrentDistributor(key: Any?): DistributorInfo? {
    val push = LocalContainer.current.push
    return produceState(PushUiCache.current, push, key) {
        value = withContext(Dispatchers.IO) { push.currentDistributor()?.let { DistributorInfo(it, push.distributorLabel(it)) } }
            .also { PushUiCache.current = it }
    }.value
}

/** Installierte Verteiler samt Namen für die Auswahl; null, solange sie im Hintergrund gelesen werden. */
@Composable
fun rememberDistributors(): List<DistributorInfo>? {
    val push = LocalContainer.current.push
    return produceState<List<DistributorInfo>?>(null, push) {
        value = withContext(Dispatchers.IO) { push.distributors().map { DistributorInfo(it, push.distributorLabel(it)) } }
    }.value
}

/**
 * Schritt der Einrichtung: FCM nutzen? Vorausgewählt „an“, wenn kein ntfy-Verteiler installiert ist.
 * Die Antwort zählt als gefragt; Firebase startet erst, wenn die Einrichtung fertig ist (PushManager.sync).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FcmConsentStep(onNext: () -> Unit) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val ntfyInstalled = remember { container.push.distributors().isNotEmpty() }
    var use by rememberSaveable { mutableStateOf(!ntfyInstalled) }
    var saving by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DiscoveryBadge(Icons.Outlined.NotificationsActive, size = 72.dp)
        Spacer(Modifier.height(20.dp))
        Text(
            stringResource(R.string.push_fcm_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MeshTheme.chat.title,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.push_fcm_text), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (ntfyInstalled) {
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.push_fcm_ntfy_installed), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(24.dp))
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier
                    .clickable { use = !use }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.CloudSync, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.push_fcm_switch), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.push_fcm_switch_summary), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = use, onCheckedChange = { use = it })
            }
        }
        Spacer(Modifier.height(16.dp))
        PrivacyNote(stringResource(R.string.push_fcm_privacy))
        Spacer(Modifier.height(24.dp))
        Button(
            enabled = !saving,
            onClick = {
                saving = true
                scope.launch {
                    container.settings.setFcmEnabled(use)
                    onNext()
                }
            },
            shapes = ButtonDefaults.shapes(),
            colors = ButtonDefaults.buttonColors(containerColor = MeshTheme.chat.fab, contentColor = MeshTheme.chat.onFab),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.push_fcm_next), fontSize = 16.sp) }
    }
}

/**
 * Einmaliger Hinweis oben in der Chatliste für alle, die die Einrichtung schon hinter sich haben: FCM
 * verfügbar, kein ntfy installiert, Push an (mit oder ohne „Dauerhaft verbunden“ – ohne weckt sonst
 * gar nichts), noch nicht gefragt. Beide Knöpfe beantworten die Frage (der Schalter in den Einstellungen bleibt).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FcmCard(modifier: Modifier = Modifier) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    // Erst die billigen Bedingungen aus den Einstellungen; nur wenn die passen, im Hintergrund nach Play-Diensten und
    // Verteilern fragen (PackageManager) – nicht beim Start der Chatliste im Hauptthread.
    val asking = settings.onboarded && !settings.fcmAsked && !settings.fcmEnabled && settings.pushEnabled
    val available by produceState(false, asking) {
        if (asking) value = withContext(Dispatchers.IO) { container.push.fcmAvailable() && container.push.distributors().isEmpty() }
    }
    val show = asking && available
    AnimatedVisibility(show, modifier, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)
                .fillMaxWidth(),
        ) {
            Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 16.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DiscoveryBadge(Icons.Outlined.NotificationsActive)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f).padding(end = 4.dp)) {
                        Text(stringResource(R.string.push_fcm_card_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                        Text(stringResource(R.string.push_fcm_card_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { scope.launch { container.settings.setFcmAsked() } }) {
                        Text(stringResource(R.string.push_fcm_card_later))
                    }
                    Button(
                        onClick = { scope.launch { container.settings.setFcmEnabled(true) } },
                        shapes = ButtonDefaults.shapes(),
                    ) { Text(stringResource(R.string.push_fcm_card_enable)) }
                }
            }
        }
    }
}

/**
 * Schalter „Über Google wecken (FCM)“ in den Einstellungen unter Push. Ohne Einrichtung in diesem Build gar
 * nicht da; ohne Play-Dienste ausgegraut mit Hinweis. Ausschalten widerruft: Token löschen, Adresse
 * zurückziehen, Profil neu verteilen (PushManager.sync).
 */
@Composable
fun FcmSwitchRow() {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    if (!container.push.fcmConfigured()) return
    val available = rememberFcmAvailable()
    val state by container.push.state.collectAsStateWithLifecycle()
    val summary = when {
        !available -> stringResource(R.string.push_settings_fcm_unavailable)
        settings.fcmEnabled && state.via == eu.threedns.meshup.push.PushRoute.Via.UNIFIED_PUSH -> stringResource(R.string.push_settings_fcm_standby)
        else -> stringResource(R.string.push_settings_fcm_summary)
    }
    val checked = available && settings.fcmEnabled
    eu.threedns.meshup.ui.components.SettingsSwitch(
        stringResource(R.string.push_settings_fcm),
        summary,
        checked,
        icon = Icons.Outlined.CloudSync,
        enabled = available,
    ) { on -> scope.launch { container.settings.setFcmEnabled(on) } }
}
