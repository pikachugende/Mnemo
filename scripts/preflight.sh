#!/bin/sh
set -u

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT_DIR=$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)
. "$SCRIPT_DIR/lib/common.sh"

TARGET=${1:-all}
ERRORS=0

usage() {
    cat <<'EOF'
Usage: ./scripts/preflight.sh [backend|android|all]

Checks prerequisites without installing or changing anything.
EOF
}

ok() { printf '  [OK] %s\n' "$*"; }
warn() { printf '  [!!] %s\n' "$*"; }
fail() { printf '  [X]  %s\n' "$*"; ERRORS=$((ERRORS + 1)); }

case "$TARGET" in
    backend|android|all) ;;
    -h|--help) usage; exit 0 ;;
    *) echo "ERROR: choose backend, android, or all" >&2; usage >&2; exit 2 ;;
esac

check_backend() {
    echo "Backend (Docker)"
    if ! command -v docker >/dev/null 2>&1; then
        fail "Docker is missing. Install Docker Engine with Compose v2, then rerun this check."
        return
    fi
    ok "Docker command found"

    if docker compose version >/dev/null 2>&1; then
        ok "Docker Compose v2 found"
    else
        fail "'docker compose' is unavailable. Install the Compose v2 plugin or update Docker Desktop."
    fi

    if docker info >/dev/null 2>&1; then
        ok "Docker engine is running"
    else
        fail "Docker is installed but not running. Start the Docker service or open Docker Desktop."
    fi

    if command -v curl >/dev/null 2>&1; then
        ok "curl found (used for the health check)"
    else
        fail "curl is missing. Install curl before running the backend setup helper."
    fi

    free_kb=$(df -Pk "$ROOT_DIR" 2>/dev/null | awk 'NR == 2 {print $4}')
    if [ -n "${free_kb:-}" ] && [ "$free_kb" -lt 12582912 ] 2>/dev/null; then
        warn "Less than 12 GiB is free. Docker images and local models may exhaust the disk."
    elif [ -n "${free_kb:-}" ]; then
        ok "At least 12 GiB of disk space is free"
    fi
}

check_android() {
    echo "Android APK build"
    java_home=$(mnemo_find_java_home 2>/dev/null || true)
    if [ -z "$java_home" ]; then
        fail "Java is missing. Install Android Studio; its bundled JDK is detected automatically."
    else
        java_major=$(mnemo_java_major "$java_home" 2>/dev/null || true)
        if [ -n "$java_major" ] && [ "$java_major" -ge 17 ] 2>/dev/null; then
            ok "JDK $java_major found at $java_home"
        else
            fail "Java at $java_home is too old or unreadable; JDK 17 or newer is required."
        fi
    fi

    sdk_root=$(mnemo_find_android_sdk "$ROOT_DIR/android/local.properties" 2>/dev/null || true)
    if [ -z "$sdk_root" ]; then
        fail "Android SDK not found. Open Android Studio > Settings > Android SDK and install it."
        return
    fi
    ok "Android SDK found at $sdk_root"

    if [ -f "$sdk_root/platforms/android-37.0/android.jar" ]; then
        ok "Android SDK Platform 37.0 is installed"
    elif [ -f "$sdk_root/platforms/android-37/android.jar" ]; then
        ok "Android SDK Platform 37 is installed"
    else
        fail "SDK Platform 37.0 is missing. In Android Studio > SDK Manager, install 'Android SDK Platform 37.0'."
    fi

    if [ -x "$sdk_root/platform-tools/adb" ]; then
        ok "Android platform-tools/adb found"
    else
        warn "adb is missing. Install Android SDK Platform-Tools to install the APK from Terminal."
    fi
}

case "$TARGET" in
    backend) check_backend ;;
    android) check_android ;;
    all) check_backend; echo; check_android ;;
esac

echo
if [ "$ERRORS" -eq 0 ]; then
    echo "READY: all required $TARGET checks passed."
    exit 0
fi

echo "NOT READY: $ERRORS required check(s) failed. Fix the [X] lines, then rerun this command."
exit 1
