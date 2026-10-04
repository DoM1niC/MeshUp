package eu.threedns.meshup.files

/**
 * Breite und Höhe im Datei-Angebot (FileOffer.width/height) – rein, damit prüfbar. Daraus bauen Empfänger die Blase,
 * das Gateway gibt sie bei Netz-Chats als `w`/`h` an die Bridge, und WhatsApp nennt sie als Bildgröße.
 *
 * Früher standen bei Fotos als Datei (Qualität „Original“, „Als Dokument“) die Maße des Vorschaubilds darin: ein
 * Foto mit 640×420 kam bei WhatsApp mit 480×315 an (Seitenverhältnis richtig, Größe falsch). Jetzt zählen die echten
 * Maße – Videos nach dem Video, Fotos nach ihrem Kopf, sonst (Musik-Cover, nicht lesbar) das Vorschaubild.
 */
object OfferSize {
    /**
     * [video]: Maße des Videos; [image]: echte Maße des Fotos wie angezeigt (MediaCompressor.imageSize); [thumb]: Maße
     * des Vorschaubilds. Fehlendes bzw. 0 zählt nicht; ganz ohne Maße 0 × 0 (wie bisher: Blase im Standardformat).
     */
    fun of(video: Pair<Int, Int>?, image: Pair<Int, Int>?, thumb: Pair<Int, Int>?): Pair<Int, Int> {
        valid(video)?.let { return it }
        val preview = valid(thumb)
        valid(image)?.let { (w, h) ->
            // Hoch- bzw. Querformat wie das Vorschaubild – das ist sicher richtig gedreht dekodiert (OrientedImages). Läse
            // ein Gerät die Drehung nur beim Dekodieren, nicht im Kopf, stünden die Seiten sonst vertauscht im Angebot.
            if (preview != null && w != h && preview.first != preview.second && (w > h) != (preview.first > preview.second)) return h to w
            return w to h
        }
        return preview ?: (0 to 0)
    }

    private fun valid(size: Pair<Int, Int>?): Pair<Int, Int>? = size?.takeIf { it.first > 0 && it.second > 0 }
}
