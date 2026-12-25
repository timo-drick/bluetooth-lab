package dev.bluetoothlab.sensors

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import dev.bluetoothlab.AndroidBleBackend

class MainActivity : ComponentActivity() {
    private lateinit var controller: SensorController
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (requiredPermissions().all { permission -> checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED }) {
            controller.scan()
        } else {
            controller.reportError("Permissions denied. Allow Bluetooth and precise location in app settings to scan.")
        }
    }
    private val enableBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        controller = SensorController(AndroidBleBackend(applicationContext))
        setContent { SensorApp(controller, ::scan, ::requestBluetooth) }
    }

    private fun requiredPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31) arrayOf(
        Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
    ) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun scan() {
        if (requiredPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) controller.scan()
        else permissions.launch(requiredPermissions())
    }

    private fun requestBluetooth() {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            controller.reportError("Use Scan to grant permissions before enabling Bluetooth.")
            return
        }
        try { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
        catch (e: Exception) { controller.reportError(e.message ?: "Bluetooth is unavailable") }
    }

    override fun onStop() {
        controller.pause()
        super.onStop()
    }

    override fun onDestroy() {
        controller.close()
        super.onDestroy()
    }
}
