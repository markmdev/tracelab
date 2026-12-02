import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { renderPage, chartBars } from "../public/js/view.js";

const repo = new URL("../../", import.meta.url);
const data = JSON.parse(readFileSync(new URL("../public/data/results.json", import.meta.url), "utf8"));
const plain = (html) => html.replace(/<[^>]+>/g, " ").replace(/&#39;/g, "'").replace(/&amp;/g, "&").replace(/\s+/g, " ");
const html = renderPage(data);
const section = (id) => plain(html.split(`id="${id}"`)[1].split('<section class="sec"')[0]);

function csv(path) {
  const [head, ...lines] = readFileSync(new URL(path, repo), "utf8").trim().split("\n");
  const cols = head.split(",");
  return lines.map((l) => Object.fromEntries(l.split(",").map((v, i) => [cols[i], v])));
}
const rank = (xs, p) => [...xs].sort((a, b) => a - b)[Math.ceil(p * xs.length) - 1];

test("the chart shows every sample, iteration count and summary from the declared CSV", () => {
  const t = data.thermal;
  assert.match(t.source, /^bench\/thermal-benchmark-esp32-fc-rev2\.csv$/);
  const rows = csv(t.source);
  const ms = rows.map((r) => Number(r.millis));
  assert.equal(rows.length, 40);
  assert.deepEqual(t.runsMs, ms);
  assert.deepEqual(t.iterations, rows.map((r) => Number(r.iterations)));
  assert.equal(t.p50Ms, rank(ms, 0.5));
  assert.equal(t.p95Ms, rank(ms, 0.95));
  assert.equal(t.maxMs, Math.max(...ms));
  assert.equal(t.allConverged, rows.every((r) => r.converged === "true"));
  const { bars, y } = chartBars(data);
  const heights = [...bars.matchAll(/height="([0-9.]+)"/g)].map((m) => Number(m[1]));
  assert.deepEqual(heights, ms.map((v) => Number((100 - y(v)).toFixed(2))));
  assert.match(section("s-thermal"), /A warmed solve takes 8\.52 ms at p95/);
});

test("every board's warmed solve p95 comes from its own CSV", () => {
  const p95 = {};
  for (const b of data.thermal.boards) {
    const ms = csv(b.csv).map((r) => Number(r.millis));
    assert.equal(b.p95Ms, rank(ms, 0.95), b.id);
    assert.equal(b.runs, ms.length);
    p95[b.id] = b.p95Ms.toFixed(2);
    assert.ok(html.split(`data-board="${b.id}"`)[1].split("</tr>")[0].includes(`${b.p95Ms.toFixed(2)} ms`), b.id);
  }
  assert.deepEqual(p95, { "esp32-fc-rev2": "8.52", "pico-ice": "21.98", "ws2812-controller": "6.16" });
});

test("load steps are per board", () => {
  const steps = Object.fromEntries(data.thermal.boards.map((b) => [b.id, b.steps]));
  assert.deepEqual(steps, { "esp32-fc-rev2": [0.5, 1, 1.5], "pico-ice": [0.1, 0.2, 0.3], "ws2812-controller": [1, 2, 3] });
  const text = section("s-thermal");
  for (const s of ["0.5 / 1 / 1.5 A", "0.1 / 0.2 / 0.3 A", "1 / 2 / 3 A"]) assert.ok(text.includes(s), s);
});

test("performance labels separate the desktop solver from emulator numbers", () => {
  const thermal = section("s-thermal");
  const gate = section("s-gate");
  assert.match(thermal, /Warmed desktop JVM solver/);
  assert.match(thermal, /Modeled heat loss/);
  assert.match(thermal, /re-solves when you switch boards or change the load step, not while a part moves/);
  assert.doesNotMatch(thermal, /\bInput\b/);
  assert.ok(gate.includes(`${data.gateA.moveToEcsTickP95Ms} ms accessibility move to next ECS tick (emulator p95)`));
  assert.match(gate, /Flight Controller · Lid B probe set/);
  const page = plain(html);
  assert.doesNotMatch(page, /next rendered frame|follow your hand|EMI fence/i);
});

test("benchmark lids are named as fixtures", () => {
  const boards = section("s-boards");
  assert.match(boards, /TRACELAB benchmark lid · simulated fence/);
  assert.match(boards, /TRACELAB benchmark lid · edge rib/);
  assert.match(boards, /8 × 11\.5 mm can/);
});
