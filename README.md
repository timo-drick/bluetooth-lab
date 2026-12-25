# Bluetooth Lab

A Compose Multiplatform desktop and Android workspace for AI-assisted Bluetooth Low Energy analysis. Both apps host a **Streamable HTTP MCP server** and show agent calls, results, errors, GATT data and notifications in a shared UI.

Created with the Android CLI's `empty-activity` template, then extended into an Android application (`app`) and a Kotlin Multiplatform module (`shared`), following the workspace/MCP approach in `shader-lab`.

## Features

### Standalone BLE sensor app

The separate **`sensor-app`** Android module scans BLE devices, discovers GATT services, displays raw reads/notifications, and offers an experimental HealthTree pulse/SpO₂ profile based on the analyzed sensor. It reuses the native BLE backend without starting MCP. Device profiles keep decoding extensible for additional sensor types. See [setup, protocol evidence, and extension guide](docs/sensor-app.md).

```bash
android build 'sensor-app?assembleDebug' -- :sensor-app:testDebugUnitTest :sensor-app:lintDebug
android run sensor-app/build/outputs/apk/debug/sensor-app-debug.apk
```

### MCP lab apps

- Bounded BLE scans with name, address, RSSI, advertised UUIDs, manufacturer data and service data.
- One active peripheral connection; enumerate GATT services, properties and descriptors.
- Read characteristics, send explicit hexadecimal payloads with/without response, subscribe to notifications/indications.
- Newest-first received-data history (200 values) and activity log (300 entries).
- Standard UUID hints and an MCP analysis guide for evidence-based interpretation.
- Writes disabled by default, requiring a local UI opt-in after **each connection**. Agents cannot enable writes themselves.

### Native BLE implementations

**Android:** native `BluetoothLeScanner` and `BluetoothGatt`, with callback-based completion, serialized operations, timeouts, CCCD subscription handling and API 26–32 / 33+ compatibility. The implementation follows the native API approach used in `BMS-Monitor`.

**Desktop:** JVM D-Bus access to **Linux BlueZ**, using dbus-java and Java's native Unix sockets. No Python, subprocess bridge or external BLE scripting runtime. Windows/macOS BLE backends are **not implemented**; the desktop UI can compile there but BLE operations return an explicit unsupported-platform error.

This is a GATT client, **not a passive Bluetooth packet sniffer**. Unknown/vendor-specific data is returned as raw bytes, not automatically asserted to have a particular meaning.

## Requirements

- JDK 21, Android SDK 37, Android CLI.
- Linux desktop: BlueZ, a powered BLE adapter, a running system D-Bus and permission to use BlueZ. Do not run the app as root to work around permission failures.
- Android: BLE-capable physical device, Android 8+; grant permissions using the app's **Permissions** button and enable Bluetooth.

Set `sdk.dir` in untracked `local.properties` to your Android SDK path.

## Run desktop

```bash
./gradlew :shared:run
```

The MCP endpoint is **http://127.0.0.1:7332/mcp**, bound to loopback only. Set `BLUETOOTH_LAB_PORT` to change the desktop port.

```bash
./gradlew :shared:runMcp
```

Headless mode has no UI, so it cannot enable device writes. BLE operations are serialized across all clients and UI controls; multiple agents share the adapter, connection, permissions and histories.

## Build and run Android with Android CLI

From the repository root:

```bash
android build 'app?assembleDebug'
android run app/build/outputs/apk/debug/app-debug.apk
```

APK: `app/build/outputs/apk/debug/app-debug.apk`.

The Android MCP server runs while the activity exists; this initial version has no background/foreground service. Keep the app visible during analysis, especially on Android 8–11, where scanning also requires enabled location services. The app requests location permission without `neverForLocation` so analysis scans do not intentionally filter BLE beacons. Scan results are not used to calculate location.

To let an agent on your development machine reach the Android server over USB:

```bash
adb forward tcp:7332 tcp:7332
```

Stop the desktop server first, or forward a different local port and update the agent's URL. With multiple devices use `adb -s SERIAL forward ...`. Remove forwarding when finished: `adb forward --remove tcp:7332`.

## Connect an AI agent

Configure a remote MCP server URL `http://127.0.0.1:7332/mcp` in your agent client; the app must already be running. A sample OpenCode config is included in `opencode.json`, matching the reference project's format. Restart the client after changing its config if needed.

| Tool | Purpose |
| --- | --- |
| `ble_analysis_guide` | Load discovery, safety and interpretation guidance |
| `ble_status` | Check backend, adapter, connection and write permission |
| `ble_scan` | Scan for 1–30 seconds (default 5) |
| `ble_connect` | Connect to a `deviceId` from the latest scan |
| `ble_disconnect` | Disconnect and revoke write permission |
| `ble_services` | Enumerate GATT services/characteristics/descriptors |
| `ble_read` | Read by service and characteristic UUID |
| `ble_write` | Write explicit `hex`; `response` defaults true |
| `ble_subscribe` | Enable/disable notifications; `enabled` defaults true |
| `ble_messages` | Retrieve up to 200 buffered reads/notifications |

UUID arguments accept 16-bit standard UUIDs such as `180f` / `2a19`, or full UUIDs. Hex payloads accept whitespace but must have an even number of digits; the 512-byte upper bound is not a guarantee the device accepts that size. Native stack/device MTU and property restrictions still apply. Duplicate characteristic UUIDs within one service are rejected rather than silently selecting an instance.

Example prompt: “Use bluetooth-lab to scan for my sensor. Ask me to identify it before connecting. Inspect readable services, preserve raw bytes, and explain what measurements can be inferred. Do not write anything.”

## Verification

```bash
android build 'app?assembleDebug' -- :shared:desktopTest
```

Unit tests cover hex/UUID validation, connection workflow, history bounds and write permission. HTTP integration tests initialize an MCP session, enumerate tools, scan/connect/read using a fake BLE backend and verify activity/error reporting.

Opt-in native Linux adapter/scan smoke test (no connection or writes):

```bash
BLUETOOTH_LAB_HARDWARE_TEST=1 ./gradlew :shared:desktopTest --rerun-tasks
```

Full connection/read/write/notification validation requires an authorized physical peripheral and Android testing requires a connected device. Device messages may contain personal information; histories are in-memory and are not persisted. Localhost has no authentication: trusted local processes/agents can inspect BLE data, so stop the server when not in use.

Initial validation: Android CLI APK build and lint passed; controller and HTTP MCP tests passed; the opt-in native JVM BlueZ smoke test observed 26 devices on the development machine. The Android app was launched and visually inspected on an API 36 emulator with MCP online.

Physical Android validation on a Pixel 4 XL (API 33) also passed MCP connectivity, a 23-device scan, connection to the user-authorized `YY-NiuN-0815`, discovery of 4 services / 13 characteristics, characteristic reads, notification subscribe/unsubscribe and disconnect. No unsolicited notifications arrived and application-data writes were not attempted. See [the validation report](docs/physical-android-validation.md).

## Layout

- `shared/src/commonMain`: Compose UI, BLE models and payload helpers.
- `shared/src/sharedJvmMain`: controller and official Kotlin MCP SDK server, shared by Android/JVM.
- `shared/src/androidMain`: native Android BLE backend.
- `shared/src/desktopMain`: native JVM BlueZ backend and desktop entry point.
- `shared/src/desktopTest`: controller, MCP integration and opt-in hardware tests.
- `app`: installable Android activity and permission declarations.
