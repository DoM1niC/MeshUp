package eu.threedns.meshup.notifications

import eu.threedns.meshup.data.db.MessageEntity

/**
 * Gelöschte Nachrichten verschwinden auch aus den Benachrichtigungen, bearbeitete zeigen still den neuen Text. Reine Logik (NotificationRefreshTest),
 * der [Notifier] führt sie aus: Zeigt eine Benachrichtigung eine gelöschte Nachricht, wird sie still – ohne
 * erneut zu klingeln – mit dem Rest neu aufgebaut oder ganz entfernt, wenn nichts übrig bleibt. Was der
 * Nutzer schon weggewischt hat, bleibt weg; was keine gelöschte Nachricht zeigt, bleibt, wie es ist.
 */
object NotificationRefresh {
    sealed interface Action {
        data object Keep : Action

        data object Remove : Action

        /** Still neu zeigen, mit diesen Nachrichten (älteste zuerst; ohne Inhalt: nur die neue Zahl). */
        data class Update(val messageIds: List<String>) : Action
    }

    /**
     * Benachrichtigung eines Chats. [shown] = die Nachrichten darin (null = unbekannt, etwa noch von einer
     * älteren Version: dann vorsichtshalber neu aufbauen), [remaining] = was sie danach zeigen soll.
     */
    fun chat(visible: Boolean, shown: Collection<String>?, deleted: Set<String>, remaining: List<String>): Action = when {
        !visible -> Action.Keep
        shown != null && shown.none { it in deleted } -> Action.Keep
        remaining.isEmpty() -> Action.Remove
        else -> Action.Update(remaining)
    }

    /**
     * Nachrichten wurden bearbeitet ([edited]): Zeigt die Chat-Benachrichtigung eine davon, wird sie still mit dem
     * neuen Text neu aufgebaut – dieselben Nachrichten wie bisher ([shown]); null = unbekannt (ältere Version), dann
     * aus [unread]. Weggewischte bleiben weg, und es klingelt nicht noch einmal.
     */
    fun edited(visible: Boolean, shown: List<String>?, edited: Set<String>, unread: List<String>): Action = when {
        !visible -> Action.Keep
        shown != null && shown.none { it in edited } -> Action.Keep
        shown != null -> Action.Update(shown)
        unread.none { it in edited } -> Action.Keep
        else -> Action.Update(unread)
    }

    /** Reaktion auf eine eigene Nachricht [about] (null = unbekannt). Sie zeigt nur die letzte – also ganz weg. */
    fun reaction(visible: Boolean, about: String?, deleted: Set<String>): Action =
        if (visible && (about == null || about in deleted)) Action.Remove else Action.Keep

    /**
     * Nach einer Antwort aus der Benachrichtigung: dieselben Nachrichten wie bisher ([shown], null = unbekannt) und dahinter
     * die eigene Antwort ([sent], null = nichts gesendet) – wie bei WhatsApp, ohne ältere, schon gelesene Nachrichten des
     * Chats nachzuladen. Höchstens die [limit] neuesten.
     */
    fun replied(shown: List<String>?, sent: String?, limit: Int): List<String> =
        (shown.orEmpty() + listOfNotNull(sent)).distinct().takeLast(limit)

    /** Gemeinsame Benachrichtigung ohne Inhalt (App-Sperre): nur die Zahl der Ungelesenen ändert sich. */
    fun hidden(visible: Boolean, unread: Int): Action = when {
        !visible -> Action.Keep
        unread <= 0 -> Action.Remove
        else -> Action.Update(emptyList())
    }

    /**
     * Der Chat meldet sich ohne Neues – nichts Ungelesenes darin ([unread] = 0) und kein erzwungener Hinweis ([force]), etwa nach
     * dem Lesen: Dann klingelt nichts; die gemeinsamen Benachrichtigungen (ohne Inhalt, gesperrte Chats) passen nur still ihre
     * Zahl an, statt sich wegen des Ungelesenen anderer Chats erneut zu melden.
     */
    fun nothingNew(unread: Int, force: Boolean): Boolean = unread <= 0 && !force

    /**
     * Nichts Neues im Chat: seine Benachrichtigung entfernen – außer es wird gerade aus ihr geantwortet ([replying]); dann bleibt
     * sie stehen und zeigt gleich die eigene Antwort ([replied]).
     */
    fun removeWhenRead(replying: Boolean): Boolean = !replying

    /**
     * Welche der offenen [members] zeigt das System nicht mehr ([active])? Eben Gesendetes zählt noch als gezeigt
     * ([settling], das System übernimmt es nicht sofort) – außer der Nutzer hat es schon weggewischt ([dismissed]).
     */
    fun gone(members: Collection<Int>, active: Set<Int>, dismissed: Set<Int>, settling: (Int) -> Boolean): List<Int> =
        members.filter { it !in active && (it in dismissed || !settling(it)) }

    /**
     * Was eine Chat-Benachrichtigung danach zeigt: die übrigen ihrer Nachrichten (nach einer Antwort auch die
     * eigenen) und alle ungelesenen – ohne gelöschte, zeitlich sortiert, höchstens die [limit] neuesten.
     */
    fun remaining(shown: List<MessageEntity>, unread: List<MessageEntity>, deleted: Set<String>, limit: Int): List<MessageEntity> =
        (shown + unread)
            .filter { !it.deleted && it.id !in deleted }
            .distinctBy { it.id }
            .sortedBy { it.timestamp }
            .takeLast(limit)
}
