package eu.threedns.meshup.ui.discovery

import android.Manifest
import android.content.Context
import android.telephony.PhoneNumberUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.discovery.DiscoveryIds
import eu.threedns.meshup.discovery.PhoneInfo
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch

/**
 * Nummer und E-Mail verknüpfen – in der Einrichtung und in den Einstellungen, solange noch nichts
 * verknüpft ist. Die Nummer kommt auf Wunsch von der SIM (Android fragt nach der Berechtigung),
 * sonst von Hand. [onDone] nach dem Speichern, [onSkip] (falls angeboten) für „Überspringen“.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LinkForm(onDone: () -> Unit, modifier: Modifier = Modifier, onSkip: (() -> Unit)? = null) {
    val container = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var phone by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var simHint by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var mismatch by remember { mutableStateOf<Pair<String, String>?>(null) }
    val simReady = remember { PhoneInfo.simReady(context) }
    val readSim = rememberSimNumberReader { number ->
        if (number != null) phone = formatPhone(context, number)
        simHint = number == null
    }
    // Schon erlaubt (z. B. früher einmal): gleich vorausfüllen.
    LaunchedEffect(Unit) {
        if (phone.isEmpty() && PhoneInfo.canReadNumber(context)) PhoneInfo.simNumber(context)?.let { phone = formatPhone(context, it) }
    }
    val normalizedPhone = phone.takeIf { it.isNotBlank() }?.let { PhoneInfo.normalize(context, it) }
    val normalizedEmail = email.takeIf { it.isNotBlank() }?.let { DiscoveryIds.normalizeEmail(it) }
    val phoneError = phone.isNotBlank() && normalizedPhone == null
    val emailError = email.isNotBlank() && normalizedEmail == null
    val canSave = !saving && !phoneError && !emailError && (normalizedPhone != null || normalizedEmail != null)

    fun save(confirmed: Boolean) {
        val p = normalizedPhone
        if (!confirmed && p != null) {
            simMismatch(context, p)?.let { sim ->
                mismatch = sim to p
                return
            }
        }
        saving = true
        scope.launch {
            container.discovery.link(p, normalizedEmail)
            saving = false
            onDone()
        }
    }

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        DiscoveryBadge(Icons.Outlined.PhoneAndroid, size = 72.dp)
        Spacer(Modifier.height(20.dp))
        Text(
            stringResource(R.string.discovery_ask_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MeshTheme.chat.title,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.discovery_ask_text),
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = phone,
            onValueChange = {
                phone = it.take(32)
                simHint = false
            },
            label = { Text(stringResource(R.string.discovery_phone)) },
            placeholder = { Text(stringResource(R.string.discovery_phone_placeholder)) },
            leadingIcon = { Icon(Icons.Outlined.Phone, null) },
            isError = phoneError,
            supportingText = when {
                phoneError -> ({ Text(stringResource(R.string.discovery_phone_invalid)) })
                simHint -> ({ Text(stringResource(R.string.discovery_phone_unreadable)) })
                else -> null
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        if (simReady) {
            SimButton(readSim, Modifier.align(Alignment.Start))
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = email,
            onValueChange = { email = it.take(254) },
            label = { Text(stringResource(R.string.discovery_email_optional)) },
            leadingIcon = { Icon(Icons.Outlined.AlternateEmail, null) },
            isError = emailError,
            supportingText = if (emailError) ({ Text(stringResource(R.string.discovery_email_invalid)) }) else null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        PrivacyNote(stringResource(R.string.discovery_note))
        Spacer(Modifier.height(24.dp))
        AnimatedVisibility(saving) {
            Row(Modifier.padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                LoadingIndicator(Modifier.size(32.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.discovery_working), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Button(
            enabled = canSave,
            onClick = { save(confirmed = false) },
            shapes = ButtonDefaults.shapes(),
            colors = ButtonDefaults.buttonColors(containerColor = MeshTheme.chat.fab, contentColor = MeshTheme.chat.onFab),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.discovery_ask_link), fontSize = 16.sp) }
        if (onSkip != null) {
            TextButton(onClick = onSkip, enabled = !saving, modifier = Modifier.padding(top = 4.dp)) {
                Text(stringResource(R.string.discovery_ask_skip))
            }
        }
    }

    mismatch?.let { (sim, entered) ->
        SimMismatchDialog(
            sim = formatPhone(context, sim),
            entered = formatPhone(context, entered),
            onConfirm = {
                mismatch = null
                save(confirmed = true)
            },
            onDismiss = { mismatch = null },
        )
    }
}

/**
 * „Nummer von der SIM übernehmen“; solange die Berechtigung fehlt, mit dem Hinweis, dass Android
 * dafür nach „Telefon“ fragt (klingt nach mehr, als MeshUp damit tut).
 */
@Composable
internal fun SimButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(modifier) {
        TextButton(onClick = onClick) {
            Icon(Icons.Outlined.SimCard, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.discovery_phone_from_sim))
        }
        if (!PhoneInfo.canReadNumber(context)) {
            Text(
                stringResource(R.string.discovery_phone_permission_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
            )
        }
    }
}

/** Nummer im Fließtext: geschützte Leer- und Bindestriche, damit sie nicht umbricht. */
internal fun String.unbroken(): String = replace(' ', ' ').replace('-', '‑')

/** Hinweis mit Schloss, klein und gedämpft. */
@Composable
internal fun PrivacyNote(text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth()) {
        Icon(Icons.Outlined.Lock, null, Modifier.padding(top = 2.dp).size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Symbol in einer Keks-Form (M3 Expressive) wie bei der Update-Karte. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun DiscoveryBadge(icon: ImageVector, size: androidx.compose.ui.unit.Dp = 44.dp) {
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(size)
                .clip(MaterialShapes.Cookie9Sided.toShape())
                .background(MaterialTheme.colorScheme.primary),
        )
        Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(size * 0.55f))
    }
}

/**
 * Liest die Nummer der SIM – fragt vorher nach READ_PHONE_NUMBERS, falls nötig. [onResult] bekommt die
 * Nummer in E.164 oder null (abgelehnt oder vom Anbieter nicht hinterlegt).
 */
@Composable
internal fun rememberSimNumberReader(onResult: (String?) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        onResult(if (granted) PhoneInfo.simNumber(context) else null)
    }
    return {
        if (PhoneInfo.canReadNumber(context)) onResult(PhoneInfo.simNumber(context)) else launcher.launch(Manifest.permission.READ_PHONE_NUMBERS)
    }
}

/**
 * Lokale Plausibilitätsprüfung: Nummer der SIM, wenn sie lesbar ist und nicht [entered] (E.164) ist.
 * Fragt nicht nach einer Berechtigung – ohne sie gibt es eben keine Prüfung.
 */
internal fun simMismatch(context: Context, entered: String): String? =
    if (PhoneInfo.canReadNumber(context)) PhoneInfo.simNumber(context)?.takeIf { it != entered } else null

@Composable
internal fun SimMismatchDialog(sim: String, entered: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.SimCard, null) },
        title = { Text(stringResource(R.string.discovery_sim_mismatch_title)) },
        text = { Text(stringResource(R.string.discovery_sim_mismatch_text, sim.unbroken(), entered.unbroken())) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.discovery_sim_mismatch_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.discovery_cancel)) } },
    )
}

/** E.164 lesbar: „+1 555-521-5604“; Android formatiert nach den Regeln des Landes. */
internal fun formatPhone(context: Context, e164: String): String =
    runCatching { PhoneNumberUtils.formatNumber(e164, PhoneInfo.countryIso(context)?.uppercase() ?: "US") }.getOrNull()
        ?.takeIf { it.isNotBlank() } ?: e164
