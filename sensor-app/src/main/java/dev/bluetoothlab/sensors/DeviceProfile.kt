package dev.bluetoothlab.sensors

import dev.bluetoothlab.BleDevice
import dev.bluetoothlab.BleService
import dev.bluetoothlab.normalizeUuid

data class CharacteristicAddress(val service: String, val characteristic: String)
data class SensorMetric(val id: String, val label: String, val value: Int?, val unit: String)
data class SensorReading(val metrics: List<SensorMetric>, val valid: Boolean)

/** Profiles interpret notifications; the transport remains device-independent and read-only. */
interface DeviceProfile {
    val id: String
    val name: String
    val description: String
    val subscriptions: List<CharacteristicAddress>
    fun matches(device: BleDevice): Boolean
    fun supports(services: List<BleService>): Boolean = subscriptions.all { address ->
        services.any { service ->
            normalizeUuid(service.uuid) == address.service && service.characteristics.any {
                normalizeUuid(it.uuid) == address.characteristic &&
                    ("notify" in it.properties || "indicate" in it.properties) &&
                    it.descriptors.any { descriptor -> normalizeUuid(descriptor) == normalizeUuid("2902") }
            }
        }
    }
    fun decode(address: CharacteristicAddress, bytes: ByteArray): SensorReading?
}

class ProfileRegistry(val profiles: List<DeviceProfile> = listOf(HealthTreeProfile)) {
    init { require(profiles.map { it.id }.distinct().size == profiles.size) }
    // Advertising FFE0 alone is not identification: many unrelated devices use it.
    fun suggested(device: BleDevice): DeviceProfile? = profiles.singleOrNull { it.matches(device) }
}

object HealthTreeProfile : DeviceProfile {
    override val id = "healthtree-oximeter"
    override val name = "HealthTree pulse oximeter"
    override val description = "Experimental: offsets matched one sensor's display (98% / 53 bpm). Status flags and checksum are unknown. Not for medical decisions."
    override val subscriptions = listOf(CharacteristicAddress(normalizeUuid("ffe0"), normalizeUuid("ffe1")))
    override fun matches(device: BleDevice): Boolean =
        device.name.equals("OXIMETER", ignoreCase = true) || device.name.equals("HealthTree-BLE", ignoreCase = true)

    override fun decode(address: CharacteristicAddress, bytes: ByteArray): SensorReading? {
        if (address !in subscriptions || bytes.size != 20) return null
        val prefix = listOf(0xff, 0x44, 0x01, 0x00)
        if (prefix.indices.any { (bytes[it].toInt() and 255) != prefix[it] }) return null
        val oxygen = bytes[4].toInt() and 255
        val pulse = bytes[5].toInt() and 255
        // Reject obvious unavailable/sentinel values; this is not clinical validation.
        val valid = oxygen in 1..100 && pulse in 1..254
        return SensorReading(listOf(
            SensorMetric("spo2", "SpO₂", oxygen.takeIf { valid }, "%"),
            SensorMetric("pulse", "Pulse", pulse.takeIf { valid }, "bpm"),
        ), valid)
    }
}
