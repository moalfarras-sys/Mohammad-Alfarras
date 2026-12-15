#!/usr/bin/env bash
# CI-only emulator lifecycle. Boot completion precedes input/package service readiness.
set -euo pipefail
api="${1:?API level required}"
target="${2:?System image target required}"
device="${3:?Device profile required}"
product="${4:-pro}"
case "$product" in
  pro|classic) ;;
  *) echo "Unsupported Android product: $product" >&2; exit 2 ;;
esac
distribution="${5:-sideload}"
case "$distribution" in
  sideload) connected_task=connectedSideloadDebugAndroidTest ;;
  play) connected_task=connectedPlayDebugAndroidTest ;;
  *) echo "Unsupported Android distribution: $distribution" >&2; exit 2 ;;
esac
sdk="${ANDROID_HOME:?ANDROID_HOME required}"
image="system-images;android-${api};${target};x86_64"
gpu=swiftshader
# The Classic Home and Login visual tests can crash the API 36 TV emulator in SwiftShader mode.
if [[ "$product" == classic && "$api" == 36 && "$target" == android-tv ]]; then
  gpu=lavapipe
fi
serial=emulator-5554
name="${product}-${distribution}-qa-${api}"
log="${RUNNER_TEMP:-/tmp}/${product}-emulator-${api}.log"
# Device log for the whole test run: when the app or instrumentation dies, Gradle's report
# only says "Test run failed to complete" and the crash stack exists nowhere else.
logcat_file="${RUNNER_TEMP:-/tmp}/${product}-logcat-${api}.txt"
logcat_pid=""
# avdmanager and emulator can otherwise choose different XDG/legacy Android homes.
export ANDROID_AVD_HOME="${RUNNER_TEMP:-/tmp}/${product}-qa-avds"
mkdir -p "$ANDROID_AVD_HOME"

"$sdk/cmdline-tools/latest/bin/sdkmanager" emulator "$image"
echo no | "$sdk/cmdline-tools/latest/bin/avdmanager" create avd --force --name "$name" --package "$image" --device "$device" --path "$ANDROID_AVD_HOME/$name.avd"
"$sdk/platform-tools/adb" start-server
echo "Starting $name with -gpu $gpu"
"$sdk/emulator/emulator" -avd "$name" -port 5554 -no-window -gpu "$gpu" -no-snapshot -noaudio -no-boot-anim -camera-back none -memory 2048 > "$log" 2>&1 &
emulator_pid=$!
cleanup() {
  if [[ -n "$logcat_pid" ]]; then kill "$logcat_pid" >/dev/null 2>&1 || true; fi
  "$sdk/platform-tools/adb" -s "$serial" emu kill >/dev/null 2>&1 || true
  kill "$emulator_pid" >/dev/null 2>&1 || true
  tail -60 "$log"
}
trap cleanup EXIT

# SettingsProvider can still reject writes just after boot/input become ready.
# Keep these writes inside the bounded readiness loop, rather than exiting 255.
disable_animations() {
  # Android's first immersive-mode tutorial otherwise takes the input window from
  # the app on fresh phone emulators. This is QA setup, never a production permission.
  "$sdk/platform-tools/adb" -s "$serial" shell settings put secure immersive_mode_confirmations confirmed >/dev/null 2>&1 || return 1
  for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
    "$sdk/platform-tools/adb" -s "$serial" shell settings put global "$setting" 0 >/dev/null 2>&1 || return 1
  done
}
ready=false
for ((attempt=0; attempt<180; attempt++)); do
  if ! kill -0 "$emulator_pid" 2>/dev/null; then
    echo 'Emulator exited before becoming ready.' >&2
    exit 1
  fi
  boot="$("$sdk/platform-tools/adb" -s "$serial" shell getprop sys.boot_completed 2>/dev/null || true)"
  if [[ "${boot//$'\r'/}" == 1 ]] &&
     "$sdk/platform-tools/adb" -s "$serial" shell pm path android >/dev/null 2>&1 &&
     "$sdk/platform-tools/adb" -s "$serial" shell input keyevent 82 >/dev/null 2>&1 &&
     disable_animations; then
    ready=true
    break
  fi
  sleep 2
done
if [[ "$ready" != true ]]; then
  echo 'Timed out waiting for boot, package manager, input and settings services.' >&2
  exit 1
fi
"$sdk/platform-tools/adb" -s "$serial" logcat -c >/dev/null 2>&1 || true
"$sdk/platform-tools/adb" -s "$serial" logcat -v threadtime > "$logcat_file" 2>&1 &
logcat_pid=$!
# Parallel cold builds can fail to fetch the KSP marker during configuration.
# Retry only that failure, before any device tests run. Never retry a failed test.
gradle_log="${RUNNER_TEMP:-/tmp}/$name-gradle.log"
run_device_tests() {
  ANDROID_SERIAL="$serial" node scripts/run-gradle.mjs "$product" "$connected_task" --max-workers=2
}
if run_device_tests 2>&1 | tee "$gradle_log"; then
  exit 0
else
  status=$?
  if ! grep -Fq "could not resolve plugin artifact 'com.google.devtools.ksp:com.google.devtools.ksp.gradle.plugin:" "$gradle_log" ||
     grep -q '^> Task ' "$gradle_log"; then
    exit "$status"
  fi
  echo "KSP plugin lookup failed before Gradle ran any tasks. Retrying once in 20 seconds." >&2
  sleep 20
  run_device_tests
fi
