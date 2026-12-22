#!/usr/bin/env bash
# Certificates for the printer TLS check (docs/operations/printer-test.md, "Check TLS on each
# printer"). Local testing only: every key is made fresh, kept under target/printer-tls and never
# leaves this machine.
#
#   scripts/printer-tls-certs.sh make ADDRESS   makes a test CA and four broker certificates for
#                                               ADDRESS, this computer's address on the network
#   scripts/printer-tls-certs.sh use NAME       makes NAME the one the broker presents:
#                                               good, unknown-ca, wrong-name or expired
#
# Works with the OpenSSL or LibreSSL that macOS and Linux ship.
set -euo pipefail

readonly DIR=target/printer-tls
readonly NAMES="good unknown-ca wrong-name expired"

usage() {
  echo "usage: $0 make ADDRESS | $0 use good|unknown-ca|wrong-name|expired" >&2
  exit 2
}

# Signs a broker key for SAN with the CA in $1, valid from $3 to $4 (YYMMDDHHMMSSZ), into $DIR/$2.
sign() {
  local ca=$1 name=$2 start=$3 end=$4 san=$5
  mkdir -p "$DIR/$name"
  openssl req -new -newkey rsa:2048 -nodes -subj "/CN=dishpatch printer TLS check" \
    -keyout "$DIR/$name/privkey.pem" -out "$DIR/$name/request.csr"
  printf 'subjectAltName=%s\nextendedKeyUsage=serverAuth\n' "$san" > "$DIR/$name/ext.cnf"
  # "openssl ca" is the one signing command that takes exact start and end dates on both
  # OpenSSL and LibreSSL, which the expired certificate needs.
  : > "$DIR/$ca/index.txt"
  printf '[ca]\ndefault_ca=test\n[test]\ndatabase=%s\nnew_certs_dir=%s\nserial=%s\ndefault_md=sha256\npolicy=any\n[any]\ncommonName=supplied\n' \
    "$DIR/$ca/index.txt" "$DIR/$ca" "$DIR/$ca/serial" > "$DIR/$ca/ca.cnf"
  [ -f "$DIR/$ca/serial" ] || echo 01 > "$DIR/$ca/serial"
  openssl ca -batch -notext -config "$DIR/$ca/ca.cnf" -cert "$DIR/$ca/ca.pem" \
    -keyfile "$DIR/$ca/ca.key" -in "$DIR/$name/request.csr" -out "$DIR/$name/fullchain.pem" \
    -startdate "$start" -enddate "$end" -extfile "$DIR/$name/ext.cnf"
  rm -f "$DIR/$name/request.csr"
  # The broker runs as its own user in the container and must read the key. The keys stay out of
  # other local users' reach because $DIR itself is owner-only (see make).
  chmod 644 "$DIR/$name/privkey.pem"
}

make_ca() {
  mkdir -p "$DIR/$1"
  openssl req -x509 -new -newkey rsa:2048 -nodes -days 30 -subj "/CN=$2" \
    -keyout "$DIR/$1/ca.key" -out "$DIR/$1/ca.pem"
}

case "${1:-}" in
  make)
    address="${2:-}"
    [ -n "$address" ] || usage
    if [[ "$address" =~ ^[0-9.]+$ ]]; then san="IP:$address"; else san="DNS:$address"; fi
    rm -rf "$DIR"
    mkdir -p "$DIR"
    chmod 700 "$DIR"
    make_ca ca "dishpatch printer TLS test CA"
    make_ca other-ca "a CA the printer has never seen"
    today="$(date -u +%y%m%d)000000Z"
    later="$(date -u -v+30d +%y%m%d 2>/dev/null || date -u -d '+30 days' +%y%m%d)000000Z"
    sign ca good "$today" "$later" "$san"
    sign other-ca unknown-ca "$today" "$later" "$san"
    sign ca wrong-name "$today" "$later" "DNS:wrong-name.invalid"
    sign ca expired 200101000000Z 200201000000Z "$san"
    "$0" use good
    echo "Made the test CA ($DIR/ca/ca.pem) and four broker certificates for $address."
    ;;
  use)
    name="${2:-}"
    [[ " $NAMES " == *" $name "* ]] || usage
    [ -f "$DIR/$name/fullchain.pem" ] || { echo "run '$0 make ADDRESS' first" >&2; exit 2; }
    mkdir -p "$DIR/active"
    cp "$DIR/$name/fullchain.pem" "$DIR/$name/privkey.pem" "$DIR/active/"
    echo "The broker presents '$name' after: docker compose restart mosquitto"
    ;;
  *)
    usage
    ;;
esac
