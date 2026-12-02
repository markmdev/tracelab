#!/usr/bin/env bash
set -euo pipefail
COMMIT=d6dfbbb90a5bd5004c119a9a1ffc37b7ca904f28
BASE="https://raw.githubusercontent.com/shazmeenShz/ESP32-Flight-Controller/$COMMIT"
OUT="${1:-$(cd "$(dirname "$0")/.." && pwd)/boards/esp32-fc-rev2/upstream}"
mkdir -p "$OUT"
fetch() { curl -sSfL -o "$OUT/$2" "$BASE/$1"; }
fetch Rev2/KiCad/flight_controller_rev2.kicad_pcb flight_controller_rev2.kicad_pcb
fetch Rev2/KiCad/flight_controller_rev2.kicad_pro flight_controller_rev2.kicad_pro
fetch Rev2/KiCad/flight_controller_rev2.kicad_sch flight_controller_rev2.kicad_sch
fetch LICENSE LICENSE
cd "$OUT"
shasum -a 256 -c <<SUMS
3037e55623d61e58d3b73a73d017a89485bbea39819eb76cae2fa8c66919d090  flight_controller_rev2.kicad_pcb
659ecdf5e57b090917ae2c67030129a4a212ae23e8d82bdb99d9786e3704e336  flight_controller_rev2.kicad_pro
0ee07e1bbf0b6578dd4c3bfeb6fde5ffda655c7003c32d1d78a1025420727bdc  flight_controller_rev2.kicad_sch
1a2290ad2239ef089bed70464b20482d04990b0e257521f280fe80ae5694baea  LICENSE
SUMS
