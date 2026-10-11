package eu.threedns.meshup.files

import android.content.Context
import android.net.ConnectivityManager
import eu.threedns.meshup.mesh.protocol.FileOffer

/**
 * Automatisches Laden großer Dateien je Netz, wie bei WhatsApp: Im WLAN lädt die App alles bis zur Größengrenze, über
 * Mobilfunk (getaktetes Netz) nur die Arten aus der Einstellung (Standard: Fotos sowie Sprach- und Videonachrichten). Der
 * Rest wartet auf einen Tipp. Kleine Fotos und Sprachnachrichten kommen ohnehin im Umschlag mit und sind davon nicht betroffen.
 */
object AutoDownload {
    enum class Kind(val key: String) { PHOTO("photo"), AUDIO("audio"), VIDEO("video"), DOCUMENT("document") }

    /** Standard über Mobilfunk. */
    val MOBILE_DEFAULT: Set<String> = setOf(Kind.PHOTO.key, Kind.AUDIO.key)

    /** Art eines Angebots: GIFs und Lottie-Sticker zählen als Foto, Videonotizen als Sprach- bzw. Videonachricht (kurz und persönlich). */
    fun kindOf(mime: String, videoNote: Boolean = false, gif: Boolean = false): Kind = when {
        gif || mime == "image/gif" -> Kind.PHOTO
        // Lottie-Sticker aus Netzen (data.Stickers): klein, gehört zum Chat wie ein Foto.
        mime == "application/x-lottie+json" -> Kind.PHOTO
        videoNote -> Kind.AUDIO
        mime.startsWith("image/") -> Kind.PHOTO
        mime.startsWith("audio/") -> Kind.AUDIO
        mime.startsWith("video/") -> Kind.VIDEO
        else -> Kind.DOCUMENT
    }

    fun kindOf(offer: FileOffer): Kind = kindOf(offer.mime, offer.videoNote, offer.gif)

    /** Darf [kind] jetzt automatisch laden? [mobile] = erlaubte Arten über Mobilfunk. */
    fun allowed(kind: Kind, metered: Boolean, mobile: Set<String>): Boolean = !metered || kind.key in mobile

    /** Ist das aktuelle Netz getaktet (Mobilfunk, Hotspot)? Ohne Auskunft vorsichtshalber ja. */
    fun metered(context: Context): Boolean =
        runCatching { context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered }.getOrNull() ?: true
}
