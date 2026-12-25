package dev.bluetoothlab

import kotlin.test.*
import kotlinx.coroutines.runBlocking

class BluezHardwareTest {
    @Test fun nativeAdapterStatusAndBoundedScan() = runBlocking {
        if (System.getenv("BLUETOOTH_LAB_HARDWARE_TEST") != "1") return@runBlocking
        val backend = DesktopBleBackend()
        try {
            val status = backend.status().toString()
            println("Native BLE status: $status")
            assertContains(status, "JVM BlueZ")
            val devices = backend.scan(3)
            println("Native BLE scan observed ${devices.size} device(s)")
            assertTrue(devices.all { it.id.isNotBlank() })
        } finally { backend.close() }
    }
}
