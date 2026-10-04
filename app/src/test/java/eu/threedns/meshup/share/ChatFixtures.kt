package eu.threedns.meshup.share

import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType

/** Testdaten für Chatlisten – gemeinsam für Zielauswahl, Shortcuts und Widgets. */
object ChatFixtures {
    fun key(c: Char) = c.toString().repeat(64)

    fun direct(peer: Char, activity: Long, name: String, last: Boolean = true, pinned: Boolean = false, unread: Int = 0, favorite: Boolean = false) = ChatListRow(
        conversation = ConversationEntity(
            id = key(peer),
            type = ConversationType.DIRECT,
            peerKey = key(peer),
            createdAt = 0,
            lastActivity = activity,
            lastMessageId = if (last) "m-$peer" else null,
            pinned = pinned,
            unreadCount = unread,
            favorite = favorite,
        ),
        lastText = "Hallo", lastKind = 0, lastOutgoing = false, lastStatus = 0, lastDeleted = false,
        lastSenderKey = key(peer), lastSenderName = name,
        peerName = name, peerAlias = null, peerAvatar = null, peerSaved = true, lastFileName = null, lastFileMime = null,
    )

    fun group(id: String, activity: Long, title: String, active: Boolean = true, anonymous: Boolean = false, last: Boolean = true, unread: Int = 0, favorite: Boolean = false) = ChatListRow(
        conversation = ConversationEntity(
            id = id,
            type = ConversationType.GROUP,
            title = title,
            createdAt = 0,
            lastActivity = activity,
            lastMessageId = if (last) "m-$id" else null,
            active = active,
            selfKey = if (anonymous) key('f') else null,
            unreadCount = unread,
            favorite = favorite,
        ),
        lastText = "Hi", lastKind = 0, lastOutgoing = false, lastStatus = 0, lastDeleted = false,
        lastSenderKey = null, lastSenderName = null,
        peerName = null, peerAlias = null, peerAvatar = null, peerSaved = null, lastFileName = null, lastFileMime = null,
    )

    /** Broadcast-Liste: wie eine Gruppe, aber nur auf diesem Gerät. */
    fun broadcast(id: String, activity: Long, title: String, members: Int = 3) = group(id, activity, title).let {
        it.copy(conversation = it.conversation.copy(type = ConversationType.BROADCAST), memberCount = members)
    }

    /** Bridge der Netz-Fixtures. */
    val BRIDGE = key('b')

    /** x:-ID eines Kontakts im Netz (wie NetIds.ghost). */
    fun ghost(n: String) = "x:bbbbbbbb:whatsapp:lid-$n"

    /** Einzelchat im Netz mit dem Kontakt [ghost]; [avatar] = Bild des Kontakts (peerAvatar aus ext_contacts). */
    fun netDm(chat: String, ghost: String, activity: Long, name: String, last: Boolean = true, avatar: String? = null, favorite: Boolean = false) = ChatListRow(
        conversation = ConversationEntity(
            id = "x:bbbbbbbb:$chat",
            type = ConversationType.NETWORK,
            peerKey = ghost,
            title = name,
            createdAt = 0,
            lastActivity = activity,
            lastMessageId = if (last) "m-$chat" else null,
            network = "whatsapp",
            bridgeKey = BRIDGE,
            remoteChatId = "!$chat:bridge.meshup.invalid",
            netKind = "dm",
            favorite = favorite,
        ),
        lastText = "Hallo", lastKind = 0, lastOutgoing = false, lastStatus = 0, lastDeleted = false,
        lastSenderKey = ghost, lastSenderName = name,
        peerName = null, peerAlias = null, peerAvatar = avatar, peerSaved = null, lastFileName = null, lastFileMime = null,
    )

    /** Gruppe im Netz (ohne Gegenüber) mit eigenem Bild. */
    fun netGroup(chat: String, activity: Long, title: String, active: Boolean = true, last: Boolean = true, avatar: String? = null) = ChatListRow(
        conversation = ConversationEntity(
            id = "x:bbbbbbbb:$chat",
            type = ConversationType.NETWORK,
            title = title,
            createdAt = 0,
            lastActivity = activity,
            lastMessageId = if (last) "m-$chat" else null,
            active = active,
            avatarPath = avatar,
            network = "whatsapp",
            bridgeKey = BRIDGE,
            remoteChatId = "!$chat:bridge.meshup.invalid",
            netKind = "group",
        ),
        lastText = "Hi", lastKind = 0, lastOutgoing = false, lastStatus = 0, lastDeleted = false,
        lastSenderKey = null, lastSenderName = null,
        peerName = null, peerAlias = null, peerAvatar = null, peerSaved = null, lastFileName = null, lastFileMime = null,
    )

    /** Kontakt im Netz (Kontaktliste der Bridge); [favorite] = Favorit laut Netz. */
    fun netPerson(n: String, name: String, phone: String? = null, avatar: String? = null, favorite: Boolean = false) =
        NetPerson(ghost(n), BRIDGE, "whatsapp", name, listOfNotNull(phone), avatar, phone ?: "@whatsapp_lid-$n:bridge.meshup.invalid", favorite)

    fun contact(c: Char, name: String, saved: Boolean = true, blocked: Boolean = false, about: String = "") =
        ContactEntity(key = key(c), name = name, saved = saved, blocked = blocked, about = about, createdAt = 0)

    fun title(row: ChatListRow): String = row.conversation.title ?: row.peerName ?: "?"
}
