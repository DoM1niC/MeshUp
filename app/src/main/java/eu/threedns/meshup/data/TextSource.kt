package eu.threedns.meshup.data

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import eu.threedns.meshup.util.Strings

/**
 * Woher übersetzte Texte kommen. In der App aus den Ressourcen ([AppTexts]); Unit-Tests haben
 * keinen Context und geben eine eigene Quelle mit – so bleiben reine Funktionen wie die
 * Timer-Texte, Koordinaten oder Einladungen prüfbar.
 */
interface TextSource {
    fun get(@StringRes id: Int, vararg args: Any): String

    fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String
}

/** Die Texte der App in der aktuellen Sprache (über [Strings]). */
object AppTexts : TextSource {
    override fun get(@StringRes id: Int, vararg args: Any): String = Strings.get(id, *args)

    override fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String = Strings.plural(id, count, *args)
}
