import hashlib
from datetime import UTC, datetime, timedelta

import pytest
from sqlalchemy import select
from sqlalchemy.ext.asyncio import async_sessionmaker

from app.db import Base, make_engine
from app.models import AudioChunk, ChunkState, Device, MemoryFact, MemoryTask, Transcript
from app.pipeline import ChunkProcessor
from app.providers.embeddings import HashingEmbedder
from app.providers.llm import EventEnrichment, ExtractedFact, MemoryIntelligence
from app.providers.transcription import FakeTranscriber
from app.search import hybrid_search
from app.settings import Settings
from app.storage import ContentAddressedStore


async def stream(value: bytes):
    yield value


@pytest.mark.asyncio
async def test_audio_becomes_searchable_cited_memory_and_task(tmp_path):
    settings = Settings(
        env="test",
        database_url=f"sqlite+aiosqlite:///{tmp_path / 'test.db'}",
        object_root=tmp_path / "objects",
        storage_reserve_bytes=0,
        transcription_provider="fake",
        embedding_dimensions=384,
        llm_base_url=None,
        raw_audio_retention_days=0,
    )
    engine = make_engine(settings)
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    sessions = async_sessionmaker(engine, expire_on_commit=False)
    store = ContentAddressedStore(settings)
    embedder = HashingEmbedder(384)
    processor = ChunkProcessor(
        settings,
        store,
        FakeTranscriber(),
        embedder,
        MemoryIntelligence(settings),
    )

    fixture = (
        "MNEMO_TEST_TRANSCRIPT:Ich muss morgen Brot kaufen. Die Geldbörse liegt in der Küche."
    ).encode()
    digest = hashlib.sha256(fixture).hexdigest()
    stored = await store.put_stream(stream(fixture), digest)
    start = datetime.now(UTC) - timedelta(minutes=1)

    async with sessions() as session:
        device = Device(name="test", hardware_id="test-hardware")
        session.add(device)
        await session.flush()
        session.add(
            AudioChunk(
                id="cbdd57b4-3937-4f80-9f9f-f16abc7aec30",
                device_id=device.id,
                session_id="1",
                first_sequence=0,
                final_sequence=1,
                started_at=start,
                ended_at=start + timedelta(seconds=5),
                monotonic_start_us=1000,
                duration_ms=5000,
                content_type="audio/ogg",
                sha256_hex=digest,
                byte_size=len(fixture),
                object_key=stored.key,
            )
        )
        await session.commit()

        event = await processor.process(session, "cbdd57b4-3937-4f80-9f9f-f16abc7aec30")
        await session.commit()
        assert event is not None

        chunk = await session.get(AudioChunk, "cbdd57b4-3937-4f80-9f9f-f16abc7aec30")
        transcript = await session.scalar(select(Transcript))
        tasks = (await session.execute(select(MemoryTask))).scalars().all()
        hits = await hybrid_search(session, embedder, "Wo liegt meine Geldbörse?", limit=5)

        assert chunk.state == ChunkState.PROCESSED
        assert "Geldbörse" in transcript.text
        assert any("Brot kaufen" in task.text for task in tasks)
        assert hits and hits[0][0].id == event.id
        assert hits[0][1] > 0

        retried = await processor.process(
            session,
            "cbdd57b4-3937-4f80-9f9f-f16abc7aec30",
        )
        assert retried is not None
        assert retried.id == event.id

        assert await processor.apply_raw_audio_retention(session) == 1
        await session.commit()
        assert not store.path_for_key(stored.key).exists()
        assert (await session.scalar(select(Transcript))).text == transcript.text

    await engine.dispose()


class FactIntelligence:
    EXTRACTION_VERSION = "fact-test-v1"

    async def enrich(self, transcript: str, started_at: str, ended_at: str) -> EventEnrichment:
        del started_at, ended_at
        place = "Küche" if "Küche" in transcript else "Büro"
        return EventEnrichment(
            title="Ort der Geldbörse",
            summary=transcript,
            facts=[
                ExtractedFact(
                    subject="Geldbörse",
                    predicate="liegt in",
                    object_value=place,
                    confidence=0.95,
                    evidence_quote=transcript,
                )
            ],
        )


@pytest.mark.asyncio
async def test_new_fact_supersedes_but_does_not_delete_prior_evidence(tmp_path):
    settings = Settings(
        env="test",
        database_url=f"sqlite+aiosqlite:///{tmp_path / 'facts.db'}",
        object_root=tmp_path / "objects",
        storage_reserve_bytes=0,
        transcription_provider="fake",
        llm_base_url=None,
    )
    engine = make_engine(settings)
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    sessions = async_sessionmaker(engine, expire_on_commit=False)
    store = ContentAddressedStore(settings)
    processor = ChunkProcessor(
        settings,
        store,
        FakeTranscriber(),
        HashingEmbedder(384),
        FactIntelligence(),
    )
    first_start = datetime.now(UTC) - timedelta(minutes=10)
    fixtures = [
        (
            "10000000-0000-0000-0000-000000000001",
            "MNEMO_TEST_TRANSCRIPT:Die Geldbörse liegt in der Küche.",
            first_start,
        ),
        (
            "10000000-0000-0000-0000-000000000002",
            "MNEMO_TEST_TRANSCRIPT:Die Geldbörse liegt im Büro.",
            first_start + timedelta(minutes=5),
        ),
    ]
    async with sessions() as session:
        device = Device(name="test", hardware_id="fact-hardware")
        session.add(device)
        await session.flush()
        for sequence, (chunk_id, text, started_at) in enumerate(fixtures):
            content = text.encode()
            digest = hashlib.sha256(content).hexdigest()
            stored = await store.put_stream(stream(content), digest)
            session.add(
                AudioChunk(
                    id=chunk_id,
                    device_id=device.id,
                    session_id="facts",
                    first_sequence=sequence,
                    final_sequence=sequence,
                    started_at=started_at,
                    ended_at=started_at + timedelta(seconds=5),
                    monotonic_start_us=sequence * 5_000_000,
                    duration_ms=5000,
                    content_type="audio/ogg",
                    sha256_hex=digest,
                    byte_size=len(content),
                    object_key=stored.key,
                )
            )
        await session.commit()

        for chunk_id, _, _ in fixtures:
            assert await processor.process(session, chunk_id) is not None
            await session.commit()

        # A leased job may be retried after its transcript/event were committed.
        # Re-enrichment must rebuild, not sever, the temporal supersession chain.
        second_chunk = await session.get(AudioChunk, fixtures[1][0])
        second_chunk.state = ChunkState.RETRY
        await session.commit()
        assert await processor.process(session, fixtures[1][0]) is not None
        await session.commit()

        facts = (
            (await session.execute(select(MemoryFact).order_by(MemoryFact.observed_at)))
            .scalars()
            .all()
        )
        assert [fact.object_value for fact in facts] == ["Küche", "Büro"]
        assert facts[0].valid_to.replace(tzinfo=UTC) == fixtures[1][2]
        assert facts[1].supersedes_id == facts[0].id
        assert facts[1].valid_to is None

    await engine.dispose()
