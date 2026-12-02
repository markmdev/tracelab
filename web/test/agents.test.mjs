import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, existsSync } from "node:fs";
import { execFileSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { renderPage } from "../public/js/view.js";

const root = fileURLToPath(new URL("../../", import.meta.url));
const data = JSON.parse(readFileSync(new URL("../public/data/results.json", import.meta.url), "utf8"));
const workspace = readFileSync(new URL("android/app/src/main/java/com/tracelab/app/content/Workspace.kt", `file://${root}`), "utf8");
const git = (...args) => execFileSync("git", args, { cwd: root, encoding: "utf8" }).trim();

test("every pico-cli action the page names is one the app publishes", () => {
  assert.ok(data.agents.actions.length >= 4);
  for (const a of data.agents.actions) {
    const words = a.split("_");
    const n = /^\d+$/.test(words.at(-1)) ? words.pop() : null;
    const label = words.join(" ").replace(/^./, (c) => c.toUpperCase());
    const published = n === null
      ? workspace.includes(`"${label}" to`)
      : workspace.includes(`"${label} \${i + 1}" to`) || workspace.includes(`"${label} ${n}" to`);
    assert.ok(published, `${a} is not a published action`);
  }
});

test("each bug the agent loop caught is a real commit with that subject and real files", () => {
  assert.ok(data.agents.bugs.length >= 3);
  for (const b of data.agents.bugs) {
    assert.equal(git("log", "-1", "--format=%s", b.commit), b.subject, b.commit);
    for (const p of b.files) assert.ok(existsSync(`${root}${p}`), p);
    assert.equal(b.commitUrl, `${data.product.repo}/commit/${b.commit}`);
  }
});

test("the agent section links each fix to its commit", () => {
  const html = renderPage(data);
  const sec = html.split('id="s-agents"')[1].split('<section class="sec"')[0];
  for (const b of data.agents.bugs) assert.ok(sec.includes(`href="${b.commitUrl}"`), b.commit);
  for (const a of data.agents.actions) assert.ok(sec.includes(a) || html.split('id="s-pico"')[1].includes(a), a);
});
