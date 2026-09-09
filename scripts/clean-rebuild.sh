#!/usr/bin/env bash
# Fixes the recurring "Type X is defined multiple times: ...X.class, ...X 2.class" dex/compile
# error — stale duplicate compiled-class artifacts left behind by concurrent/interrupted Gradle
# builds. Stops any running Gradle/Kotlin daemons (they can be holding the stale state), cleans
# :shared and :androidApp, then rebuilds. Run this any time you see a "defined multiple times"
# or "has more than one file" error, before asking anyone to debug it.
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"

echo "Stopping Gradle daemons..."
./gradlew --stop

echo "Cleaning :shared and :androidApp..."
./gradlew :shared:clean :androidApp:clean -q

echo "Rebuilding :shared..."
./gradlew :shared:build -q

variant="${1:-BetaDebug}"
echo "Rebuilding :androidApp:assemble${variant}..."
./gradlew ":androidApp:assemble${variant}" -q

echo "Done."
