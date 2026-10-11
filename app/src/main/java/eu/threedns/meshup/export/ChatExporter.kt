package eu.threedns.meshup.export

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.text.format.DateFormat
import android.util.Log
import androidx.core.content.FileProvider
import eu.threedns.meshup.R
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.cards.ICal
import eu.threedns.meshup.cards.VCard
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.Broadcasts
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.Identities
import eu.threedns.meshup.data.Polls
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.StorageRules
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.ExportRow
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.data.isEnded
import eu.threedns.meshup.data.optionList
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaPreparation
import eu.threedns.meshup.files.PreparationCancelledException
import eu.threedns.meshup.files.PreparationProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.ZoneId
import java.util.Locale

/**
 * „Chat exportieren“ wie bei WhatsApp: der Verlauf als .txt („[11.10.26, 14:03:22] Anna: Hallo“, [ChatExportFormat]) bzw. mit
 * Medien als ZIP aus Text und Dateien ([ExportArchive]). Läuft im Hintergrund unter der Benachrichtigung des Vorbereitens
 * ([MediaPreparation], „Chat wird exportiert … 45 %“ mit „Abbrechen“; als Vordergrunddienst, sobald es länger dauert) und
 * schreibt streamend: der Text Seite für Seite in eine Datei, die Medien Block für Block ins ZIP – nichts davon ganz im Speicher.
 * Das Ergebnis liegt im Cache unter export/ (FileProvider) zum Teilen bzw. „Speichern unter …“; ältere Exporte räumt der nächste
 * bzw. der tägliche Aufräumer weg ([clean]).
 *
 * Datenschutz: „Einmal ansehen“ geht nie mit (weder Medium noch Bildunterschrift). In Gruppen, denen man mit Pseudonym
 * beigetreten ist, steht man selbst unter dem Pseudonym und die anderen unter ihrem Namen in der Gruppe – keine eigenen
 * Spitznamen, nichts vom eigenen Profil. Netz-Chats (Bridges) wie gewohnt.
 */
class ChatExporter(
    private val context: Context,
    private val db: AppDatabase,
    private val identities: Identities,
    private val settings: SettingsRepository,
    private val transfers: () -> FileTransfers,
    private val prep: MediaPreparation,
    private val scope: CoroutineScope,
) {
    /** Stand des (einen) Exports; null = keiner. */
    sealed interface State {
        val conversationId: String

        data class Running(override val conversationId: String, val withMedia: Boolean, val percent: Int) : State

        /** Fertig: [file] zum Teilen bzw. Speichern; [missing] = Medien, die nicht auf dem Gerät lagen bzw. nicht zu lesen waren. */
        data class Done(override val conversationId: String, val file: File, val mime: String, val size: Long, val missing: Int) : State {
            val name: String get() = file.name
        }

        data class Failed(override val conversationId: String, val reason: String?) : State

        data class Cancelled(override val conversationId: String) : State
    }

    /** Vorab für den Dialog: Größe des Texts (geschätzt) und der Medien, die mitgingen, dazu der freie Platz. */
    data class Estimate(val messages: Int, val textBytes: Long, val mediaBytes: Long, val freeBytes: Long) {
        fun bytes(withMedia: Boolean): Long = textBytes + if (withMedia) mediaBytes else 0
    }

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()

    @Volatile private var job: Job? = null

    private val root: File get() = File(context.cacheDir, DIR)

    suspend fun estimate(conversationId: String): Estimate = withContext(Dispatchers.IO) {
        val dao = db.storage()
        val messages = dao.messageCount(conversationId)
        val inline = dao.exportInlinePaths(conversationId).sumOf { File(it).length() }
        Estimate(messages, messages * TEXT_BYTES_PER_MESSAGE, dao.exportFileBytes(conversationId) + inline, freeBytes())
    }

    /** Freier Platz dort, wo der Export entsteht. */
    fun freeBytes(): Long = runCatching { StatFs(context.cacheDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    /** Startet den Export; false, wenn schon einer läuft (es gibt immer nur einen). */
    fun start(conversationId: String, withMedia: Boolean): Boolean = synchronized(this) {
        if (job?.isActive == true) return false
        _state.value = State.Running(conversationId, withMedia, 0)
        job = scope.launch(Dispatchers.IO) { run(conversationId, withMedia) }
        true
    }

    /** „Abbrechen“ im Dialog. */
    fun cancel() {
        job?.cancel()
    }

    /** Ergebnis bzw. Fehler gesehen – der Dialog geht zu (die Datei bleibt bis zum Aufräumen, das Teilen liest sie vielleicht noch). */
    fun dismiss(conversationId: String) {
        _state.update { if (it != null && it.conversationId == conversationId && it !is State.Running) null else it }
    }

    private suspend fun run(conversationId: String, withMedia: Boolean) {
        // Der eigene Ordner kommt erst gleich – ältere Exporte (auch abgebrochene) dürfen jetzt weg.
        clean(System.currentTimeMillis(), KEEP_ON_NEW_MS, protectRunning = false)
        val dir = File(root, Crypto.randomBytes(8).toHex())
        try {
            dir.mkdirs()
            val result = prep.item(PreparationProgress.Kind.EXPORT, conversationId) { report ->
                build(conversationId, withMedia, dir) { fraction ->
                    report(fraction)
                    val percent = (fraction * 100).toInt().coerceIn(0, 99)
                    _state.update { s -> if (s is State.Running && s.conversationId == conversationId && s.percent != percent) s.copy(percent = percent) else s }
                }
            }
            _state.value = result
        } catch (e: PreparationCancelledException) {
            dir.deleteRecursively()
            _state.value = State.Cancelled(conversationId)
        } catch (e: CancellationException) {
            dir.deleteRecursively()
            _state.value = State.Cancelled(conversationId)
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Export fehlgeschlagen", e)
            dir.deleteRecursively()
            _state.value = State.Failed(conversationId, e.message)
        }
    }

    private suspend fun build(conversationId: String, withMedia: Boolean, dir: File, progress: (Float) -> Unit): State.Done {
        val texts = AppTexts
        val conv = db.conversations().get(conversationId) ?: throw IOException(texts.get(R.string.export_error_no_chat))
        val anonymous = conv.selfKey != null
        val ownName = ownName(conv)
        val base = ChatExportFormat.safeName(texts.get(R.string.export_file_name, title(conv))).ifEmpty { "MeshUp" }
        val textName = "$base.txt"
        val textFile = File(dir, textName)
        val clock = clock()
        val now = System.currentTimeMillis()
        val total = db.storage().messageCount(conversationId).coerceAtLeast(1)
        val textShare = if (withMedia) TEXT_SHARE else 1f
        val media = if (withMedia) MediaCollector(ExportNames(listOf(textName))) else null
        var done = 0
        var missing = 0
        textFile.bufferedWriter(Charsets.UTF_8, ExportArchive.BUFFER).use { out ->
            var afterTime = Long.MIN_VALUE
            var afterId = ""
            while (true) {
                currentCoroutineContext().ensureActive()
                val page = db.storage().exportPage(conversationId, afterTime, afterId, now, PAGE)
                for (row in page) {
                    val m = row.message
                    val extras = extras(row, media, clock, now)
                    if (extras.missing) missing++
                    val sender = if (m.kind == MessageKind.SYSTEM) null else senderOf(row, ownName, anonymous)
                    val body = ChatExportFormat.body(m, extras, texts)
                    // Thread-Antworten erkennbar: „(im Thread „…“)“ vor dem Text (data.Threads).
                    val shown = if (m.threadRootId != null) ChatExportFormat.threadMark(row.threadRootText, texts) + " " + body else body
                    out.write(ChatExportFormat.entry(clock.stamp(m.timestamp), sender, shown))
                }
                done += page.size
                progress(textShare * done.coerceAtMost(total) / total)
                if (page.size < PAGE) break
                page.last().message.let {
                    afterTime = it.timestamp
                    afterId = it.id
                }
            }
        }
        if (media == null) return State.Done(conversationId, textFile, MIME_TEXT, textFile.length(), 0)
        val zip = File(dir, "$base.zip")
        val bytes = media.parts.sumOf { it.size }.coerceAtLeast(1)
        val failed = ExportArchive.write(zip, textFile, textName, now, media.parts, { part, out -> copy(part, out) }) { written ->
            progress(textShare + (1 - textShare) * (written.toFloat() / bytes).coerceAtMost(1f))
        }
        textFile.delete()
        return State.Done(conversationId, zip, MIME_ZIP, zip.length(), missing + failed)
    }

    /** Sammelt die Beilagen eines Exports mit Medien: eindeutige Namen, fortlaufend gezählt. */
    private class MediaCollector(val names: ExportNames) {
        val parts = ArrayList<ExportArchive.Part>()

        fun add(name: String, size: Long, time: Long, source: Any): String {
            val unique = names.unique(name)
            parts += ExportArchive.Part(unique, size, time, source)
            return unique
        }

        val next: Int get() = parts.size + 1
    }

    /** P2P-Datei als Quelle einer Beilage (entschlüsselt beim Schreiben, Block für Block). */
    private data class BlockFile(val fileId: String)

    private suspend fun extras(row: ExportRow, media: MediaCollector?, clock: ExportClock, now: Long): ExportExtras {
        val m = row.message
        if (m.deleted || m.viewOnce) return ExportExtras()
        val day = clock.day(m.timestamp)
        return when (m.kind) {
            MessageKind.IMAGE -> attachFile(media, m.mediaPath, m.timestamp) { n, ext -> ChatExportFormat.attachmentName(MessageKind.IMAGE, n, day, ext.ifEmpty { "jpg" }) }
            MessageKind.VOICE -> when {
                m.mediaPath != null || m.fileId == null ->
                    attachFile(media, m.mediaPath, m.timestamp) { n, ext -> ChatExportFormat.attachmentName(MessageKind.VOICE, n, day, ext.ifEmpty { "ogg" }) }
                else -> attachBlocks(media, row, m.timestamp, null) { n ->
                    ChatExportFormat.attachmentName(MessageKind.VOICE, n, day, extensionOf(row.fileName, row.fileMime, "ogg"))
                }
            }
            MessageKind.FILE -> attachBlocks(media, row, m.timestamp, row.fileName) { n ->
                val video = row.fileMime?.startsWith("video/") == true
                ChatExportFormat.attachmentName(MessageKind.FILE, n, day, extensionOf(row.fileName, row.fileMime, "bin"), row.fileName, m.videoNote, video)
            }
            MessageKind.CONTACT, MessageKind.EVENT -> {
                val card = readCard(m.kind, m.mediaPath)
                val attached = media?.let { c ->
                    val file = m.mediaPath?.let(::File)?.takeIf { it.isFile } ?: return@let null
                    val label = Cards.label(m.kind, m.text, AppTexts) ?: AppTexts.get(R.string.data_file)
                    c.add(ChatExportFormat.safeName(label, 80).ifEmpty { "card" } + "." + file.extension.ifEmpty { if (m.kind == MessageKind.CONTACT) "vcf" else "ics" }, file.length(), m.timestamp, file)
                }
                ExportExtras(attached = attached, card = card)
            }
            MessageKind.POLL -> ExportExtras(poll = pollText(m.id, now))
            else -> ExportExtras()
        }
    }

    /** Foto, Sprachnachricht: beilegen, wenn mit Medien und die Datei da ist; sonst „nicht auf diesem Gerät“ bzw. „ausgeschlossen“. */
    private fun attachFile(media: MediaCollector?, path: String?, time: Long, name: (Int, String) -> String): ExportExtras {
        media ?: return ExportExtras()
        val file = path?.let(::File)?.takeIf { it.isFile } ?: return ExportExtras(missing = true)
        return ExportExtras(attached = media.add(name(media.next, file.extension), file.length(), time, file))
    }

    /** Datei (Video, Dokument, lange Sprachnachricht): beilegen, wenn mit Medien und ganz geladen bzw. eigen. */
    private fun attachBlocks(media: MediaCollector?, row: ExportRow, time: Long, fileName: String?, name: (Int) -> String): ExportExtras {
        val fileId = row.message.fileId
        media ?: return ExportExtras(fileName = fileName)
        if (fileId == null || row.fileReady != true) return ExportExtras(fileName = fileName, missing = true)
        return ExportExtras(attached = media.add(name(media.next), row.fileSize ?: 0, time, BlockFile(fileId)), fileName = fileName)
    }

    private suspend fun copy(part: ExportArchive.Part, out: OutputStream): Boolean = when (val source = part.source) {
        is File -> runCatching { source.inputStream().use { copyStream(it, out) } }
            .onFailure { if (it is CancellationException) throw it else Log.w(TAG, "Beilage nicht lesbar: ${part.name}", it) }
            .isSuccess
        is BlockFile -> runCatching { transfers().copyPlain(source.fileId, out) }
            .onFailure { if (it is CancellationException) throw it else Log.w(TAG, "Datei nicht lesbar: ${part.name}", it) }
            .getOrDefault(false)
        else -> false
    }

    private suspend fun copyStream(input: InputStream, out: OutputStream) {
        val buffer = ByteArray(ExportArchive.BUFFER)
        var sinceCheck = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            sinceCheck += n
            if (sinceCheck >= CHECK_BYTES) {
                sinceCheck = 0
                currentCoroutineContext().ensureActive()
            }
        }
    }

    /** Kontakt bzw. Termin lesbar aus seiner Datei; null, wenn sie fehlt oder nicht zu lesen ist (dann die Kurzfassung). */
    private fun readCard(kind: Int, path: String?): String? = runCatching {
        val file = path?.let(::File)?.takeIf { it.isFile && it.length() in 1..MAX_CARD_BYTES } ?: return null
        val text = file.readText(Charsets.UTF_8)
        if (kind == MessageKind.CONTACT) {
            VCard.parse(text).takeIf { it.isNotEmpty() }?.let { Cards.contactsFallback(it, AppTexts) }
        } else {
            ICal.parse(text).singleOrNull()?.let { Cards.eventFallback(it, AppTexts, Locale.getDefault(), ZoneId.systemDefault()) }
        }
    }.getOrNull()

    private suspend fun pollText(messageId: String, now: Long): PollText? {
        val poll = db.polls().get(messageId) ?: return null
        val options = poll.optionList()
        val counts = Polls.tally(options.size, db.polls().votes(messageId)).map { it.size }
        return PollText(options.zip(counts), poll.isEnded(now))
    }

    /** Absender einer Nachricht: man selbst unter dem eigenen Namen bzw. Pseudonym, die anderen wie im Chat (anonym: Name in der Gruppe). */
    private fun senderOf(row: ExportRow, ownName: String, anonymous: Boolean): String {
        val m = row.message
        if (m.outgoing || identities.isMine(m.senderKey)) return ownName
        if (anonymous) return row.memberName ?: ChatRepository.fallbackName(m.senderKey)
        return row.senderName?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(m.senderKey)
    }

    /** Eigener Name im Export: das Profil – in anonym beigetretenen Gruppen nur das Pseudonym. */
    private suspend fun ownName(conv: ConversationEntity): String {
        val self = conv.selfKey ?: return settings.profile.value.name.trim().ifEmpty { AppTexts.get(R.string.data_you) }
        return db.groups().members(conv.id).firstOrNull { it.memberKey == self }?.name?.takeIf { it.isNotBlank() }
            ?: identities.pseudonymEntity(self)?.name?.takeIf { it.isNotBlank() }
            ?: AppTexts.get(R.string.export_anonymous)
    }

    /** Name des Chats wie in der Chatliste – für den Dateinamen („MeshUp-Chat mit Anna“). */
    private suspend fun title(conv: ConversationEntity): String = when (conv.type) {
        ConversationType.GROUP -> conv.title?.takeIf { it.isNotBlank() } ?: AppTexts.get(R.string.data_group)
        ConversationType.BROADCAST -> Broadcasts.title(conv.title, db.groups().members(conv.id).size)
        ConversationType.NETWORK -> conv.title?.takeIf { it.isNotBlank() }
            ?: conv.peerKey?.let { db.net().extContact(it)?.name }?.takeIf { it.isNotBlank() }
            ?: AppTexts.get(R.string.net_unknown_contact)
        else -> conv.peerKey?.let { key -> db.contacts().get(key)?.displayName() ?: ChatRepository.fallbackName(key) } ?: "MeshUp"
    }

    /** Datum und Uhrzeit wie auf dem Gerät eingestellt (Sprache, 12/24 Stunden, Zeitzone). */
    private fun clock(): ExportClock {
        val locale = Locale.getDefault()
        val date = runCatching { DateFormat.getBestDateTimePattern(locale, "ddMMyy") }.getOrNull() ?: "dd.MM.yy"
        val time = if (DateFormat.is24HourFormat(context)) "HH:mm:ss" else runCatching { DateFormat.getBestDateTimePattern(locale, "hmmssa") }.getOrNull() ?: "h:mm:ss a"
        return ExportClock(date, time, locale, ZoneId.systemDefault())
    }

    // ---------------------------------------------------------------- Teilen, Speichern, Aufräumen

    /** Android-Teilen-Blatt für das Ergebnis (nur Leserecht für die gewählte App). */
    fun shareIntent(done: State.Done): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", done.file)
        val send = Intent(Intent.ACTION_SEND)
            .setType(done.mime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, done.name.substringBeforeLast('.'))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(done.name, uri)
        return Intent.createChooser(send, AppTexts.get(R.string.export_share_title))
    }

    /** „Speichern unter …“: das Ergebnis in die gewählte Datei (Speicherzugriffs-Framework). */
    suspend fun saveTo(done: State.Done, target: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val out = context.contentResolver.openOutputStream(target, "wt") ?: error("Ziel nicht beschreibbar")
            out.use { o -> done.file.inputStream().use { copyStream(it, o) } }
        }.onFailure { if (it is CancellationException) throw it else Log.w(TAG, "Speichern fehlgeschlagen", it) }.isSuccess
    }

    /**
     * Exporte, die nicht mehr gebraucht werden: älter als [maxAgeMs] (0 = alle) und nicht der zuletzt fertige; solange einer
     * läuft ([protectRunning]), auch keine jungen Ordner – einer davon ist seiner. Liefert die Bytes.
     */
    fun clean(now: Long = System.currentTimeMillis(), maxAgeMs: Long = KEEP_MS, protectRunning: Boolean = true): Long {
        val keep = (_state.value as? State.Done)?.file?.parentFile
        val running = protectRunning && job?.isActive == true
        var freed = 0L
        root.listFiles()?.forEach { dir ->
            if (dir == keep || (running && !StorageRules.olderThan(dir.lastModified(), now, RUNNING_GRACE_MS))) return@forEach
            if (!StorageRules.olderThan(dir.lastModified(), now, maxAgeMs) && maxAgeMs > 0) return@forEach
            val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            if (dir.deleteRecursively()) freed += size
        }
        return freed
    }

    /** Größe der Exporte, die [clean] mit [maxAgeMs] löschen würde (für „Temporäre Dateien“). */
    fun cleanableBytes(now: Long = System.currentTimeMillis(), maxAgeMs: Long = 0): Long {
        val keep = (_state.value as? State.Done)?.file?.parentFile
        val running = job?.isActive == true
        return root.listFiles()?.filter { dir ->
            dir != keep && !(running && !StorageRules.olderThan(dir.lastModified(), now, RUNNING_GRACE_MS)) &&
                (maxAgeMs <= 0 || StorageRules.olderThan(dir.lastModified(), now, maxAgeMs))
        }?.sumOf { dir -> dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } } ?: 0L
    }

    companion object {
        private const val TAG = "ChatExporter"

        /** Ordner im Cache (res/xml/file_paths.xml). */
        const val DIR = "export"

        const val MIME_TEXT = "text/plain"
        const val MIME_ZIP = "application/zip"

        /** Nachrichten je Abfrage. */
        private const val PAGE = 500

        /** Anteil des Texts am Fortschritt, wenn Medien dazukommen (die Medien machen fast alles aus). */
        private const val TEXT_SHARE = 0.1f

        /** Grobe Größe einer Zeile im Text – nur für die Schätzung vorab. */
        const val TEXT_BYTES_PER_MESSAGE = 80L

        /** Ab dieser Größe warnt der Dialog vor dem Export. */
        const val LARGE_BYTES = 1024L * 1024 * 1024

        private const val MAX_CARD_BYTES = 256L * 1024
        private const val CHECK_BYTES = 4L * 1024 * 1024

        /** Fertige Exporte bleiben so lange (das Teilen liest sie vielleicht noch); der tägliche Aufräumer nimmt [KEEP_MS]. */
        const val KEEP_ON_NEW_MS = 3600_000L
        const val KEEP_MS = 24 * 3600_000L

        /** Ein Ordner, der jünger ist, kann zum laufenden Export gehören. */
        private const val RUNNING_GRACE_MS = 6 * 3600_000L

        /** Sicherheitsabstand zum freien Platz: So viel soll nach dem Export noch frei sein. */
        const val SPACE_MARGIN_BYTES = 200L * 1024 * 1024

        /** Endung für eine Beilage: aus dem Dateinamen, sonst aus dem Typ, sonst [fallback]. */
        fun extensionOf(name: String?, mime: String?, fallback: String): String {
            name?.substringAfterLast('.', "")?.takeIf { it.isNotEmpty() && it.length <= 8 && it.all(Char::isLetterOrDigit) }?.let { return it }
            return when (mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)) {
                "video/mp4" -> "mp4"
                "video/webm" -> "webm"
                "video/quicktime" -> "mov"
                "image/jpeg" -> "jpg"
                "image/png" -> "png"
                "image/gif" -> "gif"
                "image/webp" -> "webp"
                "audio/ogg", "audio/opus" -> "ogg"
                "audio/mpeg" -> "mp3"
                "audio/mp4", "audio/aac" -> "m4a"
                "application/pdf" -> "pdf"
                "text/plain" -> "txt"
                else -> fallback
            }
        }
    }
}
