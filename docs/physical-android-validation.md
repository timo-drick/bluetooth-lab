# Physical Android validation

Date: 2026-12-24. Host app: Bluetooth Lab 0.1.0.

## Setup

- Pixel 4 XL, Android 13 / API 33, connected over USB.
- Installed and launched with `android run app/build/outputs/apk/debug/app-debug.apk --device=97251FFBA000AA`.
- Granted precise location while using the app and Nearby Devices through the native permission dialogs.
- Forwarded host port 17332 to Android port 7332 for MCP validation.
- User explicitly selected `YY-NiuN-0815` as the authorized test peripheral.

## Results

| Check | Result |
| --- | --- |
| App startup | Passed; shared UI displayed and MCP online |
| HTTP MCP initialization | Passed; server `bluetooth-lab`, protocol `2025-06-18` |
| Bluetooth status | Adapter present, powered on, scan/connect permissions granted |
| Bounded Android scan | Passed; 23 devices observed in 5 seconds |
| Agent activity | Passed; UI displayed the MCP session and completed calls with session metadata |
| Peripheral connection | Passed; connected to user-selected `YY-NiuN-0815` |
| GATT discovery | Passed; 4 services and 13 characteristics, with properties and descriptors |
| Device Name read (`1800` / `2A00`) | Passed; hex `59592d4e69754e2d30383135`, text `YY-NiuN-0815` |
| Vendor read (`FFE0` / `FFE1`) | Passed; successful empty payload |
| Notification subscription (`FFE0` / `FFE1`) | Passed; native CCCD operation completed successfully |
| Notification reception | Not verified; no notifications arrived during the observation interval |
| Notification unsubscribe | Passed; native CCCD operation completed successfully |
| GATT explorer UI | Passed; active connection, services, read controls and disabled write fields visible |
| Disconnect | Passed; final status reported no active connection and writes disabled |
| Application-data writes | Not tested; write permission remained disabled throughout |

Discovered services were Generic Access (`1800`), Generic Attribute (`1801`), vendor service `FFE0`, and vendor service `02f00000-0000-0000-0000-00000000fe00`. Discovery establishes exposed GATT structure, not the meaning of vendor payloads. The empty `FFE1` read and lack of unsolicited notifications do not imply a fault; the peripheral may require an explicitly approved protocol command before sending measurements.

Only standard CCCD subscription configuration was written. No vendor commands, pairing attempts, firmware operations or application-data writes were performed. The peripheral was disconnected after testing.
