#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

APK="${1:?usage: ./tools/verify-tracelab.sh <path-to-apk> [evidence-dir] [artifacts.json]}"
OUT="${2:-./verify-tracelab-evidence}"
ARTIFACTS="${3:-}"
PKG=com.tracelab.app
BENCH=tracelab.workbench
PART=tracelab.part
TIMEOUT_S="${VERIFY_TIMEOUT_S:-60}"
COLD_RUNS=3

START_POSE="207.575,90.625,0"
TRIAL2_POSE="208.400,86.800,0"
TRIAL2_EXPORT=b15edc0f55b7
BASELINE_A_POSE="208.100,88.300,0"
ALL_PASS="FIT:pass,COPPER:pass,RULES:pass,LOOP:pass"
COLD_LAUNCH_BUDGET_MS=3000

mkdir -p "$OUT"
LOG="$OUT/verify-tracelab.log"
: > "$LOG"

say() { printf '%s\n' "$*" | tee -a "$LOG"; }
fail() {
    say "FAIL: $*"
    exit 1
}

command -v pico-cli >/dev/null || fail "pico-cli is not on PATH"
command -v node >/dev/null || fail "node is not on PATH (pico-cli requires it)"
[ -f "$APK" ] || fail "APK not found: $APK"

json_field() {
    node -e '
        let s = ""; process.stdin.on("data", d => s += d).on("end", () => {
            const start = s.indexOf("{");
            let v; try { v = JSON.parse(s.slice(start, s.lastIndexOf("}") + 1)); } catch (e) { process.stderr.write(`json_field: unparseable output: ${s.slice(0, 300)}\n`); process.exit(2); }
            for (const k of process.argv[1].split(".")) v = v == null ? undefined : v[k];
            process.stdout.write(v === undefined || v === null ? "" : String(v));
        });' "$1"
}

readback() {
    local raw status=0
    raw="$(pico-cli interact query --package "$PKG" --semantic-id "$BENCH" --format json 2>>"$LOG")" || status=$?
    if [ "$status" -ne 0 ]; then
        printf 'readback: pico-cli query exited %s: %s\n' "$status" "$raw" >>"$LOG"
        return 0
    fi
    printf '%s' "$raw" | node -e '
        let s = ""; process.stdin.on("data", d => s += d).on("end", () => {
            let q;
            try { q = JSON.parse(s.slice(s.indexOf("{"), s.lastIndexOf("}") + 1)); }
            catch (e) { process.stderr.write(`readback: unparseable query output: ${e.message}: ${s.slice(0, 300)}\n`); process.exit(3); }
            const node = (q.controls || []).concat(q.content || []).find(n => n.semanticId === process.argv[1]);
            process.stdout.write(node && node.value ? node.value : "");
        });' "$BENCH" 2>>"$LOG" || fail "query output could not be parsed (see $LOG)"
}

field() {
    printf '%s' "$1" | tr ';' '\n' | sed 's/^ //' | awk -F= -v k="$2" '$1 == k { sub(/^[^=]*=/, ""); print; exit }'
}

expect() {
    local step="$1"
    shift
    local deadline=$((SECONDS + TIMEOUT_S)) state="" missing=""
    while :; do
        state="$(readback)"
        missing=""
        for pair in "$@"; do
            local key="${pair%%=*}" want="${pair#*=}" got
            got="$(field "$state" "$key")"
            [ "$got" == "$want" ] || missing+=" $key: wanted '$want' got '$got';"
        done
        [ -z "$missing" ] && break
        if [ $SECONDS -ge $deadline ]; then
            say "  live read-back: $state"
            fail "$step —$missing"
        fi
        sleep 1
    done
    say "PASS: $step"
    say "  live read-back: $state"
}

act() {
    local key="$1" out status=0
    out="$(pico-cli interact act --package "$PKG" --semantic-id "$BENCH" --action "$key" --format json 2>&1)" || status=$?
    printf 'act %s exit=%s %s\n' "$key" "$status" "$out" >>"$LOG"
    [ "$status" -eq 0 ] || fail "action $key: pico-cli exited $status: $out"
    [ "$(printf '%s' "$out" | json_field performed)" == "true" ] || fail "action $key was not performed: $out"
}

move_part_by() {
    local dx_m="$1" dy_m="$2" query node action out
    query="$(pico-cli interact query --package "$PKG" --semantic-id "$PART" --include-hidden --format json 2>>"$LOG")"
    node="$(printf '%s' "$query" | json_field controls.0.node)"
    action="$(printf '%s' "$query" | node -e '
        let s = ""; process.stdin.on("data", d => s += d).on("end", () => {
            const q = JSON.parse(s.slice(s.indexOf("{"), s.lastIndexOf("}") + 1));
            const a = (q.controls[0].actions || []).find(a => a.key === "move");
            process.stdout.write(a ? String(a.id) : "");
        });')"
    [ -n "$node" ] && [ -n "$action" ] || fail "part move action is not published: $query"
    local status=0
    out="$(pico-cli interact perform --package "$PKG" --node "$node" --action-id "$action" --arguments "{\"translation\":[$dx_m,$dy_m,0]}" --format json 2>&1)" || status=$?
    printf 'perform move [%s,%s,0] exit=%s %s\n' "$dx_m" "$dy_m" "$status" "$out" >>"$LOG"
    [ "$status" -eq 0 ] || fail "part move: pico-cli exited $status: $out"
    [ "$(printf '%s' "$out" | json_field performed)" == "true" ] || fail "part move was not performed: $out"
}

shot() {
    pico-cli capture screenshot --spatial --size 1920x1080 --out "$OUT/$1.png" --replace >>"$LOG" 2>&1 || fail "screenshot $1 failed"
    say "  screenshot: $OUT/$1.png"
}

say "TRACELAB PICO replay · $(date -u +%Y-%m-%dT%H:%M:%SZ)"
say "pico-cli $(pico-cli --version 2>/dev/null | head -1)"
say "APK $(shasum -a 256 "$APK" | cut -d' ' -f1)"
status="$(pico-cli emulator status --format json 2>&1)"
[ "$(printf '%s' "$status" | json_field data.adbOnline)" == "true" ] || fail "no running PICO emulator with adb online"

baseline_pose() {
    [ -n "$ARTIFACTS" ] || return 0
    node -e '
        const a = require(process.argv[1]);
        const b = a.boards.find(b => b.id === process.argv[2]);
        const v = b.variants.find(v => v.variant === process.argv[3]);
        const p = v.baselinePose;
        process.stdout.write([p.x, p.y, p.rotation].map((n, i) => i < 2 ? n.toFixed(3) : n.toFixed(0)).join(","));
    ' "$(cd "$(dirname "$ARTIFACTS")" && pwd)/$(basename "$ARTIFACTS")" "$1" "$2"
}

pico-cli app install "$APK" --replace >>"$LOG" 2>&1 || fail "install failed"

cold=()
checks=()
for run in $(seq 1 "$COLD_RUNS"); do
    pico-cli app stop "$PKG" >>"$LOG" 2>&1 || true
    pico-cli shell "pm clear $PKG" >>"$LOG" 2>&1 || fail "could not clear app data"
    pico-cli app launch "$PKG" >>"$LOG" 2>&1 || fail "launch failed"
    expect "cold launch $run opens Board 1 on the planted clash, original copper and the heat map off" ready=true busy=false board=esp32-fc-rev2 thermal=off unedited=true rerouted=0 newSegments=0
    ms="$(field "$(readback)" readyMs)"
    [ -n "$ms" ] && [ "$ms" -le "$COLD_LAUNCH_BUDGET_MS" ] || fail "cold launch $run took ${ms:-?} ms (budget $COLD_LAUNCH_BUDGET_MS ms)"
    cold+=("$ms")
    checks+=("$(field "$(readback)" checksMs)")
    say "  cold launch $run to interactive: $ms ms; all four checks shown at ${checks[$((run - 1))]} ms"
done
printf '{"budgetMs": %s, "runsMs": [%s], "checksShownMs": [%s]}\n' "$COLD_LAUNCH_BUDGET_MS" "$(IFS=,; echo "${cold[*]}")" "$(IFS=,; echo "${checks[*]}")" > "$OUT/cold-launch.json"

expect "Board 1: the real Rev 2 board with C3 clashing Lid B's rib" \
    ready=true busy=false board=esp32-fc-rev2 lid=B ref=C3 "part=$START_POSE" fit=Clash nominalMm=-1.40 worstMm=-2.06 verdict=fail thermal=off unedited=true rerouted=0 newSegments=0
shot 01-board-1-clash

act try_live_repair
expect "Try live without the local relay stops cleanly and every check returns to the planted pose's result" \
    busy=false aiBusy=false verified=true "part=$START_POSE" "checks=FIT:fail,COPPER:pass,RULES:pass,LOOP:pass"
case "$(field "$(readback)" ai)" in "Live AI/"*"/stopped") ;; *) fail "offline Try live run state: $(field "$(readback)" ai)" ;; esac
case "$(field "$(readback)" aiStatus)" in *"local relay"*) say "PASS: the offline notice points at the optional relay" ;; *) fail "offline Try live status: $(field "$(readback)" aiStatus)" ;; esac
shot 01b-try-live-offline

act open_verification
act run_ray_probes
expect "PICO scene.rayCast agrees with the Kotlin BVH on all 12 lid probes" sheet=open probes=12/12
shot 02-verification-probes
act close_verification

act replay_trial_2
expect "recorded AI run reaches call 2, which lands exactly on the 0.45 mm limit and is rejected" \
    "ai=Recorded AI run/trial-2/2 calls/running" "aiGapsMm=none,0.450"
shot 03-ai-retry-call-2
expect "recorded AI run: rejected, retried with measured feedback, then accepted at 0.550 mm" \
    busy=false lid=B "ai=Recorded AI run/trial-2/3 calls/accepted" rejectThenAccept=true "aiGapsMm=none,0.450,0.550" aiSeconds=12.1 "part=$TRIAL2_POSE" "checks=$ALL_PASS" verdict=pass unedited=false rerouted=2 newSegments=8
shot 04-ai-accepted

act export_board
expect "export writes the repaired board with the same bytes KiCad checked and shows a receipt" busy=false "export=$TRIAL2_EXPORT" "exportFile=Android/data/$PKG/files/exports/flight_controller_rev2-tracelab-lid-b.kicad_pcb" exportError=
device_sha="$(pico-cli shell "sha256sum /sdcard/Android/data/$PKG/files/exports/flight_controller_rev2-tracelab-lid-b.kicad_pcb" 2>>"$LOG" | awk '{print $1}' | tail -1)"
[ "${device_sha:0:12}" == "$TRIAL2_EXPORT" ] || fail "exported file on the device hashes to '${device_sha}', not $TRIAL2_EXPORT"
say "PASS: the exported file on the device hashes to $device_sha"
shot 04b-export-receipt
act lid_a
expect "switching to Lid A re-checks the same pose under the other rib and drops the receipt" busy=false lid=A "part=$TRIAL2_POSE" export=
act lid_b
expect "back on Lid B the pose is re-verified before Export turns on" busy=false lid=B "part=$TRIAL2_POSE" verdict=pass exportReady=true export=

threads="$(field "$(readback)" threads)"
frame_t="$(printf '%s' "$threads" | sed -E 's/.*frame:([^,]*).*/\1/')"
input_t="$(printf '%s' "$threads" | sed -E 's/.*input:([^,]*).*/\1/')"
post_t="$(printf '%s' "$threads" | sed -E 's/.*post:([^,]*).*/\1/')"
[ -n "$frame_t" ] && [ "$frame_t" == "$input_t" ] && [ "$frame_t" == "$post_t" ] || fail "ECS frame, input and completion threads differ: $threads"
say "PASS: ECS frame callbacks, input commands and worker completions all run on '$frame_t'"

act explode_49
expect "at 49% the layers separate and the Checks card stays (no stackup leaders)" explode=0.49 stackup=hidden
shot 05a-explode-49
act explode_51
expect "at 51% the stackup card takes over the right column" explode=0.51 stackup=shown
shot 05b-explode-51
act explode_layers
expect "at 100% all four copper layers separate inside the stage" explode=1.00 stackup=shown
shot 05c-explode-100
move_from_start() {
    {
        act reset_part
        expect "$1: C3 back at the planted pose" busy=false "part=$START_POSE" "explode=$2"
        move_part_by 0.004 0
        expect "$1: moving C3 is re-verified" busy=false "explode=$2"
    } >&2
    field "$(readback)" part
}
after_exploded="$(move_from_start "exploded" 1.00)"
act collapse_layers
after_collapsed="$(move_from_start "collapsed" 0.00)"
[ "$after_exploded" == "$after_collapsed" ] || fail "the same semantic move from $START_POSE lands at $after_exploded exploded but $after_collapsed collapsed"
say "PASS: the same semantic move from $START_POSE lands at $after_collapsed in both views"
act reset_part
act explode_layers
act open_verification
expect "Verification while exploded hides the stackup leaders" sheet=open stackup=hidden explode=1.00
shot 05d-verification-exploded
act close_verification
act collapse_layers
expect "layers collapse back" explode=0.00 stackup=hidden

act thermal_on
expect "the heat map is one tap away and shows the example 1.5 A peak" thermal=on thermalPending=false loadA=1.5 peakRiseC=60.4
act load_low
expect "thermal field re-solves at 0.5 A and the peak matches that load" thermal=on thermalPending=false loadA=0.5 peakRiseC=36.7
shot 06-thermal-0-5a
act load_high
expect "thermal field shows the example 1.5 A peak rise" thermal=on thermalPending=false loadA=1.5 peakRiseC=60.4
shot 07-thermal-1-5a
act lid_a
act reset_part
expect "Lid A puts the same rib fault under C3" busy=false lid=A "part=$START_POSE" fit=Clash nominalMm=-1.20 worstMm=-1.86 verdict=fail
act nearest_clear_pose
expect "nearest clear pose baseline matches the headless run" busy=false lid=A "part=$BASELINE_A_POSE" verdict=pass
move_part_by 0 -0.024
expect "moving C3 3 mm south through the semantic move action brings the clash back" busy=false lid=A fit=Clash verdict=fail
shot 08-moved-back-into-rib

for board in 2 3; do
    case $board in
        2) id=pico-ice ;;
        3) id=ws2812-controller ;;
    esac
    act "board_$board"
    expect "Board $board ($id) loads with its planted part clashing the lid and its original copper" ready=true busy=false "board=$id" boardIndex=$board fit=Clash verdict=fail unedited=true rerouted=0 newSegments=0
    act thermal_off
    shot "$(printf '%02d' $((board * 2 + 5)))-board-$board-clash"
    act reset_metrics
    act nearest_clear_pose
    want="$(baseline_pose "$id" A)"
    expect "Board $board nearest clear repair passes all four checks" busy=false searching=false "board=$id" "checks=$ALL_PASS" verdict=pass ${want:+"part=$want"}
    state="$(readback)"
    long="$(field "$state" longFrames)"
    worst="$(field "$state" maxFrameMs)"
    say "  Board $board search: $(field "$state" message); longest frame ${worst} ms, frames over 100 ms: ${long}"
    printf '{"board": "%s", "message": "%s", "maxFrameMs": %s, "longFrames": %s}\n' "$id" "$(field "$state" message)" "${worst:-null}" "${long:-null}" > "$OUT/nearest-clear-board-$board.json"
    [ "${long:-1}" -eq 0 ] || fail "Board $board nearest clear stalled the frame loop: $long frames over 100 ms, longest $worst ms"
    say "PASS: Board $board nearest clear ran off the frame thread with no frame over 100 ms"
    shot "$(printf '%02d' $((board * 2 + 6)))-board-$board-repaired"
done

act explode_layers
expect "Board 3 explodes into its two copper layers" explode=1.00 stackup=shown
shot 13-board-3-exploded
act board_1
expect "back on Board 1 while exploded, the stackup belongs to Board 1" busy=false board=esp32-fc-rev2 lid=B fit=Clash stackup=shown explode=1.00
shot 14-board-1-back-exploded
act collapse_layers

mem() { pico-cli shell "dumpsys meminfo $PKG" 2>>"$LOG" | awk '/TOTAL PSS|TOTAL:/ { print $3; exit }'; }
pico-cli shell "logcat -c" >>"$LOG" 2>&1 || true
mem_before="$(mem)"
scene_before="$(field "$(readback)" scene)"
for round in 1 2 3 4 5; do
    act replay_trial_2
    expect "stress $round: Trial 2 accepted" busy=false board=esp32-fc-rev2 "ai=Recorded AI run/trial-2/3 calls/accepted"
    act reset_part
    act board_2
    expect "stress $round: Board 2" busy=false board=pico-ice
    act board_3
    expect "stress $round: Board 3" busy=false board=ws2812-controller
    act nearest_clear_pose
    expect "stress $round: Board 3 repaired" busy=false verdict=pass
    act explode_layers
    act thermal_off
    act thermal_on
    act collapse_layers
    act board_1
    expect "stress $round: back on Board 1" busy=false board=esp32-fc-rev2 thermalPending=false
done
mem_after="$(mem)"
scene_after="$(field "$(readback)" scene)"
crashes="$(pico-cli shell "logcat -d -b crash,main" 2>>"$LOG" | grep -E "FATAL EXCEPTION|SIGSEGV|SIGABRT|Entity nullptr|native crash" || true)"
[ -z "$crashes" ] || fail "native or fatal errors during the stress loop: $crashes"
say "PASS: 5 repair/reset/board-switch/explode/heat rounds with no fatal or native errors"
say "  memory PSS before ${mem_before:-?} kB, after ${mem_after:-?} kB; scene before [$scene_before] after [$scene_after]"
printf '{"rounds": 5, "pssBeforeKb": "%s", "pssAfterKb": "%s", "sceneBefore": "%s", "sceneAfter": "%s"}\n' "$mem_before" "$mem_after" "$scene_before" "$scene_after" > "$OUT/stress.json"

say "ALL CHECKS PASSED"
