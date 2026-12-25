#!/usr/bin/env bash
# Runs the smoke program (the smoke module) on an Android device or emulator that adb can reach, with the native
# libraries from the natives jars, and fails unless every step passes. See the README for what this does and does not show.
# Usage: scripts/android-smoke.sh
# The natives jars must be built already (jnigenBuildAllAndroid jnigenPackageAllAndroid). Needs adb on the PATH and
# ANDROID_HOME, for the tool that turns Java classes into Android's format; set D8 and ANDROID_JAR to choose them.
set -euo pipefail

cd "$(dirname "$0")/.."
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
d8="${D8:-}"
if [ -z "$d8" ]; then d8="$(ls -d "$sdk"/build-tools/*/d8 2> /dev/null | sort -V | tail -n 1 || true)"; fi
android_jar="${ANDROID_JAR:-}"
if [ -z "$android_jar" ]; then android_jar="$(ls -d "$sdk"/platforms/android-*/android.jar 2> /dev/null | sort -V | tail -n 1 || true)"; fi
[ -n "$d8" ] && [ -n "$android_jar" ] || { echo "d8 or android.jar was not found; set ANDROID_HOME, or D8 and ANDROID_JAR." >&2; exit 2; }
command -v adb > /dev/null || { echo "adb was not found." >&2; exit 2; }

./gradlew :smoke:smokeClasspath -q

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# The oldest Android the library is for: what is newer in Java than it has is rewritten to suit it.
"$d8" --release --min-api 21 --lib "$android_jar" --output "$work/smoke.jar" smoke/build/smoke-classpath/*.jar

abi="$(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
release="$(adb shell getprop ro.build.version.release | tr -d '\r')"
api="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
echo "device: Android $release (API $api), $abi"
for jar in ngtcp2/build/jnigen/libs/quicgdx-ngtcp2-natives-"$abi".jar transport/build/jnigen/libs/quicgdx-transport-natives-"$abi".jar; do
	[ -f "$jar" ] || { echo "$jar is missing: build the natives first." >&2; exit 2; }
	unzip -q -o "$jar" '*.so' -d "$work"
done

there=/data/local/tmp/quicgdx-smoke
adb shell "rm -rf $there && mkdir -p $there"
adb push "$work"/smoke.jar "$work"/*.so "$there/" > /dev/null

# Not an app: Android's own launcher for Java programs, as the shell's user. The libraries are found by the path given.
# The system's own are named after it, since Android's Java loads some of them the same way.
system_libs=/system/lib
case "$abi" in arm64-v8a | x86_64) system_libs=/system/lib64 ;; esac
libs="$there:$system_libs:/vendor/${system_libs#/system/}"
adb shell "cd $there && CLASSPATH=$there/smoke.jar LD_LIBRARY_PATH=$libs app_process -Djava.library.path=$libs $there com.hirshi001.quicgdx.smoke.Smoke" \
	| tr -d '\r' | tee "$work/output.txt" || true
adb shell "rm -rf $there" || true

# The last line is the verdict. adb does not always pass on how the program ended.
grep -q '^DONE [1-9][0-9]* passed, 0 failed$' "$work/output.txt" || { echo "The smoke program did not pass on Android $release ($abi)." >&2; exit 1; }
