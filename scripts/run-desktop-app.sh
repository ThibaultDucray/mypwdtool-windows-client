#!/usr/bin/env bash
# Runs desktopApp directly on this machine via Gradle's `run` task — the Compose Desktop/JVM app
# has no Windows-specific code path, so this is a genuine, fully-functional local test of the
# Windows client's UI/logic without needing the Windows PC at all.
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
./gradlew :desktopApp:run "$@"
