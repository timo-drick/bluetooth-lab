package dev.bluetoothlab

import java.time.LocalTime
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

class LabController(val backend: BleBackend) : LabActions {
    private val mutable = MutableStateFlow(LabState())
    override val state = mutable.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val ids = AtomicLong()
    private val json = Json { encodeDefaults = true }

    init {
        backend.onNotification = { value ->
            mutable.update { it.copy(values = (listOf(value) + it.values).take(200)) }
            record("BLE notification", "${value.characteristic}: ${value.hex}", "received")
        }
        backend.onDisconnected = { id ->
            mutable.update { it.copy(connectedId = null, services = emptyList(), writesEnabled = false) }
            record("BLE", "Disconnected: $id", "error")
        }
    }
    fun record(tool: String, detail: String, status: String): Long {
        val id = ids.incrementAndGet()
        mutable.update { it.copy(activity = (listOf(ActivityEntry(id, LocalTime.now().toString().take(8), tool, detail.take(2000), status)) + it.activity).take(300)) }
        return id
    }
    fun complete(id: Long, detail: String, status: String) {
        mutable.update { state -> state.copy(activity = state.activity.map { if (it.id == id) it.copy(detail = detail.take(2000), status = status) else it }) }
    }
    fun server(endpoint: String, ready: Boolean) { mutable.update { it.copy(endpoint = endpoint, serverReady = ready) } }
    fun sessionOpened() { mutable.update { it.copy(sessions = it.sessions + 1) } }
    fun sessionClosed() { mutable.update { it.copy(sessions = (it.sessions - 1).coerceAtLeast(0)) } }
    override fun enableWrites(enabled: Boolean) {
        mutable.update { it.copy(writesEnabled = enabled) }
        record("User", if (enabled) "Device writes enabled" else "Device writes disabled", "done")
    }
    suspend fun execute(tool: String, args: JsonObject = JsonObject(emptyMap())): String = lock.withLock {
        mutable.update { it.copy(busy = true) }
        try {
            withTimeout(75_000) {
                when (tool) {
                    "ble_status" -> buildJsonObject {
                        put("backend", backend.status())
                        put("connectedId", state.value.connectedId?.let(::JsonPrimitive) ?: JsonNull)
                        put("writesEnabled", state.value.writesEnabled)
                    }.toString()
                    "ble_scan" -> {
                        val seconds = args.int("seconds", 5)
                        require(seconds in 1..30) { "seconds must be between 1 and 30" }
                        val devices = backend.scan(seconds).sortedByDescending { it.rssi ?: -999 }
                        mutable.update { it.copy(devices = devices) }
                        json.encodeToString(devices)
                    }
                    "ble_connect" -> {
                        val id = args.string("deviceId")
                        require(state.value.devices.any { it.id == id }) { "Scan first and use a deviceId from the results" }
                        require(state.value.connectedId == null) { "Disconnect the current device first" }
                        backend.connect(id)
                        mutable.update { it.copy(connectedId = id, services = emptyList(), values = emptyList(), writesEnabled = false) }
                        "Connected to $id. Discover services next. Writes remain disabled until enabled by the user."
                    }
                    "ble_disconnect" -> {
                        backend.disconnect()
                        mutable.update { it.copy(connectedId = null, services = emptyList(), writesEnabled = false) }
                        "Disconnected"
                    }
                    "ble_services" -> {
                        connected()
                        val services = backend.services()
                        mutable.update { it.copy(services = services) }
                        json.encodeToString(services)
                    }
                    "ble_read", "ble_write", "ble_subscribe" -> {
                        connected()
                        val service = normalizeUuid(args.string("service"))
                        val characteristic = normalizeUuid(args.string("characteristic"))
                        when (tool) {
                            "ble_read" -> {
                                val value = bleValue(service, characteristic, backend.read(service, characteristic))
                                mutable.update { it.copy(values = (listOf(value) + it.values).take(200)) }
                                json.encodeToString(value)
                            }
                            "ble_write" -> {
                                require(state.value.writesEnabled) { "Writes are disabled. Ask the user to enable device writes in the UI." }
                                backend.write(service, characteristic, parseHex(args.string("hex")), args.boolean("response", true))
                                "Write completed; this does not prove the peripheral interpreted the payload as intended."
                            }
                            else -> {
                                backend.subscribe(service, characteristic, args.boolean("enabled", true))
                                "Subscription updated. Use ble_messages to retrieve buffered notifications."
                            }
                        }
                    }
                    "ble_messages" -> {
                        val limit = args.int("limit", 50)
                        require(limit in 1..200) { "limit must be between 1 and 200" }
                        json.encodeToString(state.value.values.take(limit))
                    }
                    "ble_analysis_guide" -> ANALYSIS_GUIDE
                    else -> error("Unknown tool: $tool")
                }
            }
        } finally { mutable.update { it.copy(busy = false) } }
    }
    private fun connected() { check(state.value.connectedId != null) { "Connect to a device first" } }
    private fun launch(tool: String, args: JsonObject = JsonObject(emptyMap())) {
        scope.launch {
            val id = record("User · $tool", args.toString(), "running")
            try { complete(id, execute(tool, args), "done") }
            catch (e: CancellationException) { complete(id, "Operation cancelled or timed out", "error"); throw e }
            catch (e: Exception) { complete(id, e.message ?: e.toString(), "error") }
        }
    }
    override fun scan() = launch("ble_scan")
    override fun connect(id: String) = launch("ble_connect", buildJsonObject { put("deviceId", id) })
    override fun disconnect() = launch("ble_disconnect")
    override fun read(service: String, characteristic: String) = launch("ble_read", address(service, characteristic))
    override fun subscribe(service: String, characteristic: String, enabled: Boolean) = launch("ble_subscribe", address(service, characteristic, "enabled", JsonPrimitive(enabled)))
    override fun write(service: String, characteristic: String, hex: String, response: Boolean) = launch("ble_write", buildJsonObject {
        put("service", service); put("characteristic", characteristic); put("hex", hex); put("response", response)
    })
    fun discover() = launch("ble_services")
    private fun address(s: String, c: String, key: String? = null, value: JsonElement = JsonNull) = buildJsonObject {
        put("service", s); put("characteristic", c); if (key != null) put(key, value)
    }
    fun close() { scope.cancel(); backend.close() }
}

internal fun JsonObject.string(key: String): String {
    val value = this[key] as? JsonPrimitive
    require(value != null && value.isString) { "$key must be a string" }
    return value.content
}
internal fun JsonObject.int(key: String, default: Int): Int {
    if (key !in this) return default
    val value = this[key] as? JsonPrimitive
    require(value != null && !value.isString && value.intOrNull != null) { "$key must be an integer" }
    return value.intOrNull!!
}
internal fun JsonObject.boolean(key: String, default: Boolean): Boolean {
    if (key !in this) return default
    val value = this[key] as? JsonPrimitive
    require(value != null && !value.isString && value.booleanOrNull != null) { "$key must be a boolean" }
    return value.booleanOrNull!!
}
const val ANALYSIS_GUIDE = """
Only inspect devices the user owns or is authorized to access. Start with ble_status, then a bounded ble_scan.
Advertisements can reveal local name, service UUIDs, manufacturer IDs and opaque data, but do not prove device identity.
Connect using the exact deviceId returned by scanning. Use ble_services to enumerate services, properties and descriptors.
Read only characteristics declaring read. Standard UUID labels are hints, not proof of behavior; vendor-specific protocols need evidence.
Battery Level (2A19) is usually one unsigned byte, percent. Device Information strings commonly use UTF-8.
Temperature (2A6E) is commonly signed little-endian 16-bit in hundredths Celsius; humidity (2A6F) unsigned hundredths percent.
Heart Rate Measurement (2A37) has flag-dependent fields; do not assume every measurement has the same layout.
Subscribe only to notify/indicate characteristics; ble_messages returns newest-first bounded history of reads and notifications.
Hex is the authoritative payload. Text is a lossy display aid, not a protocol decoder. Preserve raw bytes and explain endianness, units and uncertainty.
Do not brute-force commands, pairing, passwords or firmware updates. Writes can change device state: explain the intended payload and get user approval.
The user must enable writes locally after each connection. No MCP tool can grant write permission. MTU/device limits can be smaller than 512 bytes.
Disconnect when finished. Notifications and reads may contain personal data. This is a GATT client, not a passive RF sniffer or traffic interception tool.
"""
