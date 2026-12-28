package eu.threedns.meshup.share

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import eu.threedns.meshup.R
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaSniffer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Nimmt an MeshUp Geteiltes entgegen (ACTION_SEND/ACTION_SEND_MULTIPLE): Text, Links, Fotos,
 * Videos, Audio und beliebige Dateien. Jedes Teilen wird eine [Session]; ihre Dateien werden
 * sofort in den eigenen Cache kopiert. Das Leserecht der teilenden App gilt nur, solange die
 * empfangende Activity lebt – gesendet wird aber oft später im Hintergrund (Komprimieren,
 * mehrere Chats, Status). Die Kopien liegen im FileProvider und bleiben lesbar.
 */
class ShareInbox(private val context: Context, private val scope: CoroutineScope) {
    sealed interface State {
        /** Kopiert noch; [progress] 0..1, null bei unbekannter Größe. */
        data class Loading(val progress: Float?) : State

        data class Ready(val content: SharedContent) : State

        data class Failed(val message: String) : State
    }

    /** Vorab bekannt, ohne zu kopieren – für die Zielauswahl, solange die Kopien laufen. */
    data class Preview(val text: String?, val kinds: List<ShareKind>) {
        val canPostStatus: Boolean get() = ShareRules.canPostStatus(!text.isNullOrBlank(), kinds)
        val allowsAnonymous: Boolean get() = ShareRules.allowsAnonymous(kinds)
    }

    class Session internal constructor(
        val id: String,
        val preview: Preview,
        internal val dir: File,
        /** Die geteilten Adressen, der Typ aus dem Intent und wie viele Teile gleich abgelehnt wurden – für [snapshot]. */
        internal val sources: List<Uri> = emptyList(),
        internal val intentType: String? = null,
        internal val dropped: Int = 0,
    ) {
        internal val mutableState = MutableStateFlow<State>(State.Loading(0f))
        val state: StateFlow<State> = mutableState.asStateFlow()
        internal var job: Job? = null

        /** Pfade der Kopien relativ zu [dir], in der Reihenfolge der Teile – gesetzt, bevor der Zustand „fertig“ wird. */
        @Volatile
        internal var paths: List<String> = emptyList()

        /** Fertiger Inhalt – wartet auf die Kopien; null, wenn nichts übernommen werden konnte. */
        suspend fun await(): SharedContent? = (state.first { it !is State.Loading } as? State.Ready)?.content
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val root = File(context.cacheDir, "share")
    private val authority = "${context.packageName}.files"

    init {
        // Reste früherer Sitzungen (z. B. nach einem Neustart der App) aufräumen.
        scope.launch(Dispatchers.IO) { cleanup() }
    }

    fun session(id: String): Session? = sessions[id]

    /** Teilen beendet oder abgebrochen: Kopien löschen. */
    fun close(id: String) {
        holds.remove(id)
        val session = sessions.remove(id) ?: return
        session.job?.cancel()
        scope.launch(Dispatchers.IO) { session.dir.deleteRecursively() }
    }

    /** Offene Teile einer Sitzung im Chat (Sendedialog für Fotos/Videos, für Dateien) und deren laufendes Senden. */
    private class Hold(var parts: Int, val sending: MutableList<Job> = mutableListOf())

    private val holds = ConcurrentHashMap<String, Hold>()

    /**
     * Ein einzelner Chat übernimmt das Geteilte mit [parts] Dialogen. Jeder meldet sich mit [release] (gesendet: mit dem
     * Senden, das die Kopien noch liest; verworfen: ohne). Danach werden die Kopien gleich gelöscht, nicht erst nach
     * sechs Stunden ([cleanup]) – wie beim Senden an mehrere Chats.
     */
    fun hold(id: String, parts: Int) {
        if (parts <= 0) close(id) else holds[id] = Hold(parts)
    }

    /**
     * Wie [hold] für Dialoge, die nach einem Neustart zurückkommen (Sendedialog im Chat): Hält die Sitzung schon jemand (nur
     * die Aktivität war neu, der Prozess lief weiter), bleibt es dabei – samt laufendem Senden. Ohne Teile: Kopien gleich weg.
     */
    fun holdAgain(id: String, parts: Int) {
        if (parts <= 0) close(id) else holds.putIfAbsent(id, Hold(parts))
    }

    /** Ein Teil aus [hold] ist erledigt; [sending] = das Senden, nach dem die Kopien weg dürfen. */
    fun release(id: String, sending: Job? = null) {
        val hold = holds[id] ?: return
        val jobs = synchronized(hold) {
            sending?.let { hold.sending += it }
            hold.parts--
            if (hold.parts > 0) return
            hold.sending.toList()
        }
        holds.remove(id, hold)
        scope.launch {
            jobs.forEach { it.join() }
            close(id)
        }
    }

    /**
     * Ein Teilen-Intent; null, wenn er nichts Brauchbares enthält. [callerReads]: Darf die teilende App diese eigene Datei
     * selbst lesen (etwa, weil MeshUp sie ihr gerade geteilt hat)?
     */
    fun receive(intent: Intent, callerReads: (Uri) -> Boolean): Session? {
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return null
        val shared = textOf(intent)
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        val all = streamsOf(intent, ShareRules.textOf(shared, subject) != null)
        // Mit Dateien kein Betreff als Bildunterschrift (etwa „Screenshot (…)“ beim Teilen eines Screenshots).
        val text = ShareRules.textOf(shared, subject, hasFiles = all.isNotEmpty())
        // Nur ContentProvider-Inhalte: „file://“ könnte auf eigene, private Dateien zeigen.
        // Eigene Dateien nur, wenn die teilende App sie auch lesen darf – sonst holte MeshUp ihr fremde Chatinhalte hervor.
        val accepted = all.filter { ShareRules.acceptsScheme(it.scheme) && (!ShareRules.ownFile(it.authority, authority) || callerReads(it)) }
        val streams = accepted.take(ShareRules.MAX_ITEMS)
        val dropped = all.size - streams.size
        if (streams.isEmpty() && text == null) {
            if (all.isNotEmpty()) Log.w(TAG, "Geteilte Inhalte abgelehnt: ${all.map { it.scheme }}")
            return null
        }
        val kinds = streams.map { uri ->
            val type = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            ShareRules.kindOf(ShareRules.mimeOf(type, intent.type, uri.lastPathSegment, ::lookupMime))
        }
        val id = UUID.randomUUID().toString()
        val session = Session(id, Preview(text, kinds), File(root, id), streams, intent.type, dropped)
        sessions[id] = session
        session.job = scope.launch(Dispatchers.IO) { copy(session, text, streams, intent.type, dropped) }
        scope.launch(Dispatchers.IO) { cleanup() }
        return session
    }

    /**
     * Für den gespeicherten Zustand von „Senden an …“: Was [restore] nach einem Neustart des Prozesses braucht – die fertigen
     * Kopien (sie bleiben im Cache) bzw. die geteilten Adressen, solange noch kopiert wird.
     */
    fun snapshot(session: Session): ShareSnapshot {
        val ready = (session.state.value as? State.Ready)?.content
        val paths = session.paths
        val items = if (ready != null && paths.size == ready.items.size) {
            ready.items.mapIndexed { i, item -> ShareSnapshot.Item(paths[i], item.name, item.mime, item.size, item.kind) }
        } else {
            emptyList()
        }
        return ShareSnapshot(
            id = session.id,
            text = ready?.text ?: session.preview.text,
            kinds = session.preview.kinds,
            ready = ready != null && paths.size == ready.items.size,
            items = items,
            skipped = ready?.skipped ?: 0,
            sources = session.sources.map { it.toString() },
            intentType = session.intentType,
            dropped = session.dropped,
        )
    }

    /**
     * Sitzung aus einem [snapshot] zurückholen, etwa nachdem Android den Prozess beendet hat, während „Senden an …“ offen war.
     * Läuft sie noch (nur die Aktivität war neu), bleibt es bei ihr. Sonst aus den Kopien im Cache, neu kopiert aus den
     * geteilten Adressen (ihr Leserecht hängt an der Aktivität, nicht am Prozess) oder nur der Text. Null, wenn nichts mehr
     * da ist – dann schließt die Auswahl mit einem Hinweis.
     */
    fun restore(snapshot: ShareSnapshot): Session? {
        sessions[snapshot.id]?.let { return it }
        // Nur IDs, wie receive sie vergibt – sie werden zum Ordnernamen.
        if (runCatching { UUID.fromString(snapshot.id) }.isFailure) return null
        val dir = File(root, snapshot.id)
        // Nicht von cleanup() wegräumen lassen, solange hier entschieden wird (cleanup nimmt nur Ordner über sechs Stunden).
        if (dir.isDirectory) dir.setLastModified(System.currentTimeMillis())
        val files = snapshot.items.map { if (ShareSnapshot.safePath(it.path)) File(dir, it.path) else null }
        val present = files.all { it != null && it.isFile && it.length() > 0 }
        val sources = snapshot.sources.map(Uri::parse).filter { ShareRules.acceptsScheme(it.scheme) }
        val plan = snapshot.copy(sources = sources.map { it.toString() }).plan(present)
        Log.i(TAG, "Teilen nach Neustart: $plan (${snapshot.items.size} Kopien, ${sources.size} Quellen)")
        val session = Session(snapshot.id, Preview(snapshot.text, snapshot.kinds), dir, sources, snapshot.intentType, snapshot.dropped)
        when (plan) {
            ShareSnapshot.Plan.GONE -> return null
            ShareSnapshot.Plan.READY -> {
                val items = runCatching {
                    snapshot.items.mapIndexed { i, item ->
                        SharedItem(FileProvider.getUriForFile(context, authority, files[i]!!), item.name, item.mime, item.size, item.kind)
                    }
                }.getOrNull() ?: return null
                session.paths = snapshot.items.map { it.path }
                session.mutableState.value = State.Ready(SharedContent(snapshot.text, items, snapshot.skipped))
            }
            ShareSnapshot.Plan.TEXT_ONLY ->
                session.mutableState.value = State.Ready(SharedContent(snapshot.text, emptyList(), snapshot.skippedForText))
            ShareSnapshot.Plan.COPY_AGAIN -> Unit
        }
        sessions.putIfAbsent(snapshot.id, session)?.let { return it }
        if (plan == ShareSnapshot.Plan.COPY_AGAIN) {
            session.job = scope.launch(Dispatchers.IO) {
                // Halbe Kopien von vorher weg; das Leserecht der teilenden App gilt meist noch. Geht gar nichts mehr (etwa die
                // teilende App deinstalliert), heißt es „Teilen abgebrochen – bitte erneut teilen“ statt einer Fehlermeldung.
                dir.deleteRecursively()
                copy(session, snapshot.text, sources, snapshot.intentType, snapshot.dropped, failed = Strings.get(R.string.share_gone))
            }
        }
        return session
    }

    private fun textOf(intent: Intent): CharSequence? {
        runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull()?.let { return it }
        // Manche Apps schicken bei mehreren Teilen eine Liste von Texten.
        runCatching { intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT) }.getOrNull()
            ?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }?.let { return it.joinToString("\n") }
        val clip = intent.clipData ?: return null
        return (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).takeIf { item -> item.uri == null }?.text }
            .filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun streamsOf(intent: Intent, hasText: Boolean): List<Uri> {
        val list = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> runCatching { IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) }.getOrNull()?.let { list += it }
            Intent.ACTION_SEND_MULTIPLE -> {
                runCatching { IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) }.getOrNull()?.let { list += it }
                // Manche Apps (und „am start --eua“) schicken ein Array statt einer Liste.
                if (list.isEmpty()) {
                    runCatching { IntentCompat.getParcelableArrayExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) }.getOrNull()
                        ?.filterIsInstance<Uri>()?.let { list += it }
                }
            }
        }
        // Manche Apps legen die Dateien nur in ClipData – bei einem geteilten Link ist es aber bloß das Vorschaubild.
        if (list.isEmpty() && !ShareRules.clipIsPreview(intent.type, hasText)) {
            intent.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { list += it } }
        }
        return list.distinct()
    }

    private class Meta(val name: String?, val size: Long)

    private fun meta(uri: Uri): Meta = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !c.isNull(it) }?.let { c.getString(it) }
            val size = c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { c.getLong(it) } ?: -1L
            Meta(name, size)
        }
    }.getOrNull() ?: Meta(uri.lastPathSegment, -1L)

    /** [failed]: Hinweis, wenn nichts übernommen werden konnte (sonst der letzte Fehler). */
    private suspend fun copy(session: Session, text: String?, streams: List<Uri>, intentType: String?, dropped: Int, failed: String? = null) {
        val metas = streams.map { meta(it) }
        val total = metas.sumOf { it.size.coerceAtLeast(0) }
        var done = 0L
        var reported = -1
        val items = mutableListOf<SharedItem>()
        val paths = mutableListOf<String>()
        var skipped = dropped
        var lastError: String? = null
        streams.forEachIndexed { index, uri ->
            try {
                val meta = metas[index]
                val type = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                val mime = ShareRules.mimeOf(type, intentType, meta.name, ::lookupMime)
                if (meta.size > FileTransfers.MAX_SIZE) throw IOException(Strings.get(R.string.files_error_too_large))
                val name = ShareRules.fileName(meta.name, mime, "MeshUp_${index + 1}", ::lookupExtension)
                val dir = File(session.dir, index.toString()).apply { mkdirs() }
                val target = File(dir, name)
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Kein Inhalt")
                input.use { inp ->
                    target.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        while (true) {
                            val read = inp.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            written += read
                            if (written > FileTransfers.MAX_SIZE) throw IOException(Strings.get(R.string.files_error_too_large))
                            if (total > 0) {
                                val percent = ((done + written) * 100 / total).toInt().coerceIn(0, 100)
                                if (percent != reported) {
                                    reported = percent
                                    session.mutableState.value = State.Loading(percent / 100f)
                                }
                            } else if (reported != -2) {
                                reported = -2
                                session.mutableState.value = State.Loading(null)
                            }
                        }
                        done += written
                    }
                }
                if (target.length() == 0L) throw IOException(Strings.get(R.string.files_error_empty))
                val contentUri = FileProvider.getUriForFile(context, authority, target)
                // Typ nach dem Inhalt, wenn er dem gemeldeten widerspricht: Bewegte Fotos meldet mancher Galerie-Anbieter
                // als Video – sie gingen sonst als Video (umgewandelt der eingebettete Clip) statt als Foto.
                val head = runCatching { target.inputStream().use(MediaSniffer::head) }.getOrNull()
                val actual = MediaSniffer.contentMime(mime, head)
                if (actual != mime) Log.i(TAG, "Geteilt als $mime, Inhalt ist $actual")
                items += SharedItem(contentUri, name, actual, target.length(), ShareRules.kindOf(actual))
                paths += "$index/$name"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Geteilte Datei nicht übernommen", e)
                skipped++
                lastError = if (e is SecurityException) Strings.get(R.string.share_no_access) else e.message
            }
        }
        session.paths = paths
        session.mutableState.value = if (items.isEmpty() && text == null) {
            State.Failed(failed ?: lastError ?: Strings.get(R.string.share_nothing))
        } else {
            State.Ready(SharedContent(text, items, skipped))
        }
    }

    private fun lookupMime(ext: String): String? = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)

    private fun lookupExtension(mime: String): String? = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)

    /** Kopien, die zu keiner laufenden Sitzung gehören und älter als sechs Stunden sind. */
    private fun cleanup() {
        val now = System.currentTimeMillis()
        root.listFiles()?.forEach { dir ->
            if (!sessions.containsKey(dir.name) && now - dir.lastModified() > MAX_AGE_MS) dir.deleteRecursively()
        }
    }

    private companion object {
        const val TAG = "ShareInbox"
        const val MAX_AGE_MS = 6 * 3600_000L
    }
}
