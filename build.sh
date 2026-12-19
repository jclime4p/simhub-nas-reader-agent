#!/bin/sh
set -eu
cd "$(dirname "$0")"
version=${1:-1.1.4}
case "$version" in
  1.1.4|1.1.5|2.0.0|2.0.2) ;;
  *) printf '%s\n' 'Usage: sh build.sh [1.1.4|1.1.5|2.0.0|2.0.2]' >&2; exit 2 ;;
esac
output="build/simhub-reader-agent-$version.jar"
mkdir -p build/classes
javac --add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED \
  -d build/classes src/SimHubReaderAgent.java
printf 'Manifest-Version: 1.0\nPremain-Class: SimHubReaderAgent\n\n' > build/MANIFEST.MF
jar --create --file "$output" \
  --manifest build/MANIFEST.MF -C build/classes .
printf 'Built %s\n' "$output"
