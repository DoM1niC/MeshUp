package eu.threedns.meshup.demo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.data.MyProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Nur Debug-Builds: Gruppen-Abläufe per adb nachstellen (mehrere Instanzen auf einem Emulator), Ausgabe im Log (Tag
 * MeshUpTest). Wie [DemoDataReceiver] nur für die Shell (Berechtigung DUMP):
 *
 *   T="-a eu.threedns.meshup.DEBUG_GROUP -p <paket> -f 0x20"
 *   am broadcast $T --es cmd setup --es name Anna         Profilname, Einrichtung fertig, eigener Schlüssel ins Log
 *   am broadcast $T --es cmd contact --es key <hex> --es name Ben
 *   am broadcast $T --es cmd group --es name Test --es members <hex>,<hex>
 *   am broadcast $T --es cmd add --es chat <id> --es members <hex>
 *   am broadcast $T --es cmd invite --es chat <id>         Einladungslink ins Log
 *   am broadcast $T --es cmd join --es link '<meshup://…>' --es name Cara [--ez anonymous true]
 *   am broadcast $T --es cmd send --es chat <id> --es text Hallo
 *   am broadcast $T --es cmd relay --ez on false           keine fremden Umschläge mitnehmen (Reihenfolge erzwingen)
 *   am broadcast $T --es cmd net --ez lan false --ez bluetooth false --es nodes 10.0.2.2:47596
 *                                                          Test-Netz: WLAN-Suche/Bluetooth aus, nur diese Mesh-Nodes
 *                                                          (z. B. ein lokaler relay/ statt mesh-node1.3xd.eu; "" = keine)
 *   am broadcast $T --es cmd mute --es chat <id> [--ez on false]   Chat stumm schalten (Erwähnungen melden sich trotzdem)
 *   am broadcast $T --es cmd dump --es chat <id>           Mitglieder und Nachrichten (mit Häkchen-Status und Erwähnungen) ins Log
 *
 * Über `adb shell` laufen die Argumente durch die Shell des Geräts: Links (mit &) und Texte mit Leerzeichen in einfache
 * Anführungszeichen setzen. Gestoppte Instanzen (`am force-stop`) startet `-f 0x20` wieder – zum Beobachten einer
 * Instanz, die offline bleiben soll, nur sie selbst ansprechen. Damit fremde Geräte (andere Emulatoren über WLAN und
 * Bluetooth, Mesh-Node) nichts weiterreichen: Bluetooth aus, ausgehenden Verkehr der drei UIDs auf 10.0.2.16 begrenzen.
 */
class GroupTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = (context.applicationContext as MeshUpApp).container
        val pending = goAsync()
        c.appScope.launch {
            try {
                val chat = intent.getStringExtra("chat").orEmpty()
                val members = intent.getStringExtra("members").orEmpty().split(',').map { it.trim() }.filter { it.length == 64 }
                when (intent.getStringExtra("cmd")) {
                    "setup" -> {
                        val name = intent.getStringExtra("name") ?: "Test"
                        c.settings.updateProfile(MyProfile(name = name))
                        c.settings.setOnboarded()
                        Log.i(TAG, "key=${c.myKey} name=$name")
                    }
                    "contact" -> {
                        val key = intent.getStringExtra("key").orEmpty()
                        c.repository.addContact(key, intent.getStringExtra("name") ?: "", verified = true)
                        Log.i(TAG, "Kontakt ${key.take(8)} angelegt")
                    }
                    "group" -> {
                        val id = c.repository.createGroup(intent.getStringExtra("name") ?: "Gruppe", members)
                        Log.i(TAG, "group=$id")
                    }
                    "add" -> {
                        c.repository.addMembers(chat, members)
                        Log.i(TAG, "Mitglieder hinzugefügt: ${members.joinToString { it.take(8) }}")
                    }
                    "relay" -> {
                        // Weiterreichen für andere an/aus – so nimmt dieses Gerät keine fremden Umschläge mit.
                        c.settings.setRelayEnabled(intent.getBooleanExtra("on", true))
                        Log.i(TAG, "relay=${intent.getBooleanExtra("on", true)}")
                    }
                    "net" -> {
                        // Test-Instanzen vom echten Netz fernhalten: Suche im WLAN, Bluetooth und Mesh-Nodes einzeln.
                        if (intent.hasExtra("lan")) c.settings.setLanEnabled(intent.getBooleanExtra("lan", true))
                        if (intent.hasExtra("bluetooth")) c.settings.setBluetoothEnabled(intent.getBooleanExtra("bluetooth", true))
                        intent.getStringExtra("nodes")?.let { list ->
                            val wanted = list.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                            val current = c.settings.settings.value.meshNodes
                            (current - wanted).forEach { c.settings.removeMeshNode(it) }
                            (wanted - current).forEach { c.settings.addMeshNode(it) }
                            c.settings.setMeshNodesEnabled(wanted.isNotEmpty())
                        }
                        val now = c.settings.settings.first { true }
                        Log.i(TAG, "net lan=${now.lanEnabled} bluetooth=${now.bluetoothEnabled} nodes=${now.meshNodes.takeIf { now.meshNodesEnabled }}")
                    }
                    "invite" ->Log.i(TAG, "invite=${c.repository.invite(chat)?.toUri()}")
                    "mute" -> {
                        c.repository.setMuted(chat, intent.getBooleanExtra("on", true))
                        Log.i(TAG, "muted=${c.db.conversations().get(chat)?.muted}")
                    }
                    "join" -> {
                        val invite = GroupInvite.parse(intent.getStringExtra("link").orEmpty()) ?: error("Link ungültig")
                        val id = c.repository.joinGroup(invite, intent.getStringExtra("name") ?: "", intent.getBooleanExtra("anonymous", false))
                        Log.i(TAG, "joined=$id")
                    }
                    "send" -> {
                        val id = c.repository.sendText(chat, intent.getStringExtra("text") ?: "Hallo")
                        Log.i(TAG, "sent=$id")
                    }
                    "dump" -> {
                        val conv = c.db.conversations().get(chat)
                        Log.i(TAG, "conv=${conv?.id} title=${conv?.title} version=${conv?.groupVersion} active=${conv?.active} self=${conv?.selfKey?.take(8)}")
                        c.db.groups().members(chat).forEach { Log.i(TAG, "member ${it.memberKey.take(8)} '${it.name}' admin=${it.admin} anon=${it.anonymous}") }
                        c.repository.messages(chat, 50).first().reversed().map { it.message }.forEach {
                            Log.i(TAG, "msg ${it.id.take(8)} from=${it.senderKey.take(8)} out=${it.outgoing} read=${it.read} status=${it.status} kind=${it.kind} '${it.text}' mentions=${it.mentions} me=${it.mentionsMe}")
                        }
                    }
                    else -> Log.w(TAG, "Unbekannter Befehl")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Befehl fehlgeschlagen", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val TAG = "MeshUpTest"
    }
}
