#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT_DIR=$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)
ENV_FILE="$ROOT_DIR/.env"
CREDENTIAL_DIR="$ROOT_DIR/.mnemo"
CREDENTIAL_FILE="$CREDENTIAL_DIR/credentials.env"

usage() {
    cat <<'EOF'
Usage: ./scripts/setup-backend.sh [--no-bootstrap]

Safely creates .env, starts the local Docker backend, waits for health, and
creates first-run Android credentials. Existing secrets are never overwritten.
EOF
}

BOOTSTRAP=1
while [ "$#" -gt 0 ]; do
    case "$1" in
        --no-bootstrap) BOOTSTRAP=0; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "ERROR: unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done

cd "$ROOT_DIR"
echo "== Mnemo backend setup =="
"$SCRIPT_DIR/preflight.sh" backend
echo
"$SCRIPT_DIR/setup-env.sh"

if grep -E '^(POSTGRES_PASSWORD|MNEMO_BOOTSTRAP_TOKEN)=.*(CHANGE_ME|change-me|change_me)' \
    "$ENV_FILE" >/dev/null 2>&1; then
    echo "ERROR: $ENV_FILE still contains placeholder secrets." >&2
    echo "Move that file aside, rerun this helper to generate safe values, then copy back only intentional settings." >&2
    exit 1
fi
if ! grep -Eq '^POSTGRES_PASSWORD=.{32,}$' "$ENV_FILE" \
    || ! grep -Eq '^MNEMO_BOOTSTRAP_TOKEN=.{32,}$' "$ENV_FILE"; then
    echo "ERROR: $ENV_FILE needs database and bootstrap secrets of at least 32 characters." >&2
    echo "Move it aside and rerun this helper, or set both values manually." >&2
    exit 1
fi

echo
echo "Starting the private local backend. The first image build can take quite a while."
docker compose --env-file "$ENV_FILE" up --build -d

echo "Waiting for http://localhost:8080/health ..."
attempt=1
while [ "$attempt" -le 90 ]; do
    if curl --fail --silent --show-error http://localhost:8080/health >/dev/null 2>&1; then
        echo "OK: Mnemo backend is healthy."
        break
    fi
    if [ "$attempt" -eq 90 ]; then
        echo "ERROR: backend did not become healthy after 4.5 minutes." >&2
        echo "Run 'docker compose logs api postgres' to see the cause." >&2
        exit 1
    fi
    if [ "$((attempt % 10))" -eq 0 ]; then
        echo "  Still starting ($((attempt * 3)) seconds); this is normal on the first build..."
    fi
    sleep 3
    attempt=$((attempt + 1))
done

if [ "$BOOTSTRAP" -eq 0 ]; then
    echo "Skipped credential bootstrap as requested."
elif [ -e "$CREDENTIAL_FILE" ]; then
    echo "OK: $CREDENTIAL_FILE already exists; it was left unchanged."
else
    mkdir -p "$CREDENTIAL_DIR"
    chmod 700 "$CREDENTIAL_DIR"
    umask 077
    partial_file=$(mktemp "$CREDENTIAL_DIR/credentials.partial.XXXXXX")
    if docker compose --env-file "$ENV_FILE" exec -T api python - < "$SCRIPT_DIR/bootstrap.py" > "$partial_file"; then
        if ! grep -q '^MNEMO_SETUP_COMPLETE="yes"$' "$partial_file"; then
            echo "ERROR: credential bootstrap returned incomplete output: $partial_file" >&2
            exit 1
        fi
        if ! ln "$partial_file" "$CREDENTIAL_FILE" 2>/dev/null; then
            echo "ERROR: $CREDENTIAL_FILE appeared during setup; it was not overwritten." >&2
            exit 1
        fi
        rm -f "$partial_file"
        chmod 600 "$CREDENTIAL_FILE"
        echo "OK: Android credentials created at $CREDENTIAL_FILE (mode 600)."
    else
        echo "ERROR: credential setup stopped. Recovery data, if any, is in:" >&2
        echo "       $partial_file" >&2
        exit 1
    fi
fi

cat <<EOF

DONE
  API status:  http://localhost:8080/health
  API explorer: http://localhost:8080/docs
  Credentials:  $CREDENTIAL_FILE

Next: read docs/beginner-setup.md. Never commit .env or .mnemo/credentials.env.
Stop Mnemo with: docker compose down
EOF
