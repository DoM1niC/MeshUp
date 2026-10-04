package eu.threedns.meshup.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import eu.threedns.meshup.MeshUpApp
import kotlinx.coroutines.launch

/**
 * Nur Debug-Builds: FCM ohne echtes Firebase-Projekt und ohne Play-Dienste nachstellen (Emulator). Stellt
 * dieselben Ereignisse nach wie MeshFcmService – onNewToken und onMessageReceived {t: "wake"}:
 *
 *   R="-n eu.threedns.meshup/.push.FcmDebugReceiver -a eu.threedns.meshup.debug.FCM"
 *   adb shell am broadcast $R --es cmd simulate              FCM gilt als verfügbar (Token zufällig)
 *   adb shell am broadcast $R --es cmd simulate --ez consent true   dazu die Einwilligung (wie der Schalter)
 *   adb shell am broadcast $R --es cmd token --es token <T>   neues Token (Erneuerung durch Google)
 *   adb shell am broadcast $R --es cmd wake                   Weckruf
 *   adb shell am broadcast $R --es cmd off                    Nachstellung beenden
 *   adb shell am broadcast $R --es cmd state                  Stand ins Log (Tag Push)
 *
 * Eine echte FCM-Nachricht hoher Priorität erlaubt Android kurz den Start des Vordergrunddienstes; das
 * stellt vor dem Weckruf `adb shell cmd deviceidle tempwhitelist -d 20000 eu.threedns.meshup` nach.
 */
class FcmDebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as MeshUpApp).container
        val push = container.push
        when (intent.getStringExtra("cmd")) {
            "simulate" -> {
                FcmDebug.setSimulated(context, true)
                Log.i(TAG, "FCM-Nachstellung an")
                if (intent.getBooleanExtra("consent", false)) {
                    container.appScope.launch {
                        container.settings.setFcmEnabled(true)
                        push.sync()
                    }
                } else {
                    push.sync()
                }
            }
            "off" -> {
                FcmDebug.setSimulated(context, false)
                FcmDebug.setToken(context, null)
                Log.i(TAG, "FCM-Nachstellung aus")
                push.sync()
            }
            "token" -> {
                val token = intent.getStringExtra("token") ?: return
                FcmDebug.setToken(context, token)
                push.onFcmToken(token)
            }
            "wake" -> push.onFcmMessage()
            "state" -> {
                val s = container.settings.settings.value
                Log.i(TAG, "Stand: ${push.state.value}, Adresse ${s.pushEndpoint}, im Profil ${s.advertisedPushEndpoint != null}, " +
                    "FCM eingewilligt ${s.fcmEnabled}, gefragt ${s.fcmAsked}, verfügbar ${push.fcmAvailable()}, " +
                    "Internet ${container.internet.online.value}, Engine ${container.engine.running}")
            }
        }
    }

    private companion object {
        const val TAG = "Push"
    }
}
