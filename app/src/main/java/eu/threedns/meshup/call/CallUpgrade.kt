package eu.threedns.meshup.call

import eu.threedns.meshup.R
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.mesh.TransportKind

/** Offene Anfrage, im 1:1-Anruf zu Video zu wechseln: von mir bzw. vom Gegenüber. */
enum class VideoRequest { SENT, RECEIVED }

/** Was „Video“ in einem laufenden Sprachanruf gerade bedeutet ([CallUpgrade.option]). */
enum class VideoSwitch {
    /** Kein Knopf: kein Anruf, es klingelt noch hier, vorbei oder schon ein Videoanruf. */
    NONE,

    /** 1:1: Anfrage an das Gegenüber schicken. */
    REQUEST,

    /** Gruppenanruf: Kamera einschalten – macht ohne Rückfrage einen Gruppen-Videoanruf daraus. */
    CAMERA,

    /** Meine Anfrage läuft („Warte auf …“, abbrechen). */
    WAITING,

    /** Das Gegenüber fragt („Wechseln“ oder „Ablehnen“). */
    ANSWER,

    // Gesperrt – der Knopf erklärt beim Antippen, warum ([CallUpgrade.hint]).
    NOT_CONNECTED,
    OLD_PEER,
    NET_NO_VIDEO,
    BLUETOOTH,
    GROUP_TOO_MANY,
    GROUP_OLD_PEER,
}

/**
 * Im laufenden Sprachanruf zu Video wechseln – wie bei WhatsApp (CallSignal.VIDEO_REQUEST, VIDEO_ACCEPT, VIDEO_DECLINE und
 * CallSignal.upgrade; Ablauf in docs/call-link.md). Hier nur, was sich ohne Android und ohne Netz entscheiden lässt: ob und wie
 * „Video“ gerade geht und welcher Hinweis dazu gehört. Den Wechsel selbst führt der [CallManager].
 *
 * - **1:1** (auch über eine Bridge): Video tippen → Anfrage, die eigene Kamera läuft schon als Vorschau. Das Gegenüber sieht
 *   „<Name> möchte zu einem Videoanruf wechseln“ mit „Wechseln“ und „Ablehnen“. Angenommen läuft der Anruf auf beiden
 *   Seiten als Videoanruf weiter, abgelehnt bzw. nach [REQUEST_TIMEOUT_MS] ohne Antwort bleibt es beim Ton (mit kurzem
 *   Hinweis beim Anfragenden). Nur, wenn das Gegenüber in OFFER bzw. ACCEPT `upgrade` gesagt hat, bei Netz-Anrufen außerdem
 *   nur, wo der Chat Video anbietet (caps.call.video), nicht über Bluetooth.
 * - **Gruppe:** Kamera einschalten macht ohne Rückfrage einen Gruppen-Videoanruf daraus – bei höchstens
 *   [CallManager.MAX_GROUP_VIDEO] Teilnehmern (mit allen, bei denen es noch klingelt) und wenn alle im Anruf `upgrade` gesagt
 *   haben (JOIN/PRESENT).
 */
object CallUpgrade {
    /** So lange wartet eine Anfrage auf Antwort; danach VIDEO_DECLINE „abgelaufen“, es bleibt beim Ton. */
    const val REQUEST_TIMEOUT_MS = 30_000L

    /** Beim Angefragten verschwindet die Anfrage spätestens so viel später – falls das „abgelaufen“ unterwegs verloren ging. */
    const val RECEIVED_SLACK_MS = 5_000L

    /** So lange steht der Hinweis „Video abgelehnt …“ bzw. „Keine Antwort …“. */
    const val NOTICE_MS = 4_000L

    /** Im Gruppenanruf (bzw. laut anderen gerade dabei) – sie müssen den Wechsel verstehen. */
    private val IN_CALL = setOf(PeerState.JOINED, PeerState.RECONNECTING, PeerState.CONNECTING)

    /** Zählen für die Höchstzahl im Gruppen-Videoanruf mit: wer drin ist und bei wem es noch klingelt. */
    private val COUNTED = IN_CALL + setOf(PeerState.INVITED, PeerState.RINGING)

    fun option(s: CallState?): VideoSwitch {
        if (s == null || s.video || s.phase == CallPhase.INCOMING || s.phase == CallPhase.ENDED) return VideoSwitch.NONE
        if (s.group) return groupOption(s)
        when (s.videoRequest) {
            VideoRequest.SENT -> return VideoSwitch.WAITING
            VideoRequest.RECEIVED -> return VideoSwitch.ANSWER
            null -> Unit
        }
        return when {
            s.phase != CallPhase.CONNECTED -> VideoSwitch.NOT_CONNECTED
            s.net != null && (!s.peerUpgrade || !s.net.video) -> VideoSwitch.NET_NO_VIDEO
            !s.peerUpgrade -> VideoSwitch.OLD_PEER
            s.transport == TransportKind.BLUETOOTH -> VideoSwitch.BLUETOOTH
            else -> VideoSwitch.REQUEST
        }
    }

    private fun groupOption(s: CallState): VideoSwitch = when {
        s.phase != CallPhase.CONNECTED -> VideoSwitch.NOT_CONNECTED
        s.participants.count { it.state in COUNTED } + 1 > CallManager.MAX_GROUP_VIDEO -> VideoSwitch.GROUP_TOO_MANY
        s.participants.any { it.state in IN_CALL && !it.upgrade } -> VideoSwitch.GROUP_OLD_PEER
        else -> VideoSwitch.CAMERA
    }

    /** Tut „Video“ gerade etwas (Anfrage bzw. Kamera im Gruppenanruf)? */
    fun available(o: VideoSwitch): Boolean = o == VideoSwitch.REQUEST || o == VideoSwitch.CAMERA

    /** Warum „Video“ gerade nicht geht – Hinweis beim Antippen des gesperrten Knopfs; null = kein gesperrter Knopf. */
    fun hint(s: CallState?, o: VideoSwitch, texts: TextSource): String? = when (o) {
        VideoSwitch.NOT_CONNECTED -> texts.get(R.string.call_video_switch_not_connected)
        VideoSwitch.OLD_PEER -> texts.get(R.string.call_video_switch_old_peer)
        VideoSwitch.NET_NO_VIDEO -> texts.get(R.string.call_video_switch_net, s?.net?.label.orEmpty())
        VideoSwitch.BLUETOOTH -> texts.get(R.string.video_bluetooth)
        VideoSwitch.GROUP_TOO_MANY -> texts.get(R.string.call_video_switch_group_too_many, CallManager.MAX_GROUP_VIDEO)
        VideoSwitch.GROUP_OLD_PEER -> texts.get(R.string.call_video_switch_group_old_peer)
        else -> null
    }

    /** Hinweis im Anruf: während meiner Anfrage „Warte auf …“, danach kurz, warum es beim Ton bleibt. */
    fun notice(s: CallState, texts: TextSource): String? =
        if (!s.video && s.videoRequest == VideoRequest.SENT) texts.get(R.string.call_video_switch_waiting, s.name.ifBlank { "…" }) else s.videoNotice
}
