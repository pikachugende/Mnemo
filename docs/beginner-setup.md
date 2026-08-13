# Beginner setup: from zero to a running backend and Android APK

This guide assumes you have never built an Android app or run Docker. Follow the sections in order.
You can stop after **Part A** if you only want an APK—the backend and wearable are not needed to
compile it.

> [!CAUTION]
> Mnemo can hold exceptionally sensitive audio and transcripts. The debug APK is for development,
> not an app-store release. Never commit `.env`, `.mnemo/`, tokens, recordings, or a built APK.
> Do not expose port 8080 to the internet. Recording other people may require notice or consent.

## Part A — build the Android APK on macOS

### 1. Install Android Studio

1. Download [Android Studio](https://developer.android.com/studio) from Google.
2. Drag it into **Applications**, open it, and complete the standard setup wizard.
3. On Android Studio's welcome screen, choose **More Actions → SDK Manager**.
4. Under **SDK Platforms**, install **Android SDK Platform 37.0**. (Some older SDK tools may label
   the same API level simply **37**; the helper accepts both directory layouts.)
5. Under **SDK Tools**, install **Android SDK Platform-Tools** and the current SDK Build-Tools.

Android Studio includes a suitable Java runtime. You do not need to install a separate JDK with
Homebrew; the helper finds the bundled runtime automatically.

### 2. Clone and enter the repository

Open **Terminal** and run:

```bash
git clone https://github.com/pikachugende/Mnemo.git
cd Mnemo
```

If you already cloned it, enter that folder and run `git pull --ff-only` instead.

### 3. Check the setup

```bash
./scripts/preflight.sh android
```

Every required line should say `[OK]`. A `[X]` line tells you exactly what to install. After making
the change, rerun the same command—there is no harm in running it repeatedly.

### 4. Build and test

```bash
./scripts/build-android.sh
```

The first build downloads Gradle and Android dependencies, so it can take several minutes. Success
ends with an exact path. From the repository root it is always:

```text
android/app/build/outputs/apk/debug/app-debug.apk
```

This is a development-signed **debug APK**. It is fine for your own test phone, but it is not a
Play Store release and should not be committed to Git.

### 5. Install on a phone or emulator

For a physical Android phone:

1. Open **Settings → About phone** and tap **Build number** seven times.
2. Open the newly visible **Developer options** and enable **USB debugging**.
3. Connect the unlocked phone by USB and accept its RSA authorization dialog.
4. Run:

```bash
./scripts/build-android.sh --install
```

The same command works with one running Android Studio emulator. If multiple devices are connected,
the helper prints their serials; choose one with `--device SERIAL`. You can also drag the APK onto a
running emulator window.

## Part B — start the self-hosted backend on macOS

### 1. Install and start Docker Desktop

Download [Docker Desktop](https://www.docker.com/products/docker-desktop/), install it, and **open
the application**. Wait until it reports that the Docker engine is running. Allocate at least 12 GB
of free disk space; local model images and caches are large.

### 2. Run the safe one-command setup

From the Mnemo repository root:

```bash
./scripts/setup-backend.sh
```

The script:

1. checks Docker, Compose, the Docker engine, curl, and disk space;
2. creates `.env` with fresh 64-hex-character database and bootstrap secrets;
3. refuses to change an existing `.env`;
4. builds and starts PostgreSQL, the API, and the worker;
5. waits for the API health check;
6. performs the one-time admin bootstrap and creates separate Android memory/device credentials;
7. saves credentials to ignored `.mnemo/credentials.env` with owner-only permissions.

The default `.env` binds the API only to this computer (`127.0.0.1`). The first Docker build may
take a while. Do not close Terminal while it is running. When it says
`DONE`, open [http://localhost:8080/docs](http://localhost:8080/docs) and
[http://localhost:8080/health](http://localhost:8080/health).

Useful commands:

```bash
docker compose ps                 # show running services
docker compose logs -f api worker # follow logs; press Control-C to stop following
docker compose down               # stop services without deleting memories
docker compose up -d              # start them again
```

Do **not** run `docker compose down --volumes` unless you deliberately want to delete the database,
stored audio, and model caches.

### 3. Understand the credential file

To view it locally:

```bash
cat .mnemo/credentials.env
```

- `MNEMO_ADMIN_TOKEN`: full administration. Put it in a password manager.
- `MNEMO_MEMORY_TOKEN`: paste into the Android app's memory-token field.
- `MNEMO_DEVICE_ID`: paste into the Android app's device-ID field.
- `MNEMO_DEVICE_TOKEN`: paste into the Android app's device-token field.

Raw tokens are returned only once and cannot be recovered from the database. The setup helper never
overwrites the credential file. If setup is interrupted after administrator creation, preserve any
`.mnemo/credentials.partial.*` file: it may contain the administrator token needed for recovery.

### 4. Connect Android safely

`http://localhost:8080` is reachable only from the computer. On a phone, `localhost` means the
phone itself. Mnemo intentionally requires an `https://` backend URL in the Android app.

For real phone use, put the API behind TLS on a private LAN/VPN as described in
[deployment.md](deployment.md). Do not weaken the app to accept clear-text private audio and do not
forward port 8080 directly from the router. After you have an HTTPS URL, enter it with the device ID,
device token, and memory token from the credential file on the app's **Device** screen.

## Part C — GitHub builds an APK too

Every push and pull request runs backend, firmware-host, deployment, onboarding-helper, and Android
checks. The Android job builds the same debug APK and uploads it for 14 days:

1. Open the repository's **Actions** tab.
2. Open the newest green **CI** run.
3. Scroll to **Artifacts** and download `mnemo-debug-apk`.

Do not add `app-debug.apk` to the Git repository. GitHub's artifact is a temporary development build,
not a signed production release.

## Part D — push your source changes to GitHub

Git stores source code and documentation; generated APKs, secrets, and recordings stay local. Before
every push, inspect what will be published:

```bash
git status --short
git diff
```

Stage only the files you intentionally edited, then commit and push. For example:

```bash
git add README.md docs/beginner-setup.md
git diff --cached
git commit -m "Improve setup guide"
git pull --rebase
git push origin main
```

Replace the paths and commit message with your actual change. If `git pull --rebase` reports a
conflict, stop and resolve it or ask for help—do not use `git push --force` on `main`. GitHub starts
CI automatically after the push. A red run means the source is on GitHub but a check failed; open
the failed job and read its first real error rather than uploading a locally built APK as a fix.

## Linux and Windows

On Linux, install Docker Engine with Compose v2, JDK 17+, Android Studio/SDK Platform 37.0, and `curl`.
The same `./scripts/*.sh` commands work in a POSIX shell. Distribution package names differ, so the
helper diagnoses prerequisites but does not change system packages.

On Windows, use Docker Desktop and Android Studio. The shell helpers are supported through WSL or
Git Bash; from regular PowerShell, follow [deployment.md](deployment.md) for the backend. For Android,
open the `android` folder in Android Studio or run this after the SDK and Java are configured:

```powershell
cd android
.\gradlew.bat testDebugUnitTest assembleDebug
```

The APK is at `android\app\build\outputs\apk\debug\app-debug.apk`. The repository does not claim a
one-command native Windows backend setup because silently installing or reconfiguring Docker/WSL is
not safe or dependable.

## Wearable: deliberately separate

The beginner helpers do not guess serial ports, wire hardware, flash the ESP32-S3, format an SD card,
or claim that privacy hardware exists. Those steps can damage hardware or create a covert recorder
when performed incorrectly. Build the phone/backend first, then follow [firmware/README.md](../firmware/README.md)
with ESP-IDF 5.4–6.0 and the documented physical cutoff/indicator. Hardware validation remains
required before daily use.
