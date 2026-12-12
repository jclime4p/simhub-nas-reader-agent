#!/bin/sh
set -eu

cd "$(dirname "$0")/.."
test_classes=$(mktemp -d)
trap 'rm -rf -- "$test_classes"' EXIT
trap 'exit 1' HUP INT TERM

javac -source 21 -target 21 -Xlint:all -Werror \
  --add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED \
  -d "$test_classes" src/callpolicy/*.java \
  tests/CallPolicyTestSupport.java tests/PhoneNumberTest.java tests/CallAllowlistTest.java \
  tests/CallRateLimitTest.java tests/CallDurationTest.java tests/Nas114IntegrationTest.java

for test in PhoneNumberTest CallAllowlistTest CallRateLimitTest CallDurationTest Nas114IntegrationTest; do
  java -cp "$test_classes" "callpolicy.$test"
done

if [ -n "${SIMHUB_TEST_NATIVE_CLASSPATH:-}" ]; then
  version=${SIMHUB_TEST_NAS_VERSION:-1.1.4}
  sh build-call-allowlist.sh "$version"
  fixture="$test_classes/fixture"
  mkdir "$fixture"
  java -cp "$test_classes" callpolicy.Nas114IntegrationTest --fixture "$fixture"
  set -a
  . "$fixture/config"
  set +a
  agent="build/simhub-call-allowlist-agent-$version.jar"
  exports=--add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED
  classpath="$agent:$test_classes:$SIMHUB_TEST_NATIVE_CLASSPATH"
  java -Xverify:all "$exports" -javaagent:"$agent" -cp "$classpath" callpolicy.Nas114IntegrationTest --loaded "$version"
  SIMHUB_CALL_ALLOWLIST_ENABLED=false java -Xverify:all "$exports" -javaagent:"$agent" -cp "$classpath" \
    callpolicy.Nas114IntegrationTest --blocked
  java -Xverify:all "$exports" -javaagent:"$agent" -cp "$agent:$test_classes" \
    callpolicy.Nas114IntegrationTest --blocked
  java -cp "$classpath" callpolicy.Nas114IntegrationTest --mismatch "$fixture/mismatch.jar"
  java -Xverify:all "$exports" -javaagent:"$agent" -cp "$agent:$test_classes:$fixture/mismatch.jar" \
    callpolicy.Nas114IntegrationTest --blocked
  java -cp "$classpath" callpolicy.Nas114IntegrationTest --repacked "$fixture/repacked.jar"
  java -Xverify:all "$exports" -javaagent:"$agent" -cp "$fixture/repacked.jar:$classpath" \
    callpolicy.Nas114IntegrationTest --loaded "$version"
  java -cp "$classpath" callpolicy.Nas114IntegrationTest --changed-call-class "$fixture/changed.jar"
  java -Xverify:all "$exports" -javaagent:"$agent" -cp "$fixture/changed.jar:$classpath" \
    callpolicy.Nas114IntegrationTest --blocked
  (
    unset SIMHUB_CALL_ALLOWLIST_ENABLED SIMHUB_CALL_INSTALLATION_ID SIMHUB_CALL_OWNER_ID SIMHUB_CALL_STATE_DIR
    unset SIMHUB_CALL_VERIFICATION_KEY SIMHUB_CALL_VERIFICATION_PROOF
    export SIMHUB_DATA="$fixture/personal-data" SIMHUB_CALL_DAILY_LIMIT=1
    mkdir "$SIMHUB_DATA"
    SIMHUB_CALL_ALLOWLIST_ENABLED=false java -Xverify:all "$exports" -javaagent:"$agent" -cp "$classpath" \
      callpolicy.Nas114IntegrationTest --blocked
    test ! -e "$SIMHUB_DATA/call-allowlist"
    SIMHUB_CALL_ALLOWLIST_ENABLED=true SIMHUB_CALL_VERIFICATION_KEY= java -Xverify:all "$exports" \
      -javaagent:"$agent" -cp "$classpath" callpolicy.Nas114IntegrationTest --blocked
    test ! -e "$SIMHUB_DATA/call-allowlist"
    java -Xverify:all "$exports" -javaagent:"$agent" -cp "$classpath" callpolicy.Nas114IntegrationTest --loaded "$version"
    test -f "$SIMHUB_DATA/call-allowlist/state"
    java -Xverify:all "$exports" -javaagent:"$agent" -cp "$classpath" callpolicy.Nas114IntegrationTest --loaded "$version"
    SIMHUB_CALL_ALLOWLIST="$(cat "$fixture/personal-numbers")" \
      java -Xverify:all "$exports" -javaagent:"$agent" -cp "$classpath" \
      callpolicy.Nas114IntegrationTest --loaded-multiple "$version"
  )
fi
