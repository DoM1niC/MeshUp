package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.share.ShareSnapshot

/**
 * Was die Sendedialoge eines Chats über einen Neustart des App-Prozesses rettet: Android beendet den Prozess im Hintergrund
 * (Speicher, entzogene Berechtigung), stellt beim Zurückkehren aber den Chat wieder her – die Auswahl im Sendedialog lag
 * nur im Speicher und war still weg. Der Schnappschuss liegt im gespeicherten Zustand des Chats; ohne Android, damit er
 * prüfbar bleibt.
 *
 * [media]: Sendedialog für Fotos und Videos (null = zu) samt Bildunterschriften, [quality] und [viewOnce]. [files]:
 * Bestätigung für geteilte Dateien samt Bildunterschrift. [share]: die Teilen-Sitzung, aus der Geteiltes in einem der
 * Dialoge stammt – sie bringt ihre Kopien zurück ([ShareSnapshot], vorhandene Kopien bzw. neu aus der Quelle kopiert).
 */
data class SendDialogSnapshot(
    val media: List<Media>? = null,
    /** Name der gewählten Stufe ([eu.threedns.meshup.files.MediaQuality]); null = Voreinstellung. */
    val quality: String? = null,
    val viewOnce: Boolean = false,
    val files: Files? = null,
    val share: ShareSnapshot? = null,
) {
    /**
     * Ein Foto bzw. Video im Sendedialog. [shared]: Kopie aus [share]; sonst aus Galerie, Kamera oder „+“. [clip]: der im
     * Video-Editor gewählte Ausschnitt.
     */
    data class Media(val uri: String, val video: Boolean, val caption: String?, val shared: Boolean = false, val clip: ClipRange? = null)

    /** Geteilte Dateien (Adressen der Kopien aus [share]) und die Bildunterschrift dazu. */
    data class Files(val uris: List<String>, val caption: String)

    /** Was nach dem Neustart wieder offen ist. */
    data class Restored(
        /** Sendedialog für Fotos und Videos; null = bleibt zu. */
        val media: List<Media>?,
        /** Adressen der geteilten Dateien (in der gespeicherten Reihenfolge); null = bleibt zu. */
        val files: List<String>?,
        /** Geteiltes ließ sich gar nicht retten: „Teilen abgebrochen – bitte erneut teilen“. */
        val lost: Boolean,
        /** Teile, die nicht wiederkommen, ohne dass das Geteilte ganz weg ist („… konnte nicht übernommen werden“). */
        val missing: Int,
    ) {
        /** Der Sendedialog hält Kopien der Teilen-Sitzung. */
        val shareMedia: Boolean get() = media.orEmpty().any { it.shared }

        /** Die Dateien stammen ohnehin aus der Teilen-Sitzung. */
        val shareFiles: Boolean get() = files != null

        /** So viele Dialoge halten die Teilen-Sitzung ([eu.threedns.meshup.share.ShareInbox.hold]). */
        val parts: Int get() = (if (shareMedia) 1 else 0) + (if (shareFiles) 1 else 0)
    }

    /**
     * Was wiederkommt. [sharedUris]: Adressen der Kopien in der zurückgeholten Teilen-Sitzung (null = nichts mehr da);
     * [readable]: Adressen aus Galerie, Kamera und „+“, die noch lesbar sind. Ein Dialog ohne verbliebene Teile bleibt zu.
     */
    fun restore(sharedUris: Set<String>?, readable: Set<String>): Restored {
        val have = sharedUris.orEmpty()
        val keptMedia = media?.filter { if (it.shared) it.uri in have else it.uri in readable }
        val keptFiles = files?.uris?.filter { it in have }
        val sharedBefore = media.orEmpty().count { it.shared } + files?.uris.orEmpty().size
        val sharedAfter = keptMedia.orEmpty().count { it.shared } + keptFiles.orEmpty().size
        val before = media.orEmpty().size + files?.uris.orEmpty().size
        val after = keptMedia.orEmpty().size + keptFiles.orEmpty().size
        val lost = sharedBefore > 0 && sharedAfter == 0
        return Restored(
            media = keptMedia?.takeIf { it.isNotEmpty() },
            files = keptFiles?.takeIf { it.isNotEmpty() },
            lost = lost,
            // Ist das Geteilte ganz weg, sagt das der Hinweis; sonst zählt, was fehlt (auch aus der Galerie).
            missing = if (lost) 0 else before - after,
        )
    }

    /** Für den gespeicherten Zustand (rememberSaveable): nur Strings, Zahlen und Listen davon. */
    fun toSaveable(): ArrayList<Any?> = arrayListOf(
        VERSION,
        media?.let { list -> ArrayList(list.map { mediaToSaveable(it) }) },
        quality,
        viewOnce,
        files?.let { arrayListOf<Any?>(ArrayList(it.uris), it.caption) },
        share?.toSaveable(),
    )

    companion object {
        private const val VERSION = "send-1"

        /** Aus [toSaveable]; null, wenn es nicht passt (andere Version, beschädigt). */
        fun fromSaveable(saved: Any?): SendDialogSnapshot? = runCatching {
            val l = saved as? List<*> ?: return null
            if (l.size != 6 || l[0] != VERSION) return null
            val files = (l[4] as List<*>?)?.let { f -> Files((f[0] as List<*>).map { it as String }, f[1] as String) }
            val share = l[5]?.let { ShareSnapshot.fromSaveable(it) ?: return null }
            SendDialogSnapshot(
                media = (l[1] as List<*>?)?.map { mediaFromSaveable(it) ?: return null },
                quality = l[2] as String?,
                viewOnce = l[3] as Boolean,
                files = files,
                share = share,
            )
        }.getOrNull()

        /**
         * Ein Foto bzw. Video für den gespeicherten Zustand – auch für die Auswahl in „Senden an …“ (mehrere Chats). Der
         * Ausschnitt hängt hinten an (Anfang, Ende); ohne ihn liest sich ein Eintrag wie vorher.
         */
        fun mediaToSaveable(m: Media): ArrayList<Any?> =
            arrayListOf<Any?>(m.uri, m.video, m.caption, m.shared).apply { m.clip?.let { addAll(listOf(it.startMs, it.endMs)) } }

        fun mediaFromSaveable(saved: Any?): Media? = runCatching {
            val l = saved as List<*>
            val clip = if (l.size >= 6) ClipRange(l[4] as Long, l[5] as Long) else null
            Media(l[0] as String, l[1] as Boolean, l[2] as String?, l[3] as Boolean, clip)
        }.getOrNull()
    }
}
