#!/usr/bin/env bash
# Tests the guards of scripts/staging-rehearsal.sh in throwaway deploy directories, with a fake
# docker command that only records how it was called. Nothing real is started or deleted.
#
# Usage, from the repository root: scripts/staging-rehearsal-test.sh
set -euo pipefail

readonly SCRIPT="$PWD/scripts/staging-rehearsal.sh"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0

mkdir "$work/bin"
cat > "$work/bin/docker" <<'EOF'
#!/bin/sh
echo "$*" >> "$DOCKER_CALLS"
EOF
chmod +x "$work/bin/docker"

# run_case NAME EXPECTED_EXIT ENV_LINES ARGS...: runs the script in a new deploy directory whose
# .env holds ENV_LINES (without compose.yaml when NO_COMPOSE is set), and checks its exit code. Leaves the directory in $dir for more checks.
run_case() {
  local name=$1 expected=$2 env_lines=$3
  shift 3
  dir="$work/$name"
  mkdir -p "$dir"
  if [ -z "${NO_COMPOSE:-}" ]; then touch "$dir/compose.yaml"; fi
  printf '%b\n' "$env_lines" > "$dir/.env"
  echo "OWNER_PASSWORD=x" > "$dir/.rehearsal-state"
  local actual=0
  (cd "$dir" && PATH="$work/bin:$PATH" DOCKER_CALLS="$dir/docker-calls" "$SCRIPT" "$@" \
    > "$dir/out" 2>&1) || actual=$?
  if [ "$actual" -eq "$expected" ]; then
    echo "ok   $name"
  else
    echo "FAIL $name: exit $actual, expected $expected"
    sed 's/^/     /' "$dir/out"
    failures=$((failures + 1))
  fi
}

# fail_unless NAME CONDITION...: records a failure when the condition does not hold.
fail_unless() {
  local name=$1
  shift
  if ! "$@"; then
    echo "FAIL $name"
    failures=$((failures + 1))
  fi
}

no_docker() { [ ! -e "$dir/docker-calls" ]; }

readonly STAGING='DEPLOY_ENVIRONMENT=staging\nCOMPOSE_PROFILES=local-db,printing,mailpit'

run_case help 0 "$STAGING" --help
run_case no-step 2 "$STAGING"
run_case unknown-step 2 "$STAGING" launch-it
run_case unknown-option 2 "$STAGING" --force fresh

run_case fresh-without-flag 2 "$STAGING" fresh
fail_unless "fresh-without-flag runs no docker" no_docker
run_case fresh-in-production 2 'DEPLOY_ENVIRONMENT=production\nCOMPOSE_PROFILES=local-db,printing,mailpit' \
  fresh --yes-delete-staging-data
fail_unless "fresh-in-production runs no docker" no_docker
run_case fresh-without-environment 2 'COMPOSE_PROFILES=local-db,printing,mailpit' \
  fresh --yes-delete-staging-data
fail_unless "fresh-without-environment runs no docker" no_docker
run_case fresh-without-mailpit 2 'DEPLOY_ENVIRONMENT=staging\nCOMPOSE_PROFILES=local-db,printing' \
  fresh --yes-delete-staging-data
fail_unless "fresh-without-mailpit runs no docker" no_docker
run_case fresh-mailpit-lookalike 2 'DEPLOY_ENVIRONMENT=staging\nCOMPOSE_PROFILES=local-db,printing,mailpit-x' \
  fresh --yes-delete-staging-data
fail_unless "fresh-mailpit-lookalike runs no docker" no_docker
run_case fresh-without-local-db 2 'DEPLOY_ENVIRONMENT=staging\nCOMPOSE_PROFILES=printing,mailpit' \
  fresh --yes-delete-staging-data
fail_unless "fresh-without-local-db runs no docker" no_docker
run_case fresh-later-line-wins 2 "$STAGING\nDEPLOY_ENVIRONMENT=production" \
  fresh --yes-delete-staging-data
fail_unless "fresh-later-line-wins runs no docker" no_docker

run_case fresh-in-staging 0 "$STAGING" fresh --yes-delete-staging-data
fail_unless "fresh-in-staging deletes the stack's volumes" \
  grep -qx 'compose -f compose.yaml down --volumes --remove-orphans' "$dir/docker-calls"
fail_unless "fresh-in-staging removes the rehearsal state" test ! -e "$dir/.rehearsal-state"
fail_unless "fresh-in-staging records its time" \
  grep -Eq $'^fresh\t[0-9TZ:-]+\t[0-9TZ:-]+\t[0-9]+\tpass' "$dir"/rehearsal-*.log
run_case fresh-quoted-values 0 'DEPLOY_ENVIRONMENT="staging"\nCOMPOSE_PROFILES="mailpit,printing,local-db"' \
  fresh --yes-delete-staging-data

run_case rollback-without-flag 2 "$STAGING" rollback
fail_unless "rollback-without-flag runs no docker" no_docker
run_case rollback-in-production 2 'DEPLOY_ENVIRONMENT=production' rollback --yes-delete-staging-data
fail_unless "rollback-in-production runs no docker" no_docker
run_case all-without-flag 2 "$STAGING" all sha256:0 ops@example.com
fail_unless "all-without-flag runs no docker" no_docker

NO_COMPOSE=1 run_case no-deploy-directory 2 "$STAGING" smoke
fail_unless "no-deploy-directory runs no docker" no_docker
# A VAR=value prefix on a function call stays set afterwards in bash.
unset NO_COMPOSE
run_case bad-cpu-id 2 "$STAGING" location Prn123
fail_unless "bad-cpu-id runs no docker" no_docker

[ "$failures" -eq 0 ]
