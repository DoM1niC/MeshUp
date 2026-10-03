package eu.threedns.meshup.share

import android.content.Context
import android.util.Log
import android.widget.Toast
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.mesh.protocol.AlbumInfo
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.net.LinkPreviewFetcher
import eu.threedns.meshup.net.firstUrl
import eu.threedns.meshup.ui.chat.PendingMedia
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Sendet Geteiltes an mehrere Chats auf einmal – im App-Bereich, damit es weiterläuft, während
 * die teilende App schon wieder vorn ist. Fotos werden je Chat komprimiert (klein; in
 * Pseudonym-Chats ohne Kameradaten). Videos, Original-Fotos und Dateien werden nur einmal
 * vorbereitet und gehen dann mit demselben P2P-Manifest an die übrigen Chats.
 */
class ShareSender(
    private val context: Context,
    private val repo: ChatRepository,
    private val settings: SettingsRepository,
    private val inbox: ShareInbox,
    private val scope: CoroutineScope,
) {
    /**
     * [text] geht allein als Nachricht (mit Linkvorschau), wenn nichts anderes geteilt wurde, sonst
     * als Bildunterschrift der ersten Datei; Fotos und Videos tragen ihre Unterschrift selbst.
     * Danach werden die Kopien der Sitzung [sessionId] gelöscht.
     */
    fun send(sessionId: String, conversationIds: List<String>, text: String?, media: List<PendingMedia>, files: List<SharedItem>, quality: MediaQuality) {
        scope.launch {
            var failed = 0
            var reason: String? = null
            suspend fun attempt(block: suspend () -> String?): String? = try {
                block().also { if (it == null) failed++ }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Teilen an einen Chat fehlgeschlagen", e)
                failed++
                reason = e.message
                null
            }
            try {
                val targets = conversationIds.distinct().mapNotNull { repo.getConversation(it) }
                // Große Dateien zuerst an einen Chat mit echter Identität – Pseudonym-Chats nehmen keine.
                val ordered = targets.sortedBy { if (it.selfKey == null) 0 else 1 }
                if (media.isEmpty() && files.isEmpty() && !text.isNullOrBlank()) {
                    val link = linkPreview(text)
                    ordered.forEach { conv -> attempt { repo.sendText(conv.id, text, link = link) } }
                }
                if (media.isNotEmpty()) {
                    // Je Teil die Nachricht im ersten Chat – die übrigen bekommen eine Kopie des Manifests.
                    val sent = HashMap<Int, String>()
                    for (conv in ordered) {
                        val albumId = if (media.size > 1) UUID.randomUUID().toString() else null
                        val start = System.currentTimeMillis()
                        media.forEachIndexed { i, item ->
                            val album = albumId?.let { AlbumInfo(it, i) }
                            val time = albumId?.let { start + i }
                            val asFile = item.video || quality == MediaQuality.ORIGINAL
                            val copyOf = sent[i]
                            val id = attempt {
                                when {
                                    !asFile -> repo.sendImage(conv.id, item.uri, item.caption, quality = quality, album = album, timestamp = time)
                                    conv.selfKey != null -> null
                                    copyOf != null -> repo.sendFileCopy(copyOf, conv.id, album, time)
                                    item.video -> repo.sendVideo(conv.id, item.uri, quality, item.caption, album = album, timestamp = time)
                                    else -> repo.sendFile(conv.id, item.uri, item.caption, album = album, timestamp = time)
                                }
                            }
                            if (id != null && asFile && copyOf == null) sent[i] = id
                        }
                    }
                }
                if (files.isNotEmpty()) {
                    val sent = HashMap<Int, String>()
                    val caption = text.takeIf { media.isEmpty() }
                    for (conv in ordered.filter { it.selfKey == null }) {
                        files.forEachIndexed { i, item ->
                            val copyOf = sent[i]
                            val id = attempt {
                                if (copyOf != null) {
                                    repo.sendFileCopy(copyOf, conv.id)
                                } else {
                                    repo.sendFile(conv.id, item.uri, caption.takeIf { i == 0 }, nameOverride = item.name, mimeOverride = item.mime)
                                }
                            }
                            if (id != null && copyOf == null) sent[i] = id
                        }
                    }
                }
            } finally {
                inbox.close(sessionId)
            }
            if (failed > 0) {
                val message = Strings.get(R.string.share_send_failed, failed, reason?.let { ": $it" } ?: "")
                withContext(Dispatchers.Main) { Toast.makeText(context, message, Toast.LENGTH_LONG).show() }
            }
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
