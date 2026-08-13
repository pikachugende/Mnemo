#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT_DIR=$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)
. "$SCRIPT_DIR/lib/common.sh"

INSTALL=0
RUN_TESTS=1
DEVICE_SERIAL=""

usage() {
    cat <<'EOF'
Usage: ./scripts/build-android.sh [--install] [--device SERIAL] [--skip-tests]

Builds the debug APK with Android Studio's bundled JDK when available.
  --install        install/update the APK on one connected phone/emulator
  --device SERIAL  choose a device when more than one is connected
  --skip-tests     build without unit tests (faster, less assurance)
EOF
}

while [ "$#" -gt 0 ]; do
    case "$1" in
        --install) INSTALL=1; shift ;;
        --device)
            [ "$#" -ge 2 ] || { echo "ERROR: --device needs an adb serial" >&2; exit 2; }
            INSTALL=1
            DEVICE_SERIAL=$2
            shift 2
            ;;
        --skip-tests) RUN_TESTS=0; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "ERROR: unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done

"$SCRIPT_DIR/preflight.sh" android

JAVA_HOME=$(mnemo_find_java_home)
export JAVA_HOME
SDK_ROOT=$(mnemo_find_android_sdk "$ROOT_DIR/android/local.properties")
export ANDROID_SDK_ROOT="$SDK_ROOT"
export ANDROID_HOME="$SDK_ROOT"

if [ ! -f "$ROOT_DIR/android/local.properties" ]; then
    escaped_sdk=$(mnemo_escape_properties_value "$SDK_ROOT")
    umask 077
    printf 'sdk.dir=%s\n' "$escaped_sdk" > "$ROOT_DIR/android/local.properties"
    echo "Created ignored android/local.properties for this machine."
fi

echo
echo "Building Mnemo with JDK $(mnemo_java_major "$JAVA_HOME") and SDK $SDK_ROOT"
cd "$ROOT_DIR/android"
if [ "$RUN_TESTS" -eq 1 ]; then
    ./gradlew --no-daemon --stacktrace testDebugUnitTest assembleDebug
else
    ./gradlew --no-daemon --stacktrace assembleDebug
fi

APK="$ROOT_DIR/android/app/build/outputs/apk/debug/app-debug.apk"
if [ ! -f "$APK" ]; then
    echo "ERROR: Gradle reported success, but the expected APK is missing: $APK" >&2
    exit 1
fi

echo
echo "SUCCESS: APK created"
echo "  $APK"

if [ "$INSTALL" -eq 0 ]; then
    echo "Install later with: ./scripts/build-android.sh --install"
    exit 0
fi

ADB="$SDK_ROOT/platform-tools/adb"
if [ ! -x "$ADB" ]; then
    echo "ERROR: adb is missing. Install Android SDK Platform-Tools in SDK Manager." >&2
    exit 1
fi

if [ -z "$DEVICE_SERIAL" ]; then
    device_list=$($ADB devices | awk 'NR > 1 && $2 == "device" {print $1}')
    device_count=$(printf '%s\n' "$device_list" | awk 'NF {count++} END {print count + 0}')
    case "$device_count" in
        0)
            echo "ERROR: no authorized phone/emulator found." >&2
            echo "Enable USB debugging, connect the phone, unlock it, and accept the RSA prompt." >&2
            exit 1
            ;;
        1) DEVICE_SERIAL=$device_list ;;
        *)
            echo "ERROR: multiple devices are connected:" >&2
            printf '%s\n' "$device_list" >&2
            echo "Rerun with --device SERIAL" >&2
            exit 1
            ;;
    esac
fi

if ! "$ADB" -s "$DEVICE_SERIAL" get-state 2>/dev/null | grep -q '^device$'; then
    echo "ERROR: adb device '$DEVICE_SERIAL' is not connected and authorized." >&2
    exit 1
fi

"$ADB" -s "$DEVICE_SERIAL" install -r "$APK"
echo "SUCCESS: Mnemo was installed on $DEVICE_SERIAL."
