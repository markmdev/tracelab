import { test, before, after } from "node:test";
import assert from "node:assert/strict";
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { extname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright";

const root = fileURLToPath(new URL("../../public/", import.meta.url));
const TYPES = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css", ".json": "application/json", ".png": "image/png", ".webp": "image/webp", ".jpg": "image/jpeg", ".svg": "image/svg+xml", ".woff2": "font/woff2" };
const VIEWS = [
  { name: "1440 × 900", viewport: { width: 1440, height: 900 } },
  { name: "1280 × 800", viewport: { width: 1280, height: 800 } },
  { name: "390 × 844", viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true }
];
const TABLET = [
  { name: "820 × 960", viewport: { width: 820, height: 960 } },
  { name: "768 × 960", viewport: { width: 768, height: 960 } },
  { name: "620 × 960", viewport: { width: 620, height: 960 } }
];
const WIDE = [{ name: "1728 × 1000", viewport: { width: 1728, height: 1000 } }];
const SOLID = "enclosure";
const AIR = "air";
const BOARD = "board";
const PROBES = [
  { board: "esp32-fc-rev2", points: [[98.2, 8, SOLID, "H3 mounting boss"], [94.5, 8, AIR, "between the rib and the boss"], [92, 8, SOLID, "rib"], [92, 3, AIR, "under the rib"], [80, 12.8, SOLID, "lid plate"], [80, 12.2, AIR, "under the lid"], [80, -0.8, BOARD, "board"]] },
  { board: "pico-ice", points: [[79, 5, AIR, "lid opening past x 77.81"], [75, 5, SOLID, "lid plate"], [75, 4.3, SOLID, "lid plate"], [75, 3.7, AIR, "under the lid"], [76.95, 2, SOLID, "fence"], [77.5, 2, AIR, "beside the fence"], [79, -0.8, BOARD, "board"]] },
  { board: "ws2812-controller", points: [[75, 17, SOLID, "lid plate"], [75, 16.3, SOLID, "lid plate"], [75, 15.7, AIR, "under the lid"], [71, 12, SOLID, "edge rib"], [71, 9, AIR, "under the edge rib"], [80, -0.8, BOARD, "board"]] }
];
const COPPER_MM = {
  "esp32-fc-rev2": [0.0275, 0.1625, 1.4375, 1.5725],
  "pico-ice": [0.0275, 0.152, 1.4322, 1.5567],
  "ws2812-controller": [0.0275, 1.5725]
};

let server;
let browser;
let origin;

before(async () => {
  server = createServer(async (req, res) => {
    const path = decodeURIComponent(req.url.split(/[?#]/)[0]);
    const body = await readFile(join(root, path.endsWith("/") ? `${path}index.html` : path)).catch((e) => {
      if (e.code !== "ENOENT") throw e;
      return null;
    });
    res.writeHead(body ? 200 : 404, { "content-type": TYPES[extname(path)] ?? (path.endsWith("/") ? "text/html" : "application/octet-stream") });
    res.end(body ?? "");
  });
  await new Promise((done) => server.listen(0, "127.0.0.1", done));
  origin = `http:${"/".repeat(2)}127.0.0.1:${server.address().port}`;
  browser = await chromium.launch();
});

after(async () => {
  await browser?.close();
  await new Promise((done) => server.close(done));
});

async function eachView(run, path = "/", views = VIEWS) {
  for (const { name, ...options } of views) {
    const context = await browser.newContext({ ...options, reducedMotion: "reduce", permissions: ["clipboard-read", "clipboard-write"] });
    const page = await context.newPage();
    const errors = [];
    page.on("pageerror", (e) => errors.push(String(e)));
    await page.goto(origin + path);
    await page.waitForSelector("#fit");
    try {
      await run({ page, context, view: name, desktop: !options.isMobile });
      assert.deepEqual(errors, [], `${name}: page errors`);
    } finally {
      await context.close();
    }
  }
}

const hash = (page) => page.evaluate(() => location.hash);
const openPanel = (page) => page.evaluate(() => document.querySelector("dialog[open]")?.id ?? null);
const settle = (page) => page.evaluate(() => new Promise((done) => requestAnimationFrame(() => setTimeout(done, 60))));

async function show(page, boardId, state) {
  const index = await page.evaluate(async (id) => {
    const data = await (await fetch("./data/results.json")).json();
    return data.boards.filter((b) => !b.pending && b.section).findIndex((b) => b.id === id);
  }, boardId);
  await page.click(`#fit .pick [data-board="${index}"]`);
  await page.click(`#fit [data-f="${state}"]`);
  await settle(page);
  return index;
}

function drawing(page, index, points = []) {
  return page.evaluate(async ({ index, points }) => {
    const { sectionFrame } = await import(new URL("./js/section.js", document.baseURI).href);
    const data = await (await fetch("./data/results.json")).json();
    const board = data.boards.filter((b) => !b.pending && b.section)[index];
    const svg = [...document.querySelectorAll(`#fit .pane[data-board="${index}"] svg.sx`)].find((s) => s.getBoundingClientRect().width > 0);
    const f = sectionFrame(board, svg.dataset.size);
    svg.scrollIntoView({ block: "center" });
    const toScreen = svg.getScreenCTM();
    const depths = [...svg.querySelectorAll('[stroke="#BF6C39"]')].map((el) => el.getBBox()).map((b) => (b.y + b.height / 2 - f.Y(0)) / f.k);
    return {
      pxPerMm: f.k,
      copperMm: [...new Set(depths.map((d) => Math.round(d * 1000) / 1000))].sort((a, b) => a - b),
      partLeft: svg.querySelector(".sx-part").getBoundingClientRect().left,
      travelPx: (board.section.part.repaired.minMm - board.section.part.clash.minMm) * f.k * toScreen.a,
      materials: points.map(([mm, z]) => {
        const at = new DOMPoint(f.X(mm), f.Y(z)).matrixTransform(toScreen);
        const fills = document.elementsFromPoint(at.x, at.y).filter((el) => svg.contains(el)).map((el) => el.getAttribute("fill") ?? "");
        return {
          inPlot: f.X(mm) > f.left && f.X(mm) < f.w - f.right && f.Y(z) > f.top && f.Y(z) < f.h - f.bottom,
          material: fills.some((v) => v.startsWith("url(#h-") || v.startsWith("url(#b-")) ? "enclosure" : fills.includes("#3F6F5E") ? "board" : "air"
        };
      })
    };
  }, { index, points });
}

test("the drawn enclosure is solid, open and board exactly where the engine's is, in both states", async () => {
  await eachView(async ({ page, view }) => {
    for (const { board, points } of PROBES) {
      for (const state of ["clash", "repaired"]) {
        const index = await show(page, board, state);
        const seen = (await drawing(page, index, points.map(([mm, z]) => [mm, z]))).materials;
        points.forEach(([mm, z, expected, what], i) => {
          const where = `${view} ${board} ${state}: ${what} at ${mm} mm, ${z} mm above the board`;
          assert.ok(seen[i].inPlot, `${where} is outside the plot`);
          assert.equal(seen[i].material, expected, where);
        });
      }
    }
  });
});

test("the copper lines sit at the depths the board's own stack gives", async () => {
  await eachView(async ({ page, view }) => {
    for (const [board, expected] of Object.entries(COPPER_MM)) {
      const index = await show(page, board, "clash");
      const { copperMm, pxPerMm } = await drawing(page, index);
      assert.equal(copperMm.length, expected.length, `${view} ${board}: one line per copper layer, drew ${copperMm}`);
      expected.forEach((mm, i) => assert.ok(Math.abs(copperMm[i] - mm) <= 0.75 / pxPerMm, `${view} ${board}: copper layer ${i + 1} is drawn ${copperMm[i]} mm down, the stack puts it at ${mm} mm`));
    }
  });
});

test("Repaired slides the part by the repair's travel", async () => {
  await eachView(async ({ page, view }) => {
    for (const { board } of PROBES) {
      const index = await show(page, board, "clash");
      const before = await drawing(page, index);
      await show(page, board, "repaired");
      const moved = await drawing(page, index);
      assert.ok(Math.abs(before.travelPx) > 5, `${view} ${board}: the travel is visible`);
      assert.ok(Math.abs(moved.partLeft - before.partLeft - before.travelPx) < 1, `${view} ${board}: moved ${moved.partLeft - before.partLeft} px, the repair travels ${before.travelPx} px`);
    }
  });
});

test("only the emulator capture for the shown state reaches assistive technology", async () => {
  await eachView(async ({ page, context, view }) => {
    const cdp = await context.newCDPSession(page);
    for (const [state, shown, hidden] of [["clash", "shown red", "a"], ["repaired", "shown green", "b"], ["clash", "shown red", "a"]]) {
      await show(page, "esp32-fc-rev2", state);
      const { nodes } = await cdp.send("Accessibility.getFullAXTree");
      const captures = nodes.filter((n) => !n.ignored && ["image", "img"].includes(n.role?.value) && /in the PICO emulator$/.test(n.name?.value ?? "")).map((n) => n.name.value);
      assert.equal(captures.length, 1, `${view} ${state}: ${captures.length} emulator captures exposed`);
      assert.ok(captures[0].includes(shown), `${view} ${state}: ${captures[0]}`);
      const attrs = await page.evaluate(() => [...document.querySelectorAll("#fit .pane:not([hidden]) .cap img")].map((img) => [img.className, img.getAttribute("aria-hidden")]));
      assert.deepEqual(attrs, [["a", hidden === "a" ? null : "true"], ["b", hidden === "b" ? null : "true"]], `${view} ${state}`);
    }
  });
});

const stageBoards = (page) => page.evaluate(async () => (await (await fetch("./data/results.json")).json()).boards.filter((b) => !b.pending && b.section));
const mm = (v) => `${Math.abs(v).toFixed(2)} mm`;
const clashNumber = (b) => mm(b.fault.planGapMm.before < 0 ? b.fault.closureMm.before : b.fault.planGapMm.before);
const opening = (page) => page.evaluate(() => {
  const text = (el) => el.innerText.replace(/\s+/g, " ").trim();
  return {
    h1: text(document.querySelector(".hero h1")),
    lede: text(document.querySelector(".hero .lede")),
    receipt: text(document.getElementById("s-receipt")),
    verdict: text(document.querySelector("#fit .pane:not([hidden]) .verdict")),
    tabsTop: document.querySelector("#fit .pick").getBoundingClientRect().top + scrollY,
    flipTop: document.querySelector("#fit .flip").getBoundingClientRect().top + scrollY
  };
});

test("picking a board makes the opener and the receipt's export hash that board's own", async () => {
  await eachView(async ({ page, view }) => {
    const boards = await stageBoards(page);
    const sha = (b) => b.repair.exportSha.slice(0, 8);
    const opened = await opening(page);
    assert.equal(opened.h1, "This drone’s case won’t close.", `${view}: the page opens on the drone`);
    assert.ok(opened.lede.startsWith("A capacitor sticks 2.06 mm into a modeled benchmark lid."), `${view}: ${opened.lede}`);
    assert.ok(opened.receipt.includes(sha(boards[0])), `${view}: the receipt opens on the drone's export`);
    for (const b of [...boards.slice(1), boards[0]]) {
      await show(page, b.id, "clash");
      const now = await opening(page);
      const where = `${view} ${b.id}`;
      assert.ok(now.verdict.includes(b.part.ref), `${where}: the stage shows ${now.verdict}`);
      assert.ok(now.lede.includes(clashNumber(b)), `${where}: the opener says "${now.lede}"`);
      assert.ok(now.receipt.includes(sha(b)), `${where}: the receipt doesn't show ${sha(b)}`);
      for (const other of boards.filter((x) => x !== b)) {
        assert.ok(!now.receipt.includes(sha(other)), `${where}: the receipt shows ${other.id}'s export hash ${sha(other)}`);
        assert.ok(!now.lede.includes(clashNumber(other)), `${where}: the opener quotes ${other.id}'s ${clashNumber(other)}`);
      }
      if (b !== boards[0]) assert.doesNotMatch(`${now.h1} ${now.lede}`, /drone|capacitor/, where);
      else assert.deepEqual([now.h1, now.lede], [opened.h1, opened.lede], `${where}: back to the opener it loaded with`);
    }
  });
});

test("the opener states the selected board's clash under Clash and its repair under Repaired", async () => {
  const CLASH = {
    "esp32-fc-rev2": ["This drone’s case won’t close.", "A capacitor sticks 2.06 mm into a modeled benchmark lid."],
    "pico-ice": ["This board’s case may not close.", "R25 sits 0.17 mm from a modeled benchmark lid, inside the 0.45 mm limit."],
    "ws2812-controller": ["This board’s case won’t close.", "C3 sticks 2.36 mm into a modeled benchmark lid."]
  };
  await eachView(async ({ page, view }) => {
    const boards = await stageBoards(page);
    assert.deepEqual(boards.map((b) => b.id), Object.keys(CLASH));
    for (const state of ["repaired", "clash"]) {
      for (const b of boards) {
        await show(page, b.id, state);
        const now = await opening(page);
        const said = `${now.h1} ${now.lede}`;
        const where = `${view} ${b.id} ${state}`;
        if (state === "clash") {
          assert.equal(now.h1, CLASH[b.id][0], where);
          assert.ok(now.lede.startsWith(CLASH[b.id][1]), `${where}: ${now.lede}`);
          assert.equal(now.h1.includes("may not close"), b.fault.planGapMm.before >= 0, `${where}: only a part inside the limit, not into the lid, gets "may not close"`);
          assert.match(now.verdict, /^clash/i, where);
        } else {
          assert.match(now.verdict, /^clear/i, where);
          assert.doesNotMatch(said, /won’t close|may not close|sticks|inside the/, `${where}: the opener still states the clash above "${now.verdict}"`);
          assert.match(now.h1, /now closes\.$/, where);
          assert.ok(now.lede.includes(`now sits ${mm(b.fault.planGapMm.after)} clear of a modeled benchmark lid.`), `${where}: ${now.lede}`);
          assert.ok(now.verdict.includes(mm(b.fault.planGapMm.after)), `${where}: opener and verdict quote one gap`);
          assert.ok(b.fault.planGapMm.after > b.fault.planGapMm.needs && b.fault.closureMm.after >= b.fault.closureMm.needs, `${where}: the repair passes both fit limits`);
          assert.ok(!said.includes(clashNumber(b)), `${where}: the opener quotes the clash's ${clashNumber(b)}`);
        }
        assert.equal(b.id === "esp32-fc-rev2", /drone|capacitor/.test(said), where);
        assert.ok(now.lede.endsWith("Move it in PICO space, watch the copper reroute, and export a KiCad 8 board with no new DRC findings."), `${where}: ${now.lede}`);
      }
    }
  });
});

test("no board tab or Clash/Repaired pick moves the controls it sits in", async () => {
  await eachView(async ({ page, view }) => {
    const boards = await stageBoards(page);
    const opened = await opening(page);
    for (const state of ["clash", "repaired"]) {
      for (const b of boards) {
        await show(page, b.id, state);
        const now = await opening(page);
        for (const row of ["tabsTop", "flipTop"]) assert.ok(Math.abs(now[row] - opened[row]) <= 1, `${view} ${b.id} ${state}: ${row} moved ${(now[row] - opened[row]).toFixed(2)} px`);
      }
    }
  }, "/", [...VIEWS, ...TABLET, ...WIDE]);
});

test("at tablet width a click on pico-ice leaves that tab under the pointer", async () => {
  await eachView(async ({ page, view }) => {
    const tab = page.locator("#fit .pick [data-board]", { hasText: "pico-ice Rev 3" });
    const before = await tab.boundingBox();
    const at = { x: before.x + before.width / 2, y: before.y + before.height / 2 };
    const under = () => page.evaluate(({ x, y }) => document.elementFromPoint(x, y).closest("button, a")?.innerText.replace(/\s+/g, " ").trim(), at);
    assert.match(await under(), /^pico-ice Rev 3/, view);
    await page.mouse.click(at.x, at.y);
    await settle(page);
    assert.equal(await tab.getAttribute("aria-pressed"), "true", `${view}: the click picked pico-ice`);
    const after = await tab.boundingBox();
    assert.ok(Math.abs(after.y - before.y) <= 1, `${view}: the tab moved ${(after.y - before.y).toFixed(2)} px out from under the pointer`);
    assert.match(await under(), /^pico-ice Rev 3/, `${view}: a second click at the same point would land on "${await under()}"`);
    await page.mouse.click(at.x, at.y);
    await settle(page);
    assert.equal(new URL(page.url()).origin, origin, `${view}: the second click left the sheet`);
    assert.equal(await tab.getAttribute("aria-pressed"), "true", view);
  }, "/", TABLET);
});

const timeline = (page) => page.evaluate(async () => {
  await document.fonts.ready;
  const box = (el) => {
    const r = el.getBoundingClientRect();
    return { text: el.innerText.replace(/\s+/g, " ").trim(), left: r.left, right: r.right, top: r.top, bottom: r.bottom };
  };
  return {
    track: box(document.querySelector("#trial .tl")),
    labels: [...document.querySelectorAll("#trial .tl span")].map(box),
    overflow: document.documentElement.scrollWidth - innerWidth
  };
});

function crowded({ track, labels }) {
  const found = [];
  labels.forEach((a, i) => {
    if (a.right - a.left < 1) found.push(`"${a.text}" is not drawn`);
    if (a.left < track.left - 0.5 || a.right > track.right + 0.5) found.push(`"${a.text}" runs off the timeline, ${a.left} to ${a.right} on a ${track.left} to ${track.right} track`);
    for (const b of labels.slice(i + 1)) {
      if (Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top) <= 0) continue;
      const gap = Math.max(a.left, b.left) - Math.min(a.right, b.right);
      if (gap < 2) found.push(`"${a.text}" (${a.left} to ${a.right}) and "${b.text}" (${b.left} to ${b.right}) sit ${gap.toFixed(4)} px apart on one line`);
    }
  });
  return found;
}

test("no two labels on an AI trace timeline touch, in any trial", async () => {
  await eachView(async ({ page, view }) => {
    await page.locator('[data-open="s-index"]').first().click();
    await page.click('#s-index a[href="#s-ai"]');
    await settle(page);
    const trials = await page.locator('#s-ai [role="tab"]').count();
    assert.equal(trials, 3, view);
    for (let t = 0; t < trials; t++) {
      await page.click(`#tab-${t}`);
      await settle(page);
      const seen = await timeline(page);
      assert.equal(seen.labels.filter((l) => /^(call \d+ · )?\d+\.\d\d s$/.test(l.text)).length, 3, `${view} trial ${t + 1}: one duration per call, drew ${seen.labels.map((l) => l.text).join(" | ")}`);
      assert.deepEqual(crowded(seen), [], `${view} trial ${t + 1}`);
      assert.ok(seen.overflow <= 0, `${view} trial ${t + 1}: the page scrolls ${seen.overflow} px sideways`);
    }
  }, "/", [...VIEWS, ...TABLET, ...WIDE]);
});

test("the timeline labels stay apart at every width between a phone and a wide desktop", async () => {
  const context = await browser.newContext({ viewport: { width: 320, height: 960 }, reducedMotion: "reduce" });
  const page = await context.newPage();
  try {
    await page.goto(`${origin}/#s-ai`);
    await page.waitForSelector("#trial .tl");
    for (let width = 320; width <= 1728; width += 16) {
      await page.setViewportSize({ width, height: 960 });
      for (let t = 0; t < 3; t++) {
        await page.click(`#tab-${t}`);
        assert.deepEqual(crowded(await timeline(page)), [], `${width} px wide, trial ${t + 1}`);
      }
    }
  } finally {
    await context.close();
  }
});

test("Copy from the keyboard copies both commands and leaves Install open", async () => {
  await eachView(async ({ page, view, desktop }) => {
    await page.locator('[data-open="s-install"]').first().click();
    assert.equal(await openPanel(page), "s-install");
    const commands = await page.evaluate(() => document.getElementById("cmd").textContent);
    for (const key of ["Enter", "Space"]) {
      await page.evaluate(() => navigator.clipboard.writeText(""));
      await page.focus("#copy");
      await page.keyboard.press(key);
      await settle(page);
      assert.equal(await openPanel(page), "s-install", `${view}: ${key} on Copy closed the panel`);
      assert.equal(await page.evaluate(() => navigator.clipboard.readText()), commands, `${view}: ${key} on Copy`);
    }
    await page.click("#s-install h2");
    assert.equal(await openPanel(page), "s-install", `${view}: a click inside the panel closed it`);
    if (desktop) {
      await page.mouse.click(12, 400);
      assert.equal(await openPanel(page), null, `${view}: a click on the backdrop closes the panel`);
    }
  });
});

test("Back, Forward and unknown fragments leave the panels matching the address", async () => {
  await eachView(async ({ page, view }) => {
    await page.evaluate(() => { location.hash = "#cmd"; });
    await settle(page);
    assert.equal(await openPanel(page), "s-install", `${view}: #cmd opens Install`);
    await page.goBack();
    await settle(page);
    assert.deepEqual([await hash(page), await openPanel(page)], ["", null], `${view}: Back`);
    await page.goForward();
    await settle(page);
    assert.deepEqual([await hash(page), await openPanel(page)], ["#cmd", "s-install"], `${view}: Forward`);
    for (const stray of ["#bogus", "#%ZZ", ""]) {
      await page.evaluate((h) => { location.hash = h; }, stray);
      await settle(page);
      assert.equal(await openPanel(page), null, `${view}: "${stray}" leaves a panel open`);
      await page.evaluate(() => { location.hash = "#s-index"; });
      await settle(page);
      assert.equal(await openPanel(page), "s-index", `${view}: #s-index opens the Index`);
    }
  });
});

test("closing a panel opened from a button puts the address back where it was", async () => {
  await eachView(async ({ page, view }) => {
    for (const close of ["Escape", "button"]) {
      await page.evaluate(() => { location.hash = "#s-boards"; });
      await settle(page);
      await page.locator('[data-open="s-install"]').first().click();
      assert.deepEqual([await hash(page), await openPanel(page)], ["#s-install", "s-install"], `${view}: Install opened`);
      if (close === "Escape") await page.keyboard.press("Escape");
      else await page.click("#s-install [data-close]");
      await settle(page);
      assert.deepEqual([await hash(page), await openPanel(page)], ["#s-boards", null], `${view}: closed with ${close}`);
    }
    await page.locator('[data-open="s-index"]').first().click();
    await page.click('#s-index a[href="#s-fit"]');
    await settle(page);
    assert.deepEqual([await hash(page), await openPanel(page)], ["#s-fit", null], `${view}: an Index link`);
    const top = await page.evaluate(() => document.getElementById("s-fit").getBoundingClientRect().top);
    assert.ok(top > -2 && top < 200, `${view}: the Index link landed ${top} px from the section`);
  });
});

test("a link to the section already in the address opens its folds again", async () => {
  await eachView(async ({ page, view }) => {
    const open = () => page.evaluate(() => document.getElementById("drc-files").open);
    assert.equal(await open(), true, `${view}: #s-drc opens the file table`);
    await page.evaluate(() => { document.getElementById("drc-files").open = false; });
    await page.click('#s-receipt a[href="#s-drc"]');
    await settle(page);
    assert.equal(await hash(page), "#s-drc");
    assert.equal(await open(), true, `${view}: the same link again`);
    const top = await page.evaluate(() => document.getElementById("s-drc").getBoundingClientRect().top);
    assert.ok(top > -2 && top < 200, `${view}: landed ${top} px from the section`);
  }, "/#s-drc");
});

test("a fragment for a fold opens it and scrolls to it", async () => {
  await eachView(async ({ page, view }) => {
    const fold = await page.evaluate(() => {
      const el = document.getElementById("thermal-assumptions");
      return { open: el.open, top: el.getBoundingClientRect().top, height: innerHeight };
    });
    assert.equal(fold.open, true, view);
    assert.ok(fold.top > -2 && fold.top < fold.height, `${view}: the fold is ${fold.top} px down`);
  }, "/#thermal-assumptions");
});

test("the KiCad file table lays out as rows that don't overlap", async () => {
  await eachView(async ({ page, view }) => {
    const rows = await page.evaluate(() => [...document.querySelectorAll("#drc-files table.drc tbody tr")].map((tr) => {
      const r = tr.getBoundingClientRect();
      return { top: r.top, bottom: r.bottom, width: r.width, position: getComputedStyle(tr).position, table: tr.closest("table").getBoundingClientRect().width };
    }));
    assert.ok(rows.length >= 14, `${view}: ${rows.length} rows`);
    rows.forEach((r, i) => {
      assert.equal(r.position, "static", `${view}: row ${i + 1}`);
      assert.ok(r.bottom - r.top > 20, `${view}: row ${i + 1} is ${r.bottom - r.top} px tall`);
      assert.ok(r.width > r.table * 0.95, `${view}: row ${i + 1} is ${r.width} px of a ${r.table} px table`);
      if (i) assert.ok(r.top >= rows[i - 1].bottom - 0.5, `${view}: row ${i + 1} overlaps the one above`);
    });
    const close = await page.evaluate(() => {
      const b = document.querySelector("#s-install [data-close]");
      const s = getComputedStyle(b);
      return [s.width, s.height];
    });
    assert.deepEqual(close, ["40px", "40px"], `${view}: the panel's close button`);
  }, "/#drc-files");
});
