import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, writeFileSync, mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { build, readDrcReport, RESULTS_PATH } from "../scripts/sync-results.mjs";

const committed = JSON.parse(readFileSync(RESULTS_PATH, "utf8"));
const report = (violations) => JSON.stringify({ kicad_version: "8.0.9", violations, unconnected_items: [] });
const finding = { type: "track_dangling", severity: "warning", description: "x", items: [{ description: "Track", pos: { x: 1, y: 2 }, uuid: "u" }] };

function caseDir(exit, body) {
  const dir = mkdtempSync(join(tmpdir(), "drc-case-"));
  writeFileSync(join(dir, "refilled-drc.exit"), `${exit}\n`);
  if (body !== null) writeFileSync(join(dir, "refilled-drc.json"), body);
  return dir;
}

test("results.json is what the sync builds from bench/, kicad-drc/ and the recorded run", () => {
  assert.deepEqual(build(committed), committed);
});

test("the sync refuses an unexpected kicad-cli exit even with a usable report", () => {
  const dir = caseDir(3, report([]));
  try {
    assert.throws(() => readDrcReport(dir, "refilled", "8.0.9"), /exit 3/);
  } finally {
    rmSync(dir, { recursive: true });
  }
});

test("the sync refuses a missing or inconsistent report", () => {
  for (const [exit, body, msg] of [[5, null, /no DRC report/], [0, report([finding]), /exit 0/], [5, report([]), /exit 5/], [5, "{}", /not a KiCad DRC report/]]) {
    const dir = caseDir(exit, body);
    try {
      assert.throws(() => readDrcReport(dir, "refilled", "8.0.9"), msg);
    } finally {
      rmSync(dir, { recursive: true });
    }
  }
  const ok = caseDir(5, report([finding]));
  try {
    assert.deepEqual(readDrcReport(ok, "refilled", "8.0.9"), { warnings: 1, errors: 0, unconnected: 0, byType: { track_dangling: 1 }, exit: 5 });
  } finally {
    rmSync(ok, { recursive: true });
  }
});
