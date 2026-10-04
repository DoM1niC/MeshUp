package eu.threedns.meshup.share

/**
 * Was eine Teilen-Sitzung ([ShareInbox.Session]) über einen Neustart des App-Prozesses rettet: Android beendet den Prozess
 * im Hintergrund (Speicher, entzogene Berechtigung), stellt beim Zurückkehren aber die Aktivität samt „Senden an …“ wieder
 * her – die Sitzung im Speicher ist dann weg. Der Schnappschuss liegt im gespeicherten Zustand dieses Eintrags (und
 * verschwindet mit ihm); ohne Android, damit er prüfbar bleibt.
 *
 * [items]: die fertigen Kopien im eigenen Cache (Pfade relativ zum Ordner der Sitzung) – sie überstehen den Neustart, dafür
 * braucht es kein Leserecht der teilenden App. [sources]: die geteilten Adressen (content://) für den Fall, dass die
 * Kopien beim Speichern noch liefen oder inzwischen fehlen – ihr Leserecht hängt an der Aktivität, nicht am Prozess, und
 * gilt meist noch.
 */
data class ShareSnapshot(
    val id: String,
    val text: String?,
    val kinds: List<ShareKind>,
    /** Kopien waren beim Speichern fertig ([items] vollständig). */
    val ready: Boolean,
    val items: List<Item> = emptyList(),
    val skipped: Int = 0,
    val sources: List<String> = emptyList(),
    val intentType: String? = null,
    val dropped: Int = 0,
) {
    data class Item(val path: String, val name: String, val mime: String, val size: Long, val kind: ShareKind)

    /** Wie die Sitzung zurückkommt. */
    enum class Plan {
        /** Aus den fertigen Kopien – sofort. */
        READY,

        /** Neu kopieren aus [sources] (Leserecht vorausgesetzt; scheitert es, kommt der übliche Hinweis). */
        COPY_AGAIN,

        /** Nur Text, keine Dateien. */
        TEXT_ONLY,

        /** Nichts mehr da: Auswahl schließen. */
        GONE,
    }

    /** [copiesPresent]: Alle Dateien aus [items] liegen noch im Cache. */
    fun plan(copiesPresent: Boolean): Plan = when {
        ready && items.isNotEmpty() && copiesPresent -> Plan.READY
        // Fertig, aber keine Datei ließ sich übernehmen: bleibt beim Text (samt Hinweis, was fehlt) – nicht noch einmal kopieren.
        ready && items.isEmpty() && !text.isNullOrBlank() -> Plan.TEXT_ONLY
        // Kopien liefen noch oder fehlen inzwischen.
        sources.isNotEmpty() -> Plan.COPY_AGAIN
        !text.isNullOrBlank() -> Plan.TEXT_ONLY
        else -> Plan.GONE
    }

    /** Wie viele Teile bei [Plan.TEXT_ONLY] als „nicht übernommen“ gelten. */
    val skippedForText: Int get() = if (ready) skipped else dropped

    /** Für den gespeicherten Zustand (rememberSaveable): nur Strings, Zahlen und Listen davon. */
    fun toSaveable(): ArrayList<Any?> = arrayListOf(
        VERSION,
        id,
        text,
        ArrayList(kinds.map { it.name }),
        ready,
        ArrayList(items.flatMap { listOf(it.path, it.name, it.mime, it.size.toString(), it.kind.name) }),
        skipped,
        ArrayList(sources),
        intentType,
        dropped,
    )

    companion object {
        private const val VERSION = "share-1"

        /** Aus [toSaveable]; null, wenn es nicht passt (andere Version, beschädigt). */
        fun fromSaveable(saved: Any?): ShareSnapshot? = runCatching {
            val l = saved as? List<*> ?: return null
            if (l.size != 10 || l[0] != VERSION) return null
            val items = (l[5] as List<*>).map { it as String }.chunked(5) {
                Item(it[0], it[1], it[2], it[3].toLong(), ShareKind.valueOf(it[4]))
            }
            ShareSnapshot(
                id = l[1] as String,
                text = l[2] as String?,
                kinds = (l[3] as List<*>).map { ShareKind.valueOf(it as String) },
                ready = l[4] as Boolean,
                items = items,
                skipped = l[6] as Int,
                sources = (l[7] as List<*>).map { it as String },
                intentType = l[8] as String?,
                dropped = l[9] as Int,
            )
        }.getOrNull()

        /** Nur Pfade innerhalb des Ordners der Sitzung („0/Bild.jpg“) – nichts mit „..“, nichts Absolutes. */
        fun safePath(path: String): Boolean =
            path.isNotEmpty() && !path.startsWith("/") && path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }
}
