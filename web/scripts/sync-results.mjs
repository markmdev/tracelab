import { readFileSync, writeFileSync, existsSync, readdirSync } from "node:fs";
import { join, dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const [artifactsPath, drcDir = resolve(here, "../../kicad-drc")] = process.argv.slice(2);
if (!artifactsPath) throw new Error("usage: sync-results.mjs <artifacts.json> [kicad-drc dir]");

const resultsPath = resolve(here, "../public/data/results.json");
const results = JSON.parse(readFileSync(resultsPath, "utf8"));
const artifacts = JSON.parse(readFileSync(artifactsPath, "utf8"));
const json = (p) => JSON.parse(readFileSync(p, "utf8"));
const round = (v, d = 2) => Number(v.toFixed(d));
const pose = (p) => `${p.x.toFixed(2)}, ${p.y.toFixed(2)}`;
const loopMm = (checks) => {
  const m = checks.find((c) => c.id === "LOOP").measured.match(/routed ([0-9.]+) mm/);
  return Number(m[1]);
};

function counts(drc) {
  const byType = {};
  for (const v of drc.violations) byType[v.type] = (byType[v.type] ?? 0) + 1;
  return { byType, unconnected: drc.unconnected_items.length };
}

function drcRow(board, stem, caseId, meta) {
  const dir = join(drcDir, board, caseId);
  const shas = readFileSync(join(dir, "sha256.txt"), "utf8").trim().split("\n").map((l) => l.split(/\s+/)[0]);
  const diffPath = join(dir, "diff-vs-baseline.json");
  const diff = existsSync(diffPath) ? json(diffPath) : null;
  const newTypes = diff ? diff.new_findings.map((f) => f.type) : [];
  const items = diff ? [...diff.new_findings, ...diff.new_unconnected].map((f) => f.items.map((i) => i[0])) : [];
  return {
    board,
    id: caseId,
    label: meta.label,
    file: `${meta.folder ?? caseId}/${stem}.kicad_pcb`,
    kind: meta.kind,
    source: meta.source,
    pose: meta.pose,
    loopMm: meta.loopMm ?? null,
    exportSha: shas[0],
    refilledSha: shas[1],
    asExported: counts(json(join(dir, "as-exported-drc.json"))),
    refilled: counts(json(join(dir, "refilled-drc.json"))),
    newFindings: diff ? diff.new_findings.reduce((n, f) => n + f.count, 0) : null,
    newUnconnected: diff ? diff.new_unconnected.reduce((n, f) => n + f.count, 0) : null,
    newTypes,
    items,
    exit: Number(readFileSync(join(dir, "refilled-drc.exit"), "utf8").trim()),
    note: meta.note ?? null,
  };
}

const previous = new Map(results.drcFiles.map((r) => [`${r.board}/${r.id}`, r]));
const rows = [];
const boards = [];

for (const b of artifacts.boards) {
  const stem = b.working.path.split("/").pop().replace(/\.kicad_pcb$/, "");
  const fromCosmetic = b.working.path.includes("/derived/cosmetic/");
  const start = b.variants[0].startPose;
  rows.push(drcRow(b.id, stem, "baseline", {
    label: fromCosmetic ? "Baseline · cosmetic derivative" : "Baseline · upstream file",
    folder: fromCosmetic ? "cosmetic" : "upstream",
    kind: "baseline",
    source: "As designed",
    pose: pose(start),
  }));
  for (const v of b.variants) {
    const lid = `Lid ${v.variant}`;
    rows.push(drcRow(b.id, stem, `repaired-lid-${v.variant.toLowerCase()}`, {
      label: `Repaired · ${lid}`,
      kind: "nearest-clear",
      source: "Nearest clear pose",
      pose: pose(v.baselinePose),
      loopMm: loopMm(v.checks),
    }));
  }
  for (const id of readdirSync(join(drcDir, b.id)).filter((d) => d.startsWith("live-trial-")).sort()) {
    const kept = previous.get(`${b.id}/${id}`);
    rows.push(drcRow(b.id, stem, id, { label: kept.label, kind: "ai-repair", source: kept.source, pose: kept.pose, loopMm: kept.loopMm }));
  }
  for (const v of b.variants) {
    const lid = `Lid ${v.variant}`;
    rows.push(drcRow(b.id, stem, `negative-control-lid-${v.variant.toLowerCase()}`, {
      label: `Negative control · ${lid}`,
      kind: "negative-control",
      source: `Repaired export with the new copper to ${v.negativeControl.droppedPad} left out`,
      pose: pose(v.baselinePose),
    }));
  }

  const kept = results.boards.find((x) => x.id === b.id);
  if (kept && !kept.pending && kept.repair?.source.startsWith("Claude")) {
    boards.push(kept);
    continue;
  }
  const v = b.variants[0];
  const c = b.working.counts;
  const layers = Object.fromEntries(b.working.layers.map((l) => [l.layer, l]));
  const moved = Math.hypot(v.baselinePose.x - start.x, v.baselinePose.y - start.y);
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
    fault: {
      lid: `Lid ${v.variant}`,
      rib: v.label.replace(/^Lid [A-Z] · /, ""),
      closureMm: { before: v.planted.worstCaseMarginMm, after: v.repairedFit.worstCaseMarginMm, needs: 0.3 },
      planGapMm: { before: round(v.planted.planGapMm), after: round(v.repairedFit.planGapMm), needs: 0.45 },
    },
    repair: {
      pose: { x: v.baselinePose.x, y: v.baselinePose.y, rot: v.baselinePose.rotation },
      source: "Nearest clear pose",
      movedMm: round(moved, 3),
      exportSha: v.repairedExport.sha256,
    },
    images: kept?.images ?? null,
  });
}

results.boards = boards;
results.drcFiles = rows;
writeFileSync(resultsPath, JSON.stringify(results, null, 2) + "\n");
console.log(`${boards.length} boards, ${rows.length} DRC rows`);
