#!/usr/bin/env bash
# Checks the alert rules in docs/operations/alerts (KAN-169) with Prometheus's own promtool: the
# rule files must parse, and their unit tests must pass. Runs promtool from the official image, so
# nothing is installed on the machine.
#
#   scripts/check-alert-rules.sh
set -euo pipefail

cd "$(dirname "$0")/../docs/operations/alerts"

# Pinned by digest; the tag records the release.
image="prom/prometheus:v3.17.0@sha256:a6f2ddb4d32d78318cb4b13444db5bc15121785be19b74599ae1067a9a20761c"

promtool() {
  docker run --rm --user "$(id -u):$(id -g)" -v "$PWD:/rules:ro" -w /rules \
    --entrypoint promtool "$image" "$@"
}

promtool check rules dishpatch.rules.yaml printer.rules.yaml
promtool test rules dishpatch.rules.test.yaml
