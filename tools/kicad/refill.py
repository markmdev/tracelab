import sys

import pcbnew


def main(src, dst):
    board = pcbnew.LoadBoard(src)
    zones = board.Zones()
    pcbnew.ZONE_FILLER(board).Fill(zones)
    if not pcbnew.SaveBoard(dst, board):
        raise SystemExit(f"SaveBoard failed for {dst}")
    print(f"refilled {len(zones)} zones with KiCad {pcbnew.GetBuildVersion()}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: refill.py <in.kicad_pcb> <out.kicad_pcb>")
    main(sys.argv[1], sys.argv[2])
