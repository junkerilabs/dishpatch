#!/usr/bin/env bash
# Scans the staging API with OWASP ZAP's API scan, driven by the commit's OpenAPI document, once
# signed in as the rehearsal restaurant's owner and once as the platform operator (KAN-198,
# docs/operations/security-scanning.md). The deploy workflow runs it on the staging runner.
#
#   scripts/staging-zap-scan.sh scan WHO REPORT_DIR   scans as WHO (owner or operator)
#   scripts/staging-zap-scan.sh verdict REPORT_DIR    fails if any scan found a high-risk alert
#
# A scan reads STAGING_URL (the API on the host's loopback), STAGING_TENANT_SLUG and ACCESS_TOKEN,
# a fresh access token for WHO, which goes to ZAP through its own environment variable, never on a
# command line. Each scan's active part stops after SCAN_MINUTES (10 by default), so the 15-minute
# token lasts the whole scan. It writes zap-WHO.json, .html and .md to REPORT_DIR. An alert that is
# accepted goes in .github/zap/rules.tsv with its reason, and is then left out of the reports.
set -euo pipefail

readonly ZAP_IMAGE="zaproxy/zap-stable:2.17.1@sha256:d0fa70b1d435b883ed66ab97f8b50a5406dc75e9fbaeef80a8884293c8f9437c"

command="${1:-}"

verdict() {
  local report_dir high
  report_dir="$(cd "$1" && pwd)"
  # ZAP's highest risk is High (riskcode 3); a High finding in any report fails the job.
  high=$(docker run --rm --user "$(id -u):$(id -g)" -v "$report_dir:/zap/wrk:ro" \
    --entrypoint python3 "$ZAP_IMAGE" -c '
import glob, json
count = 0
paths = sorted(glob.glob("/zap/wrk/zap-*.json"))
if not paths:
    print("High: no report was written")
    count = 1
for path in paths:
    with open(path) as f:
        for site in json.load(f).get("site", []):
            for alert in site.get("alerts", []):
                if alert.get("riskcode") == "3":
                    count += 1
                    print("High: %s (plugin %s) in %s" % (alert.get("name"), alert.get("pluginid"), path[9:]))
print(count)
')
  echo "$high" | sed '$d'
  if [ "$(echo "$high" | tail -n 1)" != 0 ]; then
    echo "::error::The ZAP scan found high-risk alerts; see the zap-* reports"
    return 1
  fi
  echo "No high-risk alerts."
}

scan() {
  local who=$1 report_dir=$2 status=0
  : "${STAGING_URL:?}" "${STAGING_TENANT_SLUG:?}" "${ACCESS_TOKEN:?}"
  mkdir -p "$report_dir"
  report_dir="$(cd "$report_dir" && pwd)"
  cp docs/api/openapi.json .github/zap/rules.tsv "$report_dir/"
  # ZAP runs as its own user inside the container and writes its reports here.
  chmod 777 "$report_dir"

  # Requests ZAP must not send: signing in and out, token refresh and password, email or
  # authenticator changes would end or replace the scan's own session; the webhooks only accept
  # Stripe's signatures. ZAP sends every operation of the document once while importing it, before
  # any exclusion applies, so these paths are taken out of its copy of the document too.
  local prefixes=(
    /api/v1/auth/
    /api/v1/platform/auth/
    /api/v1/platform/operators/me/
    /api/v1/me/email
    /webhooks/
  )
  docker run --rm -v "$report_dir:/zap/wrk:rw" --entrypoint python3 "$ZAP_IMAGE" -c '
import json, sys
with open("/zap/wrk/openapi.json") as f:
    doc = json.load(f)
doc["paths"] = {p: v for p, v in doc["paths"].items() if not p.startswith(tuple(sys.argv[1:]))}
with open("/zap/wrk/openapi-scan.json", "w") as f:
    json.dump(doc, f)
' "${prefixes[@]}"
  local excludes=()
  for prefix in "${prefixes[@]}"; do
    excludes+=(".*${prefix}.*")
  done
  local options="-config scanner.maxScanDurationInMins=${SCAN_MINUTES:-10}
    -config replacer.full_list(0).description=tenant
    -config replacer.full_list(0).enabled=true
    -config replacer.full_list(0).matchtype=REQ_HEADER
    -config replacer.full_list(0).matchstr=X-Tenant
    -config replacer.full_list(0).regex=false
    -config replacer.full_list(0).replacement=$STAGING_TENANT_SLUG" i
  for i in "${!excludes[@]}"; do
    options+=" -config globalexcludeurl.url_list.url($i).regex=${excludes[$i]}"
    options+=" -config globalexcludeurl.url_list.url($i).enabled=true"
  done

  ZAP_AUTH_HEADER_VALUE="Bearer $ACCESS_TOKEN" docker run --rm --network host \
    -e ZAP_AUTH_HEADER_VALUE \
    -v "$report_dir:/zap/wrk:rw" "$ZAP_IMAGE" \
    zap-api-scan.py -t /zap/wrk/openapi-scan.json -f openapi -O "$STAGING_URL" \
    -c rules.tsv -J "zap-$who.json" -r "zap-$who.html" -w "zap-$who.md" -z "$options" || status=$?
  # 0: no alerts, 1: an alert marked FAIL, 2: warnings only; 3 or more: ZAP itself failed.
  if [ "$status" -ge 3 ]; then
    echo "::error::The ZAP scan as $who did not finish (exit $status)"
    return 1
  fi
}

case "$command" in
  scan) scan "${2:?who}" "${3:?report dir}" ;;
  verdict) verdict "${2:?report dir}" ;;
  *) echo "usage: $0 scan WHO REPORT_DIR | verdict REPORT_DIR" >&2; exit 2 ;;
esac
