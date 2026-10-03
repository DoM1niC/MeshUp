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

    fun contact(c: Char, name: String, saved: Boolean = true, blocked: Boolean = false, about: String = "") =
        ContactEntity(key = key(c), name = name, saved = saved, blocked = blocked, about = about, createdAt = 0)

    fun title(row: ChatListRow): String = row.conversation.title ?: row.peerName ?: "?"
}
