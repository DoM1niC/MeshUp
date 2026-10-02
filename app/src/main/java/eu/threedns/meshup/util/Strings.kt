package eu.threedns.meshup.util

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Übersetzte Texte außerhalb von Compose (Repository, Benachrichtigungen, Dienste). In
 * Composables stattdessen stringResource()/pluralStringResource() verwenden.
 * Sprache: die des Systems bzw. die für MeshUp gewählte; Englisch als Rückfall.
 */
object Strings {
    private lateinit var context: Context
    private val _locale = MutableStateFlow(Locale.getDefault())

    /** Aktuelle Sprache. Ändert sie sich zur Laufzeit, bilden ViewModels ihre Texte damit neu. */
    val locale: StateFlow<Locale> = _locale.asStateFlow()

    fun init(context: Context) {
        this.context = context.applicationContext
        onConfigurationChanged()
    }

    /** Aus Application.onConfigurationChanged: die Sprache kann sich geändert haben. */
    fun onConfigurationChanged() {
        _locale.value = context.resources.configuration.locales[0]
    }

    fun get(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)

    fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String =
        context.resources.getQuantityString(id, count, *args)
}
