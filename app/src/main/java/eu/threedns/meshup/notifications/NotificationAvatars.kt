package eu.threedns.meshup.notifications

/**
 * Profilbilder in Chat- und Reaktions-Benachrichtigungen, die beim Zeigen noch fehlten. Bei WhatsApp-Kontakten ist das
 * die Regel: Ihr Bild wird erst geholt, wenn ihre Nachricht ankommt – die Benachrichtigung ist da schon gebaut und zeigte
 * bis zum Wegwischen Initialen (bzw. als Reaktion gar kein Bild). Der [Notifier] merkt sich je Benachrichtigung, wessen
 * Bild fehlte, und baut sie still neu, sobald eines davon da ist. Reine Logik (NotificationAvatarsTest).
 */
object NotificationAvatars {
    /** Schlüssel einer Person (Kontakt, Gruppenmitglied, x:-Kontakt im Netz). */
    fun person(key: String) = "p:$key"

    /** Schlüssel eines Chats mit eigenem Bild (Gruppe, Netz-Gruppe). */
    fun chat(conversationId: String) = "c:$conversationId"

    /** Personen-Schlüssel aus [person]; null für einen Chat. */
    fun personKey(key: String): String? = key.takeIf { it.startsWith("p:") }?.substring(2)

    /** Chat-ID aus [chat]; null für eine Person. */
    fun chatId(key: String): String? = key.takeIf { it.startsWith("c:") }?.substring(2)

    /** Das Bild unter [path] ist zu zeigen: Pfad bekannt und die Datei da ([exists]: Datei vorhanden und nicht leer). */
    fun ready(path: String?, exists: (String) -> Boolean): Boolean = path != null && exists(path)

    /**
     * Benachrichtigungen, die neu gebaut werden sollen: Ein Bild, das beim Zeigen fehlte ([missing], je ID), ist jetzt da
     * ([nowReady]). Nur die gezeigten ([visible]) – Weggewischtes kommt nicht zurück.
     */
    fun due(missing: Map<Int, Set<String>>, visible: Set<Int>, nowReady: (String) -> Boolean): List<Int> =
        missing.filter { (id, keys) -> id in visible && keys.any(nowReady) }.keys.sorted()
}
