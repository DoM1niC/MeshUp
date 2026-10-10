package eu.threedns.meshup.mesh

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Die letzten Wach-Phasen im Hintergrund – für Einstellungen → Verbindungen („Im Hintergrund wach“ → Details): wann die
 * App aufwachte, wodurch ([Trigger]), wie lange sie wach blieb und was sie dabei am längsten hielt ([SleepPolicy.Reason]).
 * Nur auf diesem Gerät (SharedPreferences), ohne Inhalte, Namen oder Schlüssel; höchstens [MAX] Einträge, neueste zuerst.
 *
 * Eine Phase beginnt, wenn die schlafende App geweckt wird (MeshController), und endet, wenn sie wieder einschläft. Endet
 * der Prozess vorher, steht beim nächsten Start „Dauer unbekannt“ ([UNKNOWN]). Dazu zählt [today], wie oft die App heute
 * aufwachte und wie lange sie wach war – bei häufigen Weckrufen reichen zehn Einträge nur für Minuten.
 * [dayOf]: Kalendertag einer Zeit (Standard: lokale Zeitzone).
 */
class WakeLog(
    private val prefs: SharedPreferences?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val dayOf: (Long) -> Long = ::localDay,
) {
    /** Was die schlafende App geweckt hat. */
    enum class Trigger {
        /** Weckruf per Push (ntfy oder FCM). */
        PUSH,

        /** Ein verknüpfter Computer hat sich verbunden (bzw. braucht den Dienst). */
        DESKTOP,

        /** Android hat den Dienst nach dem Ende des Prozesses neu gestartet. */
        RESTART,

        /** Der exakte Wecker (WakeAlarm), aus dem der Dienst starten darf. */
        ALARM,

        /** Die Prüfung im Schlaf (OfflineCheckJob): kein Internet, Computer wieder erreichbar bzw. Nachrichten warten. */
        CHECK,

        /** Die App wurde geöffnet. */
        APP,

        /** Das Handy wurde gestartet. */
        BOOT,

        /** Eine geplante Nachricht, eine beendete Umfrage oder ein fertig vorbereitetes Video ging raus. */
        SCHEDULED,

        /** Das Internet fiel weg (Netz-Rückruf im laufenden Prozess). */
        OFFLINE,

        /** Der Dienst wurde anders gestartet (etwa beim Umschalten des Funkgeräts). */
        SERVICE,
    }

    /** Eine Phase: Beginn [at], Ende [end] ([RUNNING], [UNKNOWN] oder ms seit 1970), was sie am längsten hielt ([held]). */
    @Serializable
    data class Entry(val at: Long, val trigger: Trigger, val end: Long = RUNNING, val held: SleepPolicy.Reason? = null)

    /** Heute ([day], Kalendertag): so oft aufgewacht, so lange wach (abgeschlossene Phasen, ms). */
    @Serializable
    data class Today(val day: Long = 0, val wakes: Int = 0, val awakeMs: Long = 0)

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Entry.serializer())

    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private val _today = MutableStateFlow(prefs?.getString(KEY_TODAY, null)?.let { runCatching { json.decodeFromString(Today.serializer(), it) }.getOrNull() } ?: Today())

    /** Wie oft heute aufgewacht und wie lange wach – von einem früheren Tag: leer. */
    fun today(): Today = _today.value.takeIf { it.day == dayOf(clock()) } ?: Today(dayOf(clock()))

    /** Ändert sich mit jeder Phase (für die Anzeige). */
    val todayChanges: StateFlow<Today> = _today.asStateFlow()

    /** Läuft in diesem Prozess gerade eine Phase? */
    @Volatile
    var open = false
        private set

    /** Wie lange welcher Grund die laufende Phase schon hielt (ms), und der zuletzt gemeldete samt Zeitpunkt. */
    private val held = HashMap<SleepPolicy.Reason, Long>()
    private var current: SleepPolicy.Reason? = null
    private var currentSince = 0L

    /** Zuletzt sicher wach (Beginn bzw. letzte Meldung eines Grunds) – Ende, falls die Engine ohne uns einschlief. */
    private var lastAlive = 0L

    /** Die schlafende App ist eben aufgewacht – außer es läuft schon eine Phase. */
    @Synchronized
    fun begin(trigger: Trigger) {
        if (open) return
        val now = clock()
        open = true
        held.clear()
        current = null
        lastAlive = now
        save(begin(_entries.value, Entry(now, trigger)))
        saveToday(today().let { it.copy(wakes = it.wakes + 1) })
    }

    /** Läuft eine Phase, und kam binnen [ms] ein Lebenszeichen (Beginn oder Grund)? */
    @Synchronized
    fun aliveWithin(ms: Long): Boolean = open && clock() - lastAlive < ms

    /** Der Grund, aus dem die App gerade wach ist (alle paar Sekunden aus der Einschlaf-Prüfung). */
    @Synchronized
    fun hold(reason: SleepPolicy.Reason) {
        if (!open) return
        val now = clock()
        tally(now)
        current = reason.takeIf { it != SleepPolicy.Reason.NONE }
        currentSince = now
        lastAlive = now
    }

    /** Die App schläft wieder; [stale] = sie schlief schon, ohne dass wir es merkten – dann zählt die letzte Meldung. */
    @Synchronized
    fun end(stale: Boolean = false) {
        if (!open) return
        val now = if (stale) lastAlive else clock()
        tally(now)
        open = false
        val longest = held.maxByOrNull { it.value }?.key
        val began = _entries.value.firstOrNull()?.takeIf { it.end == RUNNING }?.at
        save(end(_entries.value, now, longest))
        // Über Mitternacht: zählt zum neuen Tag, aber nur ab dessen Beginn wäre genauer – hier genügt die ganze Phase.
        if (began != null) saveToday(today().let { it.copy(awakeMs = it.awakeMs + (now - began).coerceAtLeast(0)) })
    }

    private fun tally(now: Long) {
        current?.let { held[it] = (held[it] ?: 0) + (now - currentSince).coerceAtLeast(0) }
        currentSince = now
    }

    private fun load(): List<Entry> {
        val stored = prefs?.getString(KEY, null)?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()
        // Aus einem früheren Prozess noch offen: Er endete, ohne dass die App einschlief.
        val fixed = afterRestart(stored)
        if (fixed != stored) persist(fixed)
        return fixed
    }

    private fun saveToday(t: Today) {
        _today.value = t
        prefs?.edit()?.putString(KEY_TODAY, json.encodeToString(Today.serializer(), t))?.apply()
    }

    private fun save(list: List<Entry>) {
        _entries.value = list
        persist(list)
    }

    private fun persist(list: List<Entry>) {
        prefs?.edit()?.putString(KEY, json.encodeToString(serializer, list))?.apply()
    }

    companion object {
        /** So viele Phasen bleiben. */
        const val MAX = 10

        /** [Entry.end]: läuft noch. */
        const val RUNNING = 0L

        /** [Entry.end]: Der Prozess endete vorher – Dauer unbekannt. */
        const val UNKNOWN = -1L

        const val PREFS = "wake_log"
        private const val KEY = "entries"
        private const val KEY_TODAY = "today"

        /** Kalendertag in der lokalen Zeitzone. */
        fun localDay(time: Long): Long = java.time.Instant.ofEpochMilli(time).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()

        /** Neue Phase vorn, alte fallen hinten weg. */
        fun begin(list: List<Entry>, entry: Entry): List<Entry> = (listOf(entry) + list).take(MAX)

        /** Die laufende (neueste) Phase endet um [at]. */
        fun end(list: List<Entry>, at: Long, held: SleepPolicy.Reason?): List<Entry> {
            val first = list.firstOrNull()?.takeIf { it.end == RUNNING } ?: return list
            return listOf(first.copy(end = at.coerceAtLeast(first.at), held = held)) + list.drop(1)
        }

        /** Nach einem Neustart des Prozesses: Was noch lief, endete unbemerkt. */
        fun afterRestart(list: List<Entry>): List<Entry> = list.map { if (it.end == RUNNING) it.copy(end = UNKNOWN) else it }
    }
}
