import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, existsSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { join, dirname, resolve } from "node:path";
import { renderPage } from "../public/js/view.js";

const pub = fileURLToPath(new URL("../public/", import.meta.url));
const repo = new URL("../../", import.meta.url);
const data = JSON.parse(readFileSync(join(pub, "data/results.json"), "utf8"));
const plain = (html) => html.replace(/<[^>]+>/g, " ").replace(/&#39;/g, "'").replace(/&amp;/g, "&").replace(/\s+/g, " ");
const shells = ["index.html", "results/index.html"];

test("both shells link an SVG and an ICO favicon that exist", () => {
  for (const shell of shells) {
    const html = readFileSync(join(pub, shell), "utf8");
    const icons = [...html.matchAll(/<link rel="icon" href="([^"]+)"([^>]*)>/g)];
    const resolved = icons.map(([, href, rest]) => ({ path: resolve(dirname(join(pub, shell)), href), rest }));
    const svg = resolved.find((i) => i.path.endsWith(".svg"));
    const ico = resolved.find((i) => i.path.endsWith(".ico"));
    assert.ok(svg && /type="image\/svg\+xml"/.test(svg.rest), `${shell}: SVG icon`);
    assert.ok(ico, `${shell}: ICO icon`);
    for (const i of [svg, ico]) assert.ok(existsSync(i.path), `${shell}: ${i.path}`);
  }
  const ico = readFileSync(join(pub, "favicon.ico"));
  assert.deepEqual([...ico.subarray(0, 4)], [0, 0, 1, 0], "ICO header");
  assert.ok(ico.readUInt16LE(4) >= 1, "at least one image");
  assert.match(readFileSync(join(pub, "favicon.svg"), "utf8"), /^<svg[^>]+xmlns="http:\/\/www\.w3\.org\/2000\/svg"/);
});

test("every TRACELAB link in the page, the data and the README is on the published tag", () => {
  const tag = data.product.tag;
  const tagged = /github\.com\/markmdev\/tracelab\/(?:blob|tree|raw|releases\/download|releases\/tag)\/([^/)\s"]+)/g;
  const sources = {
    page: renderPage(data),
    data: JSON.stringify(data),
    readme: readFileSync(new URL("README.md", repo), "utf8")
  };
  for (const [name, s] of Object.entries(sources)) {
    const tags = [...s.matchAll(tagged)].map((m) => m[1]);
    assert.ok(tags.length > 0, name);
    for (const t of tags) assert.equal(t, tag, `${name} links ${t}`);
  }
  assert.equal(data.install.apkReleaseUrl, `${data.product.repo}/releases/download/${tag}/${data.install.apkFile}`);
});

test("every thermal CSV source is a link to the tagged file", () => {
  const html = renderPage(data);
  const sec = html.split('id="s-thermal"')[1].split('<section class="sec"')[0];
  const csvs = [data.thermal.source, ...data.thermal.boards.map((b) => b.csv)];
  for (const csv of csvs) {
    assert.ok(existsSync(new URL(csv, repo)), csv);
    assert.ok(sec.includes(`href="${data.product.repo}/blob/${data.product.tag}/${csv}"`), csv);
  }
});

test("mm figures round half-up to 2 dp everywhere", () => {
  const d = structuredClone(data);
  const pico = d.boards.find((b) => b.id === "pico-ice");
  pico.fault.planGapMm.after = 0.475;
  pico.fault.closureMm.before = -0.805;
  const card = plain(renderPage(d).split('<article class="bcard"')[1 + d.boards.indexOf(pico)].split("</article>")[0]);
  assert.match(card, /\+0\.48 mm/);
  assert.match(card, /−0\.81 →/);
});
