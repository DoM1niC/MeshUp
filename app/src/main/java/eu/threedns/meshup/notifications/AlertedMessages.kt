package eu.threedns.meshup.notifications

/**
 * Für welche Nachrichten eines Chats die Benachrichtigung schon geklingelt hat. Geklingelt wird nur für Neues: Meldet sich
 * ein Chat erneut, ohne dass eine ungelesene Nachricht dazugekommen ist (dieselbe Nachricht kam auf einem zweiten Weg,
 * ein Abgleich beim Öffnen der App, ein Neustart des Prozesses nach dem Weckruf), bleibt es still – und eine weggewischte
 * Benachrichtigung kommt dafür nicht zurück.
 *
 * Gemerkt wird über den Prozess hinaus ([load]/[save], ein kurzer Text): Der Weckruf per Push zeigt die Benachrichtigung oft
 * in einem Prozess, den Android gleich wieder beendet – beim Öffnen der App wüsste ein neuer sonst nichts mehr davon.
 * Rein, ohne Android (getestet).
 */
class AlertedMessages(private val load: () -> String?, private val save: (String) -> Unit) {
    /** Chat → Nachrichten, älteste zuerst; zuletzt gemeldete Chats hinten. */
    private var chats: LinkedHashMap<String, List<String>>? = null

    /**
     * Der Chat [conversationId] will mit diesen ungelesenen Nachrichten ([ids]) klingeln. true = mindestens eine davon ist
     * neu (und alle gelten ab jetzt als gemeldet); false = für alle hat es schon geklingelt.
     */
    @Synchronized
    fun alert(conversationId: String, ids: Collection<String>): Boolean {
        val all = chats ?: decode(load()).also { chats = it }
        val known = all[conversationId].orEmpty()
        val fresh = ids.filter { it !in known }.distinct()
        if (fresh.isEmpty()) return false
        // Neu einfügen: zuletzt gemeldete Chats bleiben, wenn es zu viele werden.
        all.remove(conversationId)
        all[conversationId] = (known + fresh).takeLast(MAX_MESSAGES)
        while (all.size > MAX_CHATS) all.remove(all.keys.first())
        save(encode(all))
        return true
    }

    companion object {
        const val MAX_CHATS = 200
        const val MAX_MESSAGES = 32

        // Zeilen „Chat<TAB>ID ID ID“ – IDs und Chats enthalten weder Tab noch Leerzeichen noch Zeilenumbruch.
        fun encode(chats: Map<String, List<String>>): String =
            chats.entries.joinToString("\n") { (chat, ids) -> chat + "\t" + ids.joinToString(" ") }

        fun decode(text: String?): LinkedHashMap<String, List<String>> {
            val map = LinkedHashMap<String, List<String>>()
            if (text.isNullOrBlank()) return map
            for (line in text.split('\n')) {
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val ids = line.substring(tab + 1).split(' ').filter { it.isNotBlank() }
                if (ids.isNotEmpty()) map[line.substring(0, tab)] = ids
            }
            return map
        }
    }
}
