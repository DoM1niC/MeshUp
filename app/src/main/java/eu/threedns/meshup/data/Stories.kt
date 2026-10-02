package eu.threedns.meshup.data

/** Status (Stories) wie bei WhatsApp: Fotos, Videos oder Text, 24 Stunden sichtbar. */
object Stories {
    const val TTL_MS = 24 * 60 * 60_000L
    const val MAX_TEXT = 700
    /** Längere Videos werden auf den Anfang gekürzt. */
    const val MAX_VIDEO_MS = 30_000L
    /** Anzeigedauer von Fotos und Textstatus im Betrachter. */
    const val IMAGE_SHOW_MS = 6_000L

    /** Hintergründe für Textstatus. */
    val BACKGROUNDS = listOf(
        0xFF0078D4, 0xFF7B47B8, 0xFF1F7A72, 0xFFB23A6B, 0xFFE65100,
        0xFF2E7D4F, 0xFF37474F, 0xFFC2185B, 0xFF5C6BC0, 0xFF8D6E63,
    ).map { it.toInt() }

    /** Schriften für Textstatus: normal, Serifen, fett. */
    const val FONTS = 3

    /** Envelope-Kennung: Status-Umschläge wecken niemanden per Push. */
    fun envelopeTag(storyId: String) = "story:$storyId"
}
