#!/usr/bin/env bash
# Tests the guards of scripts/staging-rehearsal.sh in throwaway deploy directories, with a fake
# docker command that only records how it was called, and the operator's first sign-in against a
# fake curl that answers as the API does, and the testdata step against a fake API and Mailpit.
# Nothing real is started, deleted or called.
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

# The rollback itself, against a fake docker that prints APP_LOGS for "logs" (or fails when
# LOGS_FAIL is set) and a fake curl whose /readyz answers 200: it fails when the app logs an error
# while it starts on the restored data, or when its logs can't be read.
mkdir "$work/bin-rollback"
cat > "$work/bin-rollback/docker" <<'EOF'
#!/bin/sh
echo "$*" >> "$DOCKER_CALLS"
case "$*" in *" logs "*) [ -z "$LOGS_FAIL" ] || exit 1; printf '%s\n' "$APP_LOGS" ;; esac
EOF
cat > "$work/bin-rollback/curl" <<'EOF'
#!/bin/sh
printf 200
EOF
chmod +x "$work/bin-rollback/docker" "$work/bin-rollback/curl"

# rollback_case NAME EXPECTED_EXIT APP_LOGS [LOGS_FAIL]: a staging deploy directory holding one
# export, then rollback. Leaves the directory in $dir for more checks.
rollback_case() {
  local name=$1 expected=$2 logs=$3 logs_fail=${4:-} actual=0
  dir="$work/$name"
  mkdir -p "$dir/backups" "$dir/postgres"
  touch "$dir/compose.yaml" "$dir/postgres/row-counts.sql" "$dir/backups/rehearsal-1.counts"
  echo dump > "$dir/backups/rehearsal-1.dump"
  printf '%b\n' "$STAGING" > "$dir/.env"
  echo "BACKUP=backups/rehearsal-1" > "$dir/.rehearsal-state"
  (cd "$dir" && PATH="$work/bin-rollback:$PATH" DOCKER_CALLS="$dir/docker-calls" APP_LOGS="$logs" LOGS_FAIL="$logs_fail" \
    "$SCRIPT" rollback --yes-delete-staging-data > "$dir/out" 2>&1) || actual=$?
  if [ "$actual" -eq "$expected" ]; then
    echo "ok   $name"
  else
    echo "FAIL $name: exit $actual, expected $expected"
    sed 's/^/     /' "$dir/out"
    failures=$((failures + 1))
  fi
}

rollback_case rollback-starts-clean 0 '{"level":"INFO","message":"Started"}'
fail_unless "rollback-starts-clean records the check" \
  grep -Eq $'^rollback: starts clean\t.*\tpass' "$dir"/rehearsal-*.log
rollback_case rollback-logs-an-error 1 '{"level":"ERROR","message":"Migration checksum mismatch"}'
fail_unless "rollback-logs-an-error records the failed check" \
  grep -Eq $'^rollback: starts clean\t.*\tfail' "$dir"/rehearsal-*.log
rollback_case rollback-logs-unreadable 1 '' yes
fail_unless "rollback-logs-unreadable records the failed check" \
  grep -Eq $'^rollback: starts clean\t.*\tfail' "$dir"/rehearsal-*.log

run_case rollback-without-flag 2 "$STAGING" rollback
fail_unless "rollback-without-flag runs no docker" no_docker
run_case rollback-in-production 2 'DEPLOY_ENVIRONMENT=production' rollback --yes-delete-staging-data
fail_unless "rollback-in-production runs no docker" no_docker
run_case all-without-flag 2 "$STAGING" all sha256:0 ops@example.com
fail_unless "all-without-flag runs no docker" no_docker

# Steps that delete nothing still refuse anywhere but staging.
for step in deploy migrations operator location payments smoke backup; do
  run_case "$step-in-production" 2 'DEPLOY_ENVIRONMENT=production' "$step"
  fail_unless "$step-in-production runs no docker" no_docker
done
run_case smoke-without-environment 2 'COMPOSE_PROFILES=local-db' smoke
fail_unless "smoke-without-environment runs no docker" no_docker

NO_COMPOSE=1 run_case no-deploy-directory 2 "$STAGING" smoke
fail_unless "no-deploy-directory runs no docker" no_docker
# A VAR=value prefix on a function call stays set afterwards in bash.
unset NO_COMPOSE
run_case bad-cpu-id 2 "$STAGING" location Prn123
fail_unless "bad-cpu-id runs no docker" no_docker

# The operator's first sign-in, through the location step in a terminal (script(1)). The fake curl
# answers like the API: starting the authenticator set-up spends the password step's token and
# returns a new one, and the confirmation is refused unless it carries that new token. Creating the
# restaurant then fails on purpose, which ends the step after the sign-in.
cat > "$work/bin/curl" <<'EOF'
#!/usr/bin/env bash
auth="" body="" headers="" url=""
while [ $# -gt 0 ]; do
  case "$1" in
    -H) if [[ "$2" == @* ]] && [ -s "${2#@}" ]; then auth="$(cat "${2#@}")"; fi; shift ;;
    -o) body=$2; shift ;;
    -D) headers=$2; shift ;;
    -c | -b | -X | -w | --max-time | --data-binary) shift ;;
    http*) url=$1 ;;
  esac
  shift
done
cat > /dev/null
: > "$headers"
echo "/${url#http://*/} ${auth#Authorization: }" >> "$CURL_CALLS"
answer() { printf '%s' "$2" > "$body"; printf '%s' "$1"; }
case "$url" in
  */platform/auth/csrf) answer 204 "" ;;
  */platform/auth/login) answer 200 '{"accessToken":"password-step","nextStep":"SET_UP_AUTHENTICATOR"}' ;;
  */totp/enrolment/confirm)
    if [ "$auth" = "Authorization: Bearer enrolment-step" ]; then
      answer 200 '{"accessToken":"signed-in","recoveryCodes":["aaaa-bbbb"]}'
    else
      answer 401 '{"detail":"Sign in again to continue."}'
    fi ;;
  */totp/enrolment)
    if [ "$auth" = "Authorization: Bearer password-step" ]; then
      answer 200 '{"accessToken":"enrolment-step","secret":"JBSWY3DPEHPK3PXP","otpauthUri":"otpauth://totp/x"}'
    else
      answer 401 '{"detail":"Sign in again to continue."}'
    fi ;;
  *) answer 500 '{"detail":"stop here"}' ;;
esac
EOF
chmod +x "$work/bin/curl"
dir="$work/operator-first-sign-in"
mkdir -p "$dir"
touch "$dir/compose.yaml"
printf '%b\n' "$STAGING" > "$dir/.env"
echo "OPERATOR_EMAIL=ops@example.com" > "$dir/.rehearsal-state"
before=$failures
printf 'operator-password\n123456\n' | (cd "$dir" && PATH="$work/bin:$PATH" \
  DOCKER_CALLS="$dir/docker-calls" CURL_CALLS="$dir/curl-calls" \
  script -qec "$SCRIPT location" /dev/null > "$dir/out" 2>&1) || true
fail_unless "operator-first-sign-in confirms the authenticator with the set-up's token" \
  grep -qx '/api/v1/platform/auth/totp/enrolment/confirm Bearer enrolment-step' "$dir/curl-calls"
fail_unless "operator-first-sign-in goes on to create the restaurant, signed in" \
  grep -qx '/api/v1/platform/tenants Bearer signed-in' "$dir/curl-calls"
if [ "$failures" -eq "$before" ]; then
  echo "ok   operator-first-sign-in"
else
  sed 's/^/     /' "$dir/out" "$dir/curl-calls"
fi


# The testdata step against a fake API and a fake Mailpit, in a terminal for the operator's
# sign-in: what it creates, the headers its calls carry, that a second run adds nothing, that a
# run stopped partway carries on, that restaurants an older version made are brought up to date,
# and that it prints no password. Like the API, the fake accepts a
# password only after it was set from the emailed token or at sign-up, and a confirmation only
# with the emailed token.
cat > "$work/bin/curl" <<'FAKE'
#!/usr/bin/env bash
auth="" body="" headers="" url="" method=GET status_out="" data=""
while [ $# -gt 0 ]; do
  case "$1" in
    -H) if [[ "$2" == @* ]]; then auth+="$(tr '\n' '|' < "${2#@}")"; else auth+="$2|"; fi; shift ;;
    -o) body=$2; shift ;;
    -D) headers=$2; shift ;;
    -X) method=$2; shift ;;
    -w) status_out=1; shift ;;
    --data-binary) data=1; shift ;;
    -c | -b | --max-time | --data-urlencode) shift ;;
    http*) url=$1 ;;
  esac
  shift
done
sent=""
if [ -n "$data" ]; then sent="$(cat)"; fi
path="/${url#http://*/}"
password() { printf '%s' "$sent" | sed -n 's/.*"password":"\([^"]*\)".*/\1/p'; }
with_mail_token() { [[ "$sent" == *'"token":"mailtoken1"'* ]]; }
# The XSRF header changes with each cookie jar, so it is left out of the record.
echo "$method $path $(printf '%s' "$auth" | sed 's/X-XSRF-TOKEN: [^|]*|//')" >> "$CURL_CALLS"
answer() {
  [ -z "$headers" ] || printf '%b' "${3:-}" > "$headers"
  if [ -n "$body" ]; then printf '%s' "$2" > "$body"; else printf '%s' "$2"; fi
  [ -z "$status_out" ] || printf '%s' "$1"
}
case "$method $path" in
  "GET /api/v1/info") answer 200 '{"Version":"test"}' ;;
  "GET /readyz") answer 200 '' ;;
  "GET /api/v1/search") answer 200 '{"messages":[{"ID":"m1"}]}' ;;
  "GET /api/v1/message/m1") answer 200 'Open https://app.example/accept?token=mailtoken1 to continue' ;;
  *" /api/v1/platform/auth/csrf" | *" /api/v1/auth/csrf") answer 204 "" ;;
  "POST /api/v1/platform/auth/login") answer 200 '{"accessToken":"password-step","nextStep":"VERIFY_TOTP"}' ;;
  "POST /api/v1/platform/auth/totp/verify") answer 200 '{"accessToken":"operator-token"}' ;;
  "POST /api/v1/platform/tenants")
    answer 201 "{\"id\":\"t-$(printf '%s' "$sent" | sed 's/.*"slug":"\([^"]*\)".*/\1/')\"}" ;;
  "POST /api/v1/platform/tenants/"*/members/invitations) answer 201 '{"id":"owner-1"}' ;;
  "POST /api/v1/platform/tenants/"*/locations)
    tenant=${path#/api/v1/platform/tenants/}
    answer 201 "{\"id\":\"loc-${tenant%%/*}\"}" ;;
  *" /api/v1/auth/login")
    if [ -n "${FAKE_LIMIT_ONCE:-}" ] && [ ! -e "$FAKE_DIR/limited" ]; then
      touch "$FAKE_DIR/limited"
      answer 429 '{"code":"RATE_LIMITED"}' 'Retry-After: 1\r\n'
    elif ! grep -qxF -- "$(password)" "$FAKE_DIR/passwords"; then
      answer 401 '{"detail":"Wrong email or password"}'
    elif [[ "$sent" == *owner* ]]; then answer 200 '{"accessToken":"owner-token"}'
    else answer 200 '{"accessToken":"someone-else"}'; fi ;;
  "GET /api/v1/admin/locations/"*) answer 200 '{"id":"x"}' 'ETag: "v7"\r\n' ;;
  "PUT /api/v1/admin/locations/"*/hours) answer 200 '{"windows":[]}' ;;
  "POST /api/v1/menu/categories") answer 201 '{"id":"cat-1"}' ;;
  "POST /api/v1/menu/items")
    echo item >> "$FAKE_DIR/items"
    if [ "$(wc -l < "$FAKE_DIR/items")" = "${FAKE_FAIL_ITEM:-0}" ]; then
      answer 503 '{"detail":"try again"}'
    else
      printf '%s\n' "$sent" >> "$FAKE_DIR/item-bodies"
      answer 201 "{\"id\":\"item-$(wc -l < "$FAKE_DIR/items")\"}"
    fi ;;
  # The items an older version of the step added, by their names then, without photos.
  "GET /api/v1/menu/items?categoryId="*)
    list="" k=0
    for name in "Chicken momo" "Vegetable chow mein" "Masala tea" "Dal bhat" "Chicken sekuwa" \
      "Aloo tama" "Sel roti" "Carnitas taco" "Fish taco" "Elote" "Horchata" "Spaghetti carbonara" \
      "Penne arrabbiata" "Lasagna" "Tiramisu" "Salmon nigiri" "California roll" "Miso soup" "Edamame"; do
      k=$((k + 1))
      list+="${list:+,}{\"id\":\"a0-$k\",\"name\":\"$name\",\"price\":\"1.00\",\"tags\":[],\"version\":3}"
    done
    answer 200 "[$list]" ;;
  # Every restaurant's menu has the id cat-1 here; one name an older version used is enough.
  "GET /api/v1/menu/categories?locationId="*)
    answer 200 '[{"id":"cat-0","name":"Other","position":0,"archived":false,"version":1},{"id":"cat-1","locationId":"l","name":"Tacos and sides","description":null,"offeredFor":"EVERYDAY","position":1,"archived":false,"version":5}]' ;;
  "PATCH /api/v1/menu/categories/cat-1")
    if [[ "$auth" != *'If-Match: "5"|'* ]]; then answer 412 '{"detail":"stale"}'
    elif [[ "$auth" != *'Content-Type: application/merge-patch+json|'* ]]; then answer 415 ''
    else printf '%s\n' "$sent" >> "$FAKE_DIR/patches"; answer 200 '{"id":"cat-1"}'; fi ;;
  "PATCH /api/v1/menu/items/a0-"*)
    if [[ "$auth" != *'If-Match: "3"|'* ]]; then answer 412 '{"detail":"stale"}'
    elif [[ "$auth" != *'Content-Type: application/merge-patch+json|'* ]]; then answer 415 ''
    else printf '%s\n' "$sent" >> "$FAKE_DIR/patches"; answer 200 '{"id":"x"}'; fi ;;
  "GET /api/v1/admin/site-design") answer 200 '{}' 'ETag: "d1"\r\n' ;;
  "PUT /api/v1/admin/site-design/draft")
    if [[ "$auth" != *'If-Match: "d1"|'* ]]; then answer 412 '{"detail":"stale"}'
    else printf '%s\n' "$sent" | tr -d '\n' >> "$FAKE_DIR/drafts"; echo >> "$FAKE_DIR/drafts"
      answer 200 '{}' 'ETag: "d2"\r\n'; fi ;;
  "POST /api/v1/admin/site-design/publish")
    if [[ "$auth" == *'If-Match: "d2"|'* ]]; then answer 200 '{}'; else answer 412 '{"detail":"stale"}'; fi ;;
  "GET /api/v1/platform/tenants/"*/site-design) answer 200 '{}' 'ETag: "s1"\r\n' ;;
  "PUT /api/v1/platform/tenants/"*/site-design/look)
    if [[ "$auth" == *'If-Match: "s1"|'* ]]; then printf '%s\n' "$sent" >> "$FAKE_DIR/looks"; answer 200 '{}'
    else answer 412 '{"detail":"stale"}'; fi ;;
  "GET /api/v1/platform/tenants/t-rehearsal-1") answer 200 '{}' 'ETag: "n1"\r\n' ;;
  "PUT /api/v1/platform/tenants/t-rehearsal-1")
    if [[ "$auth" == *'If-Match: "n1"|'* ]]; then answer 200 '{}'; else answer 412 '{"detail":"stale"}'; fi ;;
  "POST /api/v1/admin/users/invitations")
    echo user >> "$FAKE_DIR/invited"
    answer 201 "{\"id\":\"user-$(wc -l < "$FAKE_DIR/invited")\"}" ;;
  "PUT /api/v1/locations/"*/staff/user-*) answer 204 "" ;;
  "POST /api/v1/auth/password/reset")
    if with_mail_token; then password >> "$FAKE_DIR/passwords"; echo >> "$FAKE_DIR/passwords"; answer 204 ""
    else answer 400 '{"detail":"bad token"}'; fi ;;
  "POST /api/v1/auth/email/verify")
    if with_mail_token; then answer 204 ""; else answer 400 '{"detail":"bad token"}'; fi ;;
  "POST /api/v1/auth/register") password >> "$FAKE_DIR/passwords"; echo >> "$FAKE_DIR/passwords"; answer 202 "" ;;
  *) answer 500 '{"detail":"unexpected call"}' ;;
esac
FAKE
chmod +x "$work/bin/curl"

# testdata_run NAME EXPECTED_EXIT ENV_LINES: runs the step in a terminal in $dir, keeping its state,
# with the operator's password and authenticator code on standard input.
testdata_run() {
  local name=$1 expected=$2 actual=0
  printf '%b\n' "$3" > "$dir/.env"
  : > "$dir/curl-calls"
  printf 'operator-password\n123456\n' | (cd "$dir" && PATH="$work/bin:$PATH" \
    DOCKER_CALLS="$dir/docker-calls" CURL_CALLS="$dir/curl-calls" FAKE_DIR="$dir" \
    script -qec "$SCRIPT testdata; echo \"exit \$?\" > exit-code" /dev/null > "$dir/out" 2>&1) || true
  actual="$(sed -n 's/^exit //p' "$dir/exit-code" 2> /dev/null)"
  if [ "$actual" = "$expected" ]; then
    echo "ok   $name"
  else
    echo "FAIL $name: exit ${actual:-unknown}, expected $expected"
    sed 's/^/     /' "$dir/out" "$dir/curl-calls"
    failures=$((failures + 1))
  fi
}
not() { ! "$@"; }
called() { grep -qF -- "$1" "$dir/curl-calls"; }
calls() { grep -cF -- "$1" "$dir/curl-calls" || true; }
not_called() { ! grep -qF -- "$1" "$dir/curl-calls"; }

dir="$work/testdata"
mkdir -p "$dir"
touch "$dir/compose.yaml"
printf '%s\n' TENANT_SLUG=rehearsal-1 TENANT_ID=t-rehearsal-1 LOCATION_ID=loc-1 \
  OWNER_EMAIL=owner@staging-rehearsal.example OWNER_PASSWORD=owner-secret \
  OPERATOR_EMAIL=ops@example.com > "$dir/.rehearsal-state"
echo owner-secret > "$dir/passwords"
testdata_run testdata-in-production 2 'DEPLOY_ENVIRONMENT=production\nCOMPOSE_PROFILES=local-db,mailpit'
fail_unless "testdata-in-production calls nothing" not_called /api/
testdata_run testdata-without-mailpit 2 'DEPLOY_ENVIRONMENT=staging\nCOMPOSE_PROFILES=local-db'
fail_unless "testdata-without-mailpit calls nothing" not_called /api/

# Staging's .env lists the frontend's origin and the five addresses an earlier run printed.
readonly OLD_ORIGINS='http://rehearsal-1.localhost:3000,http://seed-himalaya-kitchen.localhost:3000,http://seed-taco-corner.localhost:3000,http://seed-pasta-house.localhost:3000,http://seed-sushi-bar.localhost:3000'
readonly TESTDATA_ENV="$STAGING\nAPP_IMAGE=ghcr.io/x@sha256:1\nCORS_ALLOWED_ORIGINS=https://app.example"
FAKE_LIMIT_ONCE=1 testdata_run testdata 0 "$TESTDATA_ENV"
unset FAKE_LIMIT_ONCE
fail_unless "testdata waits when the API asks and signs in again" \
  grep -q 'owner sign-in: the API asks to wait 1 seconds' "$dir/out"
fail_unless "testdata creates the 16 seed restaurants as the operator" \
  test "$(calls 'POST /api/v1/platform/tenants Authorization: Bearer operator-token')" = 16
fail_unless "testdata leaves the rehearsal restaurant as it is" \
  not called 'POST /api/v1/platform/tenants/t-rehearsal-1/'
fail_unless "testdata gives each seed restaurant a location" \
  test "$(calls '/locations Authorization: Bearer operator-token')" = 16
fail_unless "testdata opens all 17 locations with the version it read" \
  test "$(calls '/hours Authorization: Bearer owner-token|If-Match: "v7"|')" = 17
fail_unless "testdata adds 17 menus" test "$(calls 'POST /api/v1/menu/categories')" = 17
fail_unless "testdata gives every dish a photo" \
  test "$(grep -c '"imageUrl":"https://raw.githubusercontent.com/' "$dir/item-bodies")" = 67
fail_unless "testdata picks 17 looks as the operator, with the version it read" \
  test "$(calls '/site-design/look Authorization: Bearer operator-token|If-Match: "s1"|')" = 17
fail_unless "testdata picks each of the 17 themes once" \
  test "$(sed -n 's/.*"theme":"\([A-Z]*\)".*/\1/p' "$dir/looks" | sort -u | wc -l)" = 17
fail_unless "testdata renames the rehearsal restaurant" \
  called 'PUT /api/v1/platform/tenants/t-rehearsal-1 Authorization: Bearer operator-token|If-Match: "n1"|'
fail_unless "testdata publishes 17 home pages as their owners" \
  test "$(calls 'POST /api/v1/admin/site-design/publish Authorization: Bearer owner-token|If-Match: "d2"|')" = 17
fail_unless "testdata features the dishes it added" grep -q '"menuItemId":"item-67"' "$dir/drafts"
fail_unless "testdata fills every gallery with photos" \
  test "$(grep -c '"type":"GALLERY".*"imageUrl":"https://raw.githubusercontent.com/' "$dir/drafts")" = 17
fail_unless "testdata sends every home page as JSON" \
  test "$(grep -c '^{"top":{.*}]}$' "$dir/drafts")" = 17
fail_unless "testdata adds the 17 storefront addresses and keeps the frontend's" \
  grep -qx 'CORS_ALLOWED_ORIGINS=https://app.example,http://rehearsal-1.localhost:3000,.*,http://seed-saigon-street.localhost:3000' "$dir/.env"
fail_unless "testdata keeps the rest of .env" grep -qx 'APP_IMAGE=ghcr.io/x@sha256:1' "$dir/.env"
fail_unless "testdata copies .env first" grep -qx 'CORS_ALLOWED_ORIGINS=https://app.example' "$dir"/.env.before-testdata-*
fail_unless "testdata restarts the app with the new addresses" \
  grep -qx 'compose -f compose.yaml up -d --wait --wait-timeout 300 app' "$dir/docker-calls"
fail_unless "testdata changes no dish it just added" not_called 'PATCH /api/v1/menu/'
fail_unless "testdata gives the manager the location as the owner" \
  called 'PUT /api/v1/locations/loc-1/staff/user-1 Authorization: Bearer owner-token|'
fail_unless "testdata gives the staff member the location with their own id" \
  called 'PUT /api/v1/locations/loc-1/staff/user-2 Authorization: Bearer owner-token|'
fail_unless "testdata signs three customers up with the test response" \
  test "$(calls 'POST /api/v1/auth/register X-Turnstile-Token: XXXX.DUMMY.TOKEN.XXXX|')" = 3
fail_unless "testdata sends the test response with every sign-in, a repeated one included" \
  test "$(calls 'POST /api/v1/auth/login X-Turnstile-Token: XXXX.DUMMY.TOKEN.XXXX|')" \
  = "$(calls 'POST /api/v1/auth/login ')"
fail_unless "testdata sends the test response with the operator's sign-in" \
  called 'POST /api/v1/platform/auth/login X-Turnstile-Token: XXXX.DUMMY.TOKEN.XXXX|'
fail_unless "testdata signs the third customer up at the third restaurant" \
  called 'POST /api/v1/auth/register X-Turnstile-Token: XXXX.DUMMY.TOKEN.XXXX|X-Tenant: seed-taco-corner|'
for key in OPEN_ALL_WEEK MENU_CATEGORY_ID MANAGER_EMAIL MANAGER_PASSWORD STAFF_EMAIL STAFF_PASSWORD \
  CUSTOMER_EMAIL CUSTOMER_PASSWORD R2_OWNER_PASSWORD R3_OWNER_PASSWORD R4_OWNER_PASSWORD \
  R5_OWNER_PASSWORD R2_CUSTOMER_PASSWORD R3_CUSTOMER_PASSWORD R5_LOCATION_ID R5_MENU_CATEGORY_ID \
  R17_OWNER_PASSWORD R17_LOCATION_ID R17_MENU_CATEGORY_ID; do
  fail_unless "testdata records $key" grep -q "^$key=." "$dir/.rehearsal-state"
done
fail_unless "testdata adds no customer at the fourth restaurant" \
  not grep -q '^R4_CUSTOMER_EMAIL=' "$dir/.rehearsal-state"
fail_unless "testdata keeps its state readable by the deploy user only" \
  test "$(stat -c %a "$dir/.rehearsal-state")" = 600
printed_password() {
  local value
  while IFS= read -r value; do
    grep -qF -- "$value" "$dir/out" && return 0
  done < <(sed -n 's/^[A-Z0-9_]*PASSWORD=//p' "$dir/.rehearsal-state")
  return 1
}
fail_unless "testdata prints no password" not printed_password
fail_unless "testdata prints each storefront address with its theme" \
  grep -qE 'http://seed-saigon-street.localhost:3000 +SAIGON' "$dir/out"

: > "$dir/docker-calls"
testdata_run testdata-again 0 "$(printf '%s' "$TESTDATA_ENV\nCORS_ALLOWED_ORIGINS=")$(sed -n 's/^CORS_ALLOWED_ORIGINS=//p' "$dir/.env")"
fail_unless "testdata-again doesn't sign the operator in" not_called /platform/
fail_unless "testdata-again invites nobody" not_called invitations
fail_unless "testdata-again signs nobody up" not_called /auth/register
fail_unless "testdata-again leaves the menus" not_called /menu/
fail_unless "testdata-again leaves the hours" not_called /hours
fail_unless "testdata-again leaves the home pages" not_called /site-design
fail_unless "testdata-again leaves .env and the app alone" \
  test "$(find "$dir" -maxdepth 1 -name ".env.before-testdata-*" | wc -l)" = 1 -a ! -s "$dir/docker-calls"

# Staging as the version before the last one left it: five restaurants, menus without photos, no
# look and no home page. The run updates each dish in place, picks the looks, publishes the home
# pages and adds the twelve restaurants it lacks.
readonly NEW_KEYS='^R([6-9]|1[0-7])_'

# Restaurants as the version before this one left them: menus without photos, no look and no
# home page. The run updates each dish in place, picks the looks and publishes the home pages.
dir="$work/testdata-upgraded"
mkdir -p "$dir"
touch "$dir/compose.yaml"
cp "$work/testdata/passwords" "$dir/passwords"
grep -vE '^(R[0-9]_)?(DISH_[0-9]+_ID|DISHES_DONE|LOOK_SET|DESIGN_PUBLISHED)=' \
  "$work/testdata/.rehearsal-state" | grep -vE "$NEW_KEYS" > "$dir/.rehearsal-state"
testdata_run testdata-upgraded 0 "$TESTDATA_ENV"
fail_unless "testdata-upgraded adds only the twelve missing restaurants" \
  test "$(calls 'POST /api/v1/platform/tenants Authorization')" = 12
fail_unless "testdata-upgraded adds only the new restaurants' dishes" \
  test "$(calls 'POST /api/v1/menu/items')" = 48
fail_unless "testdata-upgraded updates every dish with the version it read" \
  test "$(calls 'PATCH /api/v1/menu/items/')" = 19
fail_unless "testdata-upgraded renames a menu it had called something else, and only that one" \
  test "$(calls 'PATCH /api/v1/menu/categories/cat-1 Authorization: Bearer owner-token|If-Match: "5"|Content-Type: application/merge-patch+json|')" = 1
fail_unless "testdata-upgraded gives the menu its new name" grep -q '^{"name":"Burritos and sides"}$' "$dir/patches"
fail_unless "testdata-upgraded swaps a dish for one its photo shows" grep -q '"name":"Salmon sashimi"' "$dir/patches"
fail_unless "testdata-upgraded renames a dish it had called something else" \
  grep -q '"name":"Chicken burrito"' "$dir/patches"
fail_unless "testdata-upgraded gives every dish a photo" \
  test "$(grep -c '"imageUrl":"https://raw.githubusercontent.com/' "$dir/patches")" = 19
fail_unless "testdata-upgraded leaves no staging words on a home page" not grep -qi 'staging\|test kitchen' "$dir/drafts"
fail_unless "testdata-upgraded features the dishes it found" grep -q '"menuItemId":"a0-9"' "$dir/drafts"
fail_unless "testdata-upgraded picks the 17 looks" \
  test "$(calls '/site-design/look Authorization: Bearer operator-token')" = 17
fail_unless "testdata-upgraded publishes the 17 home pages" \
  test "$(calls 'POST /api/v1/admin/site-design/publish')" = 17
# An older version stopped after Himalaya Kitchen's first two dishes: the run adds the other two
# with photos, then still finds and updates the first two.
dir="$work/testdata-upgraded-partway"
mkdir -p "$dir"
touch "$dir/compose.yaml"
cp "$work/testdata/passwords" "$dir/passwords"
grep -vE '^(R[0-9]_)?(DISH_[0-9]+_ID|DISHES_DONE|LOOK_SET|DESIGN_PUBLISHED)=|^R2_(MENU_DONE|MENU_ITEMS_ADDED)=' \
  "$work/testdata/.rehearsal-state" | grep -vE "$NEW_KEYS" > "$dir/.rehearsal-state"
echo R2_MENU_ITEMS_ADDED=2 >> "$dir/.rehearsal-state"
testdata_run testdata-upgraded-partway 0 "$TESTDATA_ENV"
fail_unless "testdata-upgraded-partway adds only the dishes left" test "$(calls 'POST /api/v1/menu/items')" = 50
fail_unless "testdata-upgraded-partway still updates the dishes added before" \
  test "$(calls 'PATCH /api/v1/menu/items/')" = 19
fail_unless "testdata-upgraded-partway finishes the menu" \
  grep -q '^R2_DISHES_DONE=yes$' "$dir/.rehearsal-state"

dir="$work/testdata-upgraded"
testdata_run testdata-upgraded-again 0 "$TESTDATA_ENV"
fail_unless "testdata-upgraded-again changes nothing" not_called 'PATCH /api/v1/menu/'
fail_unless "testdata-upgraded-again leaves the home pages" not_called /site-design

# Staging as it is now: the last version ran, so five restaurants have dishes with photos, a
# published home page and a look recorded as done, and .env has their five addresses. The run
# changes the five looks in place, adds the twelve restaurants and only their addresses, and
# leaves the five menus and home pages as they are.
dir="$work/testdata-from-five"
mkdir -p "$dir"
touch "$dir/compose.yaml"
cp "$work/testdata/passwords" "$dir/passwords"
sed 's/^\(\(R[0-9]_\)\{0,1\}LOOK_SET\)=.*/\1=yes/' "$work/testdata/.rehearsal-state" \
  | grep -vE "$NEW_KEYS" > "$dir/.rehearsal-state"
testdata_run testdata-from-five 0 "$STAGING\nCORS_ALLOWED_ORIGINS=https://app.example,$OLD_ORIGINS"
fail_unless "testdata-from-five adds the twelve restaurants" \
  test "$(calls 'POST /api/v1/platform/tenants Authorization')" = 12
fail_unless "testdata-from-five changes the five looks and picks twelve" \
  test "$(calls '/site-design/look Authorization: Bearer operator-token|If-Match: "s1"|')" = 17
fail_unless "testdata-from-five gives the five their new themes" \
  test "$(grep -cE '"theme":"(HIMAL|TAMARIND|COMAL|FORNO|KAITO)"' "$dir/looks")" = 5
fail_unless "testdata-from-five records the looks it picked" \
  grep -qx 'R5_LOOK_SET=KAITO MINIMAL CHANGING_PHOTOS SIMPLE' "$dir/.rehearsal-state"
fail_unless "testdata-from-five leaves the five menus" not_called 'PATCH /api/v1/menu/'
fail_unless "testdata-from-five adds only the new restaurants' dishes" \
  test "$(calls 'POST /api/v1/menu/items')" = 48
fail_unless "testdata-from-five publishes only the twelve new home pages" \
  test "$(calls 'POST /api/v1/admin/site-design/publish')" = 12
fail_unless "testdata-from-five adds only the twelve missing addresses" \
  test "$(sed -n 's/^CORS_ALLOWED_ORIGINS=//p' "$dir/.env" | tr ',' '\n' | sort -u | wc -l)" = 18
fail_unless "testdata-from-five keeps the addresses it had" \
  grep -qF "CORS_ALLOWED_ORIGINS=https://app.example,$OLD_ORIGINS,http://seed-neon-slice.localhost:3000" "$dir/.env"
testdata_run testdata-from-five-again 0 "$(printf '%s' "$STAGING\nCORS_ALLOWED_ORIGINS=")$(sed -n 's/^CORS_ALLOWED_ORIGINS=//p' "$dir/.env")"
fail_unless "testdata-from-five-again doesn't sign the operator in" not_called /platform/
fail_unless "testdata-from-five-again changes nothing" not_called /site-design

# The app doesn't come back after .env changes: .env is put back as it was and the step stops.
dir="$work/testdata-app-down"
mkdir -p "$dir"
touch "$dir/compose.yaml"
cp "$work/testdata/passwords" "$dir/passwords"
cp "$work/testdata/.rehearsal-state" "$dir/.rehearsal-state"
cat > "$work/bin/docker-down" <<'EOF'
#!/bin/sh
echo "$*" >> "$DOCKER_CALLS"
case "$*" in *--wait*) exit 1 ;; esac
EOF
chmod +x "$work/bin/docker-down"
mv "$work/bin/docker" "$work/bin/docker-up" && cp "$work/bin/docker-down" "$work/bin/docker"
testdata_run testdata-app-down 1 "$TESTDATA_ENV"
mv "$work/bin/docker-up" "$work/bin/docker"
fail_unless "testdata-app-down puts .env back" grep -qx 'CORS_ALLOWED_ORIGINS=https://app.example' "$dir/.env"
fail_unless "testdata-app-down starts the app again with it" \
  grep -qx 'compose -f compose.yaml up -d app' "$dir/docker-calls"
fail_unless "testdata-app-down seeds nothing" not_called /api/v1/platform/auth/login

# A run that stopped after creating a restaurant but before inviting its owner, then stops at the
# third menu item, then a second run: the owner is invited, the restaurant isn't made twice, there
# is one category per restaurant, and every item is added once.
dir="$work/testdata-resumed"
mkdir -p "$dir"
touch "$dir/compose.yaml"
cp "$work/testdata/passwords" "$dir/passwords"
printf '%s\n' TENANT_SLUG=rehearsal-1 TENANT_ID=t-rehearsal-1 LOCATION_ID=loc-1 \
  OWNER_EMAIL=owner@staging-rehearsal.example OWNER_PASSWORD=owner-secret \
  OPERATOR_EMAIL=ops@example.com R2_TENANT_SLUG=seed-himalaya-kitchen \
  R2_TENANT_ID=t-seed-himalaya-kitchen > "$dir/.rehearsal-state"
FAKE_FAIL_ITEM=3 testdata_run testdata-stops-at-an-item 1 "$TESTDATA_ENV"
unset FAKE_FAIL_ITEM
cp "$dir/curl-calls" "$dir/first-calls"
testdata_run testdata-resumed 0 "$TESTDATA_ENV"
cat "$dir/first-calls" >> "$dir/curl-calls"
fail_unless "testdata-resumed invites the owner of the restaurant made earlier" \
  called 'POST /api/v1/platform/tenants/t-seed-himalaya-kitchen/members/invitations'
fail_unless "testdata-resumed doesn't make that restaurant again" \
  test "$(calls 'POST /api/v1/platform/tenants Authorization')" = 15
fail_unless "testdata-resumed adds one category per restaurant" \
  test "$(calls 'POST /api/v1/menu/categories')" = 17
# 67 items, plus the one refused.
fail_unless "testdata-resumed adds each item once" test "$(calls 'POST /api/v1/menu/items')" = 68

[ "$failures" -eq 0 ]
