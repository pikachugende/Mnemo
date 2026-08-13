# Setup guide

The normal split is a Windows PC for building the Android app and a Linux server or NAS for the
backend. Each part is independent. You can build the APK without a server or wearable, and you can
run the backend before assembling the wearable.

> [!CAUTION]
> Mnemo can hold sensitive audio and transcripts. The debug APK is for development, not an app
> store release. Never commit `.env`, `.mnemo/`, tokens, recordings, or built APK files. Do not
> expose port 8080 directly to the internet. Recording other people may require notice or consent.

## 1. Build the Android APK on Windows

### Install the tools

1. Install [Git for Windows](https://git-scm.com/download/win).
2. Install [Android Studio](https://developer.android.com/studio) and complete its setup wizard.
3. On the Android Studio welcome screen, open **More Actions > SDK Manager**.
4. Under **SDK Platforms**, install **Android SDK Platform 37.0**. Older SDK tools may display the
   same API level as **37**.
5. Under **SDK Tools**, install **Android SDK Platform-Tools** and the current Android SDK
   Build-Tools.

Android Studio includes Java, so a separate JDK is normally unnecessary.

### Clone and check the repository

Open PowerShell and run:

```powershell
git clone https://github.com/pikachugende/Mnemo.git
Set-Location Mnemo
.\scripts\preflight.ps1 android
```

Every required line should say `[OK]`. Fix any `[X]` line and run the check again. If PowerShell
blocks local scripts, allow them only for the current window and retry:

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
```

### Build and install

```powershell
.\scripts\build-android.ps1
```

The first build downloads Gradle and Android dependencies. The APK is written to:

```text
android\app\build\outputs\apk\debug\app-debug.apk
```

This is a development-signed debug APK. It is suitable for a test phone, but not for the Play
Store.

To install it on a physical phone:

1. Open **Settings > About phone** and tap **Build number** seven times.
2. Open **Developer options** and enable **USB debugging**.
3. Connect the unlocked phone by USB and accept the RSA authorization prompt.
4. Run `.\scripts\build-android.ps1 -Install`.

The same command works with one running Android emulator. If more than one device is connected,
use `.\scripts\build-android.ps1 -Install -Device SERIAL`. Use `-SkipTests` only when you
deliberately want a faster build without unit tests.

## 2. Run the backend on a Linux server

Use a Linux host, VM, or supported NAS that has:

- Docker Engine with the Compose v2 plugin;
- Git and curl;
- at least 12 GiB of free disk space, with more space for model weights and recordings.

Follow Docker's [official Engine installation guide](https://docs.docker.com/engine/install/) for
your distribution. NAS package names and permission models vary, so use the vendor's Docker or
container documentation where needed.

Clone Mnemo on the server and run the checks:

```bash
git clone https://github.com/pikachugende/Mnemo.git
cd Mnemo
./scripts/preflight.sh backend
```

When all required checks pass, start the backend:

```bash
./scripts/setup-backend.sh
```

The script:

1. creates `.env` with random database and bootstrap secrets;
2. leaves an existing `.env` unchanged;
3. builds and starts PostgreSQL, the API, and the worker;
4. waits for the API health check;
5. creates separate administrator, Android memory, and Android device credentials;
6. stores those credentials in ignored `.mnemo/credentials.env` with owner-only permissions.

The first image build can take several minutes. When it finishes, these commands are useful:

```bash
docker compose ps
docker compose logs -f api worker
docker compose down
docker compose up -d
```

`docker compose down` keeps the database and recordings. Do not add `--volumes` unless you intend
to delete all stored data and model caches.

View the one-time credentials on the server with:

```bash
cat .mnemo/credentials.env
```

- `MNEMO_ADMIN_TOKEN` has full administration access and belongs in a password manager.
- `MNEMO_MEMORY_TOKEN` goes in the Android memory-token field.
- `MNEMO_DEVICE_ID` goes in the Android device-ID field.
- `MNEMO_DEVICE_TOKEN` goes in the Android device-token field.

The setup script does not overwrite this file. If it stops during credential creation, preserve
any `.mnemo/credentials.partial.*` file because it may contain the only copy of a token.

### Connect the phone safely

The default API address, `http://127.0.0.1:8080`, is reachable only on the server itself. On a
phone, `localhost` refers to the phone, not the server. Mnemo requires an `https://` backend URL in
the Android app.

Put Mnemo behind a TLS reverse proxy with a certificate trusted by Android. HTTPS remains mandatory
when the phone connects through a private VPN such as WireGuard or Tailscale; the VPN may restrict
reachability but does not replace TLS. Do not forward port 8080 from a router. See
[deployment.md](deployment.md) for network, model, backup, and update details.

Backend provisioning stays in the server terminal. Mnemo does not expose an unauthenticated web
setup page. Open `.mnemo/credentials.env` on the server, then enter only these scoped Android values
in the app's first-run wizard:

- `MNEMO_BROWSER_URL`, replaced with the trusted HTTPS address exposed by your reverse proxy;
- `MNEMO_DEVICE_ID`;
- `MNEMO_DEVICE_TOKEN` as the upload token;
- `MNEMO_MEMORY_TOKEN` as the memory token.

Do not enter `MNEMO_ADMIN_TOKEN` in the Android app. The verifier confirms that the upload token is
bound to the selected device and rejects credentials that can cross into the other token's
read-only API, including an administrator token.

After the connection check, choose **Phone microphone** to evaluate Mnemo without an ESP32, or
choose **ESP32 wearable** and pair it. Phone capture is started explicitly from Chat, lasts at most
60 seconds per recording, and uses the same durable offline queue and sync policy as wearable
audio. The feature has not yet been validated on physical target phones.

## 3. Run a local backend on Windows with WSL 2

For local evaluation on a Windows PC:

1. Install Docker Desktop with its WSL 2 backend.
2. Enable Docker Desktop integration for your Linux distribution.
3. Open that distribution and clone Mnemo inside its Linux home directory.
4. Follow the Linux commands in section 2.

The repository does not provide native PowerShell backend provisioning. Docker Desktop and WSL
settings differ between machines, so run `./scripts/preflight.sh backend` inside WSL before setup.
The API still binds to loopback by default and still needs a trusted HTTPS endpoint for phone
access. A private VPN can be used in addition to HTTPS.

## 4. Build on Linux or macOS

Install Android Studio, SDK Platform 37.0, Platform-Tools, and Git. Linux also needs JDK 17 or
newer on `PATH` or in `JAVA_HOME`. Then use the POSIX helpers:

```bash
git clone https://github.com/pikachugende/Mnemo.git
cd Mnemo
./scripts/preflight.sh android
./scripts/build-android.sh
```

Install on one authorized phone or emulator with `./scripts/build-android.sh --install`. On macOS,
the helper can use Android Studio's bundled Java runtime. For a local macOS backend, install and
start Docker Desktop, then run the same backend helper used on Linux.

## 5. Download a CI-built APK

Every push and pull request runs backend, firmware-host, deployment, setup-helper, and Android
checks. The Android job uploads a debug APK for 14 days:

1. Open the repository's [Actions page](https://github.com/pikachugende/Mnemo/actions).
2. Open the newest successful **CI** run.
3. Under **Artifacts**, download `mnemo-debug-apk`.

The artifact is a temporary debug build, not a signed production release. Do not commit it to Git.

## 6. Work with the source

Before publishing a change, inspect it with `git status --short` and `git diff`. Stage only files
you meant to edit. Use a branch and pull request instead of force-pushing `main`. See
[CONTRIBUTING.md](../CONTRIBUTING.md) for checks and privacy rules.

## Wearable setup is separate

The setup helpers do not guess serial ports, wire hardware, flash the ESP32-S3, format an SD card,
or claim that privacy hardware exists. Build the app and backend first, then follow
[firmware/README.md](../firmware/README.md) with ESP-IDF 5.4 to 6.0. The physical cutoff,
recording indicator, and hardware validation are required before daily use.
