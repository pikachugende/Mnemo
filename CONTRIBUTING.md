# Contributing to Mnemo

Mnemo spans embedded C, Android/Kotlin, Python, storage, and physical privacy controls. Focused
changes with clear tests are easier to review than broad rewrites.

## Before opening an issue

- Search existing issues and the [project documentation](docs/).
- Remove names, voices, transcripts, tokens, device identifiers, network addresses, and other
  personal data from logs and fixtures.
- Report security-sensitive behavior privately as described in [SECURITY.md](SECURITY.md).
- Separate observed behavior from hardware or battery estimates.

## Development setup

The [setup guide](docs/beginner-setup.md) starts with Windows for Android development and Linux for
the backend. Windows users can check the Android toolchain with
`.\scripts\preflight.ps1 android`. Linux and macOS users can run `./scripts/preflight.sh all`.

Backend checks require Python 3.11 to 3.14:

```bash
python -m venv .venv
source .venv/bin/activate
python -m pip install -e './backend[dev]'
make backend-lint
make backend-test
```

Portable firmware checks require a C11 compiler:

```bash
make firmware-host-test
```

The Android application uses JDK 17+, Android SDK Platform 37.0, and the checked-in Gradle wrapper.
On Windows PowerShell:

```powershell
.\scripts\build-android.ps1
```

On Linux or macOS:

```bash
cd android
./gradlew testDebugUnitTest
```

Building and flashing the wearable additionally requires ESP-IDF. Follow
[firmware/README.md](firmware/README.md) instead of inferring a pin map.

## Change guidelines

- Keep local-only behavior as the default. Any external provider or telemetry must be an
  explicit, documented opt-in.
- Treat transcripts and model output as untrusted input.
- Preserve the durability rule: acknowledge only after the next layer has committed data.
- Version incompatible BLE or HTTP changes and update both implementation and protocol docs.
- Add deterministic tests; never commit personal audio as a fixture.
- Document migrations, retention effects, and deletion behavior for data-model changes.
- Do not weaken visible recording, consent, encryption, or credential boundaries for convenience.

## Pull requests

Explain the problem, trade-offs, privacy or security impact, and checks run. Keep generated files
and unrelated formatting out of the change. A pull request is ready when applicable CI passes and
hardware-only checks are clearly marked as pending instead of being treated as passed.

By contributing, you confirm that you have the right to submit the work. No project-wide license
has been selected; maintainers may ask for explicit licensing terms before accepting substantial
contributions.
