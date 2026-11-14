package eu.threedns.meshup.call

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.ui.theme.MeshUpTheme
import kotlinx.coroutines.launch

/** Anrufbildschirm — auch über dem Sperrbildschirm. */
class CallActivity : ComponentActivity() {
    private val calls by lazy { (application as MeshUpApp).container.calls }
    private var answerAfterPermission = false

    /** Nach der Mikrofon-Abfrage den Anruf vom Computer aufs Handy holen. */
    private var takeAfterPermission = false

    /** Für die Oberfläche: Kamera erlaubt? Ändert sich nach der Abfrage, ohne dass sich der Anruf ändert. */
    private var cameraGranted by mutableStateOf(false)

    /** Gruppenanruf: „Einladen“ geöffnet. */
    private var inviting by mutableStateOf(false)

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            CallService.start(this)
            // Lief das Gespräch schon (ohne Mikrofon), beginnt die Aufnahme jetzt.
            calls.onMicrophoneGranted()
            if (answerAfterPermission) calls.accept()
            if (takeAfterPermission) calls.moveMedia(null)
        } else if (!takeAfterPermission) {
            calls.hangUp()
        }
        answerAfterPermission = false
        takeAfterPermission = false
    }

    /** Videoanruf: Mikrofon und Kamera. Ohne Mikrofon kein Anruf, ohne Kamera weiter ohne eigenes Bild. */
    private val videoPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        cameraGranted = hasCamera()
        if (hasMic()) {
            if (Manifest.permission.CAMERA in result) calls.onCameraPermission(cameraGranted)
            CallService.start(this)
            calls.onMicrophoneGranted()
            if (answerAfterPermission) calls.accept()
        } else {
            calls.hangUp()
        }
        answerAfterPermission = false
    }

    /** Einwilligung zum Bildschirm teilen (System-Dialog). */
    private val screenCapture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) calls.startScreenShare(result.resultCode, data)
    }

    /** Wechsel zu Video, der auf die Kamera-Berechtigung wartet: selbst fragen bzw. die Anfrage des Gegenübers annehmen. */
    private var videoAfterPermission: VideoSwitch? = null

    /**
     * Kamera im laufenden Videoanruf einschalten – bzw. zu Video wechseln: Ohne Erlaubnis fragt man nicht; eine Anfrage des
     * Gegenübers wird trotzdem angenommen, dann ohne eigenes Bild (wie ein Videoanruf ohne Kamera-Berechtigung).
     */
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraGranted = granted
        when (videoAfterPermission) {
            VideoSwitch.REQUEST -> if (granted) calls.requestVideo() else cameraDenied()
            VideoSwitch.ANSWER -> {
                calls.answerVideoRequest(accept = true, camera = granted)
                if (!granted) cameraDenied()
            }
            else -> if (granted) calls.setCameraOn(true) else calls.onCameraPermission(false)
        }
        videoAfterPermission = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem) gibt es keinen Anruf: schließen statt abstürzen.
        if (!(application as MeshUpApp).ready || calls.state.value == null) {
            finish()
            return
        }
        cameraGranted = hasCamera()
        handle(intent)
        // Zurück verkleinert wie der Knopf oben links: Der Anruf läuft weiter, oben in der App erscheint die Leiste.
        onBackPressedDispatcher.addCallback(this) { minimize() }
        val actions = CallUiActions(
            minimize = ::minimize,
            openChat = ::openChat,
            invite = { inviting = true },
            video = ::requestVideo,
            answerVideo = ::answerVideo,
        )
        setContent {
            val container = (application as MeshUpApp).container
            val prefs by container.settings.settings.collectAsStateWithLifecycle()
            val me by container.settings.profile.collectAsStateWithLifecycle()
            // Auch im hellen Design dunkel – wie bei WhatsApp.
            MeshUpTheme(forceDark = true, accent = prefs.accentColor, dynamic = prefs.dynamicColor) {
                CompositionLocalProvider(LocalCallActions provides actions) {
                    CallScreen(
                        manager = calls,
                        cameraGranted = cameraGranted,
                        myName = me.name.ifBlank { stringResource(R.string.call_you) },
                        myAvatar = me.avatarPath,
                        onAccept = { answer() },
                        onCamera = { toggleCamera() },
                        onScreen = { askScreen() },
                        onTakeHere = { takeHere() },
                        inviting = inviting,
                        onInviteDone = { inviting = false },
                    )
                }
            }
        }
        lifecycleScope.launch {
            calls.state.collect { if (it == null) finish() }
        }
    }

    // Kamera und Bild laufen nur, solange der Anrufbildschirm zu sehen ist.
    override fun onStart() {
        super.onStart()
        cameraGranted = hasCamera()
        calls.setUiVisible(true)
    }

    override fun onStop() {
        calls.setUiVisible(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val state = calls.state.value ?: return
        if (intent?.action == ACTION_ANSWER) {
            answer()
        } else if (intent?.action == ACTION_ACCEPT_VIDEO) {
            // „Wechseln“ in der Leiste oben in der App: hier mit Kamera weiter.
            answerVideo(true)
        } else if (state.outgoing && state.video) {
            val missing = missingForVideo()
            if (missing.isNotEmpty()) videoPermissions.launch(missing)
        } else if (state.outgoing && !hasMic() && state.device == null) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    /**
     * Anrufansicht verlassen, der Anruf läuft weiter: Die App kommt nach vorn (so, wie man sie verlassen hat), oben steht
     * die Leiste „zurück zum Anruf“; diese Activity endet – den Zustand hält der [CallManager], Leiste und
     * Benachrichtigung öffnen sie neu. Auf dem Sperrbildschirm erst entsperren lassen.
     */
    private fun minimize() {
        openApp(null)
    }

    /** Chat mit dem Gegenüber bzw. der Gruppe (Netz-Anruf: der Netz-Chat) öffnen – die Anrufansicht wird dabei verkleinert. */
    private fun openChat() {
        val s = calls.state.value ?: return
        openApp(s.conversationId)
    }

    private fun openApp(conversationId: String?) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) {
            keyguard.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = showApp(conversationId)
                },
            )
            return
        }
        showApp(conversationId)
    }

    private fun showApp(conversationId: String?) {
        val main = if (conversationId == null) {
            // Wie vom Startbildschirm: eine laufende App kommt unverändert nach vorn, sonst startet sie neu.
            Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        } else {
            Intent(this, MainActivity::class.java).setAction(Notifier.ACTION_OPEN_CHAT).putExtra(Notifier.EXTRA_CONVERSATION, conversationId)
        }
        runCatching { startActivity(main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
        finish()
    }

    private fun askScreen() {
        val manager = getSystemService(android.media.projection.MediaProjectionManager::class.java) ?: return
        runCatching { screenCapture.launch(manager.createScreenCaptureIntent()) }
    }

    /** Anruf vom Computer aufs Handy holen – dafür braucht es das Mikrofon. */
    private fun takeHere() {
        if (hasMic()) {
            calls.moveMedia(null)
        } else {
            takeAfterPermission = true
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun hasCamera() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun missingForVideo(): Array<String> =
        listOfNotNull(
            Manifest.permission.RECORD_AUDIO.takeIf { !hasMic() },
            Manifest.permission.CAMERA.takeIf { !hasCamera() && calls.state.value?.cameraOn == true },
        ).toTypedArray()

    private fun answer() {
        if (calls.state.value?.video == true) {
            val missing = missingForVideo()
            if (missing.isEmpty()) {
                calls.accept()
            } else {
                answerAfterPermission = true
                videoPermissions.launch(missing)
            }
            return
        }
        if (hasMic()) {
            calls.accept()
        } else {
            answerAfterPermission = true
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    /** „Video“ im Sprachanruf: erst die Kamera (läuft das Bild am Computer, braucht es sie hier nicht), dann fragen. */
    private fun requestVideo() {
        val s = calls.state.value ?: return
        if (s.device != null || hasCamera()) {
            calls.requestVideo()
        } else {
            videoAfterPermission = VideoSwitch.REQUEST
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    /** Anfrage des Gegenübers beantworten; „Wechseln“ fragt vorher nach der Kamera. */
    private fun answerVideo(accept: Boolean) {
        val s = calls.state.value ?: return
        if (!accept || s.device != null || hasCamera()) {
            calls.answerVideoRequest(accept)
        } else {
            videoAfterPermission = VideoSwitch.ANSWER
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun cameraDenied() {
        Toast.makeText(this, R.string.video_camera_denied, Toast.LENGTH_LONG).show()
    }

    private fun toggleCamera() {
        val s = calls.state.value ?: return
        when {
            s.cameraOn && cameraGranted -> calls.setCameraOn(false)
            hasCamera() -> calls.setCameraOn(true)
            else -> cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    companion object {
        const val ACTION_ANSWER = "eu.threedns.meshup.ANSWER"

        /** Aus der Leiste „zurück zum Anruf“: die Anfrage des Gegenübers annehmen, zu Video zu wechseln. */
        const val ACTION_ACCEPT_VIDEO = "eu.threedns.meshup.ACCEPT_VIDEO"

        fun intent(context: Context, action: String?): Intent =
            Intent(context, CallActivity::class.java)
                .setAction(action ?: Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}


@Composable
private fun CallScreen(
    manager: CallManager,
    cameraGranted: Boolean,
    myName: String,
    myAvatar: String?,
    onAccept: () -> Unit,
    onCamera: () -> Unit,
    onScreen: () -> Unit,
    onTakeHere: () -> Unit,
    inviting: Boolean,
    onInviteDone: () -> Unit,
) {
    val state by manager.state.collectAsStateWithLifecycle()
    val s = state ?: return
    // Gruppenanruf: weitere bzw. erneut einladen (auch über dem Videobild).
    if (inviting && s.group && s.phase != CallPhase.INCOMING && s.phase != CallPhase.ENDED) {
        GroupInviteSheet(s, manager, onDismiss = onInviteDone)
    }
    val now = rememberCallClock(s.connectedAt)
    val status = CallUiText.status(s, now, AppTexts)

    Box(Modifier.fillMaxSize()) {
        if (s.device != null && s.phase != CallPhase.INCOMING) {
            DeviceCallScreen(s, manager, status, onTakeHere)
        } else if (s.group && s.video && s.phase != CallPhase.INCOMING) {
            GroupVideoScreen(s, manager, status, myName, myAvatar, cameraGranted, onCamera, onScreen)
        } else if (s.group) {
            GroupCallScreen(s, manager, status, myName, myAvatar, onAccept)
        } else if ((s.video || s.videoRequest == VideoRequest.SENT) && s.phase != CallPhase.INCOMING) {
            // Videoanruf – bzw. ich frage, ob wir zu Video wechseln: dann schon mit meiner Vorschau.
            VideoCallScreen(s, manager, status, cameraGranted, onCamera, onScreen)
        } else {
            CallLayout(s, status, CallUpgrade.notice(s, AppTexts)) {
                if (s.phase == CallPhase.INCOMING) IncomingControls(s, manager, onAccept) else VoiceControls(s, manager)
            }
        }
        // Das Gegenüber möchte zu Video wechseln: Karte über der Anrufansicht (auch, wenn Ton und Bild am Computer laufen).
        if (!s.video && s.videoRequest == VideoRequest.RECEIVED && s.phase != CallPhase.ENDED) {
            VideoRequestCard(s, Modifier.align(Alignment.Center))
        }
        // Android hält den Anruf (anderes Gespräch angenommen): „Fortsetzen“ hält dafür das andere an.
        if (s.held && s.phase != CallPhase.ENDED) {
            HeldCard(onResume = manager::resume, modifier = Modifier.align(Alignment.Center))
        }
    }
}

/**
 * Die Anrufansicht wie bei WhatsApp: dunkler Hintergrund mit Kritzelmuster, oben „Verkleinern“, Name und Zustand, in der
 * Mitte das große Profilbild, unten die Karte mit den Knöpfen aus [controls]. [notice] = Hinweis unter dem Zustand
 * (Videoanrufe: „Kamera aus“, „Kein Video über Bluetooth“).
 */
@Composable
internal fun CallLayout(s: CallState, status: String, notice: String? = null, controls: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .callBackground(),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CallTopBar { CallHint(s) }
            Spacer(Modifier.height(12.dp))
            CallHeader(s.name, status, s.transport, notice, via = s.net?.label)
            Spacer(Modifier.weight(1f))
            CallAvatar(
                s.avatarPath,
                name = s.name,
                pulse = s.phase == CallPhase.INCOMING || s.phase == CallPhase.RINGING || s.phase == CallPhase.CALLING,
            )
            Spacer(Modifier.weight(1f))
            Box(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) { controls() }
        }
    }
}

/** Kurzer Hinweis im Anruf, z. B. „Kein Video über Bluetooth“. */
@Composable
internal fun NoticePill(text: String) {
    Text(
        text,
        color = Color.White,
        fontSize = 13.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black.copy(alpha = 0.35f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}
