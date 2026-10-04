package eu.threedns.meshup.ui.stories

/** Was das Loslassen des Fingers im Status-Betrachter auslöst. */
enum class StoryRelease {
    /** Kurz links getippt: voriger Status (beim ersten wieder von vorn). */
    PREVIOUS,

    /** Kurz in der Mitte oder rechts getippt: nächster Status. */
    NEXT,

    /** Gedrückt gehalten (oder Geste abgebrochen): nur weiterlaufen lassen, nicht blättern. */
    RESUME,
}

/**
 * Tippen und Halten im Status-Betrachter – wie bei WhatsApp, Instagram und am Computer: Der Finger hält den Status an,
 * solange er liegt. Kurz getippt blättert, links zurück, sonst weiter. Lag er mindestens so lange wie ein langes Drücken
 * ([longPressMs], `ViewConfiguration.longPressTimeoutMillis`), läuft der Status beim Loslassen nur weiter – vorher
 * zählte auch das als Tippen und sprang zum nächsten bzw. vorigen. Ohne Compose prüfbar.
 */
object StoryTaps {
    /** Linker Anteil der Breite, in dem Tippen zurückgeht. */
    const val PREVIOUS_ZONE = 0.3f

    /**
     * Finger bei [x] (Breite [width]) aufgesetzt und nach [heldMs] gehoben. [released] = false: Die Geste wurde
     * abgebrochen (etwa nach unten gezogen zum Schließen) – dann wird ebenfalls nicht geblättert.
     */
    fun onRelease(released: Boolean, heldMs: Long, x: Float, width: Float, longPressMs: Long): StoryRelease = when {
        !released || heldMs >= longPressMs -> StoryRelease.RESUME
        x < width * PREVIOUS_ZONE -> StoryRelease.PREVIOUS
        else -> StoryRelease.NEXT
    }
}
