package eu.threedns.meshup.mesh

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.push.PushManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Akku-Optimierung auf Android: ausgenommen oder nicht, die direkte Anfrage ([request]) und das Nachfragen beim
 * Öffnen der App, wenn die Ausnahme wieder weg ist (Regeln in [BatteryPolicy], Dialog in ui/settings/BatteryPromptDialog.kt).
 * Eine Änderung meldet Android nicht – gelesen wird beim Zurückkehren in die App und regelmäßig, solange der Prozess läuft.
 */
class BatteryOptimization(
    private val app: Application,
    private val settings: SettingsRepository,
    private val push: PushManager,
    private val scope: CoroutineScope,
) {
    private val power = app.getSystemService(PowerManager::class.java)

    private val _exempt = MutableStateFlow(current())

    /** Von der Akku-Optimierung ausgenommen? (Dienst-Benachrichtigung, Einstellungen) */
    val exempt: StateFlow<Boolean> = _exempt.asStateFlow()

    private val _ask = MutableStateFlow<BatteryPolicy.PushOffer?>(null)

    /** Offene Nachfrage samt Angebot für „Stattdessen Push nutzen“; null = keine. */
    val ask: StateFlow<BatteryPolicy.PushOffer?> = _ask.asStateFlow()

    private val lock = Mutex()

    private fun current(): Boolean = runCatching { power?.isIgnoringBatteryOptimizations(app.packageName) }.getOrNull() ?: true

    /** Neu lesen. */
    fun refresh(): Boolean = current().also { _exempt.value = it }

    /** Die App ist (wieder) sichtbar: neu lesen und – nach einem Wechsel zu „optimiert“ – nachfragen. */
    fun onAppVisible() {
        val exempt = refresh()
        scope.launch {
            lock.withLock {
                val s = settings.settings.value
                val offer = BatteryPolicy.pushOffer(push.distributors().isNotEmpty(), push.fcmAvailable(), s.fcmEnabled)
                val memory = settings.batteryMemory()
                val result = BatteryPolicy.check(memory, exempt, s.onboarded, s.runInBackground, offer, System.currentTimeMillis())
                if (result.memory != memory) settings.setBatteryMemory(result.memory)
                if (result.ask != null && _ask.value == null) Log.i(TAG, "Akku-Optimierung wieder an – frage nach")
                _ask.value = result.ask
            }
        }
    }

    /** Antwort im Dialog; „Stattdessen Push nutzen“ schaltet Push ein (über Google: mit Einwilligung) und den Dauer-Dienst aus. */
    fun answer(answer: BatteryPolicy.Answer, offer: BatteryPolicy.PushOffer) {
        _ask.value = null
        scope.launch {
            lock.withLock { settings.setBatteryMemory(BatteryPolicy.answer(settings.batteryMemory(), answer, System.currentTimeMillis())) }
            if (answer != BatteryPolicy.Answer.USE_PUSH) return@launch
            if (offer == BatteryPolicy.PushOffer.GOOGLE) settings.setFcmEnabled(true)
            settings.setPushEnabled(true)
            settings.setRunInBackground(false)
            Log.i(TAG, "Statt Dauer-Dienst: Push")
        }
    }

    companion object {
        private const val TAG = "MeshUp"

        /**
         * Android fragt direkt „Akku-Optimierung für MeshUp ignorieren?“ – ein Tippen auf „Zulassen“. Ohne den Dialog
         * (manche ROMs) die Liste aller Apps. Ohne Bestätigung des Nutzers geht es nicht (nur System-Apps).
         */
        fun request(context: Context) {
            val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
            val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            if (context !is android.app.Activity) {
                direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                list.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(direct) }
                .recoverCatching {
                    Log.w(TAG, "Dialog zur Akku-Optimierung fehlt (${it.message}) – öffne die Liste")
                    context.startActivity(list)
                }
                .onFailure { Log.w(TAG, "Einstellungen zur Akku-Optimierung nicht verfügbar", it) }
        }
    }
}
