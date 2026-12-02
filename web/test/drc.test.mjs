import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, existsSync } from "node:fs";
import { createHash } from "node:crypto";
import { renderPage } from "../public/js/view.js";

const repo = new URL("../../", import.meta.url);
const read = (p) => readFileSync(new URL(p, repo));
const data = JSON.parse(readFileSync(new URL("../public/data/results.json", import.meta.url), "utf8"));
const plain = (html) => html.replace(/<[^>]+>/g, " ").replace(/&#39;/g, "'").replace(/&amp;/g, "&").replace(/\s+/g, " ");
const html = renderPage(data);
const rowHtml = (h, r) => h.split(`data-row="${r.board}/${r.id}"`)[1].split("<tr data-v=")[0];
const prefix = `${data.product.repo}/blob/${data.product.tag}/`;
const repoPath = (url) => {
  assert.ok(url.startsWith(prefix), url);
  return url.slice(prefix.length);
};
const raw = (r, variant = "refilled") => JSON.parse(read(`kicad-drc/${r.board}/${r.id}/${variant}-drc.json`));
const bag = (findings) => findings.map((f) => JSON.stringify([f.type, f.severity, f.description, f.items.map((i) => i.uuid).sort()]));
function newByUuid(base, cand) {
  const left = [...bag(base)];
  return bag(cand).filter((k) => {
    const i = left.indexOf(k);
    if (i < 0) return true;
    left.splice(i, 1);
    return false;
  }).length;
}

test("all 14 KiCad cases are on the page: 3 baselines, 7 checked repairs, 4 negative controls", () => {
  const kinds = data.drcFiles.map((r) => r.kind);
  assert.equal(kinds.length, 14);
  assert.equal(kinds.filter((k) => k === "baseline").length, 3);
  assert.equal(kinds.filter((k) => k === "nearest-clear" || k === "ai-repair").length, 7);
  assert.equal(kinds.filter((k) => k === "negative-control").length, 4);
});

test("every DRC row links to the exact tagged board file whose bytes match its sha256", () => {
  for (const r of data.drcFiles) {
    assert.equal(repoPath(r.links.board), r.boardPath);
    assert.equal(createHash("sha256").update(read(r.boardPath)).digest("hex"), r.exportSha, r.boardPath);
    for (const k of ["drc", "asExportedDrc", "diff"]) {
      if (r.links[k] === null) continue;
      assert.ok(existsSync(new URL(repoPath(r.links[k]), repo)), r.links[k]);
    }
    assert.equal(repoPath(r.links.drc), `kicad-drc/${r.board}/${r.id}/refilled-drc.json`);
    assert.equal(r.links.diff === null, r.kind === "baseline");
    const row = rowHtml(html, r);
    assert.ok(row.includes(`href="${r.links.board}"`) && row.includes(`href="${r.links.drc}"`), `${r.board}/${r.id} links`);
  }
});

test("every row shows the raw report's warnings, errors, unconnected and exit code", () => {
  for (const r of data.drcFiles) {
    for (const variant of ["as-exported", "refilled"]) {
      const drc = raw(r, variant);
      const counts = variant === "refilled" ? r.refilled : r.asExported;
      assert.equal(counts.warnings, drc.violations.filter((v) => v.severity === "warning").length);
      assert.equal(counts.errors, drc.violations.filter((v) => v.severity === "error").length);
      assert.equal(counts.unconnected, drc.unconnected_items.length);
      assert.equal(counts.exit, Number(read(`kicad-drc/${r.board}/${r.id}/${variant}-drc.exit`).toString().trim()));
    }
    const text = plain(rowHtml(html, r));
    const c = r.refilled;
    assert.ok(text.includes(`${c.warnings} ${c.warnings === 1 ? "warning" : "warnings"} · ${c.errors} ${c.errors === 1 ? "error" : "errors"}`), text);
    assert.ok(text.includes(`${c.unconnected} unconnected · exit ${c.exit}`), text);
  }
  const base = Object.fromEntries(data.drcFiles.filter((r) => r.kind === "baseline").map((r) => [r.board, [r.refilled.warnings, r.refilled.errors]]));
  assert.deepEqual(base, { "esp32-fc-rev2": [64, 0], "pico-ice": [114, 12], "ws2812-controller": [38, 9] });
});

test("a row with both errors and warnings renders both", () => {
  const d = structuredClone(data);
  const r = d.drcFiles.find((x) => x.kind === "ai-repair");
  Object.assign(r.refilled, { warnings: 1, errors: 2 });
  assert.match(plain(rowHtml(renderPage(d), r)), /1 warning · 2 errors/);
});

test("new findings match an independent UUID recount of the raw reports, with real multiplicities", () => {
  for (const r of data.drcFiles.filter((x) => x.kind !== "baseline")) {
    const base = raw({ board: r.board, id: "baseline" });
    const cand = raw(r);
    assert.equal(r.newFindings, newByUuid(base.violations, cand.violations), `${r.board}/${r.id}`);
    assert.equal(r.newUnconnected, newByUuid(base.unconnected_items, cand.unconnected_items), `${r.board}/${r.id}`);
    const sum = (unc) => r.newItems.filter((f) => (f.type === "unconnected_items") === unc).reduce((n, f) => n + f.count, 0);
    assert.equal(sum(false), r.newFindings);
    assert.equal(sum(true), r.newUnconnected);
  }
});

test("the actual negative controls are caught, and the page shows every grouped hit with its count", () => {
  const controls = Object.fromEntries(data.drcFiles.filter((r) => r.kind === "negative-control").map((r) => [`${r.board}/${r.id}`, r]));
  for (const id of ["esp32-fc-rev2/negative-control-lid-a", "esp32-fc-rev2/negative-control-lid-b"]) {
    const r = controls[id];
    assert.equal(r.newFindings, 3);
    assert.equal(r.newUnconnected, 2);
    assert.ok(r.newItems.filter((f) => f.type !== "unconnected_items").every((f) => f.type === "track_dangling"));
    const text = plain(rowHtml(html, r));
    assert.match(text, /warning · track_dangling × 2 · Track \[\+5V\] on F\.Cu, length 0\.9670 mm/);
    assert.match(text, /warning · track_dangling · Track \[\+5V\] on F\.Cu, length 4\.9180 mm/);
  }
  const pico = controls["pico-ice/negative-control-lid-a"];
  assert.deepEqual([pico.newFindings, pico.newUnconnected], [0, 1]);
  assert.ok(pico.newItems[0].items.some((i) => i.startsWith("Pad 1 [/ICE_DONE] of R25")));
  const ws = controls["ws2812-controller/negative-control-lid-a"];
  assert.deepEqual([ws.newFindings, ws.newUnconnected], [0, 1]);
  assert.ok(ws.newItems[0].items.some((i) => i.startsWith("PTH pad 1 [+5V] of C3")));
});

test("the Flight Controller baseline says it is a cosmetic derivative", () => {
  const r = data.drcFiles.find((x) => x.board === "esp32-fc-rev2" && x.kind === "baseline");
  assert.match(r.label, /cosmetic derivative/);
  assert.match(plain(rowHtml(html, r)), /Not the untouched upstream file/);
});
