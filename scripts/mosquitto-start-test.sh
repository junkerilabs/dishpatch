#!/usr/bin/env bash
# Tests docker/mosquitto/start.sh with stub mosquitto_passwd/mosquitto binaries (KAN-285):
# passwords never reach argv, bad account names and collisions are refused, and the password
# file is rebuilt so a removed printer's account is gone.
#
# Usage, from the repository root: scripts/mosquitto-start-test.sh (CI runs it on every build).
set -euo pipefail

readonly START="$PWD/docker/mosquitto/start.sh"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0
# Fresh for each run, so no broker password is written into the test.
worker_password=$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')

mkdir -p "$work/bin" "$work/config" "$work/auth" "$work/data" "$work/conf.d"
cp docker/mosquitto/acl "$work/config/acl"
cp deploy/mosquitto/printer-plain.conf "$work/config/printer-plain.conf"
echo 'listener 1883' >"$work/config/mosquitto.conf"

# Records its argv and stdin, and appends "name" to the password file it is given, like the
# real tool. The test then proves no password appears in the argv log.
cat >"$work/bin/mosquitto_passwd" <<'STUB'
#!/bin/sh
echo "$@" >>"$STUB_LOG.argv"
cat >>"$STUB_LOG.stdin"
for last; do :; done
if [ "$1" = "-c" ]; then
  echo "$last" >"$2"
else
  echo "$last" >>"$1"
fi
STUB
cat >"$work/bin/mosquitto" <<'STUB'
#!/bin/sh
echo "broker started $@" >>"$STUB_LOG.argv"
STUB
chmod +x "$work/bin/mosquitto_passwd" "$work/bin/mosquitto"

run_start() (
  export PATH="$work/bin:$PATH" STUB_LOG="$work/stub"
  export MOSQUITTO_AUTH_DIR="$work/auth" MOSQUITTO_CONFIG_DIR="$work/config"
  export MOSQUITTO_DATA_DIR="$work/data" MOSQUITTO_CONF_D="$work/conf.d"
  export MQTT_WORKER_USERNAME="${WORKER:-dishpatch-worker}"
  export MQTT_WORKER_PASSWORD="$worker_password"
  export MQTT_PRINTER_ACCOUNTS="${ACCOUNTS:-}"
  export MQTT_PLAIN_PRINTER_LISTENER="${PLAIN:-false}"
  # The plain port has its own accounts and passwords (KAN-270), never the TLS ones.
  export MQTT_PLAIN_PRINTER_ACCOUNTS="${PLAIN_ACCOUNTS:-PRINTER2:plain-secret-2}"
  sh "$START" >"$work/out" 2>"$work/err"
)

check() {
  local name=$1
  shift
  if "$@"; then
    echo "ok   $name"
  else
    echo "FAIL $name"
    failures=$((failures + 1))
  fi
}

# A normal start: worker and printers are written, passwords stay out of argv.
: >"$work/stub.argv"
: >"$work/stub.stdin"
ACCOUNTS='PRINTER1:printer-secret-1 PRINTER2:printer-secret-2' run_start
check accounts-written grep -qx 'dishpatch-worker' "$work/auth/passwd"
check printer-written grep -qx 'PRINTER1' "$work/auth/passwd"
check no-password-in-argv bash -c "! grep -q 'secret' '$work/stub.argv'"
check password-on-stdin grep -q 'printer-secret-1' "$work/stub.stdin"
check acl-names-worker grep -q 'user dishpatch-worker' "$work/auth/acl"

# A removed printer stops working: the file is rebuilt without it.
ACCOUNTS='PRINTER2:printer-secret-2' run_start
check removed-printer-gone bash -c "! grep -qx 'PRINTER1' '$work/auth/passwd'"

# The plain listener's file holds printers only, never the worker.
ACCOUNTS='PRINTER2:printer-secret-2' PLAIN=true run_start
check plain-file-has-printer grep -qx 'PRINTER2' "$work/auth/printers-passwd"
check plain-file-excludes-worker bash -c "! grep -qx 'dishpatch-worker' '$work/auth/printers-passwd'"
check plain-password-not-in-argv bash -c "! grep -q 'plain-secret' '$work/stub.argv'"

# A plain password that repeats a TLS password is refused (KAN-270).
if ACCOUNTS='PRINTER2:printer-secret-2' PLAIN=true \
  PLAIN_ACCOUNTS='PRINTER2:printer-secret-2' run_start 2>/dev/null; then
  echo "FAIL plain-reusing-tls-password-refused"
  failures=$((failures + 1))
else
  echo "ok   plain-reusing-tls-password-refused"
fi

# Refusals: worker collision, duplicates, malformed pairs, empty passwords, and names that
# would break the ACL substitution.
refused() {
  ! ACCOUNTS="$1" run_start 2>/dev/null
}
check worker-collision-refused refused 'dishpatch-worker:some-secret'
check duplicate-refused refused 'PRINTER1:one-secret PRINTER1:two-secret'
check malformed-refused refused 'PRINTER1-no-colon'
check empty-password-refused refused 'PRINTER1:'
check sed-injection-refused refused 'PRIN/TER&1:some-secret'
check leading-hyphen-refused refused '-PRINTER1:some-secret'
check glob-not-expanded refused '*'

# A refusal names the account's position, never the raw entry that may hold a password.
ACCOUNTS='PRINTER1:ok-secret leaked-password-value' run_start 2>/dev/null || true
check refusal-names-position grep -q 'printer account 2' "$work/err"
check refusal-hides-entry bash -c "! grep -q 'leaked-password-value' '$work/err' '$work/out'"
if WORKER='bad/name' ACCOUNTS='' run_start 2>/dev/null; then
  echo "FAIL bad-worker-name-refused"
  failures=$((failures + 1))
else
  echo "ok   bad-worker-name-refused"
fi

[ "$failures" -eq 0 ]
