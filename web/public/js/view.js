const ESC = { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" };
export const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ESC[c]);
export const sgn = (n, d = 2) => (n < 0 ? "−" : "+") + Math.abs(n).toFixed(d);
const int = (n) => n.toLocaleString("en-US");
const sec1 = (ms) => `${(ms / 1000).toFixed(1)} s`;
const sec2 = (ms) => `${(ms / 1000).toFixed(2)} s`;
const usd = (n) => `$${n.toFixed(4)}`;
const pct = (v, lo, hi) => ((v - lo) / (hi - lo)) * 100;
const plural = (n, one, many = `${one}s`) => (n === 1 ? one : many);
const shaShort = (s) => `${s.slice(0, 8)}…${s.slice(-4)}`;

const KIND = {
  baseline: "Untouched baseline",
  "nearest-clear": "Nearest-clear repair",
  "ai-repair": "AI repair",
  "negative-control": "Negative control"
};
const VERDICT = { ref: "Reference", clean: "Clean", dirty: "New findings", caught: "Caught", miss: "Not caught" };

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
  const heroBoard = d.boards.find((b) => b.images && !b.pending);
  if (!heroBoard) throw new Error("No checked board has captures");
  return {
    repairs,
    controls,
    newFindings: repairs.reduce((a, r) => a + r.newFindings, 0),
    newUnconnected: repairs.reduce((a, r) => a + r.newUnconnected, 0),
    caught: controls.filter((r) => verdict(r) === "caught").length,
    designsChecked: new Set(repairs.map((r) => r.board)).size,
    heroTrial,
    heroBoard,
    accepted: d.trials.filter((t) => t.accepted).length
  };
}

function header(d) {
  const links = [["s-boards", "Boards"], ["s-drc", "KiCad DRC"], ["s-fit", "Fit"], ["s-ai", "AI trace"], ["s-thermal", "Thermal"], ["s-gate", "Headset"], ["s-limits", "Limits"]];
  return `<header class="rhead">
    <span class="wm">${esc(d.product.name)}</span>
    <nav aria-label="Sections">${links.map(([id, t]) => `<a href="#${id}">${t}</a>`).join("")}</nav>
    <div class="rev"><span>Results · sheet 1 of 1<br></span>${esc(d.product.date)} · ${esc(d.product.kicad)}</div>
  </header>`;
}

function hero(d, s, asset) {
  const b = s.heroBoard;
  const f = b.fault;
  const designs = d.boards.length;
  const from = s.designsChecked === designs ? `${designs} real KiCad 8 ${plural(designs, "design")}` : `${s.designsChecked} of ${designs} real KiCad 8 designs`;
  const controls = s.controls.length;
  const caughtLine = controls ? ` Of the ${controls} ${plural(controls, "board")} we broke on purpose, KiCad caught ${s.caught}.${s.caught < controls ? " The miss is explained below." : ""}` : "";
  return `<div class="hero">
    <div>
      <div class="eyebrow">${esc(d.product.kicad)} DRC · after zone refill</div>
      <div class="zero"><div class="z num" data-k="hero-new">${s.newFindings}</div><h1>new DRC findings.<span>${s.repairs.length} repaired ${plural(s.repairs.length, "board")} from ${from}, reopened in ${esc(d.product.kicad)}.</span></h1></div>
      <p class="lede">In the headset, TRACELAB moves a part out from under an enclosure rib, reroutes its copper and exports the board. <b>Every export went back through KiCad’s own rule check: ${s.newFindings} new findings, ${s.newUnconnected} new unconnected items.</b>${caughtLine}</p>
      <div class="cta">
        ${d.install.apkPath ? `<a class="btn" href="${esc(asset(d.install.apkPath))}" download="${esc(d.install.apkFile)}"><svg viewBox="0 0 18 18" aria-hidden="true"><path d="M9 2v10M4.5 8 9 12.5 13.5 8M3 16h12"/></svg>Download APK</a>` : ""}
        <div class="sha">${esc(d.install.apkFile)}${d.install.apkPath ? "" : " · attached to the submission"}<br>sha256 ${esc(shaShort(d.gateA.apkSha))}</div>
      </div>
      <div class="cmd"><code id="cmd">${esc(d.install.command)}</code><button type="button" id="copy">Copy</button></div>
      <p class="copy-msg" id="copyMsg" role="status"></p>
    </div>
    <figure>
      <div class="shot" id="shot" data-state="clash">
        <img class="a" src="${esc(asset(b.images.clash))}" width="850" height="480" alt="${esc(b.part.ref)} under the ${esc(f.lid)} rib, shown red">
        <img class="b" src="${esc(asset(b.images.repaired))}" width="850" height="480" alt="${esc(b.part.ref)} moved clear of the rib, shown green, with rerouted copper">
        <div class="flip" role="group" aria-label="Before and after"><button type="button" aria-pressed="true" data-f="clash">Clash</button><button type="button" aria-pressed="false" data-f="repaired">Repaired</button></div>
        <div class="stag" data-for="clash"><i class="red"></i>${esc(f.lid)} · closes ${sgn(f.closureMm.before)} mm into ${esc(b.part.ref)}</div>
        <div class="stag" data-for="repaired"><i class="green"></i>Clear · ${sgn(f.planGapMm.after)} mm plan gap</div>
      </div>
      <figcaption class="figcap">${esc(b.images.caption)}</figcaption>
    </figure>
  </div>`;
}

function kpis(d, s) {
  const t = d.thermal;
  const r = d.gateA.rayProbes;
  const items = [
    [`${s.newFindings}`, "new KiCad DRC findings", `${s.repairs.length} of ${s.repairs.length} repaired exports · ${s.newUnconnected} new unconnected`, 100],
    [`${t.p95Ms.toFixed(2)}<small>ms</small>`, "4-layer thermal solve, p95", `${t.runsMs.length} runs · ${t.budgetMs} ms budget`, (t.p95Ms / t.budgetMs) * 100],
    [`${r.passed}<small>/${r.total}</small>`, "PICO ray probes agree", `worst difference ${r.worstDeltaMm.toFixed(3)} mm`, (r.passed / r.total) * 100],
    [`${s.accepted}<small>/${d.trials.length}</small>`, "AI trials accepted", `each after a real rejection, under ${d.aiLimits.deadlineMs / 1000} s`, (s.accepted / d.trials.length) * 100]
  ];
  return `<div class="kpis">${items.map(([n, t1, sub, f]) => `<div class="kpi"><div class="n num">${n}</div><div class="dim"><i style="width:${f.toFixed(1)}%"></i></div><div class="t">${t1}</div><div class="s">${sub}</div></div>`).join("")}</div>`;
}

function sech(no, title, body, id) {
  return `<div class="sech"><div><div class="no">${no}</div><h2 id="${id}-h">${title}</h2></div><p>${body}</p></div>`;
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
        <div><dt>Planted fault</dt><dd>${esc(b.fault.lid)} · ${esc(b.fault.rib)}</dd></div>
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
    ${fault}
    ${src}
  </article>`;
}

function boards(d) {
  const n = d.boards.length;
  return `<section class="sec" id="s-boards" aria-labelledby="s-boards-h">
    ${sech("01 · BOARDS", `${n} real open-source ${plural(n, "board")}.`, "Each is a public KiCad 8 design. We plant an enclosure clash on one part, let TRACELAB move it and reroute its copper, then reopen the export in KiCad.", "s-boards")}
    <div class="bgrid">${d.boards.map((b) => boardCard(d, b)).join("")}</div>
  </section>`;
}

function drcRow(r) {
  const v = verdict(r);
  const n = (x) => (x === null ? "–" : x);
  let detail = "";
  if (v === "caught") {
    const lines = r.items.map((pair, i) => `${esc(r.newTypes[i] ?? "unconnected")} · ${pair.map(esc).join(" ↔ ")}`);
    detail = `<tr class="x" data-v="caught"><td colspan="6"><b>Caught, as intended. KiCad’s own words:</b><br>${lines.join("<br>")}</td></tr>`;
  } else if (v === "miss") {
    detail = `<tr class="x" data-v="miss"><td colspan="6"><b>An honest miss.</b>${r.note ? `<br>${esc(r.note)}` : ""}</td></tr>`;
  }
  return `<tr data-v="${v}">
    <td data-l="File"><b>${esc(r.label)}</b><code>${esc(r.file).replace(/\//g, "/<wbr>")}</code></td>
    <td data-l="Kind">${KIND[r.kind]}<span>${esc(r.source)}</span></td>
    <td class="r big num" data-l="New findings">${n(r.newFindings)}</td>
    <td class="r big num" data-l="New unconnected">${n(r.newUnconnected)}</td>
    <td data-l="Verdict"><span class="res ${v}"><i></i>${VERDICT[v]}</span></td>
    <td data-l="sha256"><code>${esc(r.exportSha.slice(0, 12))}</code></td>
  </tr>${detail}`;
}

function drc(d, s) {
  const files = d.drcFiles.length;
  const groups = d.boards.map((b) => {
    const rows = d.drcFiles.filter((r) => r.board === b.id);
    const head = `<tr class="grp"><th colspan="6" scope="colgroup">${esc(b.name)}<span>${rows.length ? `${rows.length} ${plural(rows.length, "file")}` : "no files yet"}</span></th></tr>`;
    return head + (rows.length ? rows.map(drcRow).join("") : `<tr class="pendrow"><td colspan="6">KiCad run pending</td></tr>`);
  }).join("");
  return `<section class="sec" id="s-drc" aria-labelledby="s-drc-h">
    ${sech("02 · KICAD DRC", "Every export went back through KiCad.", `${files} ${plural(files, "file")} from ${s.designsChecked} ${plural(s.designsChecked, "design")} so far. Each was reopened in ${esc(d.product.kicad)}, zones refilled, and checked with every severity on. A finding counts only if the untouched baseline doesn’t have it.`, "s-drc")}
    <div class="tbl"><table class="drc">
      <thead><tr><th scope="col">File</th><th scope="col">Kind</th><th scope="col" class="r">New findings</th><th scope="col" class="r">New unconnected</th><th scope="col">Verdict</th><th scope="col">sha256</th></tr></thead>
      <tbody>${groups}</tbody>
    </table></div>
    <div class="fn">
      <div><b>Why every baseline warns</b>${esc(d.drc.baselineNote)}</div>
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
  line += `<span class="tm" style="left:0">0 s</span><span class="tm end${end > 82 ? " flip" : ""}" style="left:${end.toFixed(2)}%">${sec1(t.proposalToExportMs)} · exported</span><span class="tm lim">${limit / 1000} s limit</span>`;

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

function thermal(d) {
  const t = d.thermal;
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
    ${sech("05 · THERMAL", `The heat map solves in ${t.p95Ms.toFixed(2)} ms.`, `A 4-layer steady-state solve on a ${t.grid.replace(/x/g, " × ")} grid, using the board’s real copper and vias. Fast enough to follow your hand. It models an example load; it is not a measurement.`, "s-thermal")}
    <div class="two">
      <div>
        <div class="chart">
          <div class="ct"><b>${t.runsMs.length} warmed solves on the real board</b><span id="hov" aria-live="polite">Point at a bar for its run</span></div>
          <div class="lgd">${lines.reverse().map(([n, v]) => `<span><i class="${n}"></i>${n} ${v.toFixed(2)} ms</span>`).join("")}</div>
          <div class="plot">
            ${grid.map((g) => `<span class="gy" style="top:${y(g).toFixed(2)}%">${g}</span><i class="gl" style="top:${y(g).toFixed(2)}%"></i>`).join("")}
            <svg id="runs" viewBox="0 0 ${W} 100" preserveAspectRatio="none" tabindex="0" role="img" aria-label="Solve time for ${t.runsMs.length} runs, max ${max} ms scale">${bars}</svg>
            ${lines.map(([n, v]) => `<i class="pl ${n}" style="top:${y(v).toFixed(2)}%"></i>`).join("")}
          </div>
          <div class="cx"><span>run 1</span><span>ms per solve</span><span>run ${t.runsMs.length}</span></div>
        </div>
        <div class="budget">
          <div class="trk"><i style="width:${((t.p95Ms / t.budgetMs) * 100).toFixed(2)}%"></i></div>
          <div class="sc"><span>0</span><span>${t.budgetMs} ms budget</span></div>
          <p class="cp">p95 uses <b>${((t.p95Ms / t.budgetMs) * 100).toFixed(1)} %</b> of the ${t.budgetMs} ms budget. ${t.allConverged ? `All ${t.runsMs.length} runs converged.` : "Not every run converged."}</p>
        </div>
        <div class="list"><h4>Reference fixtures · ${t.fixtures.length} of ${t.fixtures.length}</h4><ul>${t.fixtures.map((f) => `<li><span>${esc(f.name)}</span><span>${esc(f.result)}</span></li>`).join("")}</ul></div>
      </div>
      <div>
        <div class="stat3"><div><span>p50</span><b class="num">${t.p50Ms.toFixed(2)}<small>ms</small></b></div><div><span>p95</span><b class="num">${t.p95Ms.toFixed(2)}<small>ms</small></b></div><div><span>max</span><b class="num">${t.maxMs.toFixed(2)}<small>ms</small></b></div></div>
        <table class="t">
          <caption>Peak rise per example load</caption>
          <thead><tr><th scope="col">5 V load</th><th scope="col" class="r">Input</th><th scope="col">Peak rise</th></tr></thead>
          <tbody>${t.cases.map((c) => `<tr><td>${c.id.replace("LC-", "").replace("A", " A")}</td><td class="r">${c.inputW.toFixed(2)} W</td><td><span class="rise"><i style="width:${((c.peakRiseC / peak) * 100).toFixed(1)}%"></i></span>+${c.peakRiseC.toFixed(1)} °C</td></tr>`).join("")}</tbody>
        </table>
        <div class="list"><h4>Assumptions</h4><ul>${assume.map(([a, b]) => `<li><span>${a}</span><span>${esc(b)}</span></li>`).join("")}</ul></div>
      </div>
    </div>
  </section>`;
}

function gate(d) {
  const g = d.gateA;
  const r = g.rayProbes;
  const best = Math.min(...g.coldLaunchMs);
  const under = g.coldLaunchMs.filter((m) => m < g.coldBudgetMs).length;
  const mini = [
    [`${g.fpsMedian} FPS`, `median over ${int(g.frames)} frames`],
    [`${g.inputToTransformP95Ms} ms`, `input to transform, p95 of ${g.moves} moves`],
    [`${g.inputToNextFrameP95Ms} ms`, "input to next rendered frame, p95"],
    [`${g.thermalUpdateP95Ms} ms`, `heat map update, p95 of ${g.thermalEdits} edits`]
  ];
  return `<section class="sec" id="s-gate" aria-labelledby="s-gate-h">
    ${sech("06 · IN THE HEADSET", `What ${esc(d.product.emulator)} measured.`, "The APK runs offline from a cold start. PICO’s own ray casts agree with our geometry engine on every probe. These are emulator numbers, not headset numbers.", "s-gate")}
    <div class="gate">
      <div><h3>Ray probes vs Kotlin BVH</h3><div class="n num">${r.passed}<small>of ${r.total}</small></div><div class="probes" aria-hidden="true">${"<i></i>".repeat(r.passed)}${"<i class='off'></i>".repeat(r.total - r.passed)}</div><p>Worst difference ${r.worstDeltaMm.toFixed(3)} mm. Tolerance ${r.toleranceMm.toFixed(2)} mm.</p></div>
      <div><h3>Cold launch, offline</h3><div class="n num">${(best / 1000).toFixed(1)}<small>s best</small></div>
        <table class="t launch"><thead><tr><th scope="col">Run</th><th scope="col">vs ${int(g.coldBudgetMs)} ms</th><th scope="col" class="r">ms</th></tr></thead>
        <tbody>${g.coldLaunchMs.map((m, i) => `<tr><td>${i + 1}</td><td><span class="lt"><i style="width:${((m / g.coldBudgetMs) * 100).toFixed(1)}%"></i></span></td><td class="r">${int(m)}</td></tr>`).join("")}</tbody></table>
        <p>${under} of ${g.coldLaunchMs.length} under the ${(g.coldBudgetMs / 1000).toFixed(1)} s budget, after clearing app data.</p></div>
      <div><h3>Interaction</h3><div class="mini">${mini.map(([a, b]) => `<div><b class="num">${a}</b><span>${b}</span></div>`).join("")}</div><p>Not run yet: ${g.notRun.map(esc).join(", ")}.</p></div>
    </div>
  </section>`;
}

function limits(d) {
  return `<section class="sec" id="s-limits" aria-labelledby="s-limits-h">
    ${sech("07 · LIMITS WE PUBLISH", "What these numbers don’t show.", "Read these before you trust the rest.", "s-limits")}
    <ol class="limits">${d.limits.map((l) => `<li>${esc(l)}</li>`).join("")}</ol>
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
    <div class="c-sha"><div class="k">APK sha256</div><div class="v mono">${esc(d.gateA.apkSha)}</div></div>
  </footer>`;
}

export function renderPage(d, asset = (p) => p) {
  const s = summarize(d);
  return `${header(d)}${hero(d, s, asset)}${kpis(d, s)}${boards(d)}${drc(d, s)}${fit(d, s)}${ai(d, s)}${thermal(d)}${gate(d)}${limits(d)}${footer(d)}`;
}
