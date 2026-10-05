package eu.threedns.meshup.desktop

/**
 * Eigenes Profil am Computer bearbeiten (Funktionsstufe 16) – derselbe Weg wie der Profil-Editor der App
 * (ui.settings.EditProfileScreen → ChatRepository.updateProfile: kürzen, speichern, an Kontakte und eigene Geräte). Ohne
 * Android, damit es sich testen lässt; beantwortet wird in [DesktopApi].
 *
 * `{t: "profileSet", name?, about?, avatarUpload?, avatarSize?, avatarRemove?}` → `{}`; danach kommt wie bei jeder Änderung
 * das Ereignis „profile“ (mit der neuen `avatarId`). Was fehlt (bzw. null ist), bleibt:
 *  - `name`: wird getrimmt und auf ChatRepository.MAX_NAME gekürzt; leer → NAME_EMPTY
 *  - `about`: getrimmt, höchstens ChatRepository.MAX_ABOUT; leer ist erlaubt (wie in der App)
 *  - `avatarUpload`: ID einer Datei, die vorher mit „upload“ kam (wie bei „sendMedia“; mit `avatarSize` prüft das Handy, ob sie
 *    ganz da ist) – fehlt oder unvollständig: UPLOAD, kein lesbares Bild: IMAGE. Das Handy schneidet sie mittig quadratisch zu
 *    (der Computer schneidet besser selbst zu, wie der Zuschneide-Dialog der App) und speichert sie wie die App.
 *  - `avatarRemove: true`: Profilbild entfernen; zusammen mit `avatarUpload` → BAD_REQUEST
 * Erst wird alles geprüft, dann in einem Schritt gespeichert – ein Fehler ändert nichts.
 */
internal object DesktopProfile {
    /** Ab dieser Stufe des Handys gibt es die Anfrage (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 16

    const val REQUEST = "profileSet"

    /** Profilbild: so groß wird das Foto höchstens gelesen – wie MediaFiles.loadForCrop für den Zuschneide-Dialog. */
    const val AVATAR_MAX_SIDE = 2048

    /** Was mit dem Profilbild geschieht. */
    enum class Avatar { KEEP, SET, REMOVE }

    /** Fehler einer Anfrage, bevor etwas gespeichert ist. */
    enum class Problem { NAME_EMPTY, BAD_REQUEST }

    /** Geprüfte Änderung: [name]/[about] null = bleibt. */
    data class Change(val name: String?, val about: String?, val avatar: Avatar)

    /** Was an den Feldern einer Anfrage nicht stimmt (das Bild selbst prüft erst das Lesen); null = nichts. */
    fun problem(name: String?, avatarUpload: String?, avatarRemove: Boolean): Problem? = when {
        name != null && name.isBlank() -> Problem.NAME_EMPTY
        avatarUpload != null && avatarRemove -> Problem.BAD_REQUEST
        else -> null
    }

    /** Die Änderung einer geprüften Anfrage ([problem] null): Name und Info getrimmt, dazu was mit dem Bild geschieht. */
    fun change(name: String?, about: String?, avatarUpload: String?, avatarRemove: Boolean): Change = Change(
        name = name?.trim(),
        about = about?.trim(),
        avatar = when {
            avatarUpload != null -> Avatar.SET
            avatarRemove -> Avatar.REMOVE
            else -> Avatar.KEEP
        },
    )

    /** Quadrat aus der Mitte eines Bildes ([x], [y] links oben, Kantenlänge [side]). */
    data class Square(val x: Int, val y: Int, val side: Int)

    /** Mittiges Quadrat eines Bildes [width] × [height] – so schneidet das Handy ein nicht quadratisches Profilbild zu. */
    fun centerSquare(width: Int, height: Int): Square {
        val side = minOf(width, height).coerceAtLeast(1)
        return Square(((width - side) / 2).coerceAtLeast(0), ((height - side) / 2).coerceAtLeast(0), side)
    }
}
