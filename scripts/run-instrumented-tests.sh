#!/usr/bin/env bash
# Builds, installs and runs the instrumented suite against whatever device or emulator adb sees.
#
# Two things this does that `./gradlew :app:connectedDebugAndroidTest` does not:
#
# 1. It does not uninstall the app when it finishes. connectedDebugAndroidTest does, taking the
#    imported playlist, the EPG snapshot and the icon cache with it - which is destructive on a
#    phone carrying real data, and is why docs/RELEASING.md tells a human to use this route.
#
# 2. It goes through `am instrument` rather than Gradle's test runner, which sidesteps the
#    "Failed to receive the UTP test results" failure that makes connectedDebugAndroidTest report
#    FAILURE on this project while the device's own logcat shows the suite passing.
#
# The one trap it has to handle: `am instrument` exits 0 whether the tests passed or failed. A CI
# step that just runs it is green no matter what happens, which is worse than not running it at
# all. So the output is inspected, and the run is only a pass if the runner actually printed
# "OK (n tests)".
#
# The software decoder module's suite runs the same way, as `decoder`. Its connectedDebugAndroidTest
# installs through ddmlib's streamed session. On the hosted API 24 emulator its tests started within
# 16 s of the build, or the install failed after about four minutes: in 7 of 98 CI runs from
# 2026-12-08 to 2026-12-16, and in one of them again when repeated. Here it gets the app's bounded
# install and non-streaming retry.
#
# Usage: scripts/run-instrumented-tests.sh [app|decoder] (from the repo root, with a device attached;
# app, the default, is the app's suite)

set -euo pipefail
# Phase lines go to the job log on their own descriptor, so they still show when a call's output
# is redirected - the failure diagnostics write theirs to files, which hid whether they timed out.
exec 3>&2

suite=${1:-app}
case "$suite" in
    app)
        PACKAGE="app.zorik.player.debug"
        TEST_PACKAGE="$PACKAGE.test"
        APP_APK="app/build/outputs/apk/debug/app-universal-debug.apk"
        TEST_APK="app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
        build_tasks=(:app:assembleDebug :app:assembleDebugAndroidTest)
        report_dir="app/build/reports/instrumented"
        ;;
    decoder)
        # A library's test APK instruments itself: there is no app package to install or stop.
        PACKAGE=""
        TEST_PACKAGE="androidx.media3.decoder.ffmpeg.test"
        APP_APK=""
        TEST_APK="ffmpegdecoder/build/outputs/apk/androidTest/debug/ffmpegdecoder-debug-androidTest.apk"
        build_tasks=(:ffmpegdecoder:assembleDebugAndroidTest)
        report_dir="ffmpegdecoder/build/reports/instrumented"
        ;;
    *)
        printf "run-instrumented-tests: unknown suite '%s' (expected app or decoder)\n" "$suite" >&2
        exit 2
        ;;
esac
RUNNER="$TEST_PACKAGE/androidx.test.runner.AndroidJUnitRunner"

mkdir -p "$report_dir"
setup_log="$report_dir/setup.txt"
: > "$setup_log"
# This directory is generated test output, not application data. A failed setup must not upload
# the previous invocation's passing summary or crash buffer as evidence for the current run.
: > "$report_dir/runner.txt"
rm -f -- "$report_dir/crash-logcat.txt" "$report_dir/process-death-logcat.txt" \
    "$report_dir/install-logcat.txt"
device_is_emulator=0
adb_timeout_seconds=${INSTRUMENTED_ADB_TIMEOUT_SECONDS:-30}
install_timeout_seconds=${INSTRUMENTED_INSTALL_TIMEOUT_SECONDS:-180}
runner_timeout_seconds=${INSTRUMENTED_RUNNER_TIMEOUT_SECONDS:-900}
for command_timeout in "$adb_timeout_seconds" "$install_timeout_seconds" "$runner_timeout_seconds"; do
    if ! [[ "$command_timeout" =~ ^[1-9][0-9]{0,3}$ ]] || [ "$command_timeout" -gt 3600 ]; then
        echo "run-instrumented-tests: timeouts must be integer seconds between 1 and 3600" >&2
        exit 1
    fi
done
if ! command -v timeout >/dev/null 2>&1; then
    echo "run-instrumented-tests: GNU timeout is required to bound device commands" >&2
    exit 1
fi

# Record phase names, not command arguments or device content. Even a hung install must leave
# evidence before the CI step's outer deadline. bash also permits the exported mock adb used by
# the contract tests; timeout terminates its process group if the transport stops responding.
run_adb() {
    local timeout_seconds=$1 phase=$2 command_status=0
    shift 2
    printf 'run-instrumented-tests: %s\n' "$phase" | tee -a "$setup_log" >&3
    timeout --kill-after=5s "${timeout_seconds}s" bash -c 'adb "$@"' -- "$@" 3>&- || command_status=$?
    if [ "$command_status" -ne 0 ]; then
        printf 'run-instrumented-tests: %s failed with status %s\n' "$phase" "$command_status" \
            | tee -a "$setup_log" >&3
    fi
    return "$command_status"
}

# Install the failure handler before setup, not only after installation. A physical handset's
# crash buffer may contain unrelated private data, so only a positively identified emulator is
# eligible. Failure to capture diagnostics never replaces the original command's exit status.
capture_failed_emulator_crash() {
    local exit_status=$?
    if [ "$exit_status" -ne 0 ] && [ "$device_is_emulator" = "1" ]; then
        run_adb "$adb_timeout_seconds" "emulator memory after failure" -s "$DEVICE_SERIAL" \
            shell head -n 3 /proc/meminfo || true
        run_adb "$adb_timeout_seconds" "emulator crash diagnostics" -s "$DEVICE_SERIAL" logcat -b crash -d -v threadtime \
            > "$report_dir/crash-logcat.txt" 2>&1 || true
        # "Process crashed" with an empty crash buffer means the process was killed rather than
        # threw: low-memory killer, an ANR, or a native signal. Keep only those system lines (API 30
        # did this twice inside backup tests with nothing else to go on).
        run_adb "$adb_timeout_seconds" "emulator process-death diagnostics" -s "$DEVICE_SERIAL" \
            logcat -b events -b main -b system -d -v threadtime 2>/dev/null \
            | grep -E 'am_kill|am_proc_died|am_anr|lowmemorykiller|lmkd|ANR in|Fatal signal|Low on memory|has died' \
            > "$report_dir/process-death-logcat.txt" 2>&1 || true
    fi
    return "$exit_status"
}
trap capture_failed_emulator_crash EXIT

# Process substitutions do not propagate adb's exit status to mapfile. Keep discovery failure
# distinct from a successful discovery that found no authorized device.
device_inventory=$(run_adb "$adb_timeout_seconds" "device discovery" devices)
mapfile -t authorized_devices < <(printf '%s\n' "$device_inventory" | awk 'NR > 1 && $2 == "device" { print $1 }')
if [ "${#authorized_devices[@]}" -eq 0 ]; then
    echo "run-instrumented-tests: no authorized device or emulator attached" >&2
    exit 1
fi
if [ -n "${ADB_SERIAL:-}" ]; then
    if ! printf '%s\n' "${authorized_devices[@]}" | grep -Fxq "$ADB_SERIAL"; then
        printf 'run-instrumented-tests: ADB_SERIAL is not an authorized device: %s\n' \
            "$ADB_SERIAL" >&2
        printf 'run-instrumented-tests: authorized devices: %s\n' \
            "${authorized_devices[*]}" >&2
        exit 1
    fi
    DEVICE_SERIAL="$ADB_SERIAL"
elif [ "${#authorized_devices[@]}" -gt 1 ]; then
    printf 'run-instrumented-tests: expected one authorized device, found: %s\n' \
        "${authorized_devices[*]}" >&2
    echo "run-instrumented-tests: set ADB_SERIAL to choose one" >&2
    exit 1
else
    DEVICE_SERIAL="${authorized_devices[0]}"
fi

# Fixtures replace saved sources. Never run them against real phone data by default.
# The Windows helper moves files/preferences aside and restores them even on failure.
device_is_emulator=$(run_adb "$adb_timeout_seconds" "device type check" -s "$DEVICE_SERIAL" shell getprop ro.kernel.qemu | tr -d '\r')
if [ "$device_is_emulator" != "1" ] && [ "${ALLOW_DEVICE_DATA_REPLACEMENT:-0}" != "1" ]; then
    echo "Physical-device fixtures replace playlists. Use scripts/run-preserved-device-tests.ps1." >&2
    echo "Only for a disposable test device: explicitly set ALLOW_DEVICE_DATA_REPLACEMENT=1." >&2
    exit 1
fi

./gradlew "${build_tasks[@]}" --stacktrace

# The debug variant is split per ABI (see the splits block in app/build.gradle.kts), so there is no
# plain app-debug.apk - the universal one is the only build that fits any device.
# On the hosted API 24 emulator an install either finishes within half a minute or not at all: of
# 104 CI installs from 2026-12-08 to 2026-12-15, 94 took 27 s or less and the other 10 were still
# hanging when cut off at 420 s. Repeating the same streamed install got through only half of them.
# On an emulator only, a timed-out install is retried twice by pushing the APK first and installing
# it from the device (--no-streaming), a different transfer path, and the package manager's log is
# kept for the report. On a phone a hang is reported, not repeated.
capture_install_diagnostics() {
    {
        printf '== %s\n' "$1"
        run_adb "$adb_timeout_seconds" "$1 package manager diagnostics" -s "$DEVICE_SERIAL" \
            logcat -d -v threadtime -s PackageManager:V PackageInstaller:V installd:V dex2oat:V 2>&1
    } >> "$report_dir/install-logcat.txt" || true
}
install_apk() {
    local phase=$1 apk=$2 install_status=0 retry
    run_adb "$install_timeout_seconds" "$phase" -s "$DEVICE_SERIAL" install -r "$apk" || install_status=$?
    if [ "$install_status" -ne 124 ] || [ "$device_is_emulator" != "1" ]; then
        return "$install_status"
    fi
    capture_install_diagnostics "$phase"
    for retry in 1 2; do
        run_adb "$adb_timeout_seconds" "$phase device wait" -s "$DEVICE_SERIAL" wait-for-device || true
        install_status=0
        run_adb "$install_timeout_seconds" "$phase retry $retry without streaming" -s "$DEVICE_SERIAL" \
            install --no-streaming -r "$apk" || install_status=$?
        [ "$install_status" -eq 124 ] || return "$install_status"
        capture_install_diagnostics "$phase retry $retry"
    done
    return "$install_status"
}
if [ -n "$APP_APK" ]; then
    install_apk "app installation" "$APP_APK"
fi
install_apk "test installation" "$TEST_APK"

# A locked or sleeping OEM handset can keep MainActivity resumed while hiding its window. That
# makes Compose tests time out without telling us anything about the app. Wake the display and
# dismiss only a non-secure keyguard; a secure lock is left untouched and the runner will report
# the actionable timeout instead of changing the user's lock settings. Stop both packages so a
# previous failed runner cannot leave a hidden Activity window behind.
run_adb "$adb_timeout_seconds" "display wake" -s "$DEVICE_SERIAL" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
run_adb "$adb_timeout_seconds" "non-secure keyguard dismissal" -s "$DEVICE_SERIAL" shell wm dismiss-keyguard >/dev/null 2>&1 || true
# The first time an app hides the system bars, Android shows its own "Viewing full screen" hint
# (ImmersiveModeConfirmation) and gives it window focus. Compose clicks still land, but a key-
# injected Back goes to the hint instead of the app, so the first immersive test on a fresh emulator
# failed while every later one passed. Mark the hint as seen - on emulators only: on a personal
# phone this is the owner's setting and is left alone.
if [ "$device_is_emulator" = "1" ]; then
  run_adb "$adb_timeout_seconds" "immersive hint suppression" -s "$DEVICE_SERIAL" shell settings put secure immersive_mode_confirmations confirmed >/dev/null 2>&1 || true
fi
if [ -n "$PACKAGE" ]; then
  run_adb "$adb_timeout_seconds" "app stop" -s "$DEVICE_SERIAL" shell am force-stop "$PACKAGE" >/dev/null 2>&1 || true
fi
run_adb "$adb_timeout_seconds" "test package stop" -s "$DEVICE_SERIAL" shell am force-stop "$TEST_PACKAGE" >/dev/null 2>&1 || true

# Some hosted API 24 boots crash Google Messages about ten seconds after boot_completed, and Android 7
# then shows its "has stopped" dialog, which keeps window focus until the system closes it five
# minutes later. Compose tests carry on regardless, but Espresso waits for a focused app window: from
# the suite's first Espresso call (closeSoftKeyboard in PlayerLifecycleInstrumentedTest) 4 to 17
# tests in a row failed with RootViewWithoutFocusException, in each of the four such CI runs from
# 2026-12-09 to 2026-12-14. Close a crash or "isn't responding" dialog that has focus the way the
# system closes its own dialogs. Emulators only: on a phone that dialog is the owner's to read.
close_focused_system_error_dialog() {
    local attempt focus
    for attempt in 1 2 3 4; do
        # sed, not grep -m 1: reading to the end keeps an early exit from failing the pipeline.
        focus=$(run_adb "$adb_timeout_seconds" "focused window check" -s "$DEVICE_SERIAL" \
            shell dumpsys window windows | tr -d '\r' | sed -n 's/.*\(mCurrentFocus=.*\)/\1/p') || return 0
        focus=${focus%%$'\n'*}
        case "$focus" in
            *"Application Error: "* | *"Application Not Responding: "*) ;;
            *) return 0 ;;
        esac
        if [ "$attempt" -eq 4 ]; then
            printf 'run-instrumented-tests: a system dialog still has window focus: %s\n' \
                "${focus#mCurrentFocus=}" | tee -a "$setup_log" >&3
            return 0
        fi
        printf 'run-instrumented-tests: closing a system dialog that has window focus: %s\n' \
            "${focus#mCurrentFocus=}" | tee -a "$setup_log" >&3
        run_adb "$adb_timeout_seconds" "system dialog dismissal" -s "$DEVICE_SERIAL" \
            shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
        sleep 1
    done
}
if [ "$device_is_emulator" = "1" ]; then
  close_focused_system_error_dialog
fi

# A guest short of memory stalls installs and whole suites without any test failing, so an
# emulator run logs what it had to work with. Emulators only, like the other diagnostics.
if [ "$device_is_emulator" = "1" ]; then
  run_adb "$adb_timeout_seconds" "emulator memory" -s "$DEVICE_SERIAL" shell head -n 3 /proc/meminfo || true
fi

echo "Running $RUNNER"
# Stream progress to CI and disk instead of retaining everything in a command substitution.
# If the emulator hangs or the job is cancelled, the completed tests remain diagnosable.
set +e
# Raw status includes each method's start/end, not just class-level dots. If a method hangs,
# the partial report identifies it without requiring unrelated device/private log buffers.
run_adb "$runner_timeout_seconds" "instrumentation" -s "$DEVICE_SERIAL" shell am instrument -w -r "$RUNNER" 2>&1 | tee "$report_dir/runner.txt"
runner_statuses=("${PIPESTATUS[@]}")
set -e
if [ "${runner_statuses[0]}" -ne 0 ]; then
    echo "run-instrumented-tests: adb runner command failed with status ${runner_statuses[0]}" >&2
    exit "${runner_statuses[0]}"
fi
if [ "${runner_statuses[1]}" -ne 0 ]; then
    echo "run-instrumented-tests: failed to persist the instrumentation report" >&2
    exit "${runner_statuses[1]}"
fi

if grep -q "FAILURES!!!" "$report_dir/runner.txt"; then
    echo "run-instrumented-tests: the suite reported failures" >&2
    exit 1
fi

if ! grep -Eq "OK \([0-9]+ tests?\)" "$report_dir/runner.txt"; then
    echo "run-instrumented-tests: the runner never reported a passing result - treating as failure" >&2
    exit 1
fi

echo "run-instrumented-tests: OK"
