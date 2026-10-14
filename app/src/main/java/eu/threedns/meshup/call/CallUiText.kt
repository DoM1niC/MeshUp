package eu.threedns.meshup.call

import eu.threedns.meshup.R
import eu.threedns.meshup.data.TextSource
import java.util.Locale

/**
 * Texte der Anrufansicht und der Leiste „zurück zum Anruf“ – ohne Compose, damit sie sich ohne Gerät prüfen lassen.
 */
object CallUiText {
    /** Laufende Dauer wie bei WhatsApp: „00:12“, „12:34“, ab einer Stunde „1:02:03“. */
    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = total / 60 % 60
        val s = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%02d:%02d", m, s)
    }

    /** Wie lange der Anruf schon verbunden ist (0 vor dem Verbinden). */
    fun elapsed(s: CallState, now: Long): Long = s.connectedAt?.let { (now - it).coerceAtLeast(0) } ?: 0

    /**
     * Zustand unter dem Namen im Anrufbildschirm: „Es klingelt …“, „Verbinde …“, im Gespräch die Dauer – gehalten „Gehalten“
     * bzw. „In der Warteschleife“.
     */
    fun status(s: CallState, now: Long, texts: TextSource): String = when (s.phase) {
        CallPhase.CALLING -> texts.get(R.string.call_connecting)
        CallPhase.RINGING -> texts.get(R.string.call_ringing)
        CallPhase.INCOMING -> when {
            s.group -> texts.get(R.string.call_group_incoming, s.inviter ?: "")
            // Anruf über eine Bridge: „WhatsApp-Anruf“ bzw. „WhatsApp-Videoanruf“.
            s.net != null -> texts.get(if (s.video) R.string.net_call_incoming_video else R.string.net_call_incoming, s.net.label)
            else -> texts.get(if (s.video) R.string.video_incoming else R.string.call_incoming_voice)
        }
        CallPhase.CONNECTED -> held(s, texts) ?: duration(elapsed(s, now))
        CallPhase.RECONNECTING -> texts.get(R.string.call_reconnecting)
        CallPhase.ENDED -> s.endReason ?: texts.get(R.string.call_ended)
    }

    /** „Gehalten“ (ich telefoniere woanders) bzw. „In der Warteschleife“ (das Gegenüber hält); null = keins von beiden. */
    fun held(s: CallState, texts: TextSource): String? = when {
        s.held -> texts.get(R.string.call_ui_held)
        s.remoteHeld -> texts.get(R.string.call_ui_held_remote)
        else -> null
    }

    /**
     * Kurzer Zustand für die Leiste über der App („Dominic – Es klingelt“, „Dominic – 00:42“) – ohne Auslassungspunkte,
     * damit er neben dem Namen Platz hat.
     */
    fun bannerStatus(s: CallState, now: Long, texts: TextSource): String = when {
        bannerVideoRequest(s) -> texts.get(R.string.call_video_switch_banner)
        else -> phaseBanner(s, now, texts)
    }

    private fun phaseBanner(s: CallState, now: Long, texts: TextSource): String = when (s.phase) {
        CallPhase.CALLING -> texts.get(R.string.call_ui_banner_connecting)
        CallPhase.RINGING -> texts.get(R.string.call_ui_banner_ringing)
        CallPhase.INCOMING -> texts.get(R.string.call_ui_banner_incoming)
        CallPhase.CONNECTED -> held(s, texts) ?: duration(elapsed(s, now))
        CallPhase.RECONNECTING -> texts.get(R.string.call_ui_banner_reconnecting)
        CallPhase.ENDED -> texts.get(R.string.call_ui_banner_ended)
    }

    /** Stummschalten in der Leiste: nur im Anruf und nur, solange der Ton auf dem Handy läuft. */
    fun bannerCanMute(s: CallState): Boolean =
        s.device == null && (s.phase == CallPhase.CALLING || s.phase == CallPhase.RINGING || s.phase == CallPhase.CONNECTED || s.phase == CallPhase.RECONNECTING)

    /** Das Gegenüber möchte zu Video wechseln: Die Leiste zeigt es und bietet „Ablehnen“ und „Wechseln“ (statt Auflegen). */
    fun bannerVideoRequest(s: CallState): Boolean = !s.video && s.videoRequest == VideoRequest.RECEIVED && s.phase != CallPhase.ENDED

    /** Auflegen bzw. (eingehend) ablehnen in der Leiste – nach dem Ende nicht mehr. */
    fun bannerCanHangUp(s: CallState): Boolean = s.phase != CallPhase.ENDED

    /**
     * Millisekunden bis zur nächsten vollen Sekunde der Dauer – damit die Anzeige genau dann weiterspringt, wenn sich die
     * Sekunde ändert (nicht bis zu einer Sekunde zu spät). Vor dem Verbinden: eine Sekunde.
     */
    fun nextTickIn(connectedAt: Long?, now: Long): Long {
        val at = connectedAt ?: return 1000
        val into = (now - at).coerceAtLeast(0) % 1000
        return 1000 - into
    }
}
