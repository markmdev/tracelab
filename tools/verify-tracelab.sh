#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

APK="${1:?usage: ./tools/verify-tracelab.sh <path-to-apk> [evidence-dir]}"
OUT="${2:-./verify-tracelab-evidence}"
PKG=com.tracelab.app
BENCH=tracelab.workbench
C3=tracelab.c3
TIMEOUT_S="${VERIFY_TIMEOUT_S:-40}"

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
            let v; try { v = JSON.parse(s.slice(start, s.lastIndexOf("}") + 1)); } catch (e) { process.exit(2); }
            for (const k of process.argv[1].split(".")) v = v == null ? undefined : v[k];
            process.stdout.write(v === undefined || v === null ? "" : String(v));
        });' "$1"
}

readback() {
    { pico-cli interact query --package "$PKG" --semantic-id "$BENCH" --format json 2>>"$LOG" || true; } | node -e '
        let s = ""; process.stdin.on("data", d => s += d).on("end", () => {
            try {
                const q = JSON.parse(s.slice(s.indexOf("{"), s.lastIndexOf("}") + 1));
                const node = (q.controls || []).concat(q.content || []).find(n => n.semanticId === process.argv[1]);
                process.stdout.write(node && node.value ? node.value : "");
            } catch (e) { process.stdout.write(""); }
        });' "$BENCH"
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
    local key="$1" out
    out="$(pico-cli interact act --package "$PKG" --semantic-id "$BENCH" --action "$key" --format json 2>&1 || true)"
    printf 'act %s %s\n' "$key" "$out" >>"$LOG"
    [ "$(printf '%s' "$out" | json_field performed)" == "true" ] || fail "action $key was not performed: $out"
}

move_c3_by() {
    local dx_m="$1" dy_m="$2" query node action out
    query="$(pico-cli interact query --package "$PKG" --semantic-id "$C3" --include-hidden --format json 2>>"$LOG")"
    node="$(printf '%s' "$query" | json_field controls.0.node)"
    action="$(printf '%s' "$query" | node -e '
        let s = ""; process.stdin.on("data", d => s += d).on("end", () => {
            const q = JSON.parse(s.slice(s.indexOf("{"), s.lastIndexOf("}") + 1));
            const a = (q.controls[0].actions || []).find(a => a.key === "move");
            process.stdout.write(a ? String(a.id) : "");
        });')"
    [ -n "$node" ] && [ -n "$action" ] || fail "C3 move action is not published: $query"
    out="$(pico-cli interact perform --package "$PKG" --node "$node" --action-id "$action" --arguments "{\"translation\":[$dx_m,$dy_m,0]}" --format json 2>&1 || true)"
    printf 'perform move [%s,%s,0] %s\n' "$dx_m" "$dy_m" "$out" >>"$LOG"
    [ "$(printf '%s' "$out" | json_field performed)" == "true" ] || fail "C3 move was not performed: $out"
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

pico-cli app install "$APK" --replace >>"$LOG" 2>&1 || fail "install failed"
pico-cli app stop "$PKG" >>"$LOG" 2>&1 || true
pico-cli shell "pm clear $PKG" >>"$LOG" 2>&1 || fail "could not clear app data"
pico-cli app launch "$PKG" >>"$LOG" 2>&1 || fail "launch failed"

expect "cold launch opens the real Rev 2 board with C3 clashing Lid B's rib and the thermal field on" \
    ready=true busy=false lid=B "c3=$START_POSE" fit=Clash nominalMm=-1.40 worstMm=-2.06 verdict=fail thermal=on peakRiseC=60.4
ready_ms="$(field "$(readback)" readyMs)"
[ -n "$ready_ms" ] && [ "$ready_ms" -le "$COLD_LAUNCH_BUDGET_MS" ] || fail "cold launch took ${ready_ms:-?} ms (budget $COLD_LAUNCH_BUDGET_MS ms)"
say "  cold launch to interactive: $ready_ms ms"
shot 01-planted-clash-lid-b

act open_verification
act run_ray_probes
expect "PICO scene.rayCast agrees with the Kotlin BVH on all 12 lid probes" sheet=open probes=12/12
shot 02-verification-probes
act close_verification

act replay_trial_2
expect "recorded AI run: rejected, retried with measured feedback, then accepted" \
    busy=false lid=B "ai=Recorded AI run/trial-2/3 calls/accepted" rejectThenAccept=true "c3=$TRIAL2_POSE" "checks=$ALL_PASS" verdict=pass
shot 03-replay-trial-2-accepted

act export_board
expect "export writes the repaired board with the same bytes KiCad checked" busy=false "export=$TRIAL2_EXPORT"
shot 04-export-matches-kicad

act explode_layers
expect "Z-explode separates all four copper layers" explode=1.00
shot 05-exploded-layers
act collapse_layers
expect "layers collapse back" explode=0.00

act load_1_0_a
expect "thermal field re-solves at 1.0 A" thermal=on loadA=1.0
act load_1_5_a
expect "thermal field shows the example 1.5 A peak rise" thermal=on peakRiseC=60.4
shot 06-thermal-peak-rise

act lid_a
act reset_c3
expect "Lid A puts the same rib fault under C3" busy=false lid=A "c3=$START_POSE" fit=Clash nominalMm=-1.20 worstMm=-1.86 verdict=fail
act nearest_clear_pose
expect "nearest clear pose baseline matches the headless run" busy=false lid=A "c3=$BASELINE_A_POSE" verdict=pass
shot 07-nearest-clear-lid-a

move_c3_by 0 -0.024
expect "moving C3 3 mm south through the semantic move action brings the clash back" busy=false lid=A fit=Clash verdict=fail
shot 08-moved-back-into-rib

say "ALL CHECKS PASSED"
