import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { renderPage, summarize } from "../public/js/view.js";

const data = JSON.parse(readFileSync(new URL("../public/data/results.json", import.meta.url), "utf8"));
const plain = (html) => html.replace(/<[^>]+>/g, " ").replace(/&#39;/g, "'").replace(/&amp;/g, "&").replace(/\s+/g, " ");
const html = renderPage(data);
const top = html.split("</header>")[1].split('<section class="sec"')[0];

test("the hero and receipt open on the product, with numbers from the data and no desktop solver time", () => {
  const text = plain(top);
  const s = summarize(data);
  const f = s.heroBoard.fault;
  assert.ok(text.includes(`${Math.abs(f.closureMm.before).toFixed(2)} mm`), "clash depth");
  assert.ok(text.includes(`+${f.planGapMm.after.toFixed(2)} mm`), "repaired gap");
  assert.ok(text.includes(s.heroTrial.exportSha.slice(0, 8)), "hero export hash");
  assert.ok(text.includes(`${data.gateA.rayProbes.passed}/${data.gateA.rayProbes.total}`), "ray probes");
  assert.ok(text.includes(data.product.tag), "APK version");
  assert.ok(/<a class="btn" id="apk" href="([^"]+)"/.exec(top)?.[1] === data.install.apkReleaseUrl, "Download APK in the hero");
  for (const v of [data.thermal.p50Ms, data.thermal.p95Ms, data.thermal.maxMs]) assert.ok(!text.includes(v.toFixed(2)), `desktop solver ${v}`);
  assert.doesNotMatch(text, /JVM|thermal solve/i);
});

test("Screen 1 says the lids are modeled and the run was emulator-only, before any section", () => {
  const stage = top.slice(top.indexOf('<figure class="stage"'), top.indexOf("</figure>", top.indexOf('<figcaption class="figcap"')));
  const text = plain(stage);
  assert.match(text, /each lid is a modeled benchmark lid built against its board, not a shipping enclosure/);
  assert.ok(text.includes(`Run on ${data.product.emulator} only, not on a headset`));
  const drawings = stage.split('<svg class="sx"').slice(1).map((x) => x.split("</svg>")[0]);
  assert.equal(drawings.length, data.boards.length * 2);
  for (const drawing of drawings) assert.ok(drawing.includes(">modeled benchmark lid<"), "the lid is labelled inside every drawing");
});

test("Screen 1 carries no section index, install block or checksum ledger", () => {
  const header = html.split("</header>")[0];
  assert.doesNotMatch(header, /href="#s-/);
  const hero = top.split('<figure class="stage"')[0];
  for (const c of data.install.commands) assert.ok(!hero.includes(c), c);
  assert.ok(!hero.includes(data.install.apkSha256), "the full hash lives in the install panel");
  assert.ok(hero.includes(`${data.install.apkSha256.slice(0, 8)}…${data.install.apkSha256.slice(-6)}`), "short hash by the download");
  assert.match(hero, /<button type="button" class="lnk" data-open="s-install"/);
});

const picks = (part) => [...part.matchAll(/<span class="bd" data-board="(\d+)"( hidden)?>([\s\S]*?)<\/span>/g)].map((m) => ({ board: Number(m[1]), shown: !m[2], text: plain(m[3]).trim() }));
const stageBoards = data.boards.filter((b) => !b.pending && b.section);
const featured = stageBoards.indexOf(summarize(data).heroBoard);
const ownNumber = (b) => (b.fault.planGapMm.before < 0 ? Math.abs(b.fault.closureMm.before) : b.fault.planGapMm.before).toFixed(2);

test("each board has its own opener, and the page opens on the drone's", () => {
  const h1 = picks(/<h1>([\s\S]*?)<\/h1>/.exec(top)[1]);
  const lede = picks(/<p class="lede">([\s\S]*?)<\/p>/.exec(top)[1]);
  for (const part of [h1, lede]) {
    assert.deepEqual(part.map((p) => p.board), stageBoards.map((_, j) => j));
    assert.deepEqual(part.filter((p) => p.shown).map((p) => p.board), [featured]);
  }
  assert.equal(h1[featured].text, "This drone’s case won’t close.");
  assert.equal(lede[featured].text, "A capacitor sticks 2.06 mm into a modeled benchmark lid. Move it in PICO space, watch the copper reroute, and export a KiCad 8 board with no new DRC findings.");
  stageBoards.forEach((b, j) => {
    assert.ok(lede[j].text.includes(`${ownNumber(b)} mm`), `${b.id}: ${lede[j].text}`);
    if (j === featured) return;
    assert.doesNotMatch(`${h1[j].text} ${lede[j].text}`, /drone|capacitor/, b.id);
    assert.ok(lede[j].text.includes(b.part.ref), `${b.id} names its own part`);
    for (const other of stageBoards.filter((x) => x !== b)) assert.ok(!lede[j].text.includes(`${ownNumber(other)} mm`), `${b.id} quotes ${other.id}'s number`);
  });
});

test("the receipt's export hash is the picked board's own checked repair", () => {
  const strip = html.slice(html.indexOf('id="s-receipt"')).split("</section>")[0];
  const shas = picks(strip);
  assert.deepEqual(shas.map((p) => p.board), stageBoards.map((_, j) => j));
  assert.deepEqual(shas.filter((p) => p.shown).map((p) => p.board), [featured]);
  assert.equal(new Set(shas.map((p) => p.text)).size, stageBoards.length, "one hash per board");
  stageBoards.forEach((b, j) => {
    assert.equal(shas[j].text, b.repair.exportSha.slice(0, 8), b.id);
    const row = data.drcFiles.find((r) => r.board === b.id && r.exportSha === b.repair.exportSha);
    assert.ok(row && row.kind !== "baseline" && row.kind !== "negative-control", `${b.id}: the hash is a checked repair's`);
    assert.equal(row.newFindings + row.newUnconnected, 0, `${b.id}: that repair added nothing in KiCad`);
  });
});
