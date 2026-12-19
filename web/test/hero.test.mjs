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
