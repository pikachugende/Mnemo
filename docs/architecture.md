# Architecture

## Design principles

1. **No acknowledged data loss.** Every layer uses a journal, stable identifiers, explicit acknowledgements, and retry-safe writes. Abrupt wearable power loss can lose at most the not-yet-checkpointed audio window (one second in the reference firmware).
2. **Local first.** The phone remains useful without the backend and the backend remains useful without any commercial API.
3. **Raw evidence is immutable.** Events, summaries, tasks, facts, and embeddings can be rebuilt from versioned source transcripts.
4. **Memory is temporal, not a mutable profile blob.** A fact has provenance, confidence, `valid_from`, `valid_to`, and supersession links.
5. **Answers cite evidence.** Chat returns event IDs, transcript spans, timestamps, and relevance scores.
6. **Replaceable intelligence.** Transcription, embeddings, extraction, generation, and speech synthesis use provider interfaces.

## Components

### Wearable

The XIAO ESP32-S3 Sense samples its PDM microphone at 16 kHz, mono, 16-bit. An Opus encoder emits 20 ms frames. Frames are grouped into five-second ambient chunks (up to 30 seconds for a question) with a stable `chunk_id`. The chunk is first committed to a microSD journal and then advertised for BLE transfer. A chunk is reclaimable only after the Android gateway sends a durable-store acknowledgement. Android persists a UTC anchor for the current boot session before subscribing, so delayed backlog from an observed session retains its chronology. Audio from a session the phone never observed uses receipt time and an explicit maximum uncertainty rather than claiming a false timestamp.

The button has two modes:

- short press: bookmark the current moment;
- hold: create a push-to-talk question turn. The same microphone path uploads the utterance with `kind=question`; Android fetches the backend's WAV reply, validates and converts it to 16 kHz mono PCM16, then streams it to an external MAX98357A-compatible I2S amplifier.

The reference slide switch is a master power/privacy cutoff. GPIO 2 can additionally provide a software pause input. Because the integrated Sense microphone is powered by the expansion board, GPIO 2 alone is not a hardware cutoff; a USB-proof galvanic cutoff requires an externally powered microphone or a hardware interposer. An external LED on GPIO 3 indicates recording.

### Android gateway

A Companion Device Manager association plus a connected-device foreground service owns BLE. It writes every validated frame to Room before acknowledging it. Completed chunks are materialized in app-private files and queued for WorkManager. Sync policy is one of `ALWAYS`, `WIFI_ONLY`, or `MANUAL`. The bearer token is Android-Keystore-wrapped; full database/file encryption remains a production-hardening item.

BLE collection and server synchronization are deliberately separate. Internet failure can never back-pressure the wearable until both the phone queue and wearable SD capacity are exhausted. Storage pressure is surfaced as a persistent alert.

For evaluation without a wearable, the same durable queue can accept an explicit foreground phone
capture. The core recorder writes at most 60 seconds of mono PCM16 to an app-private `.part` file,
fsyncs and atomically commits a WAV file, then creates a Room row before scheduling synchronization.
It never starts automatically or in the background, and it does not use a microphone foreground
service. The visible activity must stop or discard capture when it leaves the foreground.

### Backend

The API accepts chunk uploads with an idempotency key, hashes the received object, and publishes a durable job. The worker performs:

1. audio container validation and content-hash verification;
2. Whisper-compatible transcription with word timestamps and language detection;
3. consume optional speaker labels returned by a compatible transcription provider;
4. event boundary detection using gaps, available speaker turns, and semantic topic change;
5. structured extraction of people, topics, tasks, promises, places, facts, and reminders;
6. full-text and multilingual vector indexing;
7. temporal fact reconciliation without destructive overwrite.

PostgreSQL is the system of record. An HNSW pgvector index provides semantic candidates and a GIN full-text index provides lexical candidates; the bounded union is reranked with a transparent lexical/semantic score. Audio stays in a content-addressed filesystem volume for the MVP and can later use any S3-compatible object store.

`MemoryEvent` is the source-neutral boundary: every record has a `source_type` and typed
`source_refs`, while `device_id` is nullable for non-wearable sources. Calendar, email, location,
or desktop adapters can therefore normalize provenance into the same temporal event/fact/task
pipeline without pretending their payloads are audio chunks. Such connectors are intentionally
outside this first wearable MVP.

## Trust boundaries

```mermaid
flowchart LR
  W["Wearable\nSD journal"] -->|"paired BLE + framed CRC"| P["Android\napp-private Room/files"]
  P -->|"TLS + bearer token\nidempotent upload"| A["Self-hosted API"]
  A --> D[("PostgreSQL + pgvector")]
  A --> O[("Content-addressed audio")]
  A --> Q["Durable job queue"]
  Q --> X["Model adapters"]
  X --> D
```

The firmware requires an encrypted bonded BLE link before transferring audio or accepting control/reply writes. Application-layer authenticated encryption is still planned before production use; link encryption and Just Works pairing alone are not considered enough for sensitive audio. See `docs/threat-model.md`.

## Failure semantics

| Failure | Behavior | Recovery |
|---|---|---|
| BLE disconnect | Device continues journaling to SD | Resume from last acknowledged sequence |
| Phone process killed | Companion presence wakes service; Room is authoritative | Re-scan journal and reconnect |
| No internet | Complete chunks remain queued locally | WorkManager retries under selected policy |
| Duplicate upload | API returns the existing object/job | No duplicated transcript or memory |
| Worker crash | Leased job becomes visible again | Idempotent stage resumes |
| Model unavailable | Evidence remains stored; job enters retry/degraded state | Change provider and reprocess |
| Embedding model change | Old vectors remain versioned | Background re-index |
| Derived-data deletion | Tombstone blocks regeneration | Cascade to facts, vectors, and summaries |
