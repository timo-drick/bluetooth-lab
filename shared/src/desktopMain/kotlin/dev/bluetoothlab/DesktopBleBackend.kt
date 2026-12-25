package dev.bluetoothlab

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.ObjectManager
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant

/** Native JVM BlueZ client. No external processes or Python runtime. */
class DesktopBleBackend : BleBackend {
    override var onNotification: (BleValue) -> Unit = {}
    override var onDisconnected: (String) -> Unit = {}
    private var bus: DBusConnection? = null
    @Volatile private var connectedPath: String? = null
    private val subscriptions = ConcurrentHashMap<String, Pair<String, String>>()
    private val scanned = ConcurrentHashMap<String, String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitor: Job? = null

    @Synchronized private fun connection(): DBusConnection {
        check(System.getProperty("os.name").lowercase().contains("linux")) {
            "Desktop BLE currently supports Linux/BlueZ. Use the Android app on other operating systems."
        }
        bus?.let { return it }
        return DBusConnectionBuilder.forSystemBus().withShared(false).build().also { connection ->
            bus = connection
            connection.addSigHandler(Properties.PropertiesChanged::class.java) { signal ->
                val path = signal.path
                if (signal.interfaceName == CHARACTERISTIC) {
                    val address = subscriptions[path]
                    val value = signal.propertiesChanged["Value"]?.value
                    if (address != null && value != null) onNotification(bleValue(address.first, address.second, bytes(value)))
                }
                if (signal.interfaceName == DEVICE && path == connectedPath && signal.propertiesChanged["Connected"]?.value == false) {
                    connectedPath = null
                    subscriptions.clear()
                    onDisconnected(path)
                }
            }
        }
    }
    private fun objects() = remote("/", ObjectManager::class.java).GetManagedObjects()
    private fun <T : DBusInterface> remote(path: String, type: Class<T>): T = connection().getRemoteObject("org.bluez", path, type)
    private fun properties(path: String, iface: String) = remote(path, Properties::class.java).GetAll(iface)
    private fun adapterPath(): String = objects().entries.firstOrNull { ADAPTER in it.value }?.key?.path
        ?: error("No BlueZ Bluetooth adapter found. Start bluetooth.service and check your USB/internal adapter.")
    override suspend fun status(): JsonElement = withContext(Dispatchers.IO) {
        val path = adapterPath()
        val props = properties(path, ADAPTER)
        buildJsonObject {
            put("backend", "JVM BlueZ / D-Bus")
            put("adapter", path)
            put("powered", props["Powered"]?.value as? Boolean ?: false)
            put("discovering", props["Discovering"]?.value as? Boolean ?: false)
        }
    }
    override suspend fun scan(seconds: Int): List<BleDevice> = withContext(Dispatchers.IO) {
        val path = adapterPath()
        check(properties(path, ADAPTER)["Powered"]?.value == true) { "Bluetooth adapter is powered off; enable Bluetooth in system settings" }
        val adapter = remote(path, BluezAdapter::class.java)
        val seen = ConcurrentHashMap<String, BleDevice>()
        // Only advertisements observed during this scan are returned, not all cached BlueZ devices.
        fun observe(objectPath: String, props: Map<String, Variant<*>>) {
            if (!objectPath.startsWith("$path/")) return
            val address = props["Address"]?.value as? String ?: return
            val manufacturer = props["ManufacturerData"]?.value as? Map<*, *> ?: emptyMap<Any, Any>()
            val serviceData = props["ServiceData"]?.value as? Map<*, *> ?: emptyMap<Any, Any>()
            seen[address] = BleDevice(address, props["Name"]?.value as? String ?: props["Alias"]?.value as? String,
                (props["RSSI"]?.value as? Number)?.toInt(), strings(props["UUIDs"]?.value),
                manufacturer.entries.associate { it.key.toString() to bytes(unwrap(it.value)).hex() },
                serviceData.entries.associate { it.key.toString() to bytes(unwrap(it.value)).hex() })
            scanned[address] = objectPath
        }
        val changed = org.freedesktop.dbus.interfaces.DBusSigHandler<Properties.PropertiesChanged> { signal ->
            if (signal.interfaceName == DEVICE && signal.propertiesChanged.keys.any { it in listOf("RSSI", "ManufacturerData", "ServiceData") }) {
                runCatching { observe(signal.path, properties(signal.path, DEVICE)) }
            }
        }
        val added = org.freedesktop.dbus.interfaces.DBusSigHandler<ObjectManager.InterfacesAdded> { signal ->
            signal.interfaces[DEVICE]?.let { observe(signal.signalSource.path, it) }
        }
        val connection = connection()
        connection.addSigHandler(Properties.PropertiesChanged::class.java, changed)
        connection.addSigHandler(ObjectManager.InterfacesAdded::class.java, added)
        var started = false
        try {
            adapter.SetDiscoveryFilter(mapOf("Transport" to Variant("le"), "DuplicateData" to Variant(true)))
            adapter.StartDiscovery()
            started = true
            delay(seconds * 1000L)
            scanned.clear()
            seen.values.forEach { device ->
                objects().entries.firstOrNull { it.value[DEVICE]?.get("Address")?.value == device.id }?.key?.path?.let { scanned[device.id] = it }
            }
            seen.values.toList()
        } finally {
            if (started) runCatching { adapter.StopDiscovery() }
            connection.removeSigHandler(Properties.PropertiesChanged::class.java, changed)
            connection.removeSigHandler(ObjectManager.InterfacesAdded::class.java, added)
        }
    }
    override suspend fun connect(id: String) = withContext(Dispatchers.IO) {
        val path = scanned[id] ?: error("Scan first; device not found in current scan")
        check(connectedPath == null) { "Already connected" }
        try {
            remote(path, BluezDevice::class.java).Connect()
            withTimeout(25_000) {
                while (properties(path, DEVICE)["Connected"]?.value != true) delay(100)
            }
            connectedPath = path
            // A bus/daemon failure must revoke the controller's write permission too.
            monitor = scope.launch {
                try {
                    while (connectedPath == path) {
                        delay(1000)
                        if (properties(path, DEVICE)["Connected"]?.value != true) error("Device disconnected")
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { connectedPath = null; subscriptions.clear(); onDisconnected(id) }
            }
        } catch (e: Exception) { runCatching { remote(path, BluezDevice::class.java).Disconnect() }; throw e }
    }
    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        monitor?.cancel(); monitor = null
        val path = connectedPath
        connectedPath = null
        subscriptions.clear()
        if (path != null) remote(path, BluezDevice::class.java).Disconnect()
    }
    override suspend fun services(): List<BleService> = withContext(Dispatchers.IO) {
        val path = checkNotNull(connectedPath) { "Not connected" }
        withTimeout(25_000) { while (properties(path, DEVICE)["ServicesResolved"]?.value != true) delay(100) }
        val all = objects()
        all.entries.filter { it.value[SERVICE]?.get("Device")?.value.toString() == path }.map { (servicePath, interfaces) ->
            val uuid = interfaces.getValue(SERVICE).getValue("UUID").value.toString()
            val characteristics = all.entries.filter { it.value[CHARACTERISTIC]?.get("Service")?.value.toString() == servicePath.path }.map { (charPath, charIfaces) ->
                val props = charIfaces.getValue(CHARACTERISTIC)
                BleCharacteristic(props.getValue("UUID").value.toString(), strings(props["Flags"]?.value),
                    all.values.mapNotNull { iface -> iface[DESCRIPTOR]?.takeIf { it["Characteristic"]?.value.toString() == charPath.path }?.get("UUID")?.value?.toString() })
            }
            BleService(uuid, characteristics)
        }
    }
    private fun characteristic(service: String, characteristic: String, property: String? = null): Pair<String, BluezCharacteristic> {
        val device = checkNotNull(connectedPath) { "Not connected" }
        val all = objects()
        val servicePaths = all.filter { (_, interfaces) ->
            interfaces[SERVICE]?.let { it["Device"]?.value.toString() == device && it["UUID"]?.value.toString() == service } == true
        }.keys.map { it.path }
        val matches = all.entries.filter { (_, interfaces) -> interfaces[CHARACTERISTIC]?.let {
            it["Service"]?.value.toString() in servicePaths && it["UUID"]?.value.toString() == characteristic
        } == true }
        require(matches.size == 1) { "Characteristic missing or ambiguous; discover services first" }
        val match = matches.single()
        if (property != null) require(property in strings(match.value[CHARACTERISTIC]?.get("Flags")?.value)) { "Characteristic does not support $property" }
        return match.key.path to remote(match.key.path, BluezCharacteristic::class.java)
    }
    override suspend fun read(service: String, characteristic: String): ByteArray = withContext(Dispatchers.IO) {
        characteristic(service, characteristic, "read").second.ReadValue(emptyMap())
    }
    override suspend fun write(service: String, characteristic: String, bytes: ByteArray, response: Boolean) = withContext(Dispatchers.IO) {
        characteristic(service, characteristic, if (response) "write" else "write-without-response").second.WriteValue(bytes, mapOf("type" to Variant(if (response) "request" else "command")))
    }
    override suspend fun subscribe(service: String, characteristic: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        val (path, remote) = characteristic(service, characteristic)
        val flags = strings(properties(path, CHARACTERISTIC)["Flags"]?.value)
        require(flags.any { it == "notify" || it == "indicate" }) { "No notify or indicate support" }
        if (enabled && !subscriptions.containsKey(path)) {
            subscriptions[path] = service to characteristic
            try { remote.StartNotify() } catch (e: Exception) { subscriptions.remove(path); throw e }
        } else if (!enabled && subscriptions.containsKey(path)) {
            remote.StopNotify()
            subscriptions.remove(path)
        }
    }
    override fun close() {
        scope.cancel()
        connectedPath?.let { runCatching { remote(it, BluezDevice::class.java).Disconnect() } }
        connectedPath = null
        subscriptions.clear()
        bus?.close(); bus = null
    }
    private fun unwrap(value: Any?): Any? = if (value is Variant<*>) value.value else value
    private fun bytes(value: Any?): ByteArray = when (value) {
        is ByteArray -> value
        is List<*> -> value.map { (it as Number).toByte() }.toByteArray()
        else -> byteArrayOf()
    }
    private fun strings(value: Any?): List<String> = when (value) {
        is List<*> -> value.map { it.toString() }
        is Array<*> -> value.map { it.toString() }
        else -> emptyList()
    }
    companion object {
        private const val ADAPTER = "org.bluez.Adapter1"
        private const val DEVICE = "org.bluez.Device1"
        private const val SERVICE = "org.bluez.GattService1"
        private const val CHARACTERISTIC = "org.bluez.GattCharacteristic1"
        private const val DESCRIPTOR = "org.bluez.GattDescriptor1"
    }
}
