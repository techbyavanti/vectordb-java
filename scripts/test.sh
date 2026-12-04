#!/usr/bin/env bash
# Compile main and test sources with the JDK only, then run the checks.
# Target release defaults to 27 (the project target). Override locally when the
# installed JDK is older, for example: JAVA_RELEASE=21 scripts/test.sh
set -euo pipefail
cd "$(dirname "$0")/.."
RELEASE="${JAVA_RELEASE:-27}"
rm -rf build && mkdir -p build/classes
javac --release "$RELEASE" -Xlint:all -Werror -d build/classes \
  $(find src/main/java src/test/java -name '*.java')
java -cp build/classes dev.vectordb.CoreChecks
