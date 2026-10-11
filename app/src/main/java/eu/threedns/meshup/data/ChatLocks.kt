package eu.threedns.meshup.data

import android.content.Context
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.lock.ChatLockCode
import eu.threedns.meshup.lock.ChatLockPrefs
import eu.threedns.meshup.notifications.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Chats sperren wie bei WhatsApp. Ein gesperrter Chat (conversations.locked) steht nicht in der Chatliste, sondern unter
 * „Gesperrte Chats“ ganz oben; der Eintrag öffnet sich erst nach Fingerabdruck, Gesicht bzw. Displaysperre (lock.AppLock,
 * Sitzung [eu.threedns.meshup.lock.AppLock.chatsUnlocked]). Mit einem Geheimcode lässt er sich ganz ausblenden – dann führt nur
 * der Code in der Suche hin ([ChatLockPrefs], nur auf diesem Gerät).
 *
 * Was einen gesperrten Chat nicht verrät: Benachrichtigungen („Neue Nachricht“ ohne Absender, Inhalt, Bild und Antworten),
 * Zahl am Reiter „Chats“, App-Shortcuts und Teilen-Ziele von Android, Widgets, die Auswahl beim Teilen und Weiterleiten (bis
 * man entsperrt), die Suche über alle Chats, markierte Nachrichten aller Chats, Live-Standorte und verknüpfte Computer. Die
 * Anrufliste zeigt Anrufe weiter mit Namen (wie bei WhatsApp – Anrufe sperrt die Chatsperre nicht).
 *
 * Gesperrt ist ein Chat auf allen eigenen Handys (Payload.OwnChat.locked); Code und „ausblenden“ bleiben je Gerät.
 */
class ChatLocks(
    context: Context,
    private val db: AppDatabase,
    private val notifier: Notifier,
    scope: CoroutineScope,
    /** Abgleich mit den eigenen Handys – erst nach dem Aufbau des Containers da. */
    private val ownState: () -> OwnState?,
) {
    private val prefs = ChatLockPrefs.get(context)
    private val conversations = db.conversations()

    /**
     * IDs der gesperrten Chats, immer aktuell (für die Sperre vor einem Chat ohne Wartezeit beim Öffnen); null, bis die
     * Datenbank sie einmal geliefert hat – so lange zeigt die Sperre lieber nichts.
     */
    val lockedIds: StateFlow<Set<String>?> = observeLockedIds().stateIn(scope, SharingStarted.Eagerly, null)

    /** Ausgeblendet bzw. Code gesetzt. */
    val state: StateFlow<ChatLockPrefs.State> = prefs.state

    /**
     * Ist dieser Chat gesperrt? Für alles, was einen Chat zeigt oder aus der App hinausgibt (Export, Teilen, Computer): vorher
     * entsperren lassen (ui.chatlock.rememberChatUnlock). false auch, wenn es ihn nicht gibt.
     */
    suspend fun isLocked(conversationId: String): Boolean = conversations.isLocked(conversationId) == true

    /** Wie [isLocked] als Flow; null, solange es den Chat (noch) nicht gibt. */
    fun observeLocked(conversationId: String): Flow<Boolean?> = conversations.observeLocked(conversationId).distinctUntilChanged()

    /** IDs der gesperrten Chats. */
    fun observeLockedIds(): Flow<Set<String>> = conversations.observeLockedIds().map { it.toSet() }.distinctUntilChanged()

    /**
     * Chats sperren bzw. entsperren – hier, auf den anderen eigenen Handys, und ihre Benachrichtigungen passen sich an. Einen
     * Einzelchat ohne Zeile ([ensure]) vorher anlegen lassen (Kontaktinfo eines Kontakts ohne Chat).
     */
    suspend fun setLocked(ids: Collection<String>, locked: Boolean) {
        for (id in ids) {
            val current = conversations.isLocked(id) ?: continue
            if (current == locked) continue
            conversations.setLocked(id, locked)
            ownState()?.chatChanged(id, locked = locked)
            notifier.onChatLockChanged(id, locked)
        }
    }

    /** Neuer Geheimcode (blendet aus); der Hash wird außerhalb des Hauptthreads berechnet. */
    suspend fun setCode(code: String) {
        val hashed = withContext(Dispatchers.Default) { ChatLockCode.hash(code) }
        prefs.setCode(hashed)
    }

    fun removeCode() = prefs.removeCode()

    fun setHidden(hidden: Boolean) = prefs.setHidden(hidden && prefs.state.value.hasCode)

    /** Ist [typed] (aus der Suche) der Geheimcode? Nur mit gesetztem Code; langsam (PBKDF2), außerhalb des Hauptthreads. */
    suspend fun matchesCode(typed: String): Boolean {
        if (!ChatLockCode.valid(typed)) return false
        val stored = prefs.code() ?: return false
        return withContext(Dispatchers.Default) { ChatLockCode.matches(typed, stored) }
    }

    companion object {
        /**
         * Darf ein verknüpfter Computer den Hinweis „Gesperrte Chats sind nur auf dem Handy sichtbar“ zeigen? Nur, wenn es
         * gesperrte Chats gibt und sie nicht ausgeblendet sind – sonst verriete der Hinweis, dass es welche gibt.
         */
        fun desktopHint(lockedCount: Int, hidden: Boolean): Boolean = lockedCount > 0 && !hidden
    }
}
