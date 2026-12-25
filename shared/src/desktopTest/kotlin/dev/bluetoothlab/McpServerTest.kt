package dev.bluetoothlab

import java.net.ServerSocket
import java.net.URI
import java.net.http.*
import java.time.Duration
import kotlin.test.*
import kotlinx.serialization.json.*

class McpServerTest {
    @Test fun agentCanDiscoverReadAndSeeActivityOverHttp() {
        val lab = LabController(FakeBle())
        val port = ServerSocket(0).use { it.localPort }
        val server = McpServer(lab, port)
        val client = HttpClient.newHttpClient()
        val url = URI("http://127.0.0.1:$port/mcp")
        var session: String? = null
        var id = 0
        fun post(method: String, params: JsonObject = buildJsonObject {}): JsonObject {
            val message = buildJsonObject { put("jsonrpc", "2.0"); put("id", ++id); put("method", method); put("params", params) }
            val request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .apply { session?.let { header("Mcp-Session-Id", it) } }
                .POST(HttpRequest.BodyPublishers.ofString(message.toString())).build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            assertEquals(200, response.statusCode(), response.body())
            session = response.headers().firstValue("Mcp-Session-Id").orElse(session)
            return Json.parseToJsonElement(response.body()).jsonObject.getValue("result").jsonObject
        }
        fun call(name: String, args: JsonObject = buildJsonObject {}) = post("tools/call", buildJsonObject {
            put("name", name); put("arguments", args); put("_meta", buildJsonObject { put("ai.opencode/sessionID", "integration-test") })
        })
        try {
            server.start()
            val init = post("initialize", buildJsonObject {
                put("protocolVersion", "2025-06-18"); put("capabilities", buildJsonObject {})
                put("clientInfo", buildJsonObject { put("name", "test-agent"); put("version", "1") })
            })
            assertEquals("bluetooth-lab", init.getValue("serverInfo").jsonObject.getValue("name").jsonPrimitive.content)
            assertNotNull(session)
            assertEquals(10, post("tools/list").getValue("tools").jsonArray.size)
            assertContains(call("ble_analysis_guide").toString(), "authorized")
            call("ble_scan")
            call("ble_connect", buildJsonObject { put("deviceId", "test-device") })
            call("ble_services")
            val args = buildJsonObject { put("service", "180f"); put("characteristic", "2a19"); put("hex", "01") }
            assertContains(call("ble_read", args).toString(), "55")
            assertTrue(call("ble_write", args).getValue("isError").jsonPrimitive.boolean)
            assertTrue(lab.state.value.activity.any { it.tool == "ble_read" && it.status == "done" && "integration-test" in it.detail })
            assertTrue(lab.state.value.activity.any { it.tool == "ble_write" && it.status == "error" })
            val deleted = client.send(HttpRequest.newBuilder(url).header("Mcp-Session-Id", session).DELETE().build(), HttpResponse.BodyHandlers.ofString())
            assertTrue(deleted.statusCode() in listOf(200, 204))
        } finally { server.stop(); lab.close() }
    }
}
