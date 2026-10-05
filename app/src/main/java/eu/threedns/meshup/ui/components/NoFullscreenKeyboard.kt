package eu.threedns.meshup.ui.components

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

/** Tastatur-Flags als reine Logik (testbar). */
object KeyboardFlags {
    /**
     * Keine bildschirmfüllende Eingabe im Querformat: IME_FLAG_NO_FULLSCREEN (setzt Compose ohnehin für jedes
     * Feld) und zusätzlich IME_FLAG_NO_EXTRACT_UI – für Tastaturen, die sich trotzdem selbst für den Vollbild-Modus
     * entscheiden. Sonst verdeckte deren „Extract“-Ansicht den ganzen Chat; wie bei WhatsApp bleibt er sichtbar.
     */
    fun noExtract(imeOptions: Int): Int =
        imeOptions or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
}

/**
 * Alle Eingabefelder in [content] ohne die bildschirmfüllende Eingabe der Tastatur im Querformat ([KeyboardFlags]).
 * Compose kennt dafür kein Feld in KeyboardOptions; der vorgesehene Weg ist, den Start der Tastatur abzufangen und
 * die EditorInfo zu ergänzen. Gilt auch in Dialogen (die Composition-Locals reichen dorthin). Einmal ganz oben einbinden.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun NoFullscreenKeyboard(content: @Composable () -> Unit) {
    InterceptPlatformTextInput(
        interceptor = { request, nextHandler -> nextHandler.startInputMethod(NoExtractRequest(request)) },
        content = content,
    )
}

private class NoExtractRequest(private val original: PlatformTextInputMethodRequest) : PlatformTextInputMethodRequest {
    override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
        val connection = original.createInputConnection(outAttributes)
        outAttributes.imeOptions = KeyboardFlags.noExtract(outAttributes.imeOptions)
        return connection
    }
}
