# Android gateway

The Android app targets API 37 and supports Android 6+. It uses a connected-device foreground service for long-lived BLE delivery, Room for durable receipts/chunk state, and WorkManager for network-constrained synchronization.

Open this directory in the current stable Android Studio, install SDK 37/JDK 17, and run
`./gradlew test assembleDebug`. The checked-in official Gradle wrapper pins Gradle 9.5 and verifies
the downloaded distribution with its published SHA-256 checksum.

For first use:

1. pair/enroll the wearable from the Device screen while the app is foregrounded;
2. enter the HTTPS backend URL, enrolled device ID, and device token;
3. select Always, Wi-Fi/unmetered only, or Manual synchronization;
4. exempt Mnemo from vendor-specific battery killing if the device manufacturer requires it.

Tokens are wrapped with an Android Keystore AES-GCM key. Audio and journals stay in app-private storage. A production build should additionally use an encrypted Room database and certificate pinning or a private VPN.
