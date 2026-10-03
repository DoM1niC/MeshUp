package eu.threedns.meshup.notifications

/**
 * Welche Nachrichten-Benachrichtigung hängt in welcher Gruppe, und wann gibt es eine Zusammenfassung?
 * Reine Logik (NotificationGroupsTest), der [Notifier] führt die Schritte der Reihe nach aus.
 *
 * Wie bei WhatsApp genau eine Benachrichtigung je Chat. Erst ab zwei offenen (Chats oder Reaktionen)
 * gibt es eine Zusammenfassung, dann hängen alle in [common]. Eine einzelne hat eine eigene Gruppe:
 * Ohne Gruppe bündelt Android sie ab zwei Benachrichtigungen einer App automatisch mit anderen – etwa
 * der Dauer-Benachrichtigung des Verbindungsdiensts –, und manche Oberflächen zeigen den Kopf dieser
 * automatischen Gruppe („MeshUp · Name“) als zweite Benachrichtigung über der eigentlichen. In einer
 * gemeinsamen Gruppe ohne Zusammenfassung bündelt Android 16 genauso.
 *
 * Reihenfolge: Die Zusammenfassung kommt vor den Kindern (sonst bündelt Android für einen Moment selbst),
 * und sie geht erst, wenn kein Kind mehr in [common] hängt – wer die Zusammenfassung entfernt, entfernt
 * alle Kinder ihrer Gruppe mit. Die letzte verbliebene wechselt deshalb vorher in ihre eigene Gruppe.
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
        val others = groups.keys.filter { it != id }
        if (others.isEmpty()) {
            groups[id] = own(id)
            val steps = mutableListOf<Step>(Step.Post(id, own(id)))
            if (summary) {
                summary = false
                steps += Step.CancelSummary
            }
            return steps
        }
        groups[id] = common
        summary = true
        val steps = mutableListOf<Step>(Step.PostSummary)
        for (other in others) {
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
        when (groups.size) {
            0 -> if (summary) {
                summary = false
                steps += Step.CancelSummary
            }
            1 -> {
                val last = groups.keys.first()
                if (groups[last] == common) {
                    groups[last] = own(last)
                    steps += Step.Regroup(last, own(last))
                }
                if (summary) {
                    summary = false
                    steps += Step.CancelSummary
                }
            }
            else -> if (known) steps += Step.PostSummary
        }
        return steps
    }
}
