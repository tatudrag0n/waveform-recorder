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
javac -encoding UTF-8 -d "$OUT" app/src/main/java/com/mct/waverec/WaveMath.java \
  app/src/main/java/com/mct/waverec/Mixer.java \
  app/src/main/java/com/mct/waverec/ProjectStore.java \
  app/src/main/java/com/mct/waverec/LiveMixer.java \
  app/src/main/java/com/mct/waverec/Presets.java \
  app/src/main/java/com/mct/waverec/Fft.java \
  app/src/main/java/com/mct/waverec/Pitch.java \
  app/src/main/java/com/mct/waverec/NoiseReduce.java \
  app/src/main/java/com/mct/waverec/MusicTheory.java \
  app/src/main/java/com/mct/waverec/TrackRole.java \
  app/src/main/java/com/mct/waverec/PitchEdit.java \
  app/src/main/java/com/mct/waverec/EditGeometry.java \
  app/src/main/java/com/mct/waverec/AutoMix.java \
  app/src/main/java/com/mct/waverec/Automation.java \
  app/src/main/java/com/mct/waverec/Cleanup.java \
  app/src/main/java/com/mct/waverec/Timing.java \
  app/src/main/java/com/mct/waverec/Harmony.java \
  app/src/main/java/com/mct/waverec/Takes.java \
  app/src/main/java/com/mct/waverec/MidiExport.java \
  app/src/main/java/com/mct/waverec/Mastering.java \
  app/src/main/java/com/mct/waverec/Handoff.java \
  app/src/main/java/com/mct/waverec/McpJson.java \
  app/src/main/java/com/mct/waverec/McpServer.java \
  app/src/main/java/com/mct/waverec/McpTools.java \
  app/src/main/java/com/mct/waverec/McpRelayClient.java \
  app/src/main/java/com/mct/waverec/UtaiteFlow.java \
  app/src/main/java/com/mct/waverec/YoutubeKaraoke.java \
  app/src/main/java/com/mct/waverec/Themes.java \
  app/src/main/java/com/mct/waverec/Lrclib.java \
  app/src/main/java/com/mct/waverec/Transcribe.java \
  tests/WaveMathTest.java tests/DspTest.java tests/ProjectStoreTest.java \
  tests/LiveMixerTest.java tests/PitchTest.java tests/NoiseReduceTest.java \
  tests/PitchEditTest.java tests/EditGeometryTest.java \
  tests/FeaturesTest.java tests/HandoffTest.java tests/McpTest.java \
  tests/UtaiteFlowTest.java tests/YoutubeKaraokeTest.java \
  tests/ThemesTest.java tests/LyricsTest.java \
  tests/TranscribeTest.java \
  tests/McpRelayTest.java
java -cp "$OUT" WaveMathTest
java -cp "$OUT" DspTest
java -cp "$OUT" ProjectStoreTest
java -cp "$OUT" LiveMixerTest
java -cp "$OUT" PitchTest
java -cp "$OUT" NoiseReduceTest
java -cp "$OUT" PitchEditTest
java -cp "$OUT" EditGeometryTest
java -cp "$OUT" FeaturesTest
java -cp "$OUT" HandoffTest
java -cp "$OUT" McpTest
java -cp "$OUT" UtaiteFlowTest
java -cp "$OUT" YoutubeKaraokeTest
java -cp "$OUT" ThemesTest
java -cp "$OUT" LyricsTest
java -cp "$OUT" TranscribeTest
# McpRelayTest: this VM blackholes Java's default IPv6-mapped
# loopback sockets (connect succeeds, data never arrives; verified
# against a Python listener). preferIPv4Stack makes the client use
# a plain IPv4 socket so the mock-relay round-trip is real TCP.
# Production code is unchanged: on a phone the dual-stack socket
# to the relay is the normal path.
java -Djava.net.preferIPv4Stack=true -cp "$OUT" McpRelayTest
