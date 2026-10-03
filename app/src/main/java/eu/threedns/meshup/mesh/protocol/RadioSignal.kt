package eu.threedns.meshup.mesh.protocol

import kotlinx.serialization.Serializable

/**
 * Funkgerät (Push-to-Talk), nur über direkte Verbindungen (FrameType.RADIO_SIGNAL, mit Vorrang wie
 * Anruf-Signale). Wer spricht, schickt [TALK] an alle erreichbaren Mitglieder des Chats, danach den
 * Ton (FrameType.RADIO_AUDIO, Vorrang wie Anrufton) und beim Loslassen [END]. Halbduplex: Wer
 * zuerst drückt, hat den Kanal; drücken zwei gleichzeitig, gewinnt bei allen derselbe (siehe
 * radio.RadioChannel). Nach dem Loslassen kommt die Aufnahme als Sprachnachricht mit Funk-Kennzeichen
 * ([Payload.Message.radio]) an alle Mitglieder – wer live zugehört hat, bekommt sie still als gehört.
 *
 * Ältere Versionen kennen die Frame-Typen nicht und ignorieren sie; sie bekommen den Funkspruch nur
 * als Sprachnachricht. Neue Felder brauchen einen Standardwert.
 */
@Serializable
data class RadioSignal(
    /** Der Funkspruch, zufällig (16 Hex-Zeichen = 8 Byte); steht auch vor jedem Tonpaket. */
    val txId: String,
    val type: Int,
    /** Gruppe; null = Einzelchat mit dem Absender. */
    val groupId: String? = null,
    /** TALK: Zeitpunkt des Drückens (Uhr des Absenders) – entscheidet, wer bei gleichzeitigem Drücken spricht. */
    val startedAt: Long = 0,
    /** TALK: ID der Sprachnachricht, die nach dem Loslassen mit der Aufnahme kommt. */
    val messageId: String? = null,
    /** END: Länge in ms; 0 = verworfen (zu kurz oder Kanal verloren) – dann kommt keine Sprachnachricht. */
    val durationMs: Int = 0,
) {
    companion object {
        /** Ich spreche: Kanal belegt (auch erneut, etwa an ein Gerät, das sich gerade verbunden hat). */
        const val TALK = 1

        /** Losgelassen bzw. abgebrochen: Kanal frei. */
        const val END = 2
    }
}
