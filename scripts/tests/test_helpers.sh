#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT_DIR=$(CDPATH= cd -- "$SCRIPT_DIR/../.." && pwd)
TEMP_DIR=$(mktemp -d "${TMPDIR:-/tmp}/mnemo-helper-test.XXXXXX")
trap 'rm -rf "$TEMP_DIR"' EXIT HUP INT TERM

for script in "$ROOT_DIR"/scripts/*.sh "$ROOT_DIR"/scripts/lib/*.sh "$ROOT_DIR"/scripts/tests/*.sh; do
    sh -n "$script"
done

em_dash=$(printf '\342\200\224')
if git -C "$ROOT_DIR" grep -n -I "$em_dash" -- .; then
    echo "ERROR: tracked text contains a Unicode em dash" >&2
    exit 1
fi

generated="$TEMP_DIR/generated.env"
TZ=America/New_York "$ROOT_DIR/scripts/setup-env.sh" --output "$generated" >/dev/null

grep -q '^MNEMO_TIMEZONE=America/New_York$' "$generated"
grep -Eq '^POSTGRES_PASSWORD=[0-9a-f]{64}$' "$generated"
grep -Eq '^MNEMO_BOOTSTRAP_TOKEN=[0-9a-f]{64}$' "$generated"
grep -Eq '^MNEMO_DATABASE_URL=postgresql\+psycopg://mnemo:[0-9a-f]{64}@postgres:5432/mnemo$' "$generated"
if grep -q 'CHANGE_ME' "$generated"; then
    echo "ERROR: setup-env left a secret placeholder behind" >&2
    exit 1
fi

before_hash=$(cksum "$generated")
"$ROOT_DIR/scripts/setup-env.sh" --output "$generated" >/dev/null
after_hash=$(cksum "$generated")
[ "$before_hash" = "$after_hash" ] || { echo "ERROR: existing env was changed" >&2; exit 1; }

marker="$TEMP_DIR/existing.env"
printf 'DO_NOT_TOUCH=yes\n' > "$marker"
"$ROOT_DIR/scripts/setup-env.sh" --output "$marker" >/dev/null
grep -q '^DO_NOT_TOUCH=yes$' "$marker"

custom_timezone="$TEMP_DIR/custom-timezone.env"
"$ROOT_DIR/scripts/setup-env.sh" --output "$custom_timezone" --timezone Europe/Vienna >/dev/null
grep -q '^MNEMO_TIMEZONE=Europe/Vienna$' "$custom_timezone"

if "$ROOT_DIR/scripts/setup-env.sh" --output "$TEMP_DIR/bad.env" --timezone 'bad timezone' \
    >"$TEMP_DIR/bad.stdout" 2>"$TEMP_DIR/bad.stderr"; then
    echo "ERROR: invalid timezone was accepted" >&2
    exit 1
fi
[ ! -e "$TEMP_DIR/bad.env" ]

"$ROOT_DIR/scripts/setup-env.sh" --help >/dev/null
"$ROOT_DIR/scripts/setup-backend.sh" --help >/dev/null
"$ROOT_DIR/scripts/build-android.sh" --help >/dev/null
"$ROOT_DIR/scripts/preflight.sh" --help >/dev/null

if command -v python3 >/dev/null 2>&1; then
    PYTHONPYCACHEPREFIX="$TEMP_DIR/pycache" python3 -m py_compile "$ROOT_DIR/scripts/bootstrap.py"
    PYTHONPYCACHEPREFIX="$TEMP_DIR/pycache" python3 "$ROOT_DIR/scripts/tests/test_bootstrap.py"
fi

echo "Beginner setup helper tests passed."
