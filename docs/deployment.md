# Self-hosted deployment

## First start

For a first Linux server installation, run:

```bash
./scripts/setup-backend.sh
```

Provision and recover the backend from the trusted server terminal. Mnemo deliberately does not
offer a web setup page: the host operator already controls the environment, containers, database,
and volumes, while a browser-based first-admin claim would create an unnecessary network attack
surface.

It checks prerequisites, generates independent secrets without replacing existing files, waits for
health, and stores one-time credentials in ignored `.mnemo/credentials.env`. See the
[setup guide](beginner-setup.md) for Windows, WSL 2, Linux, and macOS prerequisites. Operators who
need full control can follow the manual procedure below.

1. Install Docker Engine/Compose on the NAS or Linux host.
2. Copy `.env.example` to `.env`.
3. Generate independent random values for `POSTGRES_PASSWORD` and `MNEMO_BOOTSTRAP_TOKEN`. Do not use the examples.
4. Select transcription:
   - `MNEMO_TRANSCRIPTION_PROVIDER=local` downloads/runs the chosen faster-whisper model inside the worker;
   - `compatible` points to an existing Whisper/OpenAI-compatible endpoint.
5. Run `docker compose up --build -d`.
6. Call `POST /v1/admin/bootstrap` once with the `X-Mnemo-Bootstrap-Token` header and store the returned admin token in a password manager. The API permanently rejects later bootstrap attempts after any administrator has been created; recovery from a lost admin token therefore requires an explicit database administration procedure. Rotate the bootstrap secret after the first call as defense in depth.
7. Use `POST /v1/admin/tokens` to mint a separate Android memory token with
   `memory:read` and `memory:write`; the raw token is returned only in that response.
8. Enroll the Android gateway with `POST /v1/devices`; this returns its separate,
   device-bound upload/state token.

The model is selected through `MNEMO_WHISPER_MODEL`. Typical faster-whisper identifiers include `small`, `medium`, `large-v3`, and `large-v3-turbo`; the right choice depends on available CPU/GPU/RAM and must be benchmarked on the target NAS.

The example configuration also selects the bundled `sentence_transformers` adapter with
`intfloat/multilingual-e5-small` for local multilingual semantic retrieval. Its weights share the
persistent model cache. Set `MNEMO_EMBEDDING_PROVIDER=hashing` only when a download-free but
primarily lexical baseline is preferable.

Set `MNEMO_TIMEZONE` to the user's IANA timezone. Day/week boundaries and summary timestamps use
that zone while stored event instants remain timezone-aware.

## Local extraction and chat model

Without an LLM URL, Mnemo still stores transcripts, extracts conservative task patterns, searches,
and returns evidence excerpts. To enable richer facts/summaries and fluent cited answers without a
subscription, start the optional local Ollama profile:

```bash
docker compose --profile llm up -d ollama
docker compose exec ollama ollama pull qwen3:4b
```

Then set `MNEMO_LLM_BASE_URL=http://ollama:11434/v1` and
`MNEMO_LLM_MODEL=qwen3:4b`, and restart `api` and `worker`. A larger local model can be selected on
better hardware; any compatible endpoint can be used instead.

## Local TTS for wearable answers

The optional `speech` Compose profile runs the OpenAI-compatible Speaches CPU server. Start it
locally with:

```bash
docker compose --profile speech up -d speech
export SPEACHES_BASE_URL=http://127.0.0.1:8000
uvx speaches-cli registry ls --task text-to-speech
uvx speaches-cli model download <chosen-model-id>
```

For German, select a Piper voice shown by the registry; Kokoro is small and natural but its
official language set does not currently include German. Then configure:

```dotenv
MNEMO_TTS_BASE_URL=http://speech:8000/v1
MNEMO_TTS_MODEL=<chosen-model-id>
MNEMO_TTS_VOICE=<voice-id-required-by-that-model>
```

Restart `api` and `worker`. Mnemo normalizes compatible PCM WAV output to 16 kHz mono PCM16 before
the Android gateway streams it to the wearable. The model is downloaded once and then runs locally;
no subscription is required. Any other OpenAI-compatible TTS endpoint can replace this profile.

The example follows the upstream-documented Speaches `latest-cpu` image tag. After validating a
specific deployment, pin both optional model containers to tested immutable digests before relying
on unattended upgrades.

## Network exposure

The example binds port 8080 to `127.0.0.1` by default. Keep it on loopback for local setup. For real
phone access, put it behind a TLS reverse proxy whose certificate Android trusts. The app requires
HTTPS even across WireGuard, Tailscale, or another private VPN. Use a VPN as an additional
reachability control, not as a replacement for TLS, and do not forward port 8080 directly from the
internet. `MNEMO_API_BIND` can change the host bind only after that network design is in place.
Restrict model endpoints to the private Docker/LAN network.

## Backup

Back up all three named volumes together while writes are quiesced, or use consistent PostgreSQL and object-store snapshots. A logical baseline:

```bash
docker compose exec -T postgres pg_dump -U mnemo -Fc mnemo > mnemo-db.dump
docker run --rm -v mnemo_object-data:/source:ro -v "$PWD/backups:/backup" alpine \
  tar -C /source -czf /backup/mnemo-objects.tgz .
```

Encrypt backups and test restore regularly. Audio-object and database snapshots must represent the same recovery window. Deletion in already-created offline backups follows the backup-retention policy; document that limitation to users.

## Update

Create a backup, pull/copy the new repository, then run `docker compose up --build -d`. Schema changes should use Alembic migrations before the project leaves MVP; the current first-start schema is created idempotently from SQLAlchemy metadata.
