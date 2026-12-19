#!/bin/sh
set -eu

cd "$(dirname "$0")"
version=${1:-1.1.4}
case "$version" in
  1.1.4|1.1.5|1.1.6|2.0.0|2.0.2) ;;
  *) printf '%s\n' 'Usage: sh build-call-allowlist.sh [1.1.4|1.1.5|1.1.6|2.0.0|2.0.2]' >&2; exit 2 ;;
esac
output="build/simhub-call-allowlist-agent-$version.jar"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
trap 'exit 1' HUP INT TERM

javac -source 21 -target 21 -Xlint:all -Werror \
  --add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED \
  -d "$work/classes" src/callpolicy/*.java
printf 'Manifest-Version: 1.0\nPremain-Class: callpolicy.SimHubCallAllowlistAgent\nMain-Class: callpolicy.SimHubCallAllowlistAgent\n' > "$work/MANIFEST.MF"
jar --create --file "$work/agent.jar" --manifest "$work/MANIFEST.MF" -C "$work/classes" .
mkdir -p build
mv "$work/agent.jar" "$output"
printf 'Built %s\n' "$output"
