package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ConversationType

/**
 * Menü zu einem Chat in der Chatliste am Computer (Funktionsstufe 15, desktop/src/renderer/chatmenu.js): was dort für
 * welche Art Chat geht – dasselbe wie in der App (Mehrfachauswahl in der Chatliste, ⋮ im Chat, Netz-Info). Ohne Android,
 * damit es sich testen lässt; beantwortet werden die Anfragen in [DesktopApi].
 *
 *  - [UNREAD] `{chat, unread}`: als ungelesen markieren – der Chat zählt als ungelesen (mindestens 1), bis man ihn öffnet
 *    bzw. liest, wie bei WhatsApp – bzw. als gelesen. Netz-Chats auch im Netz (NetCommand „mark_unread“). Nicht bei
 *    Broadcast-Listen: Dort kommt nichts herein.
 *  - [NET_ARCHIVE] `{chat, archived}`: einen Netz-Chat im Netz archivieren bzw. zurückholen (NetCommand „archive“, wie
 *    der Schalter in der Netz-Info der App). MeshUp selbst kennt kein Archiv und zeigt den Chat weiter.
 *
 * Alles andere im Menü (stumm, anheften, Favorit, leeren, löschen, blockieren, verlassen) gibt es schon seit Stufe 2.
 */
internal object DesktopChatActions {
    /** Ab dieser Stufe des Handys gibt es die Anfragen hier (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 15

    const val UNREAD = "chatUnread"
    const val NET_ARCHIVE = "netArchive"

    /** Die neuen Anfragen der Stufe [API]. */
    val REQUESTS = listOf(UNREAD, NET_ARCHIVE)

    /** Als ungelesen bzw. gelesen markieren: alle Chats außer Broadcast-Listen. */
    fun canMarkUnread(type: Int): Boolean = type != ConversationType.BROADCAST

    /** Im Netz archivieren: nur Netz-Chats (über eine Bridge). */
    fun canArchive(type: Int): Boolean = type == ConversationType.NETWORK
}
