package eu.threedns.meshup.notifications

/**
 * Welche Nachrichten-Benachrichtigung hängt in welcher Gruppe, und wann gibt es eine Zusammenfassung?
 * Reine Logik (NotificationGroupsTest), der [Notifier] führt die Schritte der Reihe nach aus.
 *
 * Wie bei WhatsApp genau eine Benachrichtigung je Chat. Alle (Chats und Reaktionen) hängen von der ersten an in
 * [common], darüber eine stille Zusammenfassung – mit nur einem Kind zeigt Android allein das Kind. Ohne Gruppe bündelt
 * Android ab zwei Benachrichtigungen einer App automatisch mit anderen (etwa der Dauer-Benachrichtigung des
 * Verbindungsdiensts), eine gemeinsame Gruppe ohne Zusammenfassung bündelt Android 16 genauso.
 *
 * Umgehängt wird nichts mehr: Früher stand eine einzelne in einer eigenen Gruppe und wechselte, sobald eine zweite kam
 * oder nur noch eine übrig war. Android zeigt einen Gruppenwechsel als „weg und wieder da“ – wer Chat A las, sah die
 * Benachrichtigung von Chat B kurz verschwinden. Nur was noch aus einem älteren Stand in einer eigenen Gruppe steht
 * ([restore]), zieht beim nächsten Zeigen einmal um.
 *
 * Reihenfolge: Die Zusammenfassung kommt vor den Kindern (sonst bündelt Android für einen Moment selbst) und geht erst
 * mit dem letzten Kind – wer die Zusammenfassung entfernt, entfernt alle Kinder ihrer Gruppe mit.
 */
class NotificationGroups(private val common: String) {

    sealed interface Step {
        /** Benachrichtigung [id] zeigen bzw. ersetzen, in [group]. */
        data class Post(val id: Int, val group: String) : Step

        /** Bestehende Benachrichtigung [id] still in [group] verschieben. */
        data class Regroup(val id: Int, val group: String) : Step

        /** Zusammenfassung zeigen bzw. ihren Inhalt erneuern (meldet sich nie selbst). */
        data object PostSummary : Step

        data object CancelSummary : Step

        data class Cancel(val id: Int) : Step
    }

    private val groups = LinkedHashMap<Int, String>()

    /** Ist die Zusammenfassung gerade gezeigt? */
    var summary = false
        private set

    /** Offene Benachrichtigungen in der Reihenfolge ihres ersten Erscheinens. */
    val members: Set<Int> get() = groups.keys

    fun groupOf(id: Int): String? = groups[id]

    /** Eigene Gruppe einer einzelnen Benachrichtigung. */
    fun own(id: Int): String = "$common.$id"

    /** Stand nach einem Neustart des Prozesses: was das System noch zeigt (ID → Gruppe). */
    fun restore(active: Map<Int, String?>, summaryActive: Boolean) {
        groups.clear()
        active.forEach { (id, group) -> groups[id] = group ?: own(id) }
        summary = summaryActive
    }

    /** [id] neu zeigen oder aktualisieren. */
    fun post(id: Int): List<Step> {
        groups[id] = common
        summary = true
        val steps = mutableListOf<Step>(Step.PostSummary)
        // Älterer Stand: was noch in einer eigenen Gruppe steht, zieht einmal um.
        for (other in groups.keys.filter { it != id }) {
            if (groups[other] != common) {
                groups[other] = common
                steps += Step.Regroup(other, common)
            }
        }
        steps += Step.Post(id, common)
        return steps
    }

    /**
     * [id] ist weg: selbst entfernt ([cancel], etwa Chat geöffnet oder gelesen) oder vom Nutzer
     * weggewischt bzw. angetippt (dann ist sie schon weg).
     */
    fun remove(id: Int, cancel: Boolean): List<Step> = removeAll(listOf(id), cancel)

    /**
     * Mehrere auf einmal – etwa Chat und Reaktionen darin, oder alles, was mit der Zusammenfassung
     * weggewischt wurde. Erst danach wird aufgeräumt, damit keine schon entfernte verschoben (und damit
     * wieder gezeigt) wird.
     */
    fun removeAll(ids: Collection<Int>, cancel: Boolean): List<Step> {
        val steps = mutableListOf<Step>()
        var known = false
        for (id in ids.distinct()) {
            if (groups.remove(id) != null) known = true
            if (cancel) steps += Step.Cancel(id)
        }
        when {
            // Nur ohne Kinder in [common] darf die Zusammenfassung gehen (sie nähme sie mit).
            groups.values.none { it == common } -> if (summary) {
                summary = false
                steps += Step.CancelSummary
            }
            // Zeilen der Zusammenfassung erneuern; die übrigen bleiben, wo sie sind.
            known && summary -> steps += Step.PostSummary
        }
        return steps
    }
}
