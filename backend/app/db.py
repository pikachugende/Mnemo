from __future__ import annotations

from collections.abc import AsyncIterator

from sqlalchemy import event, text
from sqlalchemy.ext.asyncio import (
    AsyncEngine,
    AsyncSession,
    async_sessionmaker,
    create_async_engine,
)
from sqlalchemy.orm import DeclarativeBase

from app.settings import Settings, get_settings


class Base(DeclarativeBase):
    pass


def make_engine(settings: Settings | None = None) -> AsyncEngine:
    settings = settings or get_settings()
    options: dict = {"pool_pre_ping": True}
    if "sqlite" not in settings.database_url:
        options.update(pool_size=10, max_overflow=20)
    engine = create_async_engine(settings.database_url, **options)
    if settings.database_url.startswith("sqlite"):

        @event.listens_for(engine.sync_engine, "connect")
        def _sqlite_pragmas(dbapi_connection, _connection_record) -> None:
            cursor = dbapi_connection.cursor()
            cursor.execute("PRAGMA foreign_keys=ON")
            cursor.execute("PRAGMA journal_mode=WAL")
            cursor.close()

    return engine


engine = make_engine()
SessionLocal = async_sessionmaker(engine, expire_on_commit=False, autoflush=False)


async def get_session() -> AsyncIterator[AsyncSession]:
    async with SessionLocal() as session:
        yield session


async def initialize_database(db_engine: AsyncEngine | None = None) -> None:
    from app import models  # noqa: F401

    db_engine = db_engine or engine
    async with db_engine.begin() as connection:
        if connection.dialect.name == "postgresql":
            await connection.execute(text("SELECT pg_advisory_xact_lock(7149073115548245077)"))
            await connection.execute(text("CREATE EXTENSION IF NOT EXISTS vector"))
        await connection.run_sync(Base.metadata.create_all)
        if connection.dialect.name == "postgresql":
            await connection.execute(
                text(
                    """
                    CREATE INDEX IF NOT EXISTS ix_memory_events_search_fts
                    ON memory_events USING gin (
                      to_tsvector(
                        'simple',
                        coalesce(title, '') || ' ' ||
                        coalesce(summary, '') || ' ' ||
                        coalesce(transcript, '')
                      )
                    )
                    """
                )
            )
