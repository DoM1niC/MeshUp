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
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.LinkHost
import eu.threedns.meshup.mesh.Transport
import eu.threedns.meshup.mesh.TransportFix
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.TransportState
import eu.threedns.meshup.mesh.link.DuplexStream
import eu.threedns.meshup.util.Strings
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

    private var enabled = false
    private var scope: CoroutineScope? = null
    private var server: BluetoothServerSocket? = null
    private var advertising = false
    private var scanning = false
    private var receiverRegistered = false
    private val connectLock = Mutex()

    private class Endpoint(val shortId: String, @Volatile var device: BluetoothDevice, @Volatile var psm: Int) {
        val firstSeen = System.currentTimeMillis()
        @Volatile var lastSeen = System.currentTimeMillis()
        @Volatile var lastAttempt = 0L
        @Volatile var failures = 0
    }

    private val endpoints = ConcurrentHashMap<String, Endpoint>()

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> if (enabled) startInternal()
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    stopInternal()
                    if (enabled) _state.value = TransportState.Unavailable(Strings.get(R.string.mesh_ble_off), TransportFix.ENABLE_BLUETOOTH)
                }
            }
        }
    }

    @Synchronized
    override fun start() {
        enabled = true
        if (!receiverRegistered) {
            ContextCompat.registerReceiver(
                context,
                stateReceiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiverRegistered = true
        }
        startInternal()
    }

    @Synchronized
    override fun stop() {
        enabled = false
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(stateReceiver) }
            receiverRegistered = false
        }
        stopInternal()
        _state.value = TransportState.Off
    }

    @Synchronized
    private fun startInternal() {
        if (scope != null) return
        if (!hasPermissions(context)) {
            _state.value = TransportState.Unavailable(Strings.get(R.string.mesh_permission_missing), TransportFix.GRANT_PERMISSION)
            return
        }
        val adapter = adapter
        if (adapter == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            _state.value = TransportState.Unavailable(Strings.get(R.string.mesh_ble_unsupported))
            return
        }
        if (!adapter.isEnabled) {
            _state.value = TransportState.Unavailable(Strings.get(R.string.mesh_ble_off), TransportFix.ENABLE_BLUETOOTH)
            return
        }
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc
        _state.value = TransportState.Starting
        val ss = try {
            adapter.listenUsingInsecureL2capChannel()
        } catch (e: Exception) {
            Log.e(TAG, "L2CAP-Server", e)
            _state.value = TransportState.Unavailable(Strings.get(R.string.mesh_ble_l2cap_unavailable))
            scope = null
            sc.cancel()
            return
        }
        server = ss
        val psm = ss.psm
        Log.i(TAG, "L2CAP-Server auf PSM $psm")
        sc.launch { acceptLoop(ss) }
        startAdvertising(adapter, psm)
        startScan(adapter)
        sc.launch { connectLoop() }
        _state.value = TransportState.Active(Strings.get(if (advertising) R.string.mesh_ble_visible_searching else R.string.mesh_ble_searching))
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
        runCatching { server?.close() }
        server = null
        endpoints.clear()
        sc.cancel()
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
            Log.d(TAG, "Werbung läuft")
            if (scope != null) _state.value = TransportState.Active(Strings.get(R.string.mesh_ble_visible_searching))
        }

        override fun onStartFailure(errorCode: Int) {
            advertising = false
            Log.w(TAG, "Werbung fehlgeschlagen: $errorCode")
            if (scope != null) _state.value = TransportState.Active(Strings.get(R.string.mesh_ble_searching_only, errorCode))
        }
    }

    private fun startAdvertising(adapter: BluetoothAdapter, psm: Int) {
        val advertiser = adapter.bluetoothLeAdvertiser ?: run {
            Log.w(TAG, "Gerät kann nicht werben")
            return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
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
            .onFailure { Log.w(TAG, "startAdvertising", it) }
    }

    // ---------------------------------------------------------------- Suche

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach { handle(it) }
        override fun onScanFailed(errorCode: Int) {
            scanning = false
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
        } else {
            ep.device = result.device
            if (ep.psm != psm) {
                ep.psm = psm
                ep.failures = 0
            }
            ep.lastSeen = System.currentTimeMillis()
        }
    }

    private fun startScan(adapter: BluetoothAdapter) {
        val scanner = adapter.bluetoothLeScanner ?: return
        val filters = listOf(ScanFilter.Builder().setServiceUuid(SERVICE_UUID).build())
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()
        runCatching { scanner.startScan(filters, settings, scanCallback) }
            .onSuccess { scanning = true }
            .onFailure { Log.w(TAG, "startScan", it) }
    }

    // ---------------------------------------------------------------- Verbinden

    private suspend fun connectLoop() {
        while (scope != null) {
            val now = System.currentTimeMillis()
            endpoints.values.removeAll { now - it.lastSeen > STALE_MS }
            for (ep in endpoints.values) {
                if (host.hasLink(ep.shortId, TransportKind.BLUETOOTH)) continue
                if (now - ep.lastAttempt < backoff(ep.failures)) continue
                if (!host.shouldInitiateFirst(ep.shortId) && now - ep.firstSeen < YIELD_MS) continue
                ep.lastAttempt = now
                val ok = connect(ep)
                ep.failures = if (ok) 0 else ep.failures + 1
            }
            delay(LOOP_MS)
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

    private fun backoff(failures: Int): Long = minOf(MAX_BACKOFF_MS, BASE_BACKOFF_MS shl minOf(failures, 5))

    companion object {
        private const val TAG = "BleTransport"
        val SERVICE_UUID: ParcelUuid = ParcelUuid(UUID.fromString("6d657368-7570-4c32-8000-6d6573687570"))
        private const val LOOP_MS = 2000L
        private const val YIELD_MS = 6000L
        private const val STALE_MS = 60_000L
        private const val CONNECT_TIMEOUT_MS = 12_000L
        private const val BASE_BACKOFF_MS = 5000L
        private const val MAX_BACKOFF_MS = 120_000L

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
