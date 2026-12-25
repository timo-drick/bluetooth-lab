package dev.bluetoothlab.sensors

import dev.bluetoothlab.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.*
import org.junit.Test

class SensorControllerTest {
    private val device = BleDevice("authorized-device", "OXIMETER")
    private val address = HealthTreeProfile.subscriptions.single()
    private inner class FakeBackend : BleBackend {
        override var onNotification: (BleValue) -> Unit = {}
        override var onDisconnected: (String) -> Unit = {}
        var failSubscription = false
        var disconnected = false
        val subscribed = mutableListOf<Boolean>()
        override suspend fun status(): JsonElement = JsonNull
        override suspend fun scan(seconds: Int) = listOf(device)
        override suspend fun connect(id: String) { disconnected = false }
        override suspend fun disconnect() { disconnected = true }
        override suspend fun services() = listOf(BleService(address.service, listOf(
            BleCharacteristic(address.characteristic, listOf("read", "notify"), listOf(normalizeUuid("2902"))),
        )))
        override suspend fun read(service: String, characteristic: String) = parseHex("ff44010062352c02170000000000000000000000")
        override suspend fun write(service: String, characteristic: String, bytes: ByteArray, response: Boolean) { error("Must not write") }
        override suspend fun subscribe(service: String, characteristic: String, enabled: Boolean) {
            if (failSubscription) error("Subscription failed")
            subscribed += enabled
        }
        override fun close() {}
        fun emit(hex: String = "ff44010062352c02170000000000000000000000") {
            onNotification(bleValue(address.service, address.characteristic, parseHex(hex)))
        }
    }

    @Test fun connectActivateDecodeBoundHistoryAndDisconnect() = runBlocking {
        val backend = FakeBackend()
        val controller = SensorController(backend, dispatcher = Dispatchers.Unconfined, clock = { 1234L })
        try {
            controller.scan().join()
            controller.connect(device).join()
            assertNull(controller.state.value.profile) // Explicit user selection, not advertising UUID guesses.
            controller.activate(HealthTreeProfile).join()
            repeat(120) { backend.emit() }
            assertEquals(100, controller.state.value.packets.size)
            assertEquals(120L, controller.state.value.packets.first().sequence)
            assertEquals(1234L, controller.state.value.readingAt)
            assertEquals(53, controller.state.value.reading!!.metrics.last().value)
            backend.emit("0000070e151c232af5") // A continuation must not replace the reading.
            assertEquals(53, controller.state.value.reading!!.metrics.last().value)
            controller.disconnect().join()
            assertNull(controller.state.value.connected)
            assertNull(controller.state.value.reading)
            assertTrue(controller.state.value.subscriptions.isEmpty())
            backend.emit()
            assertEquals(100, controller.state.value.packets.size)
        } finally { controller.close() }
    }

    @Test fun subscriptionFailureDisconnectsAndReportsError() = runBlocking {
        val backend = FakeBackend()
        val controller = SensorController(backend, dispatcher = Dispatchers.Unconfined)
        try {
            controller.scan().join()
            controller.connect(device).join()
            backend.failSubscription = true
            controller.activate(HealthTreeProfile).join()
            assertTrue(backend.disconnected)
            assertNull(controller.state.value.connected)
            assertEquals("Subscription failed", controller.state.value.error)
            assertFalse(controller.state.value.busy)
        } finally { controller.close() }
    }

    @Test fun remoteDisconnectClearsMeasurementAndSubscriptions() = runBlocking {
        val backend = FakeBackend()
        val controller = SensorController(backend, dispatcher = Dispatchers.Unconfined)
        try {
            controller.scan().join()
            controller.connect(device).join()
            controller.activate(HealthTreeProfile).join()
            backend.emit()
            backend.onDisconnected(device.id)
            assertNull(controller.state.value.reading)
            assertNull(controller.state.value.connected)
            assertTrue(controller.state.value.subscriptions.isEmpty())
        } finally { controller.close() }
    }
}
