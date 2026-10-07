package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

/**
 * „Weiterleiten“ im Status-Betrachter (neben „In Chat teilen“): Der Status geht als ganz normales Foto bzw. Video in die
 * gewählten Chats – für alle, die den Inhalt selbst haben möchten. Anders als beim Teilen (data.SharedStories, nur die ID)
 * sehen ihn dort alle, auch nach Ablauf, und auch in Chats in WhatsApp und anderen Netzen. Fremde Status nur, wenn der
 * Verfasser Speichern und Weiterleiten erlaubt (data.Stories.canCopy) – wie beim Speichern.
 *
 * Foto: das Bild des Status (bei Fotos aus einem anderen Netz die geladene Datei), mit der Bildunterschrift. Video: die Datei
 * so, wie sie ist (nicht neu komprimiert), an weitere Chats dasselbe P2P-Manifest (ChatRepository.sendFileCopy). Textstatus:
 * als Bild wie beim Speichern ([renderTextStory]). Der Verfasser erfährt davon nichts.
 */
class StoryForwarder(
    private val repo: ChatRepository,
    private val transfers: FileTransfers,
    private val tempDir: File,
    private val waitMs: Long = WAIT_MS,
) {
    /** Muss die Datei erst noch kommen (Video bzw. Foto auf Abruf)? Dann wartet [forward] darauf. */
    fun needsLoading(story: StoryEntity): Boolean = story.kind != StoryKind.TEXT && story.fileId?.let { !transfers.isComplete(it) } == true

    /** [textImage]: der Textstatus als Bild ([renderTextStory]); bei Fotos und Videos null. */
    suspend fun forward(story: StoryEntity, textImage: Bitmap?, conversationIds: List<String>): ChatRepository.ForwardResult {
        val targets = conversationIds.distinct()
        if (targets.isEmpty()) return ChatRepository.ForwardResult(0, 0, null)
        val source = try {
            prepare(story, textImage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Status ${story.id.take(8)} nicht vorbereitet", e)
            Prepared.Gone
        }
        val ready = when (source) {
            is Prepared.Ready -> source
            Prepared.NotLoaded -> return ChatRepository.ForwardResult(0, targets.size, Strings.get(R.string.story_forward_not_loaded))
            Prepared.Gone -> return ChatRepository.ForwardResult(0, targets.size, Strings.get(R.string.story_forward_unavailable))
        }
        val caption = story.text?.takeIf { story.kind != StoryKind.TEXT }
        var sent = 0
        var skipped = 0
        var reason: String? = null
        // Video: Verschlüsselt und zerlegt wird einmal, weitere Chats bekommen dasselbe Manifest.
        var fileMessage: String? = null
        try {
            for (convId in targets) {
                val id = try {
                    val first = fileMessage
                    when {
                        !ready.video -> repo.sendImage(convId, ready.uri, caption, quality = MediaQuality.HIGH)
                        first != null -> repo.sendFileCopy(first, convId)
                        else -> repo.sendFile(convId, ready.uri, caption, nameOverride = ready.name, mimeOverride = ready.mime).also { fileMessage = it }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reason = e.message
                    null
                }
                if (id != null) sent++ else skipped++
            }
        } finally {
            ready.temp?.let { withContext(Dispatchers.IO) { it.delete() } }
        }
        return ChatRepository.ForwardResult(sent, skipped, reason)
    }

    private sealed interface Prepared {
        /** [temp]: eigens dafür angelegt, danach weg. */
        class Ready(val uri: Uri, val video: Boolean, val name: String, val mime: String, val temp: File?) : Prepared

        /** Video bzw. Foto kam nicht rechtzeitig an (Status auf Abruf, Absender nicht erreichbar). */
        data object NotLoaded : Prepared

        /** Abgelaufen, gelöscht oder kaputt. */
        data object Gone : Prepared
    }

    private suspend fun prepare(story: StoryEntity, textImage: Bitmap?): Prepared = withContext(Dispatchers.IO) {
        val fileId = story.fileId
        when {
            story.kind == StoryKind.TEXT -> {
                val image = textImage ?: return@withContext Prepared.Gone
                // PNG: Die Nachricht macht daraus ein JPEG – so nur einmal verlustbehaftet.
                val mime = StorySaveNames.mime(StoryKind.TEXT, null)
                val file = temp(StorySaveNames.extension(mime))
                file.outputStream().use { out -> if (!image.compress(Bitmap.CompressFormat.PNG, 100, out)) throw java.io.IOException("PNG") }
                Prepared.Ready(Uri.fromFile(file), false, StorySaveNames.fileName(story.sentAt, StorySaveNames.extension(mime)), mime, file)
            }
            fileId != null -> {
                if (transfers.size(fileId) <= 0) return@withContext Prepared.Gone
                if (!transfers.isComplete(fileId)) {
                    transfers.startDownload(fileId)
                    if (!awaitComplete(fileId)) return@withContext Prepared.NotLoaded
                }
                val mime = StorySaveNames.mime(story.kind, transfers.mime(fileId))
                val extension = StorySaveNames.extension(mime)
                val file = temp(extension)
                file.outputStream().use { out -> transfers.export(fileId, out) }
                Prepared.Ready(Uri.fromFile(file), story.kind == StoryKind.VIDEO, StorySaveNames.fileName(story.sentAt, extension), mime, file)
            }
            story.kind == StoryKind.IMAGE -> {
                val file = story.mediaPath?.let(::File)?.takeIf { it.isFile } ?: return@withContext Prepared.Gone
                Prepared.Ready(Uri.fromFile(file), false, StorySaveNames.fileName(story.sentAt, "jpg"), "image/jpeg", null)
            }
            else -> Prepared.Gone
        }
    }

    private fun temp(extension: String): File {
        tempDir.mkdirs()
        return File(tempDir, "${UUID.randomUUID()}.$extension")
    }

    private suspend fun awaitComplete(fileId: String): Boolean = withTimeoutOrNull(waitMs) {
        while (!transfers.isComplete(fileId)) delay(POLL_MS)
        true
    } ?: false

    private companion object {
        const val TAG = "StoryForward"

        /** So lange wartet das Weiterleiten auf ein Video, das erst noch kommt (wie beim Speichern). */
        const val WAIT_MS = 5 * 60_000L
        const val POLL_MS = 500L
    }
}
