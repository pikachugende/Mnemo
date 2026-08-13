from __future__ import annotations

import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware
from sqlalchemy import text

from app import __version__
from app.api import router
from app.db import engine, initialize_database
from app.runtime import get_runtime
from app.schemas import HealthResponse
from app.settings import get_settings


@asynccontextmanager
async def lifespan(app: FastAPI):
    del app
    settings = get_settings()
    settings.validate_for_startup()
    logging.basicConfig(
        level=getattr(logging, settings.log_level.upper(), logging.INFO),
        format="%(asctime)s %(levelname)s %(name)s %(message)s",
    )
    get_runtime()
    await initialize_database()
    yield
    await engine.dispose()


app = FastAPI(
    title="Mnemo API",
    version=__version__,
    description="Self-hosted ingest and cited personal-memory API",
    lifespan=lifespan,
)
app.add_middleware(
    CORSMiddleware,
    allow_origins=[],
    allow_credentials=False,
    allow_methods=["GET", "POST", "PUT", "PATCH", "DELETE"],
    allow_headers=[
        "Authorization",
        "Content-Type",
        "Digest",
        "Idempotency-Key",
        "X-Mnemo-Metadata",
    ],
)
app.include_router(router)


@app.get("/health", response_model=HealthResponse)
async def health() -> HealthResponse:
    database_ok = False
    object_store_ok = False
    try:
        async with engine.connect() as connection:
            await connection.execute(text("SELECT 1"))
        database_ok = True
    except Exception:
        pass
    try:
        runtime = get_runtime()
        probe = runtime.store.root / ".health"
        probe.touch(exist_ok=True)
        probe.unlink(missing_ok=True)
        object_store_ok = True
    except Exception:
        pass
    ok = database_ok and object_store_ok
    return HealthResponse(
        status="ok" if ok else "degraded",
        database=database_ok,
        object_store=object_store_ok,
        version=__version__,
    )


@app.get("/")
async def root() -> dict[str, str]:
    return {"name": "Mnemo", "version": __version__, "docs": "/docs", "health": "/health"}
