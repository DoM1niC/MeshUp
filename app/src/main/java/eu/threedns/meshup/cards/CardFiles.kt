package eu.threedns.meshup.cards

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import eu.threedns.meshup.R
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.files.FileTransfers
import java.io.File

/**
 * Die vCard- bzw. ICS-Datei einer Karten-Nachricht nach außen: mit sprechendem Namen („Max Mustermann.vcf“,
 * „Teamtreffen.ics“) als Kopie im Cache – zum Teilen, Öffnen mit einer anderen App und Speichern in „Download“.
 */
object CardFiles {
    fun mime(kind: Int): String = if (kind == MessageKind.CONTACT) "text/x-vcard" else "text/calendar"

    /** Dateiname: der Name bzw. Titel, bei mehreren Kontakten „Kontakte“. */
    fun exportName(kind: Int, text: String?, texts: TextSource): String {
        val names = text.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        val base = when {
            kind == MessageKind.CONTACT && names.size == 1 -> names[0]
            kind == MessageKind.CONTACT -> texts.plural(R.plurals.card_contacts_count, names.size, names.size)
            else -> names.firstOrNull() ?: texts.get(R.string.card_event)
        }
        return FileTransfers.sanitizeName(base.take(80)) + if (kind == MessageKind.CONTACT) ".vcf" else ".ics"
    }

    /** Kopie unter [name] in cache/open (FileProvider „open“); null, wenn die Datei fehlt. */
    fun copyForSharing(context: Context, path: String, name: String): File? {
        val source = File(path).takeIf { it.isFile } ?: return null
        val dir = File(context.cacheDir, "open/card-" + source.nameWithoutExtension.takeLast(24)).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        return File(dir, name).also { source.copyTo(it, overwrite = true) }
    }

    fun uri(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
}
