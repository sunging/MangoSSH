#!/usr/bin/env bash
# CI-only disposable emulator and loopback fixtures; never use connected installers on a developer device.
set -euo pipefail
[[ "${CI:-}" == "true" ]] || { echo "Use audited explicit instrumentation on developer devices" >&2; exit 1; }
python="${RUNNER_TEMP:?}/ssh-fixture-venv/bin/python"
pids=()
ports=(22349 22350 22351 22352 22353 22354 22355 22356 22357 22358 22359 22360 22361)
diagnostics="$PWD/build/device-diagnostics"
mkdir -p "$diagnostics"
phase=setup
collect() {
  "$python" tools/device-regression-support.py collect --output "$diagnostics/$phase" --fixture-directory "$RUNNER_TEMP" || true
  adb pull /sdcard/mangossh-ci-diagnostics "$diagnostics/$phase/ui" >/dev/null 2>&1 || true
}
cleanup() {
  collect
  if [[ "$(adb shell getprop ro.kernel.qemu 2>/dev/null)" == 1 ]]; then
    adb shell dumpsys deviceidle unforce >/dev/null 2>&1 || true
    adb shell dumpsys battery reset >/dev/null 2>&1 || true
    adb shell svc wifi enable >/dev/null 2>&1 || true
    adb shell svc data enable >/dev/null 2>&1 || true
  fi
  for port in "${ports[@]}"; do adb reverse --remove "tcp:$port" >/dev/null 2>&1 || true; done
  for pid in "${pids[@]}"; do sudo kill "$pid" >/dev/null 2>&1 || true; done
  for pid in "${pids[@]}"; do wait "$pid" 2>/dev/null || true; done
}
trap cleanup EXIT
# CI runs the distributions as parallel jobs; each selects its suites here.
read -r -a suites <<<"${DEVICE_SUITES:-github fdroid termlib}"
(( ${#suites[@]} > 0 )) || { echo "No device suites selected" >&2; exit 1; }
shard="${DEVICE_SHARD:-}"
if [[ -n "$shard" ]]; then
  [[ "$shard" =~ ^[01]$ && "${suites[0]}" =~ ^(github|fdroid)$ &&
    ( "${#suites[@]}" -eq 1 || "${suites[*]}" == 'fdroid termlib' && "$shard" == 0 ) ]] ||
    { echo "Invalid app shard or termlib assignment" >&2; exit 1; }
fi
normal_exclusions=website.sung.mangossh.BiometricEnrollmentInstrumentedTest,website.sung.mangossh.BiometricSensorInstrumentedTest
listener=website.sung.mangossh.diagnostics.CiRegressionListener
# The workflow compiles before starting Android so Gradle cannot starve boot.
# Refuse to turn this entry point back into a build on a running emulator.
apks=()
results=()
for phase in "${suites[@]}"; do
  case "$phase" in
    github|fdroid)
      apks+=(app/build/outputs/apk/$phase/debug/app-$phase-debug.apk
        app/build/outputs/apk/androidTest/$phase/debug/app-$phase-debug-androidTest.apk)
      results+=(app/build/outputs/androidTest-results/connected/debug/flavors/$phase) ;;
    termlib)
      apks+=(third_party/termlib/build/outputs/apk/androidTest/debug/termlib-debug-androidTest.apk)
      results+=(third_party/termlib/build/outputs/androidTest-results/connected) ;;
    *) echo "Unknown device suite: $phase" >&2; exit 1 ;;
  esac
done
for apk in "${apks[@]}"; do
  [[ -s "$apk" ]] || { echo "Missing prebuilt device-test APK: $apk" >&2; exit 1; }
done
"$python" tools/device-regression-support.py prepare | tee "$diagnostics/prepare.jsonl"
wait_port() {
  "$python" -c 'import socket,time,sys
for attempt in range(300):
 try:
  socket.create_connection(("127.0.0.1", int(sys.argv[1])), .2).close(); break
 except OSError: time.sleep(.1)
else: raise SystemExit("Fixture failed to start")' "$1"
}
for mode in normal fallback metadata cancel legacy stalled-write windows-stat jump jump2; do
  options=()
  case "$mode" in
    normal) port=22349; options=(--native-tools --echo-port 22357) ;;
    fallback) port=22350; options=(--no-posix-rename) ;;
    metadata) port=22351; options=(--reject-metadata) ;;
    cancel) port=22352; options=(--stall-forward-cancel) ;;
    legacy) port=22353; options=(--legacy-algorithms) ;;
    stalled-write) port=22355; options=(--stall-sftp-writes) ;;
    windows-stat) port=22356; options=(--windows-stat-projection) ;;
    jump) port=22360; options=(--allow-forward-port 22349 --allow-forward-port 22361) ;;
    jump2) port=22361; options=(--allow-forward-port 22349) ;;
  esac
  # Root is confined to the disposable runner fixture's TemporaryDirectory. It enables real chown assertions.
  sudo "$python" tools/ssh-test-fixture.py --port "$port" "${options[@]}" >"$RUNNER_TEMP/fixture-$mode.log" 2>&1 &
  pids+=("$!")
  wait_port "$port"
  adb reverse "tcp:$port" "tcp:$port"
done
for mode in linux stall; do
  if [[ "$mode" == linux ]]; then port=22358; else port=22359; fi
  "$python" tools/server-resource-fixture.py --port "$port" --mode "$mode" >"$RUNNER_TEMP/fixture-resource-$mode.log" 2>&1 &
  pids+=("$!")
  wait_port "$port"
done
arguments=(
  -Pandroid.testInstrumentationRunnerArguments.fixturePort=22349
  -Pandroid.testInstrumentationRunnerArguments.fixtureFallbackPort=22350
  -Pandroid.testInstrumentationRunnerArguments.fixtureMetadataPort=22351
  -Pandroid.testInstrumentationRunnerArguments.fixtureCancelPort=22352
  -Pandroid.testInstrumentationRunnerArguments.fixtureLegacyPort=22353
  -Pandroid.testInstrumentationRunnerArguments.fixtureStalledWritePort=22355
  -Pandroid.testInstrumentationRunnerArguments.fixtureWindowsPort=22356
  -Pandroid.testInstrumentationRunnerArguments.ciDiagnostics=true
  -Pandroid.testInstrumentationRunnerArguments.requireFixtures=true
  -Pandroid.testInstrumentationRunnerArguments.fixtureOwnership=true
  -Pandroid.testInstrumentationRunnerArguments.fixtureTmux=true
  -Pandroid.testInstrumentationRunnerArguments.fixtureMosh=true
  -Pandroid.testInstrumentationRunnerArguments.fixtureEchoPort=22357
  -Pandroid.testInstrumentationRunnerArguments.fixtureJumpPort=22360
  -Pandroid.testInstrumentationRunnerArguments.fixtureJump2Port=22361
  -Pandroid.testInstrumentationRunnerArguments.fixtureResourcesPort=22358
  -Pandroid.testInstrumentationRunnerArguments.fixtureResourceStallPort=22359
  -Pandroid.testInstrumentationRunnerArguments.fixtureResourcePlatform=LINUX
  -Pandroid.testInstrumentationRunnerArguments.deviceNetworkFixture=true
  -Pandroid.testInstrumentationRunnerArguments.deviceIdleFixture=true
)
gradle_status=0
# Separate invocations ensure preflight runs immediately before each variant.
for phase in "${suites[@]}"; do
  case "$phase" in
    github) task=:app:connectedGithubDebugAndroidTest ;;
    fdroid) task=:app:connectedFdroidDebugAndroidTest ;;
    termlib) task=:third_party:termlib:connectedDebugAndroidTest ;;
  esac
  "$python" tools/device-regression-support.py prepare | tee "$diagnostics/$phase-prepare.jsonl"
  "$python" tools/device-regression-support.py probe | tee "$diagnostics/$phase-preflight.jsonl"
  adb shell rm -rf /sdcard/mangossh-ci-diagnostics
  adb logcat -c
  suite_arguments=("${arguments[@]}")
  if [[ "$phase" != termlib ]]; then
    # Denying this runtime permission while instrumentation is running kills its
    # process. Install first and deny before the runner starts; Gradle's same-key
    # replacement preserves the denial. This script is restricted to disposable CI.
    adb install -r "app/build/outputs/apk/$phase/debug/app-$phase-debug.apk"
    adb shell pm revoke website.sung.mangossh android.permission.POST_NOTIFICATIONS
    adb shell pm set-permission-flags website.sung.mangossh android.permission.POST_NOTIFICATIONS user-set user-fixed
    # Sensor provisioning requires the separately enrolled, task-owned AVD.
    # Every regression selected for this ordinary CI test plan must execute.
    exclusions="$normal_exclusions"
    if [[ -n "$shard" ]]; then
      # Discover from the current installed test APK, without running test bodies.
      # Both shards discover the whole suite independently, including new classes.
      adb install -r "app/build/outputs/apk/androidTest/$phase/debug/app-$phase-debug-androidTest.apk"
      inventory="$diagnostics/$phase-inventory.jsonl"
      discovery_args=()
      for argument in "${arguments[@]}"; do
        entry="${argument#-Pandroid.testInstrumentationRunnerArguments.}"
        discovery_args+=(-e "${entry%%=*}" "${entry#*=}")
      done
      timeout 120s adb shell am instrument -w -r -e log true -e ciInventoryOnly true \
        -e newRunListenerMode true -e listener "$listener" -e notClass "$exclusions" \
        -e ciSessionReviewFixture true "${discovery_args[@]}" \
        website.sung.mangossh.test/androidx.test.runner.AndroidJUnitRunner > "$diagnostics/$phase-discovery.txt"
      adb pull /sdcard/mangossh-ci-diagnostics/run-events.jsonl "$inventory"
      adb shell rm -rf /sdcard/mangossh-ci-diagnostics
      selected="$("$python" tools/check-device-shards.py select "$inventory" tools/device-shard-1.txt)"
      if [[ "$shard" == 0 ]]; then
        exclusions+=",$selected"
      else
        suite_arguments+=("-Pandroid.testInstrumentationRunnerArguments.class=$selected")
      fi
    fi
    suite_arguments+=(
      "-Pandroid.testInstrumentationRunnerArguments.notClass=$exclusions"
      "-Pandroid.testInstrumentationRunnerArguments.listener=$listener"
      -Pandroid.testInstrumentationRunnerArguments.newRunListenerMode=true
      -Pandroid.testInstrumentationRunnerArguments.ciSessionReviewFixture=true
    )
  fi
  if ./gradlew --no-daemon "$task" "${suite_arguments[@]}"; then
    collect
  else
    gradle_status=1
    collect
  fi
  if [[ "$phase" != termlib ]]; then
    "$python" tools/check-device-completion.py "$diagnostics/$phase" \
      "app/build/outputs/androidTest-results/connected/debug/flavors/$phase" || gradle_status=1
    if [[ -n "$shard" && "$gradle_status" == 0 ]]; then
      mapfile -t journals < <(find "$diagnostics/$phase" -name run-events.jsonl -type f)
      [[ "${#journals[@]}" == 1 ]] || { echo "Expected exactly one execution journal" >&2; exit 1; }
      "$python" tools/check-device-shards.py record "$inventory" tools/device-shard-1.txt \
        "${journals[0]}" "$shard" "$PWD/build/device-shards/shard-$shard.json"
    fi
  fi
done
report_status=0
"$python" tools/check-regression-results.py "${results[@]}" || report_status=$?
if (( gradle_status != 0 )); then
  exit "$gradle_status"
fi
exit "$report_status"
