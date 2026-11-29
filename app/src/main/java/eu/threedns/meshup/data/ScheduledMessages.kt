package eu.threedns.meshup.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ScheduledMessageEntity
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.files.PreparationCancelledException
import eu.threedns.meshup.files.PreparationJobs
import eu.threedns.meshup.files.PreparationProgress
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.Mentions
import eu.threedns.meshup.notifications.ScheduledSendReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Geplante Nachrichten: Langer Druck auf Senden → „Senden planen“. Zum Zeitpunkt geht die Nachricht
 * wie jede andere Textnachricht über [ChatRepository.sendText] raus – ist niemand erreichbar, wartet
 * sie im Postausgang. Bis dahin liegt sie nur auf diesem Gerät.
 *
 * Fotos, Videos und Dateien ([ScheduledMedia], auch mehrere als Album, je mit Bildunterschrift) ebenso: Beim Planen
 * kommen Kopien in den App-Speicher ([ScheduledFiles]), zum Zeitpunkt gehen sie wie beim sofortigen Senden raus
 * (ChatRepository.sendImage, sendVideo, sendFile – Komprimieren, Umwandeln und Zuschneiden erst dann, Videos und
 * Originale unter dem Vordergrunddienst des Vorbereitens), danach sind die Kopien weg. Sprachnachrichten nicht: Sie
 * entstehen im Augenblick, und die eingerastete Aufnahme kennt keine Vorschau, aus der man sie in Ruhe planen könnte.
 *
 * Wecker: ein einziger AlarmManager-Wecker für die nächste fällige Nachricht. Exakte Wecker
 * (setExactAndAllowWhileIdle) sind pünktlich – auch im Ruhemodus – und erlauben es, danach kurz die
 * Verbindung aufzubauen. Ab Android 12 brauchen sie „Wecker und Erinnerungen“
 * (SCHEDULE_EXACT_ALARM), die neu installierte Apps ab Android 14 nicht mehr von selbst haben; die App
 * fragt danach, wenn man eine Nachricht plant. USE_EXACT_ALARM wäre ohne Nachfrage erteilt, ist aber
 * Weckern und Kalendern vorbehalten – ein Messenger gehört nicht dazu. Ohne Erlaubnis gibt es einen
 * ungenauen Wecker mit 10-Minuten-Fenster ([Scheduling.INEXACT_WINDOW_MS]). Läuft die App, schaut
 * außerdem der 30-Sekunden-Takt im AppContainer nach fälligen Nachrichten. Nach einem Neustart des
 * Geräts (und nach Updates) stellt der BootReceiver den Wecker neu; Verpasstes geht dann sofort raus.
 *
 * Derselbe Wecker postet auch die geplanten Beiträge des Feeds ([ScheduledExtra], data.FeedRepository) – kein zweiter daneben.
 */
/**
 * Weiteres Geplantes am selben Wecker wie die geplanten Nachrichten – die geplanten Beiträge des Feeds (data.FeedRepository).
 * [ScheduledMessages] fragt es bei jedem Wecker, Start, Neustart des Geräts und im 30-Sekunden-Takt mit ab, stellt den Wecker
 * auf das Frühere von beidem und lässt die Ordner seiner Kopien (ScheduledFiles) beim Aufräumen stehen.
 */
interface ScheduledExtra {
    /** Zeitpunkt des Nächsten (ohne das, was gerade rausgeht); null = nichts geplant. */
    suspend fun next(): Long?

    /** Alles bis [now] Fällige anstoßen; liefert die Anzahl. */
    suspend fun sendDue(now: Long): Int

    /** Warten, bis das Angestoßene raus ist (der Aufrufer begrenzt die Zeit). */
    suspend fun awaitSending()

    /** IDs, deren Kopien unter filesDir/scheduled/ noch gebraucht werden. */
    suspend fun ids(): Set<String>
}

class ScheduledMessages(
    private val context: Context,
    db: AppDatabase,
    private val repo: ChatRepository,
    /** Medien werden hier gesendet – der Wecker wartet nicht, bis ein Video umgewandelt ist. */
    private val scope: CoroutineScope,
) {
    private val dao = db.scheduled()
    private val mutex = Mutex()
    private val alarms: AlarmManager? = context.getSystemService(AlarmManager::class.java)

    /** Kopien geplanter Fotos, Videos und Dateien. */
    val files = ScheduledFiles(context, MediaCompressor(context))

    /** Geplante Feed-Beiträge am selben Wecker ([ScheduledExtra]); setzt der AppContainer. */
    var extra: ScheduledExtra? = null

    /** Etwas wurde verschickt – kurz verbinden, damit es gleich zugestellt wird (MeshController). */
    var onSent: () -> Unit = {}

    /** Geplante Medien, die gerade rausgehen ([sendMedia]). */
    private val sending: MutableSet<Job> = ConcurrentHashMap.newKeySet()

    /**
     * IDs geplanter Medien, die gerade rausgehen. Ihre Zeile bleibt stehen, bis alle Teile im Chat stehen ([sendMedia]) – endete
     * der Prozess beim Vorbereiten (ein Video braucht Minuten), wäre die Nachricht sonst spurlos weg. Der Merker verhindert,
     * dass Wecker, 30-Sekunden-Takt oder „Jetzt senden“ sie in dieser Zeit ein zweites Mal nehmen ([claim]).
     */
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Geplante Nachrichten des Chats – ohne die, die gerade rausgehen ([inFlight]; ihre Zeile ändert sich beim Beginn und Ende). */
    fun observe(conversationId: String): Flow<List<ScheduledMessageEntity>> =
        dao.observe(conversationId).map { list -> if (inFlight.isEmpty()) list else list.filter { it.id !in inFlight } }

    /**
     * Geht die geplante Nachricht [id] gerade raus ([inFlight])? Dann zeigt [observe] sie nicht mehr, und [update], [updateMedia]
     * und [delete] tun nichts – wer von außen ändert oder löscht (Computer), kann das vorher sagen.
     */
    fun isSending(id: String): Boolean = id in inFlight

    /** Chat einer geplanten Nachricht; null = gibt es nicht (mehr). */
    suspend fun conversationOf(id: String): String? = dao.get(id)?.conversationId

    /** Dürfen exakte Wecker gestellt werden? (bis Android 11 immer) */
    fun canScheduleExact(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms?.canScheduleExactAlarms() == true

    /**
     * Nachricht planen; null = leer, Chat unbekannt oder Zeitpunkt ungültig (vorbei bzw. mehr als ein Jahr hin). [mentions] =
     * Erwähnungen im Text (gehen zum Zeitpunkt mit); [thread] = im Thread mit dieser Wurzel (data.Threads), [replyTo] ist dann eine
     * echte Antwort darin.
     */
    suspend fun schedule(
        conversationId: String,
        text: String,
        replyTo: String?,
        at: Long,
        mentions: List<Mention> = emptyList(),
        thread: String? = null,
    ): String? {
        val now = System.currentTimeMillis()
        val (body, spans) = Mentions.trimmed(text, mentions, ChatRepository.MAX_TEXT)
        val clean = body.takeIf { it.isNotEmpty() } ?: return null
        if (!Scheduling.isValid(at, now) || repo.getConversation(conversationId) == null) return null
        val id = UUID.randomUUID().toString()
        dao.upsert(ScheduledMessageEntity(id, conversationId, clean, replyTo, at, now, Mentions.encode(spans), threadRootId = thread))
        arm()
        return id
    }

    /**
     * Fotos, Videos bzw. Dateien planen: [sources] (je mit Bildunterschrift; mehrere Fotos und Videos werden ein Album) in den
     * App-Speicher kopieren und für [at] vormerken – in [quality], als „Einmal ansehen“ nur ein einzelnes Foto oder Video.
     * [onProgress] 0..1 beim Kopieren. null = Zeitpunkt ungültig, Chat unbekannt oder nichts zu senden; wirft, wenn sich eine
     * Quelle nicht kopieren lässt (nicht lesbar, Speicher voll).
     */
    suspend fun scheduleMedia(
        conversationId: String,
        sources: List<ScheduledFiles.Source>,
        quality: MediaQuality,
        viewOnce: Boolean,
        replyTo: String?,
        at: Long,
        thread: String? = null,
        onProgress: (Float) -> Unit = {},
    ): String? {
        if (sources.isEmpty() || sources.size > ScheduledMedia.MAX_PARTS) return null
        if (!Scheduling.isValid(at, System.currentTimeMillis()) || repo.getConversation(conversationId) == null) return null
        val id = UUID.randomUUID().toString()
        val parts = files.copyIn(id, sources, onProgress)
        return keep(id, conversationId, parts, quality, viewOnce && sources.size == 1, replyTo, at, thread)
    }

    /**
     * Wie [scheduleMedia] für Dateien, die schon auf dem Handy liegen (Uploads vom Computer): Sie werden verschoben statt
     * kopiert. null = Zeitpunkt ungültig oder Chat unbekannt (die Uploads bleiben dann, wo sie sind). [viewOnce] (Computer ab
     * Stufe 48) nur für einen einzelnen Teil.
     */
    suspend fun scheduleFiles(
        conversationId: String,
        uploads: List<Pair<File, ScheduledFiles.Source>>,
        quality: MediaQuality,
        replyTo: String?,
        at: Long,
        thread: String? = null,
        viewOnce: Boolean = false,
    ): String? {
        if (uploads.isEmpty() || uploads.size > ScheduledMedia.MAX_PARTS) return null
        if (!Scheduling.isValid(at, System.currentTimeMillis()) || repo.getConversation(conversationId) == null) return null
        val id = UUID.randomUUID().toString()
        val parts = files.adopt(id, uploads)
        return keep(id, conversationId, parts, quality, viewOnce && uploads.size == 1, replyTo, at, thread)
    }

    private suspend fun keep(
        id: String,
        conversationId: String,
        parts: List<ScheduledMedia.Part>,
        quality: MediaQuality,
        viewOnce: Boolean,
        replyTo: String?,
        at: Long,
        thread: String?,
    ): String? {
        // Inzwischen vorbei (Kopieren dauerte) bzw. Chat weg: nichts aufheben.
        if (!Scheduling.isValid(at, System.currentTimeMillis()) || repo.getConversation(conversationId) == null) {
            files.delete(id)
            return null
        }
        val media = ScheduledMedia(quality.name, viewOnce, parts)
        try {
            dao.upsert(ScheduledMessageEntity(id, conversationId, "", replyTo, at, System.currentTimeMillis(), null, ScheduledMedia.encode(media), thread))
        } catch (e: Exception) {
            files.delete(id)
            throw e
        }
        arm()
        return id
    }

    /**
     * Text und Zeitpunkt ändern; false = nicht (mehr) da oder ungültig. Erwähnungen wandern mit dem geänderten Text mit
     * ([Mentions.edit]); was darin geändert wurde, wird zu gewöhnlichem Text (der Text bleibt, wie eingegeben). Bei Medien ist
     * [text] die erste Bildunterschrift (ältere Computer kennen nur sie) – siehe [updateMedia].
     */
    suspend fun update(id: String, text: String, at: Long): Boolean {
        // Geht gerade raus: nichts mehr zu ändern.
        if (id in inFlight) return false
        if (dao.get(id)?.let { ScheduledMedia.decode(it.media) } != null) return updateMedia(id, listOf(text), at)
        val raw = text.trim().take(ChatRepository.MAX_TEXT).takeIf { it.isNotEmpty() } ?: return false
        if (!Scheduling.isValid(at, System.currentTimeMillis())) return false
        val updated = mutex.withLock {
            val existing = dao.get(id) ?: return@withLock false
            val spans = Mentions.edit(existing.text, raw, Mentions.decode(existing.mentions), expand = false).mentions
            dao.upsert(existing.copy(text = raw, sendAt = at, mentions = Mentions.encode(Mentions.clean(spans, raw))))
            true
        }
        if (updated) arm()
        return updated
    }

    /**
     * Bildunterschriften ([captions] je Teil, null = bleibt; leer = keine) und Zeitpunkt geplanter Medien ändern; false = nicht
     * (mehr) da, kein Medium oder Zeitpunkt ungültig.
     */
    suspend fun updateMedia(id: String, captions: List<String?>, at: Long): Boolean {
        if (id in inFlight || !Scheduling.isValid(at, System.currentTimeMillis())) return false
        val updated = mutex.withLock {
            val existing = dao.get(id) ?: return@withLock false
            val media = ScheduledMedia.decode(existing.media) ?: return@withLock false
            dao.upsert(existing.copy(sendAt = at, media = ScheduledMedia.encode(media.withCaptions(captions))))
            true
        }
        if (updated) arm()
        return updated
    }

    suspend fun delete(id: String) {
        // Geht gerade raus ([inFlight]): Zeile und Kopien räumt das Senden selbst weg.
        if (id in inFlight) return
        dao.delete(id)
        files.delete(id)
        arm()
    }

    /** Sofort senden statt zum geplanten Zeitpunkt. */
    suspend fun sendNow(id: String): Boolean {
        val sent = mutex.withLock { claim(id)?.let { send(it) } ?: false }
        arm()
        if (sent) onSent()
        return sent
    }

    /**
     * Alles Fällige senden (Wecker, Start, Neustart des Geräts, 30-Sekunden-Takt) und den Wecker für
     * die nächste stellen; [rearm] = false stellt ihn nur neu, wenn etwas verschickt wurde. Liefert die Anzahl.
     */
    suspend fun sendDue(now: Long = System.currentTimeMillis(), rearm: Boolean = true): Int {
        val messages = mutex.withLock {
            dao.due(now).count { due -> claim(due.id)?.let { send(it) } ?: false }
        }
        // Geplante Feed-Beiträge: außerhalb der Sperre, ein Fehler dort hält die Nachrichten nicht auf.
        val count = messages + (runCatching { extra?.sendDue(now) }.onFailure { Log.w(TAG, "Geplante Feed-Beiträge", it) }.getOrNull() ?: 0)
        if (rearm || count > 0) arm()
        if (count > 0) onSent()
        return count
    }

    /**
     * Nach dem Wecker (ScheduledSendReceiver): höchstens [timeoutMs] warten, bis geplante Medien gesendet sind – solange der
     * Empfänger läuft, friert Android die App nicht ein. Fotos sind bis dahin meist fertig; Videos und große Dateien laufen
     * danach unter dem Vordergrunddienst des Vorbereitens weiter.
     */
    suspend fun awaitSending(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) {
            sending.toList().joinAll()
            extra?.awaitSending()
        }
    }

    /** Beim Löschen eines Chats: seine geplanten Nachrichten gleich mit. */
    suspend fun deleteForConversation(conversationId: String) {
        val ids = dao.idsFor(conversationId)
        dao.deleteForConversation(conversationId)
        ids.forEach { files.delete(it) }
        arm()
    }

    /** Beim Start: Kopien, zu denen es keine geplante Nachricht mehr gibt (Chat gelöscht, App beim Kopieren beendet). */
    suspend fun sweepFiles(): Int = files.sweep(dao.allIds().toHashSet() + extra?.ids().orEmpty())

    /**
     * Nur wer die Nachricht zuerst entfernt, verschickt sie – so geht sie nie doppelt raus. Medien bleiben stehen, bis sie im
     * Chat stehen ([sendMedia]); dort entscheidet der Merker [inFlight], wer sie nimmt.
     */
    private suspend fun claim(id: String): ScheduledMessageEntity? {
        val message = dao.get(id) ?: return null
        if (ScheduledMedia.decode(message.media) != null) return message.takeIf { inFlight.add(id) }
        return message.takeIf { dao.delete(id) > 0 }
    }

    /**
     * Scheitert schon das Senden selbst (nicht erst die Zustellung, die zeigt der Chat ohnehin als
     * fehlgeschlagen), steht die Nachricht als fehlgeschlagen im Chat – mit „Erneut senden“ statt verloren.
     * Geht nicht einmal das, kommt sie zurück in die Liste der geplanten. Medien gehen im Hintergrund raus ([sendMedia]).
     */
    private suspend fun send(m: ScheduledMessageEntity): Boolean {
        val media = ScheduledMedia.decode(m.media)
        if (media != null) {
            // Versuch merken, bevor etwas vorbereitet wird: Endet der Prozess mittendrin, weiß der nächste Start davon.
            val attempt = media.copy(attempts = media.attempts + 1)
            runCatching { dao.setMedia(m.id, ScheduledMedia.encode(attempt)) }.onFailure { Log.w(TAG, "Versuch der geplanten Medien nicht gemerkt", it) }
            val job = scope.launch { sendMedia(m, attempt, auto = media.retryable) }
            sending += job
            job.invokeOnCompletion {
                sending -= job
                // Auch wenn der Job nie lief (Scope schon beendet): Merker freigeben, die Zeile bleibt dann fällig.
                inFlight -= m.id
            }
            return true
        }
        if (m.media != null) {
            // Unlesbar (oder ohne Teile): nichts zu senden, nur aufräumen.
            Log.w(TAG, "Geplante Medien für ${m.conversationId.take(8)} unlesbar – verworfen")
            files.delete(m.id)
            return false
        }
        val id = try {
            repo.sendText(m.conversationId, m.text, m.replyToId, keepDraft = true, mentions = Mentions.decode(m.mentions), thread = m.threadRootId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Geplante Nachricht ließ sich nicht senden", e)
            val kept = runCatching { repo.addFailedText(m.conversationId, m.text, m.replyToId, m.threadRootId) }.getOrNull()
            if (kept == null) runCatching { dao.upsert(m) }.onFailure { Log.e(TAG, "Geplante Nachricht verloren", it) }
            return kept != null
        }
        // Chat weg, Gruppe verlassen oder Kontakt blockiert: dann geht sie nicht mehr raus.
        if (id == null) Log.i(TAG, "Geplante Nachricht für ${m.conversationId.take(8)} verworfen")
        return id != null
    }

    /**
     * Geplante Fotos, Videos und Dateien senden – Teil für Teil wie beim sofortigen Senden ([ScheduledMedia.steps]). Videos
     * und Originale laufen unter dem Vordergrunddienst des Vorbereitens (MediaPreparation: mit Fortschritt und „Abbrechen“,
     * auch aus dem Hintergrund – Wecker dürfen ihn starten, sonst hält ein WakeLock). Scheitert ein Teil, gehen die übrigen
     * trotzdem raus; er steht als „nicht gesendet“ im Chat (ChatRepository.keepUnsent), abgebrochen ebenso die übrigen.
     * Danach sind die Kopien weg – außer ein Teil lässt sich noch erneut senden, dann bis zum nächsten Start ([sweepFiles]).
     *
     * Die Zeile der geplanten Nachricht bleibt bis zum Ende stehen und verliert nach jedem Teil, was erledigt ist
     * ([ScheduledMedia.without]). Endet der Prozess mittendrin, ist beim nächsten Start der Rest noch da und fällig: einmal
     * geht er von selbst erneut raus, danach ([auto] = false, [ScheduledMedia.retryable]) stehen die übrigen Teile als „nicht
     * gesendet“ im Chat – nie spurlos weg, und kein Vorbereiten, das bei jedem Start von vorn beginnt.
     */
    private suspend fun sendMedia(m: ScheduledMessageEntity, media: ScheduledMedia, auto: Boolean = true) {
        var keep = false
        // Dateinamen der Teile, die erledigt sind (gesendet bzw. als „nicht gesendet“ im Chat).
        val done = HashSet<String>()
        // Nach einem Abbruch die übrigen Teile als „nicht gesendet“ an ihren Platz (ChatRepository.keepUnsentPart).
        suspend fun keepUnsent(conversationId: String, rest: List<ScheduledMedia.Step>) {
            rest.forEach { step ->
                val kind = when (step.way) {
                    ScheduledMedia.Way.VIDEO -> ChatRepository.PartKind.VIDEO
                    ScheduledMedia.Way.IMAGE -> ChatRepository.PartKind.IMAGE
                    ScheduledMedia.Way.FILE -> ChatRepository.PartKind.FILE
                }
                runCatching {
                    repo.keepUnsentPart(
                        conversationId, Uri.fromFile(files.fileOf(m.id, step.part)), kind, step.quality, step.caption, step.replyTo,
                        step.album, step.timestamp, step.part.name, step.part.mime.takeIf { kind == ChatRepository.PartKind.FILE }, step.part.clip,
                        thread = m.threadRootId,
                    )
                }.onSuccess { if (repo.canResend(it)) keep = true }
            }
        }
        try {
            val conv = repo.getConversation(m.conversationId)
            if (conv == null) {
                Log.i(TAG, "Geplante Medien für ${m.conversationId.take(8)} verworfen – Chat weg")
                return
            }
            // Kopien, die fehlen (etwa ein Backup ohne Medien wiederhergestellt), gehen nicht – ohne „nicht gesendet“ im Chat.
            val all = media.steps(m.replyToId, anonymous = conv.selfKey != null, albumId = UUID.randomUUID().toString(), start = System.currentTimeMillis())
            val steps = all.filter { files.fileOf(m.id, it.part).isFile }
            if (steps.size < all.size) Log.w(TAG, "Geplante Medien: ${all.size - steps.size} von ${all.size} Kopien fehlen")
            if (steps.isEmpty()) return
            if (!auto) {
                Log.w(TAG, "Geplante Medien: Senden endete schon ${media.attempts - 1}-mal mittendrin – ${steps.size} Teil(e) bleiben als „nicht gesendet“ im Chat")
                withContext(NonCancellable) { keepUnsent(conv.id, steps) }
                return
            }
            var failed = 0
            val run: suspend (PreparationJobs.Batch) -> Unit = { batch ->
                var next = 0
                try {
                    steps.forEachIndexed { index, step ->
                        next = index + 1
                        batch.at(index)
                        val uri = Uri.fromFile(files.fileOf(m.id, step.part))
                        val messageId = UUID.randomUUID().toString()
                        val id = try {
                            sendStep(conv.id, uri, step, media.viewOnce, messageId, m.threadRootId)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            if (repo.canResend(messageId)) keep = true
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Geplanter Teil ${index + 1}/${steps.size} nicht gesendet", e)
                            null
                        }
                        if (id == null) {
                            failed++
                            if (repo.canResend(messageId)) keep = true
                        }
                        // Erledigt (gesendet bzw. gescheitert und, wo möglich, als „nicht gesendet“ im Chat): aus der Zeile nehmen.
                        done += step.part.file
                        val rest = media.without(done)
                        runCatching { if (rest.parts.isEmpty()) dao.delete(m.id) else dao.setMedia(m.id, ScheduledMedia.encode(rest)) }
                            .onFailure { Log.w(TAG, "Stand der geplanten Medien nicht gemerkt", it) }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // Abgebrochen („Abbrechen“ in der Benachrichtigung): Die übrigen Teile bleiben als „nicht gesendet“ an ihrem Platz.
                    withContext(NonCancellable) { keepUnsent(conv.id, steps.drop(next)) }
                    throw e
                }
            }
            // Immer angemeldet (auch reine Fotos): Ein WakeLock hält das Gerät wach, nach dem Wecker oft aus dem Ruhemodus; die
            // Benachrichtigung „wird vorbereitet“ erscheint nur, wenn es dauert (Videos, Originale, Dateien).
            try {
                repo.preparation.batch(PreparationProgress.Kind.MEDIA, conv.id, steps.size) { run(it) }
            } catch (e: PreparationCancelledException) {
                Log.i(TAG, "Geplante Medien abgebrochen (Benachrichtigung)")
            }
            if (failed > 0) Log.w(TAG, "Geplante Medien: $failed von ${steps.size} Teilen nicht gesendet")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Geplante Medien ließen sich nicht senden", e)
        } finally {
            withContext(NonCancellable) {
                // Erst jetzt ist die geplante Nachricht erledigt (im Chat, verworfen oder als „nicht gesendet“ stehen geblieben).
                runCatching { dao.delete(m.id) }.onFailure { Log.w(TAG, "Geplante Medien nicht ausgetragen", it) }
                if (!keep) files.delete(m.id)
            }
            inFlight -= m.id
            onSent()
        }
    }

    /**
     * Ein Teil auf seinem Weg – im Thread [thread] alle Teile (data.Threads); liefert die ID der Nachricht (null = Chat weg, Gruppe
     * verlassen, Kontakt blockiert).
     */
    private suspend fun sendStep(chat: String, uri: Uri, step: ScheduledMedia.Step, viewOnce: Boolean, messageId: String, thread: String?): String? = when (step.way) {
        ScheduledMedia.Way.VIDEO -> repo.sendVideo(
            chat, uri, step.quality, step.caption, step.replyTo, step.album, step.timestamp, viewOnce, messageId, step.part.clip, mentions = step.mentions,
            thread = thread,
        )
        ScheduledMedia.Way.IMAGE -> repo.sendImage(
            chat, uri, step.caption, step.replyTo, step.quality, step.album, step.timestamp, viewOnce, messageId, mentions = step.mentions, thread = thread,
        )
        ScheduledMedia.Way.FILE -> repo.sendFile(
            chat, uri, step.caption, step.replyTo, nameOverride = step.part.name, mimeOverride = step.part.mime,
            album = step.album, timestamp = step.timestamp, messageId = messageId, mentions = step.mentions, thread = thread,
        )
    }

    /** Wecker für die nächste geplante Nachricht stellen bzw. löschen, wenn keine mehr da ist. */
    suspend fun arm() {
        val am = alarms ?: return
        // Ohne die, die gerade rausgehen: Ihre Zeile steht noch (mit Zeitpunkt in der Vergangenheit) – der Wecker klingelte
        // sonst im Sekundentakt.
        val busy = inFlight.toList()
        val next = Scheduling.earliest(
            if (busy.isEmpty()) dao.next() else dao.nextExcept(busy),
            runCatching { extra?.next() }.getOrNull(),
        )
        val pending = pendingIntent()
        if (next == null) {
            am.cancel(pending)
            return
        }
        val at = maxOf(next, System.currentTimeMillis() + 1_000)
        val alarm = Scheduling.alarmFor(canScheduleExact())
        try {
            when (alarm) {
                Scheduling.Alarm.EXACT -> am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
                Scheduling.Alarm.WINDOW -> am.setWindow(AlarmManager.RTC_WAKEUP, at, Scheduling.INEXACT_WINDOW_MS, pending)
            }
        } catch (e: SecurityException) {
            // Erlaubnis gerade entzogen: dann eben ungenau.
            Log.w(TAG, "Exakter Wecker nicht erlaubt, nehme ungenauen", e)
            am.setWindow(AlarmManager.RTC_WAKEUP, at, Scheduling.INEXACT_WINDOW_MS, pending)
        }
    }

    private fun pendingIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, ScheduledSendReceiver::class.java).setAction(ScheduledSendReceiver.ACTION_SEND_DUE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private companion object {
        const val TAG = "Scheduled"
        const val REQUEST_CODE = 4711
    }
}
