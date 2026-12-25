package dev.bluetoothlab.sensors

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.bluetoothlab.normalizeUuid
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SensorApp(controller: SensorController, scan: () -> Unit, enableBluetooth: () -> Unit) {
    val state by controller.state.collectAsState()
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { delay(1000); now = System.currentTimeMillis() }
    }
    MaterialTheme(colors = lightColors()) {
        Surface(Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().safeDrawingPadding(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text("BLE Sensors", style = MaterialTheme.typography.h4)
                    Text("Connect only to devices you own or are authorized to access.")
                    Text("Read-only, foreground session. No data is saved and no MCP server is started.", style = MaterialTheme.typography.caption)
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = scan, enabled = !state.busy && state.connected == null) { Text("Scan") }
                        OutlinedButton(onClick = enableBluetooth, enabled = !state.busy) { Text("Enable Bluetooth") }
                    }
                    Text(state.status)
                    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.error?.let { Text(it, color = MaterialTheme.colors.error) }
                    Text("Scanning takes 5 seconds. On Android 8–11, also enable Location in system settings.", style = MaterialTheme.typography.caption)
                }
                if (state.connected == null) {
                    item { Text("Nearby devices (${state.devices.size})", style = MaterialTheme.typography.h6) }
                    if (!state.busy && state.devices.isEmpty()) item { Text("Tap Scan, grant permissions, and turn on your sensor.") }
                    items(state.devices, key = { it.id }) { device ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(device.name ?: "Unnamed device", style = MaterialTheme.typography.subtitle1)
                                Text("${device.id} · ${device.rssi ?: "?"} dBm")
                                controller.registry.suggested(device)?.let { Text("Suggested: ${it.name} (confirm after connecting)") }
                                if (device.serviceUuids.isNotEmpty()) Text("Services: ${device.serviceUuids.joinToString()}", style = MaterialTheme.typography.caption)
                                Button(onClick = { controller.connect(device) }, enabled = !state.busy) { Text("Connect") }
                            }
                        }
                    }
                } else {
                    item {
                        Text(state.connected!!.name ?: "Connected device", style = MaterialTheme.typography.h6)
                        Text(state.connected!!.id)
                        OutlinedButton(onClick = { controller.disconnect() }, enabled = !state.busy) { Text("Disconnect") }
                    }
                    item { Text("Device profiles", style = MaterialTheme.typography.h6) }
                    items(controller.registry.profiles, key = { it.id }) { profile ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(profile.name, style = MaterialTheme.typography.subtitle1)
                                Text(profile.description)
                                val supports = profile.supports(state.services)
                                Text(if (supports) "Compatible GATT layout; this does not prove device identity." else "Required notification characteristic not found.")
                                Button(onClick = { controller.activate(profile) }, enabled = supports && !state.busy) {
                                    Text(if (state.profile?.id == profile.id) "Restart profile" else "Use this profile")
                                }
                            }
                        }
                    }
                    state.profile?.let { profile ->
                        item {
                            val age = state.readingAt?.let { (now - it).coerceAtLeast(0) / 1000 }
                            val listening = profile.subscriptions.all { it in state.subscriptions }
                            val fresh = listening && age != null && age < 10 && state.reading?.valid == true
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Measurements", style = MaterialTheme.typography.h6)
                                    val metrics = state.reading?.metrics ?: listOf(
                                        SensorMetric("spo2", "SpO₂", null, "%"), SensorMetric("pulse", "Pulse", null, "bpm"),
                                    ).takeIf { profile.id == HealthTreeProfile.id }.orEmpty()
                                    metrics.forEach { metric ->
                                        Text("${metric.label}: ${if (fresh) metric.value ?: "—" else "—"} ${metric.unit}", style = MaterialTheme.typography.h4)
                                    }
                                    Text(when {
                                        !listening -> "Notifications disabled"
                                        age == null -> "Waiting for a measurement packet…"
                                        state.reading?.valid == false -> "Unavailable reading; check finger placement"
                                        !fresh -> "Stale reading · last packet ${age}s ago"
                                        else -> "Updated ${age}s ago · experimental decoding"
                                    })
                                    Text("Validity flags are not decoded. Confirm values on the sensor display.", style = MaterialTheme.typography.caption)
                                }
                            }
                        }
                    }
                    item { Text("GATT services / raw access", style = MaterialTheme.typography.h6) }
                    state.services.forEach { service ->
                        item(key = "service-${service.uuid}") {
                            Text("${service.name}\n${service.uuid}", style = MaterialTheme.typography.subtitle2)
                        }
                        items(service.characteristics, key = { "${service.uuid}/${it.uuid}" }) { characteristic ->
                            val address = CharacteristicAddress(normalizeUuid(service.uuid), normalizeUuid(characteristic.uuid))
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(characteristic.uuid, style = MaterialTheme.typography.caption)
                                    Text(characteristic.properties.joinToString())
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if ("read" in characteristic.properties) OutlinedButton(onClick = { controller.read(address) }, enabled = !state.busy) { Text("Read") }
                                        if ("notify" in characteristic.properties || "indicate" in characteristic.properties) {
                                            OutlinedButton(onClick = { controller.subscribe(address) }, enabled = !state.busy) {
                                                Text(if (address in state.subscriptions) "Stop notifications" else "Notify")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                item { Text("Raw packets (${state.packets.size}/100)", style = MaterialTheme.typography.h6) }
                items(state.packets, key = { it.sequence }) { packet ->
                    Column {
                        Text("${formatTime(packet.receivedAt)} · ${packet.value.characteristic}", style = MaterialTheme.typography.caption)
                        Text(packet.value.hex, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.body2)
                    }
                }
            }
        }
    }
}

private fun formatTime(time: Long): String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(time))
