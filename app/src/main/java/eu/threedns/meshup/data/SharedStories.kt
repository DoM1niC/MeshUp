package eu.threedns.meshup.data

import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.StoryEntity

/**
 * Status in einen Chat teilen ([eu.threedns.meshup.data.db.MessageKind.STORY]) – mit Rücksicht auf den Datenschutz des Status:
 *
 * - In der Nachricht steht nur die ID des Status (Payload.Message.sharedStory): kein Name, kein Schlüssel, kein Bild, kein Text.
 * - Die Vorschau baut jedes Gerät aus dem Status, der bei ihm liegt. Status bekommt nur, wem der Verfasser sie nach seinen
 *   Einstellungen schickt (StoryRepository.recipients) – wer ihn nicht sehen darf, hat ihn nicht und sieht „nicht verfügbar“,
 *   ohne Namen des Verfassers. So erfährt auch niemand, dass er ausgeschlossen ist.
 * - Teilen geht nur mit MeshUp-Status und nur in Chats, in denen man mit seinem Konto auftritt ([canShareIn]): nicht in
 *   Netz-Chats (dort gibt es den Status nicht) und nicht als Pseudonym – wer den Status sehen darf, wüsste sonst, wessen
 *   Kontakt hinter dem Pseudonym steckt.
 */
object SharedStories {
    /** Text der Nachricht: Hinweis für ältere Versionen, für Suche und Vorschau – nie Inhalt oder Verfasser des Status. */
    fun fallbackText(texts: TextSource = AppTexts): String = texts.get(R.string.story_shared_text)

    /** Lässt sich [story] teilen? Nur Status aus MeshUp (aus anderen Netzen gibt es sie bei den Empfängern nicht). */
    fun canShare(story: StoryEntity): Boolean = story.network == null

    /** Darf in [conv] geteilt werden? Einzelchats, Gruppen und Broadcast-Listen mit dem eigenen Konto – kein Netz, kein Pseudonym. */
    fun canShareIn(conv: ConversationEntity): Boolean =
        conv.type != ConversationType.NETWORK && conv.selfKey == null && (conv.type != ConversationType.GROUP || conv.active)

    /** ID, unter der der Status geteilt wird: die des Verfassers (hier ggf. „ID~Absender8“ nach einer Kollision beim Empfang). */
    fun sharedId(storyId: String): String = storyId.substringBefore('~')

    /** Der geteilte Status auf diesem Gerät – unter seiner ID oder als „ID~Absender8“; null = liegt hier nicht. */
    fun resolve(stories: Map<String, StoryEntity>, id: String?): StoryEntity? {
        if (id == null) return null
        stories[id]?.let { return it }
        val prefix = "$id~"
        return stories.values.filter { it.id.startsWith(prefix) }.minByOrNull { it.createdAt }
    }

    /** Zu öffnen nur, solange er hier liegt (also für mich freigegeben war), nicht abgelaufen ist und der Verfasser nicht blockiert. */
    fun openable(story: StoryEntity?, blocked: Set<String>, now: Long): StoryEntity? =
        story?.takeIf { it.expiresAt > now && it.authorKey !in blocked }
}
