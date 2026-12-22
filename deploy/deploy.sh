#!/bin/sh
# Deploys one application image to this host and checks it (KAN-197). The deploy pipeline runs it
# on the host's own GitHub Actions runner; it can also be run by hand in the deploy directory:
#
#   sh deploy.sh ghcr.io/manishshres/dishpatch@sha256:<digest> [commit] [started-by]
#
# Standard input may carry a registry token for pulling the image, which is used for this pull
# only and never written to disk beyond Docker's login file, which is removed again.
#
# 1. Writes the image into APP_IMAGE in .env and starts it. Compose replaces the app container and
#    waits for its health check (/readyz), so Flyway's migrations have run before it takes traffic.
# 2. Smoke test: /livez and /readyz must answer 200 on the loopback port.
# 3. If either step fails, APP_IMAGE goes back to the image that ran before and that one is started
#    again. Migrations are expand-then-contract (ADR 0009), so the previous version still works on
#    the migrated schema.
# Every deploy, and every rollback, is added to deploys.log beside this script.
set -eu

IMAGE="${1:?Usage: deploy.sh IMAGE@sha256:DIGEST [COMMIT] [STARTED_BY]}"
COMMIT="${2:-unknown}"
STARTED_BY="${3:-$(id -un)}"
cd "$(dirname "$0")"

# Only an image pinned by digest is deployed, so what runs is exactly what was scanned and tested.
case "$IMAGE" in
  *@sha256:*) ;;
  *) echo "The image must be pinned by digest (NAME@sha256:...): $IMAGE" >&2; exit 2 ;;
esac
digest="${IMAGE##*@sha256:}"
if [ "${#digest}" -ne 64 ] || [ -n "$(printf '%s' "$digest" | tr -d '0-9a-f')" ]; then
  echo "Not a sha256 digest: $IMAGE" >&2
  exit 2
fi
# The commit and the name go into deploys.log, so they are kept to plain characters.
case "$COMMIT$STARTED_BY" in
  *[!0-9A-Za-z._-]*) echo "The commit and the name may hold only letters, digits, . _ and -" >&2; exit 2 ;;
esac
[ -f .env ] || { echo "No .env in $(pwd); see docs/operations/environments.md" >&2; exit 2; }

compose() { docker compose -f compose.yaml "$@"; }
app_port="$(sed -n 's/^APP_PORT=//p' .env | tail -n 1)"
app_port="${app_port:-8080}"
previous="$(sed -n 's/^APP_IMAGE=//p' .env | tail -n 1)"

record() {
  printf '%s\t%s\t%s\t%s\t%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$1" "$2" "$COMMIT" "$STARTED_BY" \
    >> deploys.log
}

set_image() {
  # Rewrites only the APP_IMAGE line, through a temporary file in the same directory, so .env is
  # never left half written and keeps its owner-only permissions.
  tmp="$(mktemp .env.XXXXXX)"
  chmod 600 "$tmp"
  if grep -q '^APP_IMAGE=' .env; then
    sed "s|^APP_IMAGE=.*|APP_IMAGE=$1|" .env > "$tmp"
  else
    cat .env > "$tmp"
    printf 'APP_IMAGE=%s\n' "$1" >> "$tmp"
  fi
  mv "$tmp" .env
}

smoke_test() {
  for path in /livez /readyz; do
    status="$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 "http://127.0.0.1:${app_port}${path}" \
      || true)"
    if [ "$status" != 200 ]; then
      echo "Smoke test: $path answered ${status:-nothing}" >&2
      return 1
    fi
  done
}

start() {
  set_image "$1"
  compose up -d --wait --wait-timeout 300 app && smoke_test
}

# Pulls with a registry token when one is given on standard input, and signs out again at once.
if [ ! -t 0 ] && token="$(cat)" && [ -n "$token" ]; then
  registry="${IMAGE%%/*}"
  printf '%s' "$token" | docker login "$registry" -u deploy --password-stdin > /dev/null
  pulled=0
  APP_IMAGE="$IMAGE" compose pull --quiet app && pulled=1
  docker logout "$registry" > /dev/null
  [ "$pulled" = 1 ] || { echo "Could not pull $IMAGE" >&2; exit 1; }
fi

if start "$IMAGE"; then
  record deployed "$IMAGE"
  echo "Deployed $IMAGE"
  exit 0
fi

echo "The new image failed its health check or smoke test." >&2
if [ -n "$previous" ] && [ "$previous" != "$IMAGE" ]; then
  echo "Rolling back to $previous" >&2
  if start "$previous"; then
    record rolled-back "$IMAGE"
    echo "Rolled back to $previous; the failed image was $IMAGE" >&2
  else
    record rollback-failed "$IMAGE"
    echo "The previous image failed too. Check: docker compose -f compose.yaml ps" >&2
  fi
else
  record failed "$IMAGE"
fi
exit 1
