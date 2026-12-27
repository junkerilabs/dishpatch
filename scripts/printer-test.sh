#!/usr/bin/env bash
# Local real-printer test (docs/operations/printer-test.md). With the local stack running, it makes
# a test restaurant, adds each printer by CPU id, sends each a test page and prints how each job
# ended. Local development only: it writes to the local database through docker compose.
#
# Usage, from the repository root: scripts/printer-test.sh CPUID [CPUID...]
set -euo pipefail

readonly API="${API:-http://localhost:8080}"
readonly TENANT=printer-test
readonly EMAIL=owner@printer-test.example
readonly WAIT_SECONDS="${WAIT_SECONDS:-120}"

if [ $# -eq 0 ]; then
  echo "usage: $0 CPUID [CPUID...]" >&2
  exit 2
fi
for cpu in "$@"; do
  # The application's own rule (Printer.CPU_ID_PATTERN), checked here so a typo fails early.
  if ! [[ "$cpu" =~ ^[A-Za-z0-9_-]{1,64}$ ]] || [[ "$cpu" == Prn* ]]; then
    echo "not a CPU id: $cpu (letters, digits, - and _, not starting with Prn)" >&2
    exit 2
  fi
done
[ -f .env ] || { echo "run from the repository root, next to .env" >&2; exit 2; }

env_value() { sed -n "s/^$1=//p" .env; }
POSTGRES_USER="$(env_value POSTGRES_USER)"
POSTGRES_DB="$(env_value POSTGRES_DB)"

# Runs SQL from stdin; values arrive as psql variables (:'name'), never spliced into the text.
sql() {
  docker compose exec -T postgres \
    psql -v ON_ERROR_STOP=1 -qAt -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"
}

PASSWORD="$(openssl rand -base64 18)"
JAR="$(mktemp)"
trap 'rm -f "$JAR"' EXIT
TOKEN=""

# Either name: __Host-XSRF-TOKEN, or XSRF-TOKEN from a release before KAN-327.
xsrf() { awk '$6 ~ /^(__Host-)?XSRF-TOKEN$/ { print $7 }' "$JAR" | tail -n 1; }

# Calls the API as the test owner, with the CSRF cookie and header every unsafe request needs.
api() {
  local method=$1 path=$2
  shift 2
  local auth=()
  if [ -n "$TOKEN" ]; then auth=(-H "Authorization: Bearer $TOKEN"); fi
  curl -s -c "$JAR" -b "$JAR" -X "$method" ${auth[@]+"${auth[@]}"} \
    -H "X-Tenant: $TENANT" -H "X-XSRF-TOKEN: $(xsrf)" -H "Content-Type: application/json" \
    "$API$path" "$@"
}

# The last path segment of a response's Location header.
created_id() { sed -n 's#^[Ll]ocation: .*/\([0-9a-f-]*\).*#\1#p' | tr -d '\r'; }

curl -sf -o /dev/null "$API/actuator/health" \
  || { echo "the application is not answering at $API" >&2; exit 1; }

TENANT_ID="$(sql -v slug="$TENANT" <<'SQL'
insert into tenants (id, slug, name) values (gen_random_uuid(), :'slug', 'Printer test')
on conflict (slug) do nothing;
select id from tenants where slug = :'slug';
SQL
)"

# A new owner each run, so no password is ever stored or reused.
sql -v tenant="$TENANT_ID" -v email="$EMAIL" <<'SQL'
delete from users where tenant_id = :'tenant' and email = :'email';
SQL
api GET /api/v1/auth/csrf -o /dev/null
status="$(api POST /api/v1/auth/register -o /dev/null -w '%{http_code}' \
  -d "$(printf '{"email":"%s","password":"%s","name":"Printer Test Owner"}' "$EMAIL" "$PASSWORD")")"
[ "$status" = 202 ] || { echo "sign-up failed with $status (is TURNSTILE_ENABLED=false?)" >&2; exit 1; }
sql -v tenant="$TENANT_ID" -v email="$EMAIL" <<'SQL'
insert into user_roles (id, tenant_id, user_id, role)
select gen_random_uuid(), tenant_id, id, 'OWNER' from users
where tenant_id = :'tenant' and email = :'email'
on conflict do nothing;
SQL
TOKEN="$(api POST /api/v1/auth/login \
  -d "$(printf '{"email":"%s","password":"%s"}' "$EMAIL" "$PASSWORD")" \
  | sed -n 's/.*"accessToken":"\([^"]*\)".*/\1/p')"
[ -n "$TOKEN" ] || { echo "sign-in failed" >&2; exit 1; }

LOCATION_ID="$(api POST /api/v1/admin/locations -D - -o /dev/null -d "$(printf '%s' \
  '{"slug":"printer-test-'"$(date +%s)"'","name":"Printer Test",' \
  '"address":{"line1":"1 Main St","city":"New York","region":"NY","postalCode":"10001",' \
  '"countryCode":"US"},"phone":"+12125550123","timeZone":"America/New_York",' \
  '"currency":"USD","orderPrefix":"PT-"}')" | created_id)"
[ -n "$LOCATION_ID" ] || { echo "could not create the test location" >&2; exit 1; }
LOCATION="/api/v1/locations/$LOCATION_ID"
echo "Test location: $LOCATION"

for cpu in "$@"; do
  # A printer's CPU id is unique across the platform, so an earlier run's row is removed first.
  sql -v cpu="$cpu" <<'SQL'
delete from print_jobs where printer_id in (select id from printers where cpu_id = :'cpu');
delete from printers where cpu_id = :'cpu';
SQL
  printer_id="$(api POST "$LOCATION/printers" -D - -o /dev/null \
    -d "$(printf '{"cpuId":"%s","name":"Printer %s","role":"RECEIPT"}' "$cpu" "$cpu")" | created_id)"
  [ -n "$printer_id" ] || { echo "could not add printer $cpu" >&2; exit 1; }
  echo "$cpu status: $(api GET "$LOCATION/printers/$printer_id")"
  status="$(api POST "$LOCATION/printers/$printer_id/test-print" -o /dev/null -w '%{http_code}')"
  echo "$cpu test page: HTTP $status"
  [ "$status" = 202 ] || { echo "could not send a test page to $cpu" >&2; exit 1; }
done

# A job's row is written only when it ends: once its printer confirms it or every send attempt
# has timed out.
echo "Waiting up to $WAIT_SECONDS seconds for the printers to answer..."
for ((waited = 0; waited < WAIT_SECONDS; waited += 5)); do
  done_count="$(sql -v location="$LOCATION_ID" <<'SQL'
select count(*) from print_jobs where location_id = :'location' and reason = 'TEST';
SQL
)"
  [ "$done_count" -ge $# ] && break
  sleep 5
done

echo "printer | outcome | ended at"
sql -v location="$LOCATION_ID" <<'SQL'
select printer_name, outcome, created_at from print_jobs
where location_id = :'location' and reason = 'TEST' order by created_at;
SQL
