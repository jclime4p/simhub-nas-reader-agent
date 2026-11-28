#!/bin/sh
set -eu
cd "$(dirname "$0")"
mkdir -p build/classes
javac --add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED \
  -d build/classes src/SimHubReaderAgent.java
printf 'Manifest-Version: 1.0\nPremain-Class: SimHubReaderAgent\n\n' > build/MANIFEST.MF
jar --create --file build/simhub-reader-agent-1.1.4.jar \
  --manifest build/MANIFEST.MF -C build/classes .
printf '%s\n' 'Built build/simhub-reader-agent-1.1.4.jar'
