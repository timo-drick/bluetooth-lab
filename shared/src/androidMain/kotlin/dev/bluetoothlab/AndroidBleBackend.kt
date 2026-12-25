@file:Suppress("DEPRECATION")
package dev.bluetoothlab

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** One GATT operation at a time; completion always comes from the native callback. */
@SuppressLint("MissingPermission")
class AndroidBleBackend(private val context: Context) : BleBackend {
    override var onNotification: (BleValue) -> Unit = {}
    override var onDisconnected: (String) -> Unit = {}
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    @Volatile private var gatt: BluetoothGatt? = null
    private var scanCallback: ScanCallback? = null
    private val operations = Mutex()
    private data class Pending(val kind: String, val uuid: UUID?, val result: CompletableDeferred<ByteArray>)
    @Volatile private var pending: Pending? = null
    private fun checkPermissions() {
        val permissions = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        check(permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            "Grant Bluetooth permissions using the app's Permissions button"
        }
        check(adapter?.isEnabled == true) { "Bluetooth is unavailable or disabled; enable it in system settings" }
    }
    override suspend fun status(): JsonElement = buildJsonObject {
        put("backend", "Android BluetoothGatt")
        put("adapterPresent", adapter != null)
        val permission = Build.VERSION.SDK_INT < 31 || context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        put("connectPermission", permission)
        put("enabled", if (permission) adapter?.isEnabled == true else false)
        put("scanPermission", context.checkSelfPermission(if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
    }
    override suspend fun scan(seconds: Int): List<BleDevice> {
        checkPermissions()
        val scanner = checkNotNull(adapter?.bluetoothLeScanner) { "BLE scanning unavailable" }
        val found = ConcurrentHashMap<String, BleDevice>()
        val failed = CompletableDeferred<Unit>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord
                val manufacturers = buildMap {
                    record?.manufacturerSpecificData?.let { data ->
                        for (index in 0 until data.size()) put(data.keyAt(index).toString(), data.valueAt(index).hex())
                    }
                }
                found[result.device.address] = BleDevice(result.device.address, record?.deviceName ?: result.device.name,
                    result.rssi, record?.serviceUuids?.map { it.uuid.toString() } ?: emptyList(), manufacturers,
                    record?.serviceData?.mapKeys { it.key.uuid.toString() }?.mapValues { it.value.hex() } ?: emptyMap())
            }
            override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach { onScanResult(0, it) } }
            override fun onScanFailed(errorCode: Int) { failed.completeExceptionally(IllegalStateException("BLE scan failed: $errorCode")) }
        }
        scanCallback = callback
        try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            withTimeoutOrNull(seconds * 1000L) { failed.await() }
            return found.values.toList()
        } finally { scanner.stopScan(callback); scanCallback = null }
    }
    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (gatt != null && g !== gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                finish("connect", null, status)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                pending?.result?.completeExceptionally(IllegalStateException("GATT disconnected (status $status)"))
                gatt = null
                g.close()
                onDisconnected(g.device.address)
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { if (g === gatt) finish("services", null, status) }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < 33 && g === gatt) finish("read", c.uuid, status, c.value ?: byteArrayOf())
        }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (g === gatt) finish("read", c.uuid, status, value)
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (g === gatt) finish("write", c.uuid, status)
        }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (g === gatt) finish("subscribe", d.uuid, status)
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33 && g === gatt) notify(c, c.value ?: byteArrayOf())
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (g === gatt) notify(c, value)
        }
    }
    private fun notify(c: BluetoothGattCharacteristic, value: ByteArray) {
        onNotification(bleValue(c.service.uuid.toString(), c.uuid.toString(), value))
    }
    private fun finish(kind: String, uuid: UUID?, status: Int, value: ByteArray = byteArrayOf()) {
        val p = pending ?: return
        if (p.kind != kind || p.uuid != uuid) return
        if (status == BluetoothGatt.GATT_SUCCESS) p.result.complete(value)
        else p.result.completeExceptionally(IllegalStateException("$kind failed with GATT status $status"))
    }
    private suspend fun operation(kind: String, uuid: UUID? = null, start: () -> Boolean): ByteArray = operations.withLock {
        checkPermissions()
        val p = Pending(kind, uuid, CompletableDeferred())
        pending = p
        try {
            check(start()) { "Android rejected GATT $kind operation" }
            withTimeout(25_000) { p.result.await() }
        } catch (e: CancellationException) {
            // Late native callbacks must not complete a subsequent operation.
            disconnect()
            throw e
        } finally { pending = null }
    }
    override suspend fun connect(id: String) {
        check(gatt == null) { "Already connected" }
        try {
            operation("connect") {
                gatt = adapter!!.getRemoteDevice(id).connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                gatt != null
            }
        } catch (e: Exception) { disconnect(); throw e }
    }
    override suspend fun disconnect() {
        val previous = gatt
        gatt = null
        previous?.disconnect()
        previous?.close()
    }
    override suspend fun services(): List<BleService> {
        val g = checkNotNull(gatt) { "Not connected" }
        operation("services") { g.discoverServices() }
        return g.services.map { service -> BleService(service.uuid.toString(), service.characteristics.map { c ->
            BleCharacteristic(c.uuid.toString(), buildList {
                if (c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) add("read")
                if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add("write")
                if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add("write-without-response")
                if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add("notify")
                if (c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add("indicate")
            }, c.descriptors.map { it.uuid.toString() })
        }) }
    }
    private fun characteristic(s: String, c: String): BluetoothGattCharacteristic {
        val service = checkNotNull(gatt?.getService(UUID.fromString(s))) { "Service not found; discover services first" }
        val matches = service.characteristics.filter { it.uuid == UUID.fromString(c) }
        require(matches.size == 1) { "Characteristic missing or ambiguous within service" }
        return matches.single()
    }
    override suspend fun read(service: String, characteristic: String): ByteArray {
        val c = characteristic(service, characteristic)
        require(c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) { "Characteristic is not readable" }
        return operation("read", c.uuid) { gatt!!.readCharacteristic(c) }
    }
    override suspend fun write(service: String, characteristic: String, bytes: ByteArray, response: Boolean) {
        val c = characteristic(service, characteristic)
        val property = if (response) BluetoothGattCharacteristic.PROPERTY_WRITE else BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
        require(c.properties and property != 0) { "Requested write mode is unsupported" }
        val type = if (response) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        operation("write", c.uuid) {
            if (Build.VERSION.SDK_INT >= 33) gatt!!.writeCharacteristic(c, bytes, type) == BluetoothStatusCodes.SUCCESS
            else { c.writeType = type; c.value = bytes; gatt!!.writeCharacteristic(c) }
        }
    }
    override suspend fun subscribe(service: String, characteristic: String, enabled: Boolean) {
        val c = characteristic(service, characteristic)
        val notify = c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
        val indicate = c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
        require(notify || indicate) { "No notify or indicate support" }
        val descriptor = checkNotNull(c.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))) { "CCCD descriptor missing" }
        val bytes = if (!enabled) BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE else if (notify) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        try {
            operation("subscribe", descriptor.uuid) {
                check(gatt!!.setCharacteristicNotification(c, enabled)) { "Cannot configure local notifications" }
                if (Build.VERSION.SDK_INT >= 33) gatt!!.writeDescriptor(descriptor, bytes) == BluetoothStatusCodes.SUCCESS
                else { descriptor.value = bytes; gatt!!.writeDescriptor(descriptor) }
            }
        } catch (e: Exception) { gatt?.setCharacteristicNotification(c, false); throw e }
    }
    override fun close() {
        scanCallback?.let { adapter?.bluetoothLeScanner?.stopScan(it) }
        gatt?.disconnect(); gatt?.close(); gatt = null
        pending?.result?.cancel()
    }
}
