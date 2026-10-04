package eu.threedns.meshup.ui.components

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * Vorhandener Text zum Bearbeiten (Gruppe, Broadcast-Liste, Kontakt oder Gerät umbenennen, Profilname und Info-Text):
 * Cursor am Ende, zum Weiterschreiben wie bei WhatsApp. Ein Textfeld mit bloßem String setzt ihn an den Anfang – wer
 * etwas anhängen wollte, schrieb dann davor.
 */
fun prefilled(text: String): TextFieldValue = TextFieldValue(text, TextRange(text.length))

/**
 * Höchstens [max] Zeichen, zu viel wird hinten abgeschnitten – ohne ein Emoji (Ersatzpaar) zu zerschneiden. Auswahl
 * und Komposition bleiben im Text; passt alles, kommt dasselbe Objekt zurück.
 */
fun TextFieldValue.limitTo(max: Int): TextFieldValue {
    if (text.length <= max) return this
    var end = max.coerceAtLeast(0)
    if (end > 0 && Character.isHighSurrogate(text[end - 1])) end--
    // TextFieldValue hält Auswahl und Komposition selbst im kürzeren Text.
    return TextFieldValue(text.substring(0, end), selection, composition)
}
