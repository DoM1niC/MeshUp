package eu.threedns.meshup.ui.components

import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.data.OnlineVisibility
import eu.threedns.meshup.data.Visibility
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.mesh.PeerPresence
import eu.threedns.meshup.networks.NetPresenceRules
import eu.threedns.meshup.networks.NetPresenceView
import eu.threedns.meshup.util.Strings

/**
 * Online-Status anderer — wie bei WhatsApp gegenseitig: Wer den eigenen Zuletzt-online-Status
 * verbirgt, sieht auch den der anderen nicht. Wer nie zeigt, dass er online ist, sieht das bei
 * anderen ebenfalls nicht.
 */
object PresenceText {
    fun canSeeLastSeen(s: AppSettings) = s.lastSeenVisibility != Visibility.NOBODY

    fun canSeeOnline(s: AppSettings) = canSeeLastSeen(s) || s.onlineVisibility == OnlineVisibility.EVERYONE

    fun isOnline(key: String?, presence: Map<String, PeerPresence>, s: AppSettings): Boolean =
        key != null && canSeeOnline(s) && presence[key]?.active == true

    /** „online“, „zuletzt online heute um 14:32“ oder leer, wenn unbekannt oder verborgen. */
    fun status(key: String?, contact: ContactEntity?, presence: Map<String, PeerPresence>, s: AppSettings): String = when {
        isOnline(key, presence, s) -> Strings.get(R.string.components_online)
        canSeeLastSeen(s) -> Format.lastSeen(contact?.lastSeen ?: 0)
        else -> ""
    }

    /**
     * Dasselbe für einen Kontakt in einem Netz über eine Bridge (Bridge-Link 1.4): der Online-Status laut Bridge [p], sonst
     * das gemerkte „zuletzt online“ [stored] – mit denselben Regeln der Gegenseitigkeit (NetPresenceRules.line).
     */
    fun netStatus(p: NetPresenceView?, stored: Long, s: AppSettings): String = when (val line = NetPresenceRules.line(p, stored, s)) {
        // Steam: „spielt Counter-Strike 2“ statt nur „online“, sonst abwesend/beschäftigt.
        is NetPresenceRules.Line.Online -> when {
            line.activity != null -> Strings.get(R.string.components_playing, line.activity)
            line.status == "away" -> Strings.get(R.string.components_away)
            line.status == "busy" -> Strings.get(R.string.components_busy)
            else -> Strings.get(R.string.components_online)
        }
        is NetPresenceRules.Line.LastSeen -> Format.lastSeen(line.at)
        NetPresenceRules.Line.Nothing -> ""
    }
}
