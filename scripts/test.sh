#!/usr/bin/env bash
# Compile the core and its JDK-only checks, then run them. No Maven run, no network.
# Needs the JSpecify annotations jar (compile time only) in the local Maven cache; one
# `mvn -B verify` puts it there. Set JSPECIFY_JAR to use another copy.
# Target release defaults to 25 (the project target, LTS). Override locally when the
# installed JDK is older, for example: JAVA_RELEASE=21 scripts/test.sh
# The full test suite (JUnit, Error Prone, NullAway, format check) runs with: mvn -B verify
set -euo pipefail
cd "$(dirname "$0")/.."
RELEASE="${JAVA_RELEASE:-25}"
JSPECIFY_JAR="${JSPECIFY_JAR:-$HOME/.m2/repository/org/jspecify/jspecify/1.0.0/jspecify-1.0.0.jar}"
if [ ! -f "$JSPECIFY_JAR" ]; then
  echo "error: $JSPECIFY_JAR not found. Run 'mvn -B verify' once, or set JSPECIFY_JAR." >&2
  exit 1
fi
rm -rf build && mkdir -p build/classes
# The Vector API kernels compile against the incubator module (ADR-0010); its notice is expected.
javac --release "$RELEASE" -Xlint:all,-incubating -Werror --add-modules jdk.incubator.vector \
  -cp "$JSPECIFY_JAR" -d build/classes \
  $(find vectordb-core/src/main/java -name '*.java') \
  vectordb-core/src/test/java/dev/vectordb/CoreChecks.java
# Once with the scalar loops (no module), once with the Vector API loops.
java -cp build/classes dev.vectordb.CoreChecks
java --add-modules jdk.incubator.vector -cp build/classes dev.vectordb.CoreChecks
