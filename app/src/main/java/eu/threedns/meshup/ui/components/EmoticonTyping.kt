package eu.threedns.meshup.ui.components

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import eu.threedns.meshup.util.Emoticons

/**
 * Emoticons beim Tippen zu Emojis ([Emoticons]) für ein Eingabefeld mit [TextFieldValue] – Eingabefeld des Chats
 * (auch beim Bearbeiten), Antwort auf einen Status, Text-Status. Merkt sich, was stehen bleibt (zurückgeholt per
 * Rücktaste, eingefügt, von außen gesetzt) und was die Rücktaste gleich nach dem Ersetzen zurückholt.
 *
 * Ein Objekt je Feld (`remember { EmoticonTyping(text) }`); [initial] ist der Text, mit dem das Feld beginnt.
 */
class EmoticonTyping(initial: String = "") {
    private var memo = Emoticons.fresh(initial)

    /**
     * Das Feld meldet [new] (getippt, Emoji-Fach, Formatmenü) – vorher stand [old] darin. Ergebnis fürs Feld: [new]
     * selbst oder mit ersetztem bzw. zurückgeholtem Emoticon (Cursor mitgeschoben). Aus ([enabled] = false) bleibt alles,
     * wie getippt – auch später beim Senden.
     */
    fun change(old: TextFieldValue, new: TextFieldValue, enabled: Boolean): TextFieldValue {
        val step = Emoticons.edit(old.value(), new.value(), memo, other = !enabled)
        memo = step.memo
        val v = step.value
        return if (v.text == new.text) new else TextFieldValue(v.text, TextRange(v.selectionStart, v.selectionEnd))
    }

    /** Text von außen gesetzt (Entwurf, Bearbeiten, Geteiltes, nach dem Senden geleert): Emoticons darin bleiben. */
    fun reset(text: String) {
        memo = Emoticons.fresh(text)
    }

    /** Vor dem Senden: getippte Emoticons, die noch dastehen (etwa am Textende), ersetzen. */
    fun finish(value: TextFieldValue, enabled: Boolean): TextFieldValue {
        if (!enabled) return value
        val step = Emoticons.finish(value.value(), memo)
        memo = step.memo
        val v = step.value
        return if (v.text == value.text) value else TextFieldValue(v.text, TextRange(v.selectionStart, v.selectionEnd))
    }

    private fun TextFieldValue.value() = Emoticons.Value(text, selection.start, selection.end)
}
