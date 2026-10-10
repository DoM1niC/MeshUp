package eu.threedns.meshup.util

import android.content.Context
import android.os.Build
import eu.threedns.meshup.BuildConfig

/**
 * Was beim Start nur bei einer Änderung neu gesetzt werden muss (Benachrichtigungskanäle, Notruf-Verknüpfung): Jeder Start
 * im Hintergrund (Push, Wecker, Job, Widget) baute sonst alles noch einmal. Der Stand liegt in eigenen SharedPreferences –
 * nie im Backup (shared_prefs ist ausgeschlossen), beim Zurücksetzen der App weg; dann wird eben einmal neu gesetzt.
 */
object StartupStamps {
    private const val PREFS = "startup_stamps"

    /** Stand für [parts]: App-Version, Sprache und Android-Version gehören immer dazu (Texte, Kanal-Eigenschaften). */
    fun stamp(vararg parts: Any?): String =
        (listOf(BuildConfig.VERSION_CODE, Strings.locale.value.toLanguageTag(), Build.VERSION.SDK_INT) + parts).joinToString("|")

    fun changed(context: Context, key: String, stamp: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null) != stamp

    fun remember(context: Context, key: String, stamp: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key, stamp).apply()
    }
}
