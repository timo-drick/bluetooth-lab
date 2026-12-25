package dev.bluetoothlab.sensors

import dev.bluetoothlab.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ReceivedPacket(val sequence: Long, val receivedAt: Long, val value: BleValue)
data class SensorState(
    val busy: Boolean = false,
    val status: String = "Ready to scan",
    val error: String? = null,
    val devices: List<BleDevice> = emptyList(),
    val connected: BleDevice? = null,
    val services: List<BleService> = emptyList(),
    val profile: DeviceProfile? = null,
    val subscriptions: Set<CharacteristicAddress> = emptySet(),
    val reading: SensorReading? = null,
    val readingAt: Long? = null,
    val packets: List<ReceivedPacket> = emptyList(),
)

/** One foreground connection, bounded memory, no application-data writes and no MCP server. */
class SensorController(
    private val backend: BleBackend,
    val registry: ProfileRegistry = ProfileRegistry(),
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutable = MutableStateFlow(SensorState())
    val state = mutable.asStateFlow()
    private var operation: Job? = null

    init {
        backend.onNotification = { value -> receive(value) }
        backend.onDisconnected = { id ->
            mutable.update { current ->
                if (current.connected?.id != id) current else current.copy(
                    connected = null, services = emptyList(), profile = null, subscriptions = emptySet(),
                    reading = null, readingAt = null, status = "Disconnected", error = "Device disconnected",
                )
            }
        }
    }

    private fun receive(value: BleValue) {
        val now = clock()
        mutable.update { current ->
            if (current.connected == null) return@update current
            val address = CharacteristicAddress(normalizeUuid(value.service), normalizeUuid(value.characteristic))
            val bytes = runCatching { parseHex(value.hex) }.getOrNull()
            val decoded = bytes?.let { current.profile?.decode(address, it) }
            current.copy(
                packets = (listOf(ReceivedPacket((current.packets.firstOrNull()?.sequence ?: 0) + 1, now, value)) + current.packets).take(100),
                reading = decoded ?: current.reading,
                readingAt = if (decoded != null) now else current.readingAt,
            )
        }
    }

    private fun launch(status: String, block: suspend () -> Unit): Job {
        operation?.takeIf { it.isActive }?.let { return it }
        mutable.update { it.copy(busy = true, status = status, error = null) }
        return scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutable.update { it.copy(error = e.message ?: "BLE operation failed", status = "Operation failed") } }
            finally { mutable.update { it.copy(busy = false) } }
        }.also { operation = it }
    }

    fun scan() = launch("Scanning for 5 seconds…") {
        check(state.value.connected == null) { "Disconnect before scanning" }
        val devices = backend.scan(5).sortedByDescending { it.rssi ?: -999 }
        mutable.update { it.copy(devices = devices, status = "Found ${devices.size} devices") }
    }

    fun connect(device: BleDevice) = launch("Connecting to ${device.name ?: device.id}…") {
        check(state.value.connected == null) { "Disconnect the current device first" }
        check(state.value.devices.any { it.id == device.id }) { "Scan and select a device first" }
        try {
            backend.connect(device.id)
            mutable.update { it.copy(connected = device, packets = emptyList(), reading = null, readingAt = null) }
            val services = backend.services()
            check(state.value.connected?.id == device.id) { "Device disconnected during discovery" }
            mutable.update { it.copy(services = services, status = "Connected · select a profile or inspect raw data") }
        } catch (e: Exception) {
            withContext(NonCancellable) { runCatching { backend.disconnect() } }
            clearConnection()
            throw e
        }
    }

    fun activate(profile: DeviceProfile) = launch("Enabling ${profile.name} notifications…") {
        check(state.value.connected != null) { "Connect first" }
        check(registry.profiles.any { it.id == profile.id }) { "Profile is not registered" }
        check(profile.supports(state.value.services)) { "Device does not provide this profile's notification characteristics" }
        // Stop a previous profile before switching. Use the same serialized native backend.
        for (address in state.value.subscriptions.toList()) {
            backend.subscribe(address.service, address.characteristic, false)
            mutable.update { it.copy(subscriptions = it.subscriptions - address) }
        }
        mutable.update { it.copy(profile = profile, reading = null, readingAt = null) }
        try {
            for (address in profile.subscriptions) {
                backend.subscribe(address.service, address.characteristic, true)
                check(state.value.connected != null) { "Device disconnected during subscription" }
                mutable.update { it.copy(subscriptions = it.subscriptions + address) }
            }
            mutable.update { it.copy(status = "Listening · place a finger in the sensor") }
        } catch (e: Exception) {
            withContext(NonCancellable) { runCatching { backend.disconnect() } }
            clearConnection()
            throw e
        }
    }

    fun read(address: CharacteristicAddress) = launch("Reading characteristic…") {
        check(state.value.connected != null) { "Connect first" }
        receive(bleValue(address.service, address.characteristic, backend.read(address.service, address.characteristic)))
        mutable.update { it.copy(status = "Read received") }
    }

    fun subscribe(address: CharacteristicAddress) = launch("Updating notifications…") {
        check(state.value.connected != null) { "Connect first" }
        val enabled = address !in state.value.subscriptions
        backend.subscribe(address.service, address.characteristic, enabled)
        check(state.value.connected != null) { "Device disconnected during subscription" }
        mutable.update { it.copy(
            subscriptions = if (enabled) it.subscriptions + address else it.subscriptions - address,
            status = if (enabled) "Notifications enabled" else "Notifications disabled",
            reading = null, readingAt = null,
        ) }
    }

    fun disconnect() = launch("Disconnecting…") {
        try { backend.disconnect() } finally { clearConnection() }
    }

    private fun clearConnection() {
        mutable.update { it.copy(connected = null, services = emptyList(), profile = null, subscriptions = emptySet(), reading = null, readingAt = null, status = "Disconnected") }
    }

    fun reportError(message: String) { mutable.update { it.copy(error = message) } }

    /** Stop scanning/streaming when the activity leaves the foreground. */
    fun pause() {
        val previous = operation
        previous?.cancel()
        operation = scope.launch {
            previous?.join()
            try { backend.disconnect() }
            catch (e: Exception) { reportError(e.message ?: "Disconnect failed") }
            finally { clearConnection(); mutable.update { it.copy(busy = false) } }
        }
    }

    fun close() {
        scope.cancel()
        backend.onNotification = {}
        backend.onDisconnected = {}
        backend.close()
    }
}
