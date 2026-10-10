package eu.threedns.meshup.sos

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.R
import eu.threedns.meshup.util.StartupStamps
import eu.threedns.meshup.util.Strings

/**
 * „Notruf“ als Verknüpfung am App-Symbol (lange drücken) – so ist der Auslöser ohne Umweg über die
 * Chatliste erreichbar. Dynamisch statt in XML, weil die Test-Instanz eine andere Paket-ID hat.
 */
object SosShortcut {
    private const val ID = "sos"
    private const val STAMP = "sos_shortcut"

    /**
     * Beim Start und wenn die Notruf-Funktion an- oder ausgeschaltet wird: nur bei einer Änderung (Schalter, Sprache,
     * App-Version) – jeder Start im Hintergrund setzte sonst die Verknüpfung neu ([StartupStamps]).
     */
    fun sync(context: Context, enabled: Boolean) {
        val stamp = StartupStamps.stamp(enabled)
        if (!StartupStamps.changed(context, STAMP, stamp)) return
        update(context, enabled)
    }

    /**
     * Sofort setzen bzw. entfernen – etwa nach einem Sprachwechsel (die Beschriftung folgt der App-Sprache): nur mit
     * eingeschalteter Funktion am App-Symbol.
     */
    fun update(context: Context, enabled: Boolean) {
        val done = if (!enabled) {
            runCatching { ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(ID)) }
        } else {
            runCatching {
                val shortcut = ShortcutInfoCompat.Builder(context, ID)
                    .setShortLabel(Strings.get(R.string.sos_title))
                    .setLongLabel(Strings.get(R.string.sos_open))
                    .setIcon(IconCompat.createWithResource(context, R.drawable.ic_sos))
                    .setIntent(Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_SOS))
                    .build()
                ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
            }.onFailure { Log.w("Sos", "Verknüpfung für den Notruf", it) }
        }
        // Erst nach Erfolg merken – sonst versucht es der nächste Start noch einmal.
        if (done.isSuccess) StartupStamps.remember(context, STAMP, StartupStamps.stamp(enabled))
    }
}
