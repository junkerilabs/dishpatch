#!/usr/bin/env bash
# Fails when a migration is numbered at or below the highest one on the base commit, or when two
# migrations share a number. Flyway refuses a migration numbered below one a database has already
# applied, so a lower number merged later breaks every existing database (CONTRIBUTING.md).
#
# Usage, from the repository root: scripts/check-migration-order.sh BASE_SHA
# An empty or all-zero BASE_SHA (no previous commit) skips the order check.
set -euo pipefail

readonly DIR=src/main/resources/db/migration
readonly BASE_SHA="${1:-}"

# Flyway treats V401, V401_0 and V401.0 as one version, so trailing zero parts are dropped.
versions() { sed -nE 's|^(.*/)?V([0-9][0-9._]*)__.*\.sql$|\2|p' | tr _ . | sed -E 's/(\.0+)+$//' | sort -V; }

duplicates=$(git ls-files "$DIR" | versions | uniq -d)
if [ -n "$duplicates" ]; then
  echo "::error::More than one migration has version: $duplicates"
  exit 1
fi
if [ -z "$BASE_SHA" ] || [ "$BASE_SHA" = "0000000000000000000000000000000000000000" ]; then
  echo "No base commit to compare with; skipping the order check."
  exit 0
fi
if ! git cat-file -e "$BASE_SHA^{commit}"; then
  echo "::error::Base commit $BASE_SHA is not in the clone; cannot check migration order."
  exit 1
fi
latest=$(git ls-tree --name-only "$BASE_SHA" "$DIR/" | versions | tail -n 1)
status=0
# Without rename detection, a migration made by renaming a tracked file counts as added.
for added in $(git diff --no-renames --name-only --diff-filter=A "$BASE_SHA" HEAD -- "$DIR" | versions); do
  if [ "$added" = "$latest" ] || [ "$(printf '%s\n%s\n' "$added" "$latest" | sort -V | tail -n 1)" != "$added" ]; then
    echo "::error::Migration V$added is not above V$latest, the latest on the base branch. Renumber it to the next free number."
    status=1
  fi
done
exit $status
