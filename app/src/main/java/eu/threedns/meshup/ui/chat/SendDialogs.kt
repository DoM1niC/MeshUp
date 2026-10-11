package eu.threedns.meshup.ui.chat

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.share.ShareInbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Sendedialoge eines Chats: Fotos und Videos vor dem Senden ([media] samt [quality] und [viewOnce]) und an MeshUp geteilte
 * Dateien ([files]); [shareMedia] bzw. [shareFiles] nennen die Teilen-Sitzung, aus der sie stammen.
 *
 * Übersteht einen Neustart des Prozesses: Mit dem Chat liegt ein [SendDialogSnapshot] im gespeicherten Zustand ([saver]),
 * [restore] holt die Dialoge daraus zurück – Geteiltes über die Teilen-Sitzung ([ShareInbox.restore]: vorhandene Kopien
 * bzw. neu aus der Quelle kopiert), Fotos aus Galerie und Kamera, solange sie noch lesbar sind.
 */
@Stable
class SendDialogs internal constructor(restoring: SendDialogSnapshot? = null) {
    val media: MutableState<List<PendingMedia>?> = mutableStateOf(null)
    val quality: MutableState<MediaQuality?> = mutableStateOf(null)
    val viewOnce: MutableState<Boolean> = mutableStateOf(false)
    val files: MutableState<SharedFiles?> = mutableStateOf(null)
    val shareMedia: MutableState<String?> = mutableStateOf(null)
    val shareFiles: MutableState<String?> = mutableStateOf(null)

    /** Nach einem Neustart: was [restore] noch zurückholen muss. */
    private var restoring: SendDialogSnapshot? = restoring

    /** Sendedialog für Fotos und Videos zu – Qualität und „Einmal ansehen“ gelten nur für ihn. */
    fun closeMedia() {
        media.value = null
        quality.value = null
        viewOnce.value = false
    }

    /** Für den gespeicherten Zustand; null, wenn kein Dialog offen ist. */
    fun snapshot(inbox: ShareInbox): SendDialogSnapshot? {
        restoring?.let { pending ->
            // Noch nicht zurückgeholt (etwa gleich wieder beendet): wie gehabt, die Sitzung mit ihrem neuesten Stand.
            return pending.copy(share = pending.share?.let { s -> inbox.session(s.id)?.let(inbox::snapshot) ?: s })
        }
        val media = media.value
        val shareMedia = shareMedia.value
        val files = files.value?.takeIf { shareFiles.value != null }
        if (media == null && files == null) return null
        val session = (shareMedia ?: shareFiles.value)?.let { inbox.session(it) }
        val copies = (session?.state?.value as? ShareInbox.State.Ready)?.content?.items.orEmpty().map { it.uri.toString() }.toSet()
        return SendDialogSnapshot(
            media = media?.map {
                SendDialogSnapshot.Media(it.uri.toString(), it.video, it.caption, shared = shareMedia != null && it.uri.toString() in copies, clip = it.clip, mentions = it.mentions)
            },
            quality = quality.value?.name?.takeIf { media != null },
            viewOnce = viewOnce.value && media != null,
            files = files?.let { f -> SendDialogSnapshot.Files(f.items.map { it.uri.toString() }, f.caption, f.mentions) },
            share = session?.let(inbox::snapshot),
        )
    }

    /**
     * Nach einem Neustart: Dialoge aus dem Schnappschuss zurückholen. Null, wenn nichts zurückzuholen war; sonst, was wieder
     * da ist – [SendDialogSnapshot.Restored.lost]: Geteiltes ließ sich nicht retten (Hinweis „Teilen abgebrochen – bitte
     * erneut teilen“), [SendDialogSnapshot.Restored.missing]: so viele Teile fehlen.
     */
    suspend fun restore(context: Context, inbox: ShareInbox): SendDialogSnapshot.Restored? {
        val pending = restoring ?: return null
        val session = pending.share?.let { inbox.restore(it) }
        val content = session?.await()
        val picked = pending.media.orEmpty().filterNot { it.shared }.map { it.uri }
        val readable = withContext(Dispatchers.IO) { picked.filter { readable(context, it) }.toSet() }
        val r = pending.restore(content?.items?.map { it.uri.toString() }?.toSet(), readable)
        Log.i(TAG, "Sendedialog nach Neustart: ${r.media?.size ?: 0} Fotos/Videos, ${r.files?.size ?: 0} Dateien, verloren=${r.lost}, fehlen=${r.missing}")
        media.value = r.media?.map { PendingMedia(Uri.parse(it.uri), it.video, it.caption, clip = it.clip, mentions = it.mentions) }
        quality.value = pending.quality?.let { q -> MediaQuality.entries.firstOrNull { it.name == q } }?.takeIf { r.media != null }
        viewOnce.value = pending.viewOnce && r.media != null
        files.value = r.files?.let { uris ->
            SharedFiles(uris.mapNotNull { u -> content?.files?.firstOrNull { it.uri.toString() == u } }, pending.files?.caption.orEmpty(), pending.files?.mentions.orEmpty())
        }
        shareMedia.value = session?.id?.takeIf { r.shareMedia }
        shareFiles.value = session?.id?.takeIf { r.shareFiles }
        // Die Kopien gehören jetzt wieder den Dialogen (und werden mit dem letzten gelöscht); braucht sie keiner mehr: gleich weg.
        session?.let { inbox.holdAgain(it.id, r.parts) }
        restoring = null
        return r
    }

    companion object {
        private const val TAG = "SendDialogs"

        fun saver(inbox: ShareInbox): Saver<SendDialogs, Any> = Saver(
            save = { it.snapshot(inbox)?.toSaveable() },
            restore = { SendDialogs(SendDialogSnapshot.fromSaveable(it)) },
        )

        /** Lässt sich die Adresse (noch) lesen? Das Leserecht für Galerie-Fotos hängt an der Aktivität, nicht am Prozess. */
        private fun readable(context: Context, uri: String): Boolean = try {
            context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.read() >= 0 } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "Nicht mehr lesbar: ${e.javaClass.simpleName}")
            false
        }
    }
}

/** [SendDialogs] des Chats, samt gespeichertem Zustand. */
@Composable
fun rememberSendDialogs(inbox: ShareInbox): SendDialogs {
    val saver = remember(inbox) { SendDialogs.saver(inbox) }
    return rememberSaveable(saver = saver) { SendDialogs() }
}

/**
 * Auswahl im Sendedialog von „Senden an …“ (mehrere Chats) für den gespeicherten Zustand: die Kopien der Teilen-Sitzung samt
 * Bildunterschriften. Null (nichts offen) wird nicht gespeichert.
 */
val PendingMediaStateSaver: Saver<MutableState<List<PendingMedia>?>, Any> = Saver(
    save = { state ->
        state.value?.let { list ->
            ArrayList(list.map { SendDialogSnapshot.mediaToSaveable(SendDialogSnapshot.Media(it.uri.toString(), it.video, it.caption, shared = true, clip = it.clip, mentions = it.mentions)) })
        }
    },
    restore = { saved ->
        val list = (saved as? List<*>)?.mapNotNull { SendDialogSnapshot.mediaFromSaveable(it) }?.takeIf { it.isNotEmpty() }
        mutableStateOf(list?.map { PendingMedia(Uri.parse(it.uri), it.video, it.caption, clip = it.clip, mentions = it.mentions) })
    },
)

/**
 * Wird nur die Aktivität neu aufgebaut (Design oder Sprache gewechselt, „Aktivitäten nicht speichern“, Speicher)? Dann
 * kommen offene Dialoge aus dem gespeicherten Zustand zurück, und ihre Kopien dürfen nicht weg.
 *
 * Compose baut die Oberfläche schon bei ON_DESTROY ab – das kommt vor `Activity.isDestroyed` (onActivityPreDestroyed);
 * deshalb zählt der Zustand des Lifecycles. Beendet der Nutzer die Aktivität selbst (Zurück), ist sie „finishing“.
 */
fun Context.recreatingActivity(): Boolean {
    var c: Context? = this
    while (c is ContextWrapper && c !is Activity) c = c.baseContext
    val activity = c as? Activity ?: return false
    if (activity.isFinishing) return false
    val destroying = activity.isDestroyed || (activity as? LifecycleOwner)?.lifecycle?.currentState == Lifecycle.State.DESTROYED
    return activity.isChangingConfigurations || destroying
}
