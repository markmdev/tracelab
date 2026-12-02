import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { renderPage } from "../public/js/view.js";
import { build } from "../scripts/sync-results.mjs";

const repo = new URL("../../", import.meta.url);
const benchJson = (name) => JSON.parse(readFileSync(new URL(`bench/emulator/${name}`, repo), "utf8"));
const data = JSON.parse(readFileSync(new URL("../public/data/results.json", import.meta.url), "utf8"));
const metrics = benchJson("interactive-metrics.json");
const plain = (html) => html.replace(/<[^>]+>/g, " ").replace(/&#39;/g, "'").replace(/&amp;/g, "&").replace(/\s+/g, " ");
const section = (html, id) => plain(html.split(`id="${id}"`)[1].split('<section class="sec"')[0]);
const msFigures = (text) => [...text.matchAll(/(\d+(?:\.\d+)?) ms\b/g)].map((m) => Number(m[1]));

function metricNumbers(m) {
  const out = new Set();
  const visit = (v) => {
    if (typeof v === "number") out.add(v);
    else if (v && typeof v === "object") Object.values(v).forEach(visit);
  };
  visit(m);
  return out;
}

test("Headset and Limits quote the same emulator timings, straight from the metrics file", () => {
  const html = renderPage(data);
  const limits = msFigures(section(html, "s-limits"));
  const gate = msFigures(section(html, "s-gate"));
  const known = metricNumbers(metrics);
  assert.ok(limits.length > 0, "Limits names the emulator timing it caveats");
  for (const ms of limits) assert.ok(known.has(ms), `Limits says ${ms} ms, which isn't in interactive-metrics.json`);
  for (const ms of limits) assert.ok(gate.includes(ms), `Limits says ${ms} ms, the Headset section doesn't`);
  assert.ok(limits.includes(metrics.inputToNextFrameP95Ms));
});

test("changing the metrics moves both sections together", () => {
  const d = structuredClone(data);
  d.gateA.moveToEcsTickP95Ms = 23.4;
  const html = renderPage(d);
  assert.ok(msFigures(section(html, "s-limits")).includes(23.4));
  assert.ok(msFigures(section(html, "s-gate")).includes(23.4));
});

test("the sync carries pointer-drag.json into the page data as-is", () => {
  const built = build(data);
  assert.deepEqual(built.gateA.pointerDrag, benchJson("pointer-drag.json"));
});

test("pointer drag renders its summary calmly for every status, and the takes when measured", () => {
  const cases = {
    pending: { status: "pending", method: "", summary: "Pointer drag not yet measured on the emulator.", takes: [] },
    "not-possible-headless": { status: "not-possible-headless", method: "", summary: "The headless emulator only accepts accessibility moves, so a real pointer drag can't be recorded here.", takes: [] },
    measured: {
      status: "measured",
      method: "Mouse drag in the emulator window",
      summary: "Three unbroken mouse drags moved C3 clear of the rib.",
      takes: [
        { label: "Take 1", durationMs: 2140, samples: 129, p95Ms: 15.9, finalGapMm: 0.55 },
        { label: "Take 2", durationMs: 1980, samples: 118, p95Ms: 16.4, finalGapMm: 0.61 }
      ]
    }
  };
  for (const [status, pd] of Object.entries(cases)) {
    const d = structuredClone(data);
    d.gateA.pointerDrag = pd;
    const gate = section(renderPage(d), "s-gate");
    assert.ok(gate.includes(pd.summary), status);
    assert.doesNotMatch(gate, /not run yet/i, status);
    for (const t of pd.takes) {
      assert.ok(gate.includes(t.label), `${status}: ${t.label}`);
      assert.ok(gate.includes(`${t.p95Ms.toFixed(1)} ms`), `${status}: ${t.label} p95`);
      assert.ok(gate.includes(`+${t.finalGapMm.toFixed(2)} mm`), `${status}: ${t.label} gap`);
    }
  }
});

test("cold start, nearest clear and long frames on the page come straight from the bench files", () => {
  const launch = benchJson("cold-launch.json");
  const nearest = benchJson("nearest-clear.json");
  const built = build(data);
  assert.deepEqual(built.gateA.checksShownMs, launch.checksShownMs);
  assert.deepEqual(built.gateA.nearestClear, nearest.boards);
  assert.equal(built.gateA.maxFrameMs, metrics.maxFrameMs);
  assert.equal(built.gateA.longFrames, metrics.longFrames);
  const gate = section(renderPage(built), "s-gate");
  const median = [...launch.checksShownMs].sort((a, b) => a - b)[Math.floor(launch.checksShownMs.length / 2)];
  assert.ok(gate.includes(`${(median / 1000).toFixed(1)} s`), "checks-shown median");
  for (const b of nearest.boards) assert.ok(gate.includes(`${b.maxFrameMs} ms`), `${b.board} longest frame`);
  assert.ok(gate.includes(`${metrics.maxFrameMs} ms`), "longest frame in the interactive run");
});
