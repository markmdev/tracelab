#!/usr/bin/env bash
set -euo pipefail

usage() { echo "usage: verify.sh <baseline-project-dir> <out-dir> <candidate-project-dir>..." >&2; exit 2; }
[ $# -ge 3 ] || usage
HERE="$(cd "$(dirname "$0")" && pwd)"
BASE="$1"; OUT="$2"; shift 2
stem_of() {
    local pcbs=("$1"/*.kicad_pcb)
    [ ${#pcbs[@]} -eq 1 ] && [ -f "${pcbs[0]}" ] || { echo "expected exactly one .kicad_pcb in $1" >&2; exit 2; }
    basename "${pcbs[0]}" .kicad_pcb
}
mkdir -p "$OUT"
kicad-cli version > "$OUT/kicad-version.txt"

check() {
    local name="$1" dir="$2" work="$OUT/$1"
    local STEM
    STEM="$(stem_of "$dir")"
    rm -rf "$work"; mkdir -p "$work/as-exported" "$work/refilled"
    cp "$dir/$STEM.kicad_pcb" "$dir/$STEM.kicad_pro" "$dir/$STEM.kicad_sch" "$work/as-exported/"
    cp "$dir/$STEM.kicad_pro" "$dir/$STEM.kicad_sch" "$work/refilled/"
    python3 "$HERE/refill.py" "$work/as-exported/$STEM.kicad_pcb" "$work/refilled/$STEM.kicad_pcb" | tee "$work/refill.log"
    for variant in as-exported refilled; do
        set +e
        kicad-cli pcb drc --format json --units mm --all-track-errors --severity-all --exit-code-violations \
            --output "$work/$variant-drc.json" "$work/$variant/$STEM.kicad_pcb" > "$work/$variant-drc.log" 2>&1
        echo "$?" > "$work/$variant-drc.exit"
        set -e
    done
    sha256sum "$work/as-exported/$STEM.kicad_pcb" "$work/refilled/$STEM.kicad_pcb" > "$work/sha256.txt"
}

check baseline "$BASE"
for dir in "$@"; do
    name="$(basename "$dir")"
    check "$name" "$dir"
    python3 "$HERE/drc_diff.py" "$OUT/baseline/refilled-drc.json" "$OUT/$name/refilled-drc.json" > "$OUT/$name/diff-vs-baseline.json"
    echo "== $name"; cat "$OUT/$name/diff-vs-baseline.json" | python3 -c 'import json,sys; d=json.load(sys.stdin); print("violations", d["candidate"]["violations"], "unconnected", d["candidate"]["unconnected"], "new findings", sum(x["count"] for x in d["new_findings"]), "new unconnected", sum(x["count"] for x in d["new_unconnected"]))'
done
