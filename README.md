# PhoneRadar

A native Android/Kotlin project for consent-based phone-to-phone GPS sharing and radar-style visualization.

## Current starter implementation

- Light Jetpack Compose UI
- Radar and Target role selector
- Device GPS location display
- Haversine distance and initial-bearing utilities
- BLE scanner foundation
- Wi-Fi Direct peer-discovery foundation

## Important current limitations

This first generated source package is a development foundation, not yet a completed tracker:
- BLE scanning discovers nearby Bluetooth devices, but does not yet implement the PhoneRadar GATT location service or transfer GPS packets.
- Wi-Fi Direct discovery is scaffolded, but peer negotiation, TCP sockets and location packet transport are not yet implemented.
- The radar graphic is currently a local GPS status visualization; it does not yet plot a remote target.
- Background location service, authenticated pairing, encryption, multi-target handling and end-to-end testing remain to be implemented.
- No silent tracking: the target phone must explicitly consent to sharing.

## Requirements

- Android Studio with JDK 17
- Android SDK 35
- Two Android phones for device testing
- Android 10+ (API 29+)

## Open and build

1. Extract the ZIP.
2. Android Studio > Open > select the `PhoneRadar` folder.
3. Allow Gradle sync.
4. Connect an Android phone with USB debugging enabled.
5. Select the device and press Run.

If Android Studio requests a newer Gradle plugin or SDK patch, accept its compatible suggested update.

## Package

`com.aashrith.phoneradar`

## Next implementation milestones

1. Add robust runtime permission UX and GPS settings handling.
2. Implement BLE GATT service, advertiser, client, authenticated pairing and location notifications.
3. Implement Wi-Fi Direct peer connection and framed TCP transport.
4. Add transport selection/fallback.
5. Plot remote coordinates on the radar, with GPS accuracy and stale-data indicators.
6. Add foreground location sharing, notification controls, encrypted sessions and tests.
