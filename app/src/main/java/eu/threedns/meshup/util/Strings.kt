package eu.threedns.meshup.util

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/**
 * Übersetzte Texte außerhalb von Compose (Repository, Benachrichtigungen, Dienste). In
 * Composables stattdessen stringResource()/pluralStringResource() verwenden.
 * Sprache: die des Systems bzw. die für MeshUp gewählte; Englisch als Rückfall.
 */
object Strings {
    private lateinit var context: Context

    fun init(context: Context) {
        this.context = context.applicationContext
    }

    fun get(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)

    fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String =
        context.resources.getQuantityString(id, count, *args)
}
