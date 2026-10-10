package eu.threedns.meshup.ui.chat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.VideoCameraFront
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import eu.threedns.meshup.data.FilePreview
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.ui.nav.LocalContainer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf

/**
 * Zeile einer Datei-Nachricht ([FilePreview]) für Chatliste, Zitat und Antwort: sofort mit dem, was schon gelesen ist,
 * dann mit dem, was die fertige Datei verrät (Titel und Interpret von Musik, Namen aus einer .vcf). [size]: Größe der
 * Datei (0 = unbekannt, dann keine Karte), [ready]: ganz da bzw. eigene.
 */
@Composable
internal fun rememberFilePreview(
    caption: String?,
    fileId: String?,
    name: String?,
    mime: String?,
    size: Long,
    ready: Boolean,
    videoNote: Boolean = false,
): FilePreview.Preview {
    val reader = LocalContainer.current.fileDetails
    val texts = rememberTexts()
    val details by produceState(reader.peek(fileId, name, mime, size), fileId, name, mime, size, ready) {
        if (value == null) value = reader.read(fileId, name, mime, size, ready)
    }
    return FilePreview.of(caption, name, mime, texts, details, videoNote)
}

/** Zeile zu einer Datei, deren Stand ([FileStatus]) schon bekannt ist; ohne Stand nur die Bildunterschrift bzw. „Datei“. */
@Composable
internal fun rememberFilePreview(caption: String?, file: FileStatus?, videoNote: Boolean = false): FilePreview.Preview =
    rememberFilePreview(caption, file?.fileId, file?.name, file?.mime, file?.size ?: 0, file != null && (file.complete || file.own), videoNote)

/**
 * Stand einer Datei (Name, Typ, ganz da) – etwa für ein Zitat, dessen Datei nicht in der Zeile steht. Die Abfrage meldet sich
 * bei jeder Änderung der Dateitabelle (auch jedem geladenen Block irgendeiner Datei): weitergegeben wird nur, was sich an
 * dieser Datei geändert hat, und nur solange der Bildschirm zu sehen ist.
 */
@Composable
internal fun rememberFileStatus(fileId: String?): FileStatus? {
    val db = LocalContainer.current.db
    val status = remember(fileId) { fileId?.let { db.files().observeStatus(it).distinctUntilChanged() } ?: flowOf(null) }
    return status.collectAsStateWithLifecycle(null).value
}

/** Symbol zur Art der Datei, etwa vor der Zeile in der Chatliste. */
internal val FilePreview.Type.icon: ImageVector
    get() = when (this) {
        FilePreview.Type.VIDEO -> Icons.Filled.Videocam
        FilePreview.Type.VIDEO_NOTE -> Icons.Filled.VideoCameraFront
        FilePreview.Type.MUSIC -> Icons.Filled.MusicNote
        FilePreview.Type.CONTACT -> Icons.Filled.Person
        FilePreview.Type.EVENT -> Icons.Filled.Event
        FilePreview.Type.FILE -> Icons.Filled.AttachFile
    }

/**
 * Stand einer Datei mit dem jüngsten Fortschritt aus dem Speicher ([TransferInfo.haveCount]): Die Datenbank bekommt ihn nur
 * alle paar Sekunden, der Ring in der Blase soll trotzdem sekündlich vorrücken.
 */
internal fun FileStatus.withLive(transfer: eu.threedns.meshup.files.TransferInfo?): FileStatus =
    if (transfer != null && !complete && transfer.haveCount > haveCount) copy(haveCount = transfer.haveCount.coerceAtMost(chunkCount)) else this
