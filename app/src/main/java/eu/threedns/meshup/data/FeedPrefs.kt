package eu.threedns.meshup.data

/**
 * Einstellungen des Feeds auf diesem Gerät (ui.feed.FeedSettingsScreen): wie lange fremde Beiträge bleiben, ob Videos in der
 * Karte von selbst laufen, und wofür es Benachrichtigungen gibt. Abgelegt als kleine Datei (MediaFiles.stateFile).
 */
data class FeedPrefs(
    /** Fremde Beiträge bleiben so viele Tage auf dem Gerät; 0 = für immer. */
    val keepDays: Int = 90,
    /** Fertig geladene Videos laufen in der Karte stumm in Schleife. */
    val autoplayVideos: Boolean = true,
    val notifyFollowers: Boolean = true,
    val notifyComments: Boolean = true,
    val notifyReactions: Boolean = true,
    val notifyMentions: Boolean = true,
    /**
     * „Fotos in hoher Qualität“: Fotos eigener Beiträge reisen als eigene Dateien direkt von Gerät zu Gerät (wie Videos), im
     * Umschlag bleibt nur eine Vorschau (docs/feeds.md). Standard aus – dann passen alle Fotos in den Umschlag.
     */
    val hqPhotos: Boolean = false,
    /**
     * „Kontakten automatisch folgen“: Wer als Kontakt gespeichert ist (oder wird), dessen Feed folge ich von selbst – außer
     * ich habe ihm schon einmal entfolgt (FeedRepository.autoFollow).
     */
    val autoFollowContacts: Boolean = true,
) {
    fun encode(): String = listOf(
        "keepDays=$keepDays", "autoplayVideos=$autoplayVideos", "notifyFollowers=$notifyFollowers", "notifyComments=$notifyComments",
        "notifyReactions=$notifyReactions", "notifyMentions=$notifyMentions", "hqPhotos=$hqPhotos", "autoFollowContacts=$autoFollowContacts",
    ).joinToString("\n")

    companion object {
        val KEEP_CHOICES = listOf(30, 90, 365, 0)

        /** Aus der Datei; Unbekanntes und Unsinn fallen auf die Vorgaben zurück. */
        fun decode(text: String?): FeedPrefs {
            val map = text.orEmpty().lines().mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
            val d = FeedPrefs()
            fun bool(key: String, fallback: Boolean) = map[key]?.toBooleanStrictOrNull() ?: fallback
            return FeedPrefs(
                keepDays = map["keepDays"]?.toIntOrNull()?.takeIf { it in KEEP_CHOICES } ?: d.keepDays,
                autoplayVideos = bool("autoplayVideos", d.autoplayVideos),
                notifyFollowers = bool("notifyFollowers", d.notifyFollowers),
                notifyComments = bool("notifyComments", d.notifyComments),
                notifyReactions = bool("notifyReactions", d.notifyReactions),
                notifyMentions = bool("notifyMentions", d.notifyMentions),
                hqPhotos = bool("hqPhotos", d.hqPhotos),
                autoFollowContacts = bool("autoFollowContacts", d.autoFollowContacts),
            )
        }
    }
}
