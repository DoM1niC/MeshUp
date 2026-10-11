package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.data.StoryPrivacy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Status am Computer erstellen wie in der App (Funktionsstufe 18): Videostatus und „Status-Datenschutz“; dazu (Stufe 20) aus
 * dem Status in den Chat mit dem Verfasser. Ohne Android, damit es sich testen lässt; beantwortet wird in [DesktopApi].
 *
 * Videostatus: „storyPost“ `{upload, size, caption?, alsoNet?, mime?}` – ist [isVideo] (`mime` video/… oder die Datei ist
 * am Kopf ein Video), geht sie denselben Weg wie ein Video, das man in der App als Status wählt (StoryRepository.postVideo):
 * auf 720p umwandeln, Videos über [MAX_VIDEO_MS] auf den Anfang kürzen (ab Stufe 19 stattdessen auf den Ausschnitt, den
 * der Computer schickt – [DesktopVideoTrim]), Vorschaubild, an alle, die den Status sehen dürfen, mit `alsoNet` auch ins
 * Netz der Bridge. Sonst bleibt es ein Foto wie bisher. Die Grenze steht im Profil als `storyVideoMaxMs` – für den Hinweis
 * am Computer („wird gekürzt“).
 *
 * Status-Datenschutz wie ui.stories.StoryPrivacyScreen („Meine Kontakte“, „Meine Kontakte außer …“, „Nur teilen mit …“):
 *  - [PRIVACY] `{}` → `{mode, except, only}`: `mode` = [MODES], dazu beide Listen so, wie die App sie gespeichert hat
 *    (auch die der gerade nicht gewählten Art – sie bleibt für später).
 *  - [PRIVACY_SET] `{mode, except?, only?}` → `{}`: dieselbe Speicherung wie die App (SettingsRepository.setStoryPrivacy,
 *    samt Abgleich mit den eigenen Geräten). Gespeichert wird nur die Liste der gewählten Art; fehlt sie, bleibt die
 *    gespeicherte (wie „Fertig“ ohne Änderung). Schlüssel, die die Auswahl der App nicht anbietet (gespeicherte, nicht
 *    blockierte Kontakte) und die nicht schon in der Liste stehen, fallen weg; eine leere Liste ist erlaubt (wie in der
 *    App: „Nur teilen mit …“ ohne Auswahl sieht niemand). Unbekannte Art oder eine Liste, die keine ist: BAD_REQUEST.
 *  - Ohne eigene Stufe, nur Felder: [PRIVACY] trägt `allowSave` (dürfen andere meine Status speichern und weiterleiten,
 *    SettingsRepository.setStoryAllowSave), [PRIVACY_SET] nimmt es mit ([allowSaveOf]). Ältere Handys kennen es nicht –
 *    fehlt es in der Antwort, zeigt der Computer den Schalter nicht. Jeder Status trägt `noSave`, wenn der Verfasser
 *    Speichern und Weiterleiten nicht erlaubt; dann bietet der Computer bei fremden kein Speichern an.
 *
 * Stufe 20 – aus dem Status in den Chat wie im Betrachter der App (Avatar und Name antippen bzw. „Chat öffnen“ im Menü):
 *  - [CHAT] `{story}` → `{chat}`: der Chat mit dem Verfasser eines fremden Status (ChatRepository.chatForStory) – bei
 *    MeshUp-Kontakten der Einzelchat (bei Bedarf angelegt), bei Status aus einem anderen Netz der Einzelchat dort (über die
 *    Bridge angelegt, falls es ihn noch nicht gibt; höchstens [CHAT_TIMEOUT_MS]). Fehler STORY_NOT_FOUND, NOT_ALLOWED
 *    (eigener Status), START_FAILED (kein Chat möglich, etwa Bridge nicht erreichbar). Ältere Handys kennen die Anfrage
 *    nicht – der Computer nimmt dann bei MeshUp-Kontakten „startChat“ und bietet es bei Status aus einem anderen Netz
 *    nicht an (phonecompat.js, Funktion `storyChat`).
 *
 * Stufe 23 – Status in Chats teilen und weiterleiten wie im Menü ⋮ des Betrachters der App:
 *  - [SHARE] `{story, targets}` wie „In Chat teilen“ (ChatRepository.shareStory, nur die ID geht mit): Ziele aus
 *    „forwardTargets“ mit `for: "storyShare"` (ChatTargets.forStoryShare – keine Netz-Chats, keine Pseudonyme). Nur
 *    MeshUp-Status (sonst NOT_ALLOWED).
 *  - [FORWARD] `{story, targets}` wie „Weiterleiten“ (ui.stories.StoryForwarder): als Foto bzw. Video, Ziele wie beim
 *    Weiterleiten von Nachrichten. Fremde nur, wenn der Verfasser es erlaubt (`noSave`, sonst NOT_ALLOWED); Textstatus
 *    rendert das Handy als Bild. Muss die Datei erst kommen oder dauert es länger als [FORWARD_WAIT_MS], antwortet es mit
 *    `pending: true` und leitet im Hintergrund weiter.
 *  Antwort wie „forward“ mit `targets`: `{sent, skipped, reason, chats, failed}`. Fehler STORY_NOT_FOUND, NOT_ALLOWED.
 *  Ältere Handys kennen die Anfragen nicht – der Computer bietet beides erst ab dieser Stufe an (Funktion `storyShare`).
 */
internal object DesktopStories {
    /** Ab dieser Stufe des Handys gibt es die Anfragen und Videostatus vom Computer (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 18

    const val PRIVACY = "storyPrivacy"
    const val PRIVACY_SET = "storyPrivacySet"

    /** Ab dieser Stufe des Handys gibt es [CHAT] (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val CHAT_API = 20

    /** Chat mit dem Verfasser eines Status (Stufe [CHAT_API]). */
    const val CHAT = "storyChat"

    /** Ab dieser Stufe nimmt [CHAT] `viewer`: Chat mit einem Betrachter des eigenen Status („Gesehen von“). */
    const val VIEWER_CHAT_API = 33

    /** Ab dieser Stufe des Handys: [SHARE] und [FORWARD] (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val SHARE_API = 23

    /** Status in Chats teilen (nur die ID) bzw. als Foto oder Video weiterleiten. */
    const val SHARE = "storyShare"
    const val FORWARD = "storyForward"

    /** So lange wartet die Antwort auf [FORWARD] höchstens (der Computer gibt nach 20 s auf), danach geht es im Hintergrund weiter. */
    const val FORWARD_WAIT_MS = 15_000L

    /**
     * So lange darf das Anlegen des Einzelchats im Netz für [CHAT] höchstens dauern – wie „startTarget“ (Stufe 17,
     * Networks.PICKER_START_TIMEOUT_MS), damit die Antwort kommt, bevor der Computer aufgibt (er wartet 20 s).
     */
    const val CHAT_TIMEOUT_MS = 15_000L

    /** Die neuen Anfragen der Stufe [API] – „storyPost“ selbst gibt es seit Stufe 2. */
    val REQUESTS = listOf(PRIVACY, PRIVACY_SET)

    /** Höchstlänge eines Videostatus wie in der App (90 s, bis Stufe 18 30 s); ohne Ausschnitt kürzt das Handy auf den Anfang. */
    const val MAX_VIDEO_MS = Stories.MAX_VIDEO_MS

    /** Art beim Namen, wie der Computer sie nennt → [StoryPrivacy]. */
    val MODES = mapOf("contacts" to StoryPrivacy.CONTACTS, "except" to StoryPrivacy.EXCEPT, "only" to StoryPrivacy.ONLY)

    /** Name einer gespeicherten Art; Unbekanntes gilt wie in StoryRepository.recipients als „Meine Kontakte“. */
    fun modeName(mode: Int): String = MODES.entries.firstOrNull { it.value == mode }?.key ?: "contacts"

    /** Antwort auf [PRIVACY]: Listen sortiert, damit sie bei gleichem Stand gleich aussehen. */
    fun privacyJson(mode: Int, except: Set<String>, only: Set<String>, allowSave: Boolean = true): JsonObject = obj(
        "mode" to modeName(mode),
        "except" to JsonArray(except.sorted().map(::JsonPrimitive)),
        "only" to JsonArray(only.sorted().map(::JsonPrimitive)),
        "allowSave" to allowSave,
    )

    /** `allowSave` aus [PRIVACY_SET]: nur ein echter Wahrheitswert zählt; null = bleibt, wie es ist. */
    fun allowSaveOf(request: JsonObject): Boolean? =
        (request["allowSave"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()

    /** Geprüfte Anfrage [PRIVACY_SET]: [mode] wie [StoryPrivacy], [keys] die Auswahl für „außer“ bzw. „nur“ – null = die gespeicherte bleibt. */
    data class PrivacyChange(val mode: Int, val keys: List<String>?)

    /** Feld der Liste zur Art [mode]; null bei „Meine Kontakte“ (ohne Liste). */
    fun listField(mode: Int): String? = when (mode) {
        StoryPrivacy.EXCEPT -> "except"
        StoryPrivacy.ONLY -> "only"
        else -> null
    }

    /** Anfrage [PRIVACY_SET] lesen; null = BAD_REQUEST. Nur die Liste der gewählten Art zählt, Einträge außer Text fallen weg. */
    fun privacyChange(request: JsonObject): PrivacyChange? {
        val mode = request.str("mode")?.let { MODES[it] } ?: return null
        val field = listField(mode) ?: return PrivacyChange(mode, null)
        val keys = when (val list = request[field]) {
            null, JsonNull -> null
            is JsonArray -> list.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            else -> return null
        }
        return PrivacyChange(mode, keys)
    }

    /**
     * Was gespeichert wird: bei „Meine Kontakte“ nichts (die Listen bleiben), sonst die gewünschten Schlüssel, soweit die
     * Auswahl der App sie anbietet ([offered]) oder sie schon in der Liste stehen ([stored] – die App behält sie ebenso, auch
     * wenn der Kontakt nicht mehr gespeichert ist); ohne Liste in der Anfrage die gespeicherte.
     */
    fun privacyKeys(change: PrivacyChange, stored: Set<String>, offered: Set<String>): Set<String> {
        if (listField(change.mode) == null) return emptySet()
        val keys = change.keys ?: return stored
        return keys.filterTo(LinkedHashSet()) { it in offered || it in stored }
    }

    /** So viele Bytes vom Anfang der Datei reichen [sniffsAsVideo]. */
    const val HEAD_BYTES = 16

    /** Kommt ein Video vom Computer? `mime` video/… – oder die Datei ist am Kopf eins (falsch bzw. ohne Typ geschickt). */
    fun isVideo(mime: String?, head: ByteArray): Boolean =
        mime?.trim()?.lowercase()?.startsWith("video/") == true || sniffsAsVideo(head)

    /**
     * Video am Kopf der Datei: MP4, MOV, 3GP (ISO-Container „ftyp“, nicht aber Bilder darin wie HEIC und AVIF), WebM bzw.
     * Matroska, AVI. Ob das Handy es lesen kann, zeigt erst das Umwandeln.
     */
    fun sniffsAsVideo(head: ByteArray): Boolean {
        fun ascii(from: Int, len: Int) = if (head.size >= from + len) String(head, from, len, Charsets.ISO_8859_1) else null
        if (ascii(4, 4) == "ftyp") return ascii(8, 4)?.let { it.lowercase() !in IMAGE_BRANDS } == true
        if (head.size >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte()) return true
        return ascii(0, 4) == "RIFF" && ascii(8, 4) == "AVI "
    }

    /** Hauptmarken von Bildern im ISO-Container (HEIF/HEIC samt Bildfolgen, AVIF) – Fotos, keine Videos. */
    private val IMAGE_BRANDS = setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "hevm", "hevs", "mif1", "mif2", "msf1", "avif", "avis", "avio")
}
