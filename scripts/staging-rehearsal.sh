#!/usr/bin/env bash
# Launch rehearsal in staging (KAN-170, docs/operations/launch-rehearsal.md). Runs on the staging
# host as the deploy user, from the deploy directory (/opt/dishpatch/deploy). Each step can be run
# alone; "all" runs them in order. Every step's start, end, seconds and outcome go to
# rehearsal-<date>.log beside deploys.log, for the runbook (KAN-171).
#
# Usage: staging-rehearsal.sh [options] STEP [ARGS]   (staging-rehearsal.sh --help for the list)
#
# Secrets are generated with openssl, typed at a hidden prompt or read from .env inside the
# containers. None is put on a command line, printed to the log or spliced into SQL: values reach
# psql only as psql variables. The test owner's generated password is kept in .rehearsal-state,
# readable only by the deploy user, so later steps can sign in again; "fresh" deletes it.
set -euo pipefail

readonly ENV_FILE=.env
readonly STATE_FILE=.rehearsal-state
LOG_FILE="rehearsal-$(date -u +%F).log"
readonly LOG_FILE
readonly WAIT_SECONDS="${WAIT_SECONDS:-120}"
readonly READY_SECONDS="${READY_SECONDS:-300}"
readonly DELETE_FLAG=--yes-delete-staging-data
readonly IMAGE_REPOSITORY=ghcr.io/junkerilabs/dishpatch
# Cloudflare's documented dummy response, which only its public test keys accept (staging's).
readonly TURNSTILE_TEST_RESPONSE=XXXX.DUMMY.TOKEN.XXXX

usage() {
  cat <<EOF
Usage: $0 [options] STEP [ARGS]

Run on the staging host, from the deploy directory. Steps, in the order "all" runs them:

  fresh                      Stop the stack and delete its volumes (needs $DELETE_FLAG)
  deploy IMAGE               Deploy an image with deploy.sh: ${IMAGE_REPOSITORY}@sha256:<digest>,
                             or just sha256:<digest>
  migrations                 Check Flyway's history: applied, none failed, latest version
  operator EMAIL             Create the first platform operator (password typed at the prompt)
  location [CPUID...]        As the operator, create a test restaurant, invite its owner, create a
                             location; as the owner, add each printer by CPU id, print a test page
                             on it, then start Stripe onboarding
  payments                   As the test owner, start Stripe onboarding again (a new link)
  smoke                      Health, access and storefront checks on the loopback port
  backup                     Take a logical export and record its row counts
  rollback                   Out of traffic, restore the latest export, compare row counts, start,
                             and fail if the app logs an error while it starts
                             (needs $DELETE_FLAG)
  all IMAGE EMAIL [CPUID...] fresh, deploy, migrations, operator, location, smoke, backup,
                             rollback, smoke (needs $DELETE_FLAG)
  report                     Show today's timing record
  testdata                   After location: four more restaurants (as the operator), each
                             location open around the clock with a menu with photos and a
                             published website, and ten sign-ins (five owners, a manager, a staff
                             member, three customers) saved in .rehearsal-state. Each part runs
                             once (staging-ui-testing.md)

Options:
  $DELETE_FLAG   Allow fresh and rollback to delete data; refused unless .env says
                             DEPLOY_ENVIRONMENT=staging and COMPOSE_PROFILES includes mailpit
                             and local-db
  --commit SHA               The commit of IMAGE, written to deploys.log
  --expect-migration V       The latest migration version the image should have applied
  --operator-name NAME       The operator's display name (default: Platform Ops)
  -h, --help                 Show this help
EOF
}

die() {
  echo "$1" >&2
  exit "${2:-1}"
}

# ---------------------------------------------------------------------------------------------
# Settings and guards

# The last value of a variable in .env, without surrounding quotes. Used only for settings that
# are not secrets (environment, profiles, ports, flags).
env_value() {
  sed -n "s/^$1=//p" "$ENV_FILE" | tail -n 1 | tr -d '\r' | sed -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'$/\1/"
}

need_deploy_dir() {
  if [ ! -f compose.yaml ] || [ ! -f "$ENV_FILE" ]; then
    die "Run from the deploy directory, next to compose.yaml and .env (docs/operations/environments.md)" 2
  fi
}

# Every step that changes or signs in to the deployment runs only where .env says this is
# staging, so the script can't create restaurants or accounts in production (KAN-291).
require_staging() {
  local environment
  environment="$(env_value DEPLOY_ENVIRONMENT)"
  [ "$environment" = staging ] \
    || die "Refusing: .env says DEPLOY_ENVIRONMENT=${environment:-<unset>}, not staging" 2
}

# Deleting data happens only with the flag, and only where .env says twice that this is staging:
# DEPLOY_ENVIRONMENT=staging names the Compose project, and only staging sends mail to Mailpit.
require_staging_delete() {
  [ "$YES_DELETE" = 1 ] || die "$1 deletes staging data; run it again with $DELETE_FLAG" 2
  require_staging
  local profiles
  profiles="$(env_value COMPOSE_PROFILES)"
  case ",$profiles," in
    *,mailpit,*) ;;
    *) die "Refusing: COMPOSE_PROFILES in .env has no mailpit, so this does not look like staging" 2 ;;
  esac
  # The rehearsal resets, backs up and restores the database container, never a managed database.
  case ",$profiles," in
    *,local-db,*) ;;
    *) die "Refusing: COMPOSE_PROFILES in .env has no local-db, so the database is not the container" 2 ;;
  esac
}

dc() { docker compose -f compose.yaml "$@"; }

app_port() { local port; port="$(env_value APP_PORT)"; echo "${port:-8080}"; }
mail_port() { local port; port="$(env_value MAIL_UI_PORT)"; echo "${port:-8025}"; }

# Runs SQL from standard input as the schema owner inside the database container. Values arrive
# as psql variables (-v name=value, used as :'name'), never spliced into the text. Here and below,
# the single-quoted $POSTGRES_USER and $POSTGRES_DB are expanded by the container's shell.
# shellcheck disable=SC2016
psql_run() {
  dc exec -T postgres sh -c \
    'exec psql -v ON_ERROR_STOP=1 --no-psqlrc -qAt -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"' \
    psql "$@"
}

# ---------------------------------------------------------------------------------------------
# Timing record

iso() { date -u -d "@$1" +%Y-%m-%dT%H:%M:%SZ; }

record() {
  local step=$1 start=$2 end=$3 outcome=$4 detail=${5:-}
  [ -f "$LOG_FILE" ] || printf 'step\tstarted\tended\tseconds\toutcome\tdetail\n' > "$LOG_FILE"
  printf '%s\t%s\t%s\t%s\t%s\t%s\n' "$step" "$(iso "$start")" "$(iso "$end")" \
    "$((end - start))" "$outcome" "$detail" >> "$LOG_FILE"
  printf '%-34s %6ss  %s %s\n' "$step" "$((end - start))" "$outcome" "$detail"
}

# A timed part of a step, recorded as "step: part" when it ends. A part that fails stops its step,
# which is then recorded as failed.
PART_NAME=""
PART_START=0
part() { PART_NAME=$1; PART_START=$(date +%s); echo "-- $PART_NAME"; }
part_done() { record "$PART_NAME" "$PART_START" "$(date +%s)" pass "${1:-}"; }
part_failed() { record "$PART_NAME" "$PART_START" "$(date +%s)" fail "${1:-}"; die "$1"; }

# Runs one step in a subshell with errexit on, so any failing command stops it, and records it.
timed() {
  local step=$1 start rc interrupted=0
  shift
  start=$(date +%s)
  echo "== $step"
  trap 'interrupted=1' INT
  set +e
  (
    set -e
    "step_$step" "$@"
  )
  rc=$?
  set -e
  trap - INT
  if [ "$interrupted" = 1 ]; then
    record "$step" "$start" "$(date +%s)" interrupted
    exit 130
  fi
  if [ "$rc" -eq 0 ]; then
    record "$step" "$start" "$(date +%s)" pass
  else
    record "$step" "$start" "$(date +%s)" fail "exit $rc"
  fi
  return "$rc"
}

# ---------------------------------------------------------------------------------------------
# Rehearsal state: names and ids one step leaves for the next, in an owner-only file.

state_get() {
  if [ -f "$STATE_FILE" ]; then sed -n "s/^$1=//p" "$STATE_FILE" | tail -n 1; fi
}

state_set() {
  local tmp
  tmp="$(umask 077 && mktemp "$STATE_FILE.XXXXXX")"
  if [ -f "$STATE_FILE" ]; then grep -v "^$1=" "$STATE_FILE" > "$tmp" || true; fi
  printf '%s=%s\n' "$1" "$2" >> "$tmp"
  mv "$tmp" "$STATE_FILE"
}

# ---------------------------------------------------------------------------------------------
# The API, the way the browser app calls it (the same calls as scripts/printer-test.sh): the
# tenant in X-Tenant, the CSRF cookie echoed in X-XSRF-TOKEN, the access token as a bearer token.
# Each step makes its own private work directory, removed when the step ends.

TENANT=""
WORK=""
API=""

open_session() {
  WORK="$(mktemp -d)"
  trap 'rm -rf "$WORK"' EXIT
  : > "$WORK/jar"
  : > "$WORK/auth"
  : > "$WORK/extra"
  API="http://127.0.0.1:$(app_port)"
}

# The access token goes into a header file in the private directory, so it is never on a command
# line where other users could see it.
use_token() {
  if [ -n "$1" ]; then printf 'Authorization: Bearer %s\n' "$1" > "$WORK/auth"; else : > "$WORK/auth"; fi
}

xsrf() { awk '$6 == "XSRF-TOKEN" { print $7 }' "$WORK/jar" | tail -n 1; }

# with_header 'Name: value': one more header for the next call only, kept in the private directory.
with_header() { printf '%s\n' "$1" >> "$WORK/extra"; }

# call METHOD PATH [JSON]: prints the HTTP status; the body is in $WORK/body and the headers in
# $WORK/headers. The JSON body is piped to curl, never put on its command line.
call() {
  local method=$1 path=$2 body=${3-}
  local args=(-s -c "$WORK/jar" -b "$WORK/jar" -X "$method" -H "@$WORK/auth" -H "@$WORK/extra"
    -H "X-XSRF-TOKEN: $(xsrf)" -D "$WORK/headers" -o "$WORK/body" -w '%{http_code}' --max-time 30)
  if [ -n "$TENANT" ]; then args+=(-H "X-Tenant: $TENANT"); fi
  if [ -n "$body" ]; then
    # A Content-Type from with_header, such as merge-patch, takes the place of JSON's.
    grep -qi '^Content-Type:' "$WORK/extra" || args+=(-H 'Content-Type: application/json')
    printf '%s' "$body" | curl "${args[@]}" --data-binary @- "$API$path" || true
  else
    curl "${args[@]}" "$API$path" < /dev/null || true
  fi
  : > "$WORK/extra"
}

# expect STATUS DESCRIPTION METHOD PATH [JSON]: stops the step unless the call answers STATUS.
expect() {
  local want=$1 what=$2 status
  shift 2
  status="$(call "$@")"
  if [ "$status" != "$want" ]; then
    echo "$what: HTTP $status, expected $want" >&2
    head -c 600 "$WORK/body" >&2 || true
    echo >&2
    return 1
  fi
}

# The first value of a string field in the last body, such as the top-level "id".
field() {
  grep -o "\"$1\"[[:space:]]*:[[:space:]]*\"[^\"]*\"" "$WORK/body" | head -n 1 \
    | sed 's/^"[^"]*"[[:space:]]*:[[:space:]]*"\(.*\)"$/\1/' || true
}

# The last path segment of the Location header.
created_id() { sed -n 's#^[Ll]ocation: .*/\([0-9a-f-]*\).*#\1#p' "$WORK/headers" | tr -d '\r'; }

# A JSON string, quotes and backslashes escaped, for text typed by a person.
json_string() {
  local s=$1
  s=${s//\\/\\\\}
  s=${s//\"/\\\"}
  printf '"%s"' "$s"
}

need_tty() { { : < /dev/tty; } 2> /dev/null || die "This step asks questions; run it in a terminal" 2; }

# ask_hidden PROMPT: reads a line from the terminal without showing it.
ask_hidden() {
  local value
  IFS= read -rs -p "$1" value < /dev/tty
  echo > /dev/tty
  printf '%s' "$value"
}

ask_code() {
  local code
  IFS= read -r -p "$1" code < /dev/tty
  [[ "$code" =~ ^[0-9]{6}$ ]] || die "The code is six digits"
  printf '%s' "$code"
}

wait_ready() {
  local waited
  for ((waited = 0; waited < READY_SECONDS; waited += 5)); do
    [ "$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 "http://127.0.0.1:$(app_port)/readyz" \
      || true)" = 200 ] && return 0
    sleep 5
  done
  echo "/readyz did not answer 200 within $READY_SECONDS seconds" >&2
  return 1
}

valid_cpu_id() { [[ "$1" =~ ^[A-Za-z0-9_-]{1,64}$ ]] && [[ "$1" != Prn* ]]; }

# ---------------------------------------------------------------------------------------------
# Steps

step_fresh() {
  # Guarded by the caller (require_staging_delete). Removes the containers, the network and the
  # named volumes of this project only (dishpatch-staging), then the rehearsal state.
  dc down --volumes --remove-orphans
  rm -f "$STATE_FILE"
  local left
  left="$(docker volume ls -q --filter "label=com.docker.compose.project=dishpatch-staging")"
  [ -z "$left" ] || die "Volumes still there: $left"
  echo "Staging is empty: no containers, no database, no broker data"
}

step_deploy() {
  local image=${1:-}
  [ -n "$image" ] || die "deploy needs an image: ${IMAGE_REPOSITORY}@sha256:<digest>" 2
  case "$image" in sha256:*) image="${IMAGE_REPOSITORY}@$image" ;; esac
  [ -f deploy.sh ] || die "No deploy.sh beside compose.yaml"
  part "deploy: supporting services"
  local services=()
  mapfile -t services < <(dc config --services | grep -vx app)
  dc up -d --wait "${services[@]}"
  part_done "${services[*]}"
  part "deploy: app (deploy.sh)"
  # No token on standard input: the image is public, and deploy.sh then pulls without signing in.
  sh deploy.sh "$image" "$COMMIT" rehearsal < /dev/null
  part_done "$image"
}

step_migrations() {
  local result applied failed latest matches
  result="$(psql_run -v expected="$EXPECT_MIGRATION" <<'SQL'
SELECT count(*) FILTER (WHERE success),
       count(*) FILTER (WHERE NOT success),
       latest.version,
       coalesce(nullif(:'expected', ''), latest.version) = latest.version
FROM flyway_schema_history,
     (SELECT version FROM flyway_schema_history
      WHERE success AND version IS NOT NULL
      ORDER BY installed_rank DESC LIMIT 1) latest
GROUP BY latest.version;
SQL
)"
  IFS='|' read -r applied failed latest matches <<< "$result"
  echo "Applied: ${applied:-0}, failed: ${failed:-?}, latest version: ${latest:-none}"
  [[ "$applied" =~ ^[1-9][0-9]*$ ]] || die "Flyway has applied nothing"
  [ "$failed" = 0 ] || die "Flyway's history has $failed failed rows"
  [ "$matches" = t ] || die "Expected latest version $EXPECT_MIGRATION, found $latest"
}

step_operator() {
  local email=${1:-}
  [[ "$email" =~ ^[^[:space:]@]+@[^[:space:]@]+\.[^[:space:]@]+$ ]] \
    || die "operator needs the operator's email address" 2
  need_tty
  echo "Type the operator's password twice when asked. It is read by the application only."
  # The same image and settings as the app; the create-operator profile creates the account and
  # stops (README, "First platform operator"). It refuses when an operator already exists.
  dc run --rm -e SPRING_PROFILES_ACTIVE=prod,create-operator \
    -e DISHPATCH_OPERATOR_SETUP_EMAIL="$email" -e DISHPATCH_OPERATOR_SETUP_NAME="$OPERATOR_NAME" app
  state_set OPERATOR_EMAIL "$email"
}

# Signs the operator in: password, then the authenticator code. On the first sign-in it sets up
# the authenticator app, showing its secret and recovery codes on the terminal only.
operator_sign_in() {
  local email password next code
  email="$(state_get OPERATOR_EMAIL)"
  [ -n "$email" ] || die "No operator yet; run the operator step first"
  password="$(ask_hidden "Password for $email: ")"
  expect 204 "Operator CSRF cookie" GET /api/v1/platform/auth/csrf
  expect 200 "Operator password step" POST /api/v1/platform/auth/login \
    "{\"email\":$(json_string "$email"),\"password\":$(json_string "$password")}"
  password=""
  use_token "$(field accessToken)"
  next="$(field nextStep)"
  if [ "$next" = SET_UP_AUTHENTICATOR ]; then
    expect 200 "Authenticator set-up" POST /api/v1/platform/auth/totp/enrolment
    # Starting the set-up spends the password step's token and answers with the one to confirm it.
    use_token "$(field accessToken)"
    {
      echo "Add this account to the authenticator app (scan the link or type the secret):"
      echo "  $(field otpauthUri)"
      echo "  Secret: $(field secret)"
      if command -v qrencode > /dev/null; then qrencode -t ANSIUTF8 "$(field otpauthUri)"; fi
    } > /dev/tty
    code="$(ask_code "Code from the authenticator app: ")"
    expect 200 "Authenticator confirmation" POST /api/v1/platform/auth/totp/enrolment/confirm \
      "{\"code\":\"$code\"}"
    {
      echo "Recovery codes, shown once. Keep them with the operator's other staging secrets:"
      sed -n 's/.*"recoveryCodes"[[:space:]]*:[[:space:]]*\[\([^]]*\)\].*/\1/p' "$WORK/body" \
        | tr -d '" ' | tr ',' '\n' | sed 's/^/  /'
      echo
    } > /dev/tty
  else
    code="$(ask_code "Code from the authenticator app: ")"
    expect 200 "Authenticator code" POST /api/v1/platform/auth/totp/verify "{\"code\":\"$code\"}"
  fi
  use_token "$(field accessToken)"
}

# Reads the invitation link's token from the newest email to this address in Mailpit.
invitation_token() {
  local email=$1 mailpit waited id
  mailpit="http://127.0.0.1:$(mail_port)"
  for ((waited = 0; waited < 60; waited += 3)); do
    id="$(curl -s --fail-with-body --max-time 10 -G --data-urlencode "query=to:$email" \
      "$mailpit/api/v1/search" | grep -o '"ID"[[:space:]]*:[[:space:]]*"[^"]*"' | head -n 1 \
      | sed 's/.*"\([^"]*\)"$/\1/' || true)"
    if [ -n "$id" ]; then
      # The email holds the link twice (text and HTML), so head can close the pipe early; the
      # caller checks for an empty token.
      curl -s --fail-with-body --max-time 10 "$mailpit/api/v1/message/$id" \
        | grep -o 'token=[A-Za-z0-9_-]*' | head -n 1 | sed 's/^token=//' || true
      return 0
    fi
    sleep 3
  done
  echo "No invitation email to $email in Mailpit after 60 seconds" >&2
  return 1
}

# Starts the location's Stripe onboarding as the signed-in owner and shows the link on the terminal.
# deploy/compose.yaml requires every Stripe setting, so a refusal here is a finding and fails the step.
start_onboarding() {
  local status
  status="$(call POST "/api/v1/admin/locations/$1/payments/onboarding")"
  if [ "$status" = 200 ]; then
    {
      echo "Open this Stripe test-mode onboarding link in a browser and finish it with Stripe's"
      echo "test data. It expires; staging-rehearsal.sh payments makes a new one:"
      echo "  $(field url)"
    } > /dev/tty
    part_done "onboarding link issued"
  else
    echo "Fix the Stripe settings (docs/operations/launch-rehearsal.md, \"Payments\"), then run:"
    echo "  staging-rehearsal.sh payments"
    part_failed "Stripe onboarding answered HTTP $status"
  fi
}

# As the operator: creates a restaurant and invites its owner. PREFIX names its keys in the state
# file: empty for the rehearsal restaurant, R2_ and so on for the seed ones.
new_restaurant() {
  local prefix=$1 slug=$2 name=$3 tenant_id
  expect 201 "Create $name" POST /api/v1/platform/tenants \
    "{\"slug\":\"$slug\",\"name\":$(json_string "$name")}"
  tenant_id="$(field id)"
  [ -n "$tenant_id" ] || die "No id in the new restaurant's answer"
  state_set "${prefix}TENANT_SLUG" "$slug"
  state_set "${prefix}TENANT_ID" "$tenant_id"
}

# As the operator: invites the restaurant's owner.
invite_owner() {
  local prefix=$1 name=$2 owner_email=$3 owner_name=$4 tenant_id
  tenant_id="$(state_get "${prefix}TENANT_ID")"
  expect 201 "Invite $name's owner" POST "/api/v1/platform/tenants/$tenant_id/members/invitations" \
    "{\"email\":\"$owner_email\",\"name\":$(json_string "$owner_name"),\"role\":\"OWNER\"}"
  state_set "${prefix}OWNER_EMAIL" "$owner_email"
}

# As the operator: creates the restaurant's location from its JSON request.
new_location() {
  local prefix=$1 location_id
  expect 201 "Create the location" POST \
    "/api/v1/platform/tenants/$(state_get "${prefix}TENANT_ID")/locations" "$2"
  location_id="$(field id)"
  [ -n "$location_id" ] || die "No id in the new location's answer"
  state_set "${prefix}LOCATION_ID" "$location_id"
}

step_location() {
  local cpu
  for cpu in "$@"; do
    valid_cpu_id "$cpu" || die "Not a CPU id: $cpu (letters, digits, - and _, not starting with Prn)" 2
  done
  if [ $# -gt 0 ] && [ "$(env_value PRINTING_ENABLED)" != true ]; then
    die "Printer ids given, but PRINTING_ENABLED is not true in .env" 2
  fi
  need_tty
  open_session
  local stamp slug owner_email location_id
  stamp="$(date -u +%Y%m%d%H%M%S)"
  slug="rehearsal-$stamp"
  owner_email="owner-$stamp@staging-rehearsal.example"

  part "location: operator sign-in"
  operator_sign_in
  part_done

  part "location: restaurant and owner invitation"
  new_restaurant "" "$slug" "Rehearsal $stamp"
  invite_owner "" "Rehearsal $stamp" "$owner_email" "Rehearsal Owner"
  part_done "$slug"

  part "location: location"
  new_location "" '{"slug":"main","name":"Rehearsal Main St","address":{"line1":"1 Main St","city":"New York","region":"NY","postalCode":"10001","countryCode":"US"},"phone":"+12125550123","timeZone":"America/New_York","currency":"USD","orderPrefix":"RH-"}'
  location_id="$(state_get LOCATION_ID)"
  part_done "$location_id"

  part "location: owner accepts the invitation"
  use_token ""
  : > "$WORK/jar"
  TENANT="$slug"
  expect 204 "Owner CSRF cookie" GET /api/v1/auth/csrf
  accept_invitation OWNER "$owner_email"
  expect 200 "Owner sign-in" POST /api/v1/auth/login \
    "{\"email\":\"$owner_email\",\"password\":$(json_string "$(state_get OWNER_PASSWORD)")}"
  use_token "$(field accessToken)"
  expect 200 "Owner lists locations" GET /api/v1/admin/locations
  grep -q "\"$location_id\"" "$WORK/body" || die "The owner does not see the new location"
  part_done

  if [ $# -eq 0 ]; then
    echo "No printer CPU ids given: printer set-up and test pages skipped."
  else
    location_printers "$location_id" "$@"
  fi

  # Last, so a Stripe refusal doesn't lose the printer results; "payments" can run again alone.
  part "location: payments"
  start_onboarding "$location_id"
}

# Adds each printer by CPU id to the test location, sends each a test page and waits for the jobs.
location_printers() {
  local location_id=$1 cpu
  shift

  part "location: printers and test pages"
  local printer_id
  for cpu in "$@"; do
    # Only whether the printer has a broker account; the password itself is never read here.
    if ! grep -Eq "^MQTT_PRINTER_ACCOUNTS=.*(=|[\"' ])$cpu:" "$ENV_FILE"; then
      echo "Warning: no MQTT_PRINTER_ACCOUNTS pair for $cpu in .env; the printer can't sign in" >&2
    fi
    expect 201 "Add printer $cpu" POST "/api/v1/locations/$location_id/printers" \
      "{\"cpuId\":\"$cpu\",\"name\":\"Printer $cpu\",\"role\":\"RECEIPT\"}"
    printer_id="$(created_id)"
    [ -n "$printer_id" ] || die "No id for printer $cpu"
    expect 200 "Printer $cpu status" GET "/api/v1/locations/$location_id/printers/$printer_id"
    echo "$cpu status: $(cat "$WORK/body")"
    expect 202 "Test page on $cpu" POST "/api/v1/locations/$location_id/printers/$printer_id/test-print"
    echo "$cpu test page: accepted"
  done

  # A job's row is written only when it ends: once its printer confirms it or every send attempt
  # has timed out.
  echo "Waiting up to $WAIT_SECONDS seconds for the printers to answer..."
  local waited done_count
  for ((waited = 0; waited < WAIT_SECONDS; waited += 5)); do
    done_count="$(psql_run -v location="$location_id" <<'SQL'
SELECT count(*) FROM print_jobs WHERE location_id = :'location' AND reason = 'TEST';
SQL
)"
    [ "$done_count" -ge $# ] && break
    sleep 5
  done
  echo "printer | outcome | ended at"
  psql_run -v location="$location_id" <<'SQL'
SELECT printer_name, outcome, created_at FROM print_jobs
WHERE location_id = :'location' AND reason = 'TEST' ORDER BY created_at;
SQL
  local printed
  printed="$(psql_run -v location="$location_id" <<'SQL'
SELECT count(*) FROM print_jobs
WHERE location_id = :'location' AND reason = 'TEST' AND outcome = 'PRINTED';
SQL
)"
  [ "$printed" -ge $# ] || part_failed "only $printed of $# test pages printed"
  part_done "$printed of $# printed"
}

# Signs the test owner in again and starts Stripe onboarding for the test location.
step_payments() {
  local location_id email password
  location_id="$(state_get LOCATION_ID)"
  email="$(state_get OWNER_EMAIL)"
  password="$(state_get OWNER_PASSWORD)"
  if [ -z "$location_id" ] || [ -z "$password" ]; then
    die "No test location; run the location step first"
  fi
  need_tty
  open_session
  TENANT="$(state_get TENANT_SLUG)"
  part "payments: owner sign-in"
  expect 204 "Owner CSRF cookie" GET /api/v1/auth/csrf
  expect 200 "Owner sign-in" POST /api/v1/auth/login \
    "{\"email\":\"$email\",\"password\":\"$password\"}"
  use_token "$(field accessToken)"
  part_done
  part "payments: onboarding"
  start_onboarding "$location_id"
}

# ---------------------------------------------------------------------------------------------
# Seed data for trying the web apps against staging (docs/operations/staging-ui-testing.md): the
# rehearsal restaurant plus four more, each with a location open around the clock, an owner, a menu
# with photos and a published website (look and home page), and a manager, a staff member and three
# customers. Ten sign-ins in all, kept in .rehearsal-state. Each part runs once: a later run does
# only what the state file doesn't record.

# Restaurant 1 is the rehearsal restaurant, whose keys have no prefix; 2 to 5 are the seed ones.
readonly SEED_RESTAURANTS=5
seed_prefix() { if [ "$1" = 1 ]; then echo ""; else echo "R$1_"; fi; }

seed_slug() {
  case $1 in
    2) echo seed-himalaya-kitchen ;;
    3) echo seed-taco-corner ;;
    4) echo seed-pasta-house ;;
    5) echo seed-sushi-bar ;;
  esac
}

seed_name() {
  case $1 in
    2) echo "Himalaya Kitchen" ;;
    3) echo "Taco Corner" ;;
    4) echo "Pasta House" ;;
    5) echo "Sushi Bar" ;;
  esac
}

# The location, as the platform's create-location request takes it.
seed_location() {
  local city region postal zone prefix phone
  case $1 in
    2) city=Queens region=NY postal=11372 zone=America/New_York prefix=HK- phone=+17185550142 ;;
    3) city=Austin region=TX postal=78701 zone=America/Chicago prefix=TC- phone=+15125550143 ;;
    4) city=Chicago region=IL postal=60601 zone=America/Chicago prefix=PH- phone=+13125550144 ;;
    5) city=Seattle region=WA postal=98101 zone=America/Los_Angeles prefix=SB- phone=+12065550145 ;;
  esac
  printf '{"slug":"main","name":"%s %s","address":{"line1":"%s Main St","city":"%s","region":"%s","postalCode":"%s","countryCode":"US"},"phone":"%s","timeZone":"%s","currency":"USD","orderPrefix":"%s"}' \
    "$(seed_name "$1")" "$city" "$1$1" "$city" "$region" "$postal" "$phone" "$zone" "$prefix"
}

# The menu: a category as name|earlier name, then items as name|price|photo|description|earlier
# name. An earlier name is what an older version of this step called the category or item, so a
# restaurant it made is brought up to date rather than given a second one.
seed_menu() {
  case $1 in
    1) printf '%s\n' "Momo and noodles|Staging menu" \
      "Chicken momo|9.00|0000556|Steamed dumplings with tomato and sesame achar.|" \
      "Vegetable chow mein|8.50|0000360|Wok-fried noodles with cabbage, carrot and spring onion.|" \
      "Masala tea|2.50|0000837|Black tea simmered with milk, ginger and cardamom.|" ;;
    2) printf '%s\n' "Nepali favourites" \
      "Dal bhat|12.00|0001758|Lentil soup, steamed rice, seasonal curry and pickle.|" \
      "Chicken sekuwa|11.50|0000079|Chargrilled chicken skewers with timur and lemon.|" \
      "Aloo tama|7.00|0001777|Potato and bamboo shoot curry with black-eyed beans.|" \
      "Vegetable spring rolls|5.00|0000781|Crisp cabbage and carrot rolls with a tamarind dip.|Sel roti" ;;
    3) printf '%s\n' "Burritos and sides|Tacos and sides" \
      "Chicken quesadilla|8.00|0000743|Grilled flour tortilla with chicken, cheese and peppers.|Carnitas taco" \
      "Chicken burrito|9.50|0000004|Grilled chicken, rice, beans and pico de gallo.|Fish taco" \
      "Loaded nachos|7.75|0000902|Tortilla chips, queso, jalapeno and crema.|Elote" \
      "Agua fresca|3.00|0001955|Fresh fruit water, made every morning.|Horchata" ;;
    4) printf '%s\n' "Pasta" \
      "Spaghetti carbonara|15.00|0000440|Egg yolk, pecorino, guanciale and black pepper.|" \
      "Penne arrabbiata|13.00|0000478|Tomato, chilli and garlic with fresh basil.|" \
      "Spaghetti bolognese|16.50|0000024|Beef and pork ragu cooked for four hours.|Lasagna" \
      "Tiramisu|7.00|0000531|Espresso-soaked savoiardi and mascarpone cream.|" ;;
    5) printf '%s\n' "Sushi" \
      "Salmon nigiri|6.00|0000111|Seared salmon over seasoned rice, two pieces.|" \
      "California roll|8.00|0000112|Crab, avocado and cucumber, eight pieces.|" \
      "Miso ramen|12.00|0000694|Rich miso broth, noodles, egg and spring onion.|Miso soup" \
      "Salmon sashimi|11.00|0001843|Six slices of fresh salmon with daikon and shiso.|Edamame" ;;
  esac
}

# Food photos from a public repository of photos licensed for free use, pinned to one commit so
# they never change (sources and licences: docs/operations/staging-ui-testing.md).
readonly SEED_PHOTOS=https://raw.githubusercontent.com/feedmejefferson/images/cedc596c3c67957da9fee70d96e3c004b71e8240/images
photo() { printf '%s/%s.jpg' "$SEED_PHOTOS" "$1"; }

# The look an operator picks: theme, header, top and footer. Only HIMAL, CORNER and TABLE are drawn
# by the storefront today; any other theme falls back to HIMAL.
seed_look() {
  case $1 in
    1) echo HIMAL INFO_STRIP CHANGING_PHOTOS COLUMNS ;;
    2) echo HIMAL CENTERED STILL_PHOTO BIG_NAME ;;
    3) echo CORNER FLOATING CHANGING_PHOTOS ORDER_BUTTON ;;
    4) echo TABLE OVER_PHOTO STILL_PHOTO COLUMNS ;;
    5) echo TABLE MINIMAL CHANGING_PHOTOS SIMPLE ;;
  esac
}

# The home page content an owner publishes. $1..$4 are the menu item ids, in seed_menu's order.
seed_content() {
  local n=$1 d1=$2 d2=$3 d3=$4 d4=${5:-$4}
  case $n in
    1) cat <<EOF
{"top":{"heading":"Momo, noodles and masala tea","text":"Hand-folded momo and noodles on Main Street, open around the clock.","imageUrls":["$(photo 0000002)","$(photo 0000556)","$(photo 0000360)"]},
"sections":[
{"type":"FEATURED_DISHES","enabled":true,"heading":"Today's favourites","items":[{"menuItemId":"$d1"},{"menuItemId":"$d2"},{"menuItemId":"$d3"}]},
{"type":"MOVING_STRIP","enabled":true,"items":[{"title":"Hand-folded momo"},{"title":"Wok-fresh noodles"},{"title":"Chai all day"}]},
{"type":"STORY","enabled":true,"heading":"Made to order","text":"Every momo is folded by hand when you order, and our tea simmers all day.","imageUrl":"$(photo 0000064)"},
{"type":"OFFER","enabled":true,"heading":"Momo Monday","text":"Pick up a plate of momo with a masala tea for an easy lunch.","imageUrl":"$(photo 0000472)"},
{"type":"GALLERY","enabled":true,"heading":"From our kitchen","items":[{"imageUrl":"$(photo 0000556)","title":"Chicken momo"},{"imageUrl":"$(photo 0000360)","title":"Chow mein"},{"imageUrl":"$(photo 0000837)","title":"Masala tea"}]},
{"type":"QUESTIONS","enabled":true,"items":[{"title":"Do you have vegetarian momo?","text":"Not yet, but the chow mein is vegetarian."},{"title":"How long does pickup take?","text":"Most orders are ready in 15 to 20 minutes."}]},
{"type":"LOCATIONS","enabled":true,"heading":"Find us"}]}
EOF
      ;;
    2) cat <<EOF
{"top":{"heading":"Home cooking from the Himalayas","text":"Dal bhat, sekuwa and fresh sel roti in Queens.","imageUrls":["$(photo 0000290)"]},
"sections":[
{"type":"DISH_SPOTLIGHTS","enabled":true,"items":[{"menuItemId":"$d1","text":"The meal Nepal runs on: lentils, rice, curry and pickle, with refills of dal."},{"menuItemId":"$d2"}]},
{"type":"STORY","enabled":true,"heading":"A family kitchen","text":"Our recipes come from a home kitchen in Pokhara, cooked the way our grandmother taught us.","imageUrl":"$(photo 0000806)"},
{"type":"FEATURED_DISHES","enabled":true,"heading":"From the menu","items":[{"menuItemId":"$d1"},{"menuItemId":"$d2"},{"menuItemId":"$d3"},{"menuItemId":"$d4"}]},
{"type":"FEATURING","enabled":true,"heading":"Good to know","items":[{"title":"Vegetarian dishes"},{"title":"Spice on request"},{"title":"Halal chicken"}]},
{"type":"GALLERY","enabled":true,"heading":"From the kitchen","items":[{"imageUrl":"$(photo 0001758)","title":"Dal bhat"},{"imageUrl":"$(photo 0000079)","title":"Sekuwa"},{"imageUrl":"$(photo 0000271)","title":"On the grill"}]},
{"type":"QUESTIONS","enabled":true,"items":[{"title":"How spicy is the food?","text":"Mild by default. Ask for extra timur or chilli in the order notes."},{"title":"Do you cater?","text":"Yes, for groups of 10 or more. Call us to plan the menu."}]},
{"type":"LOCATIONS","enabled":true}]}
EOF
      ;;
    3) cat <<EOF
{"top":{"heading":"Burritos on the corner","text":"Burritos, quesadillas, nachos and agua fresca in downtown Austin.","imageUrls":["$(photo 0000902)","$(photo 0000743)","$(photo 0000004)"]},
"sections":[
{"type":"MOVING_STRIP","enabled":true,"items":[{"title":"Tortillas pressed daily"},{"title":"Salsas made every morning"},{"title":"Open late"}]},
{"type":"FEATURED_DISHES","enabled":true,"heading":"Corner classics","items":[{"menuItemId":"$d1"},{"menuItemId":"$d2"},{"menuItemId":"$d3"},{"menuItemId":"$d4"}]},
{"type":"OFFER","enabled":true,"heading":"Burrito Tuesday","text":"A chicken burrito and an agua fresca, ready in ten minutes.","imageUrl":"$(photo 0000767)"},
{"type":"STORY","enabled":true,"heading":"From a food truck to the corner","text":"We started with one truck and two salsas. The truck retired, the salsas stayed.","imageUrl":"$(photo 0000032)"},
{"type":"GALLERY","enabled":true,"items":[{"imageUrl":"$(photo 0000767)","title":"Burritos"},{"imageUrl":"$(photo 0000743)","title":"Quesadillas"},{"imageUrl":"$(photo 0000902)","title":"Nachos"}]},
{"type":"QUESTIONS","enabled":true,"items":[{"title":"Do you have vegetarian options?","text":"Yes. Any burrito or quesadilla can be made with grilled vegetables."}]},
{"type":"LOCATIONS","enabled":true,"heading":"Come by"}]}
EOF
      ;;
    4) cat <<EOF
{"top":{"heading":"Fresh pasta, every day","text":"Rolled by hand each morning and served the Roman way.","imageUrls":["$(photo 0000436)"]},
"sections":[
{"type":"STORY","enabled":true,"heading":"Our table is yours","text":"Pasta House began as Sunday lunch for friends. Now the table is longer and the sauce still cooks for four hours.","imageUrl":"$(photo 0000387)"},
{"type":"DISH_SPOTLIGHTS","enabled":true,"items":[{"menuItemId":"$d1"},{"menuItemId":"$d3"}]},
{"type":"FEATURED_DISHES","enabled":true,"heading":"On the menu","items":[{"menuItemId":"$d1"},{"menuItemId":"$d2"},{"menuItemId":"$d3"},{"menuItemId":"$d4"}]},
{"type":"OFFER","enabled":true,"heading":"Pasta for two","text":"Two pastas and a tiramisu to share, for a quiet night in.","imageUrl":"$(photo 0000320)"},
{"type":"GALLERY","enabled":true,"heading":"In the kitchen","items":[{"imageUrl":"$(photo 0000440)","title":"Carbonara"},{"imageUrl":"$(photo 0000213)","title":"Fusilli"},{"imageUrl":"$(photo 0000531)","title":"Tiramisu"}]},
{"type":"LOCATIONS","enabled":true}]}
EOF
      ;;
    5) cat <<EOF
{"top":{"heading":"Sushi made in front of you","text":"Nigiri, rolls and ramen near Pike Place.","imageUrls":["$(photo 0000170)","$(photo 0000749)","$(photo 0000597)"]},
"sections":[
{"type":"FEATURED_DISHES","enabled":true,"heading":"Chef's picks","items":[{"menuItemId":"$d1"},{"menuItemId":"$d2"},{"menuItemId":"$d3"},{"menuItemId":"$d4"}]},
{"type":"STORY","enabled":true,"heading":"Rice first","text":"Good sushi starts with the rice. Ours is washed, rested and seasoned by hand every few hours.","imageUrl":"$(photo 0000675)"},
{"type":"FEATURING","enabled":true,"items":[{"title":"Fish delivered daily"},{"title":"Vegetarian rolls"},{"title":"Gluten-free soy sauce"}]},
{"type":"GALLERY","enabled":true,"heading":"At the counter","items":[{"imageUrl":"$(photo 0000111)","title":"Seared salmon"},{"imageUrl":"$(photo 0000112)","title":"California roll"},{"imageUrl":"$(photo 0000581)","title":"Maki"}]},
{"type":"QUESTIONS","enabled":true,"items":[{"title":"Is the fish raw?","text":"The nigiri is lightly seared. Ask us about raw options."},{"title":"Can I order for an office?","text":"Yes. Place the order a day ahead and we will have it ready."}]},
{"type":"LOCATIONS","enabled":true,"heading":"Visit the counter"}]}
EOF
      ;;
  esac
}

step_testdata() {
  local n missing=0 stamp origins
  case ",$(env_value COMPOSE_PROFILES)," in
    *,mailpit,*) ;;
    *) die "testdata reads its emails from Mailpit, and COMPOSE_PROFILES in .env has no mailpit" 2 ;;
  esac
  if [ -z "$(state_get TENANT_SLUG)" ] || [ -z "$(state_get LOCATION_ID)" ] \
    || [ -z "$(state_get OWNER_PASSWORD)" ]; then
    die "No rehearsal restaurant; run the location step first" 2
  fi
  # Every new sign-in waits on an email, so find out now rather than halfway.
  curl -s --fail --max-time 10 -o /dev/null "http://127.0.0.1:$(mail_port)/api/v1/info" < /dev/null \
    || die "Mailpit doesn't answer on 127.0.0.1:$(mail_port); start it with docker compose -f compose.yaml up -d mailpit" 2
  for ((n = 1; n <= SEED_RESTAURANTS; n++)); do
    [ -n "$(state_get "$(seed_prefix "$n")LOCATION_ID")" ] || missing=1
    [ -n "$(state_get "$(seed_prefix "$n")LOOK_SET")" ] || missing=1
  done
  open_session
  stamp="$(date -u +%Y%m%d%H%M%S)"

  # Only an operator creates restaurants and picks their look, so the operator signs in only while
  # one of those is left to do.
  if [ "$missing" = 1 ]; then
    need_tty
    part "testdata: operator sign-in"
    operator_sign_in
    part_done
    for ((n = 2; n <= SEED_RESTAURANTS; n++)); do
      seed_restaurant "$n" "$stamp"
    done
    for ((n = 1; n <= SEED_RESTAURANTS; n++)); do
      seed_look_for "$n"
    done
  fi

  for ((n = 1; n <= SEED_RESTAURANTS; n++)); do
    seed_as_owner "$n" "$stamp"
  done

  echo "Five restaurants have a menu with photos and a published website. Ten sign-ins (five"
  echo "owners, a manager, a staff member, three customers) are in"
  echo "$PWD/$STATE_FILE, readable only by $(id -un). The operator signs in as $(state_get OPERATOR_EMAIL)."
  origins=""
  for ((n = 1; n <= SEED_RESTAURANTS; n++)); do
    origins+="${origins:+,}http://$(state_get "$(seed_prefix "$n")TENANT_SLUG").localhost:3000"
  done
  echo "Storefronts run locally open at these addresses; add the ones you use to"
  echo "CORS_ALLOWED_ORIGINS in .env: $origins"
}

# As the operator: creates seed restaurant N and its location and invites its owner, skipping
# what the state file already has.
seed_restaurant() {
  local n=$1 stamp=$2 prefix name
  prefix="$(seed_prefix "$n")"
  name="$(seed_name "$n")"
  [ -z "$(state_get "${prefix}LOCATION_ID")" ] || return 0
  part "testdata: $name"
  if [ -z "$(state_get "${prefix}TENANT_ID")" ]; then
    new_restaurant "$prefix" "$(seed_slug "$n")" "$name"
  fi
  if [ -z "$(state_get "${prefix}OWNER_EMAIL")" ]; then
    invite_owner "$prefix" "$name" "owner-$(seed_slug "$n")-$stamp@staging-rehearsal.example" \
      "$name Owner"
  fi
  new_location "$prefix" "$(seed_location "$n")"
  part_done "$(seed_slug "$n")"
}

# As restaurant N's owner: accepts the invitation if it is still open, opens the location around
# the clock, adds the menu with its photos and publishes the home page; restaurant 1 also gets a
# manager and a staff member, and restaurants 1 to 3 a customer each.
seed_as_owner() {
  local n=$1 stamp=$2 prefix slug location_id owner_token role
  prefix="$(seed_prefix "$n")"
  slug="$(state_get "${prefix}TENANT_SLUG")"
  location_id="$(state_get "${prefix}LOCATION_ID")"
  TENANT="$slug"
  use_token ""
  : > "$WORK/jar"
  expect 204 "CSRF cookie" GET /api/v1/auth/csrf
  if [ -z "$(state_get "${prefix}OWNER_PASSWORD")" ]; then
    part "testdata: $slug owner accepts the invitation"
    accept_invitation "${prefix}OWNER" "$(state_get "${prefix}OWNER_EMAIL")"
    part_done
  fi
  expect 200 "$slug owner sign-in" POST /api/v1/auth/login \
    "{\"email\":$(json_string "$(state_get "${prefix}OWNER_EMAIL")"),\"password\":$(json_string "$(state_get "${prefix}OWNER_PASSWORD")")}"
  owner_token="$(field accessToken)"
  use_token "$owner_token"

  if [ -z "$(state_get "${prefix}OPEN_ALL_WEEK")" ]; then
    part "testdata: $slug open around the clock"
    expect 200 "Read the location" GET "/api/v1/admin/locations/$location_id"
    with_header "If-Match: $(response_header ETag)"
    expect 200 "Open every day, all day" PUT "/api/v1/admin/locations/$location_id/hours" \
      "{\"windows\":[$(open_all_week_windows)]}"
    state_set "${prefix}OPEN_ALL_WEEK" yes
    part_done
  fi

  if [ -z "$(state_get "${prefix}MENU_DONE")" ]; then
    seed_menu_for "$n" "$prefix" "$location_id"
  fi
  if [ -z "$(state_get "${prefix}DISHES_DONE")" ]; then
    seed_dishes_for "$n" "$prefix"
  fi
  if [ -z "$(state_get "${prefix}DESIGN_PUBLISHED")" ]; then
    seed_design_for "$n" "$prefix"
  fi

  if [ "$n" = 1 ]; then
    for role in MANAGER STAFF; do
      if [ -z "$(state_get "${role}_PASSWORD")" ]; then
        invite_member "$role" "$stamp" "$location_id"
        use_token "$owner_token"
      fi
    done
  fi

  if [ "$n" -le 3 ] && [ -z "$(state_get "${prefix}CUSTOMER_VERIFIED")" ]; then
    sign_up_customer "$prefix" "$slug" "$stamp"
  fi
}

# Adds the menu with its photos, recording the category and each item as it goes, so a run that
# stops partway carries on from the next item rather than starting another category.
seed_menu_for() {
  local n=$1 prefix=$2 location_id=$3 category added name price image description
  local -a lines
  mapfile -t lines < <(seed_menu "$n")
  part "testdata: $(state_get "${prefix}TENANT_SLUG") menu"
  category="$(state_get "${prefix}MENU_CATEGORY_ID")"
  if [ -z "$category" ]; then
    expect 201 "Add a menu category" POST /api/v1/menu/categories \
      "{\"name\":$(json_string "${lines[0]%%|*}"),\"locationId\":\"$location_id\"}"
    category="$(field id)"
    [ -n "$category" ] || die "No id in the new category's answer"
    state_set "${prefix}MENU_CATEGORY_ID" "$category"
  fi
  added="$(state_get "${prefix}MENU_ITEMS_ADDED")"
  added=${added:-0}
  for line in "${lines[@]:$((added + 1))}"; do
    IFS='|' read -r name price image description _ <<< "$line"
    expect 201 "Add $name" POST /api/v1/menu/items \
      "{\"categoryId\":\"$category\",\"locationId\":\"$location_id\",\"name\":$(json_string "$name"),\"price\":\"$price\",\"description\":$(json_string "$description"),\"imageUrl\":\"$(photo "$image")\"}"
    added=$((added + 1))
    state_set "${prefix}DISH_${added}_ID" "$(field id)"
    state_set "${prefix}MENU_ITEMS_ADDED" "$added"
  done
  state_set "${prefix}MENU_DONE" yes
  # A run of an older version that stopped partway added the first items without photos or
  # recorded ids; leave those to seed_dishes_for.
  local i
  for ((i = 1; i <= added; i++)); do
    [ -n "$(state_get "${prefix}DISH_${i}_ID")" ] || { part_done "$added items"; return 0; }
  done
  state_set "${prefix}DISHES_DONE" yes
  part_done "$added items"
}

# One object to a line, from an answer that is a JSON array of flat objects.
json_objects() { sed -e 's/^\[//' -e 's/\]$//' -e 's/},{"id"/}\n{"id"/g' "$WORK/body"; }

# For a menu an older version of this step added without photos: finds each item by its name or
# earlier name and gives it its name, price, description and photo.
seed_dishes_for() {
  local n=$1 prefix=$2 line name price image description earlier index=0 item id version category
  local -a lines
  mapfile -t lines < <(seed_menu "$n")
  part "testdata: $(state_get "${prefix}TENANT_SLUG") dish photos"
  IFS='|' read -r name earlier <<< "${lines[0]}"
  if [ -n "$earlier" ]; then
    category="$(state_get "${prefix}MENU_CATEGORY_ID")"
    expect 200 "List the menu categories" GET \
      "/api/v1/menu/categories?locationId=$(state_get "${prefix}LOCATION_ID")"
    item="$(json_objects | grep -F "{\"id\":\"$category\"," | head -n 1 || true)"
    if [[ "$item" == *"\"name\":$(json_string "$earlier"),"* ]]; then
      version="$(printf '%s' "$item" | sed -n 's/.*"version":\([0-9]*\).*/\1/p')"
      [ -n "$version" ] || die "Can't read the version of the $earlier menu"
      with_header "If-Match: \"$version\""
      with_header "Content-Type: application/merge-patch+json"
      expect 200 "Rename the menu" PATCH "/api/v1/menu/categories/$category" \
        "{\"name\":$(json_string "$name")}"
    fi
  fi
  expect 200 "List the menu items" GET \
    "/api/v1/menu/items?categoryId=$(state_get "${prefix}MENU_CATEGORY_ID")"
  json_objects > "$WORK/items"
  for line in "${lines[@]:1}"; do
    index=$((index + 1))
    IFS='|' read -r name price image description earlier <<< "$line"
    item="$(grep -F "\"name\":$(json_string "$name")," "$WORK/items" | head -n 1 || true)"
    if [ -z "$item" ] && [ -n "$earlier" ]; then
      item="$(grep -F "\"name\":$(json_string "$earlier")," "$WORK/items" | head -n 1 || true)"
    fi
    [ -n "$item" ] || die "No menu item named $name${earlier:+ or $earlier}"
    id="$(printf '%s' "$item" | sed -n 's/^{"id":"\([0-9a-f-]*\)".*/\1/p')"
    version="$(printf '%s' "$item" | sed -n 's/.*"version":\([0-9]*\).*/\1/p')"
    if [ -z "$id" ] || [ -z "$version" ]; then die "Can't read the id and version of $name"; fi
    with_header "If-Match: \"$version\""
    with_header "Content-Type: application/merge-patch+json"
    expect 200 "Update $name" PATCH "/api/v1/menu/items/$id" \
      "{\"name\":$(json_string "$name"),\"price\":\"$price\",\"description\":$(json_string "$description"),\"imageUrl\":\"$(photo "$image")\"}"
    state_set "${prefix}DISH_${index}_ID" "$id"
  done
  state_set "${prefix}DISHES_DONE" yes
  part_done "$index items"
}

# As the owner: saves the home page content as a draft and publishes it.
seed_design_for() {
  local n=$1 prefix=$2
  part "testdata: $(state_get "${prefix}TENANT_SLUG") home page"
  expect 200 "Read the website design" GET /api/v1/admin/site-design
  with_header "If-Match: $(response_header ETag)"
  expect 200 "Save the home page draft" PUT /api/v1/admin/site-design/draft \
    "$(seed_content "$n" "$(state_get "${prefix}DISH_1_ID")" "$(state_get "${prefix}DISH_2_ID")" \
      "$(state_get "${prefix}DISH_3_ID")" "$(state_get "${prefix}DISH_4_ID")")"
  with_header "If-Match: $(response_header ETag)"
  expect 200 "Publish the home page" POST /api/v1/admin/site-design/publish
  state_set "${prefix}DESIGN_PUBLISHED" yes
  part_done
}

# As the operator: picks restaurant N's theme, header, top and footer, which go live at once. The
# rehearsal restaurant also gets a name a visitor would expect in place of "Rehearsal <time>".
seed_look_for() {
  local n=$1 prefix theme header top footer tenant path
  prefix="$(seed_prefix "$n")"
  [ -z "$(state_get "${prefix}LOOK_SET")" ] || return 0
  read -r theme header top footer <<< "$(seed_look "$n")"
  tenant="/api/v1/platform/tenants/$(state_get "${prefix}TENANT_ID")"
  path="$tenant/site-design"
  part "testdata: $(state_get "${prefix}TENANT_SLUG") look"
  if [ "$n" = 1 ]; then
    expect 200 "Read the restaurant" GET "$tenant"
    with_header "If-Match: $(response_header ETag)"
    expect 200 "Rename the restaurant" PUT "$tenant" "{\"name\":\"Momo House\"}"
  fi
  expect 200 "Read the website design" GET "$path"
  with_header "If-Match: $(response_header ETag)"
  expect 200 "Pick the look" PUT "$path/look" \
    "{\"theme\":\"$theme\",\"header\":\"$header\",\"top\":\"$top\",\"footer\":\"$footer\"}"
  state_set "${prefix}LOOK_SET" yes
  part_done "$theme, $header, $top, $footer"
}

# A response header from the last call, without the line ending.
response_header() {
  sed -n "s/^$1:[[:space:]]*//Ip" "$WORK/headers" | tail -n 1 | tr -d '\r'
}

# Opening hours of 00:00 to 00:00 on every day: open around the clock.
open_all_week_windows() {
  local day sep=""
  for day in MONDAY TUESDAY WEDNESDAY THURSDAY FRIDAY SATURDAY SUNDAY; do
    printf '%s{"day":"%s","opensAt":"00:00:00","closesAt":"00:00:00"}' "$sep" "$day"
    sep=","
  done
}

# Sets a password from the newest invitation email to EMAIL, as the accept-invite page does, and
# records both under KEY_EMAIL and KEY_PASSWORD. Expects a fresh CSRF cookie and no token.
accept_invitation() {
  local key=$1 email=$2 token password
  token="$(invitation_token "$email")"
  [ -n "$token" ] || die "No token in the invitation email to $email"
  password="$(openssl rand -base64 24)"
  expect 204 "Set a password from the invitation" POST /api/v1/auth/password/reset \
    "{\"token\":\"$token\",\"password\":\"$password\"}"
  state_set "${key}_EMAIL" "$email"
  state_set "${key}_PASSWORD" "$password"
}

# As the owner: invites a manager or staff member, gives them the location, and sets their
# password from the invitation email. The invitation is recorded before the email is read, so a
# run that stops there finishes the same invitation next time. Leaves a fresh CSRF cookie and no
# token.
invite_member() {
  local role=$1 stamp=$2 location_id=$3 lower email user_id
  lower="$(printf '%s' "$role" | tr '[:upper:]' '[:lower:]')"
  part "testdata: $lower"
  email="$(state_get "${role}_EMAIL")"
  user_id="$(state_get "${role}_USER_ID")"
  if [ -z "$user_id" ]; then
    email="$lower-$stamp@staging-rehearsal.example"
    expect 201 "Invite the $lower" POST /api/v1/admin/users/invitations \
      "{\"email\":\"$email\",\"name\":\"Staging ${role:0:1}${lower:1}\",\"role\":\"$role\"}"
    user_id="$(field id)"
    [ -n "$user_id" ] || die "No id in the $lower's invitation answer"
    state_set "${role}_EMAIL" "$email"
    state_set "${role}_USER_ID" "$user_id"
  fi
  # Giving the location again changes nothing.
  expect 204 "Give the $lower the location" PUT "/api/v1/locations/$location_id/staff/$user_id"
  use_token ""
  : > "$WORK/jar"
  expect 204 "CSRF cookie" GET /api/v1/auth/csrf
  accept_invitation "$role" "$email"
  expect 200 "The $lower signs in" POST /api/v1/auth/login \
    "{\"email\":\"$email\",\"password\":$(json_string "$(state_get "${role}_PASSWORD")")}"
  use_token ""
  : > "$WORK/jar"
  expect 204 "CSRF cookie" GET /api/v1/auth/csrf
  part_done "$email"
}

# Signs a customer up at SLUG with Cloudflare's test response, which only the test keys accept,
# confirms the email from Mailpit, and signs in, as the storefront's pages do. The sign-up is
# recorded before the email is read, so a run that stops there confirms the same account next time.
sign_up_customer() {
  local prefix=$1 slug=$2 email password token
  part "testdata: $slug customer"
  use_token ""
  : > "$WORK/jar"
  expect 204 "CSRF cookie" GET /api/v1/auth/csrf
  email="$(state_get "${prefix}CUSTOMER_EMAIL")"
  password="$(state_get "${prefix}CUSTOMER_PASSWORD")"
  if [ -z "$email" ]; then
    email="customer-$slug-$3@staging-rehearsal.example"
    password="$(openssl rand -base64 24)"
    with_header "X-Turnstile-Token: $TURNSTILE_TEST_RESPONSE"
    expect 202 "Customer sign-up" POST /api/v1/auth/register \
      "{\"email\":\"$email\",\"password\":\"$password\",\"name\":\"Staging Customer\"}"
    state_set "${prefix}CUSTOMER_EMAIL" "$email"
    state_set "${prefix}CUSTOMER_PASSWORD" "$password"
  fi
  token="$(invitation_token "$email")"
  [ -n "$token" ] || die "No token in the customer's confirmation email"
  expect 204 "Customer confirms the email" POST /api/v1/auth/email/verify "{\"token\":\"$token\"}"
  state_set "${prefix}CUSTOMER_VERIFIED" yes
  expect 200 "Customer signs in" POST /api/v1/auth/login \
    "{\"email\":\"$email\",\"password\":\"$password\"}"
  part_done "$email"
}

step_smoke() {
  open_session
  local failures=0 slug location_id email password
  slug="$(state_get TENANT_SLUG)"
  location_id="$(state_get LOCATION_ID)"
  email="$(state_get OWNER_EMAIL)"
  password="$(state_get OWNER_PASSWORD)"

  check() {
    local want=$1 what=$2 status
    shift 2
    status="$(call "$@")"
    if [ "$status" = "$want" ]; then
      echo "PASS  $what (HTTP $status)"
    else
      echo "FAIL  $what: HTTP $status, expected $want"
      failures=$((failures + 1))
    fi
  }

  TENANT=""
  check 200 "/livez" GET /livez
  check 200 "/readyz" GET /readyz
  TENANT="no-such-tenant-$(openssl rand -hex 4)"
  check 404 "Unknown tenant on a public route" GET /api/v1/locations
  if [ -z "$slug" ] || [ -z "$location_id" ]; then
    echo "FAIL  No test restaurant: run the location step first"
    failures=$((failures + 1))
  else
    TENANT="$slug"
    check 401 "Admin route without a token" GET /api/v1/admin/locations
    check 200 "Storefront client config" GET /api/v1/client-config
    check 200 "Storefront location" GET "/api/v1/locations/$location_id"
    check 200 "Storefront menu" GET "/api/v1/locations/$location_id/menu"
    check 204 "Owner CSRF cookie" GET /api/v1/auth/csrf
    check 200 "Owner sign-in" POST /api/v1/auth/login \
      "{\"email\":\"$email\",\"password\":\"$password\"}"
    use_token "$(field accessToken)"
    check 200 "Owner lists locations" GET /api/v1/admin/locations
    if ! grep -q "\"$location_id\"" "$WORK/body"; then
      echo "FAIL  The owner's list lacks the test location"
      failures=$((failures + 1))
    fi
  fi
  [ "$failures" -eq 0 ] || die "$failures smoke check(s) failed"
  echo "All smoke checks passed"
}

# shellcheck disable=SC2016
# Writes the export and its row counts. Every command is checked by hand, because the caller runs
# it as an if condition, where set -e does not apply.
backup_export() {
  local name=$1
  (umask 077 && dc exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' \
    < /dev/null > "$name.dump.part") || return 1
  [ -s "$name.dump.part" ] || { echo "The export is empty" >&2; return 1; }
  mv "$name.dump.part" "$name.dump" || return 1
  (umask 077 && psql_run < postgres/row-counts.sql > "$name.counts") || return 1
}

# The staging export from docs/operations/backup-and-restore.md, taken with the app stopped, as
# at launch while writes are closed, so its row counts are exactly the export's.
step_backup() {
  local name
  name="backups/rehearsal-$(date -u +%Y%m%dT%H%M%SZ)"
  [ -d backups ] || mkdir -m 700 backups
  part "backup: out of traffic"
  dc stop app
  part_done
  part "backup: export"
  if ! backup_export "$name"; then
    # Don't leave staging out of traffic because the export failed.
    dc start app || true
    part_failed "The export failed; the app was started again"
  fi
  state_set BACKUP "$name"
  part_done "$(du -h "$name.dump" | cut -f1) $name.dump"
  part "backup: back in traffic"
  dc start app
  wait_ready
  part_done
}

# shellcheck disable=SC2016
# The rollback the launch allows before writes reopen (ADR 0009): take the app out of traffic,
# restore the export over the database, check it holds the same rows, and start the app on it.
step_rollback() {
  local name since
  name="$(state_get BACKUP)"
  if [ -z "$name" ] || [ ! -s "$name.dump" ] || [ ! -f "$name.counts" ]; then
    die "No export yet; run backup first"
  fi
  since="$(iso "$(date +%s)")"
  part "rollback: out of traffic"
  dc stop app
  part_done
  part "rollback: restore"
  dc exec -T postgres sh -c \
    'dropdb -U "$POSTGRES_USER" --force "$POSTGRES_DB" && createdb -U "$POSTGRES_USER" "$POSTGRES_DB"' \
    < /dev/null
  dc exec -T postgres sh -c 'pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --exit-on-error' \
    < "$name.dump"
  part_done "$name.dump"
  # Counted before the app starts, so rows the app writes once it runs can't hide a gap.
  part "rollback: row counts"
  psql_run < postgres/row-counts.sql > "$name.restored-counts"
  diff "$name.counts" "$name.restored-counts" || part_failed "row counts differ from the export's"
  part_done "$(wc -l < "$name.counts") tables match"
  part "rollback: start and ready"
  dc up -d --wait --wait-timeout "$READY_SECONDS" app
  wait_ready
  part_done
  # "Starts clean" (KAN-170): an error logged while the app starts on the restored database fails
  # the rollback, even though /readyz answers. Logs that can't be read fail it too, so the check
  # never passes without having looked.
  part "rollback: starts clean"
  local app_logs
  app_logs="$(dc logs --no-log-prefix --since "$since" app 2>&1)" \
    || part_failed "could not read the app's logs to check its start"
  if grep -q '"level":"ERROR"' <<< "$app_logs"; then
    part_failed "the app logged errors since the rollback began; see: docker compose logs app"
  fi
  part_done
}

step_report() {
  [ -f "$LOG_FILE" ] || die "No timing record for today ($LOG_FILE)"
  if command -v column > /dev/null; then column -t -s $'\t' "$LOG_FILE"; else cat "$LOG_FILE"; fi
}

# ---------------------------------------------------------------------------------------------
# Command line

YES_DELETE=0
COMMIT=unknown
EXPECT_MIGRATION=""
OPERATOR_NAME="Platform Ops"
ARGS=()
while [ $# -gt 0 ]; do
  case "$1" in
    "$DELETE_FLAG") YES_DELETE=1 ;;
    --commit) COMMIT="${2:?--commit needs a value}"; shift ;;
    --expect-migration) EXPECT_MIGRATION="${2:?--expect-migration needs a value}"; shift ;;
    --operator-name) OPERATOR_NAME="${2:?--operator-name needs a value}"; shift ;;
    -h | --help) usage; exit 0 ;;
    -*) usage >&2; exit 2 ;;
    *) ARGS+=("$1") ;;
  esac
  shift
done
[ ${#ARGS[@]} -gt 0 ] || { usage >&2; exit 2; }
STEP="${ARGS[0]}"
ARGS=("${ARGS[@]:1}")

need_deploy_dir
case "$STEP" in
  fresh | rollback)
    require_staging_delete "$STEP"
    timed "$STEP"
    ;;
  deploy | migrations | operator | location | payments | smoke | backup | testdata)
    require_staging
    timed "$STEP" ${ARGS[@]+"${ARGS[@]}"}
    ;;
  report)
    step_report
    ;;
  all)
    require_staging_delete all
    [ ${#ARGS[@]} -ge 2 ] || die "all needs IMAGE and the operator's EMAIL" 2
    image="${ARGS[0]}"
    email="${ARGS[1]}"
    printers=("${ARGS[@]:2}")
    started=$(date +%s)
    timed fresh
    timed deploy "$image"
    timed migrations
    timed operator "$email"
    timed location ${printers[@]+"${printers[@]}"}
    timed smoke
    timed backup
    timed rollback
    timed smoke
    record "all" "$started" "$(date +%s)" pass
    ;;
  *)
    usage >&2
    exit 2
    ;;
esac
