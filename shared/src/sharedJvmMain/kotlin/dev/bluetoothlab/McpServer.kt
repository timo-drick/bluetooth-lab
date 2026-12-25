package dev.bluetoothlab

import io.ktor.server.cio.CIO
import io.ktor.server.engine.*
import io.modelcontextprotocol.kotlin.sdk.server.*
import io.modelcontextprotocol.kotlin.sdk.types.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

class McpServer(private val lab: LabController, private val port: Int = 7332) {
    private var engine: EmbeddedServer<*, *>? = null
    val endpoint get() = "http://127.0.0.1:$port/mcp"
    @Synchronized fun start() {
        require(port in 1..65535)
        check(engine == null)
        engine = embeddedServer(CIO, host = "127.0.0.1", port = port) {
            mcpStreamableHttp(path = "/mcp", maxSessions = 16) { session() }
        }.start(wait = false)
        lab.server(endpoint, true)
        lab.record("MCP", "Listening at $endpoint", "ready")
    }
    @Synchronized fun stop() {
        engine?.stop(300, 1000)
        engine = null
        lab.server(endpoint, false)
    }
    private fun session(): Server {
        lab.sessionOpened()
        lab.record("Agent session", "MCP transport session opened", "connected")
        return Server(
            serverInfo = Implementation("bluetooth-lab", "0.1.0"),
            options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools())),
            instructions = "BLE analysis workspace. Call ble_analysis_guide before interacting with a device. " +
                "Only inspect authorized devices. Writes require a local user opt-in. " +
                "All clients share one adapter and one active connection; coordinate access."
        ).apply {
            onClose {
                lab.sessionClosed()
                lab.record("Agent session", "MCP transport session closed", "done")
            }
            tool("ble_status", "Check Bluetooth availability, connection and local write permission")
            tool("ble_analysis_guide", "Load safe BLE discovery and interpretation guidance")
            tool("ble_scan", "Scan BLE advertisements for 1–30 seconds (default 5)", mapOf("seconds" to "integer"))
            tool("ble_connect", "Connect to a deviceId from the most recent scan", mapOf("deviceId" to "string"), listOf("deviceId"))
            tool("ble_disconnect", "Disconnect the active peripheral and revoke write permission")
            tool("ble_services", "Discover GATT services, characteristic properties and descriptor UUIDs")
            val address = mapOf("service" to "string", "characteristic" to "string")
            tool("ble_read", "Read a readable characteristic; return raw hex and display text", address, address.keys.toList())
            tool("ble_write", "Write explicit hex bytes; requires local user opt-in. response defaults true", address + mapOf("hex" to "string", "response" to "boolean"), address.keys.toList() + "hex")
            tool("ble_subscribe", "Enable/disable notifications or indications; enabled defaults true", address + ("enabled" to "boolean"), address.keys.toList())
            tool("ble_messages", "Retrieve newest-first read/notification history, maximum 200, default 50", mapOf("limit" to "integer"))
        }
    }
    private fun Server.tool(name: String, description: String, fields: Map<String, String> = emptyMap(), required: List<String> = emptyList()) {
        addTool(name = name, description = description, inputSchema = ToolSchema(
            properties = buildJsonObject { fields.forEach { (key, type) -> put(key, buildJsonObject { put("type", type) }) } },
            required = required,
        )) { request ->
            val args = request.arguments ?: JsonObject(emptyMap())
            val session = request.meta?.get("ai.opencode/sessionID")?.toString() ?: "MCP client"
            val id = lab.record(name, "$session · $args", "running")
            try {
                val result = lab.execute(name, args)
                lab.complete(id, "$session · $args\n$result", "done")
                CallToolResult(content = listOf(TextContent(result)))
            } catch (e: CancellationException) {
                lab.complete(id, "$session · Operation cancelled or timed out", "error")
                throw e
            } catch (e: Exception) {
                val error = e.message ?: e.toString()
                lab.complete(id, "$session · $args\n$error", "error")
                CallToolResult(content = listOf(TextContent(error)), isError = true)
            }
        }
    }
}
