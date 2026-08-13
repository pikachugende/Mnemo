from __future__ import annotations

import hashlib
import secrets
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Annotated

from fastapi import Depends, Header, HTTPException, status
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession
from sqlalchemy.orm import selectinload

from app.db import get_session
from app.models import ApiToken, Device

bearer = HTTPBearer(auto_error=False)


def hash_token(token: str) -> bytes:
    return hashlib.sha256(token.encode("utf-8")).digest()


def new_token() -> str:
    return f"mnemo_{secrets.token_urlsafe(32)}"


@dataclass(frozen=True)
class Principal:
    token_id: str
    scopes: frozenset[str]
    device_id: str | None

    def require(self, scope: str) -> None:
        if "admin" not in self.scopes and scope not in self.scopes:
            raise HTTPException(status.HTTP_403_FORBIDDEN, f"Token lacks {scope!r} scope")


async def current_principal(
    credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(bearer)],
    session: Annotated[AsyncSession, Depends(get_session)],
) -> Principal:
    if credentials is None or credentials.scheme.lower() != "bearer":
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Missing bearer token")
    query = (
        select(ApiToken)
        .options(selectinload(ApiToken.device))
        .outerjoin(Device, ApiToken.device_id == Device.id)
        .where(ApiToken.token_hash == hash_token(credentials.credentials))
    )
    token = (await session.execute(query)).scalar_one_or_none()
    now = datetime.now(UTC)
    expires_at = token.expires_at if token is not None else None
    if expires_at is not None and expires_at.tzinfo is None:
        expires_at = expires_at.replace(tzinfo=UTC)
    if (
        token is None
        or token.revoked_at is not None
        or (expires_at is not None and expires_at <= now)
        or (token.device is not None and token.device.revoked_at is not None)
    ):
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Invalid or expired token")
    return Principal(token.id, frozenset(token.scopes), token.device_id)


def require_scope(scope: str):
    async def dependency(
        principal: Annotated[Principal, Depends(current_principal)],
    ) -> Principal:
        principal.require(scope)
        return principal

    return dependency


async def require_bootstrap_token(
    x_mnemo_bootstrap_token: str | None = Header(default=None),
) -> str:
    from app.settings import get_settings

    expected = get_settings().bootstrap_token
    if x_mnemo_bootstrap_token is None or not secrets.compare_digest(
        x_mnemo_bootstrap_token, expected
    ):
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Invalid bootstrap token")
    return x_mnemo_bootstrap_token
