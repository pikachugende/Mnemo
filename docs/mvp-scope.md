# MVP scope and acceptance criteria

## Vertical MVP

- Record 16 kHz mono audio on the XIAO ESP32-S3 Sense.
- Encode Opus frames and commit them to a recoverable SD journal.
- Stream/replay chunks over a versioned BLE protocol with acknowledgements.
- Persist on Android before acknowledging and recover after process/device restart.
- Support always, unmetered/Wi-Fi-only, and manual server synchronization.
- Idempotently ingest audio into a self-hosted API.
- Transcribe through either a built-in local Whisper model or a configured compatible server.
- Split transcripts into events and extract summaries, people, topics, tasks, places, facts, and reminders.
- Search by keyword, time, person, topic, and semantic similarity.
- Answer memory questions with explicit event/transcript citations.
- Produce day/week summaries and list open tasks.
- Record a push-to-talk question and play a backend-generated answer when a TTS provider is configured.

## Non-goals for the first hardware build

- Covert recording.
- Guaranteed 24-hour battery life without measurement.
- Medical, safety-critical, or evidentiary guarantees.
- Perfect speaker identity.
- Full-duplex audio or acoustic echo cancellation.
- Camera, location, calendar, mail, health, or desktop capture.
- Multi-user SaaS billing or a required cloud account.

Some of these are deliberately excluded from the first hardware build rather than rejected
outright. `docs/roadmap.md` tracks the ones that are planned for later, including speaker
attribution and calendar, mail, and desktop sources. An item appearing there does not move it into
the scope above.

## Target definition of done

These are release gates, not claims that every hardware-dependent gate was run in this delivery.
See `docs/verification.md` for the exact executed checks and remaining validation boundaries.

1. Backend unit/integration tests pass with deterministic fake model adapters.
2. A generated audio fixture travels through ingest, transcript, event, search, and cited chat.
3. Android unit tests prove frame validation, resume, idempotent persistence, and all sync policies.
4. Firmware host tests prove frame encoding/decoding, journal recovery, CRC rejection, and ack reclaim rules.
5. Android and firmware build in documented toolchains.
6. Docker Compose starts from an empty data directory and includes health checks and backup/restore instructions.
7. A manual hardware test records, disconnects, reconnects, catches up, asks a question, and plays a reply.
