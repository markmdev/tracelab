import json
import sys
from collections import Counter


def key(violation):
    items = tuple(sorted(i.get("description", "") for i in violation.get("items", [])))
    return (violation["type"], violation["severity"], items)


def located(violation):
    return [[i.get("description", ""), round(i["pos"]["x"], 3), round(i["pos"]["y"], 3)] for i in violation.get("items", [])]


def load(path):
    with open(path) as f:
        return json.load(f)


def main(baseline_path, candidate_path):
    base = load(baseline_path)
    cand = load(candidate_path)
    base_keys = Counter(key(v) for v in base["violations"])
    cand_keys = Counter(key(v) for v in cand["violations"])
    new = cand_keys - base_keys
    gone = base_keys - cand_keys
    where = {key(v): located(v) for v in cand["violations"] + cand["unconnected_items"]}
    base_unconnected = Counter(key(v) for v in base["unconnected_items"])
    cand_unconnected = Counter(key(v) for v in cand["unconnected_items"])
    summary = {
        "kicad_version": cand.get("kicad_version"),
        "baseline": {"violations": len(base["violations"]), "unconnected": len(base["unconnected_items"]), "by_type": Counter(v["type"] for v in base["violations"])},
        "candidate": {"violations": len(cand["violations"]), "unconnected": len(cand["unconnected_items"]), "by_type": Counter(v["type"] for v in cand["violations"])},
        "new_findings": [{"type": k[0], "severity": k[1], "items": where[k], "count": n} for k, n in new.items()],
        "resolved_findings": [{"type": k[0], "severity": k[1], "count": n} for k, n in gone.items()],
        "new_unconnected": [{"items": where[k], "count": n} for k, n in (cand_unconnected - base_unconnected).items()],
    }
    print(json.dumps(summary, indent=2, default=dict))


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: drc_diff.py <baseline-drc.json> <candidate-drc.json>")
    main(sys.argv[1], sys.argv[2])
