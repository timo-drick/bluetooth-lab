package dev.bluetoothlab

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import android.graphics.Color
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {
    private lateinit var lab: LabController
    private lateinit var server: McpServer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var destroyed = false
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        lab.record("Permissions", result.entries.joinToString { "${it.key.substringAfterLast('.')}: ${it.value}" }, "done")
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        lab = LabController(AndroidBleBackend(applicationContext))
        server = McpServer(lab)
        scope.launch {
            try {
                if (!destroyed) {
                    server.start()
                    if (destroyed) server.stop()
                }
            } catch (e: Exception) { lab.record("MCP", e.message ?: e.toString(), "error") }
        }
        setContent { BluetoothLabApp(lab, lab::discover, ::requestPermissions) }
    }
    private fun requestPermissions() {
        permissions.launch(if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
    }
    override fun onDestroy() {
        destroyed = true
        scope.cancel()
        server.stop()
        lab.close()
        super.onDestroy()
    }
}
