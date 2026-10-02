package eu.threedns.meshup.call

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioRoute
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.theme.MeshUpTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.ui.components.MeshDropdownMenu

/** Anrufbildschirm — auch über dem Sperrbildschirm. */
class CallActivity : ComponentActivity() {
    private val calls by lazy { (application as MeshUpApp).container.calls }
    private var answerAfterPermission = false

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            CallService.start(this)
            if (answerAfterPermission) calls.accept()
        } else {
            calls.hangUp()
        }
        answerAfterPermission = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        if (calls.state.value == null) {
            finish()
            return
        }
        handle(intent)
        setContent {
            val prefs = (application as eu.threedns.meshup.MeshUpApp).container.settings.settings.value
            MeshUpTheme(forceDark = true, accent = prefs.accentColor, dynamic = prefs.dynamicColor) {
                CallScreen(
                    manager = calls,
                    onAccept = { answer() },
                )
            }
        }
        lifecycleScope.launch {
            calls.state.collect { if (it == null) finish() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val state = calls.state.value ?: return
        if (intent?.action == ACTION_ANSWER) {
            answer()
        } else if (state.outgoing && !hasMic()) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun answer() {
        if (hasMic()) {
            calls.accept()
        } else {
            answerAfterPermission = true
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    companion object {
        const val ACTION_ANSWER = "eu.threedns.meshup.ANSWER"

        fun intent(context: Context, action: String?): Intent =
            Intent(context, CallActivity::class.java)
                .setAction(action ?: Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}

@Composable
private fun CallScreen(manager: CallManager, onAccept: () -> Unit) {
    val state by manager.state.collectAsStateWithLifecycle()
    val s = state ?: return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.connectedAt) {
        while (s.connectedAt != null) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    val status = when (s.phase) {
        CallPhase.CALLING -> stringResource(R.string.call_connecting)
        CallPhase.RINGING -> stringResource(R.string.call_ringing)
        CallPhase.INCOMING -> stringResource(R.string.call_incoming_voice)
        CallPhase.CONNECTED -> Format.duration(((now - (s.connectedAt ?: now))).toInt())
        CallPhase.RECONNECTING -> stringResource(R.string.call_reconnecting)
        CallPhase.ENDED -> s.endReason ?: stringResource(R.string.call_ended)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(MeshTheme.accent.a800, Color(0xFF0B141A), Color(0xFF0B141A)))),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lock, null, Modifier.size(14.dp), tint = Color(0xFF8696A0))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.call_e2e_encrypted), color = Color(0xFF8696A0), fontSize = 13.sp)
            }
            Spacer(Modifier.height(24.dp))
            Text(s.name.ifBlank { "…" }, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(status, color = Color(0xFFD1D7DB), fontSize = 17.sp)
            s.transport?.let {
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.call_via, it.label), color = Color(0xFF8696A0), fontSize = 13.sp)
            }
            Spacer(Modifier.weight(1f))
            PulsingAvatar(
                s.avatarPath,
                name = s.name,
                colorKey = s.peerKey,
                pulse = s.phase == CallPhase.INCOMING || s.phase == CallPhase.RINGING || s.phase == CallPhase.CALLING,
            )
            Spacer(Modifier.weight(1f))

            if (s.phase == CallPhase.INCOMING) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    BigButton(Icons.Filled.CallEnd, stringResource(R.string.call_decline), Color(0xFFEA0038)) { manager.decline() }
                    BigButton(Icons.Filled.Call, stringResource(R.string.call_accept), Color(0xFF25D366), onClick = onAccept)
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(32.dp))
                        .background(Color(0xFF1F2C34))
                        .padding(vertical = 16.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RouteButton(s, manager)
                    ToggleButton(
                        icon = if (s.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                        label = stringResource(if (s.muted) R.string.call_muted else R.string.call_microphone),
                        active = s.muted,
                    ) { manager.toggleMute() }
                    Box(
                        Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFEA0038))
                            .clickable(enabled = s.phase != CallPhase.ENDED) { manager.hangUp() },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.CallEnd, stringResource(R.string.call_hang_up), tint = Color.White, modifier = Modifier.size(30.dp)) }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Profilbild; solange es klingelt, pulsiert ein Ring in 3DNS-Blau darum – im Gespräch nicht mehr. */
@Composable
private fun PulsingAvatar(path: String?, name: String, colorKey: String, pulse: Boolean) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(200.dp)) {
        if (pulse) {
            val transition = rememberInfiniteTransition(label = "pulse")
            val scale by transition.animateFloat(1f, 1.12f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "s")
            Box(
                Modifier
                    .size(200.dp)
                    .scale(scale)
                    .clip(CircleShape)
                    .background(MeshTheme.accent.a300.copy(alpha = 0.16f)),
            )
        }
        Avatar(path, 160.dp, name = name, colorKey = colorKey)
    }
}

@Composable
private fun BigButton(icon: ImageVector, label: String, color: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(color)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, label, tint = Color.White, modifier = Modifier.size(34.dp)) }
        Spacer(Modifier.height(8.dp))
        Text(label, color = Color.White)
    }
}

@Composable
private fun ToggleButton(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(if (active) Color.White else Color(0xFF2A3942))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, label, tint = if (active) Color(0xFF0B141A) else Color.White) }
        Spacer(Modifier.height(4.dp))
        Text(label, color = Color(0xFFD1D7DB), fontSize = 12.sp)
    }
}

/**
 * Lautsprecher-Knopf. Mit Bluetooth- oder Kabel-Headset öffnet er eine Auswahl
 * wie bei WhatsApp; sonst schaltet er zwischen Hörmuschel und Lautsprecher um.
 */
@Composable
private fun RouteButton(s: CallState, manager: CallManager) {
    var menu by remember { mutableStateOf(false) }
    val extended = s.routes.any { it.route == AudioRoute.BLUETOOTH || it.route == AudioRoute.WIRED }
    Box {
        ToggleButton(
            icon = routeIcon(s.route),
            label = s.routes.firstOrNull { it.route == s.route }?.label ?: stringResource(R.string.call_audio),
            active = s.route == AudioRoute.SPEAKER,
        ) { if (extended) menu = true else manager.toggleSpeaker() }
        MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            s.routes.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    leadingIcon = { Icon(routeIcon(option.route), null) },
                    trailingIcon = { if (option.route == s.route) Icon(Icons.Filled.Check, null) },
                    onClick = {
                        menu = false
                        manager.selectRoute(option.route)
                    },
                )
            }
        }
    }
}

private fun routeIcon(route: AudioRoute): ImageVector = when (route) {
    AudioRoute.EARPIECE -> Icons.Filled.PhoneInTalk
    AudioRoute.SPEAKER -> Icons.AutoMirrored.Filled.VolumeUp
    AudioRoute.BLUETOOTH -> Icons.Filled.Bluetooth
    AudioRoute.WIRED -> Icons.Filled.Headphones
}
