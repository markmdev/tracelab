import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { renderPage } from "../public/js/view.js";
import { validate } from "./validate.mjs";

const read = (p) => JSON.parse(readFileSync(new URL(p, import.meta.url), "utf8"));
const schema = read("../schema/results.schema.json");
const data = read("../public/data/results.json");
const plain = (html) => html.replace(/<[^>]+>/g, " ").replace(/\s+/g, " ");

test("the APK link is an absolute GitHub release download on the published tag", () => {
  const i = data.install;
  assert.equal(i.apkReleaseUrl, `${data.product.repo}/releases/download/${data.product.tag}/${i.apkFile}`);
  for (const bad of [i.apkFile, `assets/${i.apkFile}`, i.apkReleaseUrl.replace("github.com", "tracelab.example"), i.apkReleaseUrl.replace("/releases/download/", "/blob/")]) {
    const d = structuredClone(data);
    d.install.apkReleaseUrl = bad;
    assert.ok(validate(schema, d).some((e) => e.includes("apkReleaseUrl")), bad);
  }
  const d = structuredClone(data);
  delete d.install.apkSha256;
  assert.ok(validate(schema, d).some((e) => e.includes("apkSha256")));
});

test("Download APK points straight at the release, with its hash, size and commands", () => {
  const html = renderPage(data, (p) => `/prefixed/${p}`);
  const a = html.match(/<a class="btn" id="apk" href="([^"]+)">[\s\S]*?Download APK[\s\S]*?<\/a>/);
  assert.ok(a, "Download APK button");
  assert.equal(a[1], data.install.apkReleaseUrl);
  const text = plain(html);
  assert.ok(text.includes(data.install.apkSha256));
  assert.ok(text.includes(`${(data.install.apkBytes / 1e6).toFixed(1)} MB`));
  assert.ok(text.includes(data.install.apkBytes.toLocaleString("en-US")));
  assert.deepEqual(data.install.commands, ["pico-cli app install tracelab-debug.apk --replace", "pico-cli app launch com.tracelab.app"]);
  for (const c of data.install.commands) assert.ok(text.includes(c), c);
  assert.ok(html.includes(`href="${data.product.repo}"`));
});
