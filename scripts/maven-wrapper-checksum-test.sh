#!/usr/bin/env bash
# Tests that the Maven wrapper refuses a Maven download whose SHA-256 differs from the one in
# .mvn/wrapper/maven-wrapper.properties (KAN-289). A stand-in Maven zip is served on the loopback
# interface and named through MVNW_REPOURL, so the test needs no network:
#   - the committed properties pin a SHA-256;
#   - the stand-in zip, checked against that pin, is refused and never run;
#   - the same zip with its own SHA-256 is accepted and run, so the refusal above came from the
#     checksum and not from a broken download.
#
# Usage, from the repository root: scripts/maven-wrapper-checksum-test.sh (CI runs it on every build).
set -euo pipefail

readonly PROPERTIES=.mvn/wrapper/maven-wrapper.properties
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0

fail() {
  echo "FAIL: $1" >&2
  failures=$((failures + 1))
}

pinned=$(sed -n 's/^distributionSha256Sum=//p' "$PROPERTIES")
if [[ ! "$pinned" =~ ^[0-9a-f]{64}$ ]]; then
  fail "$PROPERTIES has no distributionSha256Sum of 64 lower-case hex digits"
fi

# The stand-in zip goes where MVNW_REPOURL makes the wrapper look for the real one.
url=$(sed -n 's/^distributionUrl=//p' "$PROPERTIES")
path=${url#*/maven2/}
name=${path##*/}
main=${name%.*}
main=${main%-bin}
mkdir -p "$work/repo/$(dirname "$path")"
python3 -I - "$work/repo/$path" "$main" <<'PY'
import sys, zipfile
target, main = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(target, "w") as archive:
    entry = zipfile.ZipInfo(f"{main}/bin/mvn")
    entry.external_attr = 0o755 << 16
    archive.writestr(entry, "#!/bin/sh\necho stand-in-maven-ran\n")
PY
standin=$(sha256sum "$work/repo/$path" | cut -d' ' -f1)

# The wrapper downloads with wget or curl, so the zip is served over HTTP on a free loopback port.
python3 -I - "$work/repo" "$work/port" <<'PY' &
import functools, http.server, sys
class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass
handler = functools.partial(Quiet, directory=sys.argv[1])
server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
with open(sys.argv[2] + ".tmp", "w") as out:
    out.write(str(server.server_port))
__import__("os").rename(sys.argv[2] + ".tmp", sys.argv[2])
server.serve_forever()
PY
server=$!
trap 'kill "$server" 2>/dev/null; rm -rf "$work"' EXIT
for _ in $(seq 50); do [ -f "$work/port" ] && break; sleep 0.1; done
repo_url="http://127.0.0.1:$(cat "$work/port")"

# Runs the wrapper from a copy of the project whose properties carry the given SHA-256, with an
# empty Maven home, so it always downloads. Prints the wrapper's output; returns its exit status.
run_wrapper() {
  local sum=$1 project="$work/project-$1"
  mkdir -p "$project/.mvn/wrapper"
  cp mvnw "$project/"
  sed "s/^distributionSha256Sum=.*/distributionSha256Sum=$sum/" "$PROPERTIES" \
    >"$project/.mvn/wrapper/maven-wrapper.properties"
  (cd "$project" && MAVEN_USER_HOME="$work/home-$sum" MVNW_REPOURL="$repo_url" \
    no_proxy=127.0.0.1 NO_PROXY=127.0.0.1 \
    sh ./mvnw -v 2>&1)
}

if output=$(run_wrapper "$pinned"); then
  fail "a zip that doesn't match the pinned SHA-256 was accepted: $output"
elif [[ "$output" != *"Failed to validate Maven distribution SHA-256"* ]]; then
  fail "the wrapper failed for another reason than the checksum: $output"
elif [[ "$output" == *stand-in-maven-ran* ]]; then
  fail "the refused zip was run"
fi

if ! output=$(run_wrapper "$standin") || [[ "$output" != *stand-in-maven-ran* ]]; then
  fail "a zip matching its SHA-256 was not run: $output"
fi

if [ "$failures" -gt 0 ]; then
  echo "$failures check(s) failed" >&2
  exit 1
fi
echo "Maven wrapper checksum: all checks passed"
