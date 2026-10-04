package eu.threedns.meshup.demo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.desktop.LinkedDesktopStore
import kotlinx.coroutines.launch

/**
 * Nur Debug-Builds: Demodaten für Bildschirmfotos per adb anlegen bzw. entfernen (siehe [DemoData]). Wie
 * FcmDebugReceiver nur für die Shell (Berechtigung DUMP):
 *
 *   D="-a eu.threedns.meshup.DEBUG_DEMO -p eu.threedns.meshup"
 *   adb shell am broadcast $D --es lang de                      deutsche Demodaten (Standard)
 *   adb shell am broadcast $D --es lang en --es theme dark      englische, dazu Design dunkel (light, system)
 *   adb shell am broadcast $D --es peer '<meshup://add?…>'      „Jonas“ ist die zweite Instanz (Kontaktkarte aus
 *                                                              ihrem Log oder 64 Hex-Zeichen) – für Anrufe
 *   adb shell am broadcast $D --es cmd theme --es theme light   nur das Design umstellen
 *   adb shell am broadcast $D --es cmd desktop-name --es name "Laptop"   verknüpfte Computer umbenennen
 *   adb shell am broadcast $D --es cmd format --es lang de      Nachricht mit allen Formaten bei Lena (nach den Demodaten)
 *   adb shell am broadcast $D --es cmd clear                    Demodaten entfernen
 *
 * Gleich nach der Installation ist die App „gestoppt“ – dann zusätzlich `-f 0x20` (auch gestoppte Pakete).
 *
 * Fertig, wenn im Log (Tag MeshUpDemo) „Demodaten angelegt“ steht; die Zeile danach nennt die IDs, die man zum
 * Öffnen der Chats braucht (`am start -a eu.threedns.meshup.OPEN_CHAT --es conversation <id>`).
 */
class DemoDataReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as MeshUpApp).container
        val pending = goAsync()
        container.appScope.launch {
            try {
                val demo = DemoData(container)
                val theme = DemoData.themeOf(intent.getStringExtra("theme"))
                when (intent.getStringExtra("cmd") ?: "seed") {
                    "seed" -> {
                        val peer = intent.getStringExtra("peer")?.trim()?.let { p ->
                            if (p.length == 64 && p.all { it in '0'..'9' || it in 'a'..'f' }) p else ContactCard.find(p)?.key
                        }
                        demo.seed(intent.getStringExtra("lang") ?: "de", peer, theme)
                    }
                    "theme" -> theme?.let { container.settings.setTheme(it) }
                    "format" -> demo.formatSample(intent.getStringExtra("lang") ?: "de")
                    "desktop-name" -> {
                        // Verknüpfte Computer umbenennen (sonst steht der echte Rechnername im Bildschirmfoto).
                        val store = LinkedDesktopStore(container.settings)
                        val name = intent.getStringExtra("name").orEmpty()
                        store.all().forEach { store.rename(it.key, name) }
                        Log.i(DemoData.TAG, "Computer umbenannt")
                    }
                    "clear" -> {
                        demo.clear(intent.getStringExtra("peer")?.trim()?.let { p -> ContactCard.find(p)?.key ?: p.takeIf { it.length == 64 } })
                        Log.i(DemoData.TAG, "Demodaten entfernt")
                    }
                    else -> Log.w(DemoData.TAG, "Unbekannter Befehl")
                }
            } catch (e: Exception) {
                Log.e(DemoData.TAG, "Demodaten fehlgeschlagen", e)
            } finally {
                pending.finish()
            }
        }
    }
}
