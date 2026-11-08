package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.ViewOnce
import eu.threedns.meshup.networks.NetViewOnce
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Funktionsstufe 48 (desktop/src/renderer/sendview.js): „Einmal ansehen“ vom Computer senden – wie im Sendedialog der App, für
 * MeshUp-Chats und Netz-Chats (Bridge-Link 1.24, viewoncesend.v1, networks.NetViewOnce). Ohne Android, damit es sich testen
 * lässt; beantwortet wird in [DesktopApi].
 *
 *  - „sendMedia“ und „scheduleMedia“ nehmen `viewOnce: true` – nur mit genau einem Teil, und der ein Foto (`as: "image"`) oder
 *    Video (`as: "video"`). Die Bildunterschrift fällt dann weg (auch ihre Erwähnungen), Fotos gehen nie im Original (sondern in
 *    „Hoch“) – wie in der App. Geht es nicht ([choice] = [Choice.REFUSED]: mehrere Teile, eine Datei, im Netz-Chat eine Art, die
 *    Bridge und Netz nicht annehmen), antwortet das Handy mit VIEW_ONCE und sendet nichts.
 *  - Netz-Chats tragen in `netCaps` dazu [capsFields]: `viewOnce` (true/false) und, wenn es geht, `viewOnceKinds` (die Arten,
 *    "image", "video", "voice" – wie caps.viewOnceKinds des Netzes). MeshUp-Chats tragen nichts: dort geht es immer.
 *
 * Ältere Handys überlesen `viewOnce` – der Computer bietet den Schalter erst ab dieser Stufe an (phonecompat.js, Funktion
 * `viewOnceSend`).
 */
internal object DesktopViewOnce {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 48

    /** Was aus `viewOnce` an „sendMedia“/„scheduleMedia“ wird. */
    enum class Choice { OFF, ON, REFUSED }

    /**
     * [wanted] = `viewOnce: true` in der Anfrage, [parts] = `as` der Teile, [chatKinds] = was der Chat annimmt (null =
     * MeshUp-Chat: Fotos und Videos; im Netz-Chat Networks.viewOnceKinds).
     */
    fun choice(wanted: Boolean, parts: List<String>, chatKinds: Set<ViewOnce.Kind>?): Choice {
        if (!wanted) return Choice.OFF
        val kind = when (parts.singleOrNull()) {
            "image" -> ViewOnce.Kind.PHOTO
            "video" -> ViewOnce.Kind.VIDEO
            else -> return Choice.REFUSED
        }
        return if (chatKinds == null || kind in chatKinds) Choice.ON else Choice.REFUSED
    }

    /** Felder für netCaps eines Netz-Chats: `viewOnce` und – nur, wenn es geht – `viewOnceKinds` in fester Reihenfolge. */
    fun capsFields(kinds: Set<ViewOnce.Kind>): Map<String, JsonElement> = buildMap {
        put("viewOnce", JsonPrimitive(kinds.isNotEmpty()))
        if (kinds.isNotEmpty()) put("viewOnceKinds", JsonArray(ViewOnce.Kind.entries.filter { it in kinds }.map { JsonPrimitive(NetViewOnce.nameOf(it)) }))
    }
}
