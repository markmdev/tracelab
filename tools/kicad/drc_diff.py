import json
import sys
from collections import Counter

MATCHING = "KiCad item UUIDs first; type, severity, description and item positions (0.001 mm) for any finding left over"


def by_uuid(finding):
    uuids = [i.get("uuid") for i in finding.get("items", [])]
    if not uuids or not all(uuids):
        return None
    return (finding["type"], finding["severity"], finding.get("description", ""), tuple(sorted(uuids)))


def by_position(finding):
    items = tuple(sorted((i.get("description", ""), round(i["pos"]["x"], 3), round(i["pos"]["y"], 3)) for i in finding.get("items", [])))
    return (finding["type"], finding["severity"], finding.get("description", ""), items)


def match(base, cand, key):
    pool = Counter(k for k in map(key, base) if k is not None)
    left_cand = []
    for f in cand:
        k = key(f)
        if k is not None and pool[k] > 0:
            pool[k] -= 1
        else:
            left_cand.append(f)
    taken = Counter(k for k in map(key, cand) if k is not None)
    left_base = []
    for f in base:
        k = key(f)
        if k is not None and taken[k] > 0:
            taken[k] -= 1
        else:
            left_base.append(f)
    return left_base, left_cand


def unmatched(base, cand):
    base, cand = match(base, cand, by_uuid)
    return match(base, cand, by_position)


def grouped(findings):
    groups = {}
    for f in findings:
        k = by_uuid(f) or by_position(f)
        if k in groups:
            groups[k]["count"] += 1
            continue
        groups[k] = {
            "type": f["type"],
            "severity": f["severity"],
            "description": f.get("description", ""),
            "items": [{"description": i.get("description", ""), "x": i["pos"]["x"], "y": i["pos"]["y"], "uuid": i.get("uuid")} for i in f.get("items", [])],
            "count": 1,
        }
    return list(groups.values())


def summary(report):
    v = report["violations"]
    return {
        "violations": len(v),
        "warnings": sum(1 for f in v if f["severity"] == "warning"),
        "errors": sum(1 for f in v if f["severity"] == "error"),
        "unconnected": len(report["unconnected_items"]),
        "by_type": dict(sorted(Counter(f["type"] for f in v).items())),
    }


def diff(base, cand):
    resolved, new = unmatched(base["violations"], cand["violations"])
    resolved_u, new_u = unmatched(base["unconnected_items"], cand["unconnected_items"])
    return {
        "kicad_version": cand.get("kicad_version"),
        "matching": MATCHING,
        "baseline": summary(base),
        "candidate": summary(cand),
        "totals": {
            "new_findings": len(new),
            "resolved_findings": len(resolved),
            "new_unconnected": len(new_u),
            "resolved_unconnected": len(resolved_u),
        },
        "new_findings": grouped(new),
        "resolved_findings": grouped(resolved),
        "new_unconnected": grouped(new_u),
        "resolved_unconnected": grouped(resolved_u),
    }


def load(path):
    with open(path) as f:
        return json.load(f)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: drc_diff.py <baseline-drc.json> <candidate-drc.json>")
    print(json.dumps(diff(load(sys.argv[1]), load(sys.argv[2])), indent=2))
