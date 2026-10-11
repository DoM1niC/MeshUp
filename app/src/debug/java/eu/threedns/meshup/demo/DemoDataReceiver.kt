package eu.threedns.meshup.demo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.desktop.LinkedDesktop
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
 *   adb shell am broadcast $D --es cmd desktop-away --ei seen 28  verknüpften Computer nachstellen, der seit 28 min weg
 *                                                              ist und die Push-Adresse nicht kennt (--es wake current:
 *                                                              kennt sie); --es cmd desktop-away-clear entfernt ihn
 *   adb shell am broadcast $D --es cmd format --es lang de      Nachricht mit allen Formaten bei Lena (nach den Demodaten)
 *   adb shell am broadcast $D --es cmd photo --es lang de       ungelesenes Foto mit Bildunterschrift von Lena – die
 *                                                              Benachrichtigung zeigt das Bild (nach den Demodaten);
 *                                                              --es from mama --ei days 30: von Mama, 30 Tage alt
 *   adb shell am broadcast $D --es cmd video-selftest --ei jitter 60   Empfangsweg eines Videoanrufs mit schwankender
 *                                                              Ankunft (VideoSelfTest): wie gleichmäßig die Bilder
 *                                                              erscheinen, steht im Log
 *   adb shell am broadcast $D --es cmd notify-avatars --ei after 6  Nachricht von Mehmet ohne Bild, Reaktion von Jonas;
 *                                                              6 s später kommt Mehmets Bild – die Benachrichtigung
 *                                                              erneuert sich still (--es from lena: mit ihrem Bild;
 *                                                              nach den Demodaten)
 *   adb shell am broadcast $D --es cmd voice --es lang de       Sprachnachrichten in allen Zuständen bei Lena und in den
 *                                                              Wanderfreunden, abspielbar (nach den Demodaten)
 *   adb shell am broadcast $D --es cmd threads --es lang de     Threads in den Wanderfreunden (Zusammenfassung, Thread-
 *                                                              Ansicht, „Threads“; nach den Demodaten)
 *   adb shell am broadcast $D --es cmd stories-light --es lang de  Status auf Hellem (weißes Foto und Video, Textstatus
 *                                                              auf Weiß, Gelb, Hellgrau, eigene mit Aufrufen) – für
 *                                                              den Status-Betrachter (nach den Demodaten)
 *   adb shell am broadcast $D --es cmd netgroup                 Matrix-Gruppe über eine Schein-Bridge (40 von 1234
 *                                                              Mitgliedern, eine Gebannte) – Mitgliederverwaltung ansehen;
 *                                                              --es cmd netgroup-clear entfernt sie samt Schein-Bridge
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
                    "photo" -> demo.photoSample(intent.getStringExtra("lang") ?: "de", intent.getStringExtra("from") ?: "lena", intent.getIntExtra("days", 0))
                    "voice" -> demo.voiceSample(intent.getStringExtra("lang") ?: "de")
                    "threads" -> demo.threadSample(intent.getStringExtra("lang") ?: "de")
                    "video-selftest" -> VideoSelfTest.run(context.applicationContext, intent.getIntExtra("jitter", 60).toLong())
                    "notify-avatars" -> demo.notifyAvatarsSample(intent.getStringExtra("lang") ?: "de", intent.getStringExtra("from") ?: "mehmet", intent.getIntExtra("after", 6).toLong() * 1000)
                    "stories-light" -> demo.lightStories(intent.getStringExtra("lang") ?: "de")
                    "netgroup" -> demo.netGroup()
                    "netgroup-clear" -> demo.clearNetGroup()
                    "desktop-name" -> {
                        // Verknüpfte Computer umbenennen (sonst steht der echte Rechnername im Bildschirmfoto).
                        val store = LinkedDesktopStore(container.settings)
                        val name = intent.getStringExtra("name").orEmpty()
                        store.all().forEach { store.rename(it.key, name) }
                        Log.i(DemoData.TAG, "Computer umbenannt")
                    }
                    "desktop-away" -> {
                        // Test der Wartezeit ohne Weckmöglichkeit (LinkKeepAwake): Adresse ohne Gegenstelle, zuletzt vor
                        // „seen“ Minuten gehört, ohne Push-Adresse – bzw. mit der aktuellen (wake=current).
                        val now = System.currentTimeMillis()
                        val wake = container.settings.settings.value.advertisedPushEndpoint.takeIf { intent.getStringExtra("wake") == "current" }
                        LinkedDesktopStore(container.settings).upsert(
                            LinkedDesktop(
                                key = AWAY_DESKTOP_KEY,
                                name = "Linux · dom1nic.3dns.intern",
                                addresses = listOf("10.0.2.2:47999"),
                                pairedAt = now - 24 * 3600_000L,
                                lastSeen = now - intent.getIntExtra("seen", 28) * 60_000L,
                                wake = wake,
                            ),
                        )
                        Log.i(DemoData.TAG, "Computer nachgestellt (Push-Adresse ${if (wake != null) "bekannt" else "unbekannt"})")
                    }
                    "desktop-away-clear" -> {
                        LinkedDesktopStore(container.settings).remove(AWAY_DESKTOP_KEY)
                        Log.i(DemoData.TAG, "Nachgestellter Computer entfernt")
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

/** Schlüssel des nachgestellten Computers (desktop-away): fest, damit er sich wieder entfernen lässt. */
private val AWAY_DESKTOP_KEY = Crypto.sha256("meshup-demo/desktop-away".toByteArray()).toHex()
