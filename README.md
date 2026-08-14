<div align="center">

# Mnemo

**Wearable audio memory, stored and processed on your own hardware.**

[![CI](https://github.com/pikachugende/Mnemo/actions/workflows/ci.yml/badge.svg)](https://github.com/pikachugende/Mnemo/actions/workflows/ci.yml)
![Status](https://img.shields.io/badge/status-engineering%20MVP-E8A838)
![Architecture](https://img.shields.io/badge/architecture-local--first-2F6B5F)
![Cloud](https://img.shields.io/badge/cloud-required-no-30415D)

</div>

Mnemo is a self-hosted personal memory prototype. An ESP32-S3 wearable records speech, an Android
app carries the recordings to your server, and the backend turns them into a searchable timeline.
You can review transcripts, find past conversations, track tasks, read summaries, and ask questions
whose answers link back to the stored events.

The Android app can also record with the phone microphone, so you can evaluate the whole pipeline
before building any hardware.

## How Mnemo works

1. **The wearable records audio.** The XIAO ESP32-S3 Sense encodes microphone input as Opus and
   writes each chunk to a microSD journal. It keeps the chunk until the phone confirms that it has
   been stored. A button can bookmark a moment or start a push-to-talk question.
2. **Android acts as the gateway.** The app receives audio over an encrypted BLE connection,
   verifies and stores it before acknowledging the wearable, and queues uploads when the server is
   unavailable. You choose always, Wi-Fi-only, or manual server synchronization. Without a
   wearable, you can record up to 60 seconds at a time with the phone microphone from the Chat
   screen; those recordings use the same durable queue and sync policy.
3. **Your server builds the memory.** The FastAPI backend stores the audio, transcribes it with a
   local or compatible Whisper service, extracts events and tasks, and indexes the results for
   keyword and semantic search. The Android app provides the timeline, search, cited chat, task,
   and summary screens.

Optional local language and speech models can produce richer summaries and spoken answers. The
core storage and retrieval path does not require a commercial model provider or subscription.

## Project status

Mnemo is an engineering MVP. The main software paths build and have automated tests, but the
wearable has not completed the hardware, battery, RF, acoustic, or long-running phone tests listed
in [docs/verification.md](docs/verification.md).

| Component | Included | Current validation |
|---|---|---|
| [`firmware/`](firmware/) | ESP-IDF capture, Opus, SD journal, BLE, button, and speaker path | Portable protocol and crash-recovery tests |
| [`android/`](android/) | Kotlin/Compose gateway, first-run setup, phone capture, Room queue, background BLE, sync, and memory UI | Windows CI unit tests and debug APK build; device testing remains |
| [`backend/`](backend/) | FastAPI, PostgreSQL/pgvector, object storage, worker, and model adapters | Lint, tests, OpenAPI generation, and Compose validation |
| [`protocol/`](protocol/) | BLE framing, control, acknowledgement, and HTTP ingest contracts | Exercised by firmware and backend tests |

> [!CAUTION]
> This is not a finished consumer device or a covert recorder. Continuous recording has serious
> privacy, consent, security, and battery implications. Read the
> [feasibility notes](docs/feasibility.md) and [threat model](docs/threat-model.md) before using it
> with real people or sensitive data.

## Getting started

The usual development setup is a Windows PC for the Android app and a Linux machine or NAS for the
backend. Linux and macOS can also build the app. You do not need the wearable or backend to compile
the Android APK.

| Task | Requirements | Command |
|---|---|---|
| Build the Android APK on Windows | [Android Studio](https://developer.android.com/studio) and SDK Platform 37.0 | `.\scripts\build-android.ps1` |
| Run the backend on Linux | Docker Engine with Compose v2 | `./scripts/setup-backend.sh` |
| Build the Android APK on Linux or macOS | Android Studio, SDK Platform 37.0, and JDK 17+ on Linux | `./scripts/build-android.sh` |
| Let GitHub build a debug APK | A successful [CI run](https://github.com/pikachugende/Mnemo/actions/workflows/ci.yml) | Download `mnemo-debug-apk` from the run |

The [setup guide](docs/beginner-setup.md) covers Windows, a Linux server, WSL 2, and macOS.

## Backend on Linux

Install Docker Engine with Compose v2, clone the repository, and run:

```bash
./scripts/preflight.sh backend
./scripts/setup-backend.sh
```

Backend provisioning is terminal-only. Mnemo deliberately does not expose an unauthenticated web
setup page. The setup script creates private local secrets, starts PostgreSQL, the API, and the
worker, waits for the health check, and writes the first administrator and Android credentials to
the ignored `.mnemo/credentials.env` file. It does not replace an existing `.env` or credentials
file. The app's first-run wizard asks for the device ID, upload token, and memory token from that
file; the administrator token stays on the server.

The API binds to `127.0.0.1` by default. The Android app always requires a trusted HTTPS URL,
including when the phone reaches the server through a private VPN. Put the API behind a TLS reverse
proxy; a VPN may additionally restrict who can reach it. Do not forward port 8080 directly to the
internet. See [deployment.md](docs/deployment.md) for model choices, credentials, backups, and
updates.

For local evaluation on Windows, use Docker Desktop with WSL 2 integration and run the Linux
commands inside WSL. The repository does not include native PowerShell backend provisioning.

## Android on Windows

After Android Studio has installed SDK Platform 37.0 and Platform-Tools, open PowerShell in the
repository and run:

```powershell
.\scripts\preflight.ps1 android
.\scripts\build-android.ps1
```

The debug APK is written to
`android\app\build\outputs\apk\debug\app-debug.apk`. Connect an authorized phone and use
`.\scripts\build-android.ps1 -Install` to install it. Linux and macOS users can run the matching
`.sh` helpers. See [android/README.md](android/README.md) for the manual Gradle commands.

## Technical overview

```mermaid
flowchart LR
    subgraph Wearable["XIAO ESP32-S3 wearable"]
        Mic["PDM microphone"] --> Opus["16 kHz Opus"]
        Opus --> Journal["Crash-safe SD journal"]
        Button["Hold-to-ask button"] --> Opus
        Reply["I²S speaker"]
    end

    subgraph Phone["Android gateway"]
        BLE["Encrypted BLE transport"] --> Room["Durable Room queue"]
        PhoneMic["Phone microphone (no wearable)"] --> Room
        Room --> Policy["Always / Wi-Fi / manual sync"]
    end

    subgraph Home["Self-hosted backend"]
        API["FastAPI ingest"] --> Store["PostgreSQL + object store"]
        Store --> Models["Whisper + embeddings + optional LLM"]
        Models --> Memory["Events, facts, tasks, summaries"]
        Memory --> Retrieval["Timeline, search, cited chat"]
    end

    Journal --> BLE
    Policy -->|HTTPS| API
    Retrieval -->|Optional local TTS| Room
    Room --> Reply
```

Each layer acknowledges data only after the next layer has stored the same frame or chunk. The
[architecture](docs/architecture.md), [BLE protocol](protocol/ble-v1.md), and
[HTTP protocol](protocol/http-v1.md) document the details.

## Verification

```bash
./scripts/tests/test_helpers.sh
python -m pip install -e './backend[dev]'
make backend-lint
make backend-test
make firmware-host-test
MNEMO_ENV_FILE=.env.example docker compose --env-file .env.example \
  config --no-env-resolution --quiet
```

The exact checks run and the untested hardware boundaries are recorded in
[docs/verification.md](docs/verification.md).

## Documentation

| Document | Covers |
|---|---|
| [Setup guide](docs/beginner-setup.md) | Windows Android build, Linux server setup, WSL 2, macOS, and CI artifacts |
| [Architecture](docs/architecture.md) | Components, trust boundaries, data flow, and failure handling |
| [Deployment](docs/deployment.md) | Secrets, model choices, network exposure, backups, and updates |
| [MVP scope](docs/mvp-scope.md) | Current scope, non-goals, and release gates |
| [Roadmap](docs/roadmap.md) | Planned work beyond the MVP and the constraints it must hold |
| [Threat model](docs/threat-model.md) | Sensitive-data risks and required production controls |
| [Feasibility](docs/feasibility.md) | Storage, battery, BLE, audio, and hardware assumptions |
| [Verification](docs/verification.md) | Checks that have run and checks that still need target hardware |

## Contributing and license

Issues and focused pull requests are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md), keep real
recordings and transcripts out of public reports, and use [SECURITY.md](SECURITY.md) for
vulnerabilities.

No open-source license has been selected. Public access to the repository does not grant
redistribution or commercial-use rights.
