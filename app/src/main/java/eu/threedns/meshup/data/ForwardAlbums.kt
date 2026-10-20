package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.mesh.protocol.AlbumInfo

/**
 * Weiterleiten hält Alben zusammen: Teile desselben Albums (gleiche Album-ID, derselbe Absender), die zusammen weitergehen,
 * werden im Ziel wieder ein Album – mit eigener ID je Ziel, ihrer Position darin und der Zahl der Teile und Videos (ein Netz
 * wie WhatsApp kündigt das Album damit über die Bridge an). Ein einzelner Teil geht als einzelnes Foto bzw. Video weiter.
 */
internal object ForwardAlbums {
    /**
     * Album je Nachricht aus [source] (in der Reihenfolge des Weiterleitens) für ein Ziel; null = keins. [isVideo] = Teil ist
     * ein Video, [newId] liefert die ID eines neuen Albums.
     */
    fun plan(source: List<MessageEntity>, isVideo: (MessageEntity) -> Boolean, newId: () -> String): List<AlbumInfo?> {
        val keys = source.map { m -> m.albumId?.takeIf { part(m) }?.let { Triple(m.conversationId, m.senderKey, it) } }
        val groups = source.indices.filter { keys[it] != null }.groupBy { keys[it] }.filterValues { it.size > 1 }
        val albums = arrayOfNulls<AlbumInfo>(source.size)
        for (members in groups.values) {
            val id = newId()
            val videos = members.count { isVideo(source[it]) }
            members.forEachIndexed { index, i -> albums[i] = AlbumInfo(id, index, members.size, videos) }
        }
        return albums.toList()
    }

    /** Kann Teil eines Albums sein: Foto bzw. Video (auch als Datei), kein Sticker. */
    private fun part(m: MessageEntity): Boolean =
        !m.deleted && m.sticker == null && (m.kind == MessageKind.IMAGE || m.kind == MessageKind.FILE)
}
