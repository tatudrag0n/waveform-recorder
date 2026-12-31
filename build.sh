#!/bin/bash
# Maintainer build for utAIte WR-25 (pure Java, no external deps).
#
# Unlike a plain `./gradlew assembleDebug`, this script refuses to build
# without the maintainer's signing key and verifies the signer fingerprint
# afterwards, so the distributed APK's signer can never silently change
# (which would break overwrite installs).
#
# Environment overrides (all optional):
#   WAVEREC_ENV_FILE     shell file to source for JAVA_HOME / ANDROID_HOME
#   GRADLE_TOOLCHAIN_DIR directory containing gradle-*/lib/gradle-launcher-*.jar
#   GRADLE_INIT_SCRIPT   extra Gradle init script to pass with -I
#   DELIVERABLE_DIR      where to copy the finished APK (default: project root)
set -euo pipefail
cd "$(dirname "$0")"
PROJECT_DIR="$(pwd)"

# --- Local environment (maintainer machine only; absent elsewhere) ----------
ENV_FILE="${WAVEREC_ENV_FILE:-$HOME/workspace/keyboard/env.sh}"
if [ -f "$ENV_FILE" ]; then
  # shellcheck disable=SC1090
  source "$ENV_FILE"
fi

# --- Signing guard -----------------------------------------------------------
if [ ! -f signing/keystore.properties ] || [ ! -f signing/release.keystore ]; then
  echo "ERROR: persistent signing key missing in $PROJECT_DIR/signing/ — refusing to build." >&2
  exit 1
fi

# --- Gradle build --------------------------------------------------------------
# Prefer a locally installed Gradle toolchain when present (offline-friendly);
# otherwise fall back to the Gradle wrapper.
TOOLCHAIN_DIR="${GRADLE_TOOLCHAIN_DIR:-$HOME/workspace/keyboard/toolchain}"
LAUNCHER_JAR="$(ls "$TOOLCHAIN_DIR"/gradle-*/lib/gradle-launcher-*.jar 2>/dev/null | head -1 || true)"
if [ -n "$LAUNCHER_JAR" ]; then
  GRADLE_HOME_DIR="$(dirname "$(dirname "$LAUNCHER_JAR")")"
  AGENT_JAR="$(ls "$GRADLE_HOME_DIR"/lib/agents/gradle-instrumentation-agent-*.jar 2>/dev/null | head -1 || true)"
  INIT_SCRIPT="${GRADLE_INIT_SCRIPT:-$HOME/workspace/keyboard/nofork.init.gradle}"
  INIT_ARGS=()
  if [ -f "$INIT_SCRIPT" ]; then
    INIT_ARGS=(-I "$INIT_SCRIPT")
  fi
  AGENT_ARGS=()
  if [ -n "$AGENT_JAR" ]; then
    AGENT_ARGS=("-javaagent:$AGENT_JAR")
  fi
  GRADLE_USER_HOME="$PROJECT_DIR/.gradle-home" java -Xmx2g -Djava.net.preferIPv4Stack=true \
    -Dfile.encoding=UTF-8 -Duser.country=US -Duser.language=en -Duser.variant= \
    "${AGENT_ARGS[@]}" \
    -cp "$LAUNCHER_JAR" \
    org.gradle.launcher.GradleMain "${INIT_ARGS[@]}" \
    :app:assembleRelease --no-daemon --no-configuration-cache \
    --max-workers=2 --console=plain
else
  ./gradlew :app:assembleRelease --no-daemon --console=plain
fi

# --- Verify signer fingerprint -------------------------------------------------
APK=app/build/outputs/apk/release/app-release.apk
if [ ! -d "${ANDROID_HOME:-}/build-tools" ] && [ -f local.properties ]; then
  ANDROID_HOME="$(sed -n 's/^sdk\.dir=//p' local.properties | head -1)"
fi
APKSIGNER="$(ls "${ANDROID_HOME:-}"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1 || true)"
if [ -z "$APKSIGNER" ]; then
  echo "ERROR: apksigner not found (set ANDROID_HOME)." >&2
  exit 1
fi
ACTUAL="$("$APKSIGNER" verify --print-certs "$APK" \
  | grep -i 'Signer #1 certificate SHA-256 digest:' \
  | head -1 | sed 's/.*digest: *//' | tr -d ': ' | tr 'A-F' 'a-f')"
if [ -z "$ACTUAL" ]; then
  echo "ERROR: could not read signer SHA-256 from $APK" >&2
  exit 1
fi
EXPECTED_FILE=signing/expected-signer-sha256.txt
if [ ! -f "$EXPECTED_FILE" ]; then
  echo "$ACTUAL" > "$EXPECTED_FILE"
  echo "Recorded expected signer SHA-256: $ACTUAL"
else
  EXPECTED="$(tr -d '[:space:]:' < "$EXPECTED_FILE" | tr 'A-F' 'a-f')"
  if [ "$ACTUAL" != "$EXPECTED" ]; then
    echo "ERROR: signer mismatch!" >&2
    echo "  expected: $EXPECTED" >&2
    echo "  actual:   $ACTUAL" >&2
    exit 1
  fi
  echo "Signer SHA-256 verified: $ACTUAL"
fi

DELIVERABLE_DIR="${DELIVERABLE_DIR:-$HOME/workspace/your_files}"
mkdir -p "$DELIVERABLE_DIR"
VERSION="$(sed -n 's/.*versionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts | head -1)"
cp "$APK" "$DELIVERABLE_DIR/utaite-wr25-v$VERSION.apk"
echo "APK: $PROJECT_DIR/$APK"
echo "Deliverable: $DELIVERABLE_DIR/utaite-wr25-v$VERSION.apk"
