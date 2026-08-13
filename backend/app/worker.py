from __future__ import annotations

import asyncio
import logging
import os
import socket
import uuid

from app.db import SessionLocal, engine, initialize_database
from app.jobs import claim, complete, fail
from app.models import AudioChunk, ChunkState, ProcessingJob
from app.runtime import get_runtime
from app.settings import get_settings

log = logging.getLogger(__name__)


async def run() -> None:
    settings = get_settings()
    settings.validate_for_startup()
    logging.basicConfig(
        level=getattr(logging, settings.log_level.upper(), logging.INFO),
        format="%(asctime)s %(levelname)s %(name)s %(message)s",
    )
    await initialize_database()
    runtime = get_runtime()
    worker_id = f"{socket.gethostname()}:{os.getpid()}:{uuid.uuid4().hex[:8]}"
    log.info("worker_started id=%s", worker_id)
    idle_rounds = 0
    try:
        while True:
            async with SessionLocal() as session:
                job = await claim(session, worker_id=worker_id, settings=settings)
                await session.commit()
                if job is None:
                    idle_rounds += 1
                    if idle_rounds % 30 == 0:
                        finalized = await runtime.processor.finalize_stale_events(session)
                        if finalized:
                            await session.commit()
                            log.info("finalized_stale_events count=%d", finalized)
                    if idle_rounds == 1 or idle_rounds % 3600 == 0:
                        purged = await runtime.processor.apply_raw_audio_retention(session)
                        if purged:
                            await session.commit()
                            log.info("raw_audio_retention_applied count=%d", purged)
                    await asyncio.sleep(settings.worker_poll_seconds)
                    continue
                idle_rounds = 0
                job_id = job.id
                try:
                    if job.kind == "process_chunk":
                        await runtime.processor.process(session, str(job.payload["chunk_id"]))
                    else:
                        raise ValueError(f"Unsupported job kind {job.kind!r}")
                    job = await session.get(ProcessingJob, job_id)
                    if job is not None:
                        await complete(session, job)
                    await session.commit()
                    log.info("job_complete id=%s kind=%s", job_id, job.kind if job else "unknown")
                except asyncio.CancelledError:
                    raise
                except Exception as exc:
                    await session.rollback()
                    job = await session.get(ProcessingJob, job_id)
                    if job is not None:
                        await fail(session, job, exc, settings)
                        chunk_id = job.payload.get("chunk_id")
                        if chunk_id:
                            chunk = await session.get(AudioChunk, str(chunk_id))
                            if chunk and chunk.state != ChunkState.DELETED:
                                chunk.state = ChunkState.RETRY
                                chunk.processing_error = f"{type(exc).__name__}: {exc}"[:8000]
                        await session.commit()
                    log.exception("job_failed id=%s", job_id)
    finally:
        await engine.dispose()


if __name__ == "__main__":
    asyncio.run(run())
