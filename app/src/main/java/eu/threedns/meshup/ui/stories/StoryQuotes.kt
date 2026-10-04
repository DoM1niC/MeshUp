package eu.threedns.meshup.ui.stories

import eu.threedns.meshup.data.db.StoryEntity

/** Was ein Tipp auf das Status-Zitat einer Antwort im Chat tut. */
sealed interface StoryQuoteTarget {
    /** Den Betrachter öffnen: die Status von [authorKey], beginnend bei [storyId]. */
    data class Open(val authorKey: String, val storyId: String) : StoryQuoteTarget

    /** Abgelaufen, gelöscht oder nicht (mehr) zu sehen: nur ein Hinweis. */
    data object Gone : StoryQuoteTarget
}

/** Status-Zitate in Antworten: wie bei WhatsApp öffnet ein Tipp den Status, solange es ihn gibt. */
object StoryQuotes {
    /**
     * Ziel für das Zitat einer Antwort. [story] = der Status zur ID der Antwort (null = gelöscht oder schon
     * aufgeräumt). [outgoing] = eigene Antwort, also auf einen fremden Status; eine eingehende Antwort gilt einem
     * eigenen – passt das nicht zusammen, gehört die ID zu einem anderen Status. Status im Netz einer Bridge (P6) sind
     * über die Ereignis-ID der Bridge genau zugeordnet; dort zählt die Richtung nicht – mit zwei eigenen Nummern
     * antwortet man auch auf den eigenen Status (status.own). Blockierte sieht man nicht ([authorBlocked], nur für fremde
     * Status von Belang); stummgeschaltete dagegen schon.
     */
    fun target(story: StoryEntity?, outgoing: Boolean, myKey: String, authorBlocked: Boolean, now: Long): StoryQuoteTarget {
        if (story == null || story.expiresAt <= now) return StoryQuoteTarget.Gone
        val mine = story.authorKey == myKey
        if (mine == outgoing && story.netEventId == null) return StoryQuoteTarget.Gone
        if (!mine && authorBlocked) return StoryQuoteTarget.Gone
        return StoryQuoteTarget.Open(story.authorKey, story.id)
    }

    /** Wo der Betrachter beginnt: beim gewünschten Status, wenn es ihn (noch) gibt – sonst wie gewohnt. */
    fun startIndex(stories: List<StoryEntity>, storyId: String?, fallback: Int): Int =
        storyId?.let { id -> stories.indexOfFirst { it.id == id }.takeIf { it >= 0 } } ?: fallback
}
