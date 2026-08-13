# Android gateway

The Android app targets API 37 and supports Android 6+. It uses a connected-device foreground service for long-lived BLE delivery, Room for durable receipts/chunk state, and WorkManager for network-constrained synchronization.

Start with [`docs/beginner-setup.md`](../docs/beginner-setup.md). On Windows, install Android Studio
with SDK Platform 37.0 and run these commands from PowerShell in the repository root:

```powershell
.\scripts\preflight.ps1 android
.\scripts\build-android.ps1
```

Install on one connected and authorized phone or emulator with
`.\scripts\build-android.ps1 -Install`. Use `-Device SERIAL` when more than one is connected.

On Linux or macOS, use the matching shell helpers. Linux also needs JDK 17 or newer on `PATH` or
in `JAVA_HOME`:

```bash
./scripts/preflight.sh android
./scripts/build-android.sh
```

Both helpers find Android Studio's Java runtime, create ignored `local.properties` only when
needed, run unit tests, and build `android/app/build/outputs/apk/debug/app-debug.apk`. You can also
open this directory in Android Studio or run `gradlew.bat testDebugUnitTest assembleDebug` on
Windows and `./gradlew testDebugUnitTest assembleDebug` on Linux or macOS. The checked-in Gradle
wrapper pins Gradle 9.5 and verifies the distribution with its published SHA-256 checksum.

For first use:

1. pair and enroll the wearable from the Device screen while the app is foregrounded;
2. enter the HTTPS backend URL, enrolled device ID, and device token;
3. select Always, Wi-Fi/unmetered only, or Manual synchronization;
4. exempt Mnemo from vendor-specific battery killing if the device manufacturer requires it.

Tokens are wrapped with an Android Keystore AES-GCM key. Audio and journals stay in app-private storage. A production build should additionally use an encrypted Room database and certificate pinning or a private VPN.
