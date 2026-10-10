package eu.threedns.meshup.location

/**
 * Stand der eigenen Live-Standort-Freigabe für die Benachrichtigung: [chats] = Namen der Chats (Personen bzw. Gruppen),
 * [conversationId] = der Chat, wenn es genau einer ist (ein Tipp öffnet ihn), [until] = wann die letzte Freigabe endet
 * (0 = noch keine, etwa beim ersten Messen für eine Anfrage), [sentAt]/[accuracy] = zuletzt gesendete Position.
 */
data class LiveShare(
    val chats: List<String>,
    val conversationId: String? = null,
    val until: Long = 0,
    val sentAt: Long = 0,
    val accuracy: Float = 0f,
) {
    companion object {
        /** Höchstens so viele Namen, der Rest als Zahl ([moreTemplate] mit Namen und Zahl, etwa „%1$s und %2$d weitere“). */
        const val MAX_NAMES = 3

        fun names(chats: List<String>, moreTemplate: String): String {
            val shown = chats.filter { it.isNotBlank() }.distinct()
            return if (shown.size <= MAX_NAMES) shown.joinToString(", ") else moreTemplate.format(shown.take(MAX_NAMES).joinToString(", "), shown.size - MAX_NAMES)
        }
    }
}
