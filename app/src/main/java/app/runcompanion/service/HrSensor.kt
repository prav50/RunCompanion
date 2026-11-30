package app.runcompanion.service

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import app.runcompanion.core.HrMeasurement
import app.runcompanion.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

enum class HrLink { NOT_SET_UP, NO_PERMISSION, BLUETOOTH_OFF, CONNECTING, CONNECTED }

data class HrState(
    val link: HrLink = HrLink.NOT_SET_UP,
    /** Latest reading, or null if none in the last few seconds (strap off, or out of range). */
    val bpm: Int? = null,
    val battery: Int? = null,
    val name: String? = null,
)

/**
 * Phase 2: the chest strap (Polar H10, or any strap using the standard Bluetooth heart-rate service).
 * Shared by the workout service and the screens that show live heart rate: each calls [acquire] while
 * it needs readings and [release] when done, and the connection stays open while anyone holds it.
 * Reconnects by itself after a dropout.
 */
@SuppressLint("MissingPermission") // every Bluetooth call is behind hasPermission()
class HrSensor private constructor(private val context: Context) {

    companion object {
        private const val TAG = "HrSensor"
        val HR_SERVICE: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        private val HR_MEASUREMENT: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        private val BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        private val BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val STALE_MS = 5_000L
        private const val RETRY_MS = 3_000L

        @Volatile private var instance: HrSensor? = null
        fun get(context: Context): HrSensor = instance ?: synchronized(this) {
            instance ?: HrSensor(context.applicationContext).also { instance = it }
        }
    }

    private val settings = SettingsStore.get(context)
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val users = HashSet<String>()
    private var gatt: BluetoothGatt? = null
    private var lastReadingAt = 0L

    private val _state = MutableStateFlow(HrState(name = settings.current.hrName))
    val state: StateFlow<HrState> = _state

    fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** The latest reading if it's fresh, for recording and cues. */
    fun freshBpm(): Int? = _state.value.bpm?.takeIf { SystemClock.elapsedRealtime() - lastReadingAt <= STALE_MS }

    fun acquire(user: String) = main.post {
        users += user
        if (users.size == 1) main.post(watchdog)
        ensureConnected()
    }

    fun release(user: String) = main.post {
        users -= user
        if (users.isEmpty()) disconnect()
    }

    /** After a strap is chosen or forgotten in Settings. */
    fun restart() = main.post {
        disconnect()
        if (users.isNotEmpty()) { main.post(watchdog); ensureConnected() }
    }

    // ---- connection ----

    private fun ensureConnected() {
        val address = settings.current.hrAddress
        val name = settings.current.hrName
        when {
            users.isEmpty() -> return
            address == null -> { set(HrState(HrLink.NOT_SET_UP)); return }
            !hasPermission() -> { set(HrState(HrLink.NO_PERMISSION, name = name)); return }
        }
        val adapter = manager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            set(HrState(HrLink.BLUETOOTH_OFF, name = name))
            return // the watchdog tries again
        }
        if (gatt != null) return
        set(_state.value.copy(link = HrLink.CONNECTING, bpm = null, name = name))
        try {
            val device = adapter.getRemoteDevice(address)
            // Direct connection (autoConnect = false) is quick when the strap is in range; if it fails
            // or drops, we simply try again every few seconds while someone needs heart rate.
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) {
            Log.w(TAG, "connectGatt failed", e)
            gatt = null
        }
    }

    private fun disconnect() {
        main.removeCallbacks(watchdog)
        main.removeCallbacks(retry)
        gatt?.let { g -> runCatching { g.disconnect() }; runCatching { g.close() } }
        gatt = null
        lastReadingAt = 0
        val s = settings.current
        set(HrState(if (s.hrAddress == null) HrLink.NOT_SET_UP else HrLink.CONNECTING, name = s.hrName))
    }

    private val retry = Runnable { ensureConnected() }

    /** Every 2 s while in use: drop stale readings and retry if Bluetooth was off or permission was missing. */
    private val watchdog = object : Runnable {
        override fun run() {
            if (users.isEmpty()) return
            val st = _state.value
            if (st.bpm != null && SystemClock.elapsedRealtime() - lastReadingAt > STALE_MS) set(st.copy(bpm = null))
            if (gatt == null) ensureConnected()
            main.postDelayed(this, 2_000)
        }
    }

    private fun lost(g: BluetoothGatt) = main.post {
        runCatching { g.close() }
        if (gatt === g) gatt = null
        set(_state.value.copy(link = HrLink.CONNECTING, bpm = null))
        if (users.isNotEmpty()) { main.removeCallbacks(retry); main.postDelayed(retry, RETRY_MS) }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                main.post { if (gatt === g) g.discoverServices() }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                lost(g)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val ch = g.getService(HR_SERVICE)?.getCharacteristic(HR_MEASUREMENT)
            if (status != BluetoothGatt.GATT_SUCCESS || ch == null) {
                Log.w(TAG, "No heart-rate service (status $status)")
                runCatching { g.disconnect() }
                return
            }
            main.post {
                g.setCharacteristicNotification(ch, true)
                ch.getDescriptor(CCCD)?.let { g.writeDescriptor(it, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) }
                set(_state.value.copy(link = HrLink.CONNECTED))
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            // Notifications are on; now ask for the battery level (one request at a time over Bluetooth).
            val battery = g.getService(BATTERY_SERVICE)?.getCharacteristic(BATTERY_LEVEL) ?: return
            main.post { runCatching { g.readCharacteristic(battery) } }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (ch.uuid == BATTERY_LEVEL && status == BluetoothGatt.GATT_SUCCESS && value.isNotEmpty()) {
                val pct = value[0].toInt() and 0xFF
                main.post { set(_state.value.copy(battery = pct.takeIf { it in 0..100 })) }
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (ch.uuid != HR_MEASUREMENT) return
            val bpm = HrMeasurement.parse(value) ?: return
            main.post {
                lastReadingAt = SystemClock.elapsedRealtime()
                set(_state.value.copy(link = HrLink.CONNECTED, bpm = bpm))
            }
        }
    }

    private fun set(s: HrState) { _state.value = s }
}

/** Finds nearby heart-rate straps for the "Choose strap" screen. */
@SuppressLint("MissingPermission")
class HrScanner(context: Context) {
    data class Found(val address: String, val name: String, val rssi: Int)

    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var callback: ScanCallback? = null

    val bluetoothOn: Boolean get() = adapter?.isEnabled == true

    fun start(onFound: (Found) -> Unit): Boolean {
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return false
        stop()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: runCatching { result.device.name }.getOrNull() ?: "Heart-rate strap"
                onFound(Found(result.device.address, name, result.rssi))
            }
        }
        callback = cb
        return try {
            scanner.startScan(
                listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(HrSensor.HR_SERVICE)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                cb,
            )
            true
        } catch (e: Exception) {
            callback = null
            false
        }
    }

    fun stop() {
        val cb = callback ?: return
        runCatching { adapter?.bluetoothLeScanner?.stopScan(cb) }
        callback = null
    }
}
