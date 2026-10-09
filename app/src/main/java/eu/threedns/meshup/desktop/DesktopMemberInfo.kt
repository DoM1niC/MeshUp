package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.MentionPerson

/**
 * Info zu einem Gruppenmitglied am Computer (Funktionsstufe 26, desktop/src/renderer/panels.js) – wie „Info anzeigen“ in der
 * App (ContactInfoScreen bzw. NetInfoScreen), ohne dafür einen Chat anzulegen; beantwortet wird die Anfrage in [DesktopApi].
 *
 *  - [INFO] `{chat, member}` → so wie „chatInfo“ eines Einzelchats: bei MeshUp-Mitgliedern `key`, `shortId`, `name`, `alias`,
 *    `about`, `avatarId`, `bannerId`, `saved`, `verified`, `blocked` und `groups`; bei Kontakten im Netz `network`,
 *    `netLabel`, `title`, `avatarId`, `about`, `aboutAt`, `business`, `lastSeen`, `status`, `phones` und `identifiers`.
 *    Dazu `chat` = der Einzelchat mit der Person, wenn es ihn schon gibt (sonst null – „Nachricht“ legt ihn wie bisher über
 *    „startChat“ bzw. „mentionChat“ an). `member` ist die ID wie in „chatInfo“ (members[].key) bzw. an einer Erwähnung –
 *    nicht `id`, das trägt schon jede Anfrage. Fehler CHAT_NOT_FOUND, NOT_ALLOWED (kein Mitglied, ich, anonym).
 *  - Ältere Handys kennen die Anfrage nicht: Der Computer öffnet dann wie bisher den Chat mit der Person samt Info
 *    („mentionChat“, Stufe 21) bzw. bietet die Info nicht an.
 */
internal object DesktopMemberInfo {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 26

    const val INFO = "memberInfo"

    /** Darf der Computer die Info zu [person] sehen? Wie in der App: nicht zu mir und nicht zu anonymen Mitgliedern. */
    fun allowed(person: MentionPerson?): Boolean = person != null && person.openable && !person.me
}
