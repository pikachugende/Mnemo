import base64
import hashlib
import io
import json
import wave
from array import array
from datetime import UTC, datetime, timedelta
from types import SimpleNamespace

import pytest
from fastapi import HTTPException, Request, Response
from sqlalchemy import select
from sqlalchemy.dialects import postgresql
from sqlalchemy.ext.asyncio import async_sessionmaker

from app.api import (
    _chunk_matches_metadata,
    _normalize_wav,
    bootstrap_admin,
    delete_event,
    grant_token,
    ingest_chunk,
    ingest_state,
    revoke_token,
)
from app.db import Base, make_engine
from app.models import (
    ApiToken,
    AudioChunk,
    ChunkState,
    Device,
    EventState,
    MemoryEvent,
    MemoryFact,
    Transcript,
    json_array_contains,
)
from app.pipeline import ChunkProcessor
from app.providers.embeddings import HashingEmbedder
from app.providers.llm import MemoryIntelligence
from app.providers.transcription import TranscriptionResult, TranscriptSegment, TranscriptWord
from app.schemas import ChunkMetadata, TokenGrantRequest
from app.security import Principal
from app.settings import Settings
from app.storage import ContentAddressedStore


async def stream(value: bytes):
    yield value


async def database(tmp_path, name: str):
    settings = Settings(
        env="test",
        database_url=f"sqlite+aiosqlite:///{tmp_path / name}",
        object_root=tmp_path / f"{name}-objects",
        storage_reserve_bytes=0,
    )
    engine = make_engine(settings)
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    return settings, engine, async_sessionmaker(engine, expire_on_commit=False)


@pytest.mark.asyncio
async def test_administrator_bootstrap_is_one_time(tmp_path):
    _, engine, sessions = await database(tmp_path, "bootstrap.db")
    async with sessions() as session:
        created = await bootstrap_admin("bootstrap", session)
        assert "admin" in created.scopes

        with pytest.raises(HTTPException) as error:
            await bootstrap_admin("bootstrap", session)
        assert error.value.status_code == 409
        assert len((await session.execute(select(ApiToken))).scalars().all()) == 1

        granted = await grant_token(
            TokenGrantRequest(
                label="Android UI",
                scopes=["memory:read", "memory:write", "memory:read"],
                expires_in_days=30,
            ),
            Principal("admin", frozenset({"admin"}), None),
            session,
        )
        assert granted.scopes == ["memory:read", "memory:write"]
        assert granted.token.startswith("mnemo_")
        await revoke_token(
            granted.token_id,
            Principal("admin", frozenset({"admin"}), None),
            session,
        )
        assert (await session.get(ApiToken, granted.token_id)).revoked_at is not None
    await engine.dispose()


class WavInspectingTranscriber:
    async def transcribe(self, path, content_type):
        assert content_type == "audio/wav"
        with wave.open(str(path), "rb") as reader:
            assert reader.getnchannels() == 1
            assert reader.getsampwidth() == 2
            assert reader.getframerate() == 16_000
            assert reader.getnframes() == 16_000
        return TranscriptionResult(
            text="Telefonaufnahme für den WAV-Vertrag.",
            language="de",
            language_probability=1.0,
            words=[TranscriptWord("Telefonaufnahme", 0.0, 0.5, 1.0)],
            segments=[TranscriptSegment("Telefonaufnahme für den WAV-Vertrag.", 0.0, 1.0)],
            provider="wav-contract-test",
            model="fixture-v1",
        )


@pytest.mark.asyncio
async def test_phone_pcm16_wav_ingests_and_reaches_transcription_pipeline(tmp_path):
    settings, engine, sessions = await database(tmp_path, "phone-wav.db")
    store = ContentAddressedStore(settings)
    wav = io.BytesIO()
    with wave.open(wav, "wb") as writer:
        writer.setnchannels(1)
        writer.setsampwidth(2)
        writer.setframerate(16_000)
        writer.writeframes(array("h", [800] * 16_000).tobytes())
    content = wav.getvalue()
    digest = hashlib.sha256(content).digest()
    chunk_id = "10000000-0000-0000-0000-000000000010"
    started_at = datetime.now(UTC) - timedelta(seconds=1)

    async def receive():
        return {"type": "http.request", "body": content, "more_body": False}

    request = Request(
        {
            "type": "http",
            "method": "PUT",
            "path": f"/v1/ingest/chunks/{chunk_id}",
            "headers": [(b"content-type", b"audio/wav")],
        },
        receive,
    )
    metadata = {
        "device_id": None,
        "session_id": "phone-session-1",
        "first_sequence": 0,
        "final_sequence": 0,
        "started_at": started_at.isoformat(),
        "ended_at": (started_at + timedelta(seconds=1)).isoformat(),
        "monotonic_start_us": 42_000,
        "clock_uncertainty_ms": 1_000,
        "duration_ms": 1_000,
        "codec": "wav",
        "sample_rate": 16_000,
        "channels": 1,
        "recording_kind": "ambient",
    }

    async with sessions() as session:
        device = Device(name="phone", hardware_id="phone-wav-contract")
        session.add(device)
        await session.flush()
        metadata["device_id"] = device.id
        metadata_header = base64.urlsafe_b64encode(
            json.dumps(metadata, separators=(",", ":")).encode()
        ).decode().rstrip("=")

        accepted = await ingest_chunk(
            chunk_id=chunk_id,
            request=request,
            response=Response(),
            principal=Principal("device-token", frozenset({"audio:ingest"}), device.id),
            session=session,
            runtime=SimpleNamespace(store=store),
            idempotency_key=chunk_id,
            digest_header=f"sha-256={base64.b64encode(digest).decode()}",
            metadata_header=metadata_header,
        )
        assert accepted.created is True

        chunk = await session.get(AudioChunk, chunk_id)
        assert (chunk.codec, chunk.content_type, chunk.sample_rate, chunk.channels) == (
            "wav",
            "audio/wav",
            16_000,
            1,
        )
        processor = ChunkProcessor(
            settings,
            store,
            WavInspectingTranscriber(),
            HashingEmbedder(384),
            MemoryIntelligence(settings),
        )
        event = await processor.process(session, chunk_id)
        await session.commit()
        transcript = await session.scalar(select(Transcript).where(Transcript.chunk_id == chunk_id))
        assert event is not None
        assert transcript.provider == "wav-contract-test"
        assert "WAV-Vertrag" in event.transcript
    await engine.dispose()


@pytest.mark.asyncio
async def test_ingest_state_does_not_ack_a_sequence_gap_before_zero(tmp_path):
    _, engine, sessions = await database(tmp_path, "state.db")
    async with sessions() as session:
        device = Device(name="test", hardware_id="state-device")
        session.add(device)
        await session.flush()
        started_at = datetime.now(UTC)
        session.add(
            AudioChunk(
                id="10000000-0000-0000-0000-000000000005",
                device_id=device.id,
                session_id="session",
                first_sequence=5,
                final_sequence=6,
                started_at=started_at,
                ended_at=started_at + timedelta(seconds=5),
                monotonic_start_us=5_000_000,
                duration_ms=5000,
                content_type="audio/ogg",
                sha256_hex="0" * 64,
                byte_size=1,
                object_key=f"sha256/{'0' * 64}",
            )
        )
        await session.commit()

        result = await ingest_state(
            device.id,
            Principal("token", frozenset({"device:state"}), device.id),
            session,
        )
        assert result.highest_contiguous_sequence is None
        assert result.recent_chunk_ids == ["10000000-0000-0000-0000-000000000005"]

        session.add(
            AudioChunk(
                id="10000000-0000-0000-0000-000000000000",
                device_id=device.id,
                session_id="session",
                first_sequence=0,
                final_sequence=4,
                started_at=started_at - timedelta(seconds=5),
                ended_at=started_at,
                monotonic_start_us=0,
                duration_ms=5000,
                content_type="audio/ogg",
                sha256_hex="1" * 64,
                byte_size=1,
                object_key=f"sha256/{'1' * 64}",
                state=ChunkState.DELETED,
                deleted_at=datetime.now(UTC),
            )
        )
        await session.commit()
        repaired = await ingest_state(
            device.id,
            Principal("token", frozenset({"device:state"}), device.id),
            session,
        )
        assert repaired.highest_contiguous_sequence == 6
    await engine.dispose()


def test_idempotent_chunk_replay_requires_identical_immutable_metadata():
    started_at = datetime.now(UTC)
    metadata = ChunkMetadata(
        device_id="device",
        session_id="session",
        first_sequence=0,
        final_sequence=4,
        started_at=started_at,
        ended_at=started_at + timedelta(seconds=5),
        monotonic_start_us=1,
        duration_ms=5000,
    )
    chunk = AudioChunk(
        id="10000000-0000-0000-0000-000000000000",
        device_id=metadata.device_id,
        session_id=metadata.session_id,
        first_sequence=metadata.first_sequence,
        final_sequence=metadata.final_sequence,
        started_at=metadata.started_at,
        ended_at=metadata.ended_at,
        monotonic_start_us=metadata.monotonic_start_us,
        clock_uncertainty_ms=metadata.clock_uncertainty_ms,
        duration_ms=metadata.duration_ms,
        codec=metadata.codec,
        sample_rate=metadata.sample_rate,
        channels=metadata.channels,
        recording_kind=metadata.recording_kind,
        content_type="audio/ogg",
        sha256_hex="0" * 64,
        byte_size=1,
        object_key=f"sha256/{'0' * 64}",
    )
    assert _chunk_matches_metadata(chunk, metadata)
    assert not _chunk_matches_metadata(chunk, metadata.model_copy(update={"final_sequence": 5}))


def test_postgres_json_array_filter_uses_jsonb_containment():
    statement = select(MemoryEvent.id).where(
        json_array_contains(MemoryEvent.people, "Anna", "postgresql")
    )
    compiled = str(statement.compile(dialect=postgresql.dialect()))
    assert "memory_events.people @>" in compiled
    assert "LIKE" not in compiled


@pytest.mark.asyncio
async def test_event_deletion_removes_raw_object_and_derivatives_before_success(tmp_path):
    settings, engine, sessions = await database(tmp_path, "delete.db")
    store = ContentAddressedStore(settings)
    content = b"private audio"
    digest = hashlib.sha256(content).hexdigest()
    stored = await store.put_stream(stream(content), digest)
    started_at = datetime.now(UTC) - timedelta(seconds=5)

    async with sessions() as session:
        device = Device(name="test", hardware_id="delete-device")
        session.add(device)
        await session.flush()
        chunk = AudioChunk(
            id="10000000-0000-0000-0000-000000000009",
            device_id=device.id,
            session_id="delete",
            first_sequence=0,
            final_sequence=1,
            started_at=started_at,
            ended_at=started_at + timedelta(seconds=5),
            monotonic_start_us=0,
            duration_ms=5000,
            content_type="audio/ogg",
            sha256_hex=digest,
            byte_size=len(content),
            object_key=stored.key,
            state=ChunkState.PROCESSED,
        )
        event = MemoryEvent(
            id="20000000-0000-0000-0000-000000000009",
            device_id=device.id,
            state=EventState.FINAL,
            started_at=started_at,
            ended_at=started_at + timedelta(seconds=5),
            title="Privat",
            transcript="private audio",
            summary="private",
            source_chunk_ids=[chunk.id],
        )
        prior_event = MemoryEvent(
            id="20000000-0000-0000-0000-000000000008",
            device_id=device.id,
            state=EventState.FINAL,
            started_at=started_at - timedelta(days=1),
            ended_at=started_at - timedelta(days=1) + timedelta(seconds=5),
            title="Früher",
        )
        prior_fact = MemoryFact(
            id="30000000-0000-0000-0000-000000000008",
            event_id=prior_event.id,
            subject="Schlüssel",
            predicate="liegt in",
            object_value="Flur",
            confidence=0.9,
            valid_from=prior_event.started_at,
            valid_to=event.started_at,
            observed_at=prior_event.started_at,
            evidence_quote="im Flur",
        )
        current_fact = MemoryFact(
            id="30000000-0000-0000-0000-000000000009",
            event_id=event.id,
            subject="Schlüssel",
            predicate="liegt in",
            object_value="Küche",
            confidence=0.9,
            valid_from=event.started_at,
            observed_at=event.started_at,
            supersedes_id=prior_fact.id,
            evidence_quote="in der Küche",
        )
        session.add_all(
            [
                chunk,
                prior_event,
                event,
                prior_fact,
                current_fact,
                Transcript(
                    chunk_id=chunk.id,
                    text="private audio",
                    provider="fake",
                    model="fake",
                ),
            ]
        )
        await session.commit()

        response = await delete_event(
            event.id,
            Principal("token", frozenset({"memory:write"}), None),
            session,
            SimpleNamespace(store=store),
        )
        assert response.status_code == 204
        assert not store.path_for_key(stored.key).exists()
        assert event.state == EventState.DELETED
        assert event.source_chunk_ids == []
        assert chunk.raw_audio_deleted_at is not None
        assert prior_fact.valid_to is None
        transcript = await session.scalar(
            select(Transcript).where(Transcript.chunk_id == chunk.id)
        )
        assert transcript is None
    await engine.dispose()


def test_tts_wav_is_normalized_to_pcm16_mono_16khz():
    source = io.BytesIO()
    with wave.open(source, "wb") as writer:
        writer.setnchannels(2)
        writer.setsampwidth(2)
        writer.setframerate(8000)
        writer.writeframes(array("h", [1200, -800] * 800).tobytes())

    normalized = _normalize_wav(source.getvalue())
    with wave.open(io.BytesIO(normalized), "rb") as reader:
        assert reader.getnchannels() == 1
        assert reader.getsampwidth() == 2
        assert reader.getframerate() == 16000
        assert reader.getnframes() == 1600
