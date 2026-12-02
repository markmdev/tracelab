import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { renderPage, renderTrial } from "../public/js/view.js";

const data = JSON.parse(readFileSync(new URL("../public/data/results.json", import.meta.url), "utf8"));
const plain = (html) => html.replace(/<[^>]+>/g, " ").replace(/&#39;/g, "'").replace(/&amp;/g, "&").replace(/\s+/g, " ");

function dataNumbers(...values) {
  const nums = new Set();
  const strs = [];
  const add = (n) => {
    for (const v of [n, n / 1000]) for (let dp = 0; dp <= 4; dp++) nums.add(Math.abs(v).toFixed(dp));
    nums.add(String(Math.abs(n)));
    nums.add(Math.abs(n).toLocaleString("en-US"));
  };
  const visit = (v) => {
    if (typeof v === "number") add(v);
    else if (typeof v === "string") strs.push(v);
    else if (v && typeof v === "object") Object.values(v).forEach(visit);
  };
  values.forEach(visit);
  return { nums, strs };
}

test("trial 2 reports its recorded 12.1 s proposal-to-export, never 9.1 s", () => {
  const text = plain(renderTrial(data, 1));
  assert.equal(data.trials[1].proposalToExportMs, 12105);
  assert.match(text, /Proposal to export 12\.1 s of 20 s/);
  assert.match(text, /12\.1 s · exported/);
  assert.doesNotMatch(plain(renderPage(data)), /\b9\.1 s/);
});

test("every number in each AI trial comes from the data", () => {
  data.trials.forEach((t, i) => {
    const { nums, strs } = dataNumbers(t, data.aiLimits, data.views.retry.needsGapMm, data.trials.length);
    const text = plain(renderTrial(data, i));
    for (const m of text.matchAll(/(?<![A-Za-z0-9_.…])\d[\d,]*(?:\.\d+)?/g)) {
      const tok = m[0];
      assert.ok(nums.has(tok) || strs.some((s) => s.includes(tok)), `trial ${i + 1}: "${tok}" is not in the data`);
    }
  });
});

test("each AI call shows its own request ID, timing, tokens and cost", () => {
  data.trials.forEach((t, i) => {
    const text = plain(renderTrial(data, i));
    for (const c of t.calls) {
      assert.ok(text.includes(c.requestId), c.requestId);
      assert.ok(text.includes(`model ${(c.providerMs / 1000).toFixed(2)} s`));
      assert.ok(text.includes(`${c.inTok.toLocaleString("en-US")} in / ${c.outTok} out`));
      assert.ok(text.includes(`$${c.costUsd.toFixed(4)}`));
    }
    assert.ok(text.includes("Schema"));
    assert.ok(text.includes(`Plan gap ${t.calls.find((c) => c.kind === "fit").ribGapMm.toFixed(3)} mm. Needs more than 0.45`));
  });
});

test("total AI spend is shown against the cap", () => {
  assert.match(plain(renderPage(data)), /\$0\.2203 of the \$0\.25 cap/);
});

test("pending boards say so and show no fault numbers", () => {
  const html = renderPage(data);
  const cards = html.split('<article class="bcard"').slice(1);
  data.boards.forEach((b, i) => {
    const text = plain(cards[i]);
    if (b.pending) {
      assert.match(text, /KiCad run pending/);
      assert.doesNotMatch(text, /Planted fault|Repair pose/);
    } else {
      assert.match(text, /Planted fault/);
    }
  });
  const unchecked = data.boards.filter((b) => !data.drcFiles.some((r) => r.board === b.id)).length;
  assert.equal((html.match(/class="pendrow"/g) ?? []).length, unchecked);
});

test("headline counts new findings only across the checked repairs", () => {
  const exact = "0 new KiCad 8.0.9 findings across 7 checked repairs after zone refill.";
  assert.ok(plain(renderPage(data)).includes(exact));
  const extra = structuredClone(data);
  extra.drcFiles.push({ ...structuredClone(extra.drcFiles.find((r) => r.kind === "negative-control")), id: "negative-control-extra" });
  assert.ok(plain(renderPage(extra)).includes(exact));
  const dirty = structuredClone(data);
  dirty.drcFiles.find((r) => r.kind === "ai-repair").newFindings = 2;
  assert.ok(plain(renderPage(dirty)).includes("2 new KiCad 8.0.9 findings across 7 checked repairs after zone refill."));
  const one = structuredClone(data);
  one.drcFiles = one.drcFiles.filter((r) => r.board === one.boards[0].id);
  assert.ok(plain(renderPage(one)).includes("0 new KiCad 8.0.9 findings across 5 checked repairs after zone refill."));
  const ownWords = renderPage(data).replace(/<a class="cm"[^>]*>[\s\S]*?<\/a>/g, "");
  assert.doesNotMatch(plain(ownWords), /[Ee]very export|\bClean\b/);
});

test("negative controls report caught and not caught honestly", () => {
  const html = renderPage(data);
  assert.match(html, /<span class="res caught"><i><\/i>Caught<\/span>/);
  assert.doesNotMatch(html, /Not caught/);
  const d = structuredClone(data);
  const control = d.drcFiles.find((r) => r.kind === "negative-control");
  control.newFindings = 0;
  control.newUnconnected = 0;
  assert.match(renderPage(d), /<span class="res miss"><i><\/i>Not caught<\/span>/);
});

test("the exact kicad-cli command is printed", () => {
  assert.ok(plain(renderPage(data)).includes(data.drc.command));
});
