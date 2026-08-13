<div align="center">

# Mnemo

**A local-first memory system you can wear, run, and own.**

[![CI](https://github.com/pikachugende/Mnemo/actions/workflows/ci.yml/badge.svg)](https://github.com/pikachugende/Mnemo/actions/workflows/ci.yml)
![Status](https://img.shields.io/badge/status-engineering%20MVP-E8A838)
![Architecture](https://img.shields.io/badge/architecture-local--first-2F6B5F)
![Cloud](https://img.shields.io/badge/cloud-required-no-30415D)

Capture speech on a small ESP32-S3 wearable, move it through a durable Android
gateway, and turn it into searchable, cited memories on infrastructure you control.

</div>

> [!CAUTION]
> Mnemo is an engineering MVP, not a finished consumer device or a covert recorder.
> Continuous recording has serious privacy, consent, security, and battery implications.
> Read the [feasibility](docs/feasibility.md) and [threat-model](docs/threat-model.md)
> documents before using it with real people or sensitive data.

## New to Android and Docker? Start here

You do **not** need the wearable or backend just to compile the Android app.

| What you want | Install first | Then run |
|---|---|---|
| Build an Android APK on macOS | [Android Studio](https://developer.android.com/studio), with SDK Platform 37.0 | `./scripts/build-android.sh` |
| Start the local backend | [Docker Desktop](https://www.docker.com/products/docker-desktop/), opened and running | `./scripts/setup-backend.sh` |
| Check everything without changing it | Android Studio and Docker Desktop | `./scripts/preflight.sh all` |

The helpers explain exactly what is missing, discover Android Studio's bundled JDK, generate
strong local secrets without overwriting existing files, and print the finished APK path. Read the
step-by-step [Beginner setup guide](docs/beginner-setup.md) before trying to connect a phone or
wearable. Windows and Linux instructions—and the honest limits of automation—are included there.

## Why Mnemo

Personal memory assistants should not require sending a life archive to a subscription
service. Mnemo keeps the complete path inspectable and replaceable:

- **Local by default** — self-hosted storage, transcription, embeddings, extraction, and TTS.
- **Durable by design** — microSD journaling, BLE acknowledgements, an Android Room queue,
  and idempotent HTTP ingest prevent a transient disconnect from becoming lost audio.
- **Evidence first** — timeline, search, and chat answers retain links to the underlying events.
- **Provider independent** — use bundled local adapters or compatible Whisper, embedding,
  chat, and speech endpoints.
- **Privacy controls in hardware and software** — visible recording state, a planned physical
  microphone cutoff, configurable retention, and deletion propagation.
- **Extensible memory model** — source-neutral events leave room for future calendar, mail,
  location, and desktop sources without coupling the core model to audio.

## System at a glance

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
        Room --> Policy["Always / Wi-Fi / manual sync"]
    end

    subgraph Home["Self-hosted memory backend"]
        API["FastAPI ingest"] --> Store["PostgreSQL + object store"]
        Store --> Models["Whisper + embeddings + optional LLM"]
        Models --> Memory["Events · facts · tasks · summaries"]
        Memory --> Retrieval["Timeline · search · cited chat"]
    end

    Journal --> BLE
    Policy -->|HTTPS| API
    Retrieval -->|Optional local TTS| Room
    Room --> Reply
```

Every boundary acknowledges data only after the next layer has durably committed the
same immutable frame or chunk identifier. See the full [architecture](docs/architecture.md)
and versioned [BLE](protocol/ble-v1.md) and [HTTP](protocol/http-v1.md) protocols.

## Components

| Component | What is included | Current validation |
|---|---|---|
| [`firmware/`](firmware/) | ESP-IDF capture, Opus, SD journal, secure BLE, button and speaker path | C protocol and crash-recovery host tests |
| [`android/`](android/) | Native Kotlin/Compose gateway, Room queue, background BLE, sync and memory UI | CI compiles the app and runs unit tests; device validation still required |
| [`backend/`](backend/) | FastAPI, PostgreSQL/pgvector, object storage, worker and local-model adapters | Lint, unit/integration tests, OpenAPI generation |
| [`protocol/`](protocol/) | Shared framing, control, acknowledgement and ingest contracts | Exercised by host/backend tests |

## Quick start: backend

### Prerequisites

- Docker Engine with Compose v2
- Enough RAM and disk for the transcription/embedding models you select
- A private LAN, VPN, or TLS reverse proxy for anything beyond local evaluation

### Recommended first run

```bash
./scripts/setup-backend.sh
```

The helper performs a read-only prerequisite check, creates `.env` with independent random
secrets, starts Compose, waits for health, and performs the one-time credential bootstrap. It
never replaces an existing `.env` or credential file. Credentials are written with owner-only
permissions to ignored `.mnemo/credentials.env`; move the administrator token to a password
manager and never commit either file.

Open [`http://localhost:8080/docs`](http://localhost:8080/docs) after the script succeeds. The
manual procedure, local Ollama/Speaches profiles, backup instructions, and exposure guidance are
in [docs/deployment.md](docs/deployment.md).

The default deployment keeps services on the local Docker network and binds the API to host
loopback only. It contacts no cloud model provider unless you explicitly configure an external URL.
Model weights selected for local providers are downloaded on first use.

## Build the edge components

- **Wearable:** follow the pin map, physical privacy requirements, and ESP-IDF steps in
  [firmware/README.md](firmware/README.md). Do not connect the microphone as described for
  daily use until the physical cutoff and indicator are present.
- **Android:** install Android Studio and SDK Platform 37.0, then run
  `./scripts/build-android.sh`. The APK lands at
  `android/app/build/outputs/apk/debug/app-debug.apk`; use `./scripts/build-android.sh --install`
  after enabling USB debugging. Pair through Android's companion-device flow and configure
  separate memory/device credentials.

## Verification

```bash
python -m pip install -e './backend[dev]'
make backend-lint
make backend-test
make firmware-host-test
MNEMO_ENV_FILE=.env.example docker compose --env-file .env.example \
  config --no-env-resolution --quiet
```

The checked-in verification record currently reports 14 passing backend tests, 18 generated
API paths, strict C11 host tests, Compose profile validation, an Android CI build/unit-test pass,
and checksum verification for the Gradle wrapper. Hardware, ESP-IDF link/flash, battery, RF,
acoustics, and long-running phone behavior remain explicit validation gates. See
[docs/verification.md](docs/verification.md) for the precise boundary.

## Documentation map

| Document | Use it for |
|---|---|
| [Architecture](docs/architecture.md) | Trust boundaries, data flow, storage, event model, and extension seams |
| [MVP scope](docs/mvp-scope.md) | Capabilities, non-goals, and definition of done |
| [Deployment](docs/deployment.md) | Secrets, model choices, bootstrap, backup, and updates |
| [Threat model](docs/threat-model.md) | Sensitive-data risks and required production controls |
| [Feasibility](docs/feasibility.md) | Audio, storage, battery, BLE, speaker, and hardware test assumptions |
| [Verification](docs/verification.md) | Checks actually run and checks still requiring target hardware/toolchains |
| [Beginner setup](docs/beginner-setup.md) | Install Docker/Android tools, build/install the APK, and understand each first-run credential |

## Contributing

Issues and focused pull requests are welcome. Start with [CONTRIBUTING.md](CONTRIBUTING.md),
do not attach real recordings or transcripts to public reports, and use
[SECURITY.md](SECURITY.md) for vulnerabilities.

No open-source license has been selected yet. The repository is public for inspection and
collaboration, but public visibility alone does not grant redistribution or commercial-use
rights.
