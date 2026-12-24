#!/usr/bin/env bash
# Checks the iOS frameworks that jnigenBuildAllIOS and jnigenPackageAllIOS leave in each native module: that every
# architecture is there, built for the right system and iOS version, that nothing but the JNI functions is exported,
# and that the natives jar holds the framework and what RoboVM needs to link it. Needs Xcode's tools, so a Mac.
# Usage: scripts/check-ios-natives.sh [minimum iOS version, 12.0 if not given]
set -euo pipefail

cd "$(dirname "$0")/.."
min_version="${1:-12.0}"
failures=0

fail() {
	echo "FAIL $*" >&2
	failures=$((failures + 1))
}

# check_slice <binary> <architectures, sorted> <platform number: 2 is iOS, 7 the simulator> <a function it must export>
check_slice() {
	local binary="$1" want_archs="$2" want_platform="$3" must_export="$4"
	[ -f "$binary" ] || { fail "$binary is missing"; return; }

	local archs
	archs="$(lipo -archs "$binary" | tr ' ' '\n' | sort | tr '\n' ' ' | sed 's/ $//')"
	[ "$archs" = "$want_archs" ] || fail "$binary holds '$archs', not '$want_archs'"

	for arch in $want_archs; do
		local build
		# Newer linkers write LC_BUILD_VERSION; older ones a command that gives the version and no platform.
		build="$(otool -arch "$arch" -l "$binary" | awk -v platform="$want_platform" '
			/LC_BUILD_VERSION/ {on = 1}
			on && $1 == "platform" {p = $2}
			on && $1 == "minos" {print p, $2; exit}
			/LC_VERSION_MIN_IPHONEOS/ {old = 1}
			old && $1 == "version" {print platform, $2; exit}')"
		# No simulator ran on arm64 before iOS 14, so the linker makes that the least for it whatever is asked.
		local want_version="$min_version"
		if [ "$want_platform" = 7 ] && [ "$arch" = arm64 ] && [ "${min_version%%.*}" -lt 14 ]; then want_version="14.0"; fi
		[ "$build" = "$want_platform $want_version" ] \
			|| fail "$binary ($arch) is built for platform and version '$build', not '$want_platform $want_version'"

		local exported others
		exported="$(nm -arch "$arch" -gU "$binary" | awk '{print $NF}')"
		others="$(echo "$exported" | grep -v '^_Java_' || true)"
		[ -z "$others" ] || fail "$binary ($arch) exports more than JNI functions: $(echo "$others" | head -5 | tr '\n' ' ')"
		echo "$exported" | grep -q "^$must_export" || fail "$binary ($arch) does not export $must_export"
		echo "     $binary ($arch): $(echo "$exported" | wc -l | tr -d ' ') JNI functions, platform ${build% *}, iOS ${build#* }"
	done
}

# check_module <module> <library name> <a function it must export>
check_module() {
	local module="$1" name="$2" must_export="$3"
	local framework="$module/build/jnigen/libs/$name.xcframework"
	check_slice "$framework/ios-arm64/$name.framework/$name" "arm64" 2 "$must_export"
	check_slice "$framework/ios-arm64_x86_64-simulator/$name.framework/$name" "arm64 x86_64" 7 "$must_export"

	local jar="$module/build/jnigen/libs/$name-natives-ios.jar"
	[ -f "$jar" ] || { fail "$jar is missing"; return; }
	local entries
	entries="$(unzip -Z1 "$jar")"
	for entry in "META-INF/robovm/ios/robovm.xml" \
		"META-INF/robovm/ios/libs/$name.xcframework/Info.plist" \
		"META-INF/robovm/ios/libs/$name.xcframework/ios-arm64/$name.framework/$name" \
		"META-INF/robovm/ios/libs/$name.xcframework/ios-arm64_x86_64-simulator/$name.framework/$name" \
		"META-INF/LICENSE"; do
		echo "$entries" | grep -qxF "$entry" || fail "$jar has no $entry"
	done
	unzip -p "$jar" META-INF/robovm/ios/robovm.xml | grep -q "<framework>$name</framework>" \
		|| fail "$jar's robovm.xml does not name the framework"
	echo "ok   $jar"
}

check_module ngtcp2 quicgdx-ngtcp2 _Java_com_hirshi001_quicgdx_ngtcp2_NativeConnection_
check_module transport quicgdx-transport _Java_com_hirshi001_quicgdx_transport_NativeUdp_

if [ "$failures" -gt 0 ]; then
	echo "$failures check(s) failed." >&2
	exit 1
fi
echo "The iOS natives are as they should be."
