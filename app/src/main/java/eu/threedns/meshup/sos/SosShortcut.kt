package eu.threedns.meshup.sos

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.R
import eu.threedns.meshup.util.Strings

/**
 * „Notruf“ als Verknüpfung am App-Symbol (lange drücken) – so ist der Auslöser ohne Umweg über die
 * Chatliste erreichbar. Dynamisch statt in XML, weil die Test-Instanz eine andere Paket-ID hat.
 */
object SosShortcut {
    private const val ID = "sos"

    /** Beim Start und nach einem Sprachwechsel (die Beschriftung folgt der App-Sprache). */
    fun publish(context: Context) {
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
}
