package eu.threedns.meshup.networks

import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.data.OnlineVisibility
import eu.threedns.meshup.data.Visibility
import eu.threedns.meshup.mesh.protocol.NetPresence

/**
 * Online-Status eines Kontakts in einem Netz: [online] bzw. zuletzt online [lastSeen] (0 = verborgen), Stand [at]; online
 * genauer [status] („away“, „busy“) und [activity] (etwa das laufende Spiel), wenn das Netz sie kennt.
 */
data class NetPresenceView(val online: Boolean, val lastSeen: Long, val at: Long, val status: String? = null, val activity: String? = null)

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
        NetPresenceView(
            p.online,
            if (p.online) 0 else p.lastSeen.coerceIn(0, now),
            p.at.takeIf { it in 1..now } ?: now,
            status = p.status?.takeIf { p.online && it in STATUSES },
            activity = p.activity?.trim()?.take(MAX_ACTIVITY)?.takeIf { p.online && it.isNotEmpty() },
        )

    /** Bekannte genauere Zustände (Steam): abwesend, beschäftigt. */
    private val STATUSES = setOf("away", "busy")
    private const val MAX_ACTIVITY = 120

    /** Was der Kopf eines Netz-Einzelchats zeigt. */
    sealed interface Line {
        /** Online, genauer: [status] („away“, „busy“) bzw. [activity] (etwa das laufende Spiel), wenn bekannt. */
        data class Online(val status: String? = null, val activity: String? = null) : Line

        data class LastSeen(val at: Long) : Line

        data object Nothing : Line
    }

    /**
     * Gemerktes „zuletzt online“ des Kontakts als Ersatz, solange kein Stand da ist – nur in Netzen, die ihn nicht live melden
     * ([live]: Bridge mit presence.v1, Netz mit Fähigkeit „presence“). Dort zeigte es bis zur ersten Meldung womöglich einen
     * veralteten Stand (etwa „zuletzt online“ eines Steam-Freunds, der gerade spielt); wie bei WhatsApp steht dann erst nichts.
     */
    fun stored(lastSeen: Long, live: Boolean): Long = if (live) 0 else lastSeen

    /**
     * Eine Meldung annehmen? In Netzen, die den Stand aller Kontakte laufend melden ([all], etwa Steam), immer; sonst
     * (WhatsApp: nur auf Abo) nur für ein Gegenüber, in dessen Chat gerade jemand schaut ([watched]) – ein „online“ ohne Abo
     * (aus dem Zwischenspeicher des Gateways oder kurz nach dem Verlassen) bekäme nie ein „offline“ und stünde für immer da.
     * [all] null: Netz (noch) unbekannt – annehmen.
     */
    fun accept(all: Boolean?, watched: Boolean): Boolean = all != false || watched

    /**
     * Verbindung zur Bridge [bridgeKey] weg: ihre Stände (x:-IDs mit ihrer Kurzkennung) gelten nicht mehr – Änderungen kämen
     * jetzt nicht an. Nach dem Verbinden schickt das Gateway die frischen.
     */
    fun withoutBridge(m: Map<String, NetPresenceView>, bridgeKey: String): Map<String, NetPresenceView> {
        val prefix = NetIds.PREFIX + NetIds.bridgeTag(bridgeKey) + ":"
        return if (m.keys.none { it.startsWith(prefix) }) m else m.filterKeys { !it.startsWith(prefix) }
    }

    /**
     * Zeile für das Gegenüber: der Online-Status laut Bridge, solange er bekannt ist (auch „verborgen“), sonst das zuletzt
     * gemerkte „zuletzt online“ des Kontakts ([stored], 0 = keins, siehe [stored]) – mit denselben Regeln der Gegenseitigkeit
     * wie bei MeshUp-Kontakten (PresenceText).
     */
    fun line(p: NetPresenceView?, stored: Long, s: AppSettings): Line {
        val canSeeLastSeen = s.lastSeenVisibility != Visibility.NOBODY
        val canSeeOnline = canSeeLastSeen || s.onlineVisibility == OnlineVisibility.EVERYONE
        val lastSeen = if (p != null) p.lastSeen else stored
        return when {
            p?.online == true && canSeeOnline -> Line.Online(p.status, p.activity)
            canSeeLastSeen && lastSeen > 0 -> Line.LastSeen(lastSeen)
            else -> Line.Nothing
        }
    }

    /**
     * Punkt „online“ am Profilbild (Chatliste): nur, was auch der Kopf des Chats als „online“ zeigte, und nur bei Austausch –
     * nicht bei „abwesend“ (Steam: weg vom Rechner), es sei denn, der Kontakt spielt gerade.
     */
    fun isOnline(p: NetPresenceView?, s: AppSettings): Boolean =
        p?.online == true && allowed(s) && (p.status != "away" || p.activity != null) && line(p, 0, s) is Line.Online

    /**
     * Info-Text („About“) eines Kontakts im Netz [network] zum Zeigen (null = keiner). Bei Steam ist er der laufende Stand – das
     * Spiel bzw. was das Spiel dazu meldet; einen Profiltext gibt Steam unter Freunden nicht – und bliebe nach dem Spielen
     * stehen: dort nur, solange der Kontakt laut Online-Status ([p], nur bei Austausch) online ist – wie „spielt …“ im Kopf –,
     * und nicht, wenn er nur das Spiel nennt, das die Zeile darüber schon zeigt. In anderen Netzen wie geliefert.
     */
    fun about(network: String?, about: String?, p: NetPresenceView?, s: AppSettings): String? {
        if (about.isNullOrBlank()) return null
        if (network !in LIVE_ABOUT) return about
        if (!allowed(s) || line(p, 0, s) !is Line.Online) return null
        val activity = p?.activity ?: return about
        return about.takeUnless { onlyActivity(it, activity) }
    }

    /** Netze, deren Info-Text der laufende Stand ist ([about]). */
    private val LIVE_ABOUT = setOf("steam")

    /** Nennt [about] nur das Spiel [activity] – höchstens mit einem Wort dazu („Spielt Killing Floor 3“)? */
    private fun onlyActivity(about: String, activity: String): Boolean {
        val at = about.indexOf(activity, ignoreCase = true)
        if (at < 0) return false
        val rest = (about.take(at) + " " + about.drop(at + activity.length)).split(' ').filter { w -> w.any { it.isLetterOrDigit() } }
        return rest.size <= 1
    }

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
