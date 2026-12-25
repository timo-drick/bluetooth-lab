package dev.bluetoothlab

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val background = Color(0xFF10171F)
private val panel = Color(0xFF1B2633)
private val accent = Color(0xFF70E0C4)

@Composable
fun BluetoothLabApp(actions: LabActions, onDiscover: () -> Unit, permissions: (() -> Unit)? = null) {
    val state by actions.state.collectAsState()
    MaterialTheme(colors = darkColors(primary = accent, background = background, surface = panel)) {
        Surface(Modifier.fillMaxSize(), color = background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("BLUETOOTH LAB", fontSize = 23.sp, color = accent, modifier = Modifier.weight(1f))
                        if (permissions != null) TextButton(onClick = permissions) { Text("Permissions", maxLines = 1) }
                    }
                    Column {
                        Text("BLE discovery · GATT explorer · Agent workspace", fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Card(Modifier.fillMaxWidth(), backgroundColor = panel) {
                    Column(Modifier.padding(12.dp)) {
                        Text(if (state.serverReady) "MCP online · ${state.sessions} session(s)" else "MCP offline", color = if (state.serverReady) accent else Color(0xFFFFB86B))
                        Text(state.endpoint, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        Text("Localhost only · one shared BLE connection", fontSize = 11.sp, color = Color.LightGray)
                    }
                }
                Spacer(Modifier.height(12.dp))
                BoxWithConstraints(Modifier.weight(1f)) {
                    if (maxWidth >= 900.dp) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            DevicePanel(state, actions, Modifier.weight(0.8f).fillMaxHeight())
                            ExplorerPanel(state, actions, onDiscover, Modifier.weight(1.3f).fillMaxHeight())
                            ActivityPanel(state, Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        var tab by remember { mutableStateOf(0) }
                        Column {
                            TabRow(tab, backgroundColor = background) {
                                listOf("Devices", "GATT", "Activity").forEachIndexed { index, title ->
                                    Tab(selected = tab == index, onClick = { tab = index }, text = { Text(title) })
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            when (tab) {
                                0 -> DevicePanel(state, actions, Modifier.fillMaxSize())
                                1 -> ExplorerPanel(state, actions, onDiscover, Modifier.fillMaxSize())
                                else -> ActivityPanel(state, Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DevicePanel(state: LabState, actions: LabActions, modifier: Modifier) {
    Card(modifier, backgroundColor = panel) {
        Column(Modifier.padding(12.dp)) {
            Text("NEARBY DEVICES", color = accent)
            Button(onClick = actions::scan, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.busy) "Operation in progress…" else "Scan for 5 seconds")
            }
            Text("Only connect to devices you own or are authorized to inspect.", fontSize = 12.sp, color = Color.LightGray)
            Spacer(Modifier.height(8.dp))
            if (state.devices.isEmpty()) Text("No devices yet. Enable Bluetooth and scan to collect advertisements.", fontSize = 13.sp)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.devices, key = { it.id }) { device ->
                    Card(backgroundColor = background) {
                        Column(Modifier.fillMaxWidth().padding(10.dp)) {
                            Text(device.name ?: "Unnamed device", color = Color.White)
                            Text(device.id, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                            Text("RSSI ${device.rssi ?: "?"} dBm · ${device.serviceUuids.size} advertised services", fontSize = 11.sp, color = accent)
                            device.serviceUuids.forEach { Text("${assignedName(it)} · $it", fontSize = 10.sp) }
                            device.manufacturerData.forEach { (id, hex) -> Text("Manufacturer $id: $hex", fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                            device.serviceData.forEach { (id, hex) -> Text("Service data $id: $hex", fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                            TextButton(onClick = { actions.connect(device.id) }, enabled = !state.busy && state.connectedId == null) {
                                Text(if (state.connectedId == device.id) "Connected" else "Connect")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExplorerPanel(state: LabState, actions: LabActions, discover: () -> Unit, modifier: Modifier) {
    Card(modifier, backgroundColor = panel) {
        Column(Modifier.padding(12.dp)) {
            Text("GATT EXPLORER", color = accent)
            Text(state.connectedId ?: "No active connection", fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            Row {
                TextButton(discover, enabled = !state.busy && state.connectedId != null) { Text("Discover services") }
                TextButton(actions::disconnect, enabled = !state.busy && state.connectedId != null) { Text("Disconnect") }
            }
            Row {
                Checkbox(state.writesEnabled, actions::enableWrites, enabled = state.connectedId != null)
                Column {
                    Text("Allow device writes", fontSize = 13.sp)
                    Text("Writes may change device state. Resets on connection.", fontSize = 10.sp, color = Color(0xFFFFB86B))
                }
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.services.isEmpty()) item { Text("Connect, then discover services. Read values and subscriptions appear below.", fontSize = 13.sp) }
                state.services.forEach { service ->
                    item { Column { Text(service.name, color = accent); Text(service.uuid, fontSize = 10.sp, fontFamily = FontFamily.Monospace) } }
                    items(service.characteristics) { c -> CharacteristicCard(service.uuid, c, state, actions) }
                }
                item { Text("RECEIVED DATA · ${state.values.size}", color = accent, modifier = Modifier.padding(top = 12.dp)) }
                items(state.values.take(30)) { value ->
                    Column(Modifier.fillMaxWidth().background(background, RoundedCornerShape(6.dp)).padding(8.dp)) {
                        Text(value.characteristic, fontSize = 10.sp, color = Color.LightGray)
                        SelectionContainer { Text(value.hex.ifEmpty { "(empty)" }, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
                        Text(value.text, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun CharacteristicCard(service: String, c: BleCharacteristic, state: LabState, actions: LabActions) {
    var hex by remember(service, c.uuid) { mutableStateOf("") }
    var response by remember(service, c.uuid) { mutableStateOf("write" in c.properties) }
    Card(backgroundColor = background) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            Text(c.name, fontSize = 13.sp)
            Text(c.uuid, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            Text(c.properties.joinToString(" · "), fontSize = 11.sp, color = accent)
            c.descriptors.forEach { Text("Descriptor $it", fontSize = 10.sp, color = Color.LightGray) }
            Row {
                if ("read" in c.properties) TextButton({ actions.read(service, c.uuid) }, enabled = !state.busy) { Text("Read") }
                if (c.properties.any { it == "notify" || it == "indicate" }) {
                    TextButton({ actions.subscribe(service, c.uuid, true) }, enabled = !state.busy) { Text("Subscribe") }
                    TextButton({ actions.subscribe(service, c.uuid, false) }, enabled = !state.busy) { Text("Stop") }
                }
            }
            if (c.properties.any { it.startsWith("write") }) {
                OutlinedTextField(hex, { hex = it }, label = { Text("Hex payload") }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = state.writesEnabled)
                Row {
                    if ("write" in c.properties && "write-without-response" in c.properties) {
                        Checkbox(response, { response = it }); Text("Response", fontSize = 11.sp)
                    }
                    TextButton({ actions.write(service, c.uuid, hex, response) }, enabled = state.writesEnabled && !state.busy && hex.isNotBlank()) { Text("Write") }
                }
            }
        }
    }
}

@Composable
private fun ActivityPanel(state: LabState, modifier: Modifier) {
    Card(modifier, backgroundColor = panel) {
        Column(Modifier.padding(12.dp)) {
            Text("AGENT ACTIVITY", color = accent)
            Text("MCP calls, results and BLE events. Private agent reasoning is not visible.", fontSize = 11.sp, color = Color.LightGray)
            Spacer(Modifier.height(10.dp))
            if (state.activity.isEmpty()) Text("Waiting for an agent connection…")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.activity, key = { it.id }) { entry ->
                    Column(Modifier.fillMaxWidth().background(background, RoundedCornerShape(6.dp)).padding(8.dp)) {
                        Text("${entry.time} · ${entry.status.uppercase()}", fontSize = 10.sp, color = if (entry.status == "error") Color(0xFFFF9D8A) else accent)
                        Text(entry.tool, fontSize = 13.sp)
                        SelectionContainer { Text(entry.detail, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                    }
                }
            }
        }
    }
}
