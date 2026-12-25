# BLE Sensors Android app

`sensor-app` is an independent installable Android module (`dev.bluetoothlab.sensors`). It does not start an MCP server or alter the existing `app`. It reuses `BleBackend` and `AndroidBleBackend` from `shared`, including serialized native GATT operations, timeouts and CCCD handling.

## Build and run

```bash
android build 'sensor-app?assembleDebug' -- :sensor-app:testDebugUnitTest :sensor-app:lintDebug
android run sensor-app/build/outputs/apk/debug/sensor-app-debug.apk
```

Use a physical BLE-capable Android 8+ device. Tap **Scan**, grant permissions, and enable Bluetooth. Scan results appear after five seconds. Android 8–11 also requires enabled system Location services. This general-purpose scanner does not use `neverForLocation`, to avoid deliberately filtering beacons; scan results are not used to derive location.

Select only an authorized device and tap **Connect**. Services are discovered automatically. For the analyzed sensor, select **Use this profile** on the HealthTree profile card. FFE0 is used by unrelated devices too: the app requires an explicit profile selection and compatible GATT layout, not merely that advertised UUID. A device name is only a suggestion, not proof of identity.

The app keeps one foreground connection. Leaving the activity stops scanning and disconnects; returning requires reconnecting. No background service, automatic reconnection, application characteristic writes, persistence, or network listener is implemented. Enabling notifications does write the standard CCCD descriptor, as required by BLE. Stop the lab app's active BLE session before connecting from this app: both apps share the phone's adapter.

## HealthTree protocol evidence

Observed advertisement: `OXIMETER`; readable GATT name: `HealthTree-BLE`. Subscribe to service `0000ffe0-0000-1000-8000-00805f9b34fb`, characteristic `0000ffe1-0000-1000-8000-00805f9b34fb`.

Captured first notification fragment:

```text
ff44010062352c02170000000000000000000000
```

The decoder accepts the observed 20-byte leading notification with prefix `FF 44 01 00`. Zero-based byte 4 is an unsigned SpO₂ percentage (`62` hex = 98), and byte 5 is an unsigned pulse in bpm (`35` hex = 53). Both values matched the user's sensor display. Other notification fragments remain visible as raw hex and do not overwrite readings.

This is an **experimental observation-based decoder**, not a complete validated protocol. Status flags, checksum, full framing and no-finger encoding remain unknown. Obvious invalid values clear the metrics; plausible numbers do not guarantee valid measurements. Confirm readings on the device. After ten seconds without a decoded measurement, the UI hides the numbers and reports stale data. Raw history is newest-first, in memory, bounded to 100 packets, and retained until the next successful connection or activity destruction. Do not use the app for medical decisions.

## Adding another device

1. Implement `DeviceProfile` in `sensor-app/src/main/java/dev/bluetoothlab/sensors/`. Give it a unique ID, name and evidence/limitations description.
2. Declare its notification characteristic addresses using normalized UUIDs. The default `supports` implementation checks notify/indicate support and CCCD presence; override it for more complex requirements.
3. Implement conservative `matches` logic for a scan-list suggestion only. Implement `decode` to check source address and packet structure before returning generic `SensorMetric` values. Return `null` for unrelated fragments and an invalid reading for recognized unavailable measurements.
4. Register the profile in `ProfileRegistry`. The UI builds profile controls and metric displays from the registry; no scan/transport changes are needed.
5. Add captured-payload tests covering valid, malformed, unsigned/sentinel, and unrelated packets. A stateful protocol should use a per-session decoder factory rather than mutable singleton state; the initial HealthTree profile is stateless.

Devices without a profile still expose generic readable and notifiable characteristics and raw packets. Deliberately do not add speculative device commands to the transport: this app's controller has no write API.

## Tests

Local unit tests cover captured measurement decoding, wrong sources/headers/fragments, unsigned pulse values, invalid measurements, conservative suggestions, GATT compatibility, explicit activation, bounded history, subscription-failure cleanup and unexpected disconnection. Real sensor streaming still requires a physical-device check; the earlier MCP capture validates protocol evidence, not this new app's end-to-end BLE behavior.

Initial verification: debug APK build, all nine unit tests, and Android lint passed. The APK was installed and launched on the connected API 33 phone; the initial screen was checked using Android CLI layout inspection and a screenshot. Runtime permission granting, scanning, and live sensor streaming in this app have not yet been exercised on hardware.
