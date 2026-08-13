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

1. Provision the backend from its terminal with `./scripts/setup-backend.sh`. There is no web
   setup page.
2. Open the app and enter the trusted HTTPS backend URL plus the device ID, upload token, and
   memory token from `.mnemo/credentials.env`.
3. Let the wizard verify the server and the separate scoped credentials.
4. Choose **Phone microphone** to test without hardware, or choose **ESP32 wearable** and pair it
   while the app is foregrounded.
5. Select Always, Wi-Fi/unmetered only, or Manual synchronization.
6. If using the wearable, exempt Mnemo from vendor-specific battery killing when required.

The app opens on Chat after setup. Phone recordings are explicit, visible, limited to 60 seconds,
and stop when the activity leaves the foreground. They enter the same durable offline queue as
wearable chunks. Phone microphone capture still requires validation on physical target devices.

The backend URL must use HTTPS even across WireGuard, Tailscale, or another private VPN. A VPN can
restrict reachability, but does not replace the trusted TLS endpoint enforced by the app.

Tokens are wrapped with an Android Keystore AES-GCM key. Audio and journals stay in app-private
storage. A production build should additionally use an encrypted Room database and consider
certificate pinning plus a private VPN as defense in depth.
