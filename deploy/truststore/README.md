# Truststore for a private CA

Empty by default. The app container mounts this folder (or `APP_TRUST_DIR`) read-only at
`/etc/dishpatch/truststore`, and uses `truststore.p12` from it only where `APP_JDK_JAVA_OPTIONS`
names it. Staging does, to trust its private MQTT broker CA. Make the file with
`scripts/make-truststore.sh`; it is never committed. See `docs/operations/environments.md`,
"Private CA for the staging broker".
