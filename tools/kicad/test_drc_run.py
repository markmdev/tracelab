import json
import os
import stat
import subprocess
import sys
import tempfile
import textwrap
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))

FAKE = textwrap.dedent("""\
    #!{python}
    import os, sys
    args = sys.argv[1:]
    out = args[args.index("--output") + 1]
    body = os.environ["FAKE_DRC_BODY"]
    if body != "<none>":
        with open(out, "w") as f:
            f.write(body)
    print("Found some violations")
    sys.exit(int(os.environ["FAKE_DRC_EXIT"]))
""")

FINDING = {"type": "track_dangling", "severity": "warning", "description": "Track has unconnected end",
           "items": [{"description": "Track", "pos": {"x": 1, "y": 2}, "uuid": "u"}]}


def body(violations=(), unconnected=()):
    return json.dumps({"kicad_version": "8.0.9", "violations": list(violations), "unconnected_items": list(unconnected)})


class DrcRunWithFakeKicadCli(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        bin_dir = os.path.join(self.tmp.name, "bin")
        os.mkdir(bin_dir)
        fake = os.path.join(bin_dir, "kicad-cli")
        with open(fake, "w") as f:
            f.write(FAKE.format(python=sys.executable))
        os.chmod(fake, os.stat(fake).st_mode | stat.S_IXUSR)
        self.path = bin_dir + os.pathsep + os.environ["PATH"]
        self.board = os.path.join(self.tmp.name, "board.kicad_pcb")
        open(self.board, "w").close()
        self.prefix = os.path.join(self.tmp.name, "refilled")

    def tearDown(self):
        self.tmp.cleanup()

    def run_drc(self, exit_code, drc_body):
        env = dict(os.environ, PATH=self.path, FAKE_DRC_EXIT=str(exit_code), FAKE_DRC_BODY=drc_body)
        return subprocess.run([sys.executable, os.path.join(HERE, "drc_run.py"), self.board, self.prefix], env=env, capture_output=True, text=True)

    def test_violations_with_exit_5_is_a_valid_run(self):
        r = self.run_drc(5, body([FINDING]))
        self.assertEqual(r.returncode, 0, r.stderr)
        with open(self.prefix + "-drc.exit") as f:
            self.assertEqual(f.read().strip(), "5")

    def test_clean_board_with_exit_0_is_a_valid_run(self):
        self.assertEqual(self.run_drc(0, body()).returncode, 0)

    def test_unexpected_exit_code_fails_even_with_usable_json(self):
        r = self.run_drc(3, body())
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("exit 3", r.stderr)

    def test_missing_json_fails(self):
        r = self.run_drc(5, "<none>")
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("no DRC report", r.stderr)

    def test_unparseable_json_fails(self):
        r = self.run_drc(5, "{not json")
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("not a KiCad DRC report", r.stderr)

    def test_exit_0_with_findings_fails(self):
        self.assertNotEqual(self.run_drc(0, body([FINDING])).returncode, 0)

    def test_exit_5_without_findings_fails(self):
        self.assertNotEqual(self.run_drc(5, body()).returncode, 0)


if __name__ == "__main__":
    unittest.main()
