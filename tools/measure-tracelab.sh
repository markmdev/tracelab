#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

OUT="${1:-./measure-tracelab-evidence}"
DURATION_S="${MEASURE_DURATION_S:-60}"
MIN_MOVES=100
MIN_THERMAL_EDITS=30
MOVE_WORKERS=3
MAX_S=420
PKG=com.tracelab.app
BENCH=tracelab.workbench
PART=tracelab.part
STEP_M=0.0008

mkdir -p "$OUT"
LOG="$OUT/measure-tracelab.log"
: > "$LOG"
say() { printf '%s\n' "$*" | tee -a "$LOG"; }
fail() {
    say "FAIL: $*"
    exit 1
}

command -v pico-cli >/dev/null || fail "pico-cli is not on PATH"
command -v node >/dev/null || fail "node is not on PATH (pico-cli requires it)"

query() {
    pico-cli interact query --package "$PKG" --semantic-id "$1" --format json 2>>"$LOG" || true
}

node_and_action() {
    node -e '
        let s = ""; process.stdin.on("data", d => s += d).on("end", () => {
            const q = JSON.parse(s.slice(s.indexOf("{"), s.lastIndexOf("}") + 1));
            const n = q.controls[0];
            const a = (n.actions || []).find(a => a.key === process.argv[1]);
            process.stdout.write(a ? `${n.node} ${a.id}` : "");
        });' "$1"
}

readback() {
    query "$BENCH" | node -e '
        let s = ""; process.stdin.on("data", d => s += d).on("end", () => {
            try {
                const q = JSON.parse(s.slice(s.indexOf("{"), s.lastIndexOf("}") + 1));
                process.stdout.write(q.controls[0].value || "");
            } catch (e) { process.stdout.write(""); }
        });'
}

field() {
    printf '%s' "$1" | tr ';' '\n' | sed 's/^ //' | awk -F= -v k="$2" '$1 == k { sub(/^[^=]*=/, ""); print; exit }'
}

perform() {
    pico-cli interact perform --package "$PKG" --node "$1" --action-id "$2" ${3:+--arguments "$3"} --format json >>"$LOG" 2>&1 || true
}

[ "$(field "$(readback)" busy)" == "false" ] || fail "TRACELAB is not running and idle on the emulator"

read -r move_node move_action <<<"$(query "$PART" | node_and_action move)"
bench_json="$(query "$BENCH")"
[ -n "$move_node" ] || fail "part move action is not published"
loads=()
for key in load_low load_mid load_high; do loads+=("$(printf '%s' "$bench_json" | node_and_action "$key")"); done
read -r bench_node reset_action <<<"$(printf '%s' "$bench_json" | node_and_action reset_metrics)"
read -r _ board1_action <<<"$(printf '%s' "$bench_json" | node_and_action board_1)"
perform "$bench_node" "$board1_action"
deadline=$((SECONDS + 60))
until [ "$(field "$(readback)" board)" == "esp32-fc-rev2" ] && [ "$(field "$(readback)" busy)" == "false" ]; do
    [ $SECONDS -lt $deadline ] || fail "Board 1 did not become active"
    sleep 1
done

perform "$bench_node" "$reset_action"
say "TRACELAB interactive run · $(date -u +%Y-%m-%dT%H:%M:%SZ) · ${DURATION_S}s window, $MOVE_WORKERS move workers"

STOP="$OUT/.stop"
rm -f "$STOP"
started=$SECONDS
for w in $(seq 1 "$MOVE_WORKERS"); do
    (
        sign=$([ $((w % 2)) -eq 0 ] && echo -1 || echo 1)
        while [ ! -e "$STOP" ]; do
            perform "$move_node" "$move_action" "{\"translation\":[$(awk -v s="$sign" -v d="$STEP_M" 'BEGIN { printf "%.4f", s * d }'),0,0]}"
            sign=$((-sign))
        done
    ) &
done
(
    k=0
    while [ ! -e "$STOP" ]; do
        read -r n a <<<"${loads[$((k % 3))]}"
        perform "$n" "$a"
        k=$((k + 1))
    done
) &

window_state=""
while :; do
    state="$(readback)"
    moves="$(field "$state" moves)"
    edits="$(field "$state" thermalEdits)"
    elapsed=$((SECONDS - started))
    if [ -z "$window_state" ] && [ $elapsed -ge "$DURATION_S" ]; then
        window_state="$state"
        say "  after ${elapsed}s: $state"
    fi
    if [ $elapsed -ge "$DURATION_S" ] && [ "${moves:-0}" -ge $MIN_MOVES ] && [ "${edits:-0}" -ge $MIN_THERMAL_EDITS ]; then break; fi
    [ $elapsed -lt "$MAX_S" ] || break
    sleep 2
done
touch "$STOP"
wait
rm -f "$STOP"
state="$(readback)"
DURATION_S=$((SECONDS - started))
say "  after ${DURATION_S}s: $state"
moves="$(field "$state" moves)"
edits="$(field "$state" thermalEdits)"
[ "${moves:-0}" -ge $MIN_MOVES ] || fail "only ${moves:-0} move events in ${DURATION_S}s (need $MIN_MOVES)"
[ "${edits:-0}" -ge $MIN_THERMAL_EDITS ] || fail "only ${edits:-0} thermal edits in ${DURATION_S}s (need $MIN_THERMAL_EDITS)"

node -e '
    const kv = Object.fromEntries(process.argv[1].split(";").map(s => s.trim().split("=")));
    const num = k => kv[k] === undefined || kv[k] === "" ? null : Number(kv[k]);
    const r = {
        runSeconds: Number(process.argv[2]),
        moveEvents: num("moves"),
        inputToTransformP95Ms: num("inputP95Ms"),
        inputToNextFrameP95Ms: num("inputFrameP95Ms"),
        inputSamples: num("inputSamples"),
        fpsMedian: num("fpsMedian"),
        frames: num("frames"),
        thermalUpdateP95Ms: num("thermalP95Ms"),
        thermalEdits: num("thermalEdits"),
        longFrames: num("longFrames"),
        maxFrameMs: num("maxFrameMs"),
    };
    r.bars = {
        inputToTransformP95: { limitMs: 16.7, pass: r.moveEvents >= 100 && r.inputToTransformP95Ms <= 16.7 },
        inputToNextFrameP95: { limitMs: 16.7, pass: r.moveEvents >= 100 && r.inputToNextFrameP95Ms <= 16.7 },
        fpsMedian: { min: 50, pass: r.fpsMedian >= 50 },
        thermalP95: { limitMs: 250, pass: r.thermalEdits >= 30 && r.thermalUpdateP95Ms <= 250 },
    };
    process.stdout.write(JSON.stringify(r, null, 2) + "\n");
' "$state" "$DURATION_S" > "$OUT/interactive-metrics.json"
cat "$OUT/interactive-metrics.json" | tee -a "$LOG"
