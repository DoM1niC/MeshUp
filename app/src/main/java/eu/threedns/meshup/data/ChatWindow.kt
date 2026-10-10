package eu.threedns.meshup.data

/**
 * Das geladene Fenster des offenen Chats (neueste Nachrichten bis zum Limit). Reaktionen, Umfragen, Stimmen, Dateien und
 * „angehört“ beobachtet der Chat nur ab der ältesten geladenen Nachricht ([since]) – über den Index (conversationId, timestamp)
 * statt durch den ganzen Verlauf: Bei 40 000 Nachrichten kostete vorher jede Änderung an Nachrichten, Reaktionen, Quittungen
 * oder Dateien ~130 ms (Download-Fortschritt jede Sekunde), danach unter 0,1 ms.
 */
object ChatWindow {
    /**
     * Ab welcher Zeit (der Nachricht) beobachtet wird: die älteste geladene ([oldestLoaded]), solange das Fenster voll ist
     * ([loaded] = [limit]) – sonst ist der ganze Chat geladen, dann alles (Long.MIN_VALUE, auch für ältere, die etwa der
     * Verlauf eines Netzes noch nachreicht). Sinkt nur ([previous]): Nachladen holt ältere dazu; dass neue Nachrichten das
     * Fenster weiterschieben, macht nichts (dann sind es ein paar mehr) und startet die Abfragen nicht bei jeder neu.
     * null = noch nichts geladen.
     */
    fun since(previous: Long?, oldestLoaded: Long?, loaded: Int, limit: Int): Long? {
        val now = when {
            loaded < limit -> Long.MIN_VALUE
            oldestLoaded == null -> return previous
            else -> oldestLoaded
        }
        return if (previous == null) now else minOf(previous, now)
    }
}
