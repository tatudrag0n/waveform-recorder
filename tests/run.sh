#!/bin/bash
# Desktop JVM unit checks for the pure-Java math (no Android SDK needed).
set -euo pipefail
cd "$(dirname "$0")/.."
# Pick up a local JDK setup if present (maintainer machine); otherwise
# rely on javac/java already being on PATH.
ENV_FILE="${WAVEREC_ENV_FILE:-$HOME/workspace/keyboard/env.sh}"
if ! command -v javac >/dev/null 2>&1 && [ -f "$ENV_FILE" ]; then
  # shellcheck disable=SC1090
  source "$ENV_FILE"
fi
OUT=$(mktemp -d /tmp/waverec-test-XXXXXX)
trap 'rm -rf "$OUT"' EXIT
javac -d "$OUT" app/src/main/java/com/mct/waverec/WaveMath.java tests/WaveMathTest.java
java -cp "$OUT" WaveMathTest
