# Verification record

Verified in the delivery workspace:

| Check | Result |
|---|---|
| Python bytecode/OpenAPI generation | pass; 18 API paths generated |
| Ruff (`E,F,I,UP,B,ASYNC`) | pass |
| Backend tests | 15 passed |
| C11 protocol encoder/CRC host test | pass with `-Wall -Wextra -Werror` |
| Ogg writer and unclean-shutdown repair host test | pass with valid page CRC/EOS |
| Docker Compose static validation | pass for default, `speech`, `llm`, and combined profiles |
| Android app compilation/unit tests | 33 passed; run in GitHub Actions with JDK 17 and Android SDK 37.0, and locally on macOS |
| Android instrumentation test compilation | pass; `assembleDebugAndroidTest` compiles the setup/chat, Room migration, and phone-recording recovery suites |
| Beginner setup helpers | pass; POSIX syntax, random-secret substitution, invalid-input rejection, and no-overwrite behavior |
| macOS Android shell helper | pass with Android Studio JBR, SDK Platform 37.0, unit tests, and debug APK assembly |
| Windows Android PowerShell helper | pass in GitHub Actions on `windows-latest`; preflight, unit tests, and debug APK assembly |
| Gradle wrapper JAR | official SHA-256 `497c8c2a…194a9c7`; pass |
| Gradle 9.5.0 distribution pin | published SHA-256 `553c78f5…d6b746`; configured |
| Hallmark UI audit log | valid JSON; pre-emit scores P5/H4/E4/S5/R5/V5 |
| Key light-theme contrast pairs | all at least 5.35:1; normal-text AA pass |

Reproduce from the repository root:

```bash
make backend-lint
make backend-test
make firmware-host-test
MNEMO_ENV_FILE=.env.example docker compose --env-file .env.example \
  config --no-env-resolution --quiet
MNEMO_ENV_FILE=.env.example docker compose --env-file .env.example \
  --profile speech --profile llm \
  config --no-env-resolution --quiet
```

Not verified in this workspace:

- Android compilation/tests were not available in the original local delivery workspace because
  JDK 17 and Android SDK were absent. The repository's GitHub Actions workflow has since compiled
  the app and passed `testDebugUnitTest`. The complete official Gradle 9.5 wrapper is included and
  its JAR/distribution checksums were verified against Gradle's published SHA-256 values.
- Full ESP-IDF firmware link/flash: ESP-IDF is not installed here.
- Container image build/start: the Docker CLI is present, but its daemon is not running.
- Android instrumentation tests compile but have never been executed. Running them needs a
  connected device or emulator, which CI does not provide.
- BLE throughput, Android background survival, phone microphone capture on physical Android
  devices, battery duration, RF, SD brownout, microphone WER, speaker acoustics, and the physical
  privacy cutoff: these require the target phone/server and assembled wearable.

These are validation boundaries, not hidden passes. Follow `docs/feasibility.md` before treating
the wearable as daily-ready or the system as security-hardened.
