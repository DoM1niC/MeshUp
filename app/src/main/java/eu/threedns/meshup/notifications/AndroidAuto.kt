package eu.threedns.meshup.notifications

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import eu.threedns.meshup.push.FcmConfig

/**
 * Android Auto: MeshUp meldet sich als Nachrichten-App an (res/xml/automotive_app_desc.xml). Das Auto liest neue Nachrichten aus
 * den Benachrichtigungen vor ([Notifier]: MessagingStyle mit „Antworten“ ohne Oberfläche und „Gelesen“), schickt diktierte
 * Antworten und markiert als gelesen – alles über den NotificationActionReceiver, wie vom Handy aus. MeshUp selbst braucht dafür
 * keine Google-Dienste, Android Auto aber schon: Ohne Google-Play-Dienste gibt es kein Android Auto, und alles bleibt wie gehabt.
 *
 * Android Auto zeigt Nachrichten nur von Apps aus Google Play – MeshUp aus eigener Quelle (Nightly, Update in der App) erst, wenn
 * man in den Entwicklereinstellungen von Android Auto „Unbekannte Quellen“ erlaubt. Eine eigene Oberfläche im Auto (Chatliste,
 * Anrufen) ginge nur mit Installation aus Google Play und ist darum nicht dabei.
 */
object AndroidAuto {
    /** Android Auto (auch ab Android 10 im System, ohne eigenes Symbol). */
    const val PACKAGE = "com.google.android.projection.gearhead"

    /** Google Play – die einzige Quelle, der Android Auto ohne „Unbekannte Quellen“ traut. */
    private const val PLAY_STORE = "com.android.vending"

    /** Eintrag, den Android Auto in die Android-Einstellungen bringt (Verbundene Geräte → Android Auto). */
    private const val SETTINGS_ENTRY = "com.android.settings.action.IA_SETTINGS"

    enum class Status {
        /** Kein Android Auto auf dem Gerät: nichts zu zeigen. */
        ABSENT,

        /** Android Auto ist da, läuft aber ohne Google-Play-Dienste nicht. */
        NO_PLAY_SERVICES,

        /** MeshUp stammt nicht aus Google Play: In Android Auto „Unbekannte Quellen“ erlauben. */
        UNKNOWN_SOURCES,

        /** Aus Google Play: geht ohne Weiteres. */
        READY,
    }

    /** [installer] = Paket, das MeshUp installiert hat (null = unbekannt, etwa von Hand über adb). */
    fun status(autoInstalled: Boolean, playServices: Boolean, installer: String?): Status = when {
        !autoInstalled -> Status.ABSENT
        !playServices -> Status.NO_PLAY_SERVICES
        installer == PLAY_STORE -> Status.READY
        else -> Status.UNKNOWN_SOURCES
    }

    /** Stand auf diesem Gerät. Fragt den PackageManager – nicht im Hauptthread. */
    fun status(context: Context): Status = status(installed(context), FcmConfig.playServicesInstalled(context), installer(context))

    private fun installed(context: Context): Boolean = runCatching {
        context.packageManager.getApplicationInfo(PACKAGE, 0).enabled
    }.getOrDefault(false)

    private fun installer(context: Context): String? = runCatching {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pm.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            pm.getInstallerPackageName(context.packageName)
        }
    }.getOrNull()

    /**
     * Einstellungen von Android Auto (dort zehnmal auf „Version“ tippen …). Ab Android 10 hat es kein eigenes Symbol mehr; seine
     * Einstellungen öffnet dann derselbe Eintrag wie in den Android-Einstellungen (Verbundene Geräte → Android Auto). Ist nur der
     * Platzhalter da, führt der zu Google Play. Geht nichts davon, seine App-Info.
     */
    fun settingsIntent(context: Context): Intent {
        val pm = context.packageManager
        val settings = Intent(SETTINGS_ENTRY).setPackage(PACKAGE)
        val intent = pm.getLaunchIntentForPackage(PACKAGE)
            ?: settings.takeIf { runCatching { pm.resolveActivity(it, 0) }.getOrNull() != null }
            ?: Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", PACKAGE, null))
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
