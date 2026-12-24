#!/usr/bin/env bash
# Runs one load test end to end (KAN-194): starts the application as deployed, seeds it, applies
# the workload, checks the budgets and writes the report. Everything it starts is thrown away at
# the end. Details and options: docs/operations/performance.md.
#
#   load-tests/run.sh                      # the busiest hour, 2 min ramp-up + 10 min steady
#   LOAD_FACTOR=3 load-tests/run.sh        # three times the busiest hour
#   APP_IMAGE=<image> load-tests/run.sh    # test an existing image instead of building one
#   KEEP_RUNNING=1 load-tests/run.sh       # leave the containers up afterwards to look at them
#   APP_MEMORY_LIMIT=512m load-tests/run.sh  # the application's memory limit (2g by default)
#   APP_CPUS=1 load-tests/run.sh             # the application's CPU limit (2 by default)
#
# The defaults are the size planned for production, which the budgets assume.
#
# Any -Dname=value arguments go to Gatling, for example -DsteadyStateSeconds=60.
set -euo pipefail

cd "$(dirname "$0")"
here="$(pwd)"
repo="$(cd .. && pwd)"
project="dishpatch-load-test"
results="$here/target/load-test"

app_image="${APP_IMAGE:-}"
if [ -z "$app_image" ]; then
  app_image="dishpatch:load-test"
  docker build -t "$app_image" "$repo"
fi

# Throwaway values for this run only; the file is ignored by Git and deleted at the end.
rand() { openssl rand -base64 48 | tr -d '\n'; }
aes_gcm_keyset() {
  # A Tink keyset with one AES-256-GCM key, the format SECRETS_KEYSET expects. The key value is
  # the AesGcmKey message: field 3 (0x1a), length 32 (0x20), then 32 random bytes.
  local key_id value
  key_id=$(( $(od -An -N4 -tu4 /dev/urandom | tr -d ' ') % 2147483647 + 1 ))
  value=$( { printf '\x1a\x20'; head -c 32 /dev/urandom; } | base64 | tr -d '\n')
  printf '{"primaryKeyId":%d,"key":[{"keyData":{"typeUrl":"type.googleapis.com/google.crypto.tink.AesGcmKey","value":"%s","keyMaterialType":"SYMMETRIC"},"status":"ENABLED","keyId":%d,"outputPrefixType":"TINK"}]}' \
    "$key_id" "$value" "$key_id"
}

owner_email="owner@load-test.invalid"
owner_password="$(rand)"
customers="${CUSTOMERS:-50}"
customer_password="$(rand)"
alnum() { rand | tr -dc 'A-Za-z0-9'; }
env_file="$here/.env.run"
umask 077
cat > "$env_file" <<ENV
DEPLOY_ENVIRONMENT=load-test
APP_IMAGE=$app_image
APP_PORT=${APP_PORT:-8080}
APP_MEMORY_LIMIT=${APP_MEMORY_LIMIT:-2g}
APP_MEMORY_RESERVATION=512m
APP_CPUS=${APP_CPUS:-2}
DEPLOY_SUBNET=172.31.251.0/24
TRUSTED_PROXIES=172.31.251.1/32
CORS_ALLOWED_ORIGINS=https://load-test.invalid
ACCESS_TOKEN_ISSUER=http://localhost:${APP_PORT:-8080}
ACCESS_TOKEN_CUSTOMER_KEYS=$(rand)
ACCESS_TOKEN_STAFF_KEYS=$(rand)
ACCESS_TOKEN_OPERATOR_KEYS=$(rand)
# Cloudflare's published test secret, which passes every check without a real site.
TURNSTILE_SECRET_KEY=1x0000000000000000000000000000000AA
MAIL_HOST=mail.load-test.invalid
MAIL_FROM_ADDRESS=no-reply@load-test.invalid
SECRETS_KEYSET=$(aes_gcm_keyset)
POSTGRES_DB=dishpatch
POSTGRES_USER=dishpatch
POSTGRES_PASSWORD=$(rand | tr -dc 'A-Za-z0-9')
DATABASE_USERNAME=dishpatch_app
DATABASE_PASSWORD=$(rand | tr -dc 'A-Za-z0-9')
# The database container, as on staging.
COMPOSE_PROFILES=local-db
# Pages emails would link to; no email leaves a load test.
PASSWORD_RESET_URL=https://load-test.invalid/reset-password
INVITATION_URL=https://load-test.invalid/accept-invitation
EMAIL_CHANGE_URL=https://load-test.invalid/confirm-email
EMAIL_VERIFICATION_URL=https://load-test.invalid/verify-email
GUEST_ORDER_URL=https://load-test.invalid/orders
# Cloudflare's published test site key, the pair of the test secret above.
TURNSTILE_SITE_KEY=1x00000000000000000000AA
# Test-mode placeholders the application needs to start. Orders are paid in cash at the counter,
# so the load test never calls Stripe.
STRIPE_SECRET_KEY=sk_test_$(alnum)
STRIPE_PUBLISHABLE_KEY=pk_test_$(alnum)
STRIPE_WEBHOOK_SECRET=whsec_$(alnum)
STRIPE_CONNECT_WEBHOOK_SECRET=whsec_$(alnum)
STRIPE_ONBOARDING_RETURN_URL=https://load-test.invalid/payments/return
STRIPE_ONBOARDING_REFRESH_URL=https://load-test.invalid/payments/refresh
STRIPE_OAUTH_REDIRECT_URL=https://load-test.invalid/payments/connected
ENV
umask 022

compose=(docker compose -p "$project" --env-file "$env_file"
  -f "$repo/deploy/compose.yaml" -f "$here/compose.yaml")

cleanup() {
  local code=$?
  if [ "$code" -ne 0 ]; then
    echo "The run failed; the application's last log lines:" >&2
    "${compose[@]}" logs --no-color --tail 60 app >&2 || true
  fi
  if [ "${KEEP_RUNNING:-}" = "1" ]; then
    echo "Left running for a look (KEEP_RUNNING=1). When done, stop it and delete the run's secrets:"
    echo "  ${compose[*]} down -v && rm $env_file"
    return
  fi
  "${compose[@]}" down -v --remove-orphans >/dev/null 2>&1 || true
  rm -f "$env_file"
}
trap cleanup EXIT

rm -rf "$results" "$here/target/gatling"
mkdir -p "$results"

echo "Starting the application ($app_image)..."
"${compose[@]}" up -d --wait --wait-timeout 300

"${compose[@]}" exec -T postgres sh -c \
  'psql -q --no-psqlrc -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"' psql \
  -v tenant=load-test -v owner_email="$owner_email" -v owner_password="$owner_password" \
  -v customers="$customers" -v customer_password="$customer_password" \
  < "$here/seed-tenant.sql"

gatling=("$repo/mvnw" -B -ntp -q -f "$here/pom.xml" gatling:test
  -DbaseUrl="http://localhost:${APP_PORT:-8080}" -Dtenant=load-test
  -DownerEmail="$owner_email" -DownerPassword="$owner_password"
  -Dcustomers="$customers" -DcustomerPassword="$customer_password"
  -DloadFactor="${LOAD_FACTOR:-1}" "$@")

echo "Seeding locations, menus and the loyalty program..."
"${gatling[@]}" -Dgatling.simulationClass=dev.manish.dishpatch.load.SeedSimulation

# Samples the application container's memory and CPU, and its database connections, every few
# seconds while the workload runs: time,memory,cpu,busy connections,open connections.
app_container="$("${compose[@]}" ps -q app)"
sample() {
  while true; do
    local stats conns
    stats="$(docker stats --no-stream --format '{{.MemUsage}},{{.CPUPerc}}' "$app_container")"
    conns="$("${compose[@]}" exec -T postgres sh -c \
      'psql -tA --no-psqlrc -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"' psql \
      -v app_login=dishpatch_app < "$here/connections.sql")"
    echo "$(date +%s),${stats%% /*},${stats##*,},$conns" >> "$results/samples.csv"
    sleep 3
  done
}

echo "Applying the workload..."
sample &
sampler=$!
status=0
"${gatling[@]}" -Dgatling.simulationClass=dev.manish.dishpatch.load.PeakTrafficSimulation \
  || status=$?
kill "$sampler" 2>/dev/null || true

pool_timeouts="$("${compose[@]}" logs --no-color app | grep -c 'Connection is not available' || true)"
restarts="$(docker inspect -f '{{.RestartCount}}' "$app_container")"
awk -F, -v timeouts="$pool_timeouts" -v restarts="$restarts" -v limit="${APP_MEMORY_LIMIT:-2g}" -v cpus="${APP_CPUS:-2}" '
  function mib(v) {
    if (v ~ /GiB$/) return v * 1024
    if (v ~ /KiB$/) return v / 1024
    return v + 0
  }
  { m = mib($2); if (m > mem) mem = m
    c = $3 + 0; if (c > cpu) cpu = c
    if ($4 > busy) busy = $4
    if ($5 > open) open = $5 }
  END {
    print "| Resource | Peak during the run |"
    print "|---|---|"
    printf "| Container memory (limit %s) | %d MiB |\n", limit, mem
    printf "| Container CPU (limit %s CPU) | %.0f%% of one CPU |\n", cpus, cpu
    printf "| Database connections busy | %d of %d open |\n", busy, open
    printf "| Requests that timed out waiting for a database connection | %d |\n", timeouts
    printf "| Application restarts (killed for memory, or crashed) | %d |\n", restarts
  }' "$results/samples.csv" > "$results/resource-use.md"
cp -r "$here"/target/gatling/peaktrafficsimulation-* "$results/" 2>/dev/null || true

cat "$results/resource-use.md"
if [ "$restarts" -ne 0 ]; then
  echo "The application restarted during the run; see the kernel log (dmesg) for an out-of-memory kill." >&2
  status=1
fi
if [ "$status" -ne 0 ]; then
  echo "A budget was missed; see the Gatling report in $results." >&2
fi
exit "$status"
