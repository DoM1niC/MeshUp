package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import eu.threedns.meshup.ui.components.EmoticonTyping

/** Was die Enter-Taste einer Hardware-Tastatur im Eingabefeld tut. */
enum class EnterAction {
    /** Senden bzw. beim Bearbeiten speichern. */
    SEND,

    /** Zeilenumbruch – ihn fügt die App selbst ein (das Textfeld tut es bei Umschalt+Enter nicht). */
    NEW_LINE,

    /** Nicht anfassen: Das Textfeld macht wie bisher selbst den Zeilenumbruch. */
    DEFAULT,
}

/**
 * Enter auf einer Hardware-Tastatur (Bluetooth/USB, Chromebook, Tablet mit Tastatur, `adb shell input keyevent 66`) wie
 * bei WhatsApp. Ohne Compose und ohne Android – prüfbar.
 *
 * - „Enter sendet“ an: Enter sendet, Umschalt+Enter macht einen Zeilenumbruch.
 * - „Enter sendet“ aus: Enter macht wie bisher einen Zeilenumbruch.
 * - Strg+Enter sendet immer (die übliche Senden-Taste, wenn Enter umbricht), Umschalt+Enter bricht immer um.
 * - Mit Alt oder Meta (Windows-/Suchtaste) bleibt alles beim Alten.
 *
 * Bildschirmtastaturen schicken Enter als IME-Aktion (Senden-Taste, `onKeyboardAction`) bzw. als Zeichen, nicht als
 * Tastendruck – an ihnen ändert sich nichts. Auch nicht an der Komposition (Japanisch, Chinesisch, Wortvorschläge): Solange
 * eine Hardware-Eingabemethode komponiert, verbraucht sie Enter selbst (zum Übernehmen); was hier ankommt, gilt der App.
 *
 * Ein verbrauchtes KeyDown schluckt auch sein KeyUp. Gedrückt gehaltenes Enter sendet nur einmal (Wiederholungen werden
 * geschluckt); gedrückt gehaltenes Umschalt+Enter bricht wiederholt um wie eine getippte Taste. Leeres Feld: Enter tut
 * nichts (kein Senden, kein Zeilenumbruch).
 */
class EnterKeyFilter {
    enum class Type { DOWN, UP, OTHER }

    enum class Result {
        /** Nicht verbraucht – das Textfeld behandelt die Taste wie bisher. */
        PASS,

        /** Verbraucht, sonst nichts. */
        SWALLOW,

        /** Verbraucht: senden. */
        SEND,

        /** Verbraucht: Zeilenumbruch einfügen. */
        NEW_LINE,
    }

    /** Ein Enter-KeyDown wurde verbraucht, sein KeyUp steht noch aus. */
    private var held = false

    /**
     * [enter]: Enter oder Enter des Ziffernblocks; [repeat]: Wiederholung eines gehaltenen KeyDown; [enterToSend]: Einstellung
     * „Enter sendet“; [hasText]: im Feld steht mehr als Leerraum.
     */
    fun onKey(
        enter: Boolean,
        type: Type,
        repeat: Boolean = false,
        shift: Boolean = false,
        ctrl: Boolean = false,
        alt: Boolean = false,
        meta: Boolean = false,
        enterToSend: Boolean,
        hasText: Boolean,
    ): Result {
        if (!enter) return Result.PASS
        when (type) {
            Type.OTHER -> return if (held) Result.SWALLOW else Result.PASS
            Type.UP -> {
                val was = held
                held = false
                return if (was) Result.SWALLOW else Result.PASS
            }
            Type.DOWN -> Unit
        }
        return when (action(enterToSend, shift, ctrl, alt, meta)) {
            EnterAction.DEFAULT -> {
                // Etwa mitten im Halten die Umschalttaste losgelassen: das KeyUp gehört dann dem Textfeld.
                held = false
                Result.PASS
            }
            EnterAction.NEW_LINE -> {
                held = true
                Result.NEW_LINE
            }
            EnterAction.SEND -> {
                held = true
                if (repeat || !hasText) Result.SWALLOW else Result.SEND
            }
        }
    }

    companion object {
        /**
         * Darf Enter mit diesem Feldinhalt senden ([onKey] `hasText`)? Im Chat nur mit Text; in Bildunterschriften
         * ([needsText] = false) auch leer – gesendet wird das Foto bzw. die Datei.
         */
        fun canSend(text: CharSequence, needsText: Boolean = true): Boolean = !needsText || text.isNotBlank()

        /** Was ein Enter-KeyDown mit diesen Umschalttasten tut. */
        fun action(enterToSend: Boolean, shift: Boolean, ctrl: Boolean, alt: Boolean = false, meta: Boolean = false): EnterAction = when {
            alt || meta -> EnterAction.DEFAULT
            ctrl && shift -> EnterAction.DEFAULT
            ctrl -> EnterAction.SEND
            shift -> EnterAction.NEW_LINE
            enterToSend -> EnterAction.SEND
            else -> EnterAction.DEFAULT
        }
    }
}

/**
 * Enter einer Hardware-Tastatur für ein Eingabefeld mit [EmoticonTyping], als `Modifier.onPreviewKeyEvent(…)` – so sieht
 * die App die Taste vor dem Textfeld und verhindert den Zeilenumbruch. [enterToSend]: Einstellung „Enter sendet“;
 * [onSend]: senden bzw. beim Bearbeiten speichern – nur mit Text im Feld (die Emoticon-Ersetzung macht [onSend] selbst,
 * wie bei der Senden-Taste). [needsText] = false: Enter sendet auch bei leerem Feld – für Bildunterschriften im
 * Sendedialog, wo das Foto bzw. die Datei gesendet wird und der Text nur dazukommt.
 *
 * Im Einsatz: Eingabefeld des Chats (auch beim Bearbeiten), Bearbeiten einer geplanten Nachricht, Antwort auf einen
 * Status, Antwortfeld der Bildansicht, Bildunterschrift im Sendedialog für Fotos/Videos und für geteilte Dateien.
 */
@Composable
fun rememberEnterKeyHandler(input: EmoticonTyping, enterToSend: Boolean, needsText: Boolean = true, onSend: () -> Unit): (KeyEvent) -> Boolean {
    val filter = remember { EnterKeyFilter() }
    val currentEnterToSend by rememberUpdatedState(enterToSend)
    val currentOnSend by rememberUpdatedState(onSend)
    val currentInput by rememberUpdatedState(input)
    val currentNeedsText by rememberUpdatedState(needsText)
    return remember(filter) {
        { event: KeyEvent ->
            val result = filter.onKey(
                enter = event.key == Key.Enter || event.key == Key.NumPadEnter,
                type = when (event.type) {
                    KeyEventType.KeyDown -> EnterKeyFilter.Type.DOWN
                    KeyEventType.KeyUp -> EnterKeyFilter.Type.UP
                    else -> EnterKeyFilter.Type.OTHER
                },
                repeat = event.nativeKeyEvent.repeatCount > 0,
                shift = event.isShiftPressed,
                ctrl = event.isCtrlPressed,
                alt = event.isAltPressed,
                meta = event.isMetaPressed,
                enterToSend = currentEnterToSend,
                hasText = EnterKeyFilter.canSend(currentInput.state.text, currentNeedsText),
            )
            when (result) {
                EnterKeyFilter.Result.PASS -> false
                EnterKeyFilter.Result.SWALLOW -> true
                EnterKeyFilter.Result.SEND -> {
                    currentOnSend()
                    true
                }
                EnterKeyFilter.Result.NEW_LINE -> {
                    currentInput.insertNewLine()
                    true
                }
            }
        }
    }
}

/** Zeilenumbruch an der Cursorstelle wie getippt (eine Auswahl wird ersetzt). */
fun EmoticonTyping.insertNewLine() = edit {
    val start = selection.min
    replace(start, selection.max, "\n")
    selection = TextRange(start + 1)
}

/**
 * Für einzeilige Suchfelder (Chatliste, „Senden an …“/„Weiterleiten an …“, Suche im Chat): Die Taste der Bildschirmtastatur
 * zeigt die Lupe, Enter bzw. die Lupe schließt die Tastatur – die Treffer stehen beim Tippen schon da, zu senden gibt es
 * nichts. Auf einer Hardware-Tastatur löst Enter im einzeiligen Feld dieselbe Aktion aus; eine Bildschirmtastatur ist dann
 * nicht offen, und es passiert nichts weiter (vorher auch nicht).
 */
val SearchKeyboardOptions = KeyboardOptions(imeAction = ImeAction.Search)

/** Aktion zu [SearchKeyboardOptions]: Tastatur schließen. */
@Composable
fun rememberSearchKeyboardActions(): KeyboardActions {
    val keyboard = LocalSoftwareKeyboardController.current
    return remember(keyboard) { KeyboardActions(onSearch = { keyboard?.hide() }) }
}
