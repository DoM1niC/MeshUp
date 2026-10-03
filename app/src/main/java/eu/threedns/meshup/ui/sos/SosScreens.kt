package eu.threedns.meshup.ui.sos

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Sos
import androidx.compose.material.icons.outlined.Directions
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.SosAlertEntity
import eu.threedns.meshup.data.db.SosResponseEntity
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.location.FixFilter
import eu.threedns.meshup.location.LocationProvider
import eu.threedns.meshup.location.distanceMeters
import eu.threedns.meshup.location.formatDistance
import eu.threedns.meshup.location.toFix
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.sos.SosGeo
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.location.LocationMapPreview
import eu.threedns.meshup.ui.nav.EmergencySettings
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.SosAlert
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Notruf-Rot, in beiden Designs gleich (weiße Schrift darauf gut lesbar). */
internal val SosRed = Color(0xFFD32F2F)
private val SosRedDeep = Color(0xFFB71C1C)

private fun time(t: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT, Locale.getDefault()).format(Date(t))

/** „gerade eben“, „vor 3 Minuten“, „vor 2 Stunden“. */
@Composable
private fun agoText(time: Long, now: Long): String {
    val minutes = ((now - time).coerceAtLeast(0) / 60_000).toInt()
    return when {
        minutes < 1 -> stringResource(R.string.sos_ago_now)
        minutes < 60 -> pluralStringResource(R.plurals.sos_ago_minutes, minutes, minutes)
        else -> (minutes / 60).let { pluralStringResource(R.plurals.sos_ago_hours, it, it) }
    }
}

/** Uhr, die alle 20 s weiterspringt – für „vor … Minuten“. */
@Composable
private fun rememberNow(): Long {
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(20_000)
            value = System.currentTimeMillis()
        }
    }
    return now
}

/** Eigener Gerätestandort (nur zur Anzeige und für Entfernungen), solange der Bildschirm offen ist und es erlaubt ist. */
@Composable
private fun rememberMyLocation(request: LocationProvider.Request, permitted: Boolean): Location? {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var fix by remember { mutableStateOf<Location?>(null) }
    LaunchedEffect(permitted) {
        if (!permitted) return@LaunchedEffect
        val provider = LocationProvider(context)
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val filter = FixFilter()
            provider.locate(request).collect { if (filter.accept(it.toFix())) fix = it }
        }
    }
    return fix
}

// ---------------------------------------------------------------- Auslösen und eigener Notruf

/** Notruf: auslösen (3 Sekunden halten) bzw. den eigenen laufenden Notruf mit Antworten. */
@Composable
fun SosScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    // Erst entscheiden, wenn die Datenbank geantwortet hat – sonst blitzte kurz der Auslöser auf.
    val state by remember { container.sos.observeActiveOwn().map { it to true } }.collectAsStateWithLifecycle(null to false)
    val (active, loaded) = state
    val enabled by remember { container.settings.settings.map { it.sosEnabled } }.collectAsStateWithLifecycle(container.settings.settings.value.sosEnabled)
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.sos_close)) } },
                title = { Text(stringResource(R.string.sos_title)) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                !loaded -> Unit
                active != null -> ActiveSos(active)
                !enabled -> SosDisabled { nav.open(eu.threedns.meshup.ui.nav.EmergencySettings) }
                else -> TriggerSos()
            }
        }
    }
}

/** Die Notruf-Funktion ist aus (Standard): Hinweis mit Weg in die Einstellungen. */
@Composable
private fun SosDisabled(onSettings: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.Sos, null, tint = SosRed, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.sos_disabled_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.sos_disabled_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onSettings) { Text(stringResource(R.string.sos_disabled_action)) }
    }
}

@Composable
private fun TriggerSos() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val provider = remember { LocationProvider(context) }
    var permitted by remember { mutableStateOf(provider.hasPermission()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permitted = provider.hasPermission() }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val fix = rememberMyLocation(LocationProvider.PRECISE, permitted)
    var text by rememberSaveable { mutableStateOf("") }
    var nearby by rememberSaveable { mutableStateOf(settings.sosNearbyDefault) }
    var consent by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val contactKeys = settings.emergencyContacts.toList()
    val contacts by remember(contactKeys) {
        if (contactKeys.isEmpty()) flowOf(emptyList()) else container.repository.contacts(contactKeys)
    }.collectAsStateWithLifecycle(emptyList())
    val usable = contacts.filter { !it.blocked }
    val canSend = usable.isNotEmpty() || nearby

    // Ohne Berechtigung gleich nachfragen: Ein Notruf ohne Standort hilft wenig.
    LaunchedEffect(Unit) {
        if (!permitted) permission.launch(provider.requiredPermissions)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.sos_hold_hint),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        SosHoldButton(enabled = canSend && !sending) {
            sending = true
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            scope.launch {
                val position = fix?.let { Triple(it.latitude, it.longitude, if (it.hasAccuracy()) it.accuracy else 0f) }
                // Läuft im SosManager zu Ende (Notruf senden, Standort-Dienst starten), auch wenn diese Ansicht gleich wechselt.
                container.sos.trigger(text, nearby, position)
                sending = false
            }
        }
        Spacer(Modifier.height(20.dp))
        LocationLine(permitted, provider.isEnabled(), fix) { permission.launch(provider.requiredPermissions) }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.take(eu.threedns.meshup.mesh.protocol.SosBeacon.MAX_TEXT) },
            label = { Text(stringResource(R.string.sos_text_label)) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 4,
        )
        Spacer(Modifier.height(16.dp))
        SosCard {
            if (usable.isEmpty()) {
                Text(stringResource(R.string.sos_no_contacts), style = MaterialTheme.typography.bodyLarge)
            } else {
                Text(
                    stringResource(R.string.sos_recipients, usable.joinToString { it.displayName() }),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            TextButton(onClick = { nav.open(EmergencySettings) }, contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(R.string.sos_choose_contacts))
            }
        }
        Spacer(Modifier.height(12.dp))
        SosCard {
            Row(
                Modifier.clickable { if (nearby) nearby = false else consent = true },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.sos_nearby_switch), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.sos_nearby_switch_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                // Einschalten nur mit ausdrücklicher Zustimmung (Standort an Fremde).
                Switch(checked = nearby, onCheckedChange = { on -> if (on) consent = true else nearby = false })
            }
        }
        if (!canSend) {
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.sos_need_target), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(24.dp))
    }
    if (consent) {
        NearbyConsentDialog(onAgree = { nearby = true; consent = false }, onDismiss = { consent = false })
    }
}

/** Zustimmung, den Notruf auch an Fremde in der Nähe zu senden (mit Standort). */
@Composable
internal fun NearbyConsentDialog(onAgree: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Sos, null, tint = SosRed) },
        title = { Text(stringResource(R.string.sos_consent_title)) },
        text = { Text(stringResource(R.string.sos_consent_text)) },
        confirmButton = { TextButton(onClick = onAgree) { Text(stringResource(R.string.sos_consent_yes)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.sos_cancel)) } },
    )
}

/**
 * Großer roter Knopf: 3 Sekunden halten, ein welliger Ring zeigt den Fortschritt; loslassen vorher bricht ab.
 * Gegen versehentliches Auslösen in der Tasche.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SosHoldButton(enabled: Boolean, onTriggered: () -> Unit) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val progress = remember { Animatable(0f) }
    val description = stringResource(R.string.sos_hold_hint)
    val stroke = with(LocalDensity.current) { remember(this) { Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round) } }
    Box(Modifier.size(220.dp).semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        CircularWavyProgressIndicator(
            progress = { progress.value },
            color = SosRed,
            trackColor = SosRed.copy(alpha = 0.15f),
            stroke = stroke,
            trackStroke = stroke,
            modifier = Modifier.size(220.dp),
        )
        Box(
            Modifier
                .size(176.dp)
                .clip(CircleShape)
                .background(if (enabled) SosRed else MaterialTheme.colorScheme.surfaceVariant)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        awaitFirstDown()
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        val job = scope.launch {
                            progress.snapTo(0f)
                            progress.animateTo(1f, tween(HOLD_MS, easing = LinearEasing))
                            onTriggered()
                        }
                        waitForUpOrCancellation()
                        if (progress.value < 1f) {
                            job.cancel()
                            scope.launch { progress.animateTo(0f, tween(250)) }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(R.string.sos_button),
                    color = if (enabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 52.sp,
                    fontWeight = FontWeight.Black,
                )
                Text(
                    stringResource(R.string.sos_hold),
                    color = if (enabled) Color.White.copy(alpha = 0.9f) else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

private const val HOLD_MS = 3_000

@Composable
private fun LocationLine(permitted: Boolean, enabled: Boolean, fix: Location?, onGrant: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val (icon, text) = when {
            !permitted -> Icons.Outlined.LocationOff to stringResource(R.string.sos_location_missing)
            !enabled -> Icons.Outlined.LocationOff to stringResource(R.string.sos_location_off)
            fix == null -> Icons.Outlined.MyLocation to stringResource(R.string.sos_location_searching)
            else -> Icons.Outlined.MyLocation to stringResource(
                R.string.sos_location_accuracy,
                formatDistance(if (fix.hasAccuracy()) fix.accuracy.toDouble() else 50.0),
            )
        }
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!permitted) TextButton(onClick = onGrant) { Text(stringResource(R.string.sos_location_grant)) }
    }
}

@Composable
private fun SosCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), content = content)
    }
}

/** Der eigene laufende Notruf: wo ich bin, an wen er ging, wer antwortet – und „Notruf beenden“. */
@Composable
private fun ActiveSos(alert: SosAlertEntity) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val now = rememberNow()
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val responses by remember(alert.id) { container.sos.responses(alert.id) }.collectAsStateWithLifecycle(emptyList())
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(SosRed)
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Sos, null, tint = Color.White, modifier = Modifier.size(36.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.sos_active_since, time(alert.receivedAt)),
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.sos_active_info), color = Color.White.copy(alpha = 0.92f), style = MaterialTheme.typography.bodyMedium)
            alert.text?.let {
                Spacer(Modifier.height(8.dp))
                Text("„$it“", color = Color.White, style = MaterialTheme.typography.bodyLarge)
            }
        }
        val lat = alert.latitude
        val lon = alert.longitude
        if (lat != null && lon != null) {
            LocationMapPreview(
                lat,
                lon,
                Modifier.fillMaxWidth().height(200.dp),
                avatarPath = profile.avatarPath,
                avatarName = profile.name,
                colorKey = container.myKey,
                live = true,
            )
            Text(
                stringResource(R.string.sos_alert_located, agoText(alert.locatedAt, now)) +
                    (if (alert.accuracy > 0) " · ±" + formatDistance(alert.accuracy.toDouble()) else ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
        } else {
            Text(
                stringResource(R.string.sos_alert_no_location),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(20.dp),
            )
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            val contacts = settings.emergencyContacts.size
            if (alert.direct && contacts > 0) {
                Text(pluralStringResource(R.plurals.sos_sent_to_contacts, contacts, contacts), style = MaterialTheme.typography.bodyLarge)
            }
            if (alert.nearby) Text(stringResource(R.string.sos_sent_to_nearby), style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.sos_responses), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            if (responses.isEmpty()) {
                Text(stringResource(R.string.sos_no_responses), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            responses.forEach { ResponseRow(it, now) }
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = { confirm = true },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(stringResource(R.string.sos_end), fontSize = 16.sp) }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.sos_end_title)) },
            text = { Text(stringResource(R.string.sos_end_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    scope.launch { container.sos.end() }
                }) { Text(stringResource(R.string.sos_end_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.sos_cancel)) } },
        )
    }
}

@Composable
private fun ResponseRow(r: SosResponseEntity, now: Long) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        val coming = r.kind == Payload.SosReply.COMING
        Icon(
            if (coming) Icons.AutoMirrored.Filled.DirectionsRun else Icons.Filled.Done,
            null,
            tint = if (coming) SosRed else MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                r.name + " " + stringResource(if (coming) R.string.sos_response_kind_coming else R.string.sos_response_kind_seen),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(agoText(r.at, now), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---------------------------------------------------------------- Empfangener Notruf

/** Empfangener Notruf als eigene Seite (aus der App heraus). */
@Composable
fun SosAlertScreen(id: String) {
    val nav = LocalNavigator.current
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.sos_close)) } },
                title = { Text(stringResource(R.string.sos_title)) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            SosAlertContent(id, onClose = { nav.back() }, onOpenChat = { nav.openChat(it) })
        }
    }
}

/**
 * Ein empfangener Notruf: wer, was, wo (Karte mit beiden Standorten, Entfernung und Richtung), seit
 * wann – und „Gesehen“ bzw. „Ich komme“. Beim Öffnen verstummt der Alarm.
 */
@Composable
fun SosAlertContent(id: String, onClose: () -> Unit, onOpenChat: (String) -> Unit) {
    val container = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val now = rememberNow()
    val state by remember(id) { container.sos.observe(id).map { it to true } }.collectAsStateWithLifecycle(null to false)
    val (alert, loaded) = state
    if (!loaded) return
    if (alert == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            TextButton(onClick = onClose) { Text(stringResource(R.string.sos_close)) }
        }
        return
    }
    val contact by remember(alert.senderKey) { container.repository.contact(alert.senderKey) }.collectAsStateWithLifecycle(null)
    val provider = remember { LocationProvider(context) }
    val me = rememberMyLocation(LocationProvider.MAP, provider.hasPermission())
    val ended = alert.endedAt > 0
    val name = contact?.displayName() ?: alert.name
    val lat = alert.latitude
    val lon = alert.longitude

    // Der Alarmton läuft, bis jemand den Bildschirm berührt – das Vollbild erscheint auf dem
    // Sperrbildschirm von selbst, Anzeigen allein heißt nicht „gesehen“.
    val silence: () -> Unit = { scope.launch { container.sos.markSeen(id) } }
    Column(
        Modifier
            .fillMaxSize()
            .pointerInput(id) {
                awaitEachGesture {
                    awaitPointerEvent(PointerEventPass.Initial)
                    silence()
                }
            }
            .verticalScroll(rememberScrollState()),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(if (ended) MaterialTheme.colorScheme.surfaceVariant else SosRed)
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            val onHeader = if (ended) MaterialTheme.colorScheme.onSurfaceVariant else Color.White
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(contact?.avatarPath, 52.dp, name = name, colorKey = alert.senderKey)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(if (ended) R.string.sos_alert_ended else R.string.sos_title).uppercase(),
                        color = onHeader.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        stringResource(R.string.sos_alert_from, name),
                        color = onHeader,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            val source = when {
                alert.direct -> stringResource(R.string.sos_source_contact)
                alert.hops > 0 -> pluralStringResource(R.plurals.sos_source_hops, alert.hops, alert.hops)
                else -> stringResource(R.string.sos_source_nearby)
            }
            Text(
                (if (ended) stringResource(R.string.sos_alert_ended_at, time(alert.endedAt)) else stringResource(R.string.sos_alert_since, time(alert.receivedAt))) +
                    " · " + source,
                color = onHeader.copy(alpha = 0.92f),
                style = MaterialTheme.typography.bodyMedium,
            )
            alert.text?.let {
                Spacer(Modifier.height(10.dp))
                Text("„$it“", color = onHeader, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            }
        }
        if (lat != null && lon != null) {
            // Kartenausschnitt mit Profilbild-Nadel (wie in der Standort-Blase); Antippen öffnet die Navigation.
            // Bewusst kein interaktives MapView in der scrollenden Seite: Es zöge Gesten an sich und zeichnete über den Rand.
            LocationMapPreview(
                lat,
                lon,
                Modifier
                    .fillMaxWidth()
                    .height(240.dp)
                    .clickable { openNavigation(context, lat, lon, name) },
                zoom = 16,
                avatarPath = contact?.avatarPath,
                avatarName = name,
                colorKey = alert.senderKey,
                live = !ended,
                faded = ended,
            )
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                me?.let { mine ->
                    val distance = formatDistance(distanceMeters(mine.latitude, mine.longitude, lat, lon))
                    val dir = DIRECTIONS[SosGeo.compass(SosGeo.bearing(mine.latitude, mine.longitude, lat, lon))]
                    Text(stringResource(R.string.sos_alert_distance_dir, distance, stringResource(dir)), style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    stringResource(R.string.sos_alert_located, agoText(alert.locatedAt, now)) +
                        (if (alert.accuracy > 0) " · ±" + formatDistance(alert.accuracy.toDouble()) else ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Text(
                stringResource(R.string.sos_alert_no_location),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(20.dp),
            )
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            if (!ended) {
                when (alert.response) {
                    Payload.SosReply.COMING -> Text(stringResource(R.string.sos_you_coming), color = SosRedDeep, fontWeight = FontWeight.Medium)
                    Payload.SosReply.SEEN -> Text(stringResource(R.string.sos_you_seen), color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = { scope.launch { container.sos.respond(alert.id, Payload.SosReply.SEEN) } },
                        enabled = alert.response == 0,
                        modifier = Modifier.weight(1f).height(52.dp),
                    ) {
                        Icon(Icons.Filled.Done, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.sos_action_seen))
                    }
                    Button(
                        onClick = { scope.launch { container.sos.respond(alert.id, Payload.SosReply.COMING) } },
                        enabled = alert.response < Payload.SosReply.COMING,
                        colors = ButtonDefaults.buttonColors(containerColor = SosRed, contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(52.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.DirectionsRun, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.sos_action_coming))
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (lat != null && lon != null) {
                    TextButton(onClick = { openNavigation(context, lat, lon, name) }) {
                        Icon(Icons.Outlined.Directions, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.sos_navigate))
                    }
                }
                if (contact != null) {
                    TextButton(onClick = { onOpenChat(alert.senderKey) }) {
                        Icon(Icons.AutoMirrored.Outlined.Chat, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.sos_open_chat))
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onClose) { Text(stringResource(R.string.sos_close)) }
            }
            Spacer(Modifier.navigationBarsPadding().height(16.dp))
        }
    }
}

private val DIRECTIONS = intArrayOf(
    R.string.sos_dir_n, R.string.sos_dir_ne, R.string.sos_dir_e, R.string.sos_dir_se,
    R.string.sos_dir_s, R.string.sos_dir_sw, R.string.sos_dir_w, R.string.sos_dir_nw,
)

/** Navigation in einer Karten-App (geo:-Link, ohne Google-Dienste). */
private fun openNavigation(context: Context, lat: Double, lon: Double, name: String) {
    val uri = Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(name)})")
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

// ---------------------------------------------------------------- Startseite

/** Oben auf der Startseite: laufende Notrufe anderer, unübersehbar – Antippen öffnet sie. */
@Composable
fun SosAlertsBanner() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val now = rememberNow()
    val alerts by remember { container.sos.incoming() }.collectAsStateWithLifecycle(emptyList())
    alerts.filter { it.endedAt == 0L }.take(3).forEach { a ->
        Row(
            Modifier
                .fillMaxWidth()
                .background(SosRed)
                .clickable { nav.open(SosAlert(a.id)) }
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Sos, null, tint = Color.White, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.sos_notif_title, a.name),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    a.text ?: agoText(a.receivedAt, now),
                    color = Color.White.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = { nav.open(SosAlert(a.id)) }) { Text(stringResource(R.string.sos_view), color = Color.White) }
        }
    }
}

// ---------------------------------------------------------------- Einstellungen

/** Notfallkontakte wählen, Notrufe aus der Nähe anzeigen/weiterreichen, Vorauswahl, Alarmton. */
@Composable
fun EmergencySettingsScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val contacts by remember { container.repository.savedContacts() }.collectAsStateWithLifecycle(emptyList())
    val activeOwn by remember { container.sos.observeActiveOwn() }.collectAsStateWithLifecycle(null)
    var consent by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.sos_close)) } },
                title = { Text(stringResource(R.string.sos_settings)) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            SettingsSwitch(stringResource(R.string.sos_enable_title), stringResource(R.string.sos_enable_desc), settings.sosEnabled) { on ->
                // Ein laufender eigener Notruf lässt sich nicht einfach abschalten – erst beenden.
                if (on || activeOwn == null) scope.launch { container.settings.setSosEnabled(on) }
            }
            if (settings.sosEnabled) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            SettingsHeader(stringResource(R.string.sos_settings_contacts))
            Text(
                stringResource(R.string.sos_settings_contacts_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            if (contacts.isEmpty()) {
                Text(stringResource(R.string.sos_settings_no_contacts), modifier = Modifier.padding(20.dp))
            }
            contacts.filter { !it.blocked }.forEach { c ->
                val checked = c.key in settings.emergencyContacts
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { scope.launch { container.settings.setEmergencyContact(c.key, !checked) } }
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(c.avatarPath, 40.dp, name = c.displayName(), colorKey = c.key)
                    Spacer(Modifier.width(16.dp))
                    Text(c.displayName(), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Checkbox(checked = checked, onCheckedChange = { on -> scope.launch { container.settings.setEmergencyContact(c.key, on) } })
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            SettingsHeader(stringResource(R.string.sos_settings_nearby))
            SettingsSwitch(stringResource(R.string.sos_settings_receive), stringResource(R.string.sos_settings_receive_desc), settings.sosReceiveNearby) {
                scope.launch { container.settings.setSosReceiveNearby(it) }
            }
            SettingsSwitch(stringResource(R.string.sos_settings_relay), stringResource(R.string.sos_settings_relay_desc), settings.sosRelay) {
                scope.launch { container.settings.setSosRelay(it) }
            }
            SettingsSwitch(stringResource(R.string.sos_settings_default_nearby), stringResource(R.string.sos_settings_default_nearby_desc), settings.sosNearbyDefault) { on ->
                if (on) consent = true else scope.launch { container.settings.setSosNearbyDefault(false) }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            .putExtra(Settings.EXTRA_CHANNEL_ID, Notifier.CHANNEL_SOS)
                        runCatching { context.startActivity(intent) }
                    }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.NotificationsActive, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(28.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.sos_settings_sound), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.sos_settings_sound_desc), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            SettingsHeader(stringResource(R.string.sos_settings_privacy))
            Text(
                stringResource(R.string.sos_settings_privacy_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (consent) {
        NearbyConsentDialog(
            onAgree = {
                consent = false
                scope.launch { container.settings.setSosNearbyDefault(true) }
            },
            onDismiss = { consent = false },
        )
    }
}

@Composable
private fun SettingsHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun SettingsSwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
