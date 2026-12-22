#!/usr/bin/env bash
# Runs a browser client's test page in headless Chrome against a real server, and fails unless every step passes.
# Usage: scripts/browser-test.sh teavm|gwt
# Chrome is found on the PATH or in its usual place; set CHROME to use another.
set -euo pipefail

backend="${1:?usage: scripts/browser-test.sh teavm|gwt}"
cd "$(dirname "$0")/.."

chrome="${CHROME:-}"
if [ -z "$chrome" ]; then
	for candidate in google-chrome google-chrome-stable chromium chromium-browser \
		"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"; do
		if command -v "$candidate" > /dev/null 2>&1; then chrome="$candidate"; break; fi
	done
fi
[ -n "$chrome" ] || { echo "Chrome was not found; set CHROME to its path." >&2; exit 2; }

quic_port="${QUIC_PORT:-4433}"
http_port="${HTTP_PORT:-8080}"
seconds=90

./gradlew ":$backend:browserTestCompile" :server:testClasses -q

profile="$(mktemp -d)"
./gradlew :server:browserClientTestServer -q \
	--args="$PWD/$backend/build/browser-test $quic_port $http_port $seconds" &
server=$!
chrome_pid=""
cleanup() {
	if [ -n "$chrome_pid" ]; then
		kill "$chrome_pid" 2> /dev/null || true
		wait "$chrome_pid" 2> /dev/null || true
	fi
	# Chrome's helpers may still be writing to it; what is left behind is in a temporary place.
	rm -rf "$profile" 2> /dev/null || true
}
trap cleanup EXIT

# The server builds before it serves.
for _ in $(seq 1 240); do
	curl -s -o /dev/null "http://127.0.0.1:$http_port/settings.js" && break
	kill -0 "$server" 2> /dev/null || { echo "The test server did not start." >&2; exit 1; }
	sleep 0.5
done

"$chrome" --headless=new --no-sandbox --disable-gpu --no-first-run --user-data-dir="$profile" \
	"http://127.0.0.1:$http_port/" > /dev/null 2>&1 &
chrome_pid=$!

# The server ends when the page has, or when the time is up, with the verdict as its exit code.
status=0
wait "$server" || status=$?
exit "$status"
