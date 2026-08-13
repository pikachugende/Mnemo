#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT_DIR=$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)
TEMPLATE="$ROOT_DIR/.env.example"
OUTPUT="$ROOT_DIR/.env"
REQUESTED_TIMEZONE=""

usage() {
    cat <<'EOF'
Usage: ./scripts/setup-env.sh [--output PATH] [--timezone AREA/CITY]

Creates a private .env with fresh random database/bootstrap secrets.
An existing output file is never changed or overwritten.
EOF
}

while [ "$#" -gt 0 ]; do
    case "$1" in
        --output)
            [ "$#" -ge 2 ] || { echo "ERROR: --output needs a path" >&2; exit 2; }
            OUTPUT=$2
            shift 2
            ;;
        --timezone)
            [ "$#" -ge 2 ] || { echo "ERROR: --timezone needs an IANA name" >&2; exit 2; }
            REQUESTED_TIMEZONE=$2
            shift 2
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "ERROR: unknown option: $1" >&2
            usage >&2
            exit 2
            ;;
    esac
done

[ -f "$TEMPLATE" ] || { echo "ERROR: missing $TEMPLATE" >&2; exit 1; }

if [ -e "$OUTPUT" ]; then
    echo "OK: $OUTPUT already exists; it was left unchanged."
    exit 0
fi

random_hex() {
    if command -v openssl >/dev/null 2>&1; then
        openssl rand -hex 32
    elif [ -r /dev/urandom ]; then
        od -An -N32 -tx1 /dev/urandom | tr -d ' \n'
    else
        echo "ERROR: cannot generate cryptographically random secrets" >&2
        exit 1
    fi
}

detect_timezone() {
    if [ -n "$REQUESTED_TIMEZONE" ]; then
        printf '%s\n' "$REQUESTED_TIMEZONE"
        return
    fi
    if [ -n "${TZ:-}" ]; then
        printf '%s\n' "$TZ"
        return
    fi
    timezone_link=$(readlink /etc/localtime 2>/dev/null || true)
    case "$timezone_link" in
        *zoneinfo/*) printf '%s\n' "${timezone_link#*zoneinfo/}"; return ;;
    esac
    printf '%s\n' "UTC"
}

TIMEZONE=$(detect_timezone)
case "$TIMEZONE" in
    ""|*[!A-Za-z0-9_+./-]*)
        echo "ERROR: invalid timezone '$TIMEZONE'; use a name such as Europe/Vienna" >&2
        exit 2
        ;;
esac

DATABASE_PASSWORD=$(random_hex)
BOOTSTRAP_TOKEN=$(random_hex)
OUTPUT_DIR=$(dirname -- "$OUTPUT")
mkdir -p "$OUTPUT_DIR"
umask 077
TEMP_FILE=$(mktemp "${OUTPUT}.tmp.XXXXXX")
trap 'rm -f "$TEMP_FILE"' EXIT HUP INT TERM

while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in
        POSTGRES_PASSWORD=*)
            printf 'POSTGRES_PASSWORD=%s\n' "$DATABASE_PASSWORD"
            ;;
        MNEMO_DATABASE_URL=*)
            printf 'MNEMO_DATABASE_URL=postgresql+psycopg://mnemo:%s@postgres:5432/mnemo\n' "$DATABASE_PASSWORD"
            ;;
        MNEMO_BOOTSTRAP_TOKEN=*)
            printf 'MNEMO_BOOTSTRAP_TOKEN=%s\n' "$BOOTSTRAP_TOKEN"
            ;;
        MNEMO_TIMEZONE=*)
            printf 'MNEMO_TIMEZONE=%s\n' "$TIMEZONE"
            ;;
        *)
            printf '%s\n' "$line"
            ;;
    esac
done < "$TEMPLATE" > "$TEMP_FILE"

chmod 600 "$TEMP_FILE"
if ! ln "$TEMP_FILE" "$OUTPUT" 2>/dev/null; then
    echo "ERROR: $OUTPUT appeared while secrets were generated; nothing was overwritten." >&2
    exit 1
fi
rm -f "$TEMP_FILE"
trap - EXIT HUP INT TERM

echo "OK: created $OUTPUT with fresh secrets and mode 600."
echo "    Keep this file private; it is ignored by Git."
