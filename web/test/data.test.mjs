import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, existsSync } from "node:fs";
import { validate } from "./validate.mjs";
import { renderPage, renderTrial } from "../public/js/view.js";
import { build } from "../scripts/sync-results.mjs";

const read = (p) => JSON.parse(readFileSync(new URL(p, import.meta.url), "utf8"));
const schema = read("../schema/results.schema.json");
const data = read("../public/data/results.json");
const clone = () => structuredClone(data);

test("results.json matches the schema", () => {
  assert.deepEqual(validate(schema, data), []);
});

test("schema rejects numbers on a pending board", () => {
  const d = clone();
  const pending = d.boards[1];
  pending.pending = true;
  pending.repair = null;
  assert.ok(validate(schema, d).some((e) => e.includes("fault")));
});

test("schema rejects a baseline row that claims a diff", () => {
  const d = clone();
  d.drcFiles.find((r) => r.kind === "baseline").newFindings = 0;
  assert.ok(validate(schema, d).some((e) => e.includes("newFindings")));
});

test("schema rejects an unmasked request ID", () => {
  const d = clone();
  d.trials[0].calls[0].requestId = "req_011CabcdefLDKk";
  assert.ok(validate(schema, d).some((e) => e.includes("requestId")));
});

test("every DRC row belongs to a checked board", () => {
  const byId = new Map(data.boards.map((b) => [b.id, b]));
  for (const r of data.drcFiles) {
    assert.ok(byId.has(r.board), `${r.id} names unknown board ${r.board}`);
    assert.equal(byId.get(r.board).pending, false, `${r.id} is on a pending board`);
  }
  for (const b of data.boards.filter((x) => !x.pending)) {
    assert.ok(data.drcFiles.some((r) => r.board === b.id && r.kind === "baseline"), `${b.id} has no baseline`);
  }
});

test("export hashes are unique per board", () => {
  const seen = new Set(data.drcFiles.map((r) => `${r.board}:${r.exportSha}`));
  assert.equal(seen.size, data.drcFiles.length);
});

test("the hero board agrees with the detailed board record", () => {
  const b = data.boards[0];
  for (const k of ["name", "licence", "footprints", "segments", "vias", "copperLayers"]) assert.equal(b[k], data.board[k], k);
  assert.equal(b.fault.closureMm.before, data.views.clash.worstMm);
  assert.equal(b.fault.planGapMm.before, data.views.clash.ribGapMm);
  assert.equal(b.fault.closureMm.after, data.views.retry.worstMm);
  assert.equal(b.fault.planGapMm.after, data.views.retry.ribGapMm);
  assert.ok(b.repair.exportSha.startsWith(data.views.retry.exportSha));
});

test("board images exist", () => {
  for (const b of data.boards.filter((x) => x.images)) {
    for (const p of [b.images.clash, b.images.repaired]) assert.ok(existsSync(new URL(`../public/${p}`, import.meta.url)), p);
  }
});

test("results.json carries no top-level key that neither the page nor the sync reads", () => {
  const trials = (d) => d.trials.map((_, i) => renderTrial(d, i)).join("");
  const dead = Object.keys(data).filter((k) => {
    const d = structuredClone(data);
    delete d[k];
    try {
      assert.deepEqual(build(d), d);
      return renderPage(d) === renderPage(data) && trials(d) === trials(data);
    } catch (e) {
      if (e instanceof TypeError || e instanceof assert.AssertionError) return false;
      throw e;
    }
  });
  assert.deepEqual(dead, []);
});
