"""First-run credential bootstrap, executed inside the Mnemo API container.

Output is a small shell-readable credential file. Each credential is flushed as
soon as it is minted so an interrupted later request does not hide the admin
token that can be used for recovery.
"""

from __future__ import annotations

import json
import os
import sys
import urllib.error
import urllib.request
from typing import Any

BASE_URL = "http://127.0.0.1:8080"


def request(path: str, *, body: dict[str, Any] | None = None, token: str | None = None) -> Any:
    data = json.dumps(body).encode() if body is not None else None
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request_value = urllib.request.Request(
        f"{BASE_URL}{path}", data=data, headers=headers, method="POST"
    )
    try:
        with urllib.request.urlopen(request_value, timeout=20) as response:
            return json.load(response)
    except urllib.error.HTTPError as exc:
        detail = exc.read().decode(errors="replace")
        if exc.code == 409 and path == "/v1/admin/bootstrap":
            raise RuntimeError(
                "This backend was already bootstrapped. Its tokens cannot be recovered. "
                "Keep using the existing .mnemo/credentials.env, or use an existing admin "
                "token to create replacements. Do not delete Docker data unless you accept "
                "losing every stored memory."
            ) from exc
        raise RuntimeError(f"{path} failed with HTTP {exc.code}: {detail}") from exc
    except urllib.error.URLError as exc:
        raise RuntimeError(f"cannot reach the API at {BASE_URL}: {exc.reason}") from exc


def emit(name: str, value: str) -> None:
    # API tokens and UUIDs are URL-safe, but JSON quoting is also valid shell
    # syntax for these values and avoids accidental whitespace interpretation.
    print(f"{name}={json.dumps(value)}", flush=True)


def main() -> int:
    bootstrap_token = os.environ.get("MNEMO_BOOTSTRAP_TOKEN", "")
    if not bootstrap_token:
        print("ERROR: MNEMO_BOOTSTRAP_TOKEN is missing in the API container", file=sys.stderr)
        return 1

    bootstrap_request = urllib.request.Request(
        f"{BASE_URL}/v1/admin/bootstrap",
        data=b"",
        headers={"X-Mnemo-Bootstrap-Token": bootstrap_token},
        method="POST",
    )
    try:
        with urllib.request.urlopen(bootstrap_request, timeout=20) as response:
            admin = json.load(response)
    except urllib.error.HTTPError as exc:
        exc.read()
        if exc.code == 409:
            print(
                "ERROR: Backend already initialized, but no local credential file was found. "
                "Tokens cannot be recovered; use an existing admin token to mint replacements. "
                "Do not erase Docker volumes unless you accept losing all memories.",
                file=sys.stderr,
            )
            return 2
        print(f"ERROR: administrator bootstrap failed with HTTP {exc.code}", file=sys.stderr)
        return 1
    except urllib.error.URLError as exc:
        print(f"ERROR: cannot reach {BASE_URL}: {exc.reason}", file=sys.stderr)
        return 1

    print("# Mnemo first-run credentials — KEEP PRIVATE; never commit this file.")
    emit("MNEMO_BROWSER_URL", "http://localhost:8080")
    emit("MNEMO_ADMIN_TOKEN", admin["token"])

    try:
        memory = request(
            "/v1/admin/tokens",
            body={
                "label": "Android memory access",
                "scopes": ["memory:read", "memory:write"],
            },
            token=admin["token"],
        )
        emit("MNEMO_MEMORY_TOKEN", memory["token"])

        device = request(
            "/v1/devices",
            body={"name": "My Mnemo", "hardware_id": "mnemo-xiao-001"},
            token=admin["token"],
        )
        emit("MNEMO_DEVICE_ID", device["device_id"])
        emit("MNEMO_DEVICE_TOKEN", device["token"])
        emit("MNEMO_SETUP_COMPLETE", "yes")
    except RuntimeError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        print(
            "ERROR: The partial output still contains the administrator token. "
            "Keep it private; it can be used to finish setup manually.",
            file=sys.stderr,
        )
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
