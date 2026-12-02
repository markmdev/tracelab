import json
import subprocess
import sys

DRC = ["kicad-cli", "pcb", "drc", "--format", "json", "--units", "mm", "--all-track-errors", "--severity-all", "--exit-code-violations"]
EXPECTED = {0: "no violations", 5: "violations found"}


def invalid(message):
    print(f"invalid DRC run: {message}", file=sys.stderr)
    raise SystemExit(1)


def check(report_path, code):
    if code not in EXPECTED:
        invalid(f"kicad-cli exit {code}, expected 0 or 5")
    try:
        with open(report_path) as f:
            report = json.load(f)
    except FileNotFoundError:
        invalid(f"no DRC report at {report_path}")
    except json.JSONDecodeError as e:
        invalid(f"{report_path} is not a KiCad DRC report ({e})")
    if not isinstance(report, dict) or not isinstance(report.get("violations"), list) or not isinstance(report.get("unconnected_items"), list):
        invalid(f"{report_path} is not a KiCad DRC report (no violations/unconnected_items lists)")
    found = len(report["violations"]) + len(report["unconnected_items"])
    if (found > 0) != (code == 5):
        invalid(f"kicad-cli exit {code} ({EXPECTED[code]}) but the report lists {found} findings")
    return report


def main(board, prefix):
    report_path = f"{prefix}-drc.json"
    with open(f"{prefix}-drc.log", "w") as log:
        code = subprocess.run([*DRC, "--output", report_path, board], stdout=log, stderr=subprocess.STDOUT).returncode
    with open(f"{prefix}-drc.exit", "w") as f:
        f.write(f"{code}\n")
    report = check(report_path, code)
    print(f"{board}: exit {code}, {len(report['violations'])} violations, {len(report['unconnected_items'])} unconnected")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: drc_run.py <board.kicad_pcb> <out-prefix>")
    main(sys.argv[1], sys.argv[2])
