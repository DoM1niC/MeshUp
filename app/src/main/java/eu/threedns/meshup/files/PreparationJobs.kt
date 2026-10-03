package eu.threedns.meshup.files

import eu.threedns.meshup.R
import eu.threedns.meshup.files.PreparationProgress.Kind
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Über „Abbrechen“ in der Benachrichtigung beendet – für den Aufrufer ein gewöhnlicher Fehler, die Nachricht bleibt als „nicht gesendet“. */
class PreparationCancelledException : IOException() {
    // Text erst bei Bedarf (in Unit-Tests gibt es keine Ressourcen).
    override val message: String
        get() = runCatching { Strings.get(R.string.mediaprep_cancelled) }.getOrDefault("Abgebrochen")
}

/**
 * Was gerade vorbereitet wird – angemeldete Vorgänge samt Fortschritt und Abbrechen, ohne Android (Unit-Tests).
 * Die Benachrichtigung, den Dienst und den WakeLock darum herum hat [MediaPreparation]; [changed] meldet ihr jede
 * Änderung.
 */
class PreparationJobs(private val clock: () -> Long, private val changed: () -> Unit) {
    /** Ein angemeldeter Vorgang. */
    internal class Entry(
        val baseKind: Kind,
        val conversationId: String?,
        val chats: Int,
        val total: Int,
        val startedAt: Long,
    ) {
        @Volatile var index = 0

        /** Art des gerade laufenden Teils (in einem [Batch]); null zwischen den Teilen. */
        @Volatile var itemKind: Kind? = null

        @Volatile var progress = 0f

        @Volatile var job: Job? = null

        @Volatile var cancelled = false

        /** Teilen behält seinen Titel („Wird an 3 Chats gesendet …“), sonst sagt der laufende Teil, was passiert. */
        val kind: Kind get() = if (baseKind == Kind.SHARE) Kind.SHARE else itemKind ?: baseKind

        fun part() = PreparationProgress.Part(kind, conversationId, chats, index, total, progress, startedAt)
    }

    /**
     * Ein Vorgang aus mehreren Teilen. Steht im Coroutine-Kontext: Teile ([item]) darin melden ihren Fortschritt
     * hierher, abgebrochen wird der ganze Vorgang.
     */
    class Batch internal constructor(internal val owner: PreparationJobs, internal val entry: Entry) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Batch>

        /** Teil [index] (ab 0) ist dran. */
        fun at(index: Int) {
            entry.index = index.coerceIn(0, entry.total - 1)
            entry.itemKind = null
            entry.progress = 0f
            owner.changed()
        }
    }

    private val lock = Any()
    private val entries = ArrayList<Entry>()

    /** Teile, die in dieser Runde schon fertig sind, während andere noch laufen. */
    private var done = 0

    /** Läuft gerade etwas? */
    val busy: Boolean get() = synchronized(lock) { entries.isNotEmpty() }

    /** Alles Laufende zusammengefasst; null, wenn nichts läuft. */
    fun summary(): PreparationProgress.Summary? = synchronized(lock) { PreparationProgress.summarize(entries.map { it.part() }, done) }

    /**
     * Nur was für Chat [conversationId] vorbereitet wird; null, wenn dort nichts läuft – für die Karte im Chat, auch
     * wenn ihn jemand anders angestoßen hat (Chat wieder geöffnet, „Erneut senden“, Computer, Teilen an diesen Chat).
     */
    fun summaryFor(conversationId: String): PreparationProgress.Summary? = synchronized(lock) {
        PreparationProgress.summarize(entries.filter { it.conversationId == conversationId }.map { it.part() })
    }

    /**
     * Einen Teil vorbereiten, der spürbar dauern kann (Video umwandeln, Datei verschlüsseln). [block] meldet seinen
     * Fortschritt 0..1. In einem [batch] zählt er dort mit; sonst ist er ein eigener Vorgang. Wird er über die
     * Benachrichtigung abgebrochen ([cancelAll]), wirft er [PreparationCancelledException].
     */
    suspend fun <T> item(kind: Kind, conversationId: String?, block: suspend (report: (Float) -> Unit) -> T): T {
        val batch = currentCoroutineContext()[Batch]?.takeIf { it.owner === this }
        if (batch != null) {
            val e = batch.entry
            e.itemKind = kind
            e.progress = 0f
            changed()
            try {
                return block { p -> report(e, p) }
            } finally {
                e.itemKind = null
                e.progress = 1f
                changed()
            }
        }
        val entry = Entry(kind, conversationId, chats = 1, total = 1, startedAt = clock())
        return run(entry) { block { p -> report(entry, p) } }
    }

    /**
     * Mehrere Teile als ein Vorgang: Album, Teilen an [chats] Chats ([Kind.SHARE]), mehrere Dateien vom Computer.
     * [block] sagt mit [Batch.at], welcher Teil dran ist. Über die Benachrichtigung abgebrochen, wird [block] wie
     * ein Job abgebrochen; der Aufrufer bekommt danach [PreparationCancelledException].
     */
    suspend fun <T> batch(kind: Kind, conversationId: String?, total: Int, chats: Int = 1, block: suspend (Batch) -> T): T {
        val entry = Entry(kind, conversationId, chats, total.coerceAtLeast(1), clock())
        val batch = Batch(this, entry)
        return run(entry) { withContext(batch) { block(batch) } }
    }

    /** „Abbrechen“: alles, was gerade vorbereitet wird. Liefert die Zahl der Vorgänge. */
    fun cancelAll(): Int = cancel(synchronized(lock) { entries.toList() })

    /** ✕ an der Karte im Chat: nur, was für Chat [conversationId] vorbereitet wird. Liefert die Zahl der Vorgänge. */
    fun cancel(conversationId: String): Int = cancel(synchronized(lock) { entries.filter { it.conversationId == conversationId } })

    private fun cancel(list: List<Entry>): Int {
        list.forEach {
            it.cancelled = true
            it.job?.cancel(CancellationException(CANCELLED))
        }
        return list.size
    }

    private fun report(e: Entry, p: Float) {
        val v = p.coerceIn(0f, 1f)
        if (v == e.progress) return
        e.progress = v
        changed()
    }

    private suspend fun <T> run(entry: Entry, block: suspend () -> T): T {
        synchronized(lock) { entries += entry }
        changed()
        try {
            return coroutineScope {
                // Eigener Job je Vorgang: Abbrechen trifft nur ihn, nicht den Aufrufer (etwa eine Anfrage vom Computer).
                val work = async(start = CoroutineStart.LAZY) { block() }
                entry.job = work
                if (entry.cancelled) work.cancel(CancellationException(CANCELLED))
                work.await()
            }
        } catch (e: CancellationException) {
            // Über die Benachrichtigung abgebrochen, der Aufrufer selbst läuft weiter: für ihn ein gewöhnlicher Fehler.
            if (entry.cancelled && currentCoroutineContext().isActive) throw PreparationCancelledException()
            throw e
        } finally {
            synchronized(lock) {
                entries -= entry
                done = if (entries.isEmpty()) 0 else done + entry.total
            }
            changed()
        }
    }

    private companion object {
        const val CANCELLED = "Vorbereiten abgebrochen"
    }
}
