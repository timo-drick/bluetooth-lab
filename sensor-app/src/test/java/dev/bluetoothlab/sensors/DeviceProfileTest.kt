package dev.bluetoothlab.sensors

import dev.bluetoothlab.*
import org.junit.Assert.*
import org.junit.Test

class DeviceProfileTest {
    private val address = HealthTreeProfile.subscriptions.single()

    @Test fun capturedPacketMatchesConfirmedDisplay() {
        val reading = HealthTreeProfile.decode(address, parseHex("ff44010062352c02170000000000000000000000"))!!
        assertTrue(reading.valid)
        assertEquals(98, reading.metrics.first { it.id == "spo2" }.value)
        assertEquals(53, reading.metrics.first { it.id == "pulse" }.value)
    }

    @Test fun rejectsContinuationWrongAddressAndWrongHeader() {
        assertNull(HealthTreeProfile.decode(address, parseHex("5b6269707070706990")))
        assertNull(HealthTreeProfile.decode(address, ByteArray(20)))
        assertNull(HealthTreeProfile.decode(address.copy(characteristic = normalizeUuid("ffe2")), parseHex("ff44010062352c02170000000000000000000000")))
        assertNull(HealthTreeProfile.decode(address, parseHex("ff4401006235")))
    }

    @Test fun invalidValuesClearBothMetricsRatherThanShowSentinels() {
        for (hex in listOf("ff440100ff352c02170000000000000000000000", "ff44010062002c02170000000000000000000000")) {
            val reading = HealthTreeProfile.decode(address, parseHex(hex))!!
            assertFalse(reading.valid)
            assertTrue(reading.metrics.all { it.value == null })
        }
    }

    @Test fun usesUnsignedPulseByte() {
        assertEquals(180, HealthTreeProfile.decode(address, parseHex("ff44010062b42c02170000000000000000000000"))!!.metrics.last().value)
    }

    @Test fun ffe0AloneDoesNotIdentifyAnOximeter() {
        assertNull(ProfileRegistry().suggested(BleDevice("id", "Other", serviceUuids = listOf(normalizeUuid("ffe0")))))
        assertEquals(HealthTreeProfile, ProfileRegistry().suggested(BleDevice("id", "OXIMETER")))
    }

    @Test fun requiresNotifiableCharacteristicAndCccd() {
        fun services(properties: List<String>, descriptors: List<String>) = listOf(BleService(address.service,
            listOf(BleCharacteristic(address.characteristic, properties, descriptors))))
        assertTrue(HealthTreeProfile.supports(services(listOf("notify"), listOf(normalizeUuid("2902")))))
        assertFalse(HealthTreeProfile.supports(services(listOf("read"), listOf(normalizeUuid("2902")))))
        assertFalse(HealthTreeProfile.supports(services(listOf("notify"), emptyList())))
    }
}
