package eu.threedns.meshup.radio

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.R
import eu.threedns.meshup.call.CallManager
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.MediaFiles
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.MeshService
import eu.threedns.meshup.mesh.RadioHandler
import eu.threedns.meshup.mesh.protocol.RadioSignal
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Was die Oberfläche über das Funkgerät eines Chats wissen muss. */
data class RadioChatState(
    /** Jemand anderes spricht gerade (Schlüssel und Name). */
    val speaker: String? = null,
    val speakerName: String? = null,
    /** … und ist auf diesem Gerät zu hören (sonst: Anruf läuft, Chat zu und nicht im Hintergrund …). */
    val audible: Boolean = false,
    /** Ich spreche, seit (elapsedRealtime); 0 = nicht. */
    val talkingSince: Long = 0,
    /** So viele bekommen meinen Ton gerade live. */
    val listeners: Int = 0,
    /** Zuletzt vergeblich gedrückt bzw. den Kanal verloren (elapsedRealtime) – „belegt“ blinkt kurz. */
    val busyAt: Long = 0,
) {
    val talking: Boolean get() = talkingSince > 0
}

/** Ergebnis von [RadioManager.press]. */
enum class TalkResult { STARTED, BUSY, IN_CALL, NO_MICROPHONE, UNAVAILABLE }

/**
 * Funkgerät (Push-to-Talk) in Einzel- und Gruppenchats – auch ganz ohne Internet: über jede direkte
 * Verbindung der Engine (WLAN, Bluetooth, Mesh-Node). Knopf halten → [press], loslassen → [release].
 *
 * Ablauf: Wer drückt, belegt den Kanal des Chats ([RadioChannel], Halbduplex), schickt TALK an alle
 * erreichbaren Mitglieder und dann alle 20 ms ein Tonpaket ([RadioAudio], Tonstrecke des Anrufs ohne
 * Anrufablauf). Beim Loslassen kommt END, danach geht die Aufnahme als Sprachnachricht mit
 * Funk-Kennzeichen an **alle** Mitglieder (Ende-zu-Ende, auch über weitergeleitete Umschläge) – so
 * ist kein Funkspruch verloren: Wer offline war, gerade telefonierte oder den Chat nicht offen hatte,
 * bekommt ihn wie eine Sprachnachricht mit Benachrichtigung; wer live zugehört hat, bekommt ihn still
 * als „gehört“ in den Verlauf ([heardLive]). Ältere Versionen ignorieren die Funk-Frames und sehen
 * nur die Sprachnachricht.
 *
 * Abgespielt wird bei offenem Chat sofort, sonst nur, wenn für den Chat „Funkgerät im Hintergrund“
 * an ist (dann hält der MeshService die Verbindungen mit Vordergrunddienst-Typ mediaPlayback und
 * Benachrichtigung offen). Während eines Anrufs wird Funk nicht abgespielt und man kann nicht senden.
 */
class RadioManager(
    private val context: Context,
    private val engine: MeshEngine,
    private val repo: ChatRepository,
    private val settings: SettingsRepository,
    private val notifier: Notifier,
    private val calls: CallManager,
    private val media: MediaFiles,
    private val activeConversation: StateFlow<String?>,
) : RadioHandler {
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val audio = RadioAudio(context)
    private val myKey = engine.myKey

    /** Schützt [channels] und [incoming] – Tonpakete kommen im Netzwerk-Thread. */
    private val lock = Any()
    private val channels = HashMap<String, RadioChannel>()
    private val incoming = LinkedHashMap<String, Incoming>()

    /** Live gehörte Funksprüche (Nachrichten-ID → Zeit), damit ihre Sprachnachricht still ankommt. */
    private val heard = object : LinkedHashMap<String, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > MAX_HEARD
    }

    @Volatile private var outgoing: Outgoing? = null
    private var ticker: Job? = null

    /** Ein Funkspruch eines anderen. [frames] = Tonpakete, die in die Wiedergabe gingen. */
    private class Incoming(
        val txId: String,
        val chatId: String,
        val key: String,
        val messageId: String?,
        @Volatile var playing: Boolean,
        @Volatile var frames: Int = 0,
        @Volatile var durationMs: Int = -1,
    )

    /** Mein laufender Funkspruch. */
    private class Outgoing(
        val txId: String,
        val chatId: String,
        val messageId: String,
        val groupId: String?,
        val since: Long,
        val targets: MutableSet<String>,
    )

    private val _states = MutableStateFlow<Map<String, RadioChatState>>(emptyMap())

    /** Zustand je Chat (nur Chats, in denen gerade etwas los ist oder war). */
    val states: StateFlow<Map<String, RadioChatState>> = _states.asStateFlow()

    /** Eigener Mikrofonpegel 0..1 beim Sprechen. */
    val level: StateFlow<Float> = audio.level

    fun state(chatId: String): Flow<RadioChatState> = states.map { it[chatId] ?: RadioChatState() }.distinctUntilChanged()

    /** Funkgerät im Hintergrund für mindestens einen Chat: Die Engine muss im Hintergrund wach bleiben. */
    val listensInBackground: Boolean get() = settings.settings.value.radioListening

    init {
        engine.radio = this
        audio.onPlaybackDone = { sender, txId, played -> scope.launch { onPlaybackDone(sender, txId, played) } }
        // Anruf beginnt: Funk verstummt, eigenes Senden endet (die Aufnahme geht trotzdem raus).
        scope.launch {
            calls.state.map { it != null }.distinctUntilChanged().collect { inCall -> if (inCall) onCallStarted() }
        }
        // „Im Hintergrund hören“ geändert: Vordergrunddienst mit passendem Typ neu anmelden.
        scope.launch {
            settings.settings.map { it.radioListening }.distinctUntilChanged().drop(1).collect {
                withContext(Dispatchers.Main) { MeshService.start(context) }
            }
        }
        // Funkgerät ausgeschaltet: eigenes Senden beenden, Hören abbrechen.
        scope.launch {
            settings.settings.map { it.radioEnabled }.distinctUntilChanged().drop(1).collect { on -> if (!on) switchedOff() }
        }
    }

    // ---------------------------------------------------------------- Bedienung

    /**
     * Ist das Funkgerät in diesem Chat möglich? Nur eingeschaltet (Einstellungen > Chats), nicht in
     * anonym beigetretenen Gruppen (der Ton ginge mit der echten Identität).
     */
    fun available(conv: ConversationEntity?): Boolean = when {
        !settings.settings.value.radioEnabled || conv == null -> false
        conv.type == ConversationType.GROUP -> conv.active && conv.selfKey == null
        // Netz-Chats (über eine Bridge): kein Funkgerät.
        conv.type == ConversationType.NETWORK -> false
        else -> conv.peerKey != null
    }

    /** Knopf gedrückt: Kanal belegen und senden. */
    suspend fun press(chatId: String): TalkResult = withContext(dispatcher) {
        if (calls.state.value != null) return@withContext TalkResult.IN_CALL
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return@withContext TalkResult.NO_MICROPHONE
        }
        val conv = repo.getConversation(chatId)
        if (!available(conv) || conv == null) return@withContext TalkResult.UNAVAILABLE
        if (conv.type == ConversationType.DIRECT && repo.getContact(conv.peerKey!!)?.blocked == true) return@withContext TalkResult.UNAVAILABLE
        outgoing?.let { releaseNow(it, keep = true) }
        // Empfänger vorher ermitteln: Zwischen Belegen und Senden darf nichts warten, sonst könnte ein
        // fremdes TALK den Kanal übernehmen, bevor dieser Funkspruch als laufend gilt.
        val targets = targetsOf(conv)
        val txId = RadioPackets.newTxId()
        val messageId = UUID.randomUUID().toString()
        val startedAt = System.currentTimeMillis()
        val result = synchronized(lock) { channel(chatId).talk(txId, startedAt, messageId) }
        if (result is RadioChannel.Result.Busy) {
            setState(chatId) { it.copy(busyAt = SystemClock.elapsedRealtime()) }
            audio.busyTone()
            return@withContext TalkResult.BUSY
        }
        // Halbduplex fürs ganze Gerät: Was gerade läuft (anderer Chat), verstummt.
        stopPlayback(interrupt = true)
        val groupId = conv.id.takeIf { conv.type == ConversationType.GROUP }
        val out = Outgoing(txId, chatId, messageId, groupId, SystemClock.elapsedRealtime(), LinkedHashSet(targets))
        outgoing = out
        val talk = RadioSignal(txId, RadioSignal.TALK, groupId, startedAt, messageId)
        targets(out).forEach { engine.sendRadioSignal(it, talk) }
        if (!audio.startCapture { packet -> sendAudio(out, packet) }) {
            outgoing = null
            synchronized(lock) { channel(chatId).release(txId) }
            val end = RadioSignal(txId, RadioSignal.END, groupId)
            targets(out).forEach { engine.sendRadioSignal(it, end) }
            return@withContext TalkResult.NO_MICROPHONE
        }
        setState(chatId) { it.copy(talkingSince = out.since, listeners = targets(out).size) }
        ensureTicker()
        Log.i(TAG, "Funk in ${chatId.take(8)}: spreche zu ${targets(out).size} (${txId.take(6)})")
        TalkResult.STARTED
    }

    /** Knopf losgelassen: Kanal frei, Aufnahme als Sprachnachricht an alle. */
    fun release() {
        scope.launch { outgoing?.let { releaseNow(it, keep = true) } }
    }

    /** „Funkgerät im Hintergrund“ für [chatId] an/aus. */
    suspend fun setBackground(chatId: String, on: Boolean) = settings.setRadioBackground(chatId, on)

    /**
     * Wurde der Funkspruch zur Sprachnachricht [messageId] hier live abgespielt (fast vollständig)?
     * Dann kommt die Nachricht still und als gehört in den Verlauf.
     */
    fun heardLive(messageId: String): Boolean = synchronized(heard) {
        val at = heard[messageId] ?: return false
        System.currentTimeMillis() - at < HEARD_TTL_MS
    }

    // ---------------------------------------------------------------- Senden

    private fun sendAudio(out: Outgoing, packet: ByteArray) {
        if (outgoing !== out) return
        val data = RadioPackets.pack(out.txId, packet)
        for (key in targets(out)) engine.sendRadioAudio(key, data)
    }

    private fun targets(out: Outgoing): List<String> = synchronized(out.targets) { out.targets.toList() }

    /** An wen der Ton live geht: erreichbare Mitglieder (höchstens [MAX_TARGETS]). */
    private suspend fun targetsOf(conv: ConversationEntity): List<String> {
        val keys = if (conv.type == ConversationType.GROUP) {
            repo.members(conv.id).filter { !it.anonymous && it.memberKey != myKey }.map { it.memberKey }
        } else {
            listOfNotNull(conv.peerKey)
        }
        return keys.filter { engine.isOnline(it) }.take(MAX_TARGETS)
    }

    /** Eigenen Funkspruch beenden; [keep] = Aufnahme als Sprachnachricht senden (wenn lang genug). */
    private suspend fun releaseNow(out: Outgoing, keep: Boolean) {
        if (outgoing !== out) return
        outgoing = null
        val pcm = audio.stopCapture()
        synchronized(lock) { channel(out.chatId).release(out.txId) }
        val duration = (pcm.size * 1000L / RadioAudio.RATE).toInt()
        val send = keep && duration >= MIN_TALK_MS
        val end = RadioSignal(out.txId, RadioSignal.END, out.groupId, durationMs = if (send) duration else 0)
        targets(out).forEach { engine.sendRadioSignal(it, end) }
        setState(out.chatId) { it.copy(talkingSince = 0, listeners = 0) }
        Log.i(TAG, "Funk in ${out.chatId.take(8)} losgelassen nach $duration ms" + if (send) "" else " – verworfen")
        if (send) scope.launch(Dispatchers.IO) { sendRecording(out, pcm) }
    }

    private suspend fun sendRecording(out: Outgoing, pcm: ShortArray) {
        val file = media.newRecordingFile()
        runCatching {
            val duration = RadioRecording.encode(pcm, file)
            repo.sendVoice(out.chatId, file, duration, RadioRecording.waveform(pcm), radio = true, messageId = out.messageId)
        }.onFailure {
            file.delete()
            Log.e(TAG, "Funkspruch ließ sich nicht als Sprachnachricht speichern", it)
        }
    }

    /** Ein anderer hat gleichzeitig gedrückt und gewonnen: sofort aufhören, nichts senden. */
    private suspend fun lostChannel(chatId: String) {
        val out = outgoing?.takeIf { it.chatId == chatId } ?: return
        outgoing = null
        audio.stopCapture()
        val end = RadioSignal(out.txId, RadioSignal.END, out.groupId)
        targets(out).forEach { engine.sendRadioSignal(it, end) }
        setState(chatId) { it.copy(talkingSince = 0, listeners = 0, busyAt = SystemClock.elapsedRealtime()) }
        audio.busyTone()
        Log.i(TAG, "Funk in ${chatId.take(8)}: Kanal verloren (gleichzeitig gedrückt)")
    }

    // ---------------------------------------------------------------- Empfang

    override fun onRadioSignal(peerKey: String, signal: RadioSignal) {
        scope.launch { runCatching { handleSignal(peerKey, signal) }.onFailure { Log.w(TAG, "Funk-Signal", it) } }
    }

    private suspend fun handleSignal(peerKey: String, signal: RadioSignal) {
        // Ausgeschaltet: nicht live hören – die Aufnahme kommt danach als Sprachnachricht.
        if (!settings.settings.value.radioEnabled || !RadioPackets.isTxId(signal.txId)) return
        val chatId = chatFor(peerKey, signal.groupId) ?: return
        when (signal.type) {
            RadioSignal.TALK -> onTalk(peerKey, chatId, signal)
            RadioSignal.END -> onEnd(peerKey, chatId, signal)
        }
    }

    /** Chat, zu dem ein Signal von [peerKey] gehört – nur von Mitgliedern bzw. dem Gegenüber eines bestehenden Chats. */
    private suspend fun chatFor(peerKey: String, groupId: String?): String? {
        if (groupId == null) {
            val conv = repo.getConversation(peerKey) ?: return null
            if (conv.type != ConversationType.DIRECT || repo.getContact(peerKey)?.blocked == true) return null
            return conv.id
        }
        val conv = repo.getConversation(groupId) ?: return null
        if (conv.type != ConversationType.GROUP || !available(conv)) return null
        if (repo.members(groupId).none { it.memberKey == peerKey && !it.anonymous }) return null
        return conv.id
    }

    private suspend fun onTalk(peerKey: String, chatId: String, signal: RadioSignal) {
        val result = synchronized(lock) { channel(chatId).onTalk(peerKey, signal.txId, signal.startedAt, signal.messageId) }
        when (result) {
            RadioChannel.Result.Refreshed -> Unit
            is RadioChannel.Result.Busy -> Log.d(TAG, "Funk von ${peerKey.take(8)} verworfen – Kanal belegt durch ${result.holder.key.take(8)}")
            is RadioChannel.Result.Taken -> {
                val lost = result.preempted
                if (lost?.key == myKey) lostChannel(chatId) else if (lost != null) endIncoming(lost.txId, interrupt = true)
                startIncoming(peerKey, chatId, signal)
            }
        }
    }

    private suspend fun startIncoming(peerKey: String, chatId: String, signal: RadioSignal) {
        val play = shouldPlay(peerKey, chatId)
        val info = Incoming(signal.txId, chatId, peerKey, signal.messageId?.take(64), play)
        synchronized(lock) {
            incoming[signal.txId] = info
            while (incoming.size > MAX_INCOMING) incoming.remove(incoming.keys.first())
        }
        // Erst abspielen, dann den Namen suchen – sonst gingen die ersten Tonpakete verloren.
        if (play) {
            audio.startPlayback(peerKey, signal.txId)
            audio.chirp(start = true)
        }
        setState(chatId) { it.copy(speaker = peerKey, speakerName = it.speakerName.takeIf { _ -> it.speaker == peerKey }, audible = play) }
        val name = nameOf(peerKey, chatId)
        setState(chatId) { if (it.speaker == peerKey) it.copy(speakerName = name) else it }
        if (play && activeConversation.value != chatId) showNotification(chatId, name)
        ensureTicker()
        Log.i(TAG, "Funk von ${peerKey.take(8)} in ${chatId.take(8)}" + if (play) "" else " (nicht abgespielt)")
    }

    /**
     * Abspielen? Nicht im Anruf, nicht beim eigenen Senden, nur einer zugleich (derselbe Sprecher darf
     * gleich weiterreden, während sein letzter Funkspruch ausklingt); Chat offen oder im Hintergrund erlaubt.
     */
    private fun shouldPlay(peerKey: String, chatId: String): Boolean {
        val playing = audio.playingSender
        if (calls.state.value != null || outgoing != null || (playing != null && playing != peerKey)) return false
        return activeConversation.value == chatId || chatId in settings.settings.value.radioBackgroundChats
    }

    override fun onRadioAudio(peerKey: String, data: ByteArray) {
        val (txId, packet) = RadioPackets.unpack(data) ?: return
        val info = synchronized(lock) {
            val info = incoming[txId] ?: return
            if (info.key != peerKey || !channel(info.chatId).onAudio(peerKey, txId)) return
            info
        }
        if (info.playing && audio.receive(txId, packet)) info.frames++
    }

    private suspend fun onEnd(peerKey: String, chatId: String, signal: RadioSignal) {
        val ended = synchronized(lock) { channel(chatId).onEnd(peerKey, signal.txId) }
        val info = synchronized(lock) { incoming[signal.txId] }
        if (info != null && info.key == peerKey) {
            info.durationMs = signal.durationMs.coerceAtLeast(0)
            val expected = info.durationMs / RadioAudio.FRAME_MS
            if (info.playing && expected > 0 && info.frames >= expected * HEARD_FRACTION && info.messageId != null) {
                synchronized(heard) { heard[info.messageId] = System.currentTimeMillis() }
            }
            if (info.playing) audio.finishPlayback(info.txId)
        }
        if (ended != null) setState(chatId) { it.copy(speaker = null, speakerName = null, audible = false) }
    }

    /** Wiedergabe zu Ende (ausgespielt oder abgebrochen). */
    private fun onPlaybackDone(sender: String, txId: String, played: Int) {
        val info = synchronized(lock) { incoming[txId] }?.takeIf { it.playing } ?: return
        info.playing = false
        // Spricht schon jemand Neues (derselbe gleich weiter), bleiben Hinweis und Ruhe.
        if (synchronized(lock) { incoming.values.any { it.playing } }) return
        notifier.cancel(Notifier.ID_RADIO)
        // Regulär zu Ende (END kam): „Roger“-Ton wie beim Funkgerät.
        if (info.durationMs > 0) audio.chirp(start = false)
        Log.d(TAG, "Funk von ${sender.take(8)} abgespielt: $played Blöcke, ${info.frames} empfangen")
    }

    /** Funkspruch [txId] endet ohne END (Verbindung weg, Zeit abgelaufen, überstimmt). */
    private fun switchedOff() {
        release()
        synchronized(lock) { incoming.keys.toList() }.forEach { endIncoming(it, interrupt = true) }
    }

    private fun endIncoming(txId: String, interrupt: Boolean) {
        val info = synchronized(lock) { incoming[txId] } ?: return
        if (info.playing) {
            info.playing = false
            if (interrupt) audio.stopPlayback() else audio.finishPlayback(info.txId)
            notifier.cancel(Notifier.ID_RADIO)
        }
        setState(info.chatId) { if (it.speaker == info.key) it.copy(speaker = null, speakerName = null, audible = false) else it }
    }

    private fun stopPlayback(interrupt: Boolean) {
        val playing = synchronized(lock) { incoming.values.filter { it.playing } }
        playing.forEach { it.playing = false }
        if (playing.isNotEmpty() || audio.playingSender != null) {
            if (interrupt) audio.stopPlayback() else audio.finishPlayback()
            notifier.cancel(Notifier.ID_RADIO)
        }
        playing.forEach { info -> setState(info.chatId) { it.copy(audible = false) } }
    }

    private suspend fun onCallStarted() {
        stopPlayback(interrupt = true)
        outgoing?.let { releaseNow(it, keep = true) }
    }

    override fun onRadioLinkChanged(peerKey: String, connected: Boolean) {
        scope.launch {
            val out = outgoing
            if (connected) {
                // Neu verbunden, während ich spreche: auch dorthin (wenn Mitglied).
                if (out == null || targets(out).size >= MAX_TARGETS || peerKey in targets(out)) return@launch
                val conv = repo.getConversation(out.chatId) ?: return@launch
                val members = if (conv.type == ConversationType.GROUP) repo.members(conv.id).filter { !it.anonymous }.map { it.memberKey } else listOfNotNull(conv.peerKey)
                if (peerKey !in members || outgoing !== out) return@launch
                synchronized(out.targets) { out.targets += peerKey }
                engine.sendRadioSignal(peerKey, RadioSignal(out.txId, RadioSignal.TALK, out.groupId, System.currentTimeMillis(), out.messageId))
                setState(out.chatId) { it.copy(listeners = targets(out).size) }
                return@launch
            }
            if (out != null) {
                synchronized(out.targets) { out.targets -= peerKey }
                setState(out.chatId) { it.copy(listeners = targets(out).size) }
            }
            val lost = synchronized(lock) { channels.values.mapNotNull { it.onLinkLost(peerKey) } }
            lost.forEach { endIncoming(it.txId, interrupt = true) }
        }
    }

    // ---------------------------------------------------------------- Hilfen

    private fun channel(chatId: String): RadioChannel = channels.getOrPut(chatId) { RadioChannel(myKey, SystemClock::elapsedRealtime) }

    /** Alle halbe Sekunde, solange etwas läuft: verstummte Sprecher freigeben, eigenen Funkspruch nach einer Minute beenden. */
    private fun ensureTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (true) {
                delay(TICK_MS)
                val expired = synchronized(lock) { channels.values.mapNotNull { it.expire() } }
                expired.forEach { endIncoming(it.txId, interrupt = false) }
                outgoing?.let { if (SystemClock.elapsedRealtime() - it.since >= RadioChannel.MAX_TALK_MS) releaseNow(it, keep = true) }
                val idle = outgoing == null && synchronized(lock) { channels.values.all { it.holder == null } }
                if (idle) break
            }
        }
    }

    private fun setState(chatId: String, change: (RadioChatState) -> RadioChatState) {
        _states.update { map -> map + (chatId to change(map[chatId] ?: RadioChatState())) }
    }

    private suspend fun nameOf(key: String, chatId: String): String {
        repo.getContact(key)?.let { return it.displayName() }
        if (chatId != key) repo.members(chatId).firstOrNull { it.memberKey == key }?.name?.takeIf { it.isNotBlank() }?.let { return it }
        return repo.displayName(key)
    }

    /** Im Hintergrund: „Anna spricht …“, solange der Funkspruch läuft (Antippen öffnet den Chat). */
    private suspend fun showNotification(chatId: String, speaker: String) {
        val conv = repo.getConversation(chatId)
        // Ohne Inhalt in Benachrichtigungen (App-Sperre) und in gesperrten Chats: kein Name – nur „Funk“.
        val hidden = settings.settings.value.hideNotificationContent || conv?.locked == true
        val title = if (hidden || conv?.type == ConversationType.GROUP) conv?.title?.takeIf { !hidden } ?: Strings.get(R.string.radio_title) else speaker
        val open = PendingIntent.getActivity(
            context,
            Notifier.ID_RADIO,
            Intent(context, MainActivity::class.java)
                .apply { if (conv?.locked != true) setAction(Notifier.ACTION_OPEN_CHAT).putExtra(Notifier.EXTRA_CONVERSATION, chatId) }
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, Notifier.CHANNEL_RADIO)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(if (hidden) null else Strings.get(R.string.radio_speaking, speaker))
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            // Eigene Gruppe, sonst bündelt Android „spricht …“ mit der Dienst- oder einer Chat-Benachrichtigung.
            .setGroup(Notifier.GROUP_RADIO)
            .build()
        notifier.post(Notifier.ID_RADIO, notification)
    }

    companion object {
        private const val TAG = "Radio"

        /** Kürzer gedrückt gilt als versehentlich: keine Sprachnachricht. */
        const val MIN_TALK_MS = 600

        /** Live an höchstens so viele (jeder bekommt ~9 KB/s); alle anderen bekommen die Sprachnachricht. */
        const val MAX_TARGETS = 16

        /** Ab diesem Anteil empfangener Blöcke gilt ein Funkspruch als live gehört. */
        private const val HEARD_FRACTION = 0.7
        private const val HEARD_TTL_MS = 30 * 60_000L
        private const val MAX_HEARD = 128
        private const val MAX_INCOMING = 32
        private const val TICK_MS = 500L
    }
}
