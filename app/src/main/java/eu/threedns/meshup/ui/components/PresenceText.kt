package eu.threedns.meshup.ui.components

import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.data.OnlineVisibility
import eu.threedns.meshup.data.Visibility
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.mesh.PeerPresence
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
}
