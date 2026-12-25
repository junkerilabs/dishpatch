# Sourced by the deploy workflow's staging jobs (KAN-201, KAN-198) on the staging runner: exports
# the settings that are not secrets, read from the deploy directory's deploy/ folder, where the
# deploy action and staging-rehearsal.sh keep them. Ports and the broker's name come from .env, the
# rehearsal restaurant from .rehearsal-state (launch-rehearsal.md). Needs DEPLOY_DIR.
# shellcheck shell=bash

env_file="$DEPLOY_DIR/deploy/.env"
state_file="$DEPLOY_DIR/deploy/.rehearsal-state"
for file in "$env_file" "$state_file"; do
  [ -r "$file" ] || {
    echo "::error::No readable $file on this host; see docs/operations/staging-check.md"
    exit 1
  }
done
env_value() {
  sed -n "s/^$1=//p" "$env_file" | tail -n 1 | tr -d '\r' \
    | sed -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'$/\1/"
}
state_value() {
  sed -n "s/^$1=//p" "$state_file" | tail -n 1
}
# The staging check and scan sign in and write test data, so they run only against staging, even
# if this host's .env were ever a production one (KAN-291).
if [ "$(env_value DEPLOY_ENVIRONMENT)" != staging ]; then
  echo "::error::$env_file does not say DEPLOY_ENVIRONMENT=staging; refusing to check or scan it"
  exit 1
fi
app_port="$(env_value APP_PORT || true)"
export STAGING_URL="http://127.0.0.1:${app_port:-8080}"
mail_port="$(env_value MAIL_UI_PORT || true)"
export STAGING_MAILPIT_URL="http://127.0.0.1:${mail_port:-8025}"
STAGING_MQTT_HOST="$(env_value MQTT_HOST)"
export STAGING_MQTT_HOST
mqtt_port="$(env_value MQTT_PUBLIC_PORT || true)"
export STAGING_MQTT_PORT="${mqtt_port:-8883}"
STAGING_TENANT_SLUG="$(state_value TENANT_SLUG)"
STAGING_LOCATION_ID="$(state_value LOCATION_ID)"
STAGING_OWNER_EMAIL="$(state_value OWNER_EMAIL)"
STAGING_OWNER_PASSWORD="$(state_value OWNER_PASSWORD)"
echo "::add-mask::$STAGING_OWNER_PASSWORD"
export STAGING_TENANT_SLUG STAGING_LOCATION_ID STAGING_OWNER_EMAIL STAGING_OWNER_PASSWORD
