package eu.threedns.meshup.share

import android.content.Context
import android.util.Log
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.files.MediaPreparation
import eu.threedns.meshup.files.PreparationJobs
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.files.PreparationCancelledException
import eu.threedns.meshup.files.PreparationProgress
import eu.threedns.meshup.mesh.protocol.AlbumInfo
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.net.LinkPreviewFetcher
import eu.threedns.meshup.net.firstUrl
import eu.threedns.meshup.ui.chat.PendingMedia
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Sendet Geteiltes an mehrere Chats auf einmal – im App-Bereich, damit es weiterläuft, während
 * die teilende App schon wieder vorn ist. Fotos werden je Chat komprimiert (klein; in
 * Pseudonym-Chats ohne Kameradaten). Videos, Original-Fotos und Dateien werden nur einmal
 * vorbereitet und gehen dann mit demselben P2P-Manifest an die übrigen Chats. Den Fortschritt
 * zeigt – mit Fotos, Videos oder Dateien – die Benachrichtigung des Vorbereitens („Wird an 3 Chats
 * gesendet … 2 von 6“, mit Vordergrunddienst und „Abbrechen“, [MediaPreparation]), das Ergebnis
 * danach [ShareNotifications]. Netz-Chats (über eine Bridge) bekommen dasselbe: ChatRepository reicht Text, Fotos, Videos und
 * Dateien als NetSend an die Bridge; was das Netz nicht kann, behandelt es dort (Karten ohne rich.v1 als Text bzw. Datei).
 */
class ShareSender(
    private val context: Context,
    private val repo: ChatRepository,
    private val settings: SettingsRepository,
    private val inbox: ShareInbox,
    private val prep: MediaPreparation,
    private val scope: CoroutineScope,
    /** Fehler im Vordergrund als Toast – im Hintergrund genügt die Benachrichtigung ([ShareNotifications.finished]). */
    private val hints: ShareHints,
) {
    private val notifications = ShareNotifications(context)

    /**
     * [text] geht allein als Nachricht (mit Linkvorschau), wenn nichts anderes geteilt wurde, sonst
     * als Bildunterschrift der ersten Datei; Fotos und Videos tragen ihre Unterschrift selbst.
     * Danach werden die Kopien der Sitzung [sessionId] gelöscht.
     */
    fun send(sessionId: String, conversationIds: List<String>, text: String?, media: List<PendingMedia>, files: List<SharedItem>, quality: MediaQuality) {
        scope.launch {
            var sent = 0
            var reason: String? = null
            var chats = 0
            var done = 0
            var total = 0
            var batch: PreparationJobs.Batch? = null
            suspend fun attempt(block: suspend () -> String?): String? = try {
                batch?.at(done)
                block().also { if (it != null) sent++ }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Teilen an einen Chat fehlgeschlagen", e)
                reason = e.message
                null
            } finally {
                done++
            }
            suspend fun sendAll(targets: List<ConversationEntity>) {
                val textOnly = media.isEmpty() && files.isEmpty() && !text.isNullOrBlank()
                if (textOnly) {
                    val link = linkPreview(text)
                    targets.forEach { conv -> attempt { repo.sendText(conv.id, text, link = link) } }
                }
                if (media.isNotEmpty()) {
                    // Je Teil die Nachricht im ersten Chat – die übrigen bekommen eine Kopie des Manifests.
                    val first = HashMap<Int, String>()
                    for (conv in targets) {
                        val albumId = if (media.size > 1) UUID.randomUUID().toString() else null
                        val start = System.currentTimeMillis()
                        media.forEachIndexed { i, item ->
                            val album = albumId?.let { AlbumInfo(it, i, media.size, media.count { m -> m.video }) }
                            val time = albumId?.let { start + i }
                            val asFile = item.video || quality == MediaQuality.ORIGINAL
                            val copyOf = first[i]
                            val id = attempt {
                                when {
                                    !asFile -> repo.sendImage(conv.id, item.uri, item.caption, quality = quality, album = album, timestamp = time)
                                    conv.selfKey != null -> null
                                    copyOf != null -> repo.sendFileCopy(copyOf, conv.id, album, time)
                                    item.video -> repo.sendVideo(conv.id, item.uri, quality, item.caption, album = album, timestamp = time, clip = item.clip)
                                    else -> repo.sendFile(conv.id, item.uri, item.caption, album = album, timestamp = time)
                                }
                            }
                            if (id != null && asFile && copyOf == null) first[i] = id
                        }
                    }
                }
                if (files.isNotEmpty()) {
                    val first = HashMap<Int, String>()
                    val caption = text.takeIf { media.isEmpty() }
                    for (conv in targets.filter { it.selfKey == null }) {
                        files.forEachIndexed { i, item ->
                            val copyOf = first[i]
                            val id = attempt {
                                if (copyOf != null) {
                                    repo.sendFileCopy(copyOf, conv.id)
                                } else {
                                    repo.sendFile(conv.id, item.uri, caption.takeIf { i == 0 }, nameOverride = item.name, mimeOverride = item.mime)
                                }
                            }
                            if (id != null && copyOf == null) first[i] = id
                        }
                    }
                }
            }
            try {
                val targets = conversationIds.distinct().mapNotNull { repo.getConversation(it) }
                // Große Dateien zuerst an einen Chat mit echter Identität – Pseudonym-Chats nehmen keine. Netz-Chats nach den
                // MeshUp-Chats: Eine .vcf/.ics wird dort zuerst zur Karte, die Netz-Chats bekommen sie dann als Karte bzw. –
                // wenn die Bridge keine kann – als Text (ChatRepository.sendFileCopy).
                val ordered = targets.sortedBy { if (it.selfKey != null) 2 else if (it.type == ConversationType.NETWORK) 1 else 0 }
                chats = ordered.size
                val textOnly = media.isEmpty() && files.isEmpty() && !text.isNullOrBlank()
                total = (if (textOnly) ordered.size else 0) + media.size * ordered.size + files.size * ordered.count { it.selfKey == null }
                if (textOnly || total == 0) {
                    // Nur Text: gleich fertig, ohne Fortschritt.
                    sendAll(ordered)
                } else {
                    prep.batch(PreparationProgress.Kind.SHARE, ordered.singleOrNull()?.id, total, chats) {
                        batch = it
                        sendAll(ordered)
                    }
                }
            } catch (e: PreparationCancelledException) {
                // „Abbrechen“ in der Benachrichtigung: Was dran war, steht als „nicht gesendet“ im Chat, der Rest fehlt.
                reason = e.message
            } finally {
                inbox.close(sessionId)
            }
            val failed = (total - sent).coerceAtLeast(0)
            val message = Strings.get(R.string.share_send_failed, failed, reason?.let { ": $it" } ?: "").takeIf { failed > 0 }
            notifications.finished(chats, failed, message)
            if (message != null) hints.show(message, notified = true)
        }
    }

    /** Linkvorschau wie im Chat – nur, wenn sie eingeschaltet ist; Fehler kosten nur die Vorschau. */
    private suspend fun linkPreview(text: String): LinkPreviewInfo? {
        if (!settings.settings.value.linkPreviews) return null
        val url = firstUrl(text) ?: return null
        val preview = LinkPreviewFetcher(LinkPreviewFetcher.USER_AGENT).fetch(url) ?: return null
        return LinkPreviewInfo(preview.url, preview.title, preview.description, preview.image)
    }

    private companion object {
        const val TAG = "ShareSender"
    }
}
