import { esc, fix, sgn } from "./format.js";
import { sectionSvg } from "./section.js";

export { esc, fix, sgn };
const int = (n) => n.toLocaleString("en-US");
const sec1 = (ms) => `${(ms / 1000).toFixed(1)} s`;
const sec2 = (ms) => `${(ms / 1000).toFixed(2)} s`;
const usd = (n) => `$${n.toFixed(4)}`;
const pct = (v, lo, hi) => ((v - lo) / (hi - lo)) * 100;
const plural = (n, one, many = `${one}s`) => (n === 1 ? one : many);
const mb = (bytes) => `${(bytes / 1e6).toFixed(1)} MB`;
const ms2 = (v) => `${v.toFixed(2)} ms`;
const repoName = (url) => new URL(url).pathname.slice(1);

const KIND = {
  baseline: "Reference baseline",
  "nearest-clear": "Nearest-clear repair",
  "ai-repair": "AI repair",
  "negative-control": "Negative control"
};
const VERDICT = { ref: "Reference", clean: "No new findings", dirty: "New findings", caught: "Caught", miss: "Not caught" };

export function verdict(row) {
  if (row.kind === "baseline") return "ref";
  const hits = row.newFindings + row.newUnconnected;
  if (row.kind === "negative-control") return hits > 0 ? "caught" : "miss";
  return hits > 0 ? "dirty" : "clean";
}

export function summarize(d) {
  const repairs = d.drcFiles.filter((r) => r.kind === "nearest-clear" || r.kind === "ai-repair");
  const controls = d.drcFiles.filter((r) => r.kind === "negative-control");
  const heroTrial = d.trials.find((t) => t.exportSha.startsWith(d.views.retry.exportSha));
  if (!heroTrial) throw new Error(`No trial exported ${d.views.retry.exportSha}`);
  const stageBoards = d.boards.filter((b) => !b.pending && b.section);
  const heroBoard = stageBoards.find((b) => b.images);
  if (!heroBoard) throw new Error("No checked board has captures");
  return {
    repairs,
    controls,
    baselines: d.drcFiles.filter((r) => r.kind === "baseline"),
    newFindings: repairs.reduce((a, r) => a + r.newFindings, 0),
    newUnconnected: repairs.reduce((a, r) => a + r.newUnconnected, 0),
    caught: controls.filter((r) => verdict(r) === "caught").length,
    designsChecked: new Set(repairs.map((r) => r.board)).size,
    heroTrial,
    heroBoard,
    stageBoards,
    accepted: d.trials.filter((t) => t.accepted).length
  };
}

export const INDEX = [
  ["s-pico", "Why PICO", "Native Spatial SDK: why a clearance problem belongs in 3D"],
  ["s-boards", "Boards", "Three real open-source KiCad 8 designs and the part that moves on each"],
  ["s-fit", "Fit", "Closure and plan gap on one ruler"],
  ["s-ai", "AI trace", "Three recorded trials, each rejected once before it passed"],
  ["s-drc", "KiCad DRC", "The exported boards, reopened and rechecked in KiCad"],
  ["s-gate", "Emulator", "What the emulator measured, and what it could not"],
  ["s-agents", "How it’s built", "Agentic Workflow: the agent loop and what PICO CLI does in it"],
  ["s-thermal", "Thermal", "The modeled heat map and its solver timing"],
  ["s-limits", "Limits", "What these numbers don’t show"]
];

function header(d) {
  return `<header class="rhead">
    <span class="wm">${esc(d.product.name)}</span>
    <span class="line">${esc(d.product.line)} · PICO OS 6</span>
    <div class="rev"><span>Sheet 1 of 1 · ${esc(d.product.tag)} · </span>${esc(d.product.date)} · ${esc(d.product.kicad)}</div>
    <button type="button" class="idx" data-open="s-index" aria-haspopup="dialog"><svg viewBox="0 0 18 18" aria-hidden="true"><path d="M3 5h12M3 9h12M3 13h8"/></svg>Index</button>
  </header>`;
}

const findingsTail = (d, s) => `new ${esc(d.product.kicad)} ${plural(s.newFindings, "finding")} across ${s.repairs.length} checked ${plural(s.repairs.length, "repair")} after zone refill.`;

export function headline(d, s) {
  return `${s.newFindings} ${findingsTail(d, s)}`;
}

const kicadMajor = (d) => d.product.kicad.replace(/\.\d+\.\d+$/, "");
const median = (xs) => [...xs].sort((a, b) => a - b)[Math.floor((xs.length - 1) / 2)];
const shortSha = (sha) => `${sha.slice(0, 8)}…${sha.slice(-6)}`;
const ribNoun = (rib) => rib.split(" ").pop();
const feature = (rib) => ribNoun(rib).replace(/^./, (c) => c.toUpperCase());
const tally = (c) => `${int(c.warnings)} ${plural(c.warnings, "warning")} · ${int(c.errors)} ${plural(c.errors, "error")}`;
const GET = `<svg viewBox="0 0 18 18" aria-hidden="true"><path d="M9 2v10M4.5 8 9 12.5 13.5 8M3 16h12"/></svg>`;

const perBoard = (s, text) => s.stageBoards.map((b, j) => `<span class="bd" data-board="${j}"${b === s.heroBoard ? "" : " hidden"}>${text(b)}</span>`).join("");

const sw = (clash, repaired) => `<span class="sw"><span class="oc">${clash}</span><span class="or">${repaired}</span></span>`;

function opener(s, b) {
  const f = b.fault;
  const depth = fix(Math.abs(f.closureMm.before));
  const drone = b === s.heroBoard;
  const ref = esc(b.part.ref);
  const whose = drone ? "drone" : "board";
  const clash = drone || f.planGapMm.before < 0
    ? [`This ${whose}’s case won’t close.`, `${drone ? "A capacitor" : ref} sticks ${depth} mm into a modeled benchmark lid.`]
    : ["This board’s case may not close.", `${ref} sits ${fix(f.planGapMm.before)} mm from a modeled benchmark lid, inside the ${f.planGapMm.needs.toFixed(2)} mm limit.`];
  const repaired = [`This ${whose}’s case now closes.`, `${drone ? "The capacitor" : ref} now sits ${fix(f.planGapMm.after)} mm clear of a modeled benchmark lid.`];
  return { clash, repaired };
}

function hero(d, s) {
  const i = d.install;
  const pitch = `Move it in PICO space, watch the copper reroute, and export a ${esc(kicadMajor(d))} board with no new DRC findings.`;
  const said = (line, tail = "") => perBoard(s, (b) => {
    const o = opener(s, b);
    return sw(o.clash[line] + tail, o.repaired[line] + tail);
  });
  return `<div class="hero" data-state="clash">
    <h1>${said(0)}</h1>
    <p class="lede">${said(1, ` ${pitch}`)}</p>
    <div class="get">
      <a class="btn" id="apk" href="${esc(i.apkReleaseUrl)}">${GET}Download APK<span class="ver">${esc(d.product.tag)}</span></a>
      <p class="apkline">${mb(i.apkBytes)} · debug-signed · SHA-256 <code>${esc(shortSha(i.apkSha256))}</code></p>
    </div>
    <p class="more"><button type="button" class="lnk" data-open="s-install" aria-haspopup="dialog">Install and verify</button><a class="lnk" href="${esc(d.product.repo)}">Source on GitHub</a></p>
  </div>`;
}

function drcLine(d, b) {
  const base = d.drcFiles.find((r) => r.board === b.id && r.kind === "baseline");
  const fixed = d.drcFiles.find((r) => r.board === b.id && r.exportSha === b.repair.exportSha);
  if (!base || !fixed) return { clash: "KiCad run pending", repaired: "KiCad run pending", same: true };
  const hits = fixed.newFindings + fixed.newUnconnected;
  return {
    clash: `${tally(base.refilled)}<small>the baseline: DRC can’t see a lid</small>`,
    repaired: `<a href="#s-drc">${hits === 0 ? "No new findings" : `${hits} new ${plural(hits, "finding")}`}</a><small>after refill · ${tally(fixed.refilled)}, same as the baseline</small>`,
    same: fixed.refilled.warnings === base.refilled.warnings && fixed.refilled.errors === base.refilled.errors
  };
}

function readout(d, b, asset) {
  const f = b.fault;
  const ref = esc(b.part.ref);
  const drc = drcLine(d, b);
  const after = drc.same ? drc.repaired : drc.repaired.replace(", same as the baseline", "");
  const shot = b.images
    ? `<figure class="cap" id="shot">
        <img class="a" src="${esc(asset(b.images.clash))}" width="850" height="480" alt="${ref} under the ${esc(f.lid)} ${esc(f.rib)}, shown red, in the PICO emulator">
        <img class="b" src="${esc(asset(b.images.repaired))}" width="850" height="480" alt="${ref} moved clear of the ${esc(f.rib)}, shown green, with rerouted copper, in the PICO emulator">
        <figcaption>${esc(b.images.caption)}</figcaption>
      </figure>`
    : `<dl class="facts">
        <div><dt>Board</dt><dd>${b.copperLayers} copper layers · ${int(b.footprints)} footprints · ${int(b.segments)} segments<small>${esc(b.author)} · ${esc(b.licence)}</small></dd></div>
        <div><dt>Part</dt><dd>${esc(b.part.description)}</dd></div>
      </dl>`;
  return `<div class="rd">
    ${shot}
    <p class="verdict">${sw(`<b class="red">Clash</b>${f.planGapMm.before < 0 ? `${feature(f.rib)} cuts ${fix(Math.abs(f.closureMm.before))} mm into ${ref}` : `${feature(f.rib)} sits ${fix(f.planGapMm.before)} mm from ${ref}, inside the ${f.planGapMm.needs.toFixed(2)} mm limit`}`, `<b class="green">Clear</b>${fix(f.planGapMm.after)} mm past the ${esc(ribNoun(f.rib))}`)}</p>
    <dl class="nums">
      <div><dt>Closure, worst case</dt><dd class="mono">${sw(`<b class="red">${sgn(f.closureMm.before)} mm</b>`, `<b class="green">${sgn(f.closureMm.after)} mm</b>`)}<small>needs ≥ ${sgn(f.closureMm.needs)}</small></dd></div>
      <div><dt>Plan gap to the ${esc(ribNoun(f.rib))}</dt><dd class="mono">${sw(`<b class="red">${sgn(f.planGapMm.before)} mm</b>`, `<b class="green">${sgn(f.planGapMm.after)} mm</b>`)}<small>needs &gt; ${f.planGapMm.needs.toFixed(2)}</small></dd></div>
      <div><dt>${esc(d.product.kicad)} DRC</dt><dd>${sw(drc.clash, after)}</dd></div>
      <div><dt>Pose</dt><dd>${sw("As designed<small>Original placement under the benchmark lid</small>", `${esc(b.repair.source)}<small>moved ${b.repair.movedMm.toFixed(2)} mm</small>`)}</dd></div>
    </dl>
  </div>`;
}

function stage(d, s, asset) {
  const boards = s.stageBoards;
  const hero = boards.indexOf(s.heroBoard);
  const tabs = boards.map((b, j) => `<button type="button" aria-pressed="${j === hero}" data-board="${j}">${esc(b.name)}<small>${esc(b.part.ref)} · ${esc(b.fault.lid)}</small></button>`).join("");
  const panes = boards.map((b, j) => `<div class="pane" data-board="${j}"${j === hero ? "" : " hidden"}>
      <div class="draw">${sectionSvg(b, "wide")}${sectionSvg(b, "compact")}</div>
      ${readout(d, b, asset)}
    </div>`).join("");
  return `<figure class="stage" id="fit" data-state="clash">
    <div class="ctl">
      <div class="pick" role="group" aria-label="Board">${tabs}</div>
      <div class="flip" role="group" aria-label="Before and after"><button type="button" aria-pressed="true" data-f="clash">Clash</button><button type="button" aria-pressed="false" data-f="repaired">Repaired</button></div>
    </div>
    ${panes}
    <figcaption class="figcap">Section through the moved part’s centre, to scale: the fit check’s own lid and case solids, and the board’s copper at its stack depths. Other parts and drilled holes are left out. <b>The boards are real open-source designs; each lid is a modeled benchmark lid built against its board, not a shipping enclosure.</b> Run on ${esc(d.product.emulator)} only, not on a headset.</figcaption>
  </figure>`;
}

function receipt(d, s) {
  const g = d.gateA;
  const r = g.rayProbes;
  const items = [
    [`${(median(g.coldLaunchMs) / 1000).toFixed(1)}<small>s</small>`, "cold launch", `median of ${g.coldLaunchMs.length}, offline`],
    [`${g.fpsMedian}<small>fps</small>`, "median frame rate", `over ${int(g.frames)} frames`],
    [perBoard(s, (b) => esc(b.repair.exportSha.slice(0, 8))), "export hash", "same bytes KiCad checked"],
    [`${r.passed}/${r.total}`, "PICO ray probes agree", esc(r.scope)]
  ];
  return `<section class="receipt" id="s-receipt" aria-label="Verification receipt">
    <div class="rc-head"><span>Verification receipt</span><span>${esc(d.product.emulator)} · ${esc(d.product.kicad)}</span></div>
    <div class="rc-grid">
      <a class="rc-drc" href="#s-drc"><b class="num">${s.newFindings}</b><span>${findingsTail(d, s)}</span></a>
      ${items.map(([n, t, sub]) => `<div class="rc"><b class="num">${n}</b><span>${t}</span><small>${sub}</small></div>`).join("")}
    </div>
  </section>`;
}

const fold = (id, label, body) => `<details class="fold" id="${id}"><summary><span>${label}</span></summary><div class="fold-b">${body}</div></details>`;

function sech(no, title, body, id) {
  return `<div class="sech"><div><div class="no">${no}</div><h2 id="${id}-h">${title}</h2></div><p>${body}</p></div>`;
}

function pico(d) {
  const acts = d.agents.actions.map((a) => `<code>${esc(a)}</code>`).join(", ");
  const points = [
    ["See the bite in depth", "A lid closes in Z. A flat layout can’t show which tall part a rib lands on. In PICO space the real board and the modeled lid sit in front of you, and the part glows red where they meet."],
    ["Look inside the copper", `Z-explode pulls all ${d.board.copperLayers} copper layers of the flight controller apart, with a leader from each layer to its row in the stackup.`],
    ["Fix fit and copper in one loop", "Move the part and fit, copper, keep-outs and path length re-check on that exact pose. New 45° copper draws in place. Export turns on when all four pass."],
    ["Built for agents too", `The app publishes its controls as semantic <code>pico-cli interact</code> actions: ${acts}. Our own verification drives the app through them.`]
  ];
  return `<section class="sec" id="s-pico" aria-labelledby="s-pico-h">
    ${sech("01 · NATIVE SPATIAL SDK", "Fit is a 3D problem. Fix it in 3D.", `Clearance lives between two physical objects: a board and the case around it. TRACELAB is a native Kotlin app on ${esc(d.product.sdk)}: the board, lid and part are spatial entities, the panels are attached to the scene, and PICO’s own ray casts agree with the Kotlin geometry on ${d.gateA.rayProbes.passed} of ${d.gateA.rayProbes.total} probes.`, "s-pico")}
    <ol class="pts">${points.map(([t, b], i) => `<li><span class="pn">${String(i + 1).padStart(2, "0")}</span><b>${t}</b><p>${b}</p></li>`).join("")}</ol>
  </section>`;
}

function agents(d) {
  const steps = [
    ["Build", "Coding agents write the Kotlin engine and PICO app, run the unit tests, and build the APK."],
    ["Drive", `<code>tools/verify-tracelab.sh</code> installs it on ${esc(d.product.emulator)}, cold-launches it, and drives it through <code>pico-cli interact</code>, reading the app’s state back after every action and hashing the exported file on the device.`],
    ["Measure", "<code>tools/measure-tracelab.sh</code> moves the part and switches loads to record the emulator timings on this page."],
    ["Check in KiCad", `<code>tools/kicad/verify.sh</code> sends each exported board through ${esc(d.product.kicad)} on an AWS host: refill zones, run DRC, and <code>drc_diff.py</code> matches every finding against the baseline, by UUID first and then by position.`]
  ];
  return `<section class="sec" id="s-agents" aria-labelledby="s-agents-h">
    ${sech("07 · AGENTIC WORKFLOW", "Agents wrote it. PICO CLI let them see it run.", "Coding agents wrote the Kotlin and checked each build in a four-step loop: build, drive the real app in the emulator, measure, and check each exported board in KiCad. Below: PICO CLI’s exact part in that loop, then three bugs it surfaced.", "s-agents")}
    <ol class="loop">${steps.map(([t, b], i) => `<li><span class="pn">${i + 1}</span><b>${t}</b><p>${b}</p></li>`).join("")}</ol>
    <div class="role">
      <div><h3 class="sub3">What PICO CLI does here</h3><ul>${d.agents.picoCli.does.map((r) => `<li><span>${r.commands.map((c) => `<code>${esc(c)}</code>`).join(" ")}</span>${esc(r.role)}</li>`).join("")}</ul></div>
      <div><h3 class="sub3">What it doesn’t</h3><ul class="not">${d.agents.picoCli.doesNot.map((t) => `<li>${esc(t)}</li>`).join("")}</ul></div>
    </div>
    <h3 class="sub3">Three bugs, fixed and guarded</h3>
    <div class="bugs">${d.agents.bugs.map((b) => `<article class="bug">
      <h4>${esc(b.title)}</h4>
      <p><span>Bug</span>${esc(b.bug)}</p>
      <p><span>Fix</span>${esc(b.fix)}</p>
      <p><span>Guard</span>${esc(b.guard)}</p>
      <a class="cm" href="${esc(b.commitUrl)}"><code>${esc(b.commit)}</code>${esc(b.subject)}</a>
    </article>`).join("")}</div>
  </section>`;
}

function boardCard(d, b) {
  const ic = b.innerCopper;
  const inner = ic === null
    ? `${b.copperLayers}-layer board, no inner copper`
    : `In1.Cu ${int(ic.in1Segments)} · In2.Cu ${int(ic.in2Segments)} segments · ${ic.zones === null ? "zones pending" : `${ic.zones} ${plural(ic.zones, "zone")}`}`;
  const src = b.sourceUrl ? `<a class="src" href="${esc(b.sourceUrl)}" rel="noopener">Source</a>` : "";
  const fault = b.pending
    ? `<div class="pend"><b>KiCad run pending</b><span>No fault planted or repair checked yet. Nothing on this card is estimated.</span></div>`
    : `<dl class="fault">
        <div><dt>Planted fault</dt><dd>${esc(b.fault.fixture)} · ${esc(b.fault.rib)} <small>${esc(b.fault.lid)} · at ${esc(b.fault.ribAt)}</small></dd></div>
        <div><dt>Z closure</dt><dd class="mono"><span class="red">${sgn(b.fault.closureMm.before)}</span> → <span class="green">${sgn(b.fault.closureMm.after)}</span> mm <small>needs ≥ ${sgn(b.fault.closureMm.needs)}</small></dd></div>
        <div><dt>XY plan gap</dt><dd class="mono"><span class="red">${sgn(b.fault.planGapMm.before)}</span> → <span class="green">${sgn(b.fault.planGapMm.after)}</span> mm <small>needs &gt; ${b.fault.planGapMm.needs.toFixed(2)}</small></dd></div>
        <div><dt>Repair pose</dt><dd class="mono">${b.repair.pose.x.toFixed(2)}, ${b.repair.pose.y.toFixed(2)}, ${b.repair.pose.rot}° <small>moved ${b.repair.movedMm.toFixed(2)} mm</small></dd></div>
        <div><dt>Proposed by</dt><dd>${esc(b.repair.source)}</dd></div>
      </dl>`;
  return `<article class="bcard" data-pending="${b.pending}">
    <div class="bh">
      <div><h3>${esc(b.name)}</h3><p>${esc(b.author)} · ${esc(b.licence)}</p></div>
      <span class="res ${b.pending ? "pending" : "clean"}"><i></i>${b.pending ? "Pending" : "Checked"}</span>
    </div>
    <div class="spec">
      <div><span>Cu layers</span><b class="num">${b.copperLayers}</b></div>
      <div><span>Footprints</span><b class="num">${int(b.footprints)}</b></div>
      <div><span>Segments</span><b class="num">${int(b.segments)}</b></div>
      <div><span>Vias</span><b class="num">${int(b.vias)}</b></div>
    </div>
    <p class="inner"><span>Inner copper</span>${inner}</p>
    <p class="part"><span>Editable part</span><b>${esc(b.part.ref)}</b> · ${esc(b.part.description)}${b.note ? `<em>${esc(b.note)}</em>` : ""}</p>
    ${b.pending ? fault : fold(`fit-${esc(b.id)}`, "Planted fault and repair numbers", fault)}
    ${src}
  </article>`;
}

function boards(d) {
  const n = d.boards.length;
  return `<section class="sec" id="s-boards" aria-labelledby="s-boards-h">
    ${sech("02 · BOARDS", `${n} real open-source ${plural(n, "board")}.`, "Each is a public KiCad 8 design. A TRACELAB benchmark lid clashes with one part. TRACELAB moves it, reroutes its copper, and the export goes back to KiCad.", "s-boards")}
    <div class="bgrid">${d.boards.map((b) => boardCard(d, b)).join("")}</div>
  </section>`;
}

const COLS = 7;
const findingLine = (f) => `${esc(f.severity)} · ${f.type === "unconnected_items" ? "unconnected" : esc(f.type)}${f.count > 1 ? ` × ${f.count}` : ""} · ${f.items.map(esc).join(" ↔ ")}`;
const tallyCell = (c) => `<span class="nw"><b>${int(c.warnings)}</b> ${plural(c.warnings, "warning")}</span> · <span class="nw"><b>${int(c.errors)}</b> ${plural(c.errors, "error")}</span><span class="sub">${c.unconnected} unconnected · exit ${c.exit}</span>`;

function drcRow(r) {
  const v = verdict(r);
  const n = (x) => (x === null ? "–" : x);
  let detail = "";
  if (v === "caught" || v === "dirty") {
    detail = `<tr class="x" data-v="${v}"><td colspan="${COLS}"><b>${v === "caught" ? "Caught, as intended." : "New findings."} KiCad’s own words:</b><br>${r.newItems.map(findingLine).join("<br>")}</td></tr>`;
  } else if (v === "miss") {
    detail = `<tr class="x" data-v="miss"><td colspan="${COLS}"><b>An honest miss.</b>${r.note ? `<br>${esc(r.note)}` : ""}</td></tr>`;
  } else if (r.note) {
    detail = `<tr class="x" data-v="${v}"><td colspan="${COLS}">${esc(r.note)}</td></tr>`;
  }
  const links = [["drc", "DRC report"], ["diff", "Diff"]].filter(([k]) => r.links[k]).map(([k, t]) => `<a href="${esc(r.links[k])}">${t}</a>`).join("");
  return `<tr data-v="${v}" data-row="${esc(r.board)}/${esc(r.id)}">
    <td data-l="File"><b>${esc(r.label)}</b><a class="path" href="${esc(r.links.board)}"><code>${esc(r.boardPath).replace(/\//g, "/<wbr>")}</code></a><span class="lk">${links}</span></td>
    <td data-l="Kind">${KIND[r.kind]}<span>${esc(r.source)}</span></td>
    <td data-l="After refill" class="tal">${tallyCell(r.refilled)}</td>
    <td class="r big num" data-l="New findings">${n(r.newFindings)}</td>
    <td class="r big num" data-l="New unconnected">${n(r.newUnconnected)}</td>
    <td data-l="Verdict"><span class="res ${v}"><i></i>${VERDICT[v]}</span></td>
    <td data-l="Export sha256"><code title="${esc(r.exportSha)}">${esc(r.exportSha.slice(0, 12))}</code></td>
  </tr>${detail}`;
}

function caughtLine(s) {
  const n = s.controls.length;
  if (!n) return "";
  return ` KiCad caught ${s.caught} of the ${n} ${plural(n, "board")} we broke on purpose.${s.caught < n ? " The miss is explained below." : ""}`;
}

function drc(d, s) {
  const files = d.drcFiles.length;
  const designs = new Set(d.drcFiles.map((r) => r.board)).size;
  const name = (id) => d.boards.find((b) => b.id === id).name;
  const groups = d.boards.map((b) => {
    const rows = d.drcFiles.filter((r) => r.board === b.id);
    const head = `<tr class="grp"><th colspan="${COLS}" scope="colgroup">${esc(b.name)}<span>${rows.length ? `${rows.length} ${plural(rows.length, "file")}` : "no files yet"}</span></th></tr>`;
    return head + (rows.length ? rows.map(drcRow).join("") : `<tr class="pendrow"><td colspan="${COLS}">KiCad run pending</td></tr>`);
  }).join("");
  const counts = s.baselines.map((r) => `<li><span>${esc(name(r.board))}</span><span>${tally(r.refilled)} · exit ${r.refilled.exit}</span></li>`).join("");
  return `<section class="sec" id="s-drc" aria-labelledby="s-drc-h">
    ${sech("05 · KICAD DRC", `All ${files} files went back through KiCad.`, `${files} ${plural(files, "file")} from ${designs} ${plural(designs, "design")}: ${s.baselines.length} baselines, ${s.repairs.length} checked repairs and ${s.controls.length} negative controls. Each was reopened in ${esc(d.product.kicad)}, zones refilled, and checked with every severity on. ${esc(d.drc.matching)}`, "s-drc")}
    <div class="zero">
      <div class="z num" data-k="drc-new">${s.newFindings}</div>
      <div><h3>new ${esc(d.product.kicad)} ${plural(s.newFindings, "finding")} <span>across ${s.repairs.length} checked ${plural(s.repairs.length, "repair")} after zone refill.</span></h3>
      <p class="lede">The ${s.repairs.length} checked repairs add ${s.newFindings} ${plural(s.newFindings, "finding")} and ${s.newUnconnected} unconnected ${plural(s.newUnconnected, "item")} over their baselines.${caughtLine(s)}</p></div>
    </div>
    ${fold("drc-files", `All ${files} files, with reports and diffs`, `<div class="tbl"><table class="drc">
      <thead><tr><th scope="col">File</th><th scope="col">Kind</th><th scope="col">After refill</th><th scope="col" class="r">New findings</th><th scope="col" class="r">New unconnected</th><th scope="col">Verdict</th><th scope="col">Export sha256</th></tr></thead>
      <tbody>${groups}</tbody>
    </table></div>`)}
    <div class="fn">
      <div><b>Baselines aren’t clean</b><ul class="bl">${counts}</ul>${esc(d.drc.baselineNote)}</div>
      <div><b>Why refill first</b>${esc(d.drc.refillNote)}</div>
      <div><b>The exact call</b><code>${esc(d.drc.command)}</code></div>
    </div>
  </section>`;
}

function axisRow(label, sub, pair, lo, hi, needsLabel) {
  const p = (v) => pct(v, lo, hi).toFixed(2);
  const z = pct(0, lo, hi);
  const need = pct(pair.needs, lo, hi);
  const fwd = pair.after >= pair.before;
  return `<div class="axr">
    <div class="axl"><b>${label}</b><span>${sub}</span></div>
    <div class="trk">
      <i class="neg" style="left:0;width:${z.toFixed(2)}%"></i>
      <i class="need" style="left:${z.toFixed(2)}%;width:${(need - z).toFixed(2)}%"></i>
      <i class="zl" style="left:${z.toFixed(2)}%"></i>
      <i class="trav" style="left:${p(fwd ? pair.before : pair.after)}%;width:${Math.abs(pct(pair.after, lo, hi) - pct(pair.before, lo, hi)).toFixed(2)}%"></i>
      <span class="mk before" style="left:${p(pair.before)}%"><em>${sgn(pair.before)}</em></span>
      <span class="mk after" style="left:${p(pair.after)}%"><em>${sgn(pair.after)}</em></span>
      <span class="needl" style="left:${need.toFixed(2)}%">${needsLabel}</span>
    </div>
  </div>`;
}

function loupe(limit, rejected, accepted) {
  const lo = limit - 0.17;
  const hi = limit + 0.23;
  const X = (mm) => 16 + ((mm - lo) / (hi - lo)) * 208;
  let ticks = "";
  for (let i = Math.ceil(lo * 100); i <= Math.floor(hi * 100); i++) {
    const maj = i % 5 === 0;
    ticks += `<path d="M${X(i / 100).toFixed(1)} ${maj ? 150 : 156}V170" stroke="#131412" stroke-opacity="${maj ? 0.55 : 0.25}"/>`;
    if (i % 10 === 0 && X(i / 100) > 40 && X(i / 100) < 200) ticks += `<text x="${X(i / 100).toFixed(1)}" y="186" text-anchor="middle" class="lx">${(i / 100).toFixed(2)}</text>`;
  }
  const lx = X(limit);
  return `<figure class="loupe">
    <svg viewBox="0 0 240 240" role="img" aria-label="Loupe on the ${limit.toFixed(2)} mm limit: call 2 at ${rejected.toFixed(3)} mm rejected, call 3 at ${accepted.toFixed(3)} mm accepted">
      <defs><clipPath id="lc"><circle cx="120" cy="120" r="104"/></clipPath></defs>
      <circle cx="120" cy="120" r="112" fill="#E3DED2"/>
      <circle cx="120" cy="120" r="104" fill="#FAF8F3"/>
      <g clip-path="url(#lc)">
        <rect x="0" y="0" width="${lx.toFixed(1)}" height="240" fill="#9A5B00" fill-opacity=".12"/>
        ${ticks}
        <path d="M${lx.toFixed(1)} 20V220" stroke="#9A5B00" stroke-width="2.5"/>
        <text x="${(lx + 7).toFixed(1)}" y="52" class="ll">limit ${limit.toFixed(2)}</text>
        <circle cx="${X(rejected).toFixed(1)}" cy="90" r="8" fill="#CF2E1B" stroke="#FAF8F3" stroke-width="2"/>
        <text x="${(X(rejected) - 14).toFixed(1)}" y="86" text-anchor="end" class="lr">call 2</text>
        <text x="${(X(rejected) - 14).toFixed(1)}" y="101" text-anchor="end" class="lr">${rejected.toFixed(3)}</text>
        <circle cx="${X(accepted).toFixed(1)}" cy="126" r="8" fill="#0A7748" stroke="#FAF8F3" stroke-width="2"/>
        <text x="${(X(accepted) + 14).toFixed(1)}" y="122" class="lg">call 3</text>
        <text x="${(X(accepted) + 14).toFixed(1)}" y="137" class="lg">${accepted.toFixed(3)}</text>
      </g>
      <circle cx="120" cy="120" r="104" fill="none" stroke="#131412" stroke-width="1.5"/>
    </svg>
    <figcaption><b>XY × 10</b>Call 2 lands on the line and is rejected. Call 3 clears it by ${(accepted - limit).toFixed(2)} mm.</figcaption>
  </figure>`;
}

function fit(d, s) {
  const f = s.heroBoard.fault;
  const all = [f.closureMm.before, f.closureMm.after, f.planGapMm.before, f.planGapMm.after];
  const lo = Math.floor(Math.min(...all, 0) - 0.5);
  const hi = Math.ceil(Math.max(...all) + 0.5);
  let beam = "";
  for (let i = lo * 2; i <= hi * 2; i++) {
    const mm = i / 2;
    const maj = i % 2 === 0;
    beam += `<i class="${maj ? "mj" : "mn"}" style="left:${pct(mm, lo, hi).toFixed(2)}%"></i>`;
    if (maj) beam += `<span class="${mm % 2 ? "odd" : ""}${mm === 0 ? " zr" : ""}" style="left:${pct(mm, lo, hi).toFixed(2)}%">${mm === 0 ? "0" : sgn(mm, 0)}</span>`;
  }
  const calls = s.heroTrial.calls;
  const rej = calls.find((c) => c.kind === "fit");
  const acc = calls.find((c) => c.kind === "accepted");
  return `<section class="sec" id="s-fit" aria-labelledby="s-fit-h">
    ${sech("03 · FIT", "Two axes, one shared zero.", `The fault and the fix are two different measurements, and both must pass. Z is how far the lid closes into ${esc(s.heroBoard.part.ref)} from above. XY is the sideways gap to the rib in plan.`, "s-fit")}
    <div class="readouts">
      <div><span>Z closure margin</span><b class="mono"><em class="red">${sgn(f.closureMm.before)}</em> → <em class="green">${sgn(f.closureMm.after)}</em> mm</b><small>needs ≥ ${sgn(f.closureMm.needs)} mm</small></div>
      <div><span>XY plan gap</span><b class="mono"><em class="red">${sgn(f.planGapMm.before)}</em> → <em class="green">${sgn(f.planGapMm.after)}</em> mm</b><small>needs more than ${f.planGapMm.needs.toFixed(2)} mm</small></div>
    </div>
    <div class="ruler">
      <div class="rl">
        ${axisRow("Z", "closure margin", f.closureMm, lo, hi, `≥ ${sgn(f.closureMm.needs)}`)}
        <div class="axr beam-row"><div class="axl"><b>mm</b><span>0 = contact</span></div><div class="beam"><div class="bi">${beam}</div></div></div>
        ${axisRow("XY", "plan gap", f.planGapMm, lo, hi, `&gt; ${f.planGapMm.needs.toFixed(2)}`)}
        <p class="key"><span><i class="kb"></i>As designed, clash</span><span><i class="ka"></i>After repair</span><span><i class="kn"></i>Inside the limit</span></p>
      </div>
      ${loupe(f.planGapMm.needs, rej.ribGapMm, acc.ribGapMm)}
    </div>
  </section>`;
}

const checksPassed = (c) => Object.entries(c.checks ?? {}).filter(([, ok]) => ok).map(([k]) => k);
const joinAnd = (xs) => (xs.length < 2 ? xs.join("") : `${xs.slice(0, -1).join(", ")} and ${xs[xs.length - 1]}`);

export function renderTrial(d, i) {
  const t = d.trials[i];
  const limit = d.aiLimits.deadlineMs;
  const needs = d.views.retry.needsGapMm;
  let at = 0;
  let line = "";
  t.calls.forEach((c, j) => {
    const a = (at / limit) * 100;
    const w = (c.providerMs / limit) * 100;
    const vw = ((c.verifierMs ?? 0) / limit) * 100;
    at += c.providerMs + (c.verifierMs ?? 0);
    const b = (at / limit) * 100;
    const cls = c.kind === "accepted" ? "acc" : c.kind === "fit" ? "rej" : "sch";
    line += `<i class="seg" style="left:${a.toFixed(2)}%;width:${w.toFixed(2)}%;animation-delay:${j * 140}ms"></i>`;
    if (vw) line += `<i class="ver" style="left:${(a + w).toFixed(2)}%;width:${Math.max(vw, 0.4).toFixed(2)}%"></i>`;
    line += `<i class="via ${cls}" style="left:${b.toFixed(2)}%"></i>`;
    line += `<span class="dur" style="left:${(a + w / 2).toFixed(2)}%"><em>call ${c.call} · </em>${sec2(c.providerMs)}</span>`;
  });
  const end = (t.proposalToExportMs / limit) * 100;
  line += `<span class="tm" style="left:0">0 s</span><span class="tm end${end > 50 ? " flip" : ""}" style="left:${end.toFixed(2)}%">${sec1(t.proposalToExportMs)} · exported</span><span class="tm lim">${limit / 1000} s limit</span>`;

  const cards = t.calls.map((c) => {
    const tag = c.kind === "schema" ? `<span class="tag sch">Schema</span>` : c.kind === "fit" ? `<span class="tag red">FIT reject</span>` : `<span class="tag green">Accepted</span>`;
    const pose = c.pose ? `${c.pose.x.toFixed(2)}, ${c.pose.y.toFixed(2)}` : "No pose";
    const why = c.kind === "schema"
      ? `Reply hit the ${d.aiLimits.maxTokens}-token cap before the JSON closed. Nothing to check.`
      : c.kind === "fit"
        ? `Plan gap ${c.ribGapMm.toFixed(3)} mm. Needs more than ${needs.toFixed(2)}.`
        : `Plan gap ${c.ribGapMm.toFixed(3)} mm. ${joinAnd(checksPassed(c))} pass.`;
    return `<div class="cc" data-k="${c.kind}">
      <div class="h"><b>Call ${c.call}</b>${tag}</div>
      <div class="rid">${esc(c.requestId)}</div>
      <div class="pose num"><small>Proposed pose, mm</small>${pose}</div>
      <div class="why">${why}</div>
      ${c.fit ? `<div class="fitm">${esc(c.fit)}</div>` : ""}
      ${c.rationale ? `<blockquote>${esc(c.rationale)}</blockquote>` : ""}
      <div class="meta"><span>model ${sec2(c.providerMs)}</span><span>checks ${c.verifierMs === null ? "–" : `${c.verifierMs} ms`}</span><span>${int(c.inTok)} in / ${int(c.outTok)} out</span><span>${usd(c.costUsd)}</span></div>
    </div>`;
  }).join("");

  const sum = [
    ["Proposal to export", `${sec1(t.proposalToExportMs)} of ${limit / 1000} s`],
    ["Calls", `${t.calls.length} of ${d.aiLimits.maxCallsPerTrial}`],
    ["Cost", usd(t.costUsd)],
    ["Part moved", `${t.displacementMm.toFixed(2)} mm`],
    ["Export sha256", esc(t.exportSha.slice(0, 12))]
  ];
  return `<div class="goal"><span>Goal sent to the model</span>${esc(t.goal)}</div>
    <div class="tl" data-trial="${i}">${line}</div>
    <div class="calls">${cards}</div>
    <div class="tsum">${sum.map(([k, v]) => `<div><div class="k">${k}</div><div class="v">${v}</div></div>`).join("")}</div>
    <p class="near">Nearest clear pose by plain search: ${t.baseline.x.toFixed(2)}, ${t.baseline.y.toFixed(2)}, ${t.baseline.displacementMm.toFixed(2)} mm away.</p>`;
}

function ai(d, s) {
  const i = d.trials.indexOf(s.heroTrial);
  const lids = d.trials.map((t) => `Lid ${t.lid}`);
  const tabs = d.trials.map((t, j) => `<button type="button" role="tab" id="tab-${j}" aria-controls="trial" aria-selected="${j === i}" tabindex="${j === i ? 0 : -1}" data-t="${j}">Trial ${j + 1}<small>${esc(lids[j])}</small></button>`).join("");
  const spend = (d.aiSpendUsd / d.aiSpendCapUsd) * 100;
  return `<section class="sec" id="s-ai" aria-labelledby="s-ai-h">
    ${sech("04 · AI TRACE", "The model proposes. The checks decide.", `${d.trials.length} recorded ${plural(d.trials.length, "trial")} on ${esc(d.product.model)}, each drawn to scale against the ${d.aiLimits.deadlineMs / 1000} s limit. In each one the checks rejected a real pose, sent back the measurement, and accepted the next one. Request IDs are masked.`, "s-ai")}
    <div class="tabs" role="tablist" aria-label="Recorded trials">${tabs}</div>
    <div id="trial" role="tabpanel" aria-labelledby="tab-${i}" tabindex="0">${renderTrial(d, i)}</div>
    <div class="spend">
      <div class="trk"><i style="width:${spend.toFixed(1)}%"></i></div>
      <p><b>${usd(d.aiSpendUsd)}</b> of the $${d.aiSpendCapUsd.toFixed(2)} cap, across ${d.aiCallsTotal} calls in ${d.aiRelayRuns} relay runs, failed runs included.</p>
    </div>
  </section>`;
}

export function chartBars(d) {
  const ms = d.thermal.runsMs;
  const max = Math.ceil(Math.max(...ms) / 2) * 2;
  const W = ms.length * 10;
  const y = (v) => 100 - (v / max) * 100;
  const bars = ms.map((v, i) => `<rect class="bar" data-i="${i}" x="${i * 10 + 1.5}" y="${y(v).toFixed(2)}" width="7" height="${(100 - y(v)).toFixed(2)}"/>`).join("");
  const grid = [];
  for (let g = 0; g <= max; g += 2) grid.push(g);
  return { max, W, y, bars, grid };
}

const steps = (b) => `${b.steps.join(" / ")} ${esc(b.unit)}`;

function thermal(d) {
  const t = d.thermal;
  const hb = d.boards.find((b) => b.id === t.board);
  const { max, W, y, bars, grid } = chartBars(d);
  const lines = [["p50", t.p50Ms], ["p95", t.p95Ms]];
  const peak = Math.max(...t.cases.map((c) => c.peakRiseC));
  const A = t.assumptions;
  const assume = [
    ["Grid", t.grid.replace(/x/g, " × ")],
    ["Ambient", `${A.ambientC} °C`],
    ["Convection, top and bottom", `${A.hTopWm2K} W/m²K`],
    ["Copper", `${A.kCopper} W/mK`],
    ["FR4, in-plane / through", `${A.kFr4InPlane} / ${A.kFr4Through} W/mK`],
    ["Board edges", A.edges],
    ["Left out", A.excluded]
  ];
  return `<section class="sec" id="s-thermal" aria-labelledby="s-thermal-h">
    ${sech("08 · THERMAL", `A warmed solve takes ${ms2(t.p95Ms)} at p95.`, `${esc(t.workload)}: ${t.runsMs.length} solves of the ${esc(hb.name)}’s real copper and vias on a ${t.grid.replace(/x/g, " × ")} grid. In the app the heat map re-solves when you switch boards or change the load step, not while a part moves. It models an example load; it isn’t a measurement.`, "s-thermal")}
    <div class="two">
      <div>
        <div class="chart">
          <div class="ct"><b>${t.runsMs.length} solves · ${esc(t.workload)}</b><span id="hov" aria-live="polite">Point at a bar for its run</span></div>
          <div class="lgd">${lines.reverse().map(([n, v]) => `<span><i class="${n}"></i>${n} ${v.toFixed(2)} ms</span>`).join("")}</div>
          <div class="plot">
            ${grid.map((g) => `<span class="gy" style="top:${y(g).toFixed(2)}%">${g}</span><i class="gl" style="top:${y(g).toFixed(2)}%"></i>`).join("")}
            <svg id="runs" viewBox="0 0 ${W} 100" preserveAspectRatio="none" tabindex="0" role="img" aria-label="Solve time for ${t.runsMs.length} runs, max ${max} ms scale">${bars}</svg>
            ${lines.map(([n, v]) => `<i class="pl ${n}" style="top:${y(v).toFixed(2)}%"></i>`).join("")}
          </div>
          <div class="cx"><span>run 1</span><span>ms per solve</span><span>run ${t.runsMs.length}</span></div>
          <p class="csv">Raw runs: <a href="${esc(t.sourceUrl)}"><code>${esc(t.source)}</code></a></p>
        </div>
        <div class="budget">
          <div class="trk"><i style="width:${((t.p95Ms / t.budgetMs) * 100).toFixed(2)}%"></i></div>
          <div class="sc"><span>0</span><span>${t.budgetMs} ms budget</span></div>
          <p class="cp">p95 uses <b>${((t.p95Ms / t.budgetMs) * 100).toFixed(1)} %</b> of the ${t.budgetMs} ms budget. ${t.allConverged ? `All ${t.runsMs.length} runs converged.` : "Not every run converged."}</p>
        </div>
        ${fold("thermal-boards", "Every board, and the reference fixtures", `<table class="t per">
          <caption>Every board · ${esc(t.workload)}</caption>
          <thead><tr><th scope="col">Board</th><th scope="col">Load steps</th><th scope="col" class="r">p95 solve</th></tr></thead>
          <tbody>${t.boards.map((b) => `<tr data-board="${esc(b.id)}"><td>${esc(b.name)}<a class="csvl" href="${esc(b.csvUrl)}">${esc(b.csv.replace(/^bench\//, ""))}</a></td><td>${steps(b)}<span>+${b.peakRiseC.map((c) => c.toFixed(1)).join(" / +")} °C</span></td><td class="r">${ms2(b.p95Ms)}</td></tr>`).join("")}</tbody>
        </table>
        <div class="list"><h4>Reference fixtures · ${t.fixtures.length} of ${t.fixtures.length}</h4><ul>${t.fixtures.map((f) => `<li><span>${esc(f.name)}</span><span>${esc(f.result)}</span></li>`).join("")}</ul></div>`)}
      </div>
      <div>
        <div class="stat3"><div><span>p50</span><b class="num">${t.p50Ms.toFixed(2)}<small>ms</small></b></div><div><span>p95</span><b class="num">${t.p95Ms.toFixed(2)}<small>ms</small></b></div><div><span>max</span><b class="num">${t.maxMs.toFixed(2)}<small>ms</small></b></div></div>
        <table class="t">
          <caption>${esc(hb.name)} · peak rise per example load</caption>
          <thead><tr><th scope="col">5 V load</th><th scope="col" class="r">Modeled heat loss</th><th scope="col">Peak rise</th></tr></thead>
          <tbody>${t.cases.map((c) => `<tr><td>${c.amps} A</td><td class="r">${c.heatW.toFixed(2)} W</td><td><span class="rise"><i style="width:${((c.peakRiseC / peak) * 100).toFixed(1)}%"></i></span>+${c.peakRiseC.toFixed(1)} °C</td></tr>`).join("")}</tbody>
        </table>
        <p class="tnote">Modeled heat loss is the sum of the assumed component losses, not supply power.</p>
        ${fold("thermal-assumptions", "Model assumptions", `<div class="list"><ul>${assume.map(([a, b]) => `<li><span>${a}</span><span>${esc(b)}</span></li>`).join("")}</ul></div>`)}
      </div>
    </div>
  </section>`;
}

const ecsVerdict = (g) => (g.moveToEcsTickP95Ms > g.moveToEcsTickTargetMs ? "above" : "within");

function pointerDrag(pd) {
  const takes = pd.takes.length
    ? `<table class="t drag"><caption>${esc(pd.method)}</caption><thead><tr><th scope="col">Take</th><th scope="col" class="r">Length</th><th scope="col" class="r">Samples</th><th scope="col" class="r">p95</th><th scope="col" class="r">Final gap</th></tr></thead>
        <tbody>${pd.takes.map((t) => `<tr><td>${esc(t.label)}</td><td class="r">${sec2(t.durationMs)}</td><td class="r">${int(t.samples)}</td><td class="r">${fix(t.p95Ms, 1)} ms</td><td class="r">${sgn(t.finalGapMm)} mm</td></tr>`).join("")}</tbody></table>`
    : "";
  return `<div class="drag" data-status="${esc(pd.status)}"><h4>Pointer drag</h4><p>${esc(pd.summary)}</p>${takes}</div>`;
}

function gate(d) {
  const g = d.gateA;
  const r = g.rayProbes;
  const best = Math.min(...g.coldLaunchMs);
  const under = g.coldLaunchMs.filter((m) => m < g.coldBudgetMs).length;
  const mini = [
    [`${g.fpsMedian} FPS`, `median over ${int(g.frames)} frames`],
    [`${g.moveToPoseP95Ms} ms`, `accessibility move to new pose and fit, p95 of ${g.moves} moves`],
    [`${g.moveToEcsTickP95Ms} ms`, `accessibility move to next ECS tick (emulator p95), ${ecsVerdict(g)} the ${g.moveToEcsTickTargetMs} ms target`],
    [`${g.loadChangeP95Ms} ms`, `heat map after a load change, p95 of ${g.loadChanges} changes`],
    [`${g.maxFrameMs} ms`, `longest frame in the ${g.runSeconds} s run, ${g.longFrames} over 100 ms`]
  ];
  const checks = median(g.checksShownMs);
  const search = g.nearestClear.map((b) => `${esc(d.boards.find((x) => x.id === b.board)?.name ?? b.board)} ${b.maxFrameMs} ms`).join(", ");
  return `<section class="sec" id="s-gate" aria-labelledby="s-gate-h">
    ${sech("06 · ON THE EMULATOR", `What ${esc(d.product.emulator)} measured.`, "The APK runs offline from a cold start. The timings come from accessibility moves, not hand or pointer drags. These are emulator numbers, not headset numbers.", "s-gate")}
    <div class="gate">
      <div><h3>Ray probes vs Kotlin BVH</h3><div class="n num">${r.passed}<small>of ${r.total}</small></div><div class="probes" aria-hidden="true">${"<i></i>".repeat(r.passed)}${"<i class='off'></i>".repeat(r.total - r.passed)}</div><p>${esc(r.scope)}. Worst difference ${r.worstDeltaMm.toFixed(3)} mm. Tolerance ${r.toleranceMm.toFixed(2)} mm.</p></div>
      <div><h3>Cold launch, offline</h3><div class="n num">${(best / 1000).toFixed(1)}<small>s best</small></div>
        <table class="t launch"><thead><tr><th scope="col">Run</th><th scope="col">vs ${int(g.coldBudgetMs)} ms</th><th scope="col" class="r">ms</th></tr></thead>
        <tbody>${g.coldLaunchMs.map((m, i) => `<tr><td>${i + 1}</td><td><span class="lt"><i style="width:${((m / g.coldBudgetMs) * 100).toFixed(1)}%"></i></span></td><td class="r">${int(m)}</td></tr>`).join("")}</tbody></table>
        <p>${under} of ${g.coldLaunchMs.length} under the ${(g.coldBudgetMs / 1000).toFixed(1)} s budget, after clearing app data. The board is movable from launch; all four checks finish at ${(checks / 1000).toFixed(1)} s (median).</p></div>
      <div><h3>Interaction</h3><div class="mini">${mini.map(([a, b]) => `<div><b class="num">${a}</b><span>${b}</span></div>`).join("")}</div><p>Find nearest clear runs on a background thread. Longest frame during the search: ${search}. Panel updates are coalesced, so rendered-frame lag wasn’t measured.</p>${pointerDrag(g.pointerDrag)}</div>
    </div>
  </section>`;
}

function timingLimit(d) {
  const g = d.gateA;
  return `Interaction numbers come from ${d.product.emulator} driven by accessibility moves, not a headset or hand drags. ${g.moveToEcsTickP95Ms} ms is a move to the next ECS tick at p95, ${ecsVerdict(g)} the ${g.moveToEcsTickTargetMs} ms target. Panel updates are coalesced, so rendered-frame timing wasn’t measured. The longest frame in that run was ${g.maxFrameMs} ms, and the first visit to each board builds its 3D scene in one frame of up to about 1.8 s.`;
}

function limits(d) {
  return `<section class="sec" id="s-limits" aria-labelledby="s-limits-h">
    ${sech("09 · LIMITS WE PUBLISH", "What these numbers don’t show.", "Read these before you trust the rest.", "s-limits")}
    <ol class="limits">${[...d.limits, timingLimit(d)].map((l) => `<li>${esc(l)}</li>`).join("")}</ol>
  </section>`;
}

function footer(d) {
  const p = d.product;
  return `<footer class="foot-tb">
    <div class="c-wm"><div class="wm">${esc(p.name)}</div><div class="v sub">${esc(p.line)}</div></div>
    <div><div class="k">Sheet</div><div class="v">1 of 1</div></div>
    <div><div class="k">Date</div><div class="v">${esc(p.date)}</div></div>
    <div><div class="k">Licence</div><div class="v">${esc(p.name)} · ${esc(p.licence)}</div></div>
    <div class="c-tools"><div class="k">Built and checked with</div><div class="v">${[p.kicad, p.sdk, p.emulator, p.model].map(esc).join(" · ")}</div></div>
    <div class="c-boards"><div class="k">Third-party boards</div><ul>${d.boards.map((b) => `<li>${b.sourceUrl ? `<a href="${esc(b.sourceUrl)}" rel="noopener">${esc(b.name)}</a>` : `<span>${esc(b.name)}</span>`}<em>${esc(b.author)} · ${esc(b.licence)}</em></li>`).join("")}</ul></div>
    <div class="c-sha"><div class="k">APK sha256</div><div class="v mono">${esc(d.install.apkSha256)}</div><a class="repo" href="${esc(p.repo)}">${esc(repoName(p.repo))}</a></div>
  </footer>`;
}

const panelHead = (id, title, close) => `<div class="dh"><h2 id="${id}-h">${title}</h2><button type="button" class="shut" data-close aria-label="${close}"><svg viewBox="0 0 18 18" aria-hidden="true"><path d="M4 4l10 10M14 4 4 14"/></svg></button></div>`;

function panels(d) {
  const i = d.install;
  const sig = i.signature;
  const rows = INDEX.map(([id, t, sub], j) => `<li><a href="#${id}"><span class="pn">${String(j + 1).padStart(2, "0")}</span><b>${t}</b><small>${sub}</small></a></li>`).join("");
  return `<dialog class="sheetd" id="s-index" aria-labelledby="s-index-h">
    ${panelHead("s-index", "Sheet index", "Close index")}
    <ol class="toc">${rows}</ol>
    <p class="toc-x"><button type="button" class="lnk" data-open="s-install">Install and verify the APK</button><a class="lnk" href="#s-receipt">Verification receipt</a></p>
  </dialog>
  <dialog class="sheetd" id="s-install" aria-labelledby="s-install-h">
    ${panelHead("s-install", "Install and verify", "Close install panel")}
    <p class="dl">You need a PICO OS 6 device or ${esc(d.product.emulator)}, and <code>pico-cli</code>. No account, key or network. TRACELAB has only been run on the emulator.</p>
    <ol class="steps">
      <li><b>Download</b><a class="btn sm" href="${esc(i.apkReleaseUrl)}">${GET}${esc(i.apkFile)}<span class="ver">${esc(d.product.tag)}</span></a></li>
      <li><b>Check the file</b><div class="cmd"><pre><code>shasum -a 256 ${esc(i.apkFile)}</code></pre></div><p class="hash">It should print the SHA-256 below.</p></li>
      <li><b>Install and launch</b><div class="cmd"><pre><code id="cmd">${i.commands.map((c) => c.split(" ").map((w) => `<span class="nw">${esc(w)}</span>`).join(" ")).join("\n")}</code></pre><button type="button" id="copy">Copy</button></div><p class="copy-msg" id="copyMsg" role="status"></p></li>
    </ol>
    <dl class="apk">
      <div><dt>File</dt><dd>${esc(i.apkFile)} · ${mb(i.apkBytes)} <small>${int(i.apkBytes)} bytes</small></dd></div>
      <div><dt>SHA-256</dt><dd class="mono">${esc(i.apkSha256.slice(0, 32))}<wbr>${esc(i.apkSha256.slice(32))}</dd></div>
      <div><dt>Signature</dt><dd>${esc(sig.scheme)} · ${esc(sig.certificate)} <small>a debug build, not a store release</small></dd></div>
      <div><dt>Package</dt><dd><code>${esc(i.package)}</code> · version ${esc(i.versionName)}</dd></div>
    </dl>
  </dialog>`;
}

export function renderPage(d, asset = (p) => p) {
  const s = summarize(d);
  return `${header(d)}${hero(d, s)}${stage(d, s, asset)}${receipt(d, s)}${pico(d)}${boards(d)}${fit(d, s)}${ai(d, s)}${drc(d, s)}${gate(d)}${agents(d)}${thermal(d)}${limits(d)}${footer(d)}${panels(d)}`;
}
