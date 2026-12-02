import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { renderPage, summarize } from "../public/js/view.js";

const data = JSON.parse(readFileSync(new URL("../public/data/results.json", import.meta.url), "utf8"));
const plain = (html) => html.replace(/<[^>]+>/g, " ").replace(/&#39;/g, "'").replace(/&amp;/g, "&").replace(/\s+/g, " ");

test("the hero and receipt open on the product, with numbers from the data and no desktop solver time", () => {
  const html = renderPage(data);
  const top = html.split("</header>")[1].split('<section class="sec"')[0];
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
  assert.ok(text.indexOf(data.install.commands[0]) > 0, "install commands");
});
