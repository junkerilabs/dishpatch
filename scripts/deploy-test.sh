#!/usr/bin/env bash
# Tests deploy/deploy.sh with stub docker and curl commands (KAN-197): a healthy image is deployed
# and logged; an image that fails its health check or its smoke test is rolled back to the image
# and deploy files that ran before; an image not pinned by digest is refused and changes nothing.
#
# Usage, from the repository root: scripts/deploy-test.sh (CI runs it on every build).
set -euo pipefail

readonly DEPLOY_SH="$PWD/deploy/deploy.sh"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0

readonly REPO=ghcr.io/junkerilabs/dishpatch
OLD="$REPO@sha256:$(printf '%064d' 1)"
GOOD="$REPO@sha256:$(printf '%064d' 2)"
UNHEALTHY="$REPO@sha256:$(printf '%064d' 3)"
SMOKE_FAILS="$REPO@sha256:$(printf '%064d' 4)"
readonly OLD GOOD UNHEALTHY SMOKE_FAILS

mkdir -p "$work/bin"
# "docker compose ... up --wait" records the image it starts, read from .env as Compose would, in
# ups.log beside .env, and fails for the image whose health check is set to fail. Every other docker
# call succeeds.
cat >"$work/bin/docker" <<STUB
#!/bin/sh
case "\$*" in
  *" up "*)
    sed -n 's/^APP_IMAGE=//p' .env >> ups.log
    grep -q '^APP_IMAGE=$UNHEALTHY\$' .env && exit 1 ;;
esac
exit 0
STUB
# Answers 500 while the image whose smoke test is set to fail is in .env, 200 otherwise.
cat >"$work/bin/curl" <<STUB
#!/bin/sh
if grep -q '^APP_IMAGE=$SMOKE_FAILS\$' .env; then printf 500; else printf 200; fi
STUB
chmod +x "$work/bin/docker" "$work/bin/curl"

# A deploy directory with the previous image running and the previous deploy files kept, as the
# deploy action leaves it before calling deploy.sh.
setup() {
  rm -rf "$work/host"
  mkdir -p "$work/host/deploy" "$work/host/docker/mosquitto" "$work/host/previous/deploy"
  cp "$DEPLOY_SH" "$work/host/deploy/deploy.sh"
  printf 'APP_PORT=8080\nAPP_IMAGE=%s\n' "$OLD" >"$work/host/deploy/.env"
  echo "new compose" >"$work/host/deploy/compose.yaml"
  echo "new file" >"$work/host/deploy/added.txt"
  echo "old compose" >"$work/host/previous/deploy/compose.yaml"
  echo "deploy/added.txt" >"$work/host/previous/added-files"
}

run_deploy() {
  PATH="$work/bin:$PATH" PREVIOUS_FILES="$work/host/previous" \
    sh "$work/host/deploy/deploy.sh" "$1" abc123 tester </dev/null >"$work/out" 2>&1
}

pass() { echo "ok - $1"; }
fail() {
  echo "not ok - $1"
  sed 's/^/    /' "$work/out"
  failures=$((failures + 1))
}

image_in_env() { sed -n 's/^APP_IMAGE=//p' "$work/host/deploy/.env"; }
last_outcome() { tail -n 1 "$work/host/deploy/deploys.log" | cut -f2; }
# The images "docker compose up" started, in order, on one line.
started() {
  [ ! -e "$work/host/deploy/ups.log" ] || tr '\n' ' ' <"$work/host/deploy/ups.log" | sed 's/ $//'
}

setup
rc=0; run_deploy "$GOOD" || rc=$?
name="healthy image deploys"
if [ "$rc" = 0 ] && [ "$(image_in_env)" = "$GOOD" ] && [ "$(started)" = "$GOOD" ]; then
  pass "$name"
else
  fail "$name"
fi
name="healthy image is logged as deployed with commit and starter"
last_line=$(tail -n 1 "$work/host/deploy/deploys.log")
if [ "$(last_outcome)" = deployed ] && [[ "$last_line" == *$'\tabc123\ttester' ]]; then
  pass "$name"
else
  fail "$name"
fi
name="healthy image keeps the new deploy files"
if [ "$(cat "$work/host/deploy/compose.yaml")" = "new compose" ]; then pass "$name"; else fail "$name"; fi

setup
rc=0; run_deploy "$UNHEALTHY" || rc=$?
name="failed health check rolls back to the previous image"
if [ "$rc" = 1 ] && [ "$(image_in_env)" = "$OLD" ] && [ "$(last_outcome)" = rolled-back ] \
  && [ "$(started)" = "$UNHEALTHY $OLD" ]; then
  pass "$name"
else
  fail "$name"
fi
name="failed health check puts the previous deploy files back"
if [ "$(cat "$work/host/deploy/compose.yaml")" = "old compose" ] && [ ! -e "$work/host/deploy/added.txt" ]; then
  pass "$name"
else
  fail "$name"
fi

setup
rc=0; run_deploy "$SMOKE_FAILS" || rc=$?
name="failed smoke test rolls back to the previous image"
if [ "$rc" = 1 ] && [ "$(image_in_env)" = "$OLD" ] && [ "$(last_outcome)" = rolled-back ] \
  && [ "$(started)" = "$SMOKE_FAILS $OLD" ]; then
  pass "$name"
else
  fail "$name"
fi

setup
rc=0; run_deploy "$REPO:latest" || rc=$?
name="an image not pinned by digest is refused and changes nothing"
if [ "$rc" = 2 ] && [ "$(image_in_env)" = "$OLD" ] && [ ! -e "$work/host/deploy/deploys.log" ] \
  && [ -z "$(started)" ]; then
  pass "$name"
else
  fail "$name"
fi

if [ "$failures" -ne 0 ]; then
  echo "$failures check(s) failed"
  exit 1
fi
echo "all deploy.sh checks passed"
