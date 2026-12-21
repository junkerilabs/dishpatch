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
chown -R mosquitto:mosquitto /mosquitto/auth /mosquitto/data

exec mosquitto -c /mosquitto/config/mosquitto.conf
