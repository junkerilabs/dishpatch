#!/usr/bin/env bash
# Makes the JVM truststore that lets the app trust a private CA, such as staging's MQTT broker CA
# (docs/operations/environments.md, "Private CA for the staging broker").
#
#   scripts/make-truststore.sh CA_PEM OUT_DIR
#
# OUT_DIR/truststore.p12 holds the JDK's own trusted CAs plus CA_PEM. It has to keep the JDK's, as
# a truststore replaces the default one: without them the app would stop trusting Stripe,
# Cloudflare and every other public site it calls. The password, "changeit", is the JDK's own for
# its CA list; the file holds only public certificates.
#
# Uses the same JDK image as the application image, so it needs only Docker.
set -euo pipefail

readonly JDK_IMAGE="eclipse-temurin:21.0.13.1_2-jdk-noble@sha256:a14f6874e06bff96fbb3eba067a30fdb3581cf6ec59e1666b0e32b8635242138"

ca="${1:-}"
out="${2:-}"
if [ -z "$ca" ] || [ -z "$out" ] || [ ! -f "$ca" ]; then
  echo "usage: $0 CA_PEM OUT_DIR" >&2
  exit 2
fi

mkdir -p "$out"
ca_dir="$(cd "$(dirname "$ca")" && pwd)"
out_dir="$(cd "$out" && pwd)"
rm -f "$out_dir/truststore.p12"

# The file name goes in as an environment variable and is expanded quoted inside the container, so
# spaces or quotes in it can't change the command.
docker run --rm -e CA_NAME="$(basename "$ca")" -v "$ca_dir:/in:ro" -v "$out_dir:/out" "$JDK_IMAGE" sh -ec '
  keytool -importkeystore -noprompt -srckeystore "$JAVA_HOME/lib/security/cacerts" \
    -srcstorepass changeit -destkeystore /out/truststore.p12 -deststoretype PKCS12 \
    -deststorepass changeit >/dev/null 2>&1
  keytool -importcert -noprompt -alias private-mqtt-ca -file "/in/$CA_NAME" \
    -keystore /out/truststore.p12 -storetype PKCS12 -storepass changeit >/dev/null
  chmod 644 /out/truststore.p12
'
echo "Made $out_dir/truststore.p12 with the JDK's CAs and $(basename "$ca")."
