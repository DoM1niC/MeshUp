package eu.threedns.meshup.call

import android.content.Intent
import androidx.annotation.StringRes
import eu.threedns.meshup.audio.AudioRoute
import eu.threedns.meshup.audio.RouteOption
import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.mesh.RealtimeHandler
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.protocol.CallSignal
import kotlinx.coroutines.flow.StateFlow

/*
 * Die drei Seiten, mit denen der CallManager spricht (Mehrgeräte Phase 6, Risiko R7 im Design): Netz, Verzeichnis und
 * Android. In der App stecken dahinter MeshEngine, Gerätelisten und Push ([MeshCallNet]), Datenbank und Abgleich
 * ([RepoCallDirectory]) sowie Benachrichtigungen, Tonweg, Kamera und Dienst ([AndroidCallPlatform]); in den Unit-Tests ein
 * simuliertes Netz mit mehreren Geräten je Konto. So läuft die ganze Anruflogik auch ohne Android.
 */

/**
 * Was der [CallManager] vom Netz braucht. Gegenseiten heißen hier nach ihrem **Geräteschlüssel** – Signale, Ton und Bild
 * gehen an Geräte. Welches Konto dahinter steht, sagt [accountOf]; Teilnehmer, Kontakte, Anrufliste und Anzeige gelten
 * je Konto. Auf Hauptgeräten ist beides derselbe Schlüssel (D0 = A), mit nur einem Gerät je Konto also alles wie bisher.
 */
interface CallNet {
    /** Schlüssel dieses Geräts. */
    val myDevice: String

    /** Konto dieses Geräts (auf dem Hauptgerät derselbe Schlüssel). */
    val myAccount: String

    /** Empfänger für Signale, Ton, Bild und Verbindungswechsel. */
    fun attach(handler: RealtimeHandler)

    fun isOnline(device: String): Boolean
    fun transportTo(device: String): TransportKind?
    fun sendCallSignal(device: String, signal: CallSignal): Boolean
    fun sendCallAudio(device: String, data: ByteArray): Boolean

    /** false = verworfen, weil die Leitung nicht nachkommt. */
    fun sendCallVideo(device: String, fragments: List<ByteArray>): Boolean

    /** Geräte im laufenden Anruf: Verbindungen dorthin bevorzugt halten und eng überwachen. */
    fun setCallPeers(devices: Set<String>)

    /** Konto hinter einem Geräteschlüssel; unbekannte Geräte und Hauptgeräte bleiben, wie sie sind. */
    fun accountOf(device: String): String

    /** Geräte eines Kontos, die Anrufe annehmen können – das Konto (D0 = A) zuerst; ohne geprüfte Liste nur das Konto. */
    fun devicesOf(account: String): List<String>

    /** Fähigkeiten (Hello.features) eines verbundenen Geräts; 0 = nicht verbunden oder ältere Version. */
    fun featuresOf(device: String): Int

    /** Gespeicherte Fähigkeiten eines Kontos (Kontakte, siehe ContactEntity.features); 0 = unbekannt bzw. ältere Version. */
    fun accountFeatures(account: String): Int

    /** Nennt sich im Hello Zweitgerät eines Kontos, ist aber (noch) keinem geprüft zugeordnet – die Liste kommt gleich. */
    fun claimsAccount(device: String): Boolean

    fun canWake(device: String): Boolean
    suspend fun wakeNow(device: String): Boolean

    // Anrufe über eine Bridge (WhatsApp …, Stufe 3): Die Bridge B ist das Gerät der Gegenseite – Signale und Ton gehen an B wie
    // an jedes andere Gerät; das Gegenüber ist ein Kontakt im Netz (x:-ID).

    /** Ist [device] eine gekoppelte Bridge? */
    fun isBridge(device: String): Boolean = false

    /** Führt die Bridge [bridgeKey] Anrufe (NetHello „call.v2“)? Ohne das gibt es weder Knöpfe noch Klingeln. */
    fun supportsCallMedia(bridgeKey: String): Boolean = false

    /** Verbindung zu [device] jetzt anstoßen (Tunnel über den Mesh-Node), ohne zu warten – ob sie steht, meldet onPeerLinkChanged. */
    fun requestLink(device: String) = Unit
}

/** Kontakte, Gruppen und Anrufliste – in der App aus der Datenbank. */
interface CallDirectory {
    suspend fun getContact(key: String): ContactEntity?
    suspend fun displayName(key: String): String
    suspend fun getConversation(id: String): ConversationEntity?
    suspend fun members(groupId: String): List<GroupMemberEntity>

    /**
     * Eintrag in die Anrufliste (und den Chat). Gibt es den Anruf schon, wird er nie schlechter ([OwnCalls.logged]); liefert,
     * was nun eingetragen ist.
     */
    suspend fun logCall(call: CallEntity): CallEntity

    /** Eintrag der Anrufliste; null = unbekannt. */
    suspend fun getCall(id: String): CallEntity? = null

    /** Mehrgeräte: denselben Eintrag an die anderen eigenen Geräte (Anrufliste, Rückruf) – nichts mit nur einem Gerät. */
    suspend fun shareCall(call: CallEntity)

    /** Datenschutz → „Unbekannte Anrufer stummschalten“. */
    fun silenceUnknownCallers(): Boolean

    /** Verbindungen → Anrufe → Videoqualität ([VideoQuality]). */
    fun videoQuality(): Int = VideoQuality.MEDIUM

    /** Netz-Chat [chatId] (Chat-ID im Gateway) der Bridge [bridgeKey] mit Name und Bild des Gegenübers; null = unbekannt. */
    suspend fun netChat(bridgeKey: String, chatId: String): NetChatInfo? = null

    /** Anzeigename eines Netzes („whatsapp“ → „WhatsApp“, wie ihn die Bridge nennt). */
    fun networkName(network: String?): String = network?.replaceFirstChar { it.titlecase() } ?: "?"
}

/** Ein Netz-Chat für einen Anruf über eine Bridge: der Chat selbst, Name und Bild des Gegenübers. */
data class NetChatInfo(val conversation: ConversationEntity, val name: String, val avatarPath: String?)

/** Alles, was ein Anruf auf dem Gerät selbst braucht: Texte, Benachrichtigungen, Dienst, Tonweg, Töne, Mikrofon, Kamera. */
interface CallPlatform {
    fun text(@StringRes id: Int, vararg args: Any): String
    fun toast(@StringRes id: Int)

    /** Laufzeit-Berechtigung, etwa Manifest.permission.RECORD_AUDIO. */
    fun hasPermission(permission: String): Boolean

    /** Vordergrunddienst anmelden bzw. neu melden (Kamera, Bildschirmaufnahme) – oder beenden. */
    fun startService()
    fun stopService()

    /** Sprachnachricht anhalten, die gerade läuft. */
    fun stopVoicePlayback()

    fun showIncomingCall(callId: String, name: String, avatarPath: String?, video: Boolean, text: String? = null)
    fun cancelIncomingCall()
    /** [blocked] = Kontakt blockiert (etwa besetzt angerufen): ohne „Anrufen“ in der Benachrichtigung. */
    fun showMissedCall(key: String, name: String, avatarPath: String?, time: Long, video: Boolean = false, group: Boolean = false, blocked: Boolean = false)
    fun cancelMissedCall(key: String)

    /** Tonweg (Hörmuschel, Lautsprecher, Headset). */
    val route: StateFlow<AudioRoute>
    val routes: StateFlow<List<RouteOption>>
    fun startRouting(preferred: AudioRoute?)
    fun stopRouting()
    fun selectRoute(route: AudioRoute)
    fun headsetConnected(): Boolean

    /** Bildschirm am Ohr ausschalten. */
    fun proximityLock(on: Boolean)

    /** Freizeichen, solange es beim Gegenüber klingelt. */
    fun ringback(on: Boolean)

    /** Ein kurzer Piepton, während die Verbindung wiederhergestellt wird. */
    fun reconnectBeep()

    /**
     * Das Gegenüber möchte zu Video wechseln: kurzer Anklopf-Ton im Gespräch und Vibrieren – die Anfrage kann schnell wieder
     * weg sein (aus WhatsApp nach etwa 5 s).
     */
    fun videoRequestAlert() = Unit

    /**
     * Über Android angenommen (Headset, Auto, Uhr), aber das Mikrofon ist noch nicht erlaubt: die Anrufansicht mit
     * „Annehmen“ öffnen – sie fragt nach der Berechtigung und nimmt dann an.
     */
    fun answerInCallScreen() = Unit

    /** Ton des Anrufs (Mikrofon und Wiedergabe); null, wo es keinen gibt (Tests). */
    fun newAudio(send: (ByteArray) -> Unit): CallAudio?

    fun newVideoSender(sendFrame: (List<ByteArray>) -> Boolean, onFailure: () -> Unit, onScreenEnded: () -> Unit): VideoSender?
    fun newVideoReceiver(sendSignal: (Int) -> Unit, onFailure: () -> Unit): VideoReceiver?

    /** Bildschirm teilen mit der Einwilligung aus dem System-Dialog; false = ging nicht. */
    fun startScreen(sender: VideoSender, resultCode: Int, data: Intent): Boolean

    // Anmeldung bei Android (Telecom): Dann weiß das System vom Anruf – ein Anruf über das Telefon oder eine andere App klopft
    // nur an, nimmt man ihn an, hält Android diesen Anruf ([SystemCallEvents.onSystemHold]); Headset- und Autotasten gehen.
    // Ohne Telecom (Tests, Geräte ohne, Fehler) geschieht nichts davon – der Anruf läuft wie bisher.

    /** Anruf [call] bei Android anmelden; was Android damit tut, kommt an [events]. */
    fun startSystemCall(call: SystemCall, events: SystemCallEvents) = Unit

    /** Das Gespräch läuft (angenommen bzw. verbunden). */
    fun activateSystemCall(callId: String) = Unit

    /** Gehaltenen Anruf fortsetzen: Android hält dafür das andere Gespräch an; [done] = ob es geht. */
    fun resumeSystemCall(callId: String, done: (Boolean) -> Unit) = done(true)

    /** Anruf zu Ende; [missed] = eingehend und nie angenommen. */
    fun endSystemCall(callId: String, missed: Boolean) = Unit
}

/** Ein Anruf, wie ihn Android sieht: wer, in welche Richtung, mit Bild. */
data class SystemCall(val callId: String, val name: String, val peerKey: String, val incoming: Boolean, val video: Boolean)

/** Was Android mit einem angemeldeten Anruf tut (Hauptthread). */
interface SystemCallEvents {
    /** Angenommen über das System (Headset-Taste, Auto, Uhr). */
    fun onSystemAnswer(callId: String)

    /** Aufgelegt bzw. abgelehnt über das System – auch „Beenden und annehmen“ beim Anklopfen. */
    fun onSystemDisconnect(callId: String)

    /** Android hält den Anruf an ([held], ein anderes Gespräch läuft) bzw. setzt ihn fort. */
    fun onSystemHold(callId: String, held: Boolean)

    /** Stummgeschaltet bzw. wieder an über das System (Auto, Uhr, Headset). */
    fun onSystemMute(callId: String, muted: Boolean)
}
