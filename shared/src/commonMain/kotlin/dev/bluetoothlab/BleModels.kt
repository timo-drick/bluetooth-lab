package dev.bluetoothlab

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class BleDevice(
    val id: String,
    val name: String? = null,
    val rssi: Int? = null,
    val serviceUuids: List<String> = emptyList(),
    val manufacturerData: Map<String, String> = emptyMap(),
    val serviceData: Map<String, String> = emptyMap(),
)
@Serializable
data class BleCharacteristic(
    val uuid: String,
    val properties: List<String>,
    val descriptors: List<String> = emptyList(),
    val name: String = assignedName(uuid),
)
@Serializable
data class BleService(val uuid: String, val characteristics: List<BleCharacteristic>, val name: String = assignedName(uuid))
@Serializable
data class BleValue(val service: String, val characteristic: String, val hex: String, val text: String)
data class ActivityEntry(val id: Long, val time: String, val tool: String, val detail: String, val status: String)
data class LabState(
    val endpoint: String = "Not running",
    val serverReady: Boolean = false,
    val sessions: Int = 0,
    val busy: Boolean = false,
    val writesEnabled: Boolean = false,
    val devices: List<BleDevice> = emptyList(),
    val connectedId: String? = null,
    val services: List<BleService> = emptyList(),
    val values: List<BleValue> = emptyList(),
    val activity: List<ActivityEntry> = emptyList(),
)
interface BleBackend {
    var onNotification: (BleValue) -> Unit
    var onDisconnected: (String) -> Unit
    suspend fun status(): JsonElement
    suspend fun scan(seconds: Int): List<BleDevice>
    suspend fun connect(id: String)
    suspend fun disconnect()
    suspend fun services(): List<BleService>
    suspend fun read(service: String, characteristic: String): ByteArray
    suspend fun write(service: String, characteristic: String, bytes: ByteArray, response: Boolean)
    suspend fun subscribe(service: String, characteristic: String, enabled: Boolean)
    fun close()
}
interface LabActions {
    val state: StateFlow<LabState>
    fun scan()
    fun connect(id: String)
    fun disconnect()
    fun read(service: String, characteristic: String)
    fun subscribe(service: String, characteristic: String, enabled: Boolean)
    fun write(service: String, characteristic: String, hex: String, response: Boolean)
    fun enableWrites(enabled: Boolean)
}
fun ByteArray.hex(): String = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
fun parseHex(value: String): ByteArray {
    val compact = value.filterNot { it.isWhitespace() }
    require(compact.isNotEmpty() && compact.length % 2 == 0 && compact.all { it in "0123456789abcdefABCDEF" }) {
        "hex must contain an even number of hexadecimal digits"
    }
    require(compact.length <= 1024) { "Maximum write size is 512 bytes; the peripheral may allow less" }
    return compact.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
fun bleValue(service: String, characteristic: String, bytes: ByteArray) =
    BleValue(service, characteristic, bytes.hex(), bytes.decodeToString().map { if (it.isISOControl()) '·' else it }.joinToString(""))
fun normalizeUuid(uuid: String): String {
    val value = uuid.lowercase()
    val full = if (value.length == 4 && value.all { it in "0123456789abcdef" }) "0000$value-0000-1000-8000-00805f9b34fb" else value
    require(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matches(full)) { "Invalid UUID: $uuid" }
    return full
}
fun assignedName(uuid: String): String {
    val short = uuid.lowercase().let { if (it.length == 4) it else if (it.startsWith("0000") && it.endsWith("-0000-1000-8000-00805f9b34fb")) it.substring(4, 8) else "" }
    return mapOf(
        "1800" to "Generic Access", "1801" to "Generic Attribute", "180a" to "Device Information",
        "180f" to "Battery Service", "180d" to "Heart Rate", "181a" to "Environmental Sensing",
        "2a00" to "Device Name", "2a19" to "Battery Level", "2a29" to "Manufacturer Name",
        "2a24" to "Model Number", "2a25" to "Serial Number", "2a26" to "Firmware Revision",
        "2a37" to "Heart Rate Measurement", "2a6e" to "Temperature", "2a6f" to "Humidity",
        "2902" to "Client Characteristic Configuration",
    )[short] ?: "Unknown / vendor-specific"
}
