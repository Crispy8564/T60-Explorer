# T60 Explorer (diagnostic prototype)

Android BLE diagnostic app for the T60 / GloryFit investigation.

## What it does
- Scans nearby Bluetooth Low Energy devices.
- Lets you select a device and connect using GATT.
- Discovers services and characteristics.
- Reports UUIDs and common characteristic properties (READ/WRITE/NOTIFY/INDICATE).
- Shares a plain-text diagnostic report.

## Safety
This prototype does **not** write to characteristics, enable notifications, update firmware, or install watch applications. Discovering a writable characteristic does not establish that it is an app-install channel. We must identify the watch's executable/app model before attempting writes or firmware changes.

## Build
Push to GitHub and use Actions > Build T60 Explorer APK. The APK is uploaded as the `T60-Explorer-debug` workflow artifact.

## Test
1. Temporarily disconnect the T60 in GloryFit (do not unbind or reset).
2. Open T60 Explorer and grant Nearby devices permission.
3. Scan, select the T60, and wait for service discovery.
4. Export the report and share it back for protocol analysis.
