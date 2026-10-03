package eu.threedns.meshup.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Darf diese Nachricht über das Android-Teilen-Menü an andere Apps gehen?
 *
 * Heute erlaubt: Text, Fotos, Sprachnachrichten, Dateien und Videos, die vollständig auf dem
 * Gerät liegen, Standorte (als Kartenlink) sowie Kontakte und Termine (als .vcf bzw. .ics). Ausgeschlossen: Gelöschtes, „Einmal ansehen“,
 * Anrufe, Systemhinweise, Umfragen und Dateien, die noch nicht fertig geladen sind ([file] fehlt
 * oder ist unvollständig). Alle Teilen-Knöpfe – Nachrichtenmenü, Lightbox und „Medien, Links und
 * Doks“ – fragen nur diese Funktion.
 */
fun canShare(message: MessageEntity, file: FileStatus? = null): Boolean {
    if (message.deleted || eu.threedns.meshup.data.ChatRepository.isViewOnce(message)) return false
    return when (message.kind) {
        MessageKind.TEXT -> !message.text.isNullOrBlank()
        MessageKind.IMAGE, MessageKind.VOICE -> message.mediaPath != null
        MessageKind.FILE -> message.fileId != null && file != null && file.fileId == message.fileId && (file.complete || file.own)
        MessageKind.LOCATION -> message.latitude != null && message.longitude != null
        // Kontakte und Termine als .vcf- bzw. .ics-Datei.
        MessageKind.CONTACT, MessageKind.EVENT -> message.mediaPath != null
        else -> false
    }
}

/** Reine Hilfen fürs Teilen nach außen – ohne Android, damit sie prüfbar bleiben. */
object ShareOutRules {
    /**
     * Gemeinsamer MIME-Typ mehrerer Dateien für ACTION_SEND_MULTIPLE: ein einzelner Typ bleibt,
     * gleiche Hauptart wird zum Platzhalter dieser Art (etwa alle Bilder), gemischte Arten zum
     * Platzhalter für alles.
     */
    fun commonMime(types: List<String>): String {
        val clean = types.map { it.lowercase(Locale.ROOT) }.distinct()
        if (clean.isEmpty()) return "*/*"
        if (clean.size == 1) return clean[0]
        val majors = clean.map { it.substringBefore('/') }.distinct()
        return if (majors.size == 1 && majors[0] != "*") "${majors[0]}/*" else "*/*"
    }

    /** Standort als Link, den jede App öffnen kann (OpenStreetMap, wie die Karten in MeshUp). */
    fun locationLink(lat: Double, lon: Double): String {
        val la = String.format(Locale.ROOT, "%.6f", lat)
        val lo = String.format(Locale.ROOT, "%.6f", lon)
        return "https://www.openstreetmap.org/?mlat=$la&mlon=$lo#map=17/$la/$lo"
    }
}

/**
 * Teilt Nachrichten über das Teilen-Menü von Android: Texte als Text, Fotos, Sprachnachrichten
 * und Dateien per FileProvider (nur mit Leserecht für die gewählte App), Standorte als Link.
 * Bildunterschriften gehen als Text mit.
 */
class ShareOut(private val context: Context, private val db: AppDatabase, private val transfers: () -> FileTransfers) {
    private val authority = "${context.packageName}.files"

    /** Ein Teil des Teilens: Text und/oder Datei. */
    private class Part(val text: String?, val uri: Uri?, val mime: String?)

    /**
     * Öffnet das Teilen-Menü für [messages] (in Chat-Reihenfolge). Nicht teilbare Nachrichten
     * werden übersprungen; false, wenn nichts übrig blieb oder keine App teilen kann.
     */
    suspend fun share(messages: List<MessageEntity>): Boolean {
        val intent = intentFor(messages) ?: return false
        return withContext(Dispatchers.Main) {
            runCatching {
                context.startActivity(
                    Intent.createChooser(intent, Strings.get(R.string.chat_share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.isSuccess
        }
    }

    /** Teilen-Intent (ohne Auswahldialog) oder null, wenn nichts davon teilbar ist. */
    suspend fun intentFor(messages: List<MessageEntity>): Intent? = withContext(Dispatchers.IO) {
        val parts = messages.sortedBy { it.timestamp }.mapNotNull { m -> partOf(m) }
        if (parts.isEmpty()) return@withContext null
        val texts = parts.mapNotNull { it.text?.takeIf { t -> t.isNotBlank() } }
        val streams = parts.filter { it.uri != null }
        val joined = texts.joinToString("\n\n").ifBlank { null }
        when {
            streams.isEmpty() -> Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, joined)
            streams.size == 1 -> Intent(Intent.ACTION_SEND)
                .setType(streams[0].mime ?: "*/*")
                .putExtra(Intent.EXTRA_STREAM, streams[0].uri)
                .apply { if (joined != null) putExtra(Intent.EXTRA_TEXT, joined) }
            else -> Intent(Intent.ACTION_SEND_MULTIPLE)
                .setType(ShareOutRules.commonMime(streams.mapNotNull { it.mime }))
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(streams.mapNotNull { it.uri }))
                .apply { if (joined != null) putExtra(Intent.EXTRA_TEXT, joined) }
        }.apply {
            // Leserecht nur über ClipData – so gilt es für alle Dateien, auch beim Auswahldialog.
            val uris = streams.mapNotNull { it.uri }
            if (uris.isNotEmpty()) {
                clipData = ClipData.newRawUri(null, uris[0]).also { clip -> uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) } }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private suspend fun partOf(m: MessageEntity): Part? {
        val file = m.fileId?.let { id -> db.files().observeStatus(id).first() }
        if (!canShare(m, file)) return null
        val caption = m.text?.takeIf { it.isNotBlank() }
        return when (m.kind) {
            MessageKind.TEXT -> Part(m.text, null, null)
            MessageKind.LOCATION -> Part("📍 " + ShareOutRules.locationLink(m.latitude!!, m.longitude!!), null, null)
            MessageKind.IMAGE -> fileUri(m.mediaPath)?.let { Part(caption, it, "image/jpeg") }
            MessageKind.VOICE -> fileUri(m.mediaPath)?.let { Part(null, it, "audio/ogg") }
            MessageKind.FILE -> {
                val fileId = m.fileId ?: return null
                val uri = runCatching { transfers().shareableUri(fileId) }.getOrNull() ?: return null
                Part(caption, uri, file?.mime ?: transfers().mime(fileId))
            }
            MessageKind.CONTACT, MessageKind.EVENT -> {
                val name = eu.threedns.meshup.cards.CardFiles.exportName(m.kind, m.text, eu.threedns.meshup.data.AppTexts)
                val copy = m.mediaPath?.let { eu.threedns.meshup.cards.CardFiles.copyForSharing(context, it, name) } ?: return null
                fileUri(copy.path)?.let { Part(null, it, eu.threedns.meshup.cards.CardFiles.mime(m.kind)) }
            }
            else -> null
        }
    }

    private fun fileUri(path: String?): Uri? {
        val file = path?.let { File(it) }?.takeIf { it.exists() } ?: return null
        return runCatching { FileProvider.getUriForFile(context, authority, file) }.getOrNull()
    }
}
