#!/bin/sh
# Deploys one application image to this host and checks it (KAN-197). The deploy pipeline runs it
# on the host's own GitHub Actions runner; it can also be run by hand in the deploy directory:
#
#   sh deploy.sh ghcr.io/junkerilabs/dishpatch@sha256:<digest> [commit] [started-by]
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

# The deploy pipeline copies the new commit's deploy files over the old ones before this script
# runs, and keeps the old ones in PREVIOUS_FILES, with the list of files the new commit added. A
# rollback removes those and puts the old ones back, so the previous image starts with exactly the
# files it was deployed with. .env, deploys.log and this script stay.
restore_previous_files() {
  [ -n "${PREVIOUS_FILES:-}" ] && [ -d "$PREVIOUS_FILES/deploy" ] || return 0
  if [ -f "$PREVIOUS_FILES/added-files" ]; then
    # Paths relative to the deploy directory, under deploy/ or docker/mosquitto/ only.
    while IFS= read -r added; do
      case "$added" in
        deploy/* | docker/mosquitto/*) ;;
        *) continue ;;
      esac
      case "$added" in *..*) continue ;; esac
      rm -f -- "../$added"
    done < "$PREVIOUS_FILES/added-files"
  fi
  find "$PREVIOUS_FILES/deploy" -mindepth 1 -maxdepth 1 ! -name deploy.sh ! -name .env \
    ! -name deploys.log -exec cp -R {} . \;
  if [ -d "$PREVIOUS_FILES/docker/mosquitto" ]; then
    cp -R "$PREVIOUS_FILES/docker/mosquitto/." ../docker/mosquitto/
  fi
  echo "Restored the deploy files from before this deploy" >&2
}

# Stops before anything was switched: puts back any deploy files the pipeline already replaced.
refuse() {
  echo "$1" >&2
  restore_previous_files
  exit 2
}

# Only an image pinned by digest is deployed, so what runs is exactly what was scanned and tested.
# The whole reference is kept to the characters an image name can have, with one "@", because it is
# written into .env: anything else could break that line or add lines of its own.
pinned_image() {
  case "$1" in
    *@*@* | *[!0-9a-z./_:@-]*) return 1 ;;
    *@sha256:*) ;;
    *) return 1 ;;
  esac
  digest="${1##*@sha256:}"
  [ "${#digest}" -eq 64 ] && [ -z "$(printf '%s' "$digest" | tr -d '0-9a-f')" ]
}
pinned_image "$IMAGE" || refuse "The image must be NAME@sha256:<64 hex digits>, in lower case: $IMAGE"
# The commit and the name go into deploys.log, so they are kept to plain characters.
case "$COMMIT$STARTED_BY" in
  *[!0-9A-Za-z._-]*) refuse "The commit and the name may hold only letters, digits, . _ and -" ;;
esac
[ -f .env ] || refuse "No .env in $(pwd); see docs/operations/environments.md"

compose() { docker compose -f compose.yaml "$@"; }
app_port="$(sed -n 's/^APP_PORT=//p' .env | tail -n 1)"
app_port="${app_port:-8080}"
previous="$(sed -n 's/^APP_IMAGE=//p' .env | tail -n 1)"
# A hand-edited .env may hold anything; only a pinned image is ever rolled back to.
pinned_image "$previous" || previous=""

record() {
  printf '%s\t%s\t%s\t%s\t%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$1" "$2" "$COMMIT" "$STARTED_BY" \
    >> deploys.log
}

# .env with APP_IMAGE set to the given image, written to standard output.
env_with_image() {
  if grep -q '^APP_IMAGE=' .env; then
    sed "s|^APP_IMAGE=.*|APP_IMAGE=$1|" .env
  else
    # A leading newline, in case the file's last line has none.
    cat .env && printf '\nAPP_IMAGE=%s\n' "$1"
  fi
}

set_image() {
  # Rewrites only the APP_IMAGE line, through a temporary file in the same directory (mktemp
  # makes it owner-only), so .env is never left half written. Each step is checked, because set -e
  # does not apply inside "start", which runs in an "if": a failure leaves .env as it was.
  tmp="$(mktemp .env.XXXXXX)" || return 1
  if env_with_image "$1" > "$tmp" && chmod 600 "$tmp" && mv "$tmp" .env; then
    return 0
  fi
  rm -f "$tmp"
  return 1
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
  # Called from an "if", where set -e does not apply, so each step's failure is passed on.
  set_image "$1" || return 1
  compose up -d --wait --wait-timeout 300 app && smoke_test
}

# Pulls with a registry token when one is given on standard input, and signs out again at once,
# also when the pull fails or the job is stopped part way.
if [ ! -t 0 ] && token="$(cat)" && [ -n "$token" ]; then
  registry="${IMAGE%%/*}"
  trap 'docker logout "$registry" > /dev/null 2>&1 || true' EXIT INT TERM HUP
  pulled=0
  if printf '%s' "$token" | docker login "$registry" -u deploy --password-stdin > /dev/null; then
    APP_IMAGE="$IMAGE" compose pull --quiet app && pulled=1
    docker logout "$registry" > /dev/null
  fi
  trap - EXIT INT TERM HUP
  if [ "$pulled" != 1 ]; then
    record failed "$IMAGE"
    echo "Could not pull $IMAGE" >&2
    restore_previous_files
    exit 1
  fi
fi

# Stopped part way, by a cancelled job or a timeout: puts back the previous deploy files and image,
# so the next start runs what ran before. Compose may have been mid-change, so the app is not
# restarted here.
interrupted() {
  trap - INT TERM HUP
  record interrupted "$IMAGE"
  restore_previous_files
  if [ -n "$previous" ]; then
    set_image "$previous" || true
  fi
  echo "Stopped part way; the previous files and image are back in .env." >&2
  echo "Start them with: docker compose -f compose.yaml up -d app" >&2
  exit 130
}
trap interrupted INT TERM HUP

if start "$IMAGE"; then
  record deployed "$IMAGE"
  echo "Deployed $IMAGE"
  exit 0
fi

echo "The new image failed its health check or smoke test." >&2
# The previous deploy files go back in every case. When there is a previous image, it starts again
# with them, also when the image didn't change and only the deploy files did.
restore_previous_files
if [ -n "$previous" ]; then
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
