package eu.threedns.meshup.util

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * Text für die Oberfläche, der erst beim Anzeigen übersetzt wird. Für Zustände, die lange leben
 * (etwa den Verbindungsstatus): so folgen sie einem Sprachwechsel zur Laufzeit.
 */
sealed interface UiText {
    data class Res(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiText
    data class Plain(val text: String) : UiText

    fun resolve(): String = when (this) {
        is Res -> Strings.get(id, *args.toTypedArray())
        is Plain -> text
    }

    companion object {
        fun of(@StringRes id: Int, vararg args: Any): UiText = Res(id, args.toList())
    }
}

@Composable
fun UiText.asString(): String = when (this) {
    is UiText.Res -> stringResource(id, *args.toTypedArray())
    is UiText.Plain -> text
}
