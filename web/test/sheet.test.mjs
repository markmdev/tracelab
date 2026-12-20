import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { INDEX, renderPage } from "../public/js/view.js";
import { sectionFrame, sectionSvg } from "../public/js/section.js";
import { fitSection } from "../scripts/sync-results.mjs";

const read = (p) => readFileSync(new URL(p, import.meta.url), "utf8");
const data = JSON.parse(read("../public/data/results.json"));
const sections = JSON.parse(read("../../bench/fit-sections.json"));
const html = renderPage(data);
const plain = (h) => h.replace(/<wbr>/g, "").replace(/<[^>]+>/g, " ").replace(/\s+/g, " ");
const cut = (b) => {
  const board = sections.boards.find((x) => x.id === b.id);
  return { board, lid: board.lids.find((l) => `Lid ${l.id}` === b.fault.lid) };
};
const ids = [...html.matchAll(/\sid="([^"]+)"/g)].map((m) => m[1]);
const dialog = (id) => html.slice(html.indexOf(`<dialog class="sheetd" id="${id}"`)).split("</dialog>")[0];

const V101_IDS = ["apk", "cmd", "copy", "copyMsg", "shot", "s-receipt", "s-pico", "s-pico-h", "s-boards", "s-boards-h", "s-fit", "s-fit-h", "lc", "s-ai", "s-ai-h", "tab-0", "tab-1", "tab-2", "trial", "s-drc", "s-drc-h", "s-gate", "s-gate-h", "s-agents", "s-agents-h", "s-thermal", "s-thermal-h", "hov", "runs", "s-limits", "s-limits-h"];

test("every hash the v1.0.1 sheet answered still lands on exactly one element", () => {
  for (const id of V101_IDS) assert.equal(ids.filter((x) => x === id).length, 1, id);
  assert.equal(new Set(ids).size, ids.length, "no duplicate ids");
});

test("every in-page link points at an element that exists", () => {
  const targets = [...html.matchAll(/href="#([^"]+)"/g)].map((m) => m[1]);
  assert.ok(targets.length >= INDEX.length);
  for (const t of targets) assert.ok(ids.includes(t), `#${t}`);
  for (const t of [...html.matchAll(/data-open="([^"]+)"/g)].map((m) => m[1])) assert.ok(html.includes(`<dialog class="sheetd" id="${t}"`), t);
});

test("the index panel lists all nine sections in page order", () => {
  const links = [...dialog("s-index").matchAll(/<li><a href="#([^"]+)">/g)].map((m) => m[1]);
  const order = [...html.matchAll(/<section class="sec" id="([^"]+)"/g)].map((m) => m[1]);
  assert.equal(links.length, 9);
  assert.deepEqual(links, order);
});

test("the install panel holds the commands, the full hash, the signature and the package", () => {
  const text = plain(dialog("s-install"));
  const i = data.install;
  for (const c of i.commands) assert.ok(text.includes(c), c);
  assert.ok(text.includes(`shasum -a 256 ${i.apkFile}`));
  assert.ok(text.includes(i.apkSha256));
  assert.ok(text.includes(i.apkBytes.toLocaleString("en-US")));
  assert.ok(text.includes(`${i.signature.scheme} · ${i.signature.certificate}`));
  assert.ok(text.includes(`${i.package} · version ${i.versionName}`));
  assert.match(text, /a debug build, not a store release/);
  assert.match(text, /only been run on the emulator/);
  assert.equal(data.product.tag, `v${i.versionName}`);
});

test("reference tables sit in folds that a deep link can open", () => {
  for (const id of ["drc-files", "thermal-boards", "thermal-assumptions", ...data.boards.filter((b) => !b.pending).map((b) => `fit-${b.id}`)]) {
    assert.ok(html.includes(`<details class="fold" id="${id}">`), id);
  }
  const drc = html.slice(html.indexOf('<section class="sec" id="s-drc"')).split("</section>")[0];
  assert.ok(drc.indexOf('<details class="fold" id="drc-files">') < drc.indexOf('<table class="drc">'));
});

test("each board's section is the engine's own solids, cut at both poses and slid by the repair", () => {
  for (const b of data.boards.filter((x) => !x.pending)) {
    const { board, lid } = cut(b);
    const s = b.section;
    assert.deepEqual(s, fitSection(lid, board, b.fault, b.repair), b.id);
    const cross = s.axis === "x" ? "y" : "x";
    assert.ok(Math.abs(s.cuts.repaired.atMm - s.cuts.clash.atMm - (b.repair.pose[cross] - lid.designedPose[cross])) < 1e-3, `${b.id}: the repaired cut follows the part`);
    const shown = (drawn, published, what) => assert.ok(Math.abs(drawn - published) <= 0.005 + 1e-9, `${b.id} ${what}: drawn ${drawn}, published ${published}`);
    for (const [state, part] of [["clash", s.part.clash], ["repaired", s.part.repaired]]) {
      const rib = s.cuts[state].lid.find((r) => r.kind === "LID_RIB");
      assert.deepEqual({ minMm: rib.minMm, maxMm: rib.maxMm, bottomAboveBoardMm: rib.zMinMm }, s.rib, `${b.id} ${state} rib`);
      const below = (part.minMm + part.maxMm) / 2 < (rib.minMm + rib.maxMm) / 2;
      shown(below ? rib.minMm - part.maxMm : part.minMm - rib.maxMm, state === "clash" ? b.fault.planGapMm.before : b.fault.planGapMm.after, `${state} gap`);
    }
    const plate = s.cuts.repaired.lid.filter((r) => r.kind === "LID_PLATE" && r.maxMm > s.part.repaired.minMm && r.minMm < s.part.repaired.maxMm);
    assert.ok(plate.length > 0, `${b.id}: the lid plate is over the repaired part`);
    for (const r of plate) shown(r.zMinMm - s.part.heightMm - s.zStackMm, b.fault.closureMm.after, "closure after");
    shown(s.rib.bottomAboveBoardMm - s.part.heightMm - s.zStackMm, b.fault.closureMm.before, "closure before");
    assert.deepEqual(s.copper, board.copper);
    assert.equal(s.copper.length, b.copperLayers);
  }
});

test("the section refuses geometry that disagrees with the fit check", () => {
  const b = data.boards.find((x) => !x.pending);
  const { board, lid: real } = cut(b);
  const [lo, hi] = real.axis === "x" ? ["minX", "maxX"] : ["minY", "maxY"];
  const edited = (edit) => {
    const lid = structuredClone(real);
    edit(lid.solids.find((s) => s.kind === "LID_RIB"), lid.designedCut.solids.find((s) => s.id.startsWith("rib ")));
    return lid;
  };
  for (const shift of [0.2, 0.00505]) {
    const slid = edited((solid, engine) => {
      solid[lo] += shift;
      solid[hi] += shift;
      engine.min += shift;
      engine.max += shift;
    });
    assert.throws(() => fitSection(slid, board, b.fault, b.repair), /drawn gaps .* don't match the fit check/, `rib slid ${shift} mm`);
  }
  for (const lift of [0.2, 0.00505]) {
    const lifted = edited((solid) => { solid.zMinMm += lift; });
    assert.throws(() => fitSection(lifted, board, b.fault, b.repair), /drawn closures .* don't match the fit check/, `rib bottom raised ${lift} mm`);
  }
  const moved = edited((solid) => {
    solid[lo] += 0.2;
    solid[hi] += 0.2;
  });
  assert.throws(() => fitSection(moved, board, b.fault, b.repair), /differently from the engine/);
  const turned = structuredClone(b.repair);
  turned.pose.rot += 90;
  assert.throws(() => fitSection(real, board, b.fault, turned), /turns the part/);
});

test("the Clash readout places the fault under the benchmark lid, not in the source board", () => {
  assert.equal(html.split("As designed<small>Original placement under the benchmark lid</small>").length - 1, data.boards.filter((b) => !b.pending).length);
  assert.doesNotMatch(plain(html), /fault is in the source board/i);
});

test("each drawing is to one scale and moves the part by the repair's travel", () => {
  for (const b of data.boards.filter((x) => !x.pending)) {
    for (const size of ["wide", "compact"]) {
      const f = sectionFrame(b, size);
      const s = b.section;
      const svg = sectionSvg(b, size);
      assert.ok(Math.abs((f.X(s.rib.maxMm) - f.X(s.rib.minMm)) / (s.rib.maxMm - s.rib.minMm) - (f.Y(0) - f.Y(1))) < 1e-9, "x and z share a scale");
      assert.ok(Math.abs(f.travelPx - (s.part.repaired.minMm - s.part.clash.minMm) * f.k) < 1e-9);
      assert.ok(svg.includes(`style="--travel:${f.travelPx.toFixed(1)}px"`));
      for (const mm of [s.part.clash.minMm, s.part.clash.maxMm, s.part.repaired.minMm, s.part.repaired.maxMm, s.rib.minMm, s.rib.maxMm]) {
        assert.ok(f.X(mm) >= f.left && f.X(mm) <= f.w - f.right, `${b.id} ${size}: ${mm} mm is inside the plot`);
      }
      const text = plain(svg);
      const sg = (v) => `${v < 0 ? "−" : "+"}${Math.abs(v).toFixed(2)}`;
      assert.ok(text.includes(sg(b.fault.closureMm.before)), "clash depth in the drawing");
      assert.ok(text.includes(sg(b.fault.planGapMm.after)), "repaired gap in the drawing");
      assert.ok(svg.includes(">modeled benchmark lid<"));
    }
  }
});

test("the stage flips every board between its clash and its repair, with the KiCad result for each", () => {
  const stage = html.slice(html.indexOf('<figure class="stage" id="fit" data-state="clash">')).split("</figure>\n  </div>")[0];
  const checked = data.boards.filter((b) => !b.pending);
  assert.equal(stage.split('<div class="pane"').length - 1, checked.length);
  assert.equal((stage.match(/<div class="pane" data-board="\d+" hidden>/g) ?? []).length, checked.length - 1, "one board shows at a time");
  assert.match(stage, /<button type="button" aria-pressed="true" data-f="clash">Clash<\/button><button type="button" aria-pressed="false" data-f="repaired">Repaired<\/button>/);
  checked.forEach((b, j) => {
    const pane = stage.split('<div class="pane"')[j + 1];
    const base = data.drcFiles.find((r) => r.board === b.id && r.kind === "baseline");
    const fixed = data.drcFiles.find((r) => r.board === b.id && r.exportSha === b.repair.exportSha);
    const text = plain(pane);
    assert.ok(text.includes(`${base.refilled.warnings} ${base.refilled.warnings === 1 ? "warning" : "warnings"} · ${base.refilled.errors} ${base.refilled.errors === 1 ? "error" : "errors"}`), `${b.id} baseline`);
    assert.equal(fixed.newFindings + fixed.newUnconnected, 0);
    assert.match(pane, /<a href="#s-drc">No new findings<\/a>/);
    assert.ok(text.includes(`moved ${b.repair.movedMm.toFixed(2)} mm`));
  });
});

test("the category wording and PICO CLI's role are stated, and every command named is one the scripts run", () => {
  const text = plain(html);
  assert.match(text, /Native Spatial SDK/);
  assert.match(text, /Agentic Workflow/);
  const scripts = readdirSync(new URL("../../tools/", import.meta.url)).filter((f) => f.endsWith(".sh")).map((f) => read(`../../tools/${f}`)).join("\n");
  const role = data.agents.picoCli;
  assert.ok(role.does.length >= 3 && role.doesNot.length >= 3);
  for (const row of role.does) {
    for (const c of row.commands) {
      assert.ok(scripts.includes(`${c} `), `${c} is not in the tool scripts`);
      assert.ok(html.includes(`<code>${c}</code>`), c);
    }
    assert.ok(text.includes(row.role.replace(/\s+/g, " ")), row.role);
  }
  for (const no of role.doesNot) assert.ok(text.includes(no), no);
  assert.doesNotMatch(scripts, /pico-cli (input|interact (drag|swipe|pointer))/);
});

test("every pico-cli command the page prints is one the tool scripts run", () => {
  const scripts = readdirSync(new URL("../../tools/", import.meta.url)).filter((f) => f.endsWith(".sh")).map((f) => read(`../../tools/${f}`)).join("\n");
  const printed = [...html.matchAll(/<code[^>]*>([\s\S]*?)<\/code>/g)].map((m) => plain(m[1]).trim()).filter((c) => c.startsWith("pico-cli"));
  assert.ok(printed.length >= 10);
  for (const c of printed) {
    const words = c.split(" ");
    const command = words.slice(0, 1 + words.slice(1).findIndex((w) => !/^[a-z]+$/.test(w)) || words.length).join(" ");
    assert.ok(scripts.includes(`${command} `), `"${command}" is printed on the page but no tool script runs it`);
  }
});
