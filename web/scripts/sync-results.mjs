import { readFileSync, writeFileSync, existsSync, readdirSync, statSync } from "node:fs";
import { createHash } from "node:crypto";
import { join, dirname, resolve, relative, basename } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { parseArgs } from "node:util";

const here = dirname(fileURLToPath(import.meta.url));
export const REPO_ROOT = resolve(here, "../..");
export const RESULTS_PATH = resolve(here, "../public/data/results.json");
export const DEFAULTS = {
  root: REPO_ROOT,
  bench: join(REPO_ROOT, "bench"),
  drc: join(REPO_ROOT, "kicad-drc"),
  boards: join(REPO_ROOT, "boards"),
  recorded: join(REPO_ROOT, "android/app/src/main/assets/recorded-ai-run.json"),
  apk: null
};
const DRC_EXIT = { 0: "no violations", 5: "violations found" };
const RIB_COPY = { "EMI fence": "simulated fence" };

const json = (p) => JSON.parse(readFileSync(p, "utf8"));
const round = (v, d = 2) => Math.sign(v) * Math.round(Math.abs(v) * 10 ** d + 1e-7) / 10 ** d;
const pose = (p) => `${p.x.toFixed(2)}, ${p.y.toFixed(2)}`;
const sha256 = (p) => createHash("sha256").update(readFileSync(p)).digest("hex");
const routedMm = (checks) => Number(checks.find((c) => c.id === "LOOP").measured.match(/routed ([0-9.]+) mm/)[1]);
const walk = (dir) => readdirSync(dir).flatMap((n) => (statSync(join(dir, n)).isDirectory() ? walk(join(dir, n)) : [join(dir, n)]));

export function nearestRank(values, p) {
  const sorted = [...values].sort((a, b) => a - b);
  return sorted[Math.ceil(p * sorted.length) - 1];
}

export function readBenchCsv(path) {
  const [head, ...lines] = readFileSync(path, "utf8").trim().split("\n");
  const cols = head.split(",");
  const rows = lines.map((l) => Object.fromEntries(l.split(",").map((v, i) => [cols[i], v])));
  const ms = rows.map((r) => Number(r.millis));
  return {
    runsMs: ms,
    iterations: rows.map((r) => Number(r.iterations)),
    p50Ms: nearestRank(ms, 0.5),
    p95Ms: nearestRank(ms, 0.95),
    maxMs: Math.max(...ms),
    allConverged: rows.every((r) => r.converged === "true")
  };
}

export function readDrcReport(dir, variant, kicad) {
  const reportPath = join(dir, `${variant}-drc.json`);
  const exitPath = join(dir, `${variant}-drc.exit`);
  if (!existsSync(exitPath)) throw new Error(`${exitPath}: no exit code recorded`);
  const exit = Number(readFileSync(exitPath, "utf8").trim());
  if (!(exit in DRC_EXIT)) throw new Error(`${exitPath}: kicad-cli exit ${exit}, expected 0 or 5. This run is invalid.`);
  if (!existsSync(reportPath)) throw new Error(`${reportPath}: no DRC report`);
  const drc = json(reportPath);
  if (!Array.isArray(drc.violations) || !Array.isArray(drc.unconnected_items)) throw new Error(`${reportPath}: not a KiCad DRC report`);
  if (kicad && drc.kicad_version !== kicad) throw new Error(`${reportPath}: KiCad ${drc.kicad_version}, expected ${kicad}`);
  const found = drc.violations.length + drc.unconnected_items.length;
  if ((found > 0) !== (exit === 5)) throw new Error(`${reportPath}: exit ${exit} (${DRC_EXIT[exit]}) but ${found} findings`);
  const byType = {};
  for (const v of drc.violations) byType[v.type] = (byType[v.type] ?? 0) + 1;
  return {
    warnings: drc.violations.filter((v) => v.severity === "warning").length,
    errors: drc.violations.filter((v) => v.severity === "error").length,
    unconnected: drc.unconnected_items.length,
    byType: Object.fromEntries(Object.entries(byType).sort(([a], [b]) => a.localeCompare(b))),
    exit
  };
}

function newItems(diff) {
  const groups = new Map();
  for (const f of [...diff.new_findings, ...diff.new_unconnected]) {
    const items = f.items.map((i) => i.description);
    const key = JSON.stringify([f.type, f.severity, items]);
    if (groups.has(key)) groups.get(key).count += f.count;
    else groups.set(key, { type: f.type, severity: f.severity, items, count: f.count });
  }
  return [...groups.values()];
}

function readDiff(path) {
  const diff = json(path);
  if (!diff.totals) throw new Error(`${path}: old diff format. Regenerate it with tools/kicad/drc_diff.py.`);
  return diff;
}

function boardIndex(boardsDir) {
  const index = new Map();
  for (const f of walk(boardsDir).filter((p) => p.endsWith(".kicad_pcb"))) index.set(sha256(f), f);
  return index;
}

function drcRow(ctx, board, caseId, meta) {
  const dir = join(ctx.drc, board, caseId);
  const [exportSha, refilledSha] = readFileSync(join(dir, "sha256.txt"), "utf8").trim().split("\n").map((l) => l.split(/\s+/)[0]);
  if (meta.expectSha && meta.expectSha !== exportSha) throw new Error(`${dir}: DRC ran on ${exportSha}, but the artifact says ${meta.expectSha}`);
  const boardFile = ctx.boardFiles.get(exportSha);
  if (!boardFile) throw new Error(`${dir}: no file under boards/ hashes to ${exportSha}`);
  const repoPath = (p) => relative(ctx.root, p).split("\\").join("/");
  const url = (p) => `${ctx.repo}/blob/${ctx.tag}/${repoPath(p)}`;
  const diffPath = join(dir, "diff-vs-baseline.json");
  const diff = meta.kind === "baseline" ? null : readDiff(diffPath);
  return {
    board,
    id: caseId,
    label: meta.label,
    kind: meta.kind,
    source: meta.source,
    pose: meta.pose,
    loopMm: meta.loopMm ?? null,
    boardPath: repoPath(boardFile),
    links: {
      board: url(boardFile),
      drc: url(join(dir, "refilled-drc.json")),
      asExportedDrc: url(join(dir, "as-exported-drc.json")),
      diff: diff ? url(diffPath) : null
    },
    exportSha,
    refilledSha,
    asExported: readDrcReport(dir, "as-exported", ctx.kicad),
    refilled: readDrcReport(dir, "refilled", ctx.kicad),
    newFindings: diff ? diff.totals.new_findings : null,
    newUnconnected: diff ? diff.totals.new_unconnected : null,
    newItems: diff ? newItems(diff) : [],
    note: meta.note ?? null
  };
}

function trialFromRecording(t) {
  return {
    id: t.trialId,
    lid: t.variant,
    goal: t.goal,
    totalMs: Math.round(t.totalMillis),
    proposalToExportMs: Math.round(t.proposalToExportMillis),
    exportMs: round(t.exportMillis, 1),
    costUsd: t.costUsd,
    accepted: t.accepted,
    rejectThenAccept: t.rejectThenAccept,
    exportSha: t.export.sha256,
    baseline: t.baseline,
    displacementMm: t.acceptedDisplacementMm,
    calls: t.attempts.map((a) => {
      const fit = a.checks?.find((c) => c.id === "FIT");
      const failed = a.checks?.filter((c) => !c.pass).map((c) => c.id) ?? [];
      const kind = a.proposal === null ? "schema" : a.pass ? "accepted" : failed.includes("FIT") ? "fit" : null;
      if (!kind) throw new Error(`${t.trialId} call ${a.call}: rejected by ${failed.join(", ")}, which the page can't show`);
      const gap = fit?.details.map((s) => s.match(/lateral gap to rib (-?[0-9.]+) mm/)).find(Boolean);
      return {
        call: a.call,
        requestId: a.requestId,
        providerMs: Math.round(a.providerMillis),
        verifierMs: a.verifierMillis === null ? null : Math.round(a.verifierMillis),
        inTok: a.inputTokens,
        outTok: a.outputTokens,
        costUsd: a.costUsd,
        stop: a.stopReason,
        kind,
        pose: a.proposal ? { x: a.proposal.x, y: a.proposal.y, rot: a.proposal.rotation } : null,
        rationale: a.proposal?.rationale ?? null,
        fit: fit?.measured ?? null,
        ribGapMm: gap ? Number(gap[1]) : null,
        checks: a.checks ? Object.fromEntries(a.checks.map((c) => [c.id, c.pass])) : null,
        loop: a.checks?.find((c) => c.id === "LOOP")?.measured ?? null
      };
    })
  };
}

function lidFixture(label) {
  const [, kind, at] = label.replace(/^.*· /, "").match(/^(.*) at ([xy] [0-9.]+)$/);
  return { rib: RIB_COPY[kind] ?? kind, ribAt: at };
}

function chord(solid, axis, at) {
  if (solid.shape === "box") {
    const [lo, hi, min, max] = axis === "x" ? [solid.minY, solid.maxY, solid.minX, solid.maxX] : [solid.minX, solid.maxX, solid.minY, solid.maxY];
    return at < lo || at > hi ? null : [min, max];
  }
  const off = at - (axis === "x" ? solid.y : solid.x);
  const mid = axis === "x" ? solid.x : solid.y;
  if (Math.abs(off) >= solid.radiusMm) return null;
  const half = Math.sqrt(solid.radiusMm ** 2 - off ** 2);
  return [mid - half, mid + half];
}

function outlineSpans(outline, axis, at) {
  const [c, a] = axis === "x" ? [1, 0] : [0, 1];
  const hits = [];
  outline.forEach((p, i) => {
    const q = outline[(i + 1) % outline.length];
    if ((p[c] > at) !== (q[c] > at)) hits.push(p[a] + ((at - p[c]) * (q[a] - p[a])) / (q[c] - p[c]));
  });
  hits.sort((m, n) => m - n);
  return hits.flatMap((v, i) => (i % 2 ? [] : [{ minMm: round(v, 4), maxMm: round(hits[i + 1], 4) }]));
}

export function sectionCut(lid, board, at) {
  const shell = (name) => lid.solids.filter((s) => s.shell === name).flatMap((s) => {
    const span = chord(s, lid.axis, at);
    return span ? [{ id: s.id, kind: s.kind, minMm: round(span[0], 4), maxMm: round(span[1], 4), zMinMm: s.zMinMm, zMaxMm: s.zMaxMm }] : [];
  });
  return { atMm: round(at, 4), lid: shell("lid"), base: shell("base"), board: outlineSpans(board.outline, lid.axis, at) };
}

function engineCut(lid, board) {
  const cut = sectionCut(lid, board, lid.cutAtMm);
  // WHY: the engine writes six significant digits, so a coordinate past 100 mm is only good to half a micron.
  const close = (a, b) => Math.abs(a - b) < 6e-4;
  const mine = [...cut.lid, ...cut.base];
  const theirs = lid.designedCut.solids;
  const agree = mine.length === theirs.length && mine.every((r, i) => r.id === theirs[i].id && close(r.minMm, theirs[i].min) && close(r.maxMm, theirs[i].max))
    && cut.board.length === lid.designedCut.board.length && cut.board.every((r, i) => close(r.minMm, lid.designedCut.board[i].min) && close(r.maxMm, lid.designedCut.board[i].max));
  if (!agree) throw new Error(`lid ${lid.id}: the page cuts the enclosure at ${lid.axis === "x" ? "y" : "x"} ${lid.cutAtMm} differently from the engine`);
  return cut;
}

export function fitSection(lid, board, fault, repair) {
  const t = lid.tolerance;
  const cross = lid.axis === "x" ? "y" : "x";
  if (repair.pose.rot !== lid.designedPose.rotation) throw new Error(`lid ${lid.id}: the repair turns the part, so its section can't be slid from the designed one`);
  const travel = repair.pose[lid.axis] - lid.designedPose[lid.axis];
  const clash = { minMm: lid.part.minMm, maxMm: lid.part.maxMm };
  const repaired = { minMm: round(clash.minMm + travel, 4), maxMm: round(clash.maxMm + travel, 4) };
  const cuts = { clash: engineCut(lid, board), repaired: sectionCut(lid, board, lid.cutAtMm + repair.pose[cross] - lid.designedPose[cross]) };
  const ribs = [cuts.clash, cuts.repaired].map((c) => c.lid.find((r) => r.kind === "LID_RIB"));
  if (!ribs[0] || !ribs[1] || ribs[0].minMm !== ribs[1].minMm || ribs[0].maxMm !== ribs[1].maxMm) throw new Error(`lid ${lid.id}: the rib isn't the same in both sections, so one drawing can't measure both poses against it`);
  const rib = { minMm: ribs[0].minMm, maxMm: ribs[0].maxMm, bottomAboveBoardMm: ribs[0].zMinMm };
  const below = (clash.minMm + clash.maxMm) / 2 < (rib.minMm + rib.maxMm) / 2;
  const gap = (p) => (below ? rib.minMm - p.maxMm : p.minMm - rib.maxMm);
  const governing = cuts.clash.lid.find((r) => r.id === lid.designed.governing);
  if (!governing) throw new Error(`lid ${lid.id}: ${lid.designed.governing} governs the designed fit but isn't in the section`);
  const over = cuts.repaired.lid.filter((r) => r.maxMm > repaired.minMm && r.minMm < repaired.maxMm);
  if (!over.length) throw new Error(`lid ${lid.id}: nothing of the lid is over the repaired part in its section`);
  const underside = Math.min(...over.map((r) => r.zMinMm));
  const drawn = {
    closureBefore: governing.zMinMm - lid.part.heightMm - t.zStackMm,
    closureAfter: underside - lid.part.heightMm - t.zStackMm,
    gapBefore: gap(clash),
    gapAfter: gap(repaired)
  };
  const engine = (a, b) => Math.abs(a - b) < 2e-4;
  const shown = (a, b) => round(a) === round(b);
  if (!engine(drawn.gapBefore, lid.designed.planGapMm) || !shown(drawn.gapBefore, fault.planGapMm.before) || !shown(drawn.gapAfter, fault.planGapMm.after)) throw new Error(`lid ${lid.id}: the drawn gaps ${round(drawn.gapBefore, 4)} → ${round(drawn.gapAfter, 4)} mm don't match the fit check's ${fault.planGapMm.before} → ${fault.planGapMm.after}`);
  if (!engine(drawn.closureBefore, lid.designed.worstClosureMm) || !shown(drawn.closureBefore, fault.closureMm.before) || !shown(drawn.closureAfter, fault.closureMm.after)) throw new Error(`lid ${lid.id}: the drawn closures ${round(drawn.closureBefore, 4)} → ${round(drawn.closureAfter, 4)} mm don't match the fit check's ${fault.closureMm.before} → ${fault.closureMm.after}`);
  if (underside !== lid.lid.undersideAboveBoardMm) throw new Error(`lid ${lid.id}: the lid over the repaired part is at ${underside} mm, the engine's lid underside at ${lid.lid.undersideAboveBoardMm} mm`);
  return {
    axis: lid.axis,
    boardThicknessMm: board.boardThicknessMm,
    copper: board.copper,
    part: { shape: lid.part.shape, heightMm: lid.part.heightMm, heightPlusMm: lid.part.heightPlusMm, heightSource: lid.part.heightSource, clash, repaired },
    rib,
    lid: lid.lid,
    cuts,
    zStackMm: t.zStackMm,
    nominalClosureMm: { before: lid.designed.nominalClosureMm, after: round(underside - lid.part.heightMm, 4) }
  };
}

function thermalBoard(ctx, b) {
  const t = b.thermal;
  const csv = join(ctx.bench, t.benchmark.csv);
  const bench = readBenchCsv(csv);
  if (Math.abs(bench.p95Ms - t.benchmark.p95Ms) > 1e-3) console.warn(`warning: ${relative(ctx.root, csv)} p95 ${bench.p95Ms} ms, artifacts.json says ${t.benchmark.p95Ms} ms; the page uses the CSV`);
  return {
    id: b.id,
    name: b.title,
    grid: t.grid,
    unit: t.unit,
    steps: t.steps,
    heatW: t.cases.map((c) => round(c.inputW, 3)),
    peakRiseC: t.cases.map((c) => round(c.peakRiseC, 1)),
    csv: relative(ctx.root, csv).split("\\").join("/"),
    csvUrl: `${ctx.repo}/blob/${ctx.tag}/${relative(ctx.root, csv).split("\\").join("/")}`,
    bench
  };
}

export function build(results, opts = {}) {
  const o = { ...DEFAULTS, ...opts };
  const artifacts = json(join(o.bench, "artifacts.json"));
  const recording = json(o.recorded);
  const out = structuredClone(results);
  const ctx = {
    root: o.root,
    drc: o.drc,
    bench: o.bench,
    repo: out.product.repo,
    tag: out.product.tag,
    kicad: out.product.kicad.replace(/^KiCad /, ""),
    boardFiles: boardIndex(o.boards)
  };
  const trials = recording.trials.map(trialFromRecording);
  const hero = trials.find((t) => t.exportSha.startsWith(out.views.retry.exportSha));
  if (!hero) throw new Error(`no recorded trial exported ${out.views.retry.exportSha}`);

  const sections = json(join(o.bench, "fit-sections.json")).boards;
  const rows = [];
  const boards = [];
  for (const b of artifacts.boards) {
    const stem = basename(b.working.path, ".kicad_pcb");
    const cosmetic = b.working.path.includes("/derived/cosmetic/");
    const start = b.variants[0].startPose;
    rows.push(drcRow(ctx, b.id, "baseline", {
      label: cosmetic ? "Baseline · cosmetic derivative" : "Baseline · upstream file",
      kind: "baseline",
      source: cosmetic ? "Upstream file minus a logo footprint" : "Upstream file, untouched",
      pose: pose(start),
      expectSha: b.working.sha256,
      note: cosmetic ? `Not the untouched upstream file: the ${out.board.removed} is removed.` : null
    }));
    for (const v of b.variants) {
      rows.push(drcRow(ctx, b.id, `repaired-lid-${v.variant.toLowerCase()}`, {
        label: `Repaired · Lid ${v.variant}`,
        kind: "nearest-clear",
        source: "Nearest clear pose",
        pose: pose(v.baselinePose),
        loopMm: routedMm(v.checks),
        expectSha: v.repairedExport.sha256
      }));
    }
    const live = recording.board === b.working.path ? recording.trials : [];
    live.forEach((t, i) => {
      const accepted = t.attempts.find((a) => a.pass);
      rows.push(drcRow(ctx, b.id, `live-trial-${i + 1}`, {
        label: `AI trial ${i + 1} · Lid ${t.variant}`,
        kind: "ai-repair",
        source: `${out.product.model} · call ${accepted.call}`,
        pose: pose(accepted.proposal),
        loopMm: routedMm(accepted.checks),
        expectSha: t.export.sha256
      }));
    });
    for (const v of b.variants) {
      rows.push(drcRow(ctx, b.id, `negative-control-lid-${v.variant.toLowerCase()}`, {
        label: `Negative control · Lid ${v.variant}`,
        kind: "negative-control",
        source: `Repaired export with the new copper to ${v.negativeControl.droppedPad} left out`,
        pose: pose(v.baselinePose),
        expectSha: v.negativeControl.sha256
      }));
    }
    const onDisk = readdirSync(join(o.drc, b.id)).filter((n) => statSync(join(o.drc, b.id, n)).isDirectory()).sort();
    const listed = rows.filter((r) => r.board === b.id).map((r) => r.id).sort();
    if (JSON.stringify(onDisk) !== JSON.stringify(listed)) throw new Error(`kicad-drc/${b.id} has ${onDisk.join(", ")}; the page lists ${listed.join(", ")}`);

    const heroBoard = live.length > 0;
    const v = heroBoard ? b.variants.find((x) => x.variant === hero.lid) : b.variants[0];
    const acc = heroBoard ? hero.calls.find((c) => c.kind === "accepted") : null;
    const fitAfter = heroBoard ? Number(acc.fit.match(/margin ([+−-][0-9.]+) mm/)[1].replace("−", "-")) : v.repairedFit.worstCaseMarginMm;
    const c = b.working.counts;
    const layers = Object.fromEntries(b.working.layers.map((l) => [l.layer, l]));
    const repairPose = heroBoard ? { x: acc.pose.x, y: acc.pose.y, rot: acc.pose.rot } : { x: v.baselinePose.x, y: v.baselinePose.y, rot: v.baselinePose.rotation };
    const kept = results.boards.find((x) => x.id === b.id);
    const cut = sections.find((x) => x.id === b.id);
    const fault = {
      lid: `Lid ${v.variant}`,
      fixture: "TRACELAB benchmark lid",
      ...lidFixture(v.label),
      closureMm: { before: v.planted.worstCaseMarginMm, after: fitAfter, needs: 0.3 },
      planGapMm: { before: round(v.planted.planGapMm), after: round(heroBoard ? acc.ribGapMm : v.repairedFit.planGapMm), needs: 0.45 }
    };
    const repair = {
      pose: repairPose,
      source: heroBoard ? `${out.product.model} · trial ${trials.indexOf(hero) + 1} · call ${acc.call}` : "Nearest clear pose",
      movedMm: round(heroBoard ? hero.displacementMm : Math.hypot(v.baselinePose.x - start.x, v.baselinePose.y - start.y), 3),
      exportSha: heroBoard ? hero.exportSha : v.repairedExport.sha256
    };
    boards.push({
      id: b.id,
      name: b.title,
      author: b.provenance.author,
      licence: b.provenance.licence,
      sourceUrl: `${b.provenance.repo}/blob/${b.provenance.commit}/${b.provenance.path}`,
      pending: false,
      copperLayers: c.copperLayers,
      footprints: c.footprints,
      segments: c.segments,
      vias: c.vias,
      innerCopper: c.copperLayers > 2
        ? { in1Segments: layers["In1.Cu"].segments, in2Segments: layers["In2.Cu"].segments, zones: layers["In1.Cu"].zones + layers["In2.Cu"].zones }
        : null,
      note: b.kind,
      part: { ref: b.editable.ref, description: `${b.editable.label} · ${b.editable.package}` },
      fault,
      repair,
      section: fitSection(cut.lids.find((l) => l.id === v.variant), cut, fault, repair),
      images: kept?.images ?? null
    });
  }

  const heroArtifact = artifacts.boards.find((b) => b.working.path === recording.board);
  const thermalBoards = artifacts.boards.map((b) => thermalBoard(ctx, b));
  const heroThermal = thermalBoards.find((t) => t.id === heroArtifact.id);
  out.thermal = {
    ...out.thermal,
    board: heroThermal.id,
    workload: "Warmed desktop JVM solver",
    source: heroThermal.csv,
    sourceUrl: heroThermal.csvUrl,
    grid: heroThermal.grid,
    cellMm: heroArtifact.thermal.cellMm,
    ...heroThermal.bench,
    cases: heroArtifact.thermal.cases.map((c, i) => ({
      id: c.id,
      label: c.label,
      amps: heroArtifact.thermal.steps[i],
      heatW: round(c.inputW, 3),
      peakRiseC: round(c.peakRiseC, 1),
      iterations: c.iterations,
      residual: c.relativeResidual,
      losses: c.losses.map((l) => ({ ref: l.ref, watts: round(l.watts, 3) }))
    })),
    assumptions: heroArtifact.thermal.assumptions,
    boards: thermalBoards.map(({ bench, ...t }) => ({ ...t, runs: bench.runsMs.length, p50Ms: bench.p50Ms, p95Ms: bench.p95Ms, maxMs: bench.maxMs, allConverged: bench.allConverged }))
  };

  const metrics = json(join(o.bench, "emulator/interactive-metrics.json"));
  const launch = json(join(o.bench, "emulator/cold-launch.json"));
  out.gateA = {
    ...out.gateA,
    coldLaunchMs: launch.runsMs,
    coldBudgetMs: launch.budgetMs,
    checksShownMs: launch.checksShownMs,
    longFrames: metrics.longFrames,
    maxFrameMs: metrics.maxFrameMs,
    runSeconds: metrics.runSeconds,
    nearestClear: json(join(o.bench, "emulator/nearest-clear.json")).boards,
    fpsMedian: metrics.fpsMedian,
    frames: metrics.frames,
    moveToPoseP95Ms: metrics.inputToTransformP95Ms,
    moveToEcsTickP95Ms: metrics.inputToNextFrameP95Ms,
    moveToEcsTickTargetMs: metrics.bars.inputToNextFrameP95.limitMs,
    moves: metrics.moveEvents,
    loadChangeP95Ms: metrics.thermalUpdateP95Ms,
    loadChanges: metrics.thermalEdits,
    pointerDrag: json(join(o.bench, "emulator/pointer-drag.json"))
  };

  out.install.apkReleaseUrl = `${out.product.repo}/releases/download/${out.product.tag}/${out.install.apkFile}`;
  if (o.apk) {
    out.install.apkSha256 = sha256(o.apk);
    out.install.apkBytes = statSync(o.apk).size;
  }
  out.aiLimits = recording.limits;
  out.trials = trials;
  out.boards = boards;
  out.drcFiles = rows;
  return out;
}

function main() {
  const { values } = parseArgs({ options: { apk: { type: "string" }, bench: { type: "string" }, drc: { type: "string" } } });
  const opts = Object.fromEntries(Object.entries(values).map(([k, v]) => [k, resolve(v)]));
  const results = build(json(RESULTS_PATH), opts);
  writeFileSync(RESULTS_PATH, JSON.stringify(results, null, 2) + "\n");
  const repairs = results.drcFiles.filter((r) => r.kind === "nearest-clear" || r.kind === "ai-repair");
  console.log(`${results.boards.length} boards, ${results.drcFiles.length} DRC rows, ${repairs.reduce((n, r) => n + r.newFindings, 0)} new findings across ${repairs.length} repairs`);
  console.log(`APK ${results.install.apkBytes} bytes, sha256 ${results.install.apkSha256}`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) main();
