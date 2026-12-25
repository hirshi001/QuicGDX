#!/usr/bin/env bash
# Checks the Android native libraries that jnigenBuildAllAndroid and jnigenPackageAllAndroid leave behind, without
# running them: that each is there for every ABI, built for the right processor, aligned for 16 KB pages as Google Play
# asks, in need of nothing but Android's own libraries, showing nothing but its JNI functions, and packed in its jar.
# Usage: scripts/check-android-natives.sh
# Needs NDK_HOME, for the NDK's tools that read such files.
set -euo pipefail

cd "$(dirname "$0")/.."
: "${NDK_HOME:?Set NDK_HOME to the Android NDK directory.}"
tools="$(echo "$NDK_HOME"/toolchains/llvm/prebuilt/*/bin)"
[ -x "$tools/llvm-readelf" ] || { echo "No llvm-readelf in $tools" >&2; exit 2; }

failed=0
fail() { echo "FAIL $*"; failed=1; }

for entry in ngtcp2:quicgdx-ngtcp2 transport:quicgdx-transport; do
	module="${entry%%:*}"; name="${entry##*:}"
	for pair in "arm64-v8a:AArch64" "armeabi-v7a:ARM" "x86_64:X86-64"; do
		abi="${pair%%:*}"; machine="${pair##*:}"
		so="$module/build/jnigen/libs/android32/$abi/lib$name.so"
		jar="$module/build/jnigen/libs/$name-natives-$abi.jar"
		what="$name for $abi"
		if [ ! -f "$so" ]; then fail "$what: $so is missing"; continue; fi

		# Read whole into variables throughout: a search that stops at its first find would cut the tool off mid-output.
		header="$("$tools/llvm-readelf" -h "$so")"
		grep -q "Machine:.*$machine" <<< "$header" || fail "$what: not built for $machine"

		# Every part that is loaded into memory must be able to start on a 16 KB page.
		while read -r align; do
			[ $((align)) -ge 16384 ] || fail "$what: a segment is aligned to $align, less than 16 KB"
		done < <("$tools/llvm-readelf" -lW "$so" | awk '$1 == "LOAD" { print $NF }')

		needed="$("$tools/llvm-readelf" -d "$so" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p' | sort | tr '\n' ' ')"
		for library in $needed; do
			case "$library" in
				libc.so | libm.so | libdl.so) ;;
				*) fail "$what: needs $library, which an app would have to bring" ;;
			esac
		done

		exported="$("$tools/llvm-nm" -D --defined-only "$so")"
		java="$(echo "$exported" | grep -c ' T Java_' || true)"
		other="$(echo "$exported" | grep -v ' T Java_' | grep -c . || true)"
		[ "$java" -gt 0 ] || fail "$what: shows no JNI functions"
		[ "$other" -eq 0 ] || fail "$what: shows $other symbols that are not JNI functions"

		if [ ! -f "$jar" ]; then fail "$what: $jar is missing"
		else
			listing="$(unzip -l "$jar")"
			grep -q " lib$name.so\$" <<< "$listing" || fail "$what: lib$name.so is not in $jar"
			grep -q "META-INF/LICENSE" <<< "$listing" || fail "$what: the licence is not in $jar"
		fi

		echo "ok   $what: $(($(wc -c < "$so") / 1024)) KB, $java JNI functions, needs $needed"
	done
done
exit "$failed"
