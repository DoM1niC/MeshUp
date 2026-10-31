package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.mesh.protocol.ViewOnceMedia

/**
 * Einmal-Ansicht in Netz-Chats (Bridge-Link 1.21, viewonce.v1 – Signal und Telegram; WhatsApp schon vorher mit
 * NetContent.viewOnce): Das Gateway legt das Medium wie bei MeshUp-Kontakten in Payload.Message.viewOnce, die App zeigt die
 * vorhandene Oberfläche („Einmal ansehen“, ui.chat.ViewOnceUi). Beim Öffnen geht `net-read` mit `opened` an die Bridge (genau
 * diese Nachricht, Networks.markOpened); am Handy im Netz geöffnet kommt `net-rr` mit `opened` vom Besitzer – dann ist das
 * Medium auch hier weg. Ohne Android, damit es sich testen lässt.
 *
 * `viewLimit` des Netzes (wie oft bzw. wie lange nach dem Öffnen) ist nur zur Anzeige da und wird nicht gespeichert (keine
 * Spalte dafür): Die App merkt es sich für die Nachrichten, die seit dem Start ankamen ([Limits]).
 */
object NetViewOnce {
    /**
     * Art der Nachricht: Sprachnachricht, wenn die App sie als solche erkannt hat ([voice]: inline bzw. als lange
     * Sprachnachricht im Angebot), Foto (inline bzw. als Datei-Angebot mit image/… – große Fotos etwa aus Signal), sonst Video.
     */
    fun kind(media: ViewOnceMedia, voice: Boolean): Int = when {
        voice -> MessageKind.VOICE
        media.image != null || media.file?.mime?.startsWith("image/") == true -> MessageKind.IMAGE
        else -> MessageKind.FILE
    }

    /** Grenze laut Netz für die Anzeige: Sekunden nach dem Öffnen (aufgerundet) bzw. null ohne Angabe. */
    fun limitSeconds(limitMs: Long): Int? = limitMs.takeIf { it > 0 }?.let { ((it + 999) / 1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }

    /** Grenzen laut Netz je Nachricht (nur zur Anzeige, nur im Speicher) – höchstens [MAX] Nachrichten, die neuesten bleiben. */
    class Limits {
        data class Limit(val count: Int, val ms: Long)

        private val map = LinkedHashMap<String, Limit>()

        @Synchronized
        fun put(messageId: String, media: ViewOnceMedia) {
            if (media.limitCount <= 0 && media.limitMs <= 0) return
            map.remove(messageId)
            map[messageId] = Limit(media.limitCount.coerceAtLeast(0), media.limitMs.coerceAtLeast(0))
            while (map.size > MAX) map.remove(map.keys.first())
        }

        @Synchronized
        fun get(messageId: String): Limit? = map[messageId]

        companion object {
            const val MAX = 500
        }
    }
}
