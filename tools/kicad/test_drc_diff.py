import json
import os
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))


def item(description, x, y, uuid):
    return {"description": description, "pos": {"x": x, "y": y}, "uuid": uuid}


def finding(type_, severity, description, *items):
    return {"type": type_, "severity": severity, "description": description, "items": list(items)}


def report(violations=(), unconnected=()):
    return {"kicad_version": "8.0.9", "violations": list(violations), "unconnected_items": list(unconnected)}


TRACK = "Track [+5V] on F.Cu, length 0.9670 mm"
LIB = "The current configuration does not include the library 'Capacitor_SMD'."


def dangling(x, y, uuid):
    return finding("track_dangling", "warning", "Track has unconnected end", item(TRACK, x, y, uuid))


def lib_warning(x, y):
    return finding("lib_footprint_issues", "warning", LIB, item("Footprint C3", x, y, "01e5c7a7-8890-4168-b759-0f83ac7bf723"))


class DrcDiffCli(unittest.TestCase):
    def diff(self, base, cand):
        with tempfile.TemporaryDirectory() as tmp:
            paths = []
            for name, data in (("base.json", base), ("cand.json", cand)):
                path = os.path.join(tmp, name)
                with open(path, "w") as f:
                    json.dump(data, f)
                paths.append(path)
            out = subprocess.run([sys.executable, os.path.join(HERE, "drc_diff.py"), *paths], capture_output=True, text=True, check=True)
        return json.loads(out.stdout)

    def test_same_description_on_a_different_track_is_one_added_and_one_resolved(self):
        d = self.diff(report([dangling(199.692, 84.37, "aaaa-track-a")]), report([dangling(201.5, 86.1, "bbbb-track-b")]))
        self.assertEqual(d["totals"]["new_findings"], 1)
        self.assertEqual(d["totals"]["resolved_findings"], 1)
        self.assertEqual(d["new_findings"][0]["items"][0]["uuid"], "bbbb-track-b")
        self.assertEqual(d["resolved_findings"][0]["items"][0]["uuid"], "aaaa-track-a")

    def test_moved_footprint_keeping_its_library_warning_is_not_new(self):
        d = self.diff(report([lib_warning(207.575, 90.625)]), report([lib_warning(208.4, 86.8)]))
        self.assertEqual(d["totals"]["new_findings"], 0)
        self.assertEqual(d["totals"]["resolved_findings"], 0)

    def test_every_distinct_finding_is_counted(self):
        cand = report(
            [dangling(199.692, 84.37, "0ce8"), dangling(199.692, 84.37, "9768"), dangling(195.34, 95.4048, "a108")],
            [finding("unconnected_items", "error", "Missing connection between items",
                     item("Pad 1 [+5V] of C3 on F.Cu", 205.5625, 88.3, "a53e"), item("Pad 1 [+5V] of C19 on F.Cu", 201.175, 83.7, "9629"))],
        )
        d = self.diff(report(), cand)
        self.assertEqual(d["totals"]["new_findings"], 3)
        self.assertEqual(d["totals"]["new_unconnected"], 1)
        self.assertEqual(sorted(i["uuid"] for f in d["new_findings"] for i in f["items"] for _ in range(f["count"])), ["0ce8", "9768", "a108"])
        self.assertEqual(d["candidate"]["warnings"], 3)

    def test_regenerated_uuid_at_the_same_place_is_not_new(self):
        d = self.diff(report([dangling(199.692, 84.37, "old-uuid")]), report([dangling(199.6921, 84.3699, "new-uuid")]))
        self.assertEqual(d["totals"]["new_findings"], 0)

    def test_missing_uuid_falls_back_to_position(self):
        bare = dangling(199.692, 84.37, "x")
        del bare["items"][0]["uuid"]
        d = self.diff(report([bare]), report([dangling(199.692, 84.37, "y")]))
        self.assertEqual(d["totals"]["new_findings"], 0)

    def test_errors_and_warnings_are_counted_separately(self):
        base = report([lib_warning(1, 1), finding("starved_thermal", "error", "Thermal relief connection to zone incomplete", item("Pad 2 of U1", 3, 4, "u1-2"))])
        d = self.diff(base, base)
        self.assertEqual((d["baseline"]["warnings"], d["baseline"]["errors"]), (1, 1))


if __name__ == "__main__":
    unittest.main()
