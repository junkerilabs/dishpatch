#!/bin/sh
# Builds the password file and access rules from environment variables, so no credential is
# stored in the repository, then starts the broker in the foreground.
set -eu

: "${MQTT_WORKER_USERNAME:?MQTT_WORKER_USERNAME is required}"
# This line only checks that the variable is set; it holds no credential.
# skipcq: SCT-A000
: "${MQTT_WORKER_PASSWORD:?MQTT_WORKER_PASSWORD is required}"

mkdir -p /mosquitto/auth
umask 077
mosquitto_passwd -c -b /mosquitto/auth/passwd "$MQTT_WORKER_USERNAME" "$MQTT_WORKER_PASSWORD"
# Optional printer accounts for local testing, as space-separated printer-id:password pairs.
for account in ${MQTT_PRINTER_ACCOUNTS:-}; do
  mosquitto_passwd -b /mosquitto/auth/passwd "${account%%:*}" "${account#*:}"
done
sed "s/\${MQTT_WORKER_USERNAME}/$MQTT_WORKER_USERNAME/" /mosquitto/config/acl > /mosquitto/auth/acl

# The staging and production config loads any listener placed in /mosquitto/conf.d. The plain
# printer listener (deploy/mosquitto/printer-plain.conf) goes there only when it is turned on, with
# a password file of its own (KAN-270): MQTT_PLAIN_PRINTER_ACCOUNTS, never the TLS accounts or the
# worker's. A password sent over the plain port can be read on the way, so it must open nothing
# else: the broker refuses to start when a plain password repeats a TLS one, the worker's or
# another plain account's, or a plain account takes the worker's name.
mkdir -p /mosquitto/conf.d
rm -f /mosquitto/conf.d/printer-plain.conf /mosquitto/auth/printers-passwd
if [ "${MQTT_PLAIN_PRINTER_LISTENER:-false}" = "true" ]; then
  : "${MQTT_PLAIN_PRINTER_ACCOUNTS:?MQTT_PLAIN_PRINTER_ACCOUNTS is required for the plain printer listener}"
  touch /mosquitto/auth/printers-passwd
  shared_passwords="$(for account in $MQTT_PLAIN_PRINTER_ACCOUNTS; do
    printf '%s\n' "${account#*:}"
  done | sort | uniq -d)"
  if [ -n "$shared_passwords" ]; then
    echo "Two plain-port printers share a password; give each its own." >&2
    exit 1
  fi
  for account in $MQTT_PLAIN_PRINTER_ACCOUNTS; do
    if [ "${account%%:*}" = "$MQTT_WORKER_USERNAME" ]; then
      echo "A plain-port account may not use the worker's name." >&2
      exit 1
    fi
    for tls_account in ${MQTT_PRINTER_ACCOUNTS:-}; do
      if [ "${account#*:}" = "${tls_account#*:}" ]; then
        echo "A plain-port printer password is also used on the TLS port; give it its own." >&2
        exit 1
      fi
    done
    if [ "${account#*:}" = "$MQTT_WORKER_PASSWORD" ]; then
      echo "A plain-port printer password is the worker's; give it its own." >&2
      exit 1
    fi
    mosquitto_passwd -b /mosquitto/auth/printers-passwd "${account%%:*}" "${account#*:}"
  done
  cp /mosquitto/config/printer-plain.conf /mosquitto/conf.d/printer-plain.conf
fi
chown -R mosquitto:mosquitto /mosquitto/auth /mosquitto/data

exec mosquitto -c /mosquitto/config/mosquitto.conf
