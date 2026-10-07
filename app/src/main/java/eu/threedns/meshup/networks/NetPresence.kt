package eu.threedns.meshup.networks

import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.data.OnlineVisibility
import eu.threedns.meshup.data.Visibility
import eu.threedns.meshup.mesh.protocol.NetPresence

/** Online-Status eines Kontakts in einem Netz: [online] bzw. zuletzt online [lastSeen] (0 = verborgen), Stand [at]. */
data class NetPresenceView(val online: Boolean, val lastSeen: Long, val at: Long)

/**
 * Regeln des Online-Status in Netzen über eine Bridge (Bridge-Link 1.4, presence.v1) – ohne Android, damit es sich testen
 * lässt. Die Texte macht [eu.threedns.meshup.ui.components.PresenceText.netStatus].
 */
object NetPresenceRules {
    /**
     * Online-Status mit dem Netz austauschen? Nur eingeschaltet – und nicht, wer seinen Online-Status in MeshUp niemandem
     * zeigt („zuletzt online“ niemand, „online“ wie „zuletzt online“): Der wäre sonst im Netz „online“, sobald er einen Chat
     * öffnet. Wie bei WhatsApp gegenseitig: Wer nicht austauscht, sieht auch den der anderen nicht.
     */
    fun allowed(s: AppSettings): Boolean =
        s.netPresence && (s.lastSeenVisibility != Visibility.NOBODY || s.onlineVisibility == OnlineVisibility.EVERYONE)

    /** Was ankommt, als Stand: online ohne Zeit, Zeiten nicht in der Zukunft, ohne Zeitpunkt der Bridge jetzt. */
    fun view(p: NetPresence, now: Long): NetPresenceView =
        NetPresenceView(p.online, if (p.online) 0 else p.lastSeen.coerceIn(0, now), p.at.takeIf { it in 1..now } ?: now)

    /** Was der Kopf eines Netz-Einzelchats zeigt. */
    sealed interface Line {
        data object Online : Line

        data class LastSeen(val at: Long) : Line

        data object Nothing : Line
    }

    /**
     * Zeile für das Gegenüber: der Online-Status laut Bridge, solange er bekannt ist (auch „verborgen“), sonst das zuletzt
     * gemerkte „zuletzt online“ des Kontakts ([stored], 0 = keins) – mit denselben Regeln der Gegenseitigkeit wie bei
     * MeshUp-Kontakten (PresenceText).
     */
    fun line(p: NetPresenceView?, stored: Long, s: AppSettings): Line {
        val canSeeLastSeen = s.lastSeenVisibility != Visibility.NOBODY
        val canSeeOnline = canSeeLastSeen || s.onlineVisibility == OnlineVisibility.EVERYONE
        val lastSeen = if (p != null) p.lastSeen else stored
        return when {
            p?.online == true && canSeeOnline -> Line.Online
            canSeeLastSeen && lastSeen > 0 -> Line.LastSeen(lastSeen)
            else -> Line.Nothing
        }
    }

    /** Punkt „online“ am Profilbild (Chatliste): nur, was auch der Kopf des Chats als „online“ zeigte, und nur bei Austausch. */
    fun isOnline(p: NetPresenceView?, s: AppSettings): Boolean = p?.online == true && allowed(s) && line(p, 0, s) == Line.Online

    /**
     * Abgleich „schaut hin“: Welche Chats neu zu melden ([Plan.start]) und welche abzumelden sind ([Plan.stop]) – ein Chat,
     * dessen Ziel sich änderte, wird ab- und neu gemeldet.
     */
    fun <T> plan(reported: Map<String, T>, wanted: Map<String, T>): Plan =
        Plan(
            start = wanted.filter { (id, t) -> reported[id] != t }.keys.toList(),
            stop = reported.filter { (id, t) -> wanted[id] != t }.keys.toList(),
        )

    data class Plan(val start: List<String>, val stop: List<String>)
}
