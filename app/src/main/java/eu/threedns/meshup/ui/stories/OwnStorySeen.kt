package eu.threedns.meshup.ui.stories

import android.content.Context
import androidx.core.content.edit
import eu.threedns.meshup.data.db.StoryEntity

/**
 * Eigene Status, die ich auf diesem Gerät schon im Betrachter hatte: bis zu welchem (createdAt). Der Betrachter beginnt
 * bei meinen eigenen wie bei fremden beim ersten ungesehenen – etwa beim gerade geposteten oder einem von einem anderen
 * Gerät bzw. aus einem anderen Netz. Nur auf diesem Gerät gemerkt; StoryEntity.viewed bleibt bei eigenen wahr (Ring,
 * Widget und der Abgleich mit den anderen eigenen Geräten zählen sie nie als neu).
 */
class OwnStorySeen(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("story_viewer", Context.MODE_PRIVATE)

    val upTo: Long get() = prefs.getLong(OWN_SEEN, 0L)

    /** Eigenen Status mit [createdAt] angesehen. */
    fun saw(createdAt: Long) {
        if (createdAt > upTo) prefs.edit { putLong(OWN_SEEN, createdAt) }
    }

    companion object {
        private const val OWN_SEEN = "own_seen_up_to"

        /** Index des ersten eigenen Status, der neuer ist als [seenUpTo] – sonst 0 (alle gesehen: von vorn). */
        fun firstUnseen(list: List<StoryEntity>, seenUpTo: Long): Int = list.indexOfFirst { it.createdAt > seenUpTo }.takeIf { it >= 0 } ?: 0
    }
}
