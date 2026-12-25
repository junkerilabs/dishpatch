#!/usr/bin/env bash
# Tests scripts/check-migration-order.sh against throwaway git repositories, one per case.
#
# Usage, from the repository root: scripts/check-migration-order-test.sh
set -euo pipefail

readonly CHECK="$PWD/scripts/check-migration-order.sh"
readonly DIR=src/main/resources/db/migration
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0

# Makes a repository whose first commit holds V1 and V400, then runs the case's changes as a second
# commit and checks the script's exit code against the expected one. A fifth argument sets
# MIGRATION_EDITS.
run_case() {
  local name=$1 expected=$2 change=$3 base=${4:-} edits=${5:-refuse}
  local repo="$work/$name"
  mkdir -p "$repo/$DIR"
  git -C "$repo" init -q
  echo "select 1;" >"$repo/$DIR/V1__first.sql"
  echo "select 1;" >"$repo/$DIR/V400__latest.sql"
  git -C "$repo" add -A
  git -C "$repo" -c user.name=test -c user.email=test@example.invalid commit -qm base
  local base_sha
  base_sha=$(git -C "$repo" rev-parse HEAD)
  (cd "$repo" && eval "$change")
  git -C "$repo" add -A
  git -C "$repo" -c user.name=test -c user.email=test@example.invalid commit -qm change --allow-empty
  local actual=0
  (cd "$repo" && MIGRATION_EDITS="$edits" "$CHECK" "${base:-$base_sha}" >/dev/null 2>&1) || actual=$?
  if [ "$actual" -eq "$expected" ]; then
    echo "ok   $name"
  else
    echo "FAIL $name: exit $actual, expected $expected"
    failures=$((failures + 1))
  fi
}

run_case no-new-migration 0 'true'
run_case next-number 0 "echo 'select 1;' > $DIR/V401__next.sql"
run_case lower-number 1 "echo 'select 1;' > $DIR/V208__lower.sql"
run_case same-number 1 "echo 'select 1;' > $DIR/V400__again.sql"
run_case duplicate-above-latest 1 "echo 'select 1;' > $DIR/V401__a.sql; echo 'select 1;' > $DIR/V401__b.sql"
run_case same-version-with-zero-part 1 "echo 'select 1;' > $DIR/V401__a.sql; echo 'select 1;' > $DIR/V401_0__b.sql"
run_case dotted-version-above-latest 0 "echo 'select 1;' > $DIR/V400_1__point.sql"
run_case renamed-to-lower 1 "git mv $DIR/V400__latest.sql $DIR/V5__renamed.sql"
run_case missing-base 1 'true' 1111111111111111111111111111111111111111
run_case no-base 0 'true' 0000000000000000000000000000000000000000
run_case edited-applied 1 "echo '-- changed' >> $DIR/V400__latest.sql"
run_case removed-applied 1 "git rm -q $DIR/V1__first.sql"
run_case edited-applied-allowed 0 "echo '-- changed' >> $DIR/V400__latest.sql" '' allow

# A branch that is behind its base: the base gained V401 after the branch left it, and the branch
# adds V402. Neither migration counts as edited or removed by the branch.
stale_branch_case() {
  local repo="$work/behind-base"
  mkdir -p "$repo/$DIR"
  git -C "$repo" init -q
  echo "select 1;" >"$repo/$DIR/V400__latest.sql"
  git -C "$repo" add -A
  git -C "$repo" -c user.name=test -c user.email=test@example.invalid commit -qm base
  git -C "$repo" branch -q feature
  echo "select 1;" >"$repo/$DIR/V401__on_base.sql"
  git -C "$repo" add -A
  git -C "$repo" -c user.name=test -c user.email=test@example.invalid commit -qm ahead
  local base_sha
  base_sha=$(git -C "$repo" rev-parse HEAD)
  git -C "$repo" checkout -q feature
  echo "select 1;" >"$repo/$DIR/V402__on_branch.sql"
  git -C "$repo" add -A
  git -C "$repo" -c user.name=test -c user.email=test@example.invalid commit -qm change
  if (cd "$repo" && "$CHECK" "$base_sha" >/dev/null 2>&1); then
    echo "ok   behind-base"
  else
    echo "FAIL behind-base: a migration the base gained was taken for one the branch removed"
    failures=$((failures + 1))
  fi
}
stale_branch_case

[ "$failures" -eq 0 ]
