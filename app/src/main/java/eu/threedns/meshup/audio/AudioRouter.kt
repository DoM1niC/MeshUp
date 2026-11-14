package eu.threedns.meshup.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.annotation.RequiresApi
import eu.threedns.meshup.R
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AudioRoute { EARPIECE, SPEAKER, BLUETOOTH, WIRED }

data class RouteOption(val route: AudioRoute, val label: String)

/**
 * Wählt das Ausgabegerät für Sprachkommunikation: Hörmuschel, Lautsprecher,
 * Bluetooth-Headset (SCO oder LE Audio) oder Kabel/USB-Headset. Ab Android 12
 * über `setCommunicationDevice`, davor über Lautsprecher-Schalter und SCO.
 *
 * Wird von Anrufen und von der Ohrhörer-Wiedergabe der Sprachnachrichten genutzt.
 */
class AudioRouter(private val context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    private val _available = MutableStateFlow<List<RouteOption>>(emptyList())
    val available: StateFlow<List<RouteOption>> = _available.asStateFlow()

    private val _current = MutableStateFlow(AudioRoute.EARPIECE)
    val current: StateFlow<AudioRoute> = _current.asStateFlow()

    private var active = false
    private var userChoice: AudioRoute? = null
    private var previousMode = AudioManager.MODE_NORMAL

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = onDevicesChanged(added = addedDevices.toList())
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = onDevicesChanged(added = emptyList())
    }

    // Bluetooth-Headsets melden sich in Etappen (erst Medien, dann Telefonie) — kurz nach
    // jeder Änderung noch einmal prüfen, ob die gewünschte Route jetzt verfügbar ist.
    private val recheck = Runnable {
        if (active) {
            refresh()
            apply(chooseRoute())
        }
    }

    /** Ab Android 12: tatsächlich aktives Gerät, z. B. wenn ein Headset die Verbindung verliert. */
    private var communicationListener: Any? = null

    /** Kommunikationsmodus an. [preferred] = gewünschte Startroute, sonst Headset vor Hörmuschel. */
    fun start(preferred: AudioRoute? = null) {
        if (active) return
        active = true
        userChoice = preferred
        previousMode = am.mode
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        am.registerAudioDeviceCallback(deviceCallback, main)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) watchCommunicationDevice()
        refresh()
        apply(chooseRoute())
    }

    fun stop() {
        if (!active) return
        active = false
        main.removeCallbacks(recheck)
        am.unregisterAudioDeviceCallback(deviceCallback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            unwatchCommunicationDevice()
            am.clearCommunicationDevice()
        } else {
            legacyStopSco()
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = false
        }
        am.mode = previousMode
        userChoice = null
    }

    fun select(route: AudioRoute) {
        userChoice = route
        if (active) apply(route)
    }

    /** Ist gerade ein Headset (Kabel oder Bluetooth) angeschlossen? */
    fun headsetConnected(): Boolean = outputs().any { it.type in HEADSET_TYPES || it.type in BLUETOOTH_TYPES }

    private fun onDevicesChanged(added: List<AudioDeviceInfo>) {
        if (!active) return
        refresh()
        // Neu verbundenes Headset übernimmt (wie bei Telefonaten üblich).
        val newHeadset = added.firstOrNull { it.type in BLUETOOTH_TYPES || it.type in HEADSET_TYPES }
        if (newHeadset != null) userChoice = if (newHeadset.type in BLUETOOTH_TYPES) AudioRoute.BLUETOOTH else AudioRoute.WIRED
        apply(chooseRoute())
        main.removeCallbacks(recheck)
        main.postDelayed(recheck, RECHECK_MS)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun watchCommunicationDevice() {
        val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
            if (active) device?.let(::routeOf)?.let { _current.value = it }
        }
        am.addOnCommunicationDeviceChangedListener(context.mainExecutor, listener)
        communicationListener = listener
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun unwatchCommunicationDevice() {
        (communicationListener as? AudioManager.OnCommunicationDeviceChangedListener)?.let {
            am.removeOnCommunicationDeviceChangedListener(it)
        }
        communicationListener = null
    }

    private fun routeOf(device: AudioDeviceInfo): AudioRoute? = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioRoute.EARPIECE
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioRoute.SPEAKER
        in BLUETOOTH_TYPES -> AudioRoute.BLUETOOTH
        in HEADSET_TYPES -> AudioRoute.WIRED
        else -> null
    }

    private fun chooseRoute(): AudioRoute {
        val routes = _available.value.map { it.route }
        userChoice?.let { if (it in routes) return it }
        return when {
            AudioRoute.BLUETOOTH in routes -> AudioRoute.BLUETOOTH
            AudioRoute.WIRED in routes -> AudioRoute.WIRED
            AudioRoute.EARPIECE in routes -> AudioRoute.EARPIECE
            else -> AudioRoute.SPEAKER
        }
    }

    private fun outputs(): List<AudioDeviceInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.availableCommunicationDevices
        } else {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }

    @SuppressLint("NewApi")
    private fun refresh() {
        val devices = outputs()
        val list = mutableListOf<RouteOption>()
        // Vor Android 12 tauchen Hörmuscheln nicht in der Ausgabeliste auf; Telefonie-Hardware ist ein guter Hinweis.
        val hasEarpiece = devices.any { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE } ||
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && context.packageManager.hasSystemFeature("android.hardware.telephony"))
        if (hasEarpiece) list += RouteOption(AudioRoute.EARPIECE, Strings.get(R.string.audio_phone))
        list += RouteOption(AudioRoute.SPEAKER, Strings.get(R.string.audio_speaker))
        devices.firstOrNull { it.type in HEADSET_TYPES }?.let {
            list += RouteOption(AudioRoute.WIRED, it.productName?.toString()?.takeIf { n -> n.isNotBlank() } ?: Strings.get(R.string.audio_headphones))
        }
        devices.firstOrNull { it.type in BLUETOOTH_TYPES }?.let {
            list += RouteOption(AudioRoute.BLUETOOTH, it.productName?.toString()?.takeIf { n -> n.isNotBlank() } ?: "Bluetooth")
        }
        _available.value = list
    }

    private fun apply(route: AudioRoute) {
        val applied = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            applyModern(route)
        } else {
            applyLegacy(route)
            true
        }
        // Nur anzeigen, was wirklich geschaltet ist — sonst stünde „Bluetooth" da, während die Hörmuschel spielt.
        if (applied) _current.value = route
        Log.d(TAG, "Audio über $route" + if (applied) "" else " nicht möglich")
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun applyModern(route: AudioRoute): Boolean {
        val devices = am.availableCommunicationDevices
        val target = when (route) {
            AudioRoute.EARPIECE -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
            AudioRoute.SPEAKER -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            AudioRoute.BLUETOOTH -> devices.firstOrNull { it.type in BLUETOOTH_TYPES }
            AudioRoute.WIRED -> devices.firstOrNull { it.type in HEADSET_TYPES }
        } ?: return false
        // Erneutes Setzen desselben Geräts würde eine laufende SCO-Verbindung neu aufbauen.
        if (am.communicationDevice?.id == target.id) return true
        return am.setCommunicationDevice(target).also { if (!it) Log.w(TAG, "Route $route nicht setzbar") }
    }

    @Suppress("DEPRECATION")
    private fun applyLegacy(route: AudioRoute) {
        when (route) {
            AudioRoute.BLUETOOTH -> {
                am.isSpeakerphoneOn = false
                am.startBluetoothSco()
                am.isBluetoothScoOn = true
            }
            AudioRoute.SPEAKER -> {
                legacyStopSco()
                am.isSpeakerphoneOn = true
            }
            AudioRoute.EARPIECE, AudioRoute.WIRED -> {
                legacyStopSco()
                am.isSpeakerphoneOn = false
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyStopSco() {
        if (am.isBluetoothScoOn) {
            am.isBluetoothScoOn = false
            am.stopBluetoothSco()
        }
    }

    companion object {
        private const val TAG = "AudioRouter"
        private const val RECHECK_MS = 800L

        private val BLUETOOTH_TYPES: Set<Int> = buildSet {
            add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
            add(AudioDeviceInfo.TYPE_HEARING_AID)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(AudioDeviceInfo.TYPE_BLE_HEADSET)
        }

        private val HEADSET_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )
    }
}

/**
 * Schaltet den Bildschirm aus, solange etwas am Näherungssensor ist (Ohr).
 * Android erledigt das selbst über die PROXIMITY_SCREEN_OFF-Wakelock.
 */
class ProximityScreenLock(context: Context) {
    private val lock: PowerManager.WakeLock? = context.getSystemService(PowerManager::class.java)
        ?.takeIf { it.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK) }
        ?.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "meshup:proximity")
        ?.apply { setReferenceCounted(false) }

    /**
     * Ohne Frist: Mit einer Stunde Frist ging der Bildschirm in langen Gesprächen am Ohr wieder an (die Wange legte auf).
     * Freigegeben wird sicher – mit dem Ende des Anrufs bzw. der Wiedergabe; die Sperre schaltet auch nur den Bildschirm
     * aus, solange etwas am Sensor ist.
     */
    @SuppressLint("WakelockTimeout")
    fun acquire() {
        if (lock?.isHeld == false) lock.acquire()
    }

    fun release() {
        if (lock?.isHeld == true) lock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
    }
}
