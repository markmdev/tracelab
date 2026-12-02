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
TRIAL1_POSE="208.200,88.300,0"
TRIAL2_POSE="208.400,86.800,0"
BASELINE_B_POSE="208.100,86.800,0"
TRIAL1_EXPORT=692812bb2425
ALL_PASS="FIT:pass,COPPER:pass,RULES:pass,LOOP:pass"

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
    pico-cli capture screenshot --out "$OUT/$1.png" --replace >>"$LOG" 2>&1 || fail "screenshot $1 failed"
    say "  screenshot: $OUT/$1.png"
}

say "TRACELAB PICO replay · $(date -u +%Y-%m-%dT%H:%M:%SZ)"
say "pico-cli $(pico-cli --version 2>/dev/null | head -1)"
say "APK $(shasum -a 256 "$APK" | cut -d' ' -f1)"
status="$(pico-cli emulator status --format json 2>&1)"
[ "$(printf '%s' "$status" | json_field data.adbOnline)" == "true" ] || fail "no running PICO emulator with adb online"

pico-cli app install "$APK" --replace >>"$LOG" 2>&1 || fail "install failed"
pico-cli app stop "$PKG" >>"$LOG" 2>&1 || true
pico-cli app launch "$PKG" >>"$LOG" 2>&1 || fail "launch failed"

expect "launches on the real Rev 2 board with C3 clashing Lid A's rib" \
    ready=true lid=A "c3=$START_POSE" fit=Clash nominalMm=-1.20 worstMm=-1.86 verdict=fail
shot 01-planted-clash-lid-a

act open_verification
act run_ray_probes
expect "PICO scene.rayCast agrees with the Kotlin BVH on all 12 lid probes" sheet=open probes=12/12
shot 02-verification-probes

act replay_trial_1
expect "recorded AI run: rejected, retried with measured feedback, then accepted" \
    ready=true "ai=Recorded AI run/trial-1/3 calls/accepted" rejectThenAccept=true "c3=$TRIAL1_POSE" "checks=$ALL_PASS" verdict=pass rerouted=2
shot 03-replay-trial-1-accepted

act export_board
expect "export writes the repaired board with the same bytes KiCad checked" "export=$TRIAL1_EXPORT"

act explode_layers
expect "Z-explode separates all four copper layers" explode=1.00
shot 04-exploded-layers
act collapse_layers
expect "layers collapse back" explode=0.00

act thermal_on
expect "thermal overlay solves the example 1.5 A load" thermal=on peakRiseC=60.4
shot 05-thermal-overlay
act thermal_off
expect "thermal overlay off" thermal=off

act lid_b
act replay_trial_2
expect "Lid B recorded run ends at a pose that passes all four checks" \
    ready=true lid=B "ai=Recorded AI run/trial-2/3 calls/accepted" "c3=$TRIAL2_POSE" "checks=$ALL_PASS" verdict=pass
shot 06-replay-trial-2-lid-b

act reset_c3
expect "reset puts C3 back into the Lid B rib" ready=true lid=B "c3=$START_POSE" fit=Clash nominalMm=-1.40 worstMm=-2.06

act nearest_clear_pose
expect "nearest clear pose baseline matches the headless run" ready=true "c3=$BASELINE_B_POSE" verdict=pass
shot 07-nearest-clear-lid-b

move_c3_by 0 -0.024
expect "moving C3 3 mm south through the semantic move action brings the clash back" ready=true lid=B fit=Clash verdict=fail
shot 08-moved-back-into-rib

say "ALL CHECKS PASSED"
