package dev.bluetoothlab

import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.window.*
import androidx.compose.ui.unit.dp
import java.util.concurrent.CountDownLatch

fun main(args: Array<String>) {
    val lab = LabController(DesktopBleBackend())
    val server = McpServer(lab, System.getenv("BLUETOOTH_LAB_PORT")?.toIntOrNull() ?: 7332)
    try { server.start() } catch (e: Exception) { lab.record("MCP", e.message ?: e.toString(), "error") }
    if ("--headless" in args) {
        check(lab.state.value.serverReady) { "MCP startup failed" }
        System.err.println("Bluetooth Lab listening at ${server.endpoint}")
        Runtime.getRuntime().addShutdownHook(Thread { server.stop(); lab.close() })
        CountDownLatch(1).await()
    } else application {
        DisposableEffect(Unit) { onDispose { server.stop(); lab.close() } }
        Window(onCloseRequest = ::exitApplication, title = "Bluetooth Lab", state = rememberWindowState(width = 1380.dp, height = 900.dp)) {
            BluetoothLabApp(lab, lab::discover)
        }
    }
}
