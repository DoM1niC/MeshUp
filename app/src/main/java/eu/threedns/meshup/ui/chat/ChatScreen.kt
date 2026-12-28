package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import android.Manifest
import android.content.ClipData
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.runtime.SideEffect
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.AddIcCall
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.data.away
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.call.CallActivity
import eu.threedns.meshup.call.CallManager
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AwayBanner
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.keepScreenOnWhile
import eu.threedns.meshup.ui.components.rememberWindowShape
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.MediaViewer
import eu.threedns.meshup.ui.nav.ContactInfo
import eu.threedns.meshup.ui.nav.MessageInfo
import eu.threedns.meshup.ui.nav.GroupInfo
import eu.threedns.meshup.ui.nav.BroadcastInfo
import eu.threedns.meshup.ui.nav.NewBroadcast
import androidx.compose.material.icons.filled.Campaign
import eu.threedns.meshup.ui.nav.ImageViewer
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.produceState
import eu.threedns.meshup.ui.nav.SendLocation
import eu.threedns.meshup.ui.nav.MediaGallery
import eu.threedns.meshup.ui.nav.LocationView
import eu.threedns.meshup.ui.nav.Forward
import eu.threedns.meshup.ui.nav.StoryViewer
import eu.threedns.meshup.ui.stories.StoryFromChat
import eu.threedns.meshup.ui.stories.StoryQuoteTarget
import eu.threedns.meshup.ui.stories.StoryQuotes
import eu.threedns.meshup.ui.stories.StoryRingAvatar
import eu.threedns.meshup.ui.stories.rememberStoryRing
import androidx.compose.material.icons.automirrored.filled.Shortcut
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.material.icons.outlined.Timer
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.MeshToolbarMenu
import eu.threedns.meshup.ui.components.rememberAwayClock
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.data.MentionPeople
import eu.threedns.meshup.data.SharedStories
import eu.threedns.meshup.util.Mentions
import eu.threedns.meshup.util.Strings

/** So lange leuchtet eine Nachricht nach dem Hinspringen auf. */
private const val FLASH_MS = 1_400L

/** Schmaler als das (dp): In der Auswahl-Leiste ist kein Platz für Stift und Stern zugleich – der Stern geht ins ⋮-Menü. */
private const val NARROW_TOOLBAR_DP = 400

/**
 * Einträge der Chatliste zu [rows] ([ChatItems.build]); Unverändertes bleibt dasselbe Objekt wie im letzten Stand. Lange
 * Verläufe (ab [ChatItems.BACKGROUND_FROM] Nachrichten) baut Dispatchers.Default – bis dahin bleibt der letzte Stand stehen.
 */
@Composable
private fun rememberChatItems(
    rows: List<MessageRow>,
    isGroup: Boolean,
    unreadAtOpen: Int,
    firstUnreadId: String?,
    complete: Boolean,
    loaded: Boolean,
    threads: Map<String, eu.threedns.meshup.data.db.ThreadSummaryRow>,
    threadRoot: String?,
): List<ChatItem> {
    // Letzter gebauter Stand – kein Zustand, nur die Vorlage für den nächsten Aufbau.
    val last = remember { arrayOf<List<ChatItem>>(emptyList()) }
    if (!loaded) return emptyList()
    if (rows.size < ChatItems.BACKGROUND_FROM) {
        return remember(rows, isGroup, complete, threads) {
            ChatItems.build(rows, isGroup, unreadAtOpen, firstUnreadId, complete, last[0], threads = threads, threadRoot = threadRoot).also { last[0] = it }
        }
    }
    val built by produceState(last[0], rows, isGroup, complete, threads) {
        val previous = last[0]
        value = withContext(Dispatchers.Default) {
            ChatItems.build(rows, isGroup, unreadAtOpen, firstUnreadId, complete, previous, threads = threads, threadRoot = threadRoot)
        }.also { last[0] = it }
    }
    return built
}

/**
 * Gemerkte Nachricht des Eingabefelds (Antworten, Bearbeiten): die Zeile im Speicher, ihre ID gespeichert. Nach einem Neuaufbau
 * der Activity holt [load] die Zeile zurück; gibt es sie nicht mehr, verfällt die ID ([onLost]).
 */
private class SavedRow(private val id: androidx.compose.runtime.MutableState<String?>, private val row: androidx.compose.runtime.MutableState<MessageRow?>) {
    operator fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): MessageRow? = row.value

    operator fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: MessageRow?) {
        row.value = value
        id.value = value?.message?.id
    }
}

@Composable
private fun rememberSavedRow(load: suspend (String) -> MessageRow?, onLost: () -> Unit = {}): SavedRow {
    val id = rememberSaveable { mutableStateOf<String?>(null) }
    val row = remember { mutableStateOf<MessageRow?>(null) }
    val lost by androidx.compose.runtime.rememberUpdatedState(onLost)
    LaunchedEffect(Unit) {
        val wanted = id.value ?: return@LaunchedEffect
        if (row.value != null) return@LaunchedEffect
        val found = runCatching { load(wanted) }.getOrNull()
        // Inzwischen neu gewählt oder verworfen: Das gilt.
        if (row.value != null || id.value != wanted) return@LaunchedEffect
        if (found != null) {
            row.value = found
        } else {
            id.value = null
            lost()
        }
    }
    return remember(id, row) { SavedRow(id, row) }
}

/**
 * Ein Chat – bzw. mit [threadRoot] ein Thread darin (data.Threads, wie bei Element): derselbe Bildschirm als Unterchat mit
 * derselben Timeline und Eingabeleiste, Kopf „Thread“ mit dem Chatnamen, oben die Wurzel, darunter „N Antworten“.
 */
@Composable
fun ChatScreen(
    conversationId: String,
    startSearch: Boolean = false,
    jumpTo: String? = null,
    share: String? = null,
    callBack: Long = 0L,
    threadRoot: String? = null,
) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val clipboard = LocalClipboard.current
    val vm: ChatViewModel = viewModel(key = conversationId + (threadRoot?.let { "/thread/$it" } ?: "")) {
        ChatViewModel(container, conversationId, threadRoot)
    }
    // Threads (data.Threads): im Thread ein Unterchat; in der Haupt-Timeline die Zusammenfassungen unter den Wurzeln.
    val inThread = threadRoot != null
    val threadsByRoot by vm.threadsByRoot.collectAsStateWithLifecycle()
    val threadUnread by vm.threadUnread.collectAsStateWithLifecycle()
    val threadsAllowed by vm.threadsAllowed.collectAsStateWithLifecycle()
    val messages by vm.messages.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val memberAvatars by vm.memberAvatars.collectAsStateWithLifecycle()
    val header by vm.header.collectAsStateWithLifecycle()
    val conversation by vm.conversation.collectAsStateWithLifecycle()
    val communityDissolved by vm.communityDissolved.collectAsStateWithLifecycle()
    val peer by vm.peer.collectAsStateWithLifecycle()
    val members by vm.members.collectAsStateWithLifecycle()
    val ongoingCall by vm.ongoingCall.collectAsStateWithLifecycle()
    val broadcastNotice by vm.broadcastNotice.collectAsStateWithLifecycle()
    // Als Zustand weitergereicht, nicht hier gelesen: Jede Blase liest nur ihre eigene Wiedergabe (siehe VoiceContent).
    val playback = vm.playback.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val myAvatar by vm.myAvatar.collectAsStateWithLifecycle()
    val myName by vm.myName.collectAsStateWithLifecycle()
    val anonymousName by vm.anonymousName.collectAsStateWithLifecycle()
    val fileStates by vm.files.collectAsStateWithLifecycle()
    val transferStates by vm.transfers.collectAsStateWithLifecycle()
    val preparing by vm.preparing.collectAsStateWithLifecycle()
    val linkPreview by vm.linkPreview.collectAsStateWithLifecycle()
    val reactions by vm.reactions.collectAsStateWithLifecycle()
    val readMarks by vm.readMarks.collectAsStateWithLifecycle()
    val polls by vm.polls.collectAsStateWithLifecycle()
    val pollVotes by vm.pollVotes.collectAsStateWithLifecycle()
    // Netz-Umfragen mit Ergebnissen über die Bridge (pollresults.v1): für die Blasen über LocalNetPolls (Polls.kt).
    val netPollResults by vm.netPollResults.collectAsStateWithLifecycle()
    val netPolls = remember(netPollResults) { netPollResults?.let { NetPollSource(it) { id, force -> vm.refreshPollResults(id, force) } } }
    val heardVoice by vm.heardVoice.collectAsStateWithLifecycle()
    val stories by vm.stories.collectAsStateWithLifecycle()
    val contactsByKey by vm.contactsByKey.collectAsStateWithLifecycle()
    val blockedKeys = remember(contactsByKey) { contactsByKey.values.filter { it.blocked }.mapTo(HashSet()) { it.key } }
    val ownStoryLabel = stringResource(R.string.story_shared_own)
    // Geteilter Status (SharedStories): der Status auf diesem Gerät, solange er sich öffnen lässt – sonst „nicht verfügbar“.
    fun sharedStory(m: eu.threedns.meshup.data.db.MessageEntity) =
        SharedStories.openable(SharedStories.resolve(stories, m.storyId), blockedKeys, System.currentTimeMillis())
    val pins by vm.pins.collectAsStateWithLifecycle()
    val scheduled by vm.scheduled.collectAsStateWithLifecycle()
    // Geplante Nachrichten: Text (und Antwort) beim langen Druck auf Senden, Liste, Bearbeiten.
    var scheduleDraft by remember { mutableStateOf<Triple<String, String?, List<Mention>>?>(null) }
    var scheduledSheet by remember { mutableStateOf(false) }
    var scheduledEdit by remember { mutableStateOf<eu.threedns.meshup.data.db.ScheduledMessageEntity?>(null) }
    val exactAlarms = rememberExactAlarms { vm.canScheduleExact() }
    // Welche angepinnte Nachricht die Leiste gerade zeigt; Antippen springt hin und rückt weiter.
    var pinIndex by rememberSaveable { mutableStateOf(0) }
    var pinDialogFor by remember { mutableStateOf<String?>(null) }
    // Gemerkt über einen Neuaufbau der Activity (etwa hell/dunkel) – das Formular behält auch seine Eingabe.
    var createPoll by rememberSaveable { mutableStateOf(false) }
    var pollDetailsFor by remember { mutableStateOf<String?>(null) }
    // Uhr bzw. Häkchen an einer noch nicht zugestellten Nachricht angetippt: warum sie noch unterwegs ist.
    var pendingFor by remember { mutableStateOf<String?>(null) }
    // „Umfrage beenden?“ für diese Nachricht (aus den Details oder dem Menü).
    var closePollFor by remember { mutableStateOf<String?>(null) }
    // Bitte um den Live-Standort: „Teilen“ angetippt (Dauer wählen); fehlt die Berechtigung, wartet die Wahl auf sie.
    var shareRequestFor by remember { mutableStateOf<String?>(null) }
    var pendingShare by remember { mutableStateOf<Pair<String, Long>?>(null) }
    val locatingRequest by vm.locatingRequest.collectAsStateWithLifecycle()
    val searchQuery by vm.searchQuery.collectAsStateWithLifecycle()
    val searchResults by vm.searchResults.collectAsStateWithLifecycle()
    val searchIndex by vm.searchIndex.collectAsStateWithLifecycle()
    // Nicht hier lesen (nur als Lambda weiterreichen): Beides ändert sich alle 50 ms, sonst würde der ganze Chat mitgezeichnet.
    val recElapsed = vm.recordingElapsed.collectAsState()
    val recLevels = vm.recordingLevels.collectAsState()
    val colors = MeshTheme.chat
    // Hoch- oder Querformat: das Emoji-Fach passt seine Höhe an.
    val windowShape = rememberWindowShape()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    /** Geplant: „Geplant: …“ – ohne exakte Wecker gleich mit „Erlauben“. */
    fun scheduledDone(at: Long) {
        scope.launch {
            val result = snackbar.showSnackbar(
                Strings.get(R.string.sched_done, Format.fullDateTime(at)),
                actionLabel = if (exactAlarms) null else Strings.get(R.string.sched_exact_allow),
                withDismissAction = true,
            )
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) openExactAlarmSettings(context)
        }
    }
    /** Ergebnis beim Planen von Medien: geplant bzw. Zeitpunkt inzwischen vorbei. */
    fun scheduledMedia(ok: Boolean, at: Long) {
        if (ok) scheduledDone(at) else scope.launch { snackbar.showSnackbar(Strings.get(R.string.sched_error_time)) }
    }
    val listState = rememberLazyListState()
    // Eigener Hintergrund des Chats (Chatinfo → „Hintergrund“), sonst der aus den Einstellungen.
    val backdrop = rememberChatBackdrop(conversationId, settings)
    // Heutiger Tag: wechselt um Mitternacht, dann springen „Heute“/„Gestern“ an den Datums-Chips um.
    val today = eu.threedns.meshup.ui.components.rememberToday()

    // Eingabefeld (TextFieldState) samt Cursor: Emojis an der Cursorstelle einfügen, beim Bearbeiten ans Ende springen.
    // Emoticons wie „:)“ werden beim Tippen zu Emojis, ohne dass die Tastatur neu startet; von außen gesetzter Text
    // (Entwurf, Bearbeiten, Geteiltes) bleibt. Text und Gedächtnis überstehen einen Neuaufbau der Activity.
    val input = eu.threedns.meshup.ui.components.rememberEmoticonTyping(settings.emoticons)
    fun setText(value: String, mentions: List<Mention> = emptyList()) = input.set(value, mentions)
    /** Vor dem Senden bzw. Planen: getippte Emoticons, die noch dastehen, im Feld ersetzen; der Text danach. */
    fun finishText(): String = input.finish()
    // Vom Nutzer geändert (nicht Entwurf, Bearbeiten, Leeren nach dem Senden): Linkvorschau und „schreibt …“.
    eu.threedns.meshup.ui.components.ObserveUserText(input) { vm.onTextChanged(it) }
    var emojiPanel by rememberSaveable { mutableStateOf(false) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    // Antwort bzw. Bearbeitung: Die ID übersteht einen Neuaufbau der Activity (hell/dunkel, Sprache, Neustart des Prozesses)
    // wie der Text im Feld – sonst ginge die Bearbeitung danach als neue Nachricht raus bzw. die Antwort ohne Zitat.
    var replyTo by rememberSavedRow({ vm.rowOf(it) })
    // Bearbeitete Nachricht nicht mehr da: Ihr Text im Feld soll nicht als neue Nachricht rausgehen.
    var editing by rememberSavedRow({ vm.rowOf(it) }, onLost = { input.set("") })
    val inputFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    var selection by remember { mutableStateOf(setOf<String>()) }
    var recordMode by remember { mutableStateOf(RecordMode.IDLE) }
    // Eingerastete Aufnahme als „Einmal anhören“ senden.
    var voiceViewOnce by remember { mutableStateOf(false) }
    // Gerade geöffnetes „Einmal ansehen“ (Stand vor dem Öffnen, mit Medium).
    var viewOnceOpen by remember { mutableStateOf<eu.threedns.meshup.data.db.MessageEntity?>(null) }
    // Sendedialoge (Fotos/Videos, geteilte Dateien) – überstehen einen Neustart des Prozesses samt Geteiltem (SendDialogs).
    val sendDialogs = rememberSendDialogs(container.shareInbox)
    // Ausgewählte Fotos/Videos vor dem Senden (mehrere = Album); null = Dialog zu.
    var pendingMedia by sendDialogs.media
    var deleteDialog by remember { mutableStateOf(false) }
    // „Für mich löschen“ hier im Chat: Die Blasen verschwinden erst sichtbar (MessageItem.vanishing), dann wird gelöscht.
    var vanishing by remember { mutableStateOf(emptySet<String>()) }
    var menu by remember { mutableStateOf(false) }
    var selectionMenu by remember { mutableStateOf(false) }
    // Sticker: angetippter (Blatt mit „Zu Favoriten“) bzw. einer, der in ein Paket soll (Auswahl des Pakets).
    var stickerSheetFor by remember { mutableStateOf<String?>(null) }
    var stickerPackFor by remember { mutableStateOf<String?>(null) }
    var attachSheet by remember { mutableStateOf(false) }
    var timerDialog by remember { mutableStateOf(false) }
    var groupCallDialog by remember { mutableStateOf(false) }
    // Rückfragen: Anruf aus dem Verlauf bzw. über die Knöpfe oben (true = Video), Blockieren, Chat leeren.
    var confirmCall by remember { mutableStateOf<Boolean?>(null) }
    var confirmBlock by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    // „Chat exportieren“ im Menü: Dialoge und Ergebnis (ChatExportUi).
    val chatExport = rememberChatExport(conversationId, anonymous = vm.isAnonymous)
    var emojiPickerFor by remember { mutableStateOf<String?>(null) }
    var reactionsFor by remember { mutableStateOf<String?>(null) }
    // „Gelesen von N Personen“ (Matrix-Gruppen): die Nachricht(en) des angetippten Eintrags, beim Album alle Teile.
    var readMarksFor by remember { mutableStateOf<List<String>?>(null) }
    // Reaktionsleiste an der lange gedrückten Nachricht: Lage der Blase (mit Schlüssel des Eintrags),
    // der Liste und des Chats im Fenster. Wischt man durch die Liste, geht sie zu wie bei WhatsApp.
    var barBubble by remember { mutableStateOf<Pair<String, Rect>?>(null) }
    var listArea by remember { mutableStateOf<Rect?>(null) }
    var chatOrigin by remember { mutableStateOf(Offset.Zero) }
    var reactionBarHidden by remember { mutableStateOf(false) }
    // Rotes Ausrufezeichen angetippt: fehlgeschlagene Nachricht(en) – beim Album alle fehlgeschlagenen Teile.
    var failedIds by remember { mutableStateOf<List<String>?>(null) }
    var draftLoaded by rememberSaveable { mutableStateOf(false) }
    // Funkgerät (Push-to-Talk) über dem Eingabefeld.
    var radioOpen by rememberSaveable { mutableStateOf(false) }

    LifecycleResumeEffect(conversationId) {
        vm.onVisible()
        // Android (ab 11) verknüpft den offenen Chat mit seinem Shortcut und seinen Benachrichtigungen.
        val activity = context as? android.app.Activity
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            activity?.setLocusContext(android.content.LocusId(eu.threedns.meshup.share.ConversationShortcuts.idFor(conversationId)), null)
        }
        onPauseOrDispose {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) activity?.setLocusContext(null, null)
            vm.onHidden()
            // Entwurf samt Erwähnungen (in Gruppen per „@“ gewählt) – nicht beim Bearbeiten: Im Feld steht dann der Text der
            // alten Nachricht, kein Entwurf (der gespeicherte bleibt, wie er war).
            if (editing == null) vm.saveDraft(input.text, input.mentions)
            if (vm.isRecording) {
                vm.stopRecording(send = false, replyTo = null)
                recordMode = RecordMode.IDLE
            }
        }
    }
    LaunchedEffect(Unit) {
        if (!draftLoaded) {
            draftLoaded = true
            vm.draftWithMentions()?.let { (text, mentions) -> if (input.text.isEmpty()) setText(text, mentions) }
        }
    }
    // An MeshUp Geteiltes: Fotos/Videos in den Sendedialog, Dateien zur Bestätigung, Text ins Eingabefeld.
    var shareTaken by rememberSaveable { mutableStateOf(false) }
    var sharedFiles by sendDialogs.files
    // Teilen-Sitzung, aus der die Fotos/Videos im Sendedialog bzw. die Dateien stammen: Sind beide Dialoge
    // erledigt und ist das Senden durch, löscht ShareInbox die Kopien gleich – nicht erst nach sechs Stunden.
    var shareMedia by sendDialogs.shareMedia
    var shareFiles by sendDialogs.shareFiles
    LaunchedEffect(share) {
        if (share == null || shareTaken) return@LaunchedEffect
        shareTaken = true
        val content = container.shareInbox.session(share)?.await() ?: return@LaunchedEffect
        val text = content.text
        container.shareInbox.hold(share, (if (content.media.isNotEmpty()) 1 else 0) + (if (content.files.isNotEmpty()) 1 else 0))
        if (content.media.isNotEmpty()) {
            pendingMedia = content.media.take(MAX_ALBUM_ITEMS).mapIndexed { i, item ->
                PendingMedia(item.uri, item.kind == eu.threedns.meshup.share.ShareKind.VIDEO, caption = text.takeIf { i == 0 })
            }
            shareMedia = share
        }
        if (content.files.isNotEmpty()) {
            sharedFiles = SharedFiles(content.files, text.takeIf { content.media.isEmpty() }.orEmpty())
            shareFiles = share
        }
        if (content.isTextOnly && text != null) {
            // Ein Entwurf bleibt erhalten, der geteilte Text kommt dahinter.
            val before = input.text.ifBlank { vm.draft().orEmpty() }
            val next = listOf(before, text).filter { it.isNotBlank() }.joinToString("\n")
            setText(next)
            vm.onTextChanged(next)
        }
        if (content.skipped > 0) snackbar.showSnackbar(Strings.plural(R.plurals.share_skipped, content.skipped, content.skipped))
    }
    // Nach einem Neustart des Prozesses (Android beendet ihn im Hintergrund, stellt den Chat beim Zurückkehren aber wieder
    // her): offene Sendedialoge mit denselben Fotos, Bildunterschriften und derselben Qualität zurückholen – Geteiltes aus
    // den Kopien bzw. neu aus der Quelle. Ist es nicht zu retten, schließt der Dialog mit „Teilen abgebrochen – bitte erneut teilen“.
    LaunchedEffect(sendDialogs) {
        val restored = sendDialogs.restore(context.applicationContext, container.shareInbox) ?: return@LaunchedEffect
        when {
            restored.lost -> snackbar.showSnackbar(Strings.get(R.string.share_gone))
            restored.missing > 0 -> snackbar.showSnackbar(Strings.plural(R.plurals.share_skipped, restored.missing, restored.missing))
        }
    }
    // Chat verlassen, während ein Dialog mit Geteiltem offen war: dessen Kopien braucht niemand mehr. Wird nur die Aktivität
    // neu aufgebaut (Design, Sprache, „Aktivitäten nicht speichern“), kommt der Dialog zurück – die Kopien bleiben.
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            if (!context.recreatingActivity()) {
                shareMedia?.let { container.shareInbox.release(it) }
                shareFiles?.let { container.shareInbox.release(it) }
            }
        }
    }
    // Unten in der Liste? Dann rückt sie bei neuen Nachrichten selbst vor, und die gelten gleich als gelesen (LiveRead; nur
    // solange der Chat zu sehen ist – nicht unter der App-Sperre). Neu bestimmt nur, wenn unten ein anderer Eintrag steht:
    // Eine neue Nachricht unter dem sichtbaren Bereich verschiebt bloß die Nummern, nicht den Stand.
    var following by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        var bottomKey: Any? = null
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key to it.index } }
            .collect { bottom ->
                if (bottom == null || bottom.first == bottomKey) return@collect
                bottomKey = bottom.first
                following = eu.threedns.meshup.data.LiveRead.follows(bottom.second)
                vm.setFollowing(following)
            }
    }

    val isGroup = conversation?.type == ConversationType.GROUP
    // Gruppenanrufe aus (Format 3, nur Admins schalten es um – in Ankündigungsgruppen zunächst aus): kein Knopf, kein Zurückrufen.
    val groupCallsOff = isGroup && conversation?.callsOff == true
    val isBroadcast = conversation?.type == ConversationType.BROADCAST
    // Netz-Chat über eine Bridge: Fähigkeiten laut Bridge, Anrufe nur über die Bridge (netCallable), kein Funkgerät.
    val isNetwork = conversation?.type == ConversationType.NETWORK
    // Netz-Einzelchat: Kontakt im Netz blockieren bzw. freigeben (Bridge-Link 1.21, block.v1; ui.networks.NetBlockUi).
    val netBlock = eu.threedns.meshup.ui.networks.rememberNetBlock(conversation?.takeIf { isNetwork }, header.title) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
    // Einladungslinks des Netzes (Bridge-Link 1.28, caps.inviteLinks): darunter „Gruppe beitreten“ (NetInviteLinkButton).
    val inviteLinkPrefixes by produceState(emptyList<String>(), conversation?.bridgeKey, conversation?.network, isNetwork) {
        value = if (isNetwork) container.networks.inviteLinkPrefixes(conversation) else emptyList()
    }
    // Status-Ring um das Bild im Kopf wie in der Chatliste (nur Einzelchats, auch in Netzen): Antippen öffnet den Status.
    val storyKey = conversation?.peerKey?.takeIf { !isGroup && !isBroadcast }
    val storyRing = rememberStoryRing(storyKey)
    val netBackfill by vm.netBackfill.collectAsStateWithLifecycle()
    val netSync by vm.netSync.collectAsStateWithLifecycle()
    val mediaProblems by vm.mediaProblems.collectAsStateWithLifecycle()
    val netCaps = remember(conversation?.capabilities, conversation?.network) { eu.threedns.meshup.networks.NetCaps.parse(conversation?.capabilities, conversation?.network) }
    // Reagieren (Leiste, Chips unter der Blase): wie die Reaktionsleiste – nicht in Broadcast-Listen, verlassenen Gruppen und
    // Netzen ohne Reaktionen, nicht auf Gelöschtes, Hinweise und Anrufe.
    fun canReactTo(m: eu.threedns.meshup.data.db.MessageEntity): Boolean =
        !m.deleted && m.kind != MessageKind.SYSTEM && m.kind != MessageKind.CALL && !(isGroup && conversation?.active == false) &&
            !isBroadcast && (!isNetwork || netCaps.reaction)
    // Bearbeiten (Stift in der Auswahl-Leiste, nach links wischen): eigene Textnachricht oder Bildunterschrift; im Netz-Chat,
    // solange das Netz es zulässt.
    val netCaptionEdit by vm.netCaptionEdit.collectAsStateWithLifecycle()
    fun editable(m: eu.threedns.meshup.data.db.MessageEntity): Boolean = if (isNetwork) {
        eu.threedns.meshup.networks.NetEdit.can(m, netCaps, netCaptionEdit)
    } else {
        eu.threedns.meshup.data.ChatRepository.canEdit(m)
    }
    fun startEdit(row: MessageRow) {
        selection = emptySet()
        replyTo = null
        editing = row
        // Erwähnungen bleiben beim Bearbeiten erhalten (und lassen sich ergänzen).
        setText(row.message.text.orEmpty(), Mentions.decode(row.message.mentions))
    }
    // Netz-Chat: Kann die Bridge Kontakte und Termine senden (Bridge-Link 1.3, rich.v1, und das Netz laut Fähigkeiten)?
    // Name des Netzes für die Blasen.
    val netCards by vm.netCards.collectAsStateWithLifecycle()
    // „Einmal ansehen“ in Netz-Chats (viewoncesend.v1): nur die Arten, die Bridge und Netz annehmen; MeshUp-Chats alle.
    val netViewOnce by vm.netViewOnce.collectAsStateWithLifecycle()
    val viewOnceKinds = if (isNetwork) netViewOnce else eu.threedns.meshup.data.ViewOnce.Kind.entries.toSet()
    // Irgendein Anhang laut Fähigkeiten des Netzes – sonst keine Büroklammer.
    val netAttach = netCaps.anyFile || netCaps.location || netCaps.poll || netCards
    // Antworten (Wischen, Leiste): im Netz-Chat nur, wenn das Netz Antworten kennt.
    val canReply = !isNetwork || netCaps.reply
    val netLabel = conversation?.takeIf { isNetwork }?.let { container.networks.displayName(it.network) }
    val netGroup = isNetwork && conversation?.peerKey == null
    // Netz-Einzelchat, den man über die Bridge anrufen kann (Stufe 3, nur Sprache); Einzelchat mit der Bridge selbst: keine Anrufe.
    val netCallable by vm.netCallable.collectAsStateWithLifecycle()
    val netVideoCallable by vm.netVideoCallable.collectAsStateWithLifecycle()
    val isBridgeChat by vm.isBridgeChat.collectAsStateWithLifecycle()
    // Erwähnungen (@Name) wie bei WhatsApp – nur in Gruppen und Netz-Gruppen, in denen man schreiben darf.
    val mentionPeople by vm.mentionPeople.collectAsStateWithLifecycle()
    val mentionAllLabel = stringResource(R.string.mention_all)
    val canMention = (isGroup || netGroup) && conversation?.active == true && conversation?.netKind != "channel"
    val mentionQuery by remember(input) {
        derivedStateOf {
            val sel = input.state.selection
            if (sel.collapsed) Mentions.query(input.state.text.toString(), sel.start, input.mentions) else null
        }
    }
    val mentionItems = remember(mentionQuery, mentionPeople, mentionAllLabel, canMention, recordMode) {
        mentionQuery?.takeIf { canMention && recordMode == RecordMode.IDLE }?.let { q -> MentionPeople.suggestions(mentionPeople.values, q.text, mentionAllLabel) }.orEmpty()
    }
    // Mitglied angetippt (Erwähnung, Bild am Absender): wer in einer MeshUp-Gruppe kein gespeicherter Kontakt ist, bekommt erst
    // das Blatt mit „Kontaktanfrage senden“ (data.ContactRequests), alle anderen gleich die Kontakt-Info (im Netz die Info dort).
    var contactRequestFor by remember { mutableStateOf<String?>(null) }
    fun openMember(key: String) {
        if (vm.offersContactRequest(key)) contactRequestFor = key else nav.open(ContactInfo(key))
    }
    // Erwähnungen in den Blasen: hervorgehoben, antippbar → openMember; während der Auswahl nicht.
    val mentionLookup = remember(mentionPeople, vm.selfKey, isGroup, netGroup) {
        if (!(isGroup || netGroup)) null else MentionLookup(mentionPeople, vm::isMe) { id -> if (selection.isEmpty()) openMember(id) }
    }
    val complete = loaded && !vm.canLoadMore
    // Bis die erste Seite da ist, bleibt die Liste leer. Sonst merkt sie sich den Hinweis zur
    // Verschlüsselung als Anker und springt nach dem Laden ganz nach oben statt zum Neuesten.
    val items = rememberChatItems(
        messages, isGroup || netGroup, vm.unreadAtOpen, vm.firstUnreadAtOpen, complete, loaded,
        threads = if (inThread) emptyMap() else threadsByRoot,
        threadRoot = threadRoot,
    )
    val currentItems by androidx.compose.runtime.rememberUpdatedState(items)

    // Videonotizen: Es läuft immer nur eine stumm in Schleife – die am weitesten sichtbare, nicht beim Scrollen (VideoNotes);
    // eine angetippte spielt mit Ton weiter, bis sie aus dem Bild ist. Nur fertige bzw. eigene Dateien.
    val videoNotes = rememberVideoNotePlayback()
    val gifPlayers = rememberGifPlayers()

    // Display bleibt an, solange eine Sprachnachricht aufgenommen wird (eingerastet berührt niemand den Bildschirm, und ginge
    // er aus, bräche die Aufnahme ab – siehe onPauseOrDispose oben), eine Sprachnachricht spielt oder eine angetippte
    // Videonotiz mit Ton läuft – danach gilt wieder die eingestellte Zeit. Stumm in Schleife zählt nicht. Am Ohr schaltet
    // der Näherungssensor trotzdem ab. Über den Modifier am Scaffold (gezählt), nicht per View.keepScreenOn: Das setzten
    // sonst mehrere Bildschirme auf derselben Ansicht und schalteten es sich gegenseitig an und ab.
    // Nur „spielt“ zählt: Die Stelle der Sprachnachricht ändert sich 20-mal je Sekunde – gelesen hier, zeichnete sonst der ganze Chat mit.
    val voicePlaying by remember(playback) { derivedStateOf { playback.value.playing } }
    val loudNote by remember(videoNotes) { derivedStateOf { videoNotes.loud && videoNotes.playing } }
    val keepAwake = recordMode != RecordMode.IDLE || voicePlaying || loudNote
    val playableNotes = remember(items, fileStates) {
        items.mapNotNull { item ->
            val row = (item as? ChatItem.Msg)?.takeIf { it.album == null }?.row ?: return@mapNotNull null
            val f = row.message.fileId?.let { fileStates[it] }
            if (isVideoNote(row) && f != null && (f.complete || f.own)) item.key to VideoNotePlayback.Note(row.message.id, f.fileId, f.mime) else null
        }.toMap()
    }
    val currentNotes by androidx.compose.runtime.rememberUpdatedState(playableNotes)
    var chatResumed by remember { mutableStateOf(true) }
    LifecycleResumeEffect(videoNotes) {
        chatResumed = true
        onPauseOrDispose {
            chatResumed = false
            videoNotes.pause()
        }
    }
    LaunchedEffect(videoNotes) {
        snapshotFlow {
            val notes = currentNotes
            if (notes.isEmpty()) return@snapshotFlow Triple<String?, Set<String>, Boolean>(null, emptySet(), chatResumed)
            val info = listState.layoutInfo
            val seen = info.visibleItemsInfo.mapNotNull { v ->
                val key = v.key as? String ?: return@mapNotNull null
                notes[key]?.let { VideoNotes.Seen(it.messageId, VideoNotes.share(v.offset, v.size, info.viewportStartOffset, info.viewportEndOffset)) }
            }
            Triple(VideoNotes.autoplay(seen, listState.isScrollInProgress), VideoNotes.visible(seen), chatResumed)
        }.distinctUntilChanged().collect { (autoplay, visible, resumed) ->
            videoNotes.update(autoplay?.let { id -> currentNotes.values.firstOrNull { it.messageId == id } }, visible, resumed)
        }
    }

    // Genau eine Nachricht oder ein ganzes Album ausgewählt: daran hängt die Reaktionsleiste.
    val selectedItem = remember(items, selection) {
        if (selection.isEmpty()) null else items.firstOrNull { it is ChatItem.Msg && it.ids.toSet() == selection } as ChatItem.Msg?
    }
    // Zuletzt gewählter Eintrag: Nach der Auswahl eines Emojis blendet die Leiste dort aus.
    val lastSelected = remember { arrayOfNulls<ChatItem.Msg>(1) }
    if (selectedItem != null) lastSelected[0] = selectedItem
    val barItem = selectedItem ?: lastSelected[0]
    val reportBubble = remember { { key: String, bounds: Rect -> barBubble = key to bounds } }
    // Nur zeigen, solange die Nachricht im sichtbaren Teil der Liste liegt.
    val barKey = selectedItem?.key
    val bubbleOnScreen by remember(barKey) {
        derivedStateOf {
            val b = barBubble
            barKey != null && b != null && b.first == barKey &&
                listState.layoutInfo.visibleItemsInfo.any { it.key == barKey } && listArea?.overlaps(b.second) == true
        }
    }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) reactionBarHidden = true }
    }

    // Nachricht, die nach dem Hinspringen kurz aufleuchtet.
    var flashId by remember { mutableStateOf<String?>(null) }

    /**
     * Zu einer Nachricht springen — ältere Seiten werden dafür nachgeladen; [flash] = danach kurz aufleuchten. Steht sie nicht
     * hier (data.Threads): in einem Thread → ihn öffnen und dort hin; im Thread eine aus der Haupt-Timeline → im Chat zeigen.
     */
    suspend fun scrollTo(messageId: String, flash: Boolean = false) {
        if (vm.isHere(messageId) == false) {
            val root = vm.threadOf(messageId)
            when {
                root != null -> nav.open(eu.threedns.meshup.ui.nav.ChatThread(conversationId, root, jumpTo = messageId))
                inThread -> nav.showInChat(conversationId, messageId)
            }
            return
        }
        vm.ensureLoaded(messageId)
        val index = withTimeoutOrNull(5_000) {
            snapshotFlow { currentItems.indexOfFirst { (it as? ChatItem.Msg)?.has(messageId) == true } }.first { it >= 0 }
        } ?: return
        listState.animateScrollToItem(index)
        if (flash) {
            flashId = messageId
            kotlinx.coroutines.delay(FLASH_MS)
            if (flashId == messageId) flashId = null
        }
    }

    LaunchedEffect(Unit) { if (startSearch && vm.searchQuery.value == null) vm.searchQuery.value = "" }
    // Nur einmal: Zurück aus einem Thread, in den der Sprung führte (data.Threads), springt es nicht noch einmal.
    var jumped by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(jumpTo) {
        if (jumpTo != null && !jumped) {
            jumped = true
            scrollTo(jumpTo, flash = true)
        }
    }
    // Leerer Thread (gerade „Im Thread antworten“): gleich schreiben.
    LaunchedEffect(loaded) {
        if (loaded && inThread && messages.none { it.message.threadRootId == threadRoot } && jumpTo == null) runCatching { inputFocus.requestFocus() }
    }
    // Beim Öffnen unten beim Neuesten beginnen — oder wie bei WhatsApp beim Trenner
    // „N ungelesene Nachrichten“, mit den ungelesenen darunter.
    var positioned by rememberSaveable { mutableStateOf(false) }
    val density = LocalDensity.current
    LaunchedEffect(loaded) {
        if (!loaded || positioned) return@LaunchedEffect
        positioned = true
        if (jumpTo != null) return@LaunchedEffect
        val divider = currentItems.indexOfFirst { it is ChatItem.Unread }
        if (divider > 0) {
            listState.scrollToItem(divider)
            val info = listState.layoutInfo
            val size = info.visibleItemsInfo.firstOrNull { it.index == divider }?.size ?: 0
            val viewport = info.viewportEndOffset - info.viewportStartOffset
            val margin = with(density) { 32.dp.toPx() }
            listState.scrollBy(-(viewport - size - margin).coerceAtLeast(0f))
        } else {
            listState.scrollToItem(0)
        }
    }
    // Erneut geöffnet (Benachrichtigung), während diese Seite schon offen war (Navigator.reopened): Sie bleibt mit ihrem Zustand
    // stehen, also auch weiter oben, wenn man gescrollt hatte – dann wie beim Öffnen zum Neuesten bzw. zur gemeinten Nachricht.
    LaunchedEffect(nav, conversationId, threadRoot) {
        nav.reopened.collect { event ->
            if (event.conversationId != conversationId || event.root != threadRoot) return@collect
            if (event.jumpTo != null) launch { scrollTo(event.jumpTo, flash = true) } else listState.scrollToItem(0)
        }
    }
    // Suchtreffer: der aktuelle wird angesprungen (0 = neuester).
    LaunchedEffect(searchResults, searchIndex) {
        searchResults.getOrNull(searchIndex)?.let { scrollTo(it) }
    }
    // Auch in Netz-Gruppen je Mitglied (Bilder der Kontakte im Netz, siehe ChatViewModel.memberAvatars).
    val senderAvatars = remember(memberAvatars, peer, conversation?.type, conversation?.peerKey) {
        eu.threedns.meshup.networks.NetAvatars.senderAvatars(conversation?.type, conversation?.peerKey, memberAvatars, peer?.avatarPath)
    }
    val youName = stringResource(R.string.poll_you)
    // Stabil halten: als Parameter jeder Blase würde ein neues Lambda alle Blasen neu zeichnen.
    val pollPerson: (String) -> PollPerson = remember(members, senderAvatars, peer, myAvatar, myName, anonymousName, youName, isGroup, netGroup, header.title, header.avatarPath) {
        { key ->
            when {
                key == vm.selfKey -> PollPerson(youName, if (anonymousName != null) null else myAvatar, key, avatarName = anonymousName ?: myName)
                isGroup || netGroup -> PollPerson(members.firstOrNull { it.memberKey == key }?.name?.ifBlank { null } ?: ("~" + key.take(8)), senderAvatars[key], key)
                // Netz-Einzelchat (auch das Status-Zitat einer Antwort, P6): das Gegenüber ist kein MeshUp-Kontakt – Name und Bild
                // wie im Kopf des Chats.
                isNetwork -> PollPerson(header.title, header.avatarPath, key)
                else -> PollPerson(peer?.displayName() ?: ("~" + key.take(8)), peer?.avatarPath, key)
            }
        }
    }

    // Leser je Eintrag (Matrix-Gruppen, networks.NetReadMarks): beim Album die aller Teile, jeder nur einmal, zuletzt gelesen zuerst.
    val readFaces: (List<String>) -> List<ReadMarkFace> = remember(readMarks, senderAvatars) {
        { ids ->
            val rows = if (ids.size == 1) readMarks[ids[0]].orEmpty() else ids.flatMap { readMarks[it].orEmpty() }.sortedByDescending { it.readAt }.distinctBy { it.readerKey }
            rows.map { ReadMarkFace(it.readerKey, it.name?.ifBlank { null } ?: eu.threedns.meshup.data.ChatRepository.fallbackName(it.readerKey), senderAvatars[it.readerKey], it.readAt) }
        }
    }

    // Ältere Nachrichten nachladen, wenn man oben ankommt. Gezählt wird, wie weit die oberste sichtbare Zeile vom Anfang
    // der Liste weg ist (die aktuelle Liste, nicht die vom ersten Bild – die war leer, und dann galt jede Bewegung als
    // „oben“): Neue Nachrichten unten ändern das nicht. Vorher fragte so jede gesendete Nachricht in einem kurzen Netz-Chat
    // die Bridge nach älterem Verlauf – bei Matrix 49 Ereignisse, und die Bestätigung des Gesendeten wartete dahinter.
    LaunchedEffect(listState) {
        snapshotFlow {
            currentItems.takeIf { it.isNotEmpty() }?.let { it.size - 1 - (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) }
        }
            .filterNotNull()
            .distinctUntilChanged()
            .collect { fromTop ->
                if (fromTop < 10) vm.loadMore()
                // Netz-Chat: alles Gespeicherte geladen und oben angekommen – ältere Nachrichten bei der Bridge nachfragen.
                if (fromTop < 3 && !vm.canLoadMore) vm.loadOlderFromNetwork()
            }
    }
    // Nach dem eigenen Senden nach unten – und bei neuen Nachrichten, wenn man schon unten ist (dann gelesen). Steht die Liste
    // unten, bleibt sie im selben Bild am unteren Rand (requestScrollToItem beim Einfügen): Die neue Blase erscheint dort und
    // blendet ein (animateItem), statt erst unterhalb zu entstehen und hereinzuscrollen – das ruckelte, weil sie mitten in der
    // Scroll-Animation erst aufgebaut wurde. Weiter oben nach dem eigenen Senden wie bisher animiert nach unten.
    // Die erste Seite beim Öffnen positioniert der Effekt oben.
    // Gelöschte, die aus der Liste sind, vergessen (sonst wüchse die Menge mit jedem Löschen).
    LaunchedEffect(messages) {
        if (vanishing.isNotEmpty()) {
            val shown = messages.mapTo(HashSet()) { it.message.id }
            val left = vanishing.filterTo(HashSet()) { it in shown }
            if (left.size != vanishing.size) vanishing = left
        }
    }
    val newestNow = messages.firstOrNull()?.message
    val newestSeen = remember { arrayOfNulls<String>(1) }
    SideEffect {
        val newest = newestNow ?: return@SideEffect
        val previous = newestSeen[0]
        if (previous == newest.id) return@SideEffect
        newestSeen[0] = newest.id
        if (previous != null && (newest.outgoing || following) && listState.firstVisibleItemIndex == 0) listState.requestScrollToItem(0)
    }
    val newestScrolled = remember { arrayOfNulls<String>(1) }
    LaunchedEffect(newestNow?.id) {
        val newest = newestNow ?: return@LaunchedEffect
        val previous = newestScrolled[0]
        newestScrolled[0] = newest.id
        if (previous == null) return@LaunchedEffect
        if (newest.outgoing && listState.firstVisibleItemIndex > 0) listState.animateScrollToItem(0)
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_mic_needed)) }
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_ALBUM_ITEMS)) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                // Foto oder Video nach dem Inhalt, nicht nur nach dem gemeldeten Typ (bewegte Fotos).
                val picked = uris.map { PendingMedia(it, vm.isVideo(it)) }
                // „+" im Dialog ergänzt die bisherige Auswahl samt Bildunterschriften.
                pendingMedia = (pendingMedia.orEmpty() + picked).distinctBy { it.uri }.take(MAX_ALBUM_ITEMS)
            }
        }
    }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.sendDocument(uri) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
    }
    // „Audio“: erst der Sendedialog mit Titel und Dauer, dann als Datei-Nachricht.
    var audioToSend by remember { mutableStateOf<Uri?>(null) }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) audioToSend = uri }

    fun openUrl(url: String) {
        // Geteilter Feed-Beitrag (data.Feeds.shareUrl): in der App öffnen statt im Browser.
        eu.threedns.meshup.data.Feeds.parseShareUrl(url)?.let { ref ->
            nav.open(eu.threedns.meshup.ui.nav.FeedThread(ref.author, ref.id))
            return
        }
        runCatching {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure { scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_no_browser)) } }
    }
    // Eigene Kamera (Foto, Video, Videonotiz): Fotos und Videos gehen in den Sendedialog (dort ansehen, zuschneiden,
    // Qualität), eine Videonotiz nach ihrer eigenen Vorschau gleich in den Chat. Als Pseudonym nur Fotos (wie die Galerie),
    // in Netz-Chats Videos und Videonotizen nur, wenn das Netz Videos annimmt – die Videonotiz geht dorthin mit Kennzeichen.
    val cameraVideos = anonymousName == null && (!isNetwork || netCaps.videos)
    val camera = eu.threedns.meshup.ui.camera.rememberCameraLauncher(
        modes = eu.threedns.meshup.ui.camera.CameraModes.forChat(videos = cameraVideos, videoNotes = true),
        recipient = header.title.takeIf { it.isNotBlank() },
        onPhoto = { uri -> pendingMedia = pendingMedia.orEmpty() + PendingMedia(uri, video = false) },
        onVideo = { uri -> pendingMedia = pendingMedia.orEmpty() + PendingMedia(uri, video = true) },
        onVideoNote = { uri ->
            vm.sendVideoNote(uri, replyTo?.message?.id) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
            replyTo = null
        },
        onGallery = {
            gallery.launch(
                PickVisualMediaRequest(
                    if (cameraVideos) ActivityResultContracts.PickVisualMedia.ImageAndVideo else ActivityResultContracts.PickVisualMedia.ImageOnly,
                ),
            )
        },
        onError = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
    )

    fun openCamera() = camera.open()

    fun startCall(video: Boolean = false) {
        val error = vm.startCall(video)
        if (error != null) scope.launch { snackbar.showSnackbar(error) } else context.startActivity(CallActivity.intent(context, null))
    }

    fun startGroupCall(keys: Set<String>, video: Boolean) {
        scope.launch {
            val error = vm.startGroupCall(keys, video)
            if (error != null) snackbar.showSnackbar(error) else context.startActivity(CallActivity.intent(context, null))
        }
    }

    fun joinGroupCall() {
        scope.launch {
            val error = vm.joinGroupCall()
            if (error != null) snackbar.showSnackbar(error) else context.startActivity(CallActivity.intent(context, null))
        }
    }

    /** Beitreten geht sofort ins Gespräch – deshalb vorher ans Mikrofon. */
    val joinMicPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) joinGroupCall() else scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_mic_needed)) }
    }

    // „Anrufen“ in der Benachrichtigung eines verpassten Anrufs: wie in der Anrufliste bzw. hier im Chat (Beitreten, Gruppenanruf starten).
    MissedCallBack(
        conversationId,
        callBack,
        onJoin = {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                joinGroupCall()
            } else {
                joinMicPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onStartGroup = {
            if (groupCallsOff) scope.launch { snackbar.showSnackbar(resources.getString(R.string.group_calls_off_hint)) } else groupCallDialog = true
        },
        onMessage = { scope.launch { snackbar.showSnackbar(it) } },
    )

    /** Ergebnis von „Teilen“ auf einer Anfrage: ein Hinweis, wenn es nicht geklappt hat. */
    fun onShareResult(result: eu.threedns.meshup.location.LocationRequestShare.Result) {
        val text = when (result) {
            eu.threedns.meshup.location.LocationRequestShare.Result.SHARED -> return
            eu.threedns.meshup.location.LocationRequestShare.Result.NO_PERMISSION -> R.string.loc_permission_hint
            eu.threedns.meshup.location.LocationRequestShare.Result.LOCATION_OFF -> R.string.loc_services_off
            eu.threedns.meshup.location.LocationRequestShare.Result.NO_FIX -> R.string.loc_not_found
            eu.threedns.meshup.location.LocationRequestShare.Result.NOT_OPEN -> R.string.locreq_not_open
        }
        scope.launch { snackbar.showSnackbar(Strings.get(text)) }
    }

    // Nach der Antwort auf die Berechtigungsfrage weiter mit der gewählten Dauer (ohne Berechtigung: Hinweis).
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val pending = pendingShare ?: return@rememberLauncherForActivityResult
        pendingShare = null
        vm.shareLocationForRequest(pending.first, pending.second) { onShareResult(it) }
    }

    /** Um den Live-Standort bitten; läuft schon eine Anfrage, dorthin springen. */
    fun requestLiveLocation() {
        vm.requestLiveLocation { result ->
            scope.launch {
                when (result.check) {
                    eu.threedns.meshup.data.LocationRequests.Check.OK -> Unit
                    eu.threedns.meshup.data.LocationRequests.Check.ALREADY_OPEN -> {
                        result.messageId?.let { launch { scrollTo(it, flash = true) } }
                        snackbar.showSnackbar(Strings.get(R.string.locreq_already_open))
                    }
                    eu.threedns.meshup.data.LocationRequests.Check.ALREADY_SHARING ->
                        snackbar.showSnackbar(Strings.get(R.string.locreq_already_sharing, header.title))
                    else -> snackbar.showSnackbar(Strings.get(R.string.locreq_failed))
                }
            }
        }
    }

    /** Anfrage mit dem eigenen Live-Standort beantworten – vorher Berechtigung und Standortdienste. */
    fun shareForRequest(requestId: String, durationMs: Long) {
        val provider = eu.threedns.meshup.location.LocationProvider(context)
        when {
            !provider.hasPermission() -> {
                pendingShare = requestId to durationMs
                locationPermission.launch(provider.requiredPermissions)
            }
            !provider.isEnabled() -> scope.launch {
                val action = snackbar.showSnackbar(Strings.get(R.string.loc_services_off), Strings.get(R.string.loc_turn_on))
                if (action == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                    runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                }
            }
            else -> vm.shareLocationForRequest(requestId, durationMs) { onShareResult(it) }
        }
    }

    fun openFile(fileId: String, f: eu.threedns.meshup.data.db.FileStatus?, messageId: String) {
        f ?: return
        val complete = f.complete || f.own
        when {
            !complete && vm.isAnonymous -> scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_anonymous_files)) }
            f.mime.startsWith("video/") -> nav.open(MediaViewer(conversationId, messageId))
            !complete -> if (f.wanted) vm.pauseDownload(fileId) else vm.download(fileId)
            f.mime.startsWith("image/") -> scope.launch {
                runCatching { vm.decryptedPath(fileId) }.onSuccess { nav.open(ImageViewer(it, f.name, messageId)) }
            }
            // PDF direkt in MeshUp statt der Frage nach einer App.
            eu.threedns.meshup.files.PdfRules.isPdf(f.mime, f.name) -> scope.launch {
                runCatching { vm.decryptedPath(fileId) }.onSuccess { nav.open(eu.threedns.meshup.ui.nav.PdfViewer(it, f.name, fileId, messageId)) }
            }
            else -> scope.launch {
                runCatching {
                    val uri = vm.shareableUri(fileId)
                    context.startActivity(
                        android.content.Intent(android.content.Intent.ACTION_VIEW)
                            .setDataAndType(uri, f.mime)
                            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    )
                }.onFailure {
                    snackbar.showSnackbar(Strings.get(R.string.chat_no_app_to_open, vm.saveFile(fileId)))
                }
            }
        }
    }

    /** Tondatei mit einer anderen App öffnen – Auswahl wie beim Teilen. */
    fun openAudioWith(fileId: String, f: eu.threedns.meshup.data.db.FileStatus?) {
        f ?: return
        scope.launch {
            runCatching {
                val uri = vm.shareableUri(fileId)
                val type = if (eu.threedns.meshup.audio.AudioFiles.isVague(f.mime)) eu.threedns.meshup.audio.AudioFiles.extensionMime(f.name) ?: "audio/*" else f.mime
                val view = android.content.Intent(android.content.Intent.ACTION_VIEW)
                    .setDataAndType(uri, type)
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(android.content.Intent.createChooser(view, Strings.get(R.string.music_open_with_title)))
            }.onFailure { snackbar.showSnackbar(Strings.get(R.string.music_no_player)) }
        }
    }

    // Musik ließ sich nicht abspielen: Bescheid geben, bei fremdem Format gleich „Öffnen mit …“ anbieten.
    LaunchedEffect(Unit) {
        container.musicPlayer.errors.collect { e ->
            if (messages.none { it.message.id == e.messageId }) return@collect
            val result = snackbar.showSnackbar(
                if (e.unsupported) Strings.get(R.string.music_unsupported) else Strings.get(R.string.music_failed, e.code),
                actionLabel = Strings.get(R.string.music_open_with).takeIf { fileStates[e.fileId]?.let { it.complete || it.own } == true },
                withDismissAction = true,
            )
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) openAudioWith(e.fileId, fileStates[e.fileId])
        }
    }

    val you = stringResource(R.string.chat_you)
    fun nameFor(row: MessageRow): String =
        if (row.message.outgoing) you else row.senderName ?: header.title

    BackHandler(enabled = selection.isNotEmpty()) { selection = emptySet() }
    BackHandler(enabled = selection.isEmpty() && emojiPanel) { emojiPanel = false }
    BackHandler(enabled = selection.isEmpty() && !emojiPanel && editing != null) {
        editing = null
        setText("")
    }
    // Beim Bearbeiten gleich die Tastatur öffnen.
    LaunchedEffect(editing) { if (editing != null) runCatching { inputFocus.requestFocus() } }
    BackHandler(enabled = selection.isEmpty() && searchQuery != null) { vm.searchQuery.value = null }

    // Aktionen der Auswahl (Antworten, Bearbeiten, Stern, Kopieren, Weiterleiten, Löschen, ⋮) – in der schwebenden Leiste unten.
    val canSpeak = container.integrations.assistant.collectAsStateWithLifecycle().value.canSpeak
    val typingShown = header.typing && !inThread
    val typingSpace by androidx.compose.animation.core.animateDpAsState(if (typingShown) 48.dp else 0.dp, label = "typingSpace")
    val selectionActions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        val selected = messages.filter { it.message.id in selection }
        if (selected.size == 1 && !selected[0].message.deleted && selected[0].message.kind != MessageKind.SYSTEM && canReply) {
            IconButton(onClick = { replyTo = selected[0]; selection = emptySet() }) { Icon(Icons.AutoMirrored.Filled.Reply, stringResource(R.string.chat_reply)) }
        }
        val canEditSelected = selected.size == 1 && editable(selected[0].message)
        // Bearbeiten als Stift gleich sichtbar in der Leiste (nicht erst im ⋮-Menü).
        if (canEditSelected) {
            IconButton(onClick = { startEdit(selected[0]) }) { Icon(Icons.Filled.Edit, stringResource(R.string.chat_edit)) }
        }
        // Stern wie bei WhatsApp: sind alle schon markiert, nimmt er die Markierung wieder weg. Auf schmalen
        // Handys wandert er mit dem Stift ins ⋮-Menü, damit die Leiste nicht überläuft.
        val starrable = selected.filter { eu.threedns.meshup.data.ChatRepository.canStar(it.message) }
        val allStarred = starrable.isNotEmpty() && starrable.all { it.message.starredAt > 0 }
        val starInMenu = starrable.isNotEmpty() && canEditSelected && LocalConfiguration.current.screenWidthDp < NARROW_TOOLBAR_DP
        if (starrable.isNotEmpty() && !starInMenu) {
            IconButton(onClick = {
                vm.setStarred(starrable.map { it.message.id }, !allStarred)
                selection = emptySet()
            }) { StarIcon(off = allStarred, contentDescription = stringResource(if (allStarred) R.string.star_unmark else R.string.star_mark)) }
        }
        val texts = selected.mapNotNull {
            val m = it.message
            // Eine umgewandelte Sprachnachricht: der Text, den die Blase zeigt.
            if (m.kind == MessageKind.VOICE) return@mapNotNull if (m.deleted || m.viewOnce) null else container.transcripts.shown(m.mediaPath)
            m.text?.takeIf { _ -> !m.deleted && m.kind != MessageKind.LOCATION_REQUEST }
        }
        if (texts.isNotEmpty()) {
            IconButton(onClick = {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(Strings.get(R.string.chat_clip_label), texts.joinToString("\n")))) }
                selection = emptySet()
            }) { Icon(Icons.Filled.ContentCopy, stringResource(R.string.chat_copy)) }
        }
        if (selected.isNotEmpty() && selected.all { eu.threedns.meshup.data.ChatRepository.isForwardable(it.message) }) {
            IconButton(onClick = {
                nav.open(Forward(selected.sortedBy { it.message.timestamp }.map { it.message.id }, conversationId))
                selection = emptySet()
            }) { Icon(Icons.AutoMirrored.Filled.Shortcut, stringResource(R.string.chat_forward)) }
        }
        IconButton(onClick = { deleteDialog = true }) { Icon(Icons.Filled.Delete, stringResource(R.string.chat_delete)) }
        val savable = selected.filter { r ->
            val m = r.message
            // Sticker nicht (wie bei WhatsApp): dafür „Zu Favoriten“.
            !m.deleted && !eu.threedns.meshup.data.ChatRepository.isViewOnce(m) && m.sticker == null && when (m.kind) {
                MessageKind.IMAGE, MessageKind.VOICE -> m.mediaPath != null
                MessageKind.FILE -> m.fileId?.let { fileStates[it] }?.let { it.complete || it.own } == true
                else -> false
            }
        }
        // Netz-Chats: was das Netz über die Bridge meldet (gelesen, zugestellt, gesendet).
        val info = selected.size == 1 && selected[0].message.outgoing && !selected[0].message.deleted &&
            selected[0].message.kind != MessageKind.CALL && selected[0].message.kind != MessageKind.SYSTEM
        val pinnable = selected.size == 1 && vm.canPin && eu.threedns.meshup.data.Pins.canPin(selected[0].message)
        // Eigene, noch offene Umfrage: „Umfrage beenden“ – nicht in Netz-Chats: Bridge-Link kennt das Beenden nicht (wie in den
        // Abstimmungsdetails und am Computer, dort meldet das Handy canClose nur für MeshUp-Chats).
        val closable = !isNetwork && selected.size == 1 && selected[0].message.kind == MessageKind.POLL &&
            polls[selected[0].message.id]?.let { eu.threedns.meshup.data.Polls.canClose(selected[0].message.outgoing, selected[0].message.deleted, it.closedAt) } == true
        // Teilen nach außen (Android-Teilen-Menü) – nur, wenn alles Ausgewählte teilbar ist.
        val shareable = selected.isNotEmpty() &&
            selected.all { r -> r.message.sticker == null && eu.threedns.meshup.share.canShare(r.message, r.message.fileId?.let { fileStates[it] }) }
        // Eine fertige Tondatei: „Öffnen mit …“ (externer Player).
        val audioFile = selected.singleOrNull()?.message
            ?.takeIf { it.kind == MessageKind.FILE && !it.deleted && !eu.threedns.meshup.data.ChatRepository.isViewOnce(it) }
            ?.fileId?.takeIf { id -> fileStates[id]?.let { (it.complete || it.own) && eu.threedns.meshup.audio.AudioFiles.isAudio(it.mime, it.name) } == true }
        // Vorlesen (integrations.ReadAloud): eine Nachricht mit Text, wenn es in den KI-Einstellungen an ist.
        val speakable = selected.singleOrNull()?.message?.takeIf {
            canSpeak && !it.deleted && !eu.threedns.meshup.data.ChatRepository.isViewOnce(it) && !it.text.isNullOrBlank() &&
                (it.kind == MessageKind.TEXT || it.kind == MessageKind.IMAGE || it.kind == MessageKind.FILE)
        }
        // Fotos und Videos als eigener Status (StoryFromChat): alle Ausgewählten, je einer, höchstens wie ein Album.
        val storyMedia = selected.sortedBy { it.message.timestamp }
            .mapNotNull { r -> r.takeIf { it.message.sticker == null }?.let { StoryFromChat.mediaOf(r.message, r.message.fileId?.let { fileStates[it] }) }?.let { r.message to it } }
            .takeIf { it.isNotEmpty() && it.size == selected.size && it.size <= MAX_ALBUM_ITEMS }
        // Sticker: „Zu Favoriten“, „Zu Sticker-Paket hinzufügen“; Foto: „Motiv ausschneiden“ (StickerChatActions).
        val stickerItems = stickerSelection(selected, fileStates)
        // Threads (data.Threads): „Im Thread antworten“ bzw. „Thread öffnen“ – genau eine Nachricht (ein Album zählt als
        // eine), wo der Chat Threads kann; nicht im Thread selbst (keine verschachtelten Threads).
        val threadTarget = selectedItem?.takeIf { !inThread && threadsAllowed && it.ids.toSet() == selection }?.let { item ->
            val first = item.album?.first()?.message ?: item.row.message
            val existing = item.ids.firstNotNullOfOrNull { threadsByRoot[it] }?.root
            when {
                existing != null -> existing to true
                eu.threedns.meshup.data.Threads.canThread(first) -> eu.threedns.meshup.data.Threads.rootFor(first).let { it to (threadsByRoot[it] != null) }
                else -> null
            }
        }
        if (threadTarget != null || savable.isNotEmpty() || info || starInMenu || pinnable || shareable || storyMedia != null || closable || audioFile != null || stickerItems.any || speakable != null) {
            Box {
                IconButton(onClick = { selectionMenu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_more)) }
                MeshToolbarMenu(expanded = selectionMenu, onDismissRequest = { selectionMenu = false }) {
                    threadTarget?.let { (root, exists) ->
                        DropdownMenuItem(
                            text = { Text(stringResource(if (exists) R.string.thread_open else R.string.thread_reply_in)) },
                            onClick = {
                                selectionMenu = false
                                selection = emptySet()
                                nav.open(eu.threedns.meshup.ui.nav.ChatThread(conversationId, root))
                            },
                        )
                    }
                    if (speakable != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.speak_action)) },
                            onClick = {
                                selectionMenu = false
                                selection = emptySet()
                                container.readAloud.start(conversationId, speakable.id, speakable.text.orEmpty())
                            },
                        )
                    }
                    StickerMenuItems(
                        selection = stickerItems,
                        conversationId = conversationId,
                        onClose = {
                            selectionMenu = false
                            selection = emptySet()
                        },
                        onMessage = { text -> scope.launch { snackbar.showSnackbar(text) } },
                        onChoosePack = { stickerPackFor = it },
                    )
                    if (starInMenu) {
                        DropdownMenuItem(
                            text = { Text(stringResource(if (allStarred) R.string.star_unmark else R.string.star_mark)) },
                            onClick = {
                                selectionMenu = false
                                vm.setStarred(starrable.map { it.message.id }, !allStarred)
                                selection = emptySet()
                            },
                        )
                    }
                    if (pinnable) {
                        val target = selected[0].message.id
                        val pinned = pins.any { it.message.id == target }
                        DropdownMenuItem(
                            text = { Text(stringResource(if (pinned) R.string.pin_unpin else R.string.pin_action)) },
                            onClick = {
                                selectionMenu = false
                                selection = emptySet()
                                if (pinned) vm.setPinned(target, 0) else pinDialogFor = target
                            },
                        )
                    }
                    if (shareable) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_share)) },
                            onClick = {
                                selectionMenu = false
                                selection = emptySet()
                                val list = selected.map { it.message }
                                scope.launch {
                                    if (!container.shareOut.share(list)) snackbar.showSnackbar(Strings.get(R.string.share_out_failed))
                                }
                            },
                        )
                    }
                    // Als eigener Beitrag in den Feed (ui.feed.FeedComposeScreen, dort noch änderbar): eine Textnachricht, bis zu vier
                    // Fotos oder ein Video – Fotos und Videos wie beim Status aus der Nachricht bzw. ihrer fertig geladenen Datei.
                    val feedMedia = selected.sortedBy { it.message.timestamp }
                        .mapNotNull { r -> r.takeIf { it.message.sticker == null }?.let { StoryFromChat.mediaOf(r.message, r.message.fileId?.let { fileStates[it] }) }?.let { r.message to it } }
                        .takeIf { list ->
                            list.isNotEmpty() && list.size == selected.size &&
                                (list.all { it.second == StoryFromChat.Media.IMAGE } && list.size <= eu.threedns.meshup.data.Feeds.MAX_IMAGES || list.size == 1)
                        }
                    val feedText = selected.singleOrNull()?.message?.takeIf {
                        feedMedia == null && !it.deleted && it.sticker == null && !eu.threedns.meshup.data.ChatRepository.isViewOnce(it) &&
                            it.kind == MessageKind.TEXT && !it.text.isNullOrBlank()
                    }
                    if (feedMedia != null || feedText != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.feed_from_chat)) },
                            onClick = {
                                selectionMenu = false
                                selection = emptySet()
                                if (feedMedia == null) {
                                    nav.open(eu.threedns.meshup.ui.nav.FeedCompose(text = feedText?.text.orEmpty()))
                                } else {
                                    scope.launch {
                                        val items = runCatching { feedMedia.map { (m, media) -> StoryFromChat.item(m, media, container.transfers) } }.getOrNull()
                                        if (items == null) {
                                            snackbar.showSnackbar(Strings.get(R.string.chat_post_status_failed))
                                        } else {
                                            // Bildunterschrift der (ersten) Nachricht als Text des Beitrags.
                                            val caption = feedMedia.firstNotNullOfOrNull { (m, _) -> m.text?.takeIf { it.isNotBlank() && m.kind == MessageKind.IMAGE } }.orEmpty()
                                            val video = items.firstOrNull { it.video }
                                            nav.open(
                                                eu.threedns.meshup.ui.nav.FeedCompose(
                                                    text = caption,
                                                    images = if (video == null) items.map { it.uri } else emptyList(),
                                                    video = video?.uri,
                                                ),
                                            )
                                        }
                                    }
                                }
                            },
                        )
                    }
                    if (storyMedia != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_post_status)) },
                            onClick = {
                                selectionMenu = false
                                selection = emptySet()
                                scope.launch {
                                    val items = runCatching { storyMedia.map { (m, media) -> StoryFromChat.item(m, media, container.transfers) } }.getOrNull()
                                    if (items == null) {
                                        snackbar.showSnackbar(Strings.get(R.string.chat_post_status_failed))
                                    } else {
                                        nav.open(eu.threedns.meshup.ui.nav.StoryEditor(items[0].uri, items[0].video, queue = items.drop(1)))
                                    }
                                }
                            },
                        )
                    }
                    if (savable.isNotEmpty()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_save)) },
                            onClick = {
                                selectionMenu = false
                                selection = emptySet()
                                scope.launch { snackbar.showSnackbar(vm.saveMedia(savable.map { it.message.id })) }
                            },
                        )
                    }
                    if (audioFile != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.music_open_with)) },
                            onClick = {
                                selectionMenu = false
                                selection = emptySet()
                                openAudioWith(audioFile, fileStates[audioFile])
                            },
                        )
                    }
                    if (closable) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.poll_close)) },
                            onClick = {
                                selectionMenu = false
                                closePollFor = selected[0].message.id
                                selection = emptySet()
                            },
                        )
                    }
                    if (info) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.chat_info)) },
                            onClick = {
                                selectionMenu = false
                                nav.open(MessageInfo(conversationId, selected[0].message.id))
                                selection = emptySet()
                            },
                        )
                    }
                }
            }
        }
    }
    Scaffold(
        modifier = Modifier.keepScreenOnWhile(keepAwake),
        topBar = {
            if (searchQuery != null && selection.isEmpty()) {
                ChatSearchBar(
                    query = searchQuery ?: "",
                    onQuery = {
                        vm.searchQuery.value = it
                        vm.searchIndex.value = 0
                    },
                    index = searchIndex,
                    count = searchResults.size,
                    onOlder = { if (searchIndex < searchResults.size - 1) vm.searchIndex.value = searchIndex + 1 },
                    onNewer = { if (searchIndex > 0) vm.searchIndex.value = searchIndex - 1 },
                    onClose = { vm.searchQuery.value = null },
                )
            } else if (selection.isNotEmpty()) {
                // Auswahl: oben nur Zahl und Schließen, die Aktionen schweben unten (SelectionToolbar, M3 Expressive).
                TopAppBar(
                    title = { Text("${selection.size}") },
                    navigationIcon = { IconButton(onClick = { selection = emptySet() }) { Icon(Icons.Filled.Close, stringResource(R.string.chat_cancel)) } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.wallpaper),
                )
            } else if (inThread) {
                ThreadTopBar(
                    chatTitle = header.title,
                    onBack = { nav.back() },
                    onShowInChat = { nav.showInChat(conversationId, threadRoot) },
                    onAllThreads = { nav.open(eu.threedns.meshup.ui.nav.ChatThreads(conversationId)) },
                    onSearch = { vm.searchQuery.value = "" },
                )
            } else {
                TopAppBar(
                    navigationIcon = {
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable { nav.back() }
                                .padding(start = 4.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back))
                            Spacer(Modifier.width(2.dp))
                            Box {
                                if (storyRing != null && storyKey != null && !header.isGroup) {
                                    StoryRingAvatar(header.avatarPath, header.title, conversationId, storyRing, 42.dp, onClick = { nav.open(StoryViewer(storyKey)) })
                                } else {
                                    Avatar(
                                        header.avatarPath,
                                        40.dp,
                                        group = header.isGroup,
                                        name = header.title,
                                        colorKey = conversationId,
                                        icon = if (header.isBroadcast) Icons.Filled.Campaign else null,
                                    )
                                }
                                if ((conversation?.disappearingMs ?: 0) > 0) {
                                    Icon(
                                        Icons.Outlined.Timer,
                                        stringResource(R.string.chat_disappearing_messages),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .size(16.dp)
                                            .background(MaterialTheme.colorScheme.surface, CircleShape)
                                            .padding(1.dp),
                                    )
                                }
                            }
                        }
                    },
                    title = {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    when {
                                        isNetwork -> nav.open(eu.threedns.meshup.ui.nav.NetInfo(conversationId))
                                        isGroup -> nav.open(GroupInfo(conversationId))
                                        isBroadcast -> nav.open(BroadcastInfo(conversationId))
                                        else -> conversation?.peerKey?.let { nav.open(ContactInfo(it)) }
                                    }
                                }
                                .padding(start = 6.dp),
                        ) {
                            // Eigene Zeilenhöhen: Die App-Leiste gibt sonst 28 sp vor, das reißt Name und Status auseinander.
                            Text(
                                header.title,
                                fontSize = 20.sp,
                                lineHeight = 24.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (header.subtitle.isNotEmpty()) {
                                Text(
                                    header.subtitle,
                                    fontSize = 13.sp,
                                    lineHeight = 16.sp,
                                    color = if (header.typing) colors.unreadBadge else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    actions = {
                        if (radioAvailable(conversation, peer?.blocked == true)) RadioActionButton(radioOpen) { radioOpen = !radioOpen }
                        if (isNetwork) {
                            // Netz-Chat: Anruf über die Bridge, wo sie und der Chat es können – Video nur mit caps.call.video.
                            // Erst fragen, dann anrufen – wie ein Anruf aus dem Verlauf; ein Versehen klingelte sonst gleich beim Gegenüber.
                            if (netVideoCallable || netCallable) {
                                CallPill {
                                    if (netVideoCallable) {
                                        IconButton(onClick = { confirmCall = true }) {
                                            Icon(Icons.Outlined.Videocam, stringResource(R.string.net_video_call_action, netLabel.orEmpty()))
                                        }
                                    }
                                    if (netCallable) {
                                        IconButton(onClick = { confirmCall = false }) {
                                            Icon(Icons.Outlined.Call, stringResource(R.string.net_call_action, netLabel.orEmpty()))
                                        }
                                    }
                                }
                            }
                        } else if (isBroadcast || isBridgeChat) {
                            // Broadcast-Listen und die Bridge selbst: keine Anrufe.
                        } else if (!isGroup) {
                            val callTint = if (header.online) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                            // Erst fragen („Anna anrufen?“), dann anrufen – wie ein Anruf aus dem Verlauf. Ein versehentliches
                            // Antippen neben dem Menü klingelte sonst sofort beim Gegenüber.
                            CallPill {
                                IconButton(onClick = { confirmCall = true }) {
                                    Icon(Icons.Outlined.Videocam, stringResource(R.string.video_call), tint = callTint)
                                }
                                IconButton(onClick = { confirmCall = false }) {
                                    Icon(Icons.Outlined.Call, stringResource(R.string.chat_voice_call), tint = callTint)
                                }
                            }
                        } else if (conversation?.active == true && !vm.isAnonymous && !groupCallsOff) {
                            CallPill {
                                IconButton(onClick = { groupCallDialog = true }) {
                                    Icon(Icons.Outlined.AddIcCall, stringResource(R.string.call_group_call))
                                }
                            }
                        }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                // Ungelesenes in Threads (data.Threads): ein Punkt am ⋮, die Zahl steht an „Threads“.
                                androidx.compose.material3.BadgedBox(
                                    badge = { if (threadUnread > 0) Badge(containerColor = colors.unreadBadge, contentColor = colors.onUnreadBadge) },
                                ) { Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_menu)) }
                            }
                            MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                // „Threads“ wie bei Element: alle Threads des Chats, mit der Zahl ungelesener Thread-Nachrichten.
                                if (threadsAllowed || threadsByRoot.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.threads_menu)) },
                                        trailingIcon = if (threadUnread > 0) {
                                            { Badge(containerColor = colors.unreadBadge, contentColor = colors.onUnreadBadge) { Text("$threadUnread") } }
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            menu = false
                                            nav.open(eu.threedns.meshup.ui.nav.ChatThreads(conversationId))
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                when {
                                                    isNetwork -> R.string.net_chat_info
                                                    isGroup -> R.string.chat_menu_group_info
                                                    isBroadcast -> R.string.bc_info
                                                    else -> R.string.chat_menu_view_contact
                                                },
                                            ),
                                        )
                                    },
                                    onClick = {
                                        menu = false
                                        when {
                                            isNetwork -> nav.open(eu.threedns.meshup.ui.nav.NetInfo(conversationId))
                                            isGroup -> nav.open(GroupInfo(conversationId))
                                            isBroadcast -> nav.open(BroadcastInfo(conversationId))
                                            else -> conversation?.peerKey?.let { nav.open(ContactInfo(it)) }
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.chat_search)) },
                                    onClick = {
                                        menu = false
                                        vm.searchQuery.value = ""
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.chat_menu_media)) },
                                    onClick = { menu = false; nav.open(MediaGallery(conversationId, header.title)) },
                                )
                                // Bitte um den Live-Standort: nur im Einzelchat, nicht bei Blockierten.
                                if (!isGroup && !isBroadcast && peer != null && peer?.blocked == false) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.locreq_request)) },
                                        onClick = { menu = false; requestLiveLocation() },
                                    )
                                }
                                // Broadcast-Listen: Es gilt die Nachrichtendauer jedes Einzelchats, und es kommt nichts herein.
                                // Netz-Chats: Der Timer kommt aus dem Netz (Umstellen folgt später).
                                if (!isBroadcast) {
                                    if (!isNetwork) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.chat_disappearing_messages)) },
                                            onClick = { menu = false; timerDialog = true },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (conversation?.muted == true) R.string.chat_menu_unmute else R.string.chat_menu_mute)) },
                                        onClick = { menu = false; vm.setMuted(conversation?.muted != true) },
                                    )
                                }
                                DropdownMenuItem(text = { Text(stringResource(R.string.export_chat)) }, onClick = { menu = false; chatExport.open() })
                                DropdownMenuItem(text = { Text(stringResource(R.string.chat_menu_clear)) }, onClick = { menu = false; confirmClear = true })
                                if (!isGroup && !isBroadcast && !isNetwork) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (peer?.blocked == true) R.string.chat_menu_unblock else R.string.chat_menu_block)) },
                                        onClick = { menu = false; if (peer?.blocked == true) vm.setBlocked(false) else confirmBlock = true },
                                    )
                                }
                                // Netz-Einzelchat: im Netz blockieren bzw. freigeben (Bridge-Link 1.21).
                                if (isNetwork && netBlock.options.action) {
                                    DropdownMenuItem(
                                        text = { Text(eu.threedns.meshup.ui.networks.netBlockLabel(netBlock, withName = false)) },
                                        enabled = !netBlock.busy,
                                        onClick = { menu = false; netBlock.toggle() },
                                    )
                                }
                            }
                        }
                    },
                    // Leiste in der Farbe des Chats: eine durchgehende Fläche (M3 Expressive).
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.wallpaper),
                )
            }
        },
    ) { padding ->
        // Hintergrund randlos: auch unter der Navigationsleiste und im Querformat seitlich unter Leiste und
        // Kamera-Aussparung – nur nicht unter der oberen Leiste. Verlauf und Eingabe bleiben in den sicheren Rändern.
        Box(
            Modifier
                .padding(top = padding.calculateTopPadding())
                .fillMaxSize()
                .chatBackdrop(backdrop),
        )
        Box(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .fillMaxSize()
                .onGloballyPositioned { chatOrigin = it.positionInRoot() },
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .imePadding(),
            ) {
                if (!inThread && !isGroup && peer != null && peer?.saved == false && peer?.blocked == false) {
                    UnknownBanner(onAdd = { vm.addContact() }, onBlock = { confirmBlock = true })
                }
                anonymousName?.let { AnonymousBanner(it) }
                // Abwesenheit des Gegenübers (data.Away): kleines Banner, nur solange sie läuft.
                if (!isGroup && !inThread) {
                    val away = remember(peer?.awayAt, peer?.awayUntil) { peer?.away() }
                    if (away != null && away.activeAt(rememberAwayClock(away))) AwayBanner(header.title, away)
                }
                if (!inThread) eu.threedns.meshup.ui.settings.AssistantBanner(conversation)
                if (!inThread) RadioSpeakingBanner(conversationId)
                ReadAloudBar(conversationId)
                if (isGroup && !inThread) {
                    ongoingCall?.let { call ->
                        GroupCallBanner(call.participants.size, call.video) {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                joinGroupCall()
                            } else {
                                joinMicPermission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    }
                }
                AnimatedVisibility(
                    visible = pins.isNotEmpty() && !inThread,
                    enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                    exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                ) {
                    val shown = pinIndex.coerceIn(0, (pins.size - 1).coerceAtLeast(0))
                    PinnedBar(
                        pins = pins,
                        index = shown,
                        myKey = vm.selfKey,
                        canUnpin = vm.canPin,
                        onOpen = { row ->
                            scope.launch { scrollTo(row.message.id, flash = true) }
                            // Wie bei WhatsApp: nach dem Sprung zeigt die Leiste die nächste (ältere) angepinnte.
                            if (pins.size > 1) pinIndex = (shown + 1) % pins.size
                        },
                        onUnpin = { row -> vm.setPinned(row.message.id, 0) },
                    )
                }
                // Liste mit dem schwebenden Datum oben (nur beim Scrollen, wie bei Element X) – unter
                // Leiste, Bannern und angepinnten Nachrichten.
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    // GIFs: Autoplay einmal hier gelesen und ein kleiner Pool von Playern für alle Blasen (GifViews).
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalGifAutoplay provides settings.gifAutoplay,
                        LocalGifPlayers provides gifPlayers,
                        LocalNetPolls provides netPolls,
                        LocalBusyBackdrop provides (backdrop.imagePath != null),
                    ) {
                        LazyColumn(
                            state = listState,
                            reverseLayout = true,
                            // Kurze Chats wie bei WhatsApp von oben: Verschlüsselungshinweis oben, Nachrichten darunter.
                            verticalArrangement = Arrangement.Top,
                            // Tippt jemand, rückt der Verlauf für die Punkte-Blase (TypingBubble) nach oben.
                            contentPadding = PaddingValues(top = 8.dp, bottom = 8.dp + typingSpace),
                            modifier = Modifier
                                .fillMaxSize()
                                .onGloballyPositioned { listArea = Rect(it.positionInRoot(), it.size.toSize()) },
                        ) {
                            items(items, key = { it.key }, contentType = { it.contentType }) { item ->
                                // Neue Einträge blenden weich ein, die übrigen gleiten an ihren Platz (etwa wenn eine gesendete Nachricht unten
                                // dazukommt oder eine Zeit unter einer Blase auf- bzw. zugeht).
                                Box(
                                    Modifier.animateItem(
                                        // Erst, wenn die übrigen schon ein Stück weg sind – sonst läge die neue Blase kurz über der alten Zeit.
                                        fadeInSpec = tween(ITEM_FADE_MS, delayMillis = ITEM_FADE_DELAY_MS),
                                        // Ohne Nachschwingen: Ein federndes Überschießen ließ den Verlauf beim Senden kurz schaukeln.
                                        placementSpec = spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = Spring.StiffnessMedium,
                                            visibilityThreshold = IntOffset.VisibilityThreshold,
                                        ),
                                        fadeOutSpec = tween(ITEM_FADE_MS),
                                    ),
                                ) {
                                    when (item) {
                                        is ChatItem.Msg -> {
                                            val row = item.row
                                            val m = row.message
                                            val ids = item.ids
                                            fun toggle() {
                                                selection = if (ids.any { it in selection }) selection - ids.toSet() else selection + ids
                                            }
                                            val faces = remember(ids, readFaces) { readFaces(ids) }
                                            if (m.kind == MessageKind.SYSTEM) {
                                                // „… hat eine Nachricht angepinnt“: Antippen springt zur Nachricht.
                                                val target = m.replyToId
                                                Column(Modifier.fillMaxWidth()) {
                                                    CenterChip(
                                                        m.text ?: "",
                                                        system = true,
                                                        onClick = target?.let { id -> { scope.launch { scrollTo(id, flash = true) } } },
                                                    )
                                                    if (faces.isNotEmpty()) {
                                                        ReadMarksRow(faces, onClick = { readMarksFor = ids }, modifier = Modifier.align(Alignment.End).padding(end = 8.dp))
                                                    }
                                                }
                                            } else {
                                                MessageItem(
                                                    row = row,
                                                    videoNotes = videoNotes,
                                                    mentions = mentionLookup,
                                                    first = item.first,
                                                    last = item.last,
                                                    showSender = item.showSender,
                                                    selected = ids.any { it in selection },
                                                    flash = flashId != null && item.has(flashId),
                                                    album = item.album,
                                                    albumFiles = if (item.album != null) fileStates else emptyMap(),
                                                    myKey = vm.selfKey,
                                                    myAvatar = if (anonymousName != null) null else myAvatar,
                                                    myName = anonymousName ?: myName,
                                                    senderAvatar = senderAvatars[m.senderKey],
                                                    playback = playback,
                                                    voiceHeard = m.id in heardVoice,
                                                    file = m.fileId?.let { id -> fileStates[id]?.withLive(transferStates[id]) },
                                                    transfer = m.fileId?.let { transferStates[it] },
                                                    reactions = if (item.album != null) remember(ids, reactions) { ids.flatMap { reactions[it].orEmpty() } } else reactions[m.id].orEmpty(),
                                                    highlight = searchQuery,
                                                    avatarGutter = isGroup || netGroup,
                                                    poll = polls[m.id],
                                                    pollVotes = pollVotes[m.id].orEmpty(),
                                                    pollPerson = pollPerson,
                                                    // Nur ein Status, den man noch öffnen kann; sonst zeigt das Zitat „nicht mehr verfügbar“.
                                                    story = if (m.kind == MessageKind.STORY) {
                                                        sharedStory(m)
                                                    } else {
                                                        m.storyId?.let { stories[it] }?.takeIf {
                                                            StoryQuotes.target(it, m.outgoing, vm.myKey, peer?.blocked == true, System.currentTimeMillis()) is StoryQuoteTarget.Open
                                                        }
                                                    },
                                                    storyAuthor = if (m.kind == MessageKind.STORY) {
                                                        sharedStory(m)?.authorKey?.let { key ->
                                                            val c = contactsByKey[key]
                                                            when {
                                                                key == vm.myKey -> PollPerson(ownStoryLabel, myAvatar, key, avatarName = myName)
                                                                c != null -> PollPerson(c.displayName(), c.avatarPath, key)
                                                                else -> PollPerson("~" + key.take(8), null, key)
                                                            }
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                    onBounds = if (item.key == barKey) { bounds -> reportBubble(item.key, bounds) } else null,
                                                    // Wurzel eines Threads (data.Threads): Zusammenfassung darunter wie bei Element.
                                                    thread = item.thread,
                                                    threadSender = item.thread?.let { t -> if (t.lastOutgoing) you else t.lastSenderName ?: header.title },
                                                    readMarks = faces,
                                                vanishing = vanishing.isNotEmpty() && ids.any { it in vanishing },
                                                    threadAvatar = item.thread?.let { t ->
                                                        when {
                                                            t.lastOutgoing -> if (anonymousName != null) null else myAvatar
                                                            isGroup || netGroup -> senderAvatars[t.lastSenderKey]
                                                            else -> header.avatarPath
                                                        }
                                                    },
                                                    locating = locatingRequest == m.id,
                                                    netProblem = m.fileId?.takeIf { isNetwork }?.let { mediaProblems[it] },
                                                    onNetRequest = m.fileId?.let { id -> { vm.requestNetMedia(id) } },
                                                    actions = BubbleActions(
                                                        network = netLabel,
                                                        netCallBack = netCallable,
                                                        onClick = { if (selection.isNotEmpty()) toggle() },
                                                        onLongClick = {
                                                            selection = selection + ids
                                                            reactionBarHidden = false
                                                        },
                                                        onAlbumItem = { id ->
                                                            val part = item.album?.firstOrNull { it.message.id == id }?.message
                                                            val partFile = part?.fileId?.let { fileStates[it] }
                                                            when {
                                                                selection.isNotEmpty() -> toggle()
                                                                // Nie vorbereitet: Es gibt nichts zu zeigen, nur „Erneut senden“ oder „Löschen“.
                                                                part != null && eu.threedns.meshup.data.ChatRepository.isUnsent(part) -> failedIds = listOf(id)
                                                                // Datei, die die Lightbox nicht zeigt: wie im Chat öffnen statt dort ein anderes Medium.
                                                                part?.fileId != null && partFile != null && !LightboxRules.shows(part.kind, part.mediaPath, partFile.mime) ->
                                                                    openFile(part.fileId, partFile, part.id)
                                                                else -> nav.open(MediaViewer(conversationId, id))
                                                            }
                                                        },
                                                        onReply = { if (!m.deleted && m.kind != MessageKind.CALL && canReply) replyTo = row },
                                                        // Nach links wischen = bearbeiten (abschaltbar), nicht während der Auswahl.
                                                        onEdit = if (settings.swipeToEdit && selection.isEmpty() && item.album == null && editable(m)) {
                                                            { startEdit(row) }
                                                        } else {
                                                            null
                                                        },
                                                        onImage = {
                                                            if (selection.isNotEmpty()) {
                                                                toggle()
                                                            } else if (eu.threedns.meshup.data.ChatRepository.isUnsent(m)) {
                                                                failedIds = listOf(m.id)
                                                            } else if (isSticker(m)) {
                                                                // Sticker: Blatt mit dem Sticker groß und „Zu Favoriten“.
                                                                stickerSheetFor = m.id
                                                            } else if (m.mediaPath != null) {
                                                                nav.open(MediaViewer(conversationId, m.id))
                                                            }
                                                        },
                                                        onQuote = { m.replyToId?.let { id -> scope.launch { scrollTo(id, flash = true) } } },
                                                        onTogglePlay = { vm.togglePlay(row)?.let { msg -> scope.launch { snackbar.showSnackbar(msg) } } },
                                                        onSeek = { f -> vm.seek(row, f)?.let { msg -> scope.launch { snackbar.showSnackbar(msg) } } },
                                                        onSpeed = { vm.cycleSpeed(row) },
                                                        // Beim Album alle fehlgeschlagenen Teile, nicht nur den ersten.
                                                        onFailed = {
                                                            if (selection.isNotEmpty()) {
                                                                toggle()
                                                            } else {
                                                                failedIds = (item.album?.map { it.message } ?: listOf(m))
                                                                    .filter { eu.threedns.meshup.data.ChatRepository.isFailed(it) }.map { it.id }
                                                                    .ifEmpty { null }
                                                            }
                                                        },
                                                        onCallBack = {
                                                            when {
                                                                // Anruf aus einem anderen Netz: über die Bridge zurückrufen, sonst nur am Handy – ein Videoanruf
                                                                // als Videoanruf, wo die Bridge Video kann.
                                                                isNetwork && netCallable -> scope.launch { confirmCall = netVideoCallable && vm.wasVideoCall(m.id) }
                                                                isNetwork -> scope.launch {
                                                                    snackbar.showSnackbar(resources.getString(R.string.net_call_back_hint, netLabel.orEmpty()))
                                                                }
                                                                !isGroup -> scope.launch { confirmCall = vm.wasVideoCall(m.id) }
                                                                groupCallsOff -> scope.launch { snackbar.showSnackbar(resources.getString(R.string.group_calls_off_hint)) }
                                                                else -> groupCallDialog = true
                                                            }
                                                        },
                                                        onFileOpen = {
                                                            if (selection.isNotEmpty()) {
                                                                selection = if (m.id in selection) selection - m.id else selection + m.id
                                                            } else if (eu.threedns.meshup.data.ChatRepository.isUnsent(m)) {
                                                                failedIds = listOf(m.id)
                                                            } else {
                                                                m.fileId?.let { id -> openFile(id, fileStates[id], m.id) }
                                                            }
                                                        },
                                                        onFileToggle = {
                                                            val id = m.fileId
                                                            val f = id?.let { fileStates[it] }
                                                            when {
                                                                id == null || f == null -> Unit
                                                                vm.isAnonymous -> scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_anonymous_files)) }
                                                                f.wanted -> vm.pauseDownload(id)
                                                                else -> vm.download(id)
                                                            }
                                                        },
                                                        onFileSave = {
                                                            if (selection.isNotEmpty()) toggle() else m.fileId?.let { id -> scope.launch { snackbar.showSnackbar(vm.saveFile(id)) } }
                                                        },
                                                        onFileOpenWith = { if (selection.isNotEmpty()) toggle() else m.fileId?.let { id -> openAudioWith(id, fileStates[id]) } },
                                                        onLink = { url -> if (selection.isEmpty()) openUrl(url) },
                                                        onLocation = {
                                                            if (selection.isNotEmpty()) {
                                                                selection = if (m.id in selection) selection - m.id else selection + m.id
                                                            } else {
                                                                nav.open(LocationView(m.id))
                                                            }
                                                        },
                                                        onStopLive = { vm.stopLive(m.id) },
                                                        onReactions = { reactionsFor = ids.firstOrNull { reactions[it].orEmpty().isNotEmpty() } ?: m.id },
                                                        // Chips unter der Blase: reagieren wie über die Leiste – beim Album auf den Teil mit der eigenen Reaktion.
                                                        onReact = if (canReactTo(m)) {
                                                            { emoji -> vm.react(ids.firstOrNull { id -> reactions[id]?.any { it.reactorKey == vm.selfKey } == true } ?: ids.first(), emoji) }
                                                        } else {
                                                            null
                                                        },
                                                        onAddReaction = if (canReactTo(m)) {
                                                            { emojiPickerFor = ids.firstOrNull { id -> reactions[id]?.any { it.reactorKey == vm.selfKey } == true } ?: ids.first() }
                                                        } else {
                                                            null
                                                        },
                                                        onReadMarks = { readMarksFor = ids },
                                                        onForward = if (selection.isEmpty() && eu.threedns.meshup.data.ChatRepository.isForwardable(m)) {
                                                            { nav.open(Forward(ids, conversationId)) }
                                                        } else {
                                                            null
                                                        },
                                                        // Große Netz-Gruppen kommen mit gekürzter (bzw. ohne) Mitgliederliste: Absender im Netz
                                                        // öffnen ihre Info trotzdem.
                                                        onAvatar = (
                                                            members.firstOrNull { it.memberKey == m.senderKey }?.takeIf { !it.anonymous }?.memberKey
                                                                ?: m.senderKey.takeIf { netGroup && !m.outgoing && eu.threedns.meshup.networks.NetIds.isExternal(it) }
                                                            )
                                                            ?.takeIf { (isGroup || netGroup) && selection.isEmpty() }
                                                            ?.let { key -> { openMember(key) } },
                                                        // Während der Auswahl markiert Antippen die Nachricht, statt abzustimmen.
                                                        onVote = { choices -> if (selection.isEmpty()) vm.vote(m.id, choices) else toggle() },
                                                        onPollDetails = { if (selection.isEmpty()) pollDetailsFor = m.id else toggle() },
                                                        onViewOnce = {
                                                            when {
                                                                selection.isNotEmpty() -> toggle()
                                                                m.outgoing -> scope.launch { snackbar.showSnackbar(Strings.get(R.string.vo_own)) }
                                                                else -> scope.launch {
                                                                    if (vm.openViewOnce(m.id)) {
                                                                        viewOnceOpen = m
                                                                    } else {
                                                                        snackbar.showSnackbar(Strings.get(R.string.vo_already_opened))
                                                                    }
                                                                }
                                                            }
                                                        },
                                                        // Wie bei WhatsApp: den beantworteten Status öffnen (eigenen mit Aufrufen und Likes),
                                                        // solange es ihn gibt; zurück geht es wieder in den Chat.
                                                        onStoryQuote = {
                                                            val target = if (m.kind == MessageKind.STORY) {
                                                                // Geteilter Status: öffnen, solange er hier liegt (also für mich freigegeben war).
                                                                sharedStory(m)?.let { StoryQuoteTarget.Open(it.authorKey, it.id) }
                                                            } else {
                                                                m.storyId?.let { id ->
                                                                    StoryQuotes.target(stories[id], m.outgoing, vm.myKey, peer?.blocked == true, System.currentTimeMillis())
                                                                }
                                                            }
                                                            when {
                                                                selection.isNotEmpty() -> toggle()
                                                                target is StoryQuoteTarget.Open -> nav.open(StoryViewer(target.authorKey, storyId = target.storyId))
                                                                else -> scope.launch { snackbar.showSnackbar(Strings.get(R.string.story_unavailable)) }
                                                            }
                                                        },
                                                        // Bitte um den Live-Standort: nicht während der Auswahl und nicht bei Blockierten.
                                                        onShareLocation = if (selection.isEmpty() && peer?.blocked != true) {
                                                            { shareRequestFor = m.id }
                                                        } else {
                                                            null
                                                        },
                                                        onDeclineLocation = if (selection.isEmpty() && peer?.blocked != true) {
                                                            { vm.declineLocationRequest(m.id) }
                                                        } else {
                                                            null
                                                        },
                                                        selecting = selection.isNotEmpty(),
                                                        onPending = { if (selection.isNotEmpty()) toggle() else pendingFor = m.id },
                                                        onThread = { item.thread?.let { t -> nav.open(eu.threedns.meshup.ui.nav.ChatThread(conversationId, t.root)) } },
                                                        onNotice = { text -> scope.launch { snackbar.showSnackbar(text) } },
                                                        onOpenChat = { id, community -> if (community) nav.open(eu.threedns.meshup.ui.nav.Community(id)) else nav.openChat(id) },
                                                        inviteLinkPrefixes = inviteLinkPrefixes,
                                                    ),
                                                )
                                            }
                                        }
                                        // „Heute“ wird um Mitternacht „Gestern“ (today); formatiert nur, wenn sich Tag oder Datum ändern.
                                        is ChatItem.Day -> CenterChip(remember(item.time, today) { Format.dayHeader(item.time, today) }, heading = true)
                                        is ChatItem.Unread -> UnreadDivider(item.count)
                                        is ChatItem.ThreadHeader -> ThreadHeaderDivider(item.count)
                                        ChatItem.ThreadRootMissing -> CenterChip(stringResource(R.string.thread_root_unavailable), system = true)
                                        ChatItem.Encryption -> if (isNetwork) {
                                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                                                // Ganz oben: ältere Nachrichten werden geladen bzw. der Verlauf wird übertragen.
                                                eu.threedns.meshup.ui.networks.NetHistoryState(netSync, netBackfill)
                                                NetEncryptionNotice(conversation?.network) { nav.open(eu.threedns.meshup.ui.nav.NetInfo(conversationId)) }
                                            }
                                        } else {
                                            EncryptionNotice()
                                        }
                                    }
                                }
                            }
                        }
                    }
                    FloatingDateChip(
                        listState,
                        mark = { index ->
                            when (val item = currentItems.getOrNull(index)) {
                                is ChatItem.Msg -> FloatingDate.Slot(0, 0, item.row.message.timestamp)
                                is ChatItem.Day -> FloatingDate.Slot(0, 0, item.time, separator = true)
                                else -> FloatingDate.Slot(0, 0, null)
                            }
                        },
                        today = today,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                    // Tippt gerade: kleine Blase mit drei Punkten unten im Verlauf (zusätzlich zu „schreibt …“ oben).
                    androidx.compose.animation.AnimatedVisibility(
                        visible = typingShown,
                        enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
                            scaleIn(MaterialTheme.motionScheme.fastSpatialSpec(), transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 1f)),
                        exit = fadeOut() + scaleOut(transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 1f)),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 10.dp + (if (isGroup || netGroup) 40.dp else 0.dp), bottom = 8.dp),
                    ) { TypingBubble(recording = header.recording) }
                    // „@“ in Gruppen: Vorschläge direkt über dem Eingabefeld, so breit wie das Feld (ohne den Senden-Knopf).
                    if (mentionItems.isNotEmpty()) {
                        MentionSuggestions(
                            mentionItems,
                            onPick = { s ->
                                mentionQuery?.let { q -> input.insertMention(q, s.person?.id ?: Mention.ALL, s.person?.label ?: mentionAllLabel) }
                            },
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(start = 6.dp, end = 60.dp, bottom = 4.dp)
                                .fillMaxWidth(),
                        )
                    }
                    // Hinweise über dem Eingabefeld statt am unteren Rand: Dort lägen sie auf dem Mikrofon-Knopf und fingen die
                    // nächste Berührung ab – nach „Halte gedrückt …“ ließ sich ein paar Sekunden lang nicht aufnehmen.
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                }

                // Fortschritt beim Vorbereiten über dem Eingabefeld, mit Bewegung ein- und ausgeblendet;
                // beim Ausblenden bleibt der letzte Stand stehen, bis die Karte weg ist.
                val preparingTransition = updateTransition(preparing, label = "preparing")
                preparingTransition.AnimatedVisibility(
                    visible = { it != null },
                    enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                    exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                ) {
                    (preparingTransition.targetState ?: preparingTransition.currentState)?.let { p ->
                        PreparingCard(p, onCancel = { vm.cancelPreparing() })
                    }
                }
                if (scheduled.isNotEmpty()) ScheduledChip(scheduled, thumbOf = vm::scheduledThumb) { scheduledSheet = true }
                if (!inThread && radioOpen && radioAvailable(conversation, peer?.blocked == true)) RadioPanel(conversationId) { radioOpen = false }
                val writeNotice = if (isNetwork) eu.threedns.meshup.networks.NetWriteAccess.notice(conversation, inThread = inThread) else null
                when {
                    // Auswahl: Die schwebende Leiste (unten) steht an der Stelle des Eingabefelds.
                    selection.isNotEmpty() -> Spacer(Modifier.fillMaxWidth().height(68.dp))
                    // Hinweise statt der Eingabe – alle in derselben Pille an der Stelle des Eingabefelds (BottomNotice).
                    !isGroup && peer?.blocked == true -> BottomNotice(stringResource(R.string.chat_blocked_notice), Icons.Outlined.Block) { vm.setBlocked(false) }
                    // Kontakt im Netz blockiert (Bridge-Link 1.21): wie oben, Freigeben nur, wo die Bridge es kann.
                    isNetwork && netBlock.options.notice -> BottomNotice(eu.threedns.meshup.ui.networks.netBlockedNotice(netBlock), Icons.Outlined.Block) { netBlock.noticeClick() }
                    broadcastNotice != null -> BottomNotice(stringResource(broadcastNotice!!), Icons.Filled.Campaign) { nav.open(NewBroadcast(editId = conversationId)) }
                    // Ankündigungen einer aufgelösten MeshUp-Community: beendet.
                    isGroup && conversation?.active == false && communityDissolved ->
                        BottomNotice(stringResource(R.string.chat_community_dissolved_notice), Icons.Outlined.PersonOff)
                    isGroup && conversation?.active == false && conversation?.groupVersion == -1L ->
                        BottomNotice(stringResource(R.string.chat_join_rejected_notice), Icons.Outlined.PersonOff)
                    isGroup && conversation?.active == false && conversation?.groupVersion == 0L ->
                        BottomNotice(stringResource(R.string.chat_waiting_notice), Icons.Outlined.HourglassTop)
                    isGroup && conversation?.active == false -> BottomNotice(stringResource(R.string.chat_not_member_notice), Icons.Outlined.PersonOff)
                    // Netz-Chats: verlassene Gruppen und Kanäle (nur lesen) – geschrieben wird dort im Netz selbst.
                    isNetwork && conversation?.active == false -> BottomNotice(stringResource(R.string.chat_not_member_notice), Icons.Outlined.PersonOff)
                    isNetwork && conversation?.netKind == "channel" -> BottomNotice(stringResource(R.string.net_channel_read_only))
                    // Schreibrechte (Bridge-Link 1.25 readonly.v1; ältere Bridges: community.v1 „nur Admins senden“): wer schreiben
                    // darf bzw. bei Matrix die Stufen (networks.NetWriteAccess).
                    isNetwork && writeNotice != null -> BottomNotice(writeNoticeText(writeNotice))
                    // MeshUp-Gruppen mit „nur Admins senden“ (Ankündigungsgruppe einer Community bzw. eingeschaltet).
                    // Format 4: Moderatoren schreiben dort wie Admins; gibt es welche, sagt der Hinweis es.
                    isGroup && conversation?.announce == true && members.none { it.memberKey == vm.selfKey && (it.admin || it.moderator) } ->
                        BottomNotice(
                            stringResource(if (members.any { it.moderator && !it.admin }) R.string.net_write_mods_only else R.string.community_admins_only_notice),
                        )
                    else -> ChatInputBar(
                        input = input,
                        enterToSend = settings.enterToSend,
                        hint = if (threadRoot != null) stringResource(R.string.thread_reply_in) else null,
                        reply = editing?.let { e ->
                            {
                                EditPreview(
                                    original = e.message.text.orEmpty(),
                                    accent = colors.unreadBadge,
                                    onClose = {
                                        editing = null
                                        setText("")
                                    },
                                )
                            }
                        } ?: replyTo?.let { r ->
                            {
                                val rm = r.message
                                val viewOnce = eu.threedns.meshup.data.ChatRepository.isViewOnce(rm)
                                val filePreview = if (rm.kind == MessageKind.FILE) rememberFilePreview(rm.text, rm.fileId?.let { fileStates[it] }, rm.videoNote) else null
                                // Vorschaubild wie im Zitat der Blase: Foto, Video, Videonotiz, Sticker – nie bei „Einmal ansehen“.
                                val thumb = rm.mediaPath?.takeIf { !viewOnce && (rm.kind == MessageKind.IMAGE || rm.kind == MessageKind.FILE || rm.sticker != null) }
                                Box(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp)) {
                                    ReplyPreview(
                                        name = nameFor(r),
                                        text = if (rm.sticker != null) stickerLine(rm) else when (rm.kind) {
                                            MessageKind.IMAGE -> rm.text ?: stringResource(R.string.chat_photo)
                                            MessageKind.VOICE -> stringResource(R.string.chat_voice_message_duration, Format.duration(rm.mediaDuration))
                                            MessageKind.LOCATION -> stringResource(R.string.chat_location)
                                            MessageKind.POLL -> rm.text.orEmpty()
                                            MessageKind.LOCATION_REQUEST ->
                                                stringResource(if (rm.outgoing) R.string.locreq_preview_out else R.string.locreq_preview_in)
                                            MessageKind.FILE -> filePreview?.text.orEmpty()
                                            // „👤 Name“ bzw. „📅 Titel“.
                                            MessageKind.CONTACT, MessageKind.EVENT -> eu.threedns.meshup.cards.Cards.preview(rm.kind, rm.text, rememberTexts()).orEmpty()
                                            else -> rm.text ?: ""
                                        },
                                        icon = if (rm.sticker != null) null else replyIcon(rm.kind, filePreview?.type, thumb != null),
                                        thumbPath = thumb,
                                        thumbCircle = rm.videoNote,
                                        thumbFit = rm.sticker != null,
                                        onClose = { replyTo = null },
                                        format = formatsText(rm.kind),
                                    )
                                }
                            }
                        },
                        preview = linkPreview?.takeIf { editing == null }?.let { p -> { DraftLinkPreview(p, onClose = { vm.dismissPreview() }) } },
                        recordMode = recordMode,
                        recordElapsed = { recElapsed.value },
                        recordLevels = { recLevels.value },
                        onSend = {
                            val target = editing
                            val out = finishText()
                            if (target != null) {
                                if (out.isNotBlank()) {
                                    vm.editMessage(target.message.id, out, input.mentions) { problem ->
                                        if (problem != null) scope.launch { snackbar.showSnackbar(problem) }
                                    }
                                    editing = null
                                    setText("")
                                }
                            } else if (out.isNotBlank()) {
                                vm.sendText(out, replyTo?.message?.id, input.mentions)
                                setText("")
                                replyTo = null
                            }
                        },
                        onAttach = { attachSheet = true },
                        onCamera = { openCamera() },
                        onEmoji = {
                            if (emojiPanel) {
                                emojiPanel = false
                                runCatching { inputFocus.requestFocus() }
                                keyboard?.show()
                            } else {
                                keyboard?.hide()
                                emojiPanel = true
                            }
                        },
                        emojiOpen = emojiPanel,
                        onInputTap = { emojiPanel = false },
                        editing = editing != null,
                        focusRequester = inputFocus,
                        voiceViewOnce = voiceViewOnce,
                        onVoiceViewOnce = if (eu.threedns.meshup.data.ViewOnce.Kind.VOICE !in viewOnceKinds) null else { v: Boolean -> voiceViewOnce = v },
                        onSchedule = { scheduleDraft = Triple(finishText(), replyTo?.message?.id, input.mentions) },
                        // Bild bzw. GIF von der Tastatur: gleich senden (GIFs unverändert, siehe ChatViewModel.sendMedia).
                        onKeyboardMedia = if (isNetwork && !netCaps.visualMedia) null else { uri ->
                            vm.sendMedia(uri, video = false, quality = MediaQuality.entries.getOrNull(settings.mediaQuality) ?: MediaQuality.MEDIUM, caption = null, replyTo = replyTo?.message?.id, onError = { msg -> scope.launch { snackbar.showSnackbar(msg) } })
                            replyTo = null
                        },
                        // Netz-Chats: Anhänge, Kamera und Sprachnachrichten, soweit das Netz sie laut Fähigkeiten annimmt
                        // („einmal anhören“ nur mit viewoncesend.v1 und „voice“ in viewOnceKinds, siehe voiceViewOnce); ein
                        // Netz nur für Text (etwa Snapchat) zeigt nur Senden.
                        textOnly = false,
                        allowAttach = !isNetwork || netAttach,
                        allowCamera = !isNetwork || netCaps.visualMedia,
                        allowVoice = !isNetwork || netCaps.voice,
                        record = RecordCallbacks(
                            onStart = {
                                voiceViewOnce = false
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                    micPermission.launch(Manifest.permission.RECORD_AUDIO)
                                    false
                                } else if (vm.startRecording(
                                        onLimit = {
                                            vm.stopRecording(send = true, replyTo = replyTo?.message?.id, viewOnce = voiceViewOnce)
                                            recordMode = RecordMode.IDLE
                                            voiceViewOnce = false
                                            replyTo = null
                                            scope.launch { snackbar.showSnackbar(Strings.get(R.string.voicefile_limit_sent)) }
                                        },
                                        // Hinweis beim Aufnehmen: kurz vor der Höchstdauer (als Pseudonym ~3 Minuten).
                                        onNearLimit = { left, limit ->
                                            scope.launch { snackbar.showSnackbar(Strings.get(R.string.voicefile_near_limit, left, Format.duration(limit))) }
                                        },
                                    )
                                ) {
                                    recordMode = RecordMode.HOLDING
                                    true
                                } else {
                                    scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_recording_failed)) }
                                    false
                                }
                            },
                            onCancel = {
                                vm.stopRecording(send = false, replyTo = null)
                                recordMode = RecordMode.IDLE
                                voiceViewOnce = false
                            },
                            onSend = {
                                val tooShort = recElapsed.value < 700
                                vm.stopRecording(send = true, replyTo = replyTo?.message?.id, viewOnce = voiceViewOnce && recordMode == RecordMode.LOCKED)
                                recordMode = RecordMode.IDLE
                                voiceViewOnce = false
                                if (tooShort) {
                                    scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_hold_to_record)) }
                                } else {
                                    replyTo = null
                                }
                            },
                            onLock = { recordMode = RecordMode.LOCKED },
                        ),
                    )
                }
                // Emoji-Fach an Stelle der Tastatur, wie bei WhatsApp.
                if (emojiPanel) {
                    ChatEmojiPanel(
                        // An der Cursorstelle (ersetzt eine Auswahl); zählt wie Getipptes (Linkvorschau, „schreibt …“).
                        onEmoji = { emoji ->
                            input.edit {
                                // this.: „selection“ allein wäre die Auswahl von Nachrichten im Chat.
                                val start = this.selection.min
                                replace(start, this.selection.max, emoji)
                                this.selection = TextRange(start + emoji.length)
                            }
                        },
                        // Gleich nach dem Ersetzen holt auch diese Rücktaste das Emoticon zurück.
                        onBackspace = { input.edit { deleteBeforeCursor() } },
                        // Im Querformat niedriger (wie die Tastatur dort), sonst bliebe kein Platz für den Verlauf.
                        height = windowShape.panelHeight(300.dp),
                        modifier = Modifier.navigationBarsPadding(),
                        // Sticker-Reiter: wo Fotos gehen (Netz-Chats nur mit Bildern; die Bridge schickt dort notfalls ein Bild).
                        stickers = if (!isNetwork || netCaps.images) {
                            StickerTabActions(
                                onSend = { sticker ->
                                    val reply = replyTo?.message?.id
                                    replyTo = null
                                    scope.launch {
                                        val sent = runCatching { container.stickers.send(conversationId, sticker.id, reply, threadRoot) }
                                        if (sent.getOrNull() == null) {
                                            snackbar.showSnackbar(sent.exceptionOrNull()?.message ?: Strings.get(R.string.sticker_error_send))
                                        }
                                    }
                                },
                                onCreate = { uri -> nav.open(eu.threedns.meshup.ui.nav.StickerEditor(uri.toString(), conversationId, replyTo?.message?.id, threadRoot)) },
                                onMessage = { text -> scope.launch { snackbar.showSnackbar(text) } },
                                // Eigenes Paket in diesen Chat teilen (Paketkarte) – nicht in Netz-Chats: WhatsApp & Co. kennen das nicht.
                                onSharePack = if (!isNetwork) {
                                    { pack ->
                                        val reply = replyTo?.message?.id
                                        replyTo = null
                                        scope.launch {
                                            val sent = runCatching { container.stickers.sharePack(conversationId, pack.pack.id, reply, threadRoot) }
                                            if (sent.getOrNull() == null) {
                                                snackbar.showSnackbar(sent.exceptionOrNull()?.message ?: Strings.get(R.string.sticker_pack_error_share))
                                            }
                                        }
                                    }
                                } else {
                                    null
                                },
                            )
                        } else {
                            null
                        },
                    )
                }
            }

            // Reaktionsleiste wie bei WhatsApp an der lange gedrückten Nachricht (bzw. am ganzen Album).
            val selectedMessage = selectedItem?.row?.message
            val barMessage = barItem?.row?.message
            // Beim Album zählt die eigene Reaktion auf irgendeinen Teil; neu reagiert wird auf das Album (ersten Teil).
            val ownReaction = barItem?.ids?.firstNotNullOfOrNull { id ->
                reactions[id]?.firstOrNull { it.reactorKey == vm.selfKey }?.let { id to it.emoji }
            }
            val reactTarget = ownReaction?.first ?: barMessage?.id
            AnchoredReactionBar(
                visible = selectedMessage != null && !reactionBarHidden && bubbleOnScreen && !selectedMessage.deleted &&
                    selectedMessage.kind != MessageKind.SYSTEM && selectedMessage.kind != MessageKind.CALL &&
                    !(isGroup && conversation?.active == false) && !isBroadcast && (!isNetwork || netCaps.reaction),
                bubble = {
                    barBubble?.takeIf { barKey == null || it.first == barKey }?.second?.translate(-chatOrigin)
                },
                area = { listArea?.translate(-chatOrigin) },
                alignEnd = barMessage?.outgoing == true,
                current = ownReaction?.second,
                onPick = { emoji ->
                    reactTarget?.let { vm.react(it, emoji) }
                    selection = emptySet()
                },
                onMore = {
                    emojiPickerFor = reactTarget
                    selection = emptySet()
                },
                modifier = Modifier.matchParentSize(),
            )

            // Weiter oben im Verlauf: Pfeil nach unten, mit der Zahl der inzwischen angekommenen (noch ungelesenen) Nachrichten.
            AnimatedVisibility(
                visible = !following && selection.isEmpty(),
                enter = scaleIn(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
                exit = scaleOut() + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .imePadding()
                    .padding(end = 12.dp, bottom = 80.dp),
            ) {
                Box {
                    // M3 Expressive: abgerundetes Quadrat in der Farbe eingehender Blasen, die Zahl als Badge oben rechts.
                    SmallFloatingActionButton(
                        onClick = { scope.launch { listState.animateScrollToItem(0) } },
                        containerColor = colors.bubbleIn,
                        contentColor = colors.onBubble,
                        shape = RoundedCornerShape(14.dp),
                    ) { Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.chat_scroll_to_bottom)) }
                    // Nur, was hier ungelesen ist (data.Threads): in der Haupt-Timeline ohne die Thread-Antworten, im Thread seine.
                    val unread = if (inThread) {
                        threadsByRoot[threadRoot]?.unread ?: 0
                    } else {
                        ((conversation?.unreadCount ?: 0) - threadUnread).coerceAtLeast(0)
                    }
                    if (unread > 0) {
                        Badge(
                            containerColor = colors.unreadBadge,
                            contentColor = colors.onUnreadBadge,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 4.dp, y = (-4).dp),
                        ) {
                            Text("$unread")
                        }
                    }
                }
            }
            // Auswahl: Aktionen als schwebende Leiste unten (M3 Expressive) an der Stelle des Eingabefelds.
            AnimatedVisibility(
                visible = selection.isNotEmpty(),
                enter = slideInVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 4.dp),
            ) {
                HorizontalFloatingToolbar(expanded = true, content = selectionActions)
            }
        }
    }

    pendingMedia?.let { media ->
        MediaSendDialog(
            items = media,
            // Gewählte Stufe und „Einmal ansehen“ liegen in sendDialogs: Nach einem Neustart ist der Dialog wieder wie vorher.
            initialQuality = (sendDialogs.quality.value ?: MediaQuality.entries.getOrElse(settings.mediaQuality) { MediaQuality.MEDIUM })
                .let { if (anonymousName != null && it == MediaQuality.ORIGINAL) MediaQuality.HIGH else it },
            onQualityChange = { sendDialogs.quality.value = it },
            initialViewOnce = sendDialogs.viewOnce.value,
            onViewOnceChange = { sendDialogs.viewOnce.value = it },
            source = vm,
            // Netz-Chats: „einmal ansehen“ nur, wo Bridge und Netz es annehmen (viewoncesend.v1), und nur für diese Arten.
            allowViewOnce = viewOnceKinds.isNotEmpty(),
            viewOnceKinds = viewOnceKinds,
            // Erwähnungen in der Bildunterschrift wie im Eingabefeld – nur in Gruppen und Netz-Gruppen, in denen man schreibt.
            mentionPeople = mentionPeople.takeIf { canMention },
            onItemsChange = { pendingMedia = it },
            onAddMore = {
                gallery.launch(
                    PickVisualMediaRequest(
                        if (anonymousName != null) ActivityResultContracts.PickVisualMedia.ImageOnly
                        else ActivityResultContracts.PickVisualMedia.ImageAndVideo,
                    ),
                )
            },
            onDismiss = {
                sendDialogs.closeMedia()
                shareMedia?.let { container.shareInbox.release(it) }
                shareMedia = null
            },
            // „Als Sticker“: das Foto im Sticker-Editor freistellen und von dort senden (nicht in Netz-Chats ohne Bilder).
            onSticker = if (!isNetwork || netCaps.images) {
                { item ->
                    sendDialogs.closeMedia()
                    nav.open(eu.threedns.meshup.ui.nav.StickerEditor(item.uri.toString(), conversationId, replyTo?.message?.id, threadRoot))
                }
            } else {
                null
            },
            onSend = { items, quality, viewOnce ->
                val sending = when {
                    anonymousName != null && items.any { it.video } -> {
                        scope.launch { snackbar.showSnackbar(Strings.get(R.string.album_anonymous_videos)) }
                        null
                    }
                    anonymousName != null && quality == MediaQuality.ORIGINAL && !viewOnce -> {
                        scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_anonymous_files)) }
                        null
                    }
                    else -> vm.sendAlbum(items, quality, replyTo?.message?.id, { msg -> scope.launch { snackbar.showSnackbar(msg) } }, viewOnce)
                        .also { replyTo = null }
                }
                sendDialogs.closeMedia()
                // Geteilte Kopien erst löschen, wenn das Senden sie gelesen hat.
                shareMedia?.let { container.shareInbox.release(it, sending) }
                shareMedia = null
            },
            // Langer Druck auf Senden: dieselben Teile für später – mit denselben Grenzen wie beim Senden.
            onSchedule = { items, quality, viewOnce, at ->
                val copying = when {
                    anonymousName != null && items.any { it.video } -> {
                        scope.launch { snackbar.showSnackbar(Strings.get(R.string.album_anonymous_videos)) }
                        null
                    }
                    anonymousName != null && quality == MediaQuality.ORIGINAL && !viewOnce -> {
                        scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_anonymous_files)) }
                        null
                    }
                    else -> vm.scheduleMedia(
                        items, quality, viewOnce, replyTo?.message?.id, at,
                        onResult = { ok -> scheduledMedia(ok, at) },
                        onError = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                    ).also { replyTo = null }
                }
                sendDialogs.closeMedia()
                // Geteilte Kopien erst löschen, wenn das Planen sie kopiert hat.
                shareMedia?.let { container.shareInbox.release(it, copying) }
                shareMedia = null
            },
        )
    }

    // Mit Fotos/Videos zusammen geteilte Dateien kommen nach dem Sendedialog.
    sharedFiles?.takeIf { pendingMedia == null }?.let { shared ->
        SharedFilesDialog(
            files = shared.items,
            caption = shared.caption,
            // Die Bildunterschrift liegt in sendDialogs und übersteht so auch einen Neustart des Prozesses – samt Erwähnungen.
            mentions = shared.mentions,
            mentionPeople = mentionPeople.takeIf { canMention },
            onCaptionChange = { caption, mentions -> sharedFiles = sharedFiles?.copy(caption = caption, mentions = mentions) },
            enterToSend = settings.enterToSend,
            onDismiss = {
                sharedFiles = null
                shareFiles?.let { container.shareInbox.release(it) }
                shareFiles = null
            },
            onSend = { caption, mentions ->
                sharedFiles = null
                val sending = if (anonymousName != null) {
                    scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_anonymous_files)) }
                    null
                } else {
                    vm.sendFiles(shared.items, caption, mentions) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
                }
                shareFiles?.let { container.shareInbox.release(it, sending) }
                shareFiles = null
            },
            onSchedule = { caption, mentions, at ->
                sharedFiles = null
                val copying = if (anonymousName != null) {
                    scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_anonymous_files)) }
                    null
                } else {
                    vm.scheduleFiles(
                        shared.items.map { Triple(it.uri, it.name, it.mime) }, caption, null, at, mentions = mentions,
                        onResult = { ok -> scheduledMedia(ok, at) },
                        onError = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                    )
                }
                shareFiles?.let { container.shareInbox.release(it, copying) }
                shareFiles = null
            },
        )
    }

    if (attachSheet) {
        val anonymous = anonymousName != null
        // Anonym nur Fotos; ein Netz, das keine Videos annimmt, ebenso.
        val imagesOnly = anonymous || (isNetwork && !netCaps.videos)
        val cards = rememberCardAttach(conversationId, threadRoot)
        // Die Kamera steht als erste Kachel vor den letzten Fotos und Videos.
        ChatAttachmentSheet(
            options = listOf(
                // Netz-Chats: Dokumente, Fotos/Videos und Audio nur, soweit das Netz sie laut Fähigkeiten annimmt.
                AttachOption(stringResource(R.string.chat_attach_document), AttachIcons.Document, AttachColors.Document, enabled = !anonymous) {
                    document.launch(arrayOf("*/*"))
                }.takeIf { !isNetwork || netCaps.documents },
                AttachOption(stringResource(R.string.chat_attach_gallery), AttachIcons.Gallery, AttachColors.Gallery) {
                    gallery.launch(
                        PickVisualMediaRequest(
                            if (imagesOnly) ActivityResultContracts.PickVisualMedia.ImageOnly
                            else ActivityResultContracts.PickVisualMedia.ImageAndVideo,
                        ),
                    )
                }.takeIf { !isNetwork || netCaps.visualMedia },
                AttachOption(stringResource(R.string.chat_attach_audio), AttachIcons.Audio, AttachColors.Audio, enabled = !anonymous) {
                    audioPicker.launch(arrayOf("audio/*"))
                }.takeIf { !isNetwork || netCaps.audio },
                // Netz-Chats (P7): Standort (der Live-Standort ist dort gesperrt, siehe SendLocationScreen), Umfragen ohne
                // Laufzeit; Kontakt und Termin nur, wenn die Bridge sie senden kann (rich.v1).
                AttachOption(stringResource(R.string.chat_location), AttachIcons.Location, AttachColors.Location) {
                    nav.open(SendLocation(conversationId, threadRoot))
                }.takeIf { !isNetwork || netCaps.location },
                // Kontakt und Termin wie bei WhatsApp (siehe CardBubbles, ui.cards).
                cards.contact.takeIf { !isNetwork || netCards },
                // Umfragen nicht an Broadcast-Listen: Abgestimmt würde in jedem Einzelchat für sich.
                AttachOption(stringResource(R.string.poll_attach), AttachIcons.Poll, AttachColors.Poll) { createPoll = true }.takeIf { !isBroadcast && (!isNetwork || netCaps.poll) },
                cards.event.takeIf { !isNetwork || netCards },
            ).filterNotNull(),
            imagesOnly = imagesOnly,
            showMedia = !isNetwork || netCaps.visualMedia,
            onCamera = { openCamera() },
            // Ein Foto/Video oder die Mehrfachauswahl: weiter wie aus der Galerie in den Sendedialog.
            onPick = { picked ->
                attachSheet = false
                // Videos laut Galerie noch am Inhalt prüfen: bewegte Fotos bleiben Fotos.
                scope.launch { pendingMedia = picked.map { PendingMedia(it.uri, it.video && vm.isVideo(it.uri)) } }
            },
            onDismiss = { attachSheet = false },
        )
    }

    shareRequestFor?.let { id ->
        eu.threedns.meshup.ui.location.LiveDurationDialog(
            onShare = { ms ->
                shareRequestFor = null
                shareForRequest(id, ms)
            },
            onDismiss = { shareRequestFor = null },
        )
    }

    audioToSend?.let { uri ->
        AudioSendDialog(
            uri = uri,
            chatTitle = header.title,
            load = vm::audioPreview,
            onSend = {
                audioToSend = null
                vm.sendDocument(uri) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
            },
            onDismiss = { audioToSend = null },
            onSchedule = { at ->
                audioToSend = null
                vm.scheduleFiles(
                    listOf(Triple(uri, null, null)), null, null, at,
                    onResult = { ok -> scheduledMedia(ok, at) },
                    onError = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                )
            },
        )
    }

    if (createPoll) {
        CreatePollDialog(
            onSend = { question, options, multiple, endsAt ->
                vm.sendPoll(question, options, multiple, endsAt)
                createPoll = false
            },
            onDismiss = { createPoll = false },
            allowEnd = !isNetwork,
        )
    }

    pollDetailsFor?.let { id ->
        val poll = polls[id]
        val question = items.firstNotNullOfOrNull { (it as? ChatItem.Msg)?.row?.message?.takeIf { m -> m.id == id }?.text }
        if (poll == null || question == null) {
            pollDetailsFor = null
        } else {
            val own = messages.firstOrNull { it.message.id == id }?.message
            // Netz-Umfrage mit Ergebnissen über die Bridge: beim Öffnen sofort nachfragen, Zahlen aus dem Ergebnis.
            if (netPollResults != null) LaunchedEffect(id) { vm.refreshPollResults(id, force = true) }
            val myVote = pollVotes[id].orEmpty().firstOrNull { it.voterKey == vm.selfKey }
            val netView = netPollResults?.get(id)?.let { eu.threedns.meshup.networks.NetPollResults.view(it, myVote?.let { v -> eu.threedns.meshup.data.Polls.decodeChoices(v.choices) }, myVote?.at ?: 0L) }
            PollDetailsSheet(
                question,
                poll,
                pollVotes[id].orEmpty(),
                pollPerson,
                onDismiss = { pollDetailsFor = null },
                onClose = { closePollFor = id }.takeIf { !isNetwork && own != null && eu.threedns.meshup.data.Polls.canClose(own.outgoing, own.deleted, poll.closedAt) },
                net = netView,
            )
        }
    }

    contactRequestFor?.let { key ->
        val person = mentionPeople[key]
        val name = person?.shown ?: members.firstOrNull { it.memberKey == key }?.name?.takeIf { it.isNotBlank() } ?: eu.threedns.meshup.data.ChatRepository.fallbackName(key)
        ContactRequestSheet(
            name = name,
            picture = person?.avatar,
            colorKey = key,
            onRequest = { vm.sendContactRequest(key) { scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_contact_request_sent, name)) } } },
            onMessage = { scope.launch { nav.openChat(container.repository.startChat(key)) } },
            onInfo = { nav.open(ContactInfo(key)) },
            onDismiss = { contactRequestFor = null },
        )
    }

    pendingFor?.let { id ->
        eu.threedns.meshup.ui.delivery.PendingMessageSheet(
            conversationId = conversationId,
            messageId = id,
            onMessageInfo = {
                pendingFor = null
                nav.open(MessageInfo(conversationId, id))
            },
            onDismiss = { pendingFor = null },
        )
    }

    closePollFor?.let { id ->
        ClosePollDialog(
            onConfirm = {
                vm.closePoll(id)
                closePollFor = null
            },
            onDismiss = { closePollFor = null },
        )
    }

    emojiPickerFor?.let { id ->
        EmojiPickerSheet(
            onPick = { emoji ->
                vm.react(id, emoji)
                emojiPickerFor = null
            },
            onDismiss = { emojiPickerFor = null },
        )
    }
    readMarksFor?.let { ids ->
        val faces = remember(ids, readFaces) { readFaces(ids) }
        if (faces.isNotEmpty()) {
            ReadMarksSheet(
                faces,
                // Leser angetippt: seine Info wie beim Bild am Absender.
                onOpen = { key ->
                    readMarksFor = null
                    openMember(key)
                },
                onDismiss = { readMarksFor = null },
            )
        }
    }
    reactionsFor?.let { id ->
        val list = reactions[id].orEmpty()
        if (list.isNotEmpty()) {
            ReactionsSheet(
                reactions = list,
                isMine = { container.identities.isMine(it) },
                nameOf = { vm.nameOf(it) },
                // Kontakte im Netz (Netz-Chats) haben ihr Bild in ext_contacts.
                avatarOf = {
                    container.repository.getContact(it)?.avatarPath
                        ?: if (eu.threedns.meshup.networks.NetIds.isExternal(it)) container.db.net().extContact(it)?.avatarPath else null
                },
                onRemoveMine = {
                    vm.react(id, null)
                    reactionsFor = null
                },
                onDismiss = { reactionsFor = null },
            )
        }
    }

    if (timerDialog) {
        TimerDialog(
            current = conversation?.disappearingMs ?: 0,
            enabled = vm.canChangeTimer,
            onSelect = { ms ->
                timerDialog = false
                vm.setDisappearing(ms)
            },
            onDismiss = { timerDialog = false },
        )
    }

    confirmCall?.let { video ->
        AlertDialog(
            onDismissRequest = { confirmCall = null },
            title = { Text(stringResource(R.string.chat_call_back_title, header.title)) },
            text = { Text(stringResource(if (video) R.string.chat_call_back_video else R.string.chat_call_back_voice)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmCall = null
                    startCall(video)
                }) { Text(stringResource(R.string.chat_call_back_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmCall = null }) { Text(stringResource(R.string.contacts_cancel)) } },
        )
    }

    if (confirmBlock) {
        AlertDialog(
            onDismissRequest = { confirmBlock = false },
            title = { Text(stringResource(R.string.contacts_block_title, header.title)) },
            text = { Text(stringResource(R.string.contacts_block_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmBlock = false
                    vm.setBlocked(true)
                }) { Text(stringResource(R.string.contacts_block), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmBlock = false }) { Text(stringResource(R.string.contacts_cancel)) } },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.contacts_clear_chat_title)) },
            text = { Text(stringResource(R.string.contacts_clear_chat_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    vm.clearChat()
                }) { Text(stringResource(R.string.contacts_clear_chat), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.contacts_cancel)) } },
        )
    }

    if (groupCallDialog) {
        GroupCallDialog(
            members = remember(members) { vm.callableMembers() },
            avatars = memberAvatars,
            max = CallManager.MAX_GROUP_CALL - 1,
            maxVideo = CallManager.MAX_GROUP_VIDEO - 1,
            onStart = { keys, video ->
                groupCallDialog = false
                startGroupCall(keys, video)
            },
            onDismiss = { groupCallDialog = false },
        )
    }

    // Moderation (docs/gruppen-moderatoren.md): fremde Nachrichten, die ich als Admin bzw. Moderator für alle löschen darf.
    var moderatable by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(deleteDialog, selection) {
        moderatable = if (deleteDialog && isGroup) {
            messages.filter { it.message.id in selection && !it.message.outgoing }.filter { vm.mayModerateDelete(it.message) }.map { it.message.id }.toSet()
        } else {
            emptySet()
        }
    }
    if (deleteDialog) {
        val selected = messages.filter { it.message.id in selection }
        val canForAll = selected.isNotEmpty() && selected.all {
            (
                it.message.outgoing && !it.message.deleted && it.message.kind != MessageKind.CALL && it.message.kind != MessageKind.SYSTEM &&
                    // Netz-Chats: nur im Zeitfenster laut Fähigkeiten (bei WhatsApp 48 Stunden).
                    (!isNetwork || netCaps.canDelete(it.message.sentAt))
                ) || it.message.id in moderatable
        }
        AlertDialog(
            onDismissRequest = { deleteDialog = false },
            title = { Text(pluralStringResource(R.plurals.chat_delete_title, selected.size, selected.size)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (canForAll) {
                        TextButton(onClick = {
                            vm.delete(selection, forEveryone = true)
                            selection = emptySet()
                            deleteDialog = false
                        }) { Text(stringResource(R.string.chat_delete_for_everyone), color = MaterialTheme.colorScheme.primary) }
                    }
                    TextButton(onClick = {
                        val ids = selection
                        vanishing = vanishing + ids
                        selection = emptySet()
                        deleteDialog = false
                        // Im ViewModel (App-Bereich): Wer den Chat in dieser Zeit verlässt, löscht trotzdem.
                        vm.delete(ids, forEveryone = false, delayMs = VANISH_MS.toLong())
                    }) { Text(stringResource(R.string.chat_delete_for_me), color = MaterialTheme.colorScheme.primary) }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { deleteDialog = false }) { Text(stringResource(R.string.chat_cancel)) } },
        )
    }

    stickerSheetFor?.let { id ->
        val m = messages.firstOrNull { it.message.id == id }?.message
        if (m == null) {
            stickerSheetFor = null
        } else {
            StickerSheet(m, m.fileId?.let { fileStates[it] }, onDismiss = { stickerSheetFor = null }, onMessage = { text -> scope.launch { snackbar.showSnackbar(text) } })
        }
    }
    stickerPackFor?.let { id ->
        StickerPackChooser(onDismiss = { stickerPackFor = null }) { packId, newName ->
            stickerPackFor = null
            scope.launch {
                val pack = container.stickers.addMessageToPack(id, packId, newName)
                snackbar.showSnackbar(if (pack != null) Strings.get(R.string.sticker_added_to_pack, pack.name) else Strings.get(R.string.sticker_error_pack))
            }
        }
    }

    failedIds?.let { ids ->
        FailedMessageDialog(
            count = ids.size,
            onResend = {
                failedIds = null
                vm.retry(ids) { failed, gone ->
                    scope.launch {
                        if (gone > 0) snackbar.showSnackbar(Strings.plural(R.plurals.resend_impossible, gone, gone))
                        if (failed > 0) snackbar.showSnackbar(Strings.plural(R.plurals.resend_failed_again, failed, failed))
                    }
                }
            },
            onDelete = {
                failedIds = null
                vm.delete(ids, forEveryone = false)
            },
            onDismiss = { failedIds = null },
            reason = messages.firstOrNull { it.message.id in ids && it.message.netError != null }?.message?.netError,
        )
    }

    viewOnceOpen?.let { msg ->
        ViewOnceViewer(
            message = msg,
            title = if (isGroup) messages.firstOrNull { it.message.id == msg.id }?.senderName ?: header.title else header.title,
            file = msg.fileId?.let { fileStates[it] },
            onClose = {
                viewOnceOpen = null
                vm.closeViewOnce(msg.id)
            },
        )
    }
    // Chat verlassen, während „Einmal ansehen“ offen ist: trotzdem löschen.
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { viewOnceOpen?.let { vm.closeViewOnce(it.id) } }
    }

    scheduleDraft?.let { (text, reply, mentions) ->
        ScheduleTimePicker(
            initial = null,
            confirmLabel = stringResource(R.string.sched_confirm),
            onPick = { at ->
                scheduleDraft = null
                vm.schedule(text, reply, at, mentions) { ok ->
                    if (!ok) {
                        scope.launch { snackbar.showSnackbar(Strings.get(R.string.sched_error_time)) }
                        return@schedule
                    }
                    // Nur leeren, was geplant wurde – hat man inzwischen weitergetippt, bleibt es stehen.
                    if (input.text == text) setText("")
                    if (replyTo?.message?.id == reply) replyTo = null
                    // Ohne exakte Wecker gleich anbieten, sie zu erlauben.
                    scheduledDone(at)
                }
            },
            onDismiss = { scheduleDraft = null },
        )
    }

    // Letzte geplante Nachricht gesendet oder gelöscht: Liste schließen.
    LaunchedEffect(scheduled.isEmpty()) { if (scheduled.isEmpty()) scheduledSheet = false }
    if (scheduledSheet && scheduled.isNotEmpty()) {
        ScheduledSheet(
            scheduled = scheduled,
            exactAllowed = exactAlarms,
            onSendNow = { vm.sendScheduledNow(it.id) },
            onEdit = { scheduledEdit = it },
            onDelete = { vm.deleteScheduled(it.id) },
            onDismiss = { scheduledSheet = false },
            thumbOf = vm::scheduledThumb,
        )
    }

    val scheduledEditMedia = scheduledEdit?.let { remember(it.id, it.media) { eu.threedns.meshup.data.ScheduledMedia.decode(it.media) } }
    if (scheduledEditMedia != null) {
        val item = scheduledEdit!!
        ScheduledMediaEditDialog(
            item = item,
            media = scheduledEditMedia,
            thumbPath = vm.scheduledThumb(item.id),
            enterToSend = settings.enterToSend,
            emoticons = settings.emoticons,
            onSave = { captions, at ->
                scheduledEdit = null
                vm.updateScheduledMedia(item.id, captions, at) { ok -> if (!ok) scope.launch { snackbar.showSnackbar(Strings.get(R.string.sched_error_time)) } }
            },
            onDismiss = { scheduledEdit = null },
        )
    } else scheduledEdit?.let { item ->
        ScheduledEditDialog(
            item = item,
            enterToSend = settings.enterToSend,
            emoticons = settings.emoticons,
            onSave = { text, at ->
                scheduledEdit = null
                vm.updateScheduled(item.id, text, at) { ok -> if (!ok) scope.launch { snackbar.showSnackbar(Strings.get(R.string.sched_error_time)) } }
            },
            onDismiss = { scheduledEdit = null },
        )
    }

    pinDialogFor?.let { id ->
        PinDurationDialog(
            onPin = { ms ->
                pinDialogFor = null
                vm.setPinned(id, ms) { ok ->
                    if (ok) pinIndex = 0 else scope.launch { snackbar.showSnackbar(Strings.get(R.string.pin_failed)) }
                }
            },
            onDismiss = { pinDialogFor = null },
        )
    }
}

/** Kopfleiste im Thread (data.Threads): „Thread“ mit dem Chatnamen darunter; ⋮ mit „Im Chat zeigen“, „Alle Threads“ und Suche. */
@Composable
private fun ThreadTopBar(chatTitle: String, onBack: () -> Unit, onShowInChat: () -> Unit, onAllThreads: () -> Unit, onSearch: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    TopAppBar(
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back)) } },
        title = {
            Column {
                Text(stringResource(R.string.thread_title), fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                if (chatTitle.isNotEmpty()) {
                    Text(
                        chatTitle,
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        actions = {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_menu)) }
                MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.thread_show_in_chat)) }, onClick = { menu = false; onShowInChat() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.threads_all)) }, onClick = { menu = false; onAllThreads() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.chat_search)) }, onClick = { menu = false; onSearch() })
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
    )
}

@Composable
private fun UnknownBanner(onAdd: () -> Unit, onBlock: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.chat_not_in_contacts), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.size(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onBlock) { Text(stringResource(R.string.chat_menu_block), color = MaterialTheme.colorScheme.error) }
                OutlinedButton(onClick = onAdd) { Text(stringResource(R.string.chat_add)) }
            }
        }
    }
}

@Composable
private fun AnonymousBanner(name: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Lock, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        Spacer(Modifier.width(8.dp))
        Text(
            stringResource(R.string.chat_anonymous_banner, name),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

/**
 * Hinweis statt der Eingabeleiste (blockiert, kein Mitglied, nur Admins senden, keine Schreibrechte …): eine Pille an der Stelle
 * des Eingabefelds – gleiche Fläche, Rundung, Höhe und Ränder wie [ChatInputBar] (M3 Expressive), vorn ein Symbol. Antippbar
 * nur, wo es etwas zu tun gibt ([onClick], etwa Freigeben); ohne Anhängen, Kamera, Aufnahme und Emoji.
 */
@Composable
private fun BottomNotice(text: String, icon: ImageVector = Icons.Outlined.Lock, onClick: (() -> Unit)? = null) {
    val colors = MeshTheme.chat
    Row(
        Modifier
            .navigationBarsPadding()
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(colors.inputBar)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 52.dp)
            .padding(start = 16.dp, end = 18.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(
            text,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Text des Hinweises, wenn ich im Netz-Chat nicht schreiben darf (networks.NetWriteAccess, Bridge-Link 1.25). Zu niedrige
 * Matrix-Stufe schlicht als „Kein Recht, hier zu schreiben“ – ohne Zahlen.
 */
@Composable
private fun writeNoticeText(n: eu.threedns.meshup.networks.NetWriteAccess.Notice): String = when (n) {
    eu.threedns.meshup.networks.NetWriteAccess.Notice.AdminsOnly -> stringResource(R.string.community_admins_only_notice)
    eu.threedns.meshup.networks.NetWriteAccess.Notice.AdminsAndModerators -> stringResource(R.string.net_write_mods_only)
    is eu.threedns.meshup.networks.NetWriteAccess.Notice.Level,
    eu.threedns.meshup.networks.NetWriteAccess.Notice.NotAllowed,
    -> stringResource(R.string.net_write_denied)
}

/**
 * Fortschritt beim Vorbereiten (Video komprimieren, Datei verschlüsseln …) als Karte über dem
 * Eingabefeld: oben Schritt und Prozent, darunter die wellige M3-Expressive-Leiste, rechts Abbrechen.
 */
@Composable
private fun PreparingCard(p: ChatViewModel.Preparing, onCancel: () -> Unit) {
    val colors = MeshTheme.chat
    // Sprünge zwischen den Meldungen weich nachziehen; die Welle läuft dabei weiter.
    val progress by animateFloatAsState(p.progress.coerceIn(0f, 1f), WavyProgressIndicatorDefaults.ProgressAnimationSpec, label = "preparing")
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 6.dp, top = 6.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(colors.inputBar)
            .padding(start = 18.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    p.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(R.string.chat_preparing_percent, (p.progress * 100).toInt()),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.unreadBadge,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            LinearWavyProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
                color = colors.unreadBadge,
            )
        }
        IconButton(onClick = onCancel) {
            Icon(Icons.Filled.Close, stringResource(R.string.chat_cancel), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Netz-Chat statt „Ende-zu-Ende-verschlüsselt“: ehrlich, wie weit die MeshUp-Verschlüsselung reicht (Plan „MeshUp-Bridges“ §7.5);
 * Tippen öffnet die Info mit der ganzen Erklärung.
 */
@Composable
private fun NetEncryptionNotice(network: String?, onClick: () -> Unit) {
    val colors = MeshTheme.chat
    val name = eu.threedns.meshup.ui.networks.rememberNetworkName(network)
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .background(colors.systemChip, RoundedCornerShape(8.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Hub, null, Modifier.size(14.dp), tint = colors.onSystemChip)
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(R.string.net_chat_notice, name),
                color = colors.onSystemChip,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
            )
        }
    }
}

@Composable
private fun EncryptionNotice() {
    val colors = MeshTheme.chat
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .background(colors.systemChip, RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Lock, null, Modifier.size(14.dp), tint = colors.onSystemChip)
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(R.string.chat_encryption_notice),
                color = colors.onSystemChip,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
            )
        }
    }
}

/** Selbstlöschende Nachrichten: Aus / 24 Stunden / 7 Tage / 90 Tage. */
@Composable
fun TimerDialog(current: Long, enabled: Boolean, onSelect: (Long) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_disappearing_messages)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(if (enabled) R.string.chat_timer_explanation else R.string.chat_timer_admins_only),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(8.dp))
                eu.threedns.meshup.data.ChatRepository.TIMER_OPTIONS.forEach { ms ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = enabled) { onSelect(ms) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(selected = ms == current, onClick = { onSelect(ms) }, enabled = enabled)
                        Text(timerOptionLabel(ms))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_close)) } },
    )
}

/** „Aus“, „24 Stunden“, „7 Tage“ … für die Auswahl im [TimerDialog]. */
@Composable
private fun timerOptionLabel(ms: Long): String {
    val day = 24 * 3600_000L
    return when {
        ms <= 0 -> stringResource(R.string.chat_timer_off)
        ms % day == 0L && ms / day > 1 -> (ms / day).toInt().let { pluralStringResource(R.plurals.chat_timer_days, it, it) }
        ms % 3600_000L == 0L -> (ms / 3600_000L).toInt().let { pluralStringResource(R.plurals.chat_timer_hours, it, it) }
        else -> (ms / 60_000L).toInt().let { pluralStringResource(R.plurals.chat_timer_minutes, it, it) }
    }
}

/** Suche im Chat wie bei WhatsApp: Eingabe oben, Treffer mit Pfeilen durchblättern. */
@Composable
private fun ChatSearchBar(
    query: String,
    onQuery: (String) -> Unit,
    index: Int,
    count: Int,
    onOlder: () -> Unit,
    onNewer: () -> Unit,
    onClose: () -> Unit,
) {
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    TopAppBar(
        navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_search_close)) } },
        title = {
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 18.sp),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                // Enter bzw. die Lupe der Bildschirmtastatur schließt die Tastatur; weiter geht es mit den Pfeilen.
                keyboardOptions = SearchKeyboardOptions,
                keyboardActions = rememberSearchKeyboardActions(),
                decorationBox = { inner ->
                    if (query.isEmpty()) Text(stringResource(R.string.chat_search_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 18.sp)
                    inner()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus),
            )
        },
        actions = {
            if (query.isNotBlank()) {
                Text(
                    if (count == 0) stringResource(R.string.chat_search_no_results) else stringResource(R.string.chat_search_position, index + 1, count),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(onClick = onOlder, enabled = index < count - 1) { Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.chat_search_older)) }
                IconButton(onClick = onNewer, enabled = index > 0) { Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.chat_search_newer)) }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
    )
}

/** Löscht das Zeichen vor dem Cursor – bei Emojis die ganze Sequenz (Hautfarbe, ZWJ, Flaggen) – bzw. die Auswahl. */
private fun androidx.compose.foundation.text.input.TextFieldBuffer.deleteBeforeCursor() {
    val sel = selection
    if (!sel.collapsed) {
        replace(sel.min, sel.max, "")
        selection = TextRange(sel.min)
        return
    }
    if (sel.start == 0) return
    val it = android.icu.text.BreakIterator.getCharacterInstance()
    it.setText(toString())
    val prev = it.preceding(sel.start).let { p -> if (p == android.icu.text.BreakIterator.DONE) 0 else p }
    replace(prev, sel.start, "")
    selection = TextRange(prev)
}

/** Anruf-Knöpfe der Kopfzeile als zusammenhängende tonale Pille (M3 Expressive „connected buttons“). */
@Composable
private fun CallPill(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        Modifier
            .padding(end = 2.dp)
            .clip(RoundedCornerShape(50))
            .background(MeshTheme.chat.bubbleIn),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** Einblenden neuer Einträge der Nachrichtenliste (animateItem). */
private const val ITEM_FADE_MS = 220
private const val ITEM_FADE_DELAY_MS = 90
