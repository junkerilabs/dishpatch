#!/bin/sh
# Builds the password file and access rules from environment variables, so no credential is
# stored in the repository, then starts the broker in the foreground.
#
# The password file is rebuilt from scratch on every start (KAN-285): an account removed from
# MQTT_PRINTER_ACCOUNTS stops working at the next broker start, and a changed password replaces
# the old one. Passwords reach mosquitto_passwd on stdin, never in argv, where any local user
# could read them from the process list. Account names are restricted to letters, digits, hyphens
# and underscores, which keeps them safe in the ACL template substitution below and stops a
# printer account from colliding with the worker account. The plain printer listener, when
# turned on, gets its own accounts from MQTT_PLAIN_PRINTER_ACCOUNTS (KAN-270), validated the
# same way and refused when a plain password repeats a TLS one, the worker's or another plain
# account's: a password sent over the plain port can be read on the way, so it must open
# nothing else.
# -f: the account lists are split on spaces and never expanded as file names.
set -euf

: "${MQTT_WORKER_USERNAME:?MQTT_WORKER_USERNAME is required}"
# This line only checks that the variable is set; it holds no credential.
# skipcq: SCT-A000
: "${MQTT_WORKER_PASSWORD:?MQTT_WORKER_PASSWORD is required}"

# Directory overrides exist for scripts/mosquitto-start-test.sh; deployments use the defaults.
auth_dir=${MOSQUITTO_AUTH_DIR:-/mosquitto/auth}
config_dir=${MOSQUITTO_CONFIG_DIR:-/mosquitto/config}
data_dir=${MOSQUITTO_DATA_DIR:-/mosquitto/data}
conf_d=${MOSQUITTO_CONF_D:-/mosquitto/conf.d}

fail() {
  echo "mosquitto start: $1" >&2
  exit 1
}

check_name() {
  case $1 in
    '' | -* | *[!A-Za-z0-9_-]*)
      fail "account name '$1' must be letters, digits, hyphens or underscores, not starting with a hyphen" ;;
  esac
}

# Adds one account, reading the password from stdin so it never appears in argv. The second
# argument is the password; it is only ever written to the pipe.
add_account() {
  file=$1
  name=$2
  password=$3
  if [ -f "$file" ]; then
    printf '%s\n%s\n' "$password" "$password" | mosquitto_passwd "$file" "$name" >/dev/null
  else
    printf '%s\n%s\n' "$password" "$password" | mosquitto_passwd -c "$file" "$name" >/dev/null
  fi
}

check_name "$MQTT_WORKER_USERNAME"

# Validates every printer account before anything is written: shape, name, a non-empty password,
# no collision with the worker, and no duplicates (a duplicate would silently replace the first
# printer's password).
# Errors name an account by its position, never by the raw entry, which may hold a password.
seen=' '
position=0
for account in ${MQTT_PRINTER_ACCOUNTS:-}; do
  position=$((position + 1))
  case $account in
    *:* ) ;;
    *) fail "printer account $position in MQTT_PRINTER_ACCOUNTS must be printer-id:password" ;;
  esac
  printer=${account%%:*}
  check_name "$printer"
  [ -n "${account#*:}" ] || fail "printer account '$printer' has an empty password"
  [ "$printer" != "$MQTT_WORKER_USERNAME" ] \
    || fail "printer account '$printer' collides with the worker account"
  case $seen in
    *" $printer "*) fail "printer account '$printer' is listed twice" ;;
  esac
  seen="$seen$printer "
done

# The plain listener's accounts are validated before anything is written too, so a refused
# start leaves the previous password files untouched.
if [ "${MQTT_PLAIN_PRINTER_LISTENER:-false}" = "true" ]; then
  : "${MQTT_PLAIN_PRINTER_ACCOUNTS:?MQTT_PLAIN_PRINTER_ACCOUNTS is required for the plain printer listener}"
  seen_plain=' '
  position=0
  for account in $MQTT_PLAIN_PRINTER_ACCOUNTS; do
    position=$((position + 1))
    case $account in
      *:* ) ;;
      *) fail "plain printer account $position in MQTT_PLAIN_PRINTER_ACCOUNTS must be printer-id:password" ;;
    esac
    printer=${account%%:*}
    check_name "$printer"
    [ -n "${account#*:}" ] || fail "plain printer account '$printer' has an empty password"
    if [ "$printer" = "$MQTT_WORKER_USERNAME" ]; then
      echo "A plain-port account may not use the worker's name." >&2
      exit 1
    fi
    case $seen_plain in
      *" $printer "*) fail "plain printer account '$printer' is listed twice" ;;
    esac
    seen_plain="$seen_plain$printer "
    if [ "${account#*:}" = "$MQTT_WORKER_PASSWORD" ]; then
      echo "A plain-port printer password is the worker's; give it its own." >&2
      exit 1
    fi
    for tls_account in ${MQTT_PRINTER_ACCOUNTS:-}; do
      if [ "${account#*:}" = "${tls_account#*:}" ]; then
        echo "A plain-port printer password is also used on the TLS port; give it its own." >&2
        exit 1
      fi
    done
  done
  shared_passwords="$(for account in $MQTT_PLAIN_PRINTER_ACCOUNTS; do
    printf '%s\n' "${account#*:}"
  done | sort | uniq -d)"
  if [ -n "$shared_passwords" ]; then
    echo "Two plain-port printers share a password; give each its own." >&2
    exit 1
  fi
fi

mkdir -p "$auth_dir" "$data_dir" "$conf_d"
umask 077
# Rebuilt from scratch, so removed or rotated accounts take effect at this start.
rm -f "$auth_dir/passwd"
add_account "$auth_dir/passwd" "$MQTT_WORKER_USERNAME" "$MQTT_WORKER_PASSWORD"
# Optional printer accounts, as space-separated printer-id:password pairs.
for account in ${MQTT_PRINTER_ACCOUNTS:-}; do
  add_account "$auth_dir/passwd" "${account%%:*}" "${account#*:}"
done
# The worker name is validated above, so it holds no sed metacharacters.
sed "s/\${MQTT_WORKER_USERNAME}/$MQTT_WORKER_USERNAME/" "$config_dir/acl" > "$auth_dir/acl"

# The Dynamic Security plugin keeps the accounts the app manages in the data volume (KAN-293).
# A first start gets an empty file that allows nothing by itself: the access rules decide topics.
if [ ! -f "$data_dir/dynamic-security.json" ]; then
  printf '%s\n' '{"defaultACLAccess":{"publishClientSend":false,"publishClientReceive":false,"subscribe":false,"unsubscribe":false},"clients":[],"groups":[],"roles":[]}' \
    > "$data_dir/dynamic-security.json"
fi

# The staging and production config loads any listener placed in conf.d. The plain printer
# listener (deploy/mosquitto/printer-plain.conf) goes there only when it is turned on, with a
# password file of its own (KAN-270): the plain accounts validated above, never the TLS
# accounts or the worker's.
rm -f "$conf_d/printer-plain.conf" "$auth_dir/printers-passwd"
if [ "${MQTT_PLAIN_PRINTER_LISTENER:-false}" = "true" ]; then
  for account in $MQTT_PLAIN_PRINTER_ACCOUNTS; do
    add_account "$auth_dir/printers-passwd" "${account%%:*}" "${account#*:}"
  done
  cp "$config_dir/printer-plain.conf" "$conf_d/printer-plain.conf"
fi
# Only root can hand the files to the broker user; a container already running as that user
# (cap-drop/non-root hardening) owns what it just wrote.
if [ "$(id -u)" = "0" ] && id mosquitto >/dev/null 2>&1; then
  chown -R mosquitto:mosquitto "$auth_dir" "$data_dir"
fi

exec mosquitto -c "$config_dir/mosquitto.conf"
