#!/usr/bin/env bash
# Destructive-output contract tests with mocked adb; no Android device is contacted.
set -euo pipefail
repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
mkdir -p "$repo_root/build"
fixture_dir=$(mktemp -d "$repo_root/build/instrumented-runner-test.XXXXXX")
cp "$repo_root/scripts/run-instrumented-tests.sh" "$fixture_dir/runner.sh"
cp "$repo_root/scripts/tests/fixtures/instrumented-gradlew-stub.sh" "$fixture_dir/gradlew"
chmod +x "$fixture_dir/gradlew"

adb() {
    printf '%s\n' "$*" >> mock-adb.txt
    if [ "${1:-}" = devices ]; then
        if [ "${MOCK_HANG_PHASE:-}" = discovery ]; then sleep 30; fi
        if [ "${MOCK_DEVICES_EXIT:-0}" -ne 0 ]; then return "$MOCK_DEVICES_EXIT"; fi
        printf 'List of devices attached\nemulator-5554\tdevice\n'
        return 0
    fi
    if [ "${1:-}" = -s ]; then shift 2; fi
    case "${1:-} ${2:-} ${3:-}" in
        'shell getprop ro.kernel.qemu') printf '%s\n' "$MOCK_QEMU" ;;
        'shell am instrument')
            if [[ " $* " != *" -w -r "* ]]; then
                printf 'Raw per-method progress is required\n' >&2
                return 19
            fi
            printf '%s\n' "$*" >> mock-instruments.txt
            printf '%s\n' "$MOCK_RUNNER_OUTPUT"
            if [ "${MOCK_HANG_PHASE:-}" = runner ]; then sleep 30; fi
            return "$MOCK_RUNNER_EXIT"
            ;;
        'logcat -b crash') printf 'synthetic platform crash evidence\n' ;;
        'shell dumpsys window')
            # Old devices end shell lines with CR LF. A dismissal (below) puts the launcher back.
            local focus=${MOCK_FOCUS:-com.android.launcher3/com.android.launcher3.Launcher}
            if [ -e mock-dialog-closed ]; then focus=com.android.launcher3/com.android.launcher3.Launcher; fi
            printf 'WINDOW MANAGER WINDOWS\r\n  mCurrentFocus=Window{4c4858 u0 %s}\r\n  mFocusedApp=null\r\n' "$focus"
            ;;
        'shell am broadcast')
            printf '%s\n' "$*" >> mock-broadcasts.txt
            if [ "${MOCK_DIALOG_STAYS:-0}" != 1 ]; then touch mock-dialog-closed; fi
            ;;
        *)
            if [ "${1:-}" = install ]; then
                printf '%s\n' "$*" >> mock-installs.txt
                if [ "${MOCK_HANG_PHASE:-}" = install ]; then sleep 30; fi
                if [ "${MOCK_HANG_PHASE:-}" = streamed_install ] && [ "${2:-}" != --no-streaming ]; then sleep 30; fi
            fi
            return 0
            ;;
    esac
}
export -f adb
export MOCK_QEMU MOCK_RUNNER_OUTPUT MOCK_RUNNER_EXIT
export MOCK_HANG_PHASE='' MOCK_DEVICES_EXIT=0 MOCK_FOCUS='' MOCK_DIALOG_STAYS=0
export INSTRUMENTED_ADB_TIMEOUT_SECONDS=1 INSTRUMENTED_INSTALL_TIMEOUT_SECONDS=1
export INSTRUMENTED_RUNNER_TIMEOUT_SECONDS=1
unset ADB_SERIAL
export ALLOW_DEVICE_DATA_REPLACEMENT=1
# The suite argument for the runner (empty: its default, the app) and where that suite reports.
SUITE='' REPORTS=app/build/reports/instrumented

assert_case() {
    local name=$1 expected_status=$2 expected_crash=$3
    local case_dir="$fixture_dir/$name"
    local reports="$case_dir/$REPORTS"
    mkdir -p "$case_dir"
    cp "$fixture_dir/runner.sh" "$fixture_dir/gradlew" "$case_dir/"
    if [ "${4:-}" = stale ]; then
        mkdir -p "$reports"
        printf 'OK (9999 tests)\n' > "$reports/runner.txt"
        printf 'synthetic evidence from a previous run\n' > "$reports/crash-logcat.txt"
    fi
    local actual_status=0
    (cd "$case_dir" && timeout --kill-after=1s 8s bash runner.sh ${SUITE:+"$SUITE"}) > "$case_dir/test-output.txt" 2>&1 ||
        actual_status=$?
    if [ "$actual_status" -ne "$expected_status" ]; then
        printf '%s: expected status %s, got %s\n' "$name" "$expected_status" "$actual_status" >&2
        exit 1
    fi
    local crash_path="$reports/crash-logcat.txt"
    if [ "$expected_crash" = yes ]; then
        grep -Fxq 'synthetic platform crash evidence' "$crash_path"
    elif [ -e "$crash_path" ]; then
        printf '%s: must not capture a passing run or physical-device crash buffer\n' "$name" >&2
        exit 1
    fi
}

MOCK_QEMU=1 MOCK_RUNNER_EXIT=0 MOCK_RUNNER_OUTPUT='OK (142 tests)'
assert_case pass 0 no
grep -Fq 'run-instrumented-tests: emulator memory' "$fixture_dir/pass/test-output.txt"
MOCK_RUNNER_OUTPUT=$'INSTRUMENTATION_STATUS: test=syntheticMethod\nINSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_RESULT: stream=\nOK (1 test)'
assert_case raw_summary 0 no
MOCK_RUNNER_OUTPUT='INSTRUMENTATION_RESULT: shortMsg=Process crashed.'
assert_case crashed 1 yes
MOCK_RUNNER_OUTPUT=$'FAILURES!!!\nOK (142 tests)'
assert_case failures_even_with_ok 1 yes
MOCK_RUNNER_OUTPUT='transport disconnected' MOCK_RUNNER_EXIT=17
assert_case transport_failure 17 yes
MOCK_QEMU=0 MOCK_RUNNER_EXIT=0 MOCK_RUNNER_OUTPUT='Process crashed.'
MOCK_FOCUS='Application Error: com.example.owner.app'
assert_case physical_privacy 1 no
if grep -Fq 'emulator memory' "$fixture_dir/physical_privacy/test-output.txt"; then
    echo 'A physical device must not be asked for its memory' >&2
    exit 1
fi
# A dialog on the owner's phone is theirs to read; the runner neither looks for it nor closes it.
if grep -Fq 'focused window check' "$fixture_dir/physical_privacy/test-output.txt" ||
    [ -e "$fixture_dir/physical_privacy/mock-broadcasts.txt" ]; then
    echo 'A physical device must not have its dialogs inspected or closed' >&2
    exit 1
fi
MOCK_QEMU=1 MOCK_RUNNER_OUTPUT='OK (142 tests)' MOCK_FOCUS='Application Error: com.google.android.apps.messaging'
assert_case boot_crash_dialog 0 no
grep -Fq 'closing a system dialog that has window focus: Window{4c4858 u0 Application Error: com.google.android.apps.messaging}' \
    "$fixture_dir/boot_crash_dialog/test-output.txt"
[ "$(cat "$fixture_dir/boot_crash_dialog/mock-broadcasts.txt")" = \
    'shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS' ]
MOCK_FOCUS='Application Not Responding: com.android.systemui' MOCK_DIALOG_STAYS=1
assert_case stubborn_anr_dialog 0 no
grep -Fq 'a system dialog still has window focus: Window{4c4858 u0 Application Not Responding: com.android.systemui}' \
    "$fixture_dir/stubborn_anr_dialog/test-output.txt"
[ "$(wc -l < "$fixture_dir/stubborn_anr_dialog/mock-broadcasts.txt")" -eq 3 ]
MOCK_FOCUS='' MOCK_DIALOG_STAYS=0
assert_case no_dialog 0 no
if [ -e "$fixture_dir/no_dialog/mock-broadcasts.txt" ]; then
    echo 'An app window with focus must not be disturbed' >&2
    exit 1
fi
MOCK_HANG_PHASE=streamed_install
assert_case streamed_install_hang 0 no
setup="$fixture_dir/streamed_install_hang/app/build/reports/instrumented/setup.txt"
grep -Fxq 'run-instrumented-tests: app installation failed with status 124' "$setup"
grep -Fxq 'run-instrumented-tests: app installation retry 1 without streaming' "$setup"
grep -Fq '== app installation' "$fixture_dir/streamed_install_hang/app/build/reports/instrumented/install-logcat.txt"
grep -Fxq 'install --no-streaming -r app/build/outputs/apk/debug/app-universal-debug.apk' \
    "$fixture_dir/streamed_install_hang/mock-installs.txt"
MOCK_HANG_PHASE=install
assert_case hanging_install 124 yes
grep -Fq 'app installation failed with status 124' "$fixture_dir/hanging_install/app/build/reports/instrumented/setup.txt"
grep -Fxq 'run-instrumented-tests: app installation retry 2 without streaming failed with status 124' \
    "$fixture_dir/hanging_install/app/build/reports/instrumented/setup.txt"
if grep -Fq 'test installation' "$fixture_dir/hanging_install/app/build/reports/instrumented/setup.txt"; then
    echo 'A hung app installation must stop the run before the test APK' >&2
    exit 1
fi
MOCK_QEMU=0
assert_case physical_hanging_install 124 no
if grep -Fq 'retry' "$fixture_dir/physical_hanging_install/app/build/reports/instrumented/setup.txt" ||
    [ -e "$fixture_dir/physical_hanging_install/app/build/reports/instrumented/install-logcat.txt" ]; then
    echo 'A hang on a phone is reported, not repeated or logged from the device' >&2
    exit 1
fi
MOCK_QEMU=1
MOCK_HANG_PHASE=runner MOCK_RUNNER_OUTPUT='INSTRUMENTATION_STATUS: test=unfinishedSyntheticMethod'
assert_case hanging_runner 124 yes
grep -Fq 'unfinishedSyntheticMethod' "$fixture_dir/hanging_runner/app/build/reports/instrumented/runner.txt"
# The failure diagnostics write to files, but whether each one ran must still reach the job log.
grep -Fq 'run-instrumented-tests: emulator memory after failure' "$fixture_dir/hanging_runner/test-output.txt"
grep -Fq 'run-instrumented-tests: emulator crash diagnostics' "$fixture_dir/hanging_runner/test-output.txt"
MOCK_HANG_PHASE=discovery
assert_case hanging_discovery 124 no
grep -Fq 'device discovery failed with status 124' "$fixture_dir/hanging_discovery/app/build/reports/instrumented/setup.txt"
MOCK_HANG_PHASE='' MOCK_DEVICES_EXIT=18
assert_case discovery_transport_failure 18 no
grep -Fq 'device discovery failed with status 18' "$fixture_dir/discovery_transport_failure/app/build/reports/instrumented/setup.txt"
MOCK_DEVICES_EXIT=0 MOCK_RUNNER_OUTPUT='OK (1 test)'
assert_case stale_pass 0 no stale
MOCK_HANG_PHASE=install
assert_case stale_install 124 yes stale
if [ -s "$fixture_dir/stale_install/app/build/reports/instrumented/runner.txt" ]; then
    echo 'A failed setup must not retain a previous passing runner report' >&2
    exit 1
fi

# The decoder module's suite: one self-instrumenting test APK, installed the same bounded way. Gradle's
# connectedDebugAndroidTest streams its install through ddmlib, which hung on the API 24 emulator.
SUITE=decoder REPORTS=ffmpegdecoder/build/reports/instrumented
MOCK_HANG_PHASE='' MOCK_RUNNER_OUTPUT='OK (15 tests)'
assert_case decoder_pass 0 no
decoder_apk=ffmpegdecoder/build/outputs/apk/androidTest/debug/ffmpegdecoder-debug-androidTest.apk
[ "$(cat "$fixture_dir/decoder_pass/mock-gradle.txt")" = ':ffmpegdecoder:assembleDebugAndroidTest --stacktrace' ]
[ "$(cat "$fixture_dir/decoder_pass/mock-installs.txt")" = "install -r $decoder_apk" ]
grep -Fq ' androidx.media3.decoder.ffmpeg.test/androidx.test.runner.AndroidJUnitRunner' \
    "$fixture_dir/decoder_pass/mock-instruments.txt"
grep -Fxq 'OK (15 tests)' "$fixture_dir/decoder_pass/$REPORTS/runner.txt"
if grep -Fq 'app.zorik.player' "$fixture_dir/decoder_pass/mock-adb.txt" ||
    [ -e "$fixture_dir/decoder_pass/app/build/reports" ]; then
    echo "The decoder suite must neither touch the app's packages nor write the app's reports" >&2
    exit 1
fi
MOCK_HANG_PHASE=streamed_install
assert_case decoder_streamed_install_hang 0 no
grep -Fxq 'run-instrumented-tests: test installation retry 1 without streaming' \
    "$fixture_dir/decoder_streamed_install_hang/$REPORTS/setup.txt"
grep -Fxq "install --no-streaming -r $decoder_apk" "$fixture_dir/decoder_streamed_install_hang/mock-installs.txt"
MOCK_HANG_PHASE='' MOCK_RUNNER_OUTPUT=$'FAILURES!!!\nTests run: 15,  Failures: 1'
assert_case decoder_failures 1 yes
SUITE=player
assert_case unknown_suite 2 no
grep -Fq "unknown suite 'player'" "$fixture_dir/unknown_suite/test-output.txt"
if [ -e "$fixture_dir/unknown_suite/mock-gradle.txt" ] || [ -e "$fixture_dir/unknown_suite/mock-adb.txt" ]; then
    echo 'An unknown suite must stop before building or contacting a device' >&2
    exit 1
fi
printf 'Instrumented runner contract: 21 cases passed\n'
