package eu.threedns.meshup.mesh.transport

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.LinkHost
import eu.threedns.meshup.mesh.Transport
import eu.threedns.meshup.mesh.TransportFix
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.TransportState
import eu.threedns.meshup.mesh.link.DuplexStream
import eu.threedns.meshup.util.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class BluetoothStream(private val socket: BluetoothSocket) : DuplexStream {
    override val input: InputStream = socket.inputStream
    override val output: OutputStream = socket.outputStream

    @SuppressLint("MissingPermission")
    override val description: String = "BLE ${socket.remoteDevice?.address ?: "?"}"

    override fun close() = socket.close()
}

/**
 * Bluetooth-LE-Transport ohne Kopplung:
 *  - Erkennung per BLE-Advertising: Service-UUID in der Werbung, Kurz-ID (8 Byte)
 *    und L2CAP-PSM (2 Byte) als Service-Daten in der Scan-Antwort.
 *  - Daten über einen unsicheren L2CAP-Kanal (LE Credit Based, ab Android 10).
 *    Die Verschlüsselung kommt ohnehin von Noise.
 *
 * Akku: Nur mit offener App (und eingeschaltetem Bildschirm) werben und suchen wir im Modus BALANCED; im Hintergrund bzw.
 * bei ausgeschaltetem Bildschirm LOW_POWER, die Suchergebnisse bündelt dann der Bluetooth-Chip ([REPORT_DELAY_MS]), wo er
 * das kann. Sind alle gefundenen Geräte verbunden, ruht die Suche im Hintergrund und sieht nur ab und zu nach neuen
 * ([ScanPause]). Angewählt wird nach Fristen statt im festen Takt. Gestartet und gestoppt wird auf einem eigenen Thread –
 * L2CAP-Server, Werbung und Suche sind Binder-Aufrufe, die den Hauptthread nicht aufhalten sollen.
 */
@SuppressLint("MissingPermission")
class BleTransport(
    private val context: Context,
    private val host: LinkHost,
) : Transport {
    override val kind = TransportKind.BLUETOOTH

    private val _state = MutableStateFlow<TransportState>(TransportState.Off)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private val manager: BluetoothManager? = context.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? get() = manager?.adapter
    private val power: PowerManager? = context.getSystemService(PowerManager::class.java)

    /** Start, Stopp und Moduswechsel nacheinander, abseits des Hauptthreads. */
    private val control = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    @Volatile
    private var enabled = false
    private var scope: CoroutineScope? = null
    private var server: BluetoothServerSocket? = null
    private var psm = 0

    @Volatile
    private var advertising = false

    @Volatile
    private var scanning = false

    /** Modus, mit dem Werbung bzw. Suche gerade laufen (true = LOW_POWER). */
    private var advertisedLowPower: Boolean? = null
    private var scannedLowPower: Boolean? = null
    private var receiverRegistered = false
    private val connectLock = Mutex()
    private val wakeup = Wakeup()
    private val schedule = ConnectSchedule(BASE_BACKOFF_MS, MAX_BACKOFF_MS, YIELD_MS)
    private val scanPause = ScanPause(LOOK_INTERVAL_MS, LOOK_MS)

    /** App sichtbar (Prozess-Lebenszyklus). */
    @Volatile
    private var appVisible = false

    private class Endpoint(val shortId: String, @Volatile var device: BluetoothDevice, @Volatile var psm: Int) {
        val firstSeen = SystemClock.elapsedRealtime()
        @Volatile var lastSeen = SystemClock.elapsedRealtime()
        @Volatile var lastAttempt = 0L
        @Volatile var failures = 0
    }

    private val endpoints = ConcurrentHashMap<String, Endpoint>()

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> control.launch { if (enabled) startInternal() }
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> control.launch {
                    stopInternal()
                    if (enabled) _state.value = TransportState.Unavailable(UiText.of(R.string.mesh_ble_off), TransportFix.ENABLE_BLUETOOTH)
                }
            }
        }
    }

    /** Bildschirm an/aus: Modus von Werbung und Suche anpassen. */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) = onPowerModeChanged()
    }

    init {
        // App sichtbar oder nicht: BALANCED bzw. LOW_POWER. Der Beobachter muss auf dem Hauptthread angemeldet werden.
        Handler(Looper.getMainLooper()).post {
            val lifecycle = ProcessLifecycleOwner.get().lifecycle
            appVisible = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    appVisible = true
                    onPowerModeChanged()
                }

                override fun onStop(owner: LifecycleOwner) {
                    appVisible = false
                    onPowerModeChanged()
                }
            })
        }
    }

    /** Im Hintergrund oder bei ausgeschaltetem Bildschirm: sparsam werben und suchen. */
    private fun lowPower(): Boolean = !appVisible || power?.isInteractive == false

    private fun onPowerModeChanged() {
        if (!enabled) return
        control.launch { applyPowerMode() }
        wakeup.poke()
    }

    override fun start() {
        enabled = true
        control.launch {
            if (!enabled) return@launch
            if (!receiverRegistered) {
                ContextCompat.registerReceiver(context, stateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
                val screen = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                }
                ContextCompat.registerReceiver(context, screenReceiver, screen, ContextCompat.RECEIVER_NOT_EXPORTED)
                receiverRegistered = true
            }
            startInternal()
        }
    }

    override fun stop() {
        enabled = false
        _state.value = TransportState.Off
        // Immer ausführen: Ein gleich folgendes start() (Neustart nach geänderter Berechtigung) läuft danach auf demselben Thread.
        control.launch {
            if (receiverRegistered) {
                runCatching { context.unregisterReceiver(stateReceiver) }
                runCatching { context.unregisterReceiver(screenReceiver) }
                receiverRegistered = false
            }
            stopInternal()
            _state.value = TransportState.Off
        }
    }

    @Synchronized
    private fun startInternal() {
        if (scope != null || !enabled) return
        if (!hasPermissions(context)) {
            _state.value = TransportState.Unavailable(UiText.of(R.string.mesh_permission_missing), TransportFix.GRANT_PERMISSION)
            return
        }
        val adapter = adapter
        if (adapter == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            _state.value = TransportState.Unavailable(UiText.of(R.string.mesh_ble_unsupported))
            return
        }
        if (!adapter.isEnabled) {
            _state.value = TransportState.Unavailable(UiText.of(R.string.mesh_ble_off), TransportFix.ENABLE_BLUETOOTH)
            return
        }
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc
        _state.value = TransportState.Starting
        val ss = try {
            adapter.listenUsingInsecureL2capChannel()
        } catch (e: Exception) {
            Log.e(TAG, "L2CAP-Server", e)
            _state.value = TransportState.Unavailable(UiText.of(R.string.mesh_ble_l2cap_unavailable))
            scope = null
            sc.cancel()
            return
        }
        server = ss
        psm = ss.psm
        Log.i(TAG, "L2CAP-Server auf PSM $psm")
        sc.launch { acceptLoop(ss) }
        val low = lowPower()
        startAdvertising(adapter, psm, low)
        startScan(adapter, low)
        sc.launch { connectLoop() }
        // Abgerissene Verbindung: gleich wieder anwählen, nicht erst bei der nächsten Frist.
        sc.launch { host.linkLost.collect { wakeup.poke() } }
        _state.value = TransportState.Active(UiText.of(if (advertising) R.string.mesh_ble_visible_searching else R.string.mesh_ble_searching))
    }

    @Synchronized
    private fun stopInternal() {
        val sc = scope ?: return
        scope = null
        val adapter = adapter
        if (advertising) runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
        if (scanning) runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        advertising = false
        scanning = false
        advertisedLowPower = null
        scannedLowPower = null
        runCatching { server?.close() }
        server = null
        endpoints.clear()
        sc.cancel()
    }

    /** Modus gewechselt (App, Bildschirm): Werbung und – falls sie läuft – Suche mit den neuen Einstellungen neu starten. */
    @Synchronized
    private fun applyPowerMode() {
        if (scope == null) return
        val adapter = adapter ?: return
        val low = lowPower()
        if (advertisedLowPower != null && advertisedLowPower != low) {
            runCatching { adapter.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
            advertising = false
            startAdvertising(adapter, psm, low)
        }
        if (scanning && scannedLowPower != low) {
            stopScan(adapter)
            startScan(adapter, low)
        }
    }

    private suspend fun acceptLoop(ss: BluetoothServerSocket) = withContext(Dispatchers.IO) {
        while (isActive) {
            val socket = try {
                ss.accept()
            } catch (e: Exception) {
                if (scope != null) Log.d(TAG, "accept beendet: ${e.message}")
                break
            }
            host.onStream(BluetoothStream(socket), TransportKind.BLUETOOTH, initiator = false)
        }
    }

    // ---------------------------------------------------------------- Werbung

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            advertising = true
            Log.d(TAG, "Werbung läuft (Modus ${settingsInEffect.mode})")
            if (scope != null) _state.value = TransportState.Active(UiText.of(R.string.mesh_ble_visible_searching))
        }

        override fun onStartFailure(errorCode: Int) {
            advertising = false
            Log.w(TAG, "Werbung fehlgeschlagen: $errorCode")
            if (scope != null) _state.value = TransportState.Active(UiText.of(R.string.mesh_ble_searching_only, errorCode))
        }
    }

    private fun startAdvertising(adapter: BluetoothAdapter, psm: Int, lowPower: Boolean) {
        val advertiser = adapter.bluetoothLeAdvertiser ?: run {
            Log.w(TAG, "Gerät kann nicht werben")
            return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(if (lowPower) AdvertiseSettings.ADVERTISE_MODE_LOW_POWER else AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(SERVICE_UUID)
            .build()
        val serviceData = ByteBuffer.allocate(10).put(host.myShortId.hexToBytes()).putShort(psm.toShort()).array()
        val response = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceData(SERVICE_UUID, serviceData)
            .build()
        runCatching { advertiser.startAdvertising(settings, data, response, advertiseCallback) }
            .onSuccess { advertisedLowPower = lowPower }
            .onFailure { Log.w(TAG, "startAdvertising", it) }
    }

    // ---------------------------------------------------------------- Suche

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach { handle(it) }
        override fun onScanFailed(errorCode: Int) {
            scanning = false
            scannedLowPower = null
            Log.w(TAG, "Suche fehlgeschlagen: $errorCode")
        }
    }

    private fun handle(result: ScanResult) {
        val data = result.scanRecord?.getServiceData(SERVICE_UUID) ?: return
        if (data.size < 10) return
        val shortId = data.copyOfRange(0, 8).toHex()
        if (shortId == host.myShortId) return
        val psm = ByteBuffer.wrap(data, 8, 2).short.toInt() and 0xffff
        val ep = endpoints[shortId]
        if (ep == null) {
            Log.d(TAG, "Gefunden: $shortId (PSM $psm, RSSI ${result.rssi})")
            endpoints[shortId] = Endpoint(shortId, result.device, psm)
            wakeup.poke()
        } else {
            ep.device = result.device
            if (ep.psm != psm) {
                ep.psm = psm
                ep.failures = 0
                wakeup.poke()
            }
            ep.lastSeen = SystemClock.elapsedRealtime()
        }
    }

    private fun startScan(adapter: BluetoothAdapter, lowPower: Boolean) {
        val scanner = adapter.bluetoothLeScanner ?: return
        val filters = listOf(ScanFilter.Builder().setServiceUuid(SERVICE_UUID).build())
        val settings = ScanSettings.Builder()
            .setScanMode(if (lowPower) ScanSettings.SCAN_MODE_LOW_POWER else ScanSettings.SCAN_MODE_BALANCED)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            // Im Hintergrund sammelt der Chip die Treffer und weckt nur alle paar Sekunden – nur, wo er das kann.
            .apply { if (lowPower && adapter.isOffloadedScanBatchingSupported) setReportDelay(REPORT_DELAY_MS) }
            .build()
        runCatching { scanner.startScan(filters, settings, scanCallback) }
            .onSuccess {
                scanning = true
                scannedLowPower = lowPower
            }
            .onFailure { Log.w(TAG, "startScan", it) }
    }

    private fun stopScan(adapter: BluetoothAdapter) {
        val scanner = adapter.bluetoothLeScanner
        // Gebündelte Treffer nicht verlieren.
        runCatching { scanner?.flushPendingScanResults(scanCallback) }
        runCatching { scanner?.stopScan(scanCallback) }
        scanning = false
        scannedLowPower = null
    }

    /** Suche ruhen lassen bzw. wieder aufnehmen ([ScanPause]). Liefert den nächsten Wechsel. */
    @Synchronized
    private fun updateScan(now: Long, allLinked: Boolean): Long {
        if (scope == null) return Long.MAX_VALUE
        val adapter = adapter ?: return Long.MAX_VALUE
        val low = lowPower()
        val want = scanPause.scan(now, low, endpoints.size, allLinked)
        if (want && !scanning) {
            startScan(adapter, low)
        } else if (!want && scanning) {
            Log.d(TAG, "Alle gefundenen Geräte verbunden – Suche ruht")
            stopScan(adapter)
        }
        return if (low && endpoints.isNotEmpty() && allLinked) scanPause.nextChange(now) else Long.MAX_VALUE
    }

    // ---------------------------------------------------------------- Verbinden

    /** Wählt gefundene Geräte nach Fristen an; schläft bis zur nächsten, bis etwas gefunden wird oder eine Verbindung abreißt. */
    private suspend fun connectLoop() {
        while (scope != null) {
            val now = SystemClock.elapsedRealtime()
            // Verbundene Geräte bleiben bekannt, auch wenn die Suche ruht (dann kommt kein lastSeen).
            endpoints.values.removeAll { now - it.lastSeen > STALE_MS && !host.hasLink(it.shortId, TransportKind.BLUETOOTH) }
            var next = Long.MAX_VALUE
            var allLinked = true
            for (ep in endpoints.values) {
                if (host.hasLink(ep.shortId, TransportKind.BLUETOOTH)) continue
                // Blockiert: nicht anwählen (er wird ohnehin abgewiesen).
                if (host.refusesShortId(ep.shortId)) continue
                allLinked = false
                next = minOf(next, ep.lastSeen + STALE_MS + 1)
                val due = schedule.dueAt(ep.lastAttempt, ep.failures, ep.firstSeen, host.shouldInitiateFirst(ep.shortId))
                if (now < due) {
                    next = minOf(next, due)
                    continue
                }
                ep.lastAttempt = now
                val ok = connect(ep)
                ep.failures = if (ok) 0 else ep.failures + 1
                next = minOf(next, ep.lastAttempt + schedule.backoff(ep.failures))
            }
            next = minOf(next, updateScan(SystemClock.elapsedRealtime(), allLinked))
            // Ohne Frist nur zur Sicherheit ab und zu nachsehen (Verbindungen, die ohne Meldung wegfallen).
            val wait = if (next == Long.MAX_VALUE) IDLE_CHECK_MS else (next - SystemClock.elapsedRealtime()).coerceIn(MIN_WAIT_MS, IDLE_CHECK_MS)
            wakeup.await(wait)
        }
    }

    /** Immer nur ein Verbindungsaufbau gleichzeitig — viele BLE-Stacks vertragen nicht mehr. */
    private suspend fun connect(ep: Endpoint): Boolean = connectLock.withLock {
        val sc = scope ?: return false
        val socket = try {
            ep.device.createInsecureL2capChannel(ep.psm)
        } catch (e: Exception) {
            Log.d(TAG, "L2CAP-Kanal: ${e.message}")
            return false
        }
        val timeout = sc.launch {
            delay(CONNECT_TIMEOUT_MS)
            runCatching { socket.close() }
        }
        val connected = withContext(Dispatchers.IO) {
            try {
                socket.connect()
                true
            } catch (e: Exception) {
                Log.d(TAG, "Verbindung zu ${ep.shortId} fehlgeschlagen: ${e.message}")
                runCatching { socket.close() }
                false
            }
        }
        timeout.cancel()
        if (!connected) return false
        host.connectStream(BluetoothStream(socket), TransportKind.BLUETOOTH) != null
    }

    companion object {
        private const val TAG = "BleTransport"
        val SERVICE_UUID: ParcelUuid = ParcelUuid(UUID.fromString("6d657368-7570-4c32-8000-6d6573687570"))
        private const val YIELD_MS = 6000L
        private const val STALE_MS = 60_000L
        private const val CONNECT_TIMEOUT_MS = 12_000L
        private const val BASE_BACKOFF_MS = 5000L
        private const val MAX_BACKOFF_MS = 120_000L

        /** Kürzeste bzw. längste Wartezeit der Verbindungsschleife. */
        private const val MIN_WAIT_MS = 200L
        private const val IDLE_CHECK_MS = 60_000L

        /** Im Hintergrund: Treffer so lange im Chip sammeln. */
        private const val REPORT_DELAY_MS = 5_000L

        /** Ruhende Suche im Hintergrund: so oft, so lange nach neuen Geräten sehen. */
        private const val LOOK_INTERVAL_MS = 2 * 60_000L
        private const val LOOK_MS = 15_000L

        fun requiredPermissions(): Array<String> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_CONNECT,
                )
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }

        fun hasPermissions(context: Context): Boolean = requiredPermissions().all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }
}
