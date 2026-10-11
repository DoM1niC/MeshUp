package eu.threedns.meshup.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Mitlesen im offenen Chat, wie bei WhatsApp: Kommt eine Nachricht an, während man ihren Chat vor sich hat, gilt sie sofort
 * als gelesen – mit Lesebestätigung an den Absender, sofern Lesebestätigungen an sind (ChatRepository.markRead, in
 * Netz-Chats „gelesen bis …“ an die Bridge). Gilt für Einzelchats, Gruppen und Netz-Chats gleich.
 *
 * „Vor sich haben“ heißt: Der Chat ist zu sehen (Lebenszyklus RESUMED – nicht im Hintergrund, nicht bei ausgeschaltetem
 * Bildschirm, nicht unter der App-Sperre, nicht unter einem anderen Bildschirm der App), der Bildschirm ist an, und man
 * steht unten in der Liste, sodass sie selbst zur neuen Nachricht vorrückt ([follows]). Eine Lesebestätigung soll heißen,
 * dass die Nachricht auf dem Bildschirm war: Liest man weiter oben im Verlauf, bleibt sie ungelesen – der Pfeil nach unten
 * zählt sie –, bis man wieder unten ist; benachrichtigt wird im offenen Chat trotzdem nicht ([Arrival.SILENT]).
 *
 * Bestätigt wird gebündelt nach [DELAY_MS] ([readSoon]): Mehrere Nachrichten kurz hintereinander (etwa nach einer
 * Funkstille) gehen als eine Lesebestätigung je Absender raus statt als viele.
 *
 * Threads (data.Threads): Mitgelesen wird nur, was man vor sich hat – die Haupt-Timeline des offenen Chats bzw. der offene
 * Thread. Eine Thread-Nachricht, während man die Haupt-Timeline sieht (oder umgekehrt), bleibt ungelesen, ohne Benachrichtigung
 * ([Arrival.SILENT]); die Zusammenfassung unter der Wurzel und „Threads“ im Menü zeigen sie.
 */
class LiveRead(
    /** Gerade sichtbarer Chat (AppContainer.activeConversation) – auch, wenn man darin einen Thread offen hat. */
    private val active: StateFlow<String?>,
    /** Bildschirm an (PowerManager.isInteractive). */
    private val interactive: () -> Boolean,
    private val scope: CoroutineScope,
    /** Chat bzw. Thread als gelesen markieren und bestätigen (ChatRepository.markRead mit der Timeline). */
    private val markRead: suspend (String, Timeline) -> Unit,
) {
    /** Was mit einer eingehenden Nachricht geschieht, je nachdem, wie man ihren Chat gerade vor sich hat. */
    enum class Arrival {
        /** Mitgelesen: gleich gelesen und (gebündelt) bestätigt, ohne Benachrichtigung. */
        READ,

        /** Chat offen, man liest aber weiter oben: ungelesen (mitgezählt), ohne Benachrichtigung. */
        SILENT,

        /** Chat nicht zu sehen: ungelesen, mit Benachrichtigung. */
        NOTIFY,
    }

    /**
     * Chat und Timeline, die man gerade sieht und in denen man unten in der Liste steht (setzt der offene Chat bzw. Thread,
     * siehe ChatViewModel) – [key] aus Chat und Wurzel.
     */
    private val reading = MutableStateFlow<String?>(null)

    /** Timelines mit einer Lesebestätigung, die gleich rausgeht ([readSoon]). */
    private val pending = ConcurrentHashMap.newKeySet<String>()

    /** Der offene Chat [conversationId] (bzw. sein Thread [thread]) meldet, ob man ihn gerade sieht und unten in der Liste steht. */
    fun setReading(conversationId: String, on: Boolean, thread: String? = null) {
        val k = key(conversationId, thread)
        reading.update { current ->
            when {
                on -> k
                // Ein anderer Chat, der inzwischen offen ist, bleibt stehen.
                current == k -> null
                else -> current
            }
        }
    }

    /** Wie eine Nachricht für [conversationId] (in Thread [thread], null = Haupt-Timeline), die eben ankommt, zu behandeln ist. */
    fun arrival(conversationId: String, thread: String? = null): Arrival =
        decide(open = active.value == conversationId, following = reading.value == key(conversationId, thread), interactive = interactive())

    /**
     * Chat [conversationId] (Haupt-Timeline bzw. Thread [thread]) gleich als gelesen markieren und bestätigen – alle Aufrufe
     * innerhalb von [DELAY_MS] ergeben eine Bestätigung. Läuft auch zu Ende, wenn man den Chat inzwischen verlassen hat: Die
     * Nachricht war schon zu sehen.
     */
    fun readSoon(conversationId: String, thread: String? = null) {
        val k = key(conversationId, thread)
        if (!pending.add(k)) return
        scope.launch {
            delay(DELAY_MS)
            // Vor dem Markieren freigeben: Was währenddessen ankommt, bekommt eine eigene Runde, statt verloren zu gehen.
            pending.remove(k)
            markRead(conversationId, Timeline.of(thread))
        }
    }

    companion object {
        /** So lange werden Lesebestätigungen gesammelt (weniger als eine Sekunde – beim Absender sofort blau). */
        const val DELAY_MS = 500L

        /**
         * Höchstens so viele Einträge (Nachrichten, Datums-Chips) unter dem unteren Rand – dann steht man „unten“: Die Liste
         * rückt bei einer neuen Nachricht selbst vor, sie gilt gleich als gelesen, und der Pfeil nach unten ist weg.
         */
        const val FOLLOW_ITEMS = 2

        /** Steht man unten? [bottomIndex] = Nummer des untersten sichtbaren Eintrags (0 = neueste Nachricht). */
        fun follows(bottomIndex: Int): Boolean = bottomIndex <= FOLLOW_ITEMS

        /** Schlüssel einer Timeline: der Chat allein (Haupt-Timeline) bzw. Chat und Wurzel des Threads. */
        fun key(conversationId: String, thread: String?): String = if (thread == null) conversationId else conversationId + "\u0000" + thread

        fun decide(open: Boolean, following: Boolean, interactive: Boolean): Arrival = when {
            // Bildschirm aus: Der Chat pausiert gleich (onHidden) – wie nicht offen, sonst bliebe sie ohne Benachrichtigung.
            !open || !interactive -> Arrival.NOTIFY
            following -> Arrival.READ
            else -> Arrival.SILENT
        }
    }
}
