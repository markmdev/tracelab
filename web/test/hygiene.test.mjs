import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync, existsSync } from "node:fs";
import { join, extname, relative } from "node:path";
import { fileURLToPath } from "node:url";

const web = fileURLToPath(new URL("..", import.meta.url));
const pub = join(web, "public");
const walk = (dir) => readdirSync(dir, { withFileTypes: true }).flatMap((e) => (e.name === "node_modules" ? [] : e.isDirectory() ? walk(join(dir, e.name)) : [join(dir, e.name)]));
const files = walk(web);
const code = files.filter((f) => [".html", ".css", ".js", ".mjs"].includes(extname(f)));
const text = files.filter((f) => [".html", ".css", ".js", ".mjs", ".json", ".txt"].includes(extname(f)));
const src = (f) => readFileSync(f, "utf8");
const local = ["", "Users", ""].join("/");

test("no local machine paths anywhere in web/", () => {
  for (const f of text) assert.ok(!src(f).includes(local), relative(web, f));
});

test("no local machine paths in bench/, tools/kicad/ or the DRC diffs", () => {
  const root = fileURLToPath(new URL("../..", import.meta.url));
  const extra = [...walk(join(root, "bench")), ...walk(join(root, "tools", "kicad")).filter((f) => !f.includes("__pycache__")), ...walk(join(root, "kicad-drc")).filter((f) => f.endsWith("diff-vs-baseline.json"))];
  for (const f of extra) assert.ok(!src(f).includes(local), relative(root, f));
});

test("no external URLs in code except GitHub anchor hrefs", () => {
  const url = /https?:\/\/[^\s"'`)<>]+/g;
  for (const f of code) {
    const s = src(f);
    for (const m of s.matchAll(url)) {
      const before = s.slice(Math.max(0, m.index - 6), m.index);
      assert.ok(before.endsWith('href="') && /^https:\/\/github\.com\//.test(m[0]), `${relative(web, f)}: ${m[0]}`);
    }
  }
});

test("data links only point at GitHub", () => {
  const s = src(join(pub, "data", "results.json"));
  for (const m of s.matchAll(/https?:\/\/[^\s"]+/g)) assert.match(m[0], /^https:\/\/github\.com\//);
});

test("no code comments", () => {
  for (const f of code) {
    const s = src(f);
    const name = relative(web, f);
    assert.ok(!s.includes("<" + "!--"), `${name}: HTML comment`);
    assert.ok(!s.includes("/" + "*"), `${name}: block comment`);
    for (const line of s.split("\n")) {
      const m = /(^|[\s;{}(),])\/\/(?!\s*WHY:)/.exec(line);
      assert.ok(!m, `${name}: line comment: ${line.trim()}`);
    }
  }
});

test("/ and /results ship the same page", () => {
  const root = src(join(pub, "index.html"));
  const sub = src(join(pub, "results", "index.html"));
  assert.equal(sub, root.replaceAll('"./', '"../'));
});

test("every local asset the shells and stylesheet reference exists", () => {
  const html = src(join(pub, "index.html"));
  for (const m of html.matchAll(/(?:href|src)="\.\/([^"]+)"/g)) assert.ok(existsSync(join(pub, m[1])), m[1]);
  const css = src(join(pub, "css", "site.css"));
  for (const m of css.matchAll(/url\(\.\.\/([^)]+)\)/g)) assert.ok(existsSync(join(pub, m[1])), m[1]);
});

test("each bundled font family ships its licence", () => {
  assert.match(src(join(pub, "fonts", "OFL-Archivo.txt")), /The Archivo Project Authors[\s\S]*SIL OPEN FONT LICENSE Version 1\.1/);
  assert.match(src(join(pub, "fonts", "OFL-DM-Mono.txt")), /The DM Mono Project Authors[\s\S]*SIL OPEN FONT LICENSE Version 1\.1/);
});
