from __future__ import annotations

import contextlib
import importlib.util
import io
import json
import os
from pathlib import Path
from typing import Any
from urllib.request import Request

SCRIPT_PATH = Path(__file__).parents[1] / "bootstrap.py"
SPEC = importlib.util.spec_from_file_location("mnemo_bootstrap", SCRIPT_PATH)
assert SPEC is not None and SPEC.loader is not None
bootstrap = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(bootstrap)


RESPONSES: dict[str, dict[str, Any]] = {
    "/v1/admin/bootstrap": {
        "token": "admin-token",
        "scopes": ["admin"],
    },
    "/v1/admin/tokens": {
        "token_id": "memory-id",
        "token": "memory-token",
        "scopes": ["memory:read", "memory:write"],
        "expires_at": None,
    },
    "/v1/devices": {
        "device_id": "device-id",
        "token": "device-token",
        "scopes": ["audio:ingest", "device:state"],
    },
}


def main() -> None:
    calls: list[Request] = []

    def fake_urlopen(request: Request, timeout: int) -> io.BytesIO:
        assert timeout == 20
        calls.append(request)
        path = request.full_url.removeprefix(bootstrap.BASE_URL)
        return io.BytesIO(json.dumps(RESPONSES[path]).encode())

    old_urlopen = bootstrap.urllib.request.urlopen
    old_token = os.environ.get("MNEMO_BOOTSTRAP_TOKEN")
    try:
        bootstrap.urllib.request.urlopen = fake_urlopen
        os.environ["MNEMO_BOOTSTRAP_TOKEN"] = "bootstrap-secret"
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            assert bootstrap.main() == 0
    finally:
        bootstrap.urllib.request.urlopen = old_urlopen
        if old_token is None:
            os.environ.pop("MNEMO_BOOTSTRAP_TOKEN", None)
        else:
            os.environ["MNEMO_BOOTSTRAP_TOKEN"] = old_token

    result = output.getvalue()
    assert 'MNEMO_ADMIN_TOKEN="admin-token"' in result
    assert 'MNEMO_MEMORY_TOKEN="memory-token"' in result
    assert 'MNEMO_DEVICE_ID="device-id"' in result
    assert 'MNEMO_DEVICE_TOKEN="device-token"' in result
    assert 'MNEMO_SETUP_COMPLETE="yes"' in result

    assert [call.full_url.removeprefix(bootstrap.BASE_URL) for call in calls] == [
        "/v1/admin/bootstrap",
        "/v1/admin/tokens",
        "/v1/devices",
    ]
    assert calls[0].get_header("X-mnemo-bootstrap-token") == "bootstrap-secret"
    assert calls[1].get_header("Authorization") == "Bearer admin-token"
    assert json.loads(calls[1].data) == {
        "label": "Android memory access",
        "scopes": ["memory:read", "memory:write"],
    }
    assert json.loads(calls[2].data) == {
        "name": "My Mnemo",
        "hardware_id": "mnemo-xiao-001",
    }
    print("Credential bootstrap flow test passed.")


if __name__ == "__main__":
    main()
