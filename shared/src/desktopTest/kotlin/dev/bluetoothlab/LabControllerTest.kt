package dev.bluetoothlab

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

internal class FakeBle : BleBackend {
    override var onNotification: (BleValue) -> Unit = {}
    override var onDisconnected: (String) -> Unit = {}
    var writes = 0
    override suspend fun status() = buildJsonObject { put("backend", "test") }
    override suspend fun scan(seconds: Int) = listOf(BleDevice("test-device", "Test sensor", -42))
    override suspend fun connect(id: String) {}
    override suspend fun disconnect() {}
    override suspend fun services() = listOf(BleService(normalizeUuid("180f"), listOf(BleCharacteristic(normalizeUuid("2a19"), listOf("read", "notify")))))
    override suspend fun read(service: String, characteristic: String) = byteArrayOf(85)
    override suspend fun write(service: String, characteristic: String, bytes: ByteArray, response: Boolean) { writes++ }
    override suspend fun subscribe(service: String, characteristic: String, enabled: Boolean) {}
    override fun close() {}
}
class LabControllerTest {
    @Test fun hexAndUuids() {
        assertEquals("00aaff", parseHex("00 aa FF").hex())
        assertFailsWith<IllegalArgumentException> { parseHex("abc") }
        assertFailsWith<IllegalArgumentException> { parseHex("gg") }
        assertEquals("Battery Service", assignedName(normalizeUuid("180F")))
        assertFailsWith<IllegalArgumentException> { normalizeUuid("bad") }
    }
    @Test fun discoveryReadNotificationsAndWriteGate() = runBlocking {
        val backend = FakeBle()
        val lab = LabController(backend)
        try {
            assertFailsWith<IllegalArgumentException> { lab.execute("ble_connect", buildJsonObject { put("deviceId", "test-device") }) }
            lab.execute("ble_scan")
            lab.execute("ble_connect", buildJsonObject { put("deviceId", "test-device") })
            lab.execute("ble_services")
            assertEquals("Battery Service", lab.state.value.services.single().name)
            val args = buildJsonObject { put("service", "180f"); put("characteristic", "2a19"); put("hex", "01") }
            assertContains(lab.execute("ble_read", args), "55")
            assertFailsWith<IllegalArgumentException> { lab.execute("ble_write", args) }
            lab.enableWrites(true)
            lab.execute("ble_write", args)
            assertEquals(1, backend.writes)
            repeat(210) { backend.onNotification(bleValue("180f", "2a19", byteArrayOf(it.toByte()))) }
            assertEquals(200, lab.state.value.values.size)
            lab.execute("ble_disconnect")
            assertFalse(lab.state.value.writesEnabled)
            assertNull(lab.state.value.connectedId)
            assertFalse(lab.state.value.busy)
        } finally { lab.close() }
    }
    @Test fun validatesArgumentsAndDisconnectRevokesWrites() = runBlocking {
        val backend = FakeBle()
        val lab = LabController(backend)
        try {
            assertFailsWith<IllegalArgumentException> { lab.execute("ble_scan", buildJsonObject { put("seconds", 31) }) }
            assertFailsWith<IllegalArgumentException> { lab.execute("ble_scan", buildJsonObject { put("seconds", "5") }) }
            assertFailsWith<IllegalArgumentException> { lab.execute("ble_messages", buildJsonObject { put("limit", 201) }) }
            lab.enableWrites(true)
            backend.onDisconnected("test-device")
            assertFalse(lab.state.value.writesEnabled)
        } finally { lab.close() }
    }
}
