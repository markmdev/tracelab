import { esc, fix, sgn } from "./format.js";

const INK = "#131412";
const PAPER = "#F8F6F0";
const RED = "#CF2E1B";
const GREEN = "#0A7748";
const SIZES = {
  wide: { w: 640, h: 400, left: 92, right: 14, top: 14, bottom: 38, text: 11.5, big: 30, flag: true },
  compact: { w: 350, h: 268, left: 50, right: 8, top: 8, bottom: 26, text: 10, big: 23, flag: false }
};

export function sectionFrame(board, size = "wide") {
  const g = SIZES[size];
  const s = board.section;
  const zTop = s.lid.undersideAboveBoardMm + s.lid.plateMm;
  const k = (g.h - g.top - g.bottom) / (zTop + s.boardThicknessMm);
  const lo = Math.min(s.part.clash.minMm, s.part.repaired.minMm, s.rib.minMm);
  const hi = Math.max(s.part.clash.maxMm, s.part.repaired.maxMm, s.rib.maxMm);
  const x0 = (lo + hi) / 2 - (g.w - g.left - g.right) / k / 2;
  const below = (s.part.clash.minMm + s.part.clash.maxMm) / 2 < (s.rib.minMm + s.rib.maxMm) / 2;
  return {
    ...g,
    k,
    below,
    zTop,
    X: (mm) => g.left + (mm - x0) * k,
    Y: (z) => g.top + (zTop - z) * k,
    x0,
    x1: x0 + (g.w - g.left - g.right) / k,
    travelPx: (s.part.repaired.minMm - s.part.clash.minMm) * k
  };
}

const n = (v) => v.toFixed(1);
const rect = (x, y, w, h, attrs = "") => `<rect x="${n(x)}" y="${n(y)}" width="${n(Math.max(w, 0))}" height="${n(Math.max(h, 0))}" ${attrs}/>`;
const line = (x1, y1, x2, y2, attrs = "") => `<path d="M${n(x1)} ${n(y1)}L${n(x2)} ${n(y2)}" ${attrs}/>`;
const step = (pxPerMm) => [1, 2, 5, 10].find((mm) => mm * pxPerMm >= 34) ?? 10;

function body(f, s) {
  const p = s.part;
  const x = f.X(p.clash.minMm);
  const w = (p.clash.maxMm - p.clash.minMm) * f.k;
  const y = f.Y(p.heightMm);
  const h = p.heightMm * f.k;
  const cap = rect(x, f.Y(p.heightMm + s.zStackMm), w, s.zStackMm * f.k, `fill="none" stroke="${INK}" stroke-width="1" stroke-dasharray="3 2.5" opacity=".7"`);
  if (p.shape === "cylinder") {
    const r = Math.min(w * 0.08, 5);
    const sleeve = Math.min(h * 0.1, 0.6 * f.k);
    return `${cap}<path d="M${n(x)} ${n(y + h)}V${n(y + r)}Q${n(x)} ${n(y)} ${n(x + r)} ${n(y)}H${n(x + w - r)}Q${n(x + w)} ${n(y)} ${n(x + w)} ${n(y + r)}V${n(y + h)}Z" fill="#1C1D1A"/>
      ${rect(x, y + sleeve, w, sleeve * 0.9, 'fill="#55564F"')}
      ${rect(x + w * 0.14, y + sleeve * 2.4, w * 0.07, h - sleeve * 3.2, `fill="${PAPER}" opacity=".13"`)}`;
  }
  const end = w * 0.2;
  return `${cap}${rect(x, y, w, h, 'fill="#1C1D1A"')}${rect(x, y, end, h, 'fill="#8C8D84"')}${rect(x + w - end, y, end, h, 'fill="#8C8D84"')}`;
}

function union(rects, f) {
  const xs = [...new Set(rects.flatMap((r) => [r.minMm, r.maxMm]))].sort((a, b) => a - b);
  const zs = [...new Set(rects.flatMap((r) => [r.zMinMm, r.zMaxMm]))].sort((a, b) => a - b);
  const on = (i, j) => i >= 0 && j >= 0 && i < xs.length - 1 && j < zs.length - 1 && rects.some((r) => r.minMm <= xs[i] && r.maxMm >= xs[i + 1] && r.zMinMm <= zs[j] && r.zMaxMm >= zs[j + 1]);
  const runs = (count, test, draw) => {
    let out = "";
    for (let k = 0, from = -1; k < count; k++) {
      if (test(k) && from < 0) from = k;
      if (!test(k) && from >= 0) {
        out += draw(from, k);
        from = -1;
      }
    }
    return out;
  };
  let fill = "";
  let edge = "";
  for (let j = 0; j < zs.length - 1; j++) fill += runs(xs.length, (i) => on(i, j), (a, b) => `M${n(f.X(xs[a]))} ${n(f.Y(zs[j + 1]))}H${n(f.X(xs[b]))}V${n(f.Y(zs[j]))}H${n(f.X(xs[a]))}Z`);
  for (let j = 0; j < zs.length; j++) edge += runs(xs.length, (i) => on(i, j - 1) !== on(i, j), (a, b) => `M${n(f.X(xs[a]))} ${n(f.Y(zs[j]))}H${n(f.X(xs[b]))}`);
  for (let i = 0; i < xs.length; i++) edge += runs(zs.length, (j) => on(i - 1, j) !== on(i, j), (a, b) => `M${n(f.X(xs[i]))} ${n(f.Y(zs[a]))}V${n(f.Y(zs[b]))}`);
  return { fill, edge };
}

function plateSpan(cut, f) {
  const spans = [];
  for (const r of cut.lid.filter((x) => x.kind === "LID_PLATE").sort((a, b) => a.minMm - b.minMm)) {
    const last = spans.at(-1);
    if (last && r.minMm <= last[1]) last[1] = Math.max(last[1], r.maxMm);
    else spans.push([r.minMm, r.maxMm]);
  }
  return spans.map(([a, b]) => [Math.max(a, f.x0), Math.min(b, f.x1)]).sort((a, b) => b[1] - b[0] - (a[1] - a[0]))[0];
}

function lidLabel(f, s, cut) {
  const plate = plateSpan(cut, f);
  return plate ? `<text x="${n(f.below ? f.X(plate[0]) + 10 : f.X(plate[1]) - 10)}" y="${n(f.Y(s.lid.undersideAboveBoardMm + s.lid.plateMm / 2) + 4)}" text-anchor="${f.below ? "start" : "end"}" class="sx-t sx-halo">modeled benchmark lid</text>` : "";
}

function enclosure(f, s, cut, uid, state, label) {
  const shell = (name, rects) => {
    const u = union(rects, f);
    return `<path class="sx-solid" data-shell="${name}" d="${u.fill}" fill="url(#${name === "lid" ? "h" : "b"}-${uid})"/><path d="${u.edge}" fill="none" stroke="${INK}" stroke-width="1.5" stroke-linecap="square"/>`;
  };
  const pcb = cut.board.map((b) => {
    const x = f.X(b.minMm);
    const x2 = f.X(b.maxMm);
    const copper = s.copper.map((c) => `<path class="sx-cu" data-layer="${esc(c.layer)}" d="M${n(x)} ${f.Y(-c.topBelowSurfaceMm - c.thicknessMm / 2).toFixed(2)}H${n(x2)}" stroke="#BF6C39" stroke-width="${Math.max(c.thicknessMm * f.k, 1).toFixed(2)}"/>`).join("");
    return `${rect(x, f.Y(0), x2 - x, s.boardThicknessMm * f.k, 'class="sx-pcb" fill="#3F6F5E"')}${copper}${line(x, f.Y(0), x, f.Y(-s.boardThicknessMm), `stroke="${INK}" stroke-width="1.25"`)}${line(x2, f.Y(0), x2, f.Y(-s.boardThicknessMm), `stroke="${INK}" stroke-width="1.25"`)}`;
  }).join("");
  const bossText = "mounting boss";
  const bosses = cut.lid.filter((r) => r.kind === "LID_BOSS" && r.minMm >= f.x0 && r.maxMm <= f.x1 && (r.maxMm - r.minMm) * f.k >= bossText.length * f.text * 0.62 + 10)
    .map((r) => `<text x="${n(f.X((r.minMm + r.maxMm) / 2))}" y="${n(f.Y(r.zMinMm + (r.zMaxMm - r.zMinMm) * 0.22))}" text-anchor="middle" class="sx-t sx-halo">${bossText}</text>`).join("");
  return `<g class="sx-cut"${state ? ` data-cut="${state}"` : ""}>${shell("base", cut.base)}${shell("lid", cut.lid)}${pcb}${bosses}${label}</g>`;
}

function rulers(f, s, board) {
  const left = f.left - 8;
  const base = f.h - f.bottom + 8;
  let out = line(left, f.Y(f.zTop), left, f.Y(0), `stroke="${INK}" stroke-width="1"`);
  for (let z = 0; z <= Math.floor(f.zTop); z++) {
    const major = z % 5 === 0;
    out += line(left - (major ? 6 : 3), f.Y(z), left, f.Y(z), `stroke="${INK}" stroke-width="1" opacity="${major ? 0.8 : 0.4}"`);
  }
  const levels = [
    [s.lid.undersideAboveBoardMm, "lid"],
    [s.part.heightMm, board.part.ref],
    [s.rib.bottomAboveBoardMm, "rib"],
    [0, "board"]
  ].sort((a, b) => b[0] - a[0]);
  let lastY = -99;
  for (const [z, name] of levels) {
    const y = Math.max(f.Y(z), lastY + f.text + 1);
    lastY = y;
    out += line(left, f.Y(z), f.left, f.Y(z), `stroke="${INK}" stroke-width="1" stroke-dasharray="1.5 2.5" opacity=".55"`);
    out += `<text x="${n(left - 9)}" y="${n(y + f.text * 0.34)}" text-anchor="end" class="sx-t">${f.flag ? `<tspan class="sx-n">${esc(name)} </tspan>` : ""}${fix(z)}</text>`;
  }
  out += line(f.left, base, f.w - f.right, base, `stroke="${INK}" stroke-width="1"`);
  const every = step(f.k);
  for (let mm = Math.ceil(f.x0); mm <= Math.floor(f.x1); mm++) {
    const major = mm % every === 0;
    out += line(f.X(mm), base, f.X(mm), base + (major ? 6 : 3), `stroke="${INK}" stroke-width="1" opacity="${major ? 0.8 : 0.4}"`);
    if (major && f.X(mm) > f.left + 46 && f.X(mm) < f.w - f.right - 10) out += `<text x="${n(f.X(mm))}" y="${n(base + 6 + f.text)}" text-anchor="middle" class="sx-t">${mm}</text>`;
  }
  out += `<text x="${n(f.left)}" y="${n(base + 6 + f.text)}" class="sx-t sx-n">${s.axis} mm</text>`;
  return out;
}

export function sectionSvg(board, size = "wide", uid = `${board.id}-${size}`) {
  const s = board.section;
  const f = sectionFrame(board, size);
  const fault = board.fault;
  const limit = fault.planGapMm.needs;
  const ref = board.part.ref;
  const plot = { x: f.left, y: f.top, w: f.w - f.left - f.right, h: f.h - f.top - f.bottom };
  const und = s.lid.undersideAboveBoardMm;
  const same = JSON.stringify({ ...s.cuts.clash, atMm: 0 }) === JSON.stringify({ ...s.cuts.repaired, atMm: 0 });
  const labels = [lidLabel(f, s, s.cuts.clash), lidLabel(f, s, s.cuts.repaired)];
  const oneLabel = labels[0] === labels[1];
  const cuts = same ? enclosure(f, s, s.cuts.clash, uid, null, "") : `${enclosure(f, s, s.cuts.clash, uid, "clash", oneLabel ? "" : labels[0])}${enclosure(f, s, s.cuts.repaired, uid, "repaired", oneLabel ? "" : labels[1])}`;
  const shadowLo = s.rib.minMm - limit;
  const shadowHi = s.rib.maxMm + limit;
  const shadow = `${rect(f.X(shadowLo), f.Y(s.rib.bottomAboveBoardMm), (shadowHi - shadowLo) * f.k, s.rib.bottomAboveBoardMm * f.k, 'fill="#9A5B00" opacity=".16"')}
    ${[shadowLo, shadowHi].map((mm) => line(f.X(mm), f.Y(s.rib.bottomAboveBoardMm), f.X(mm), f.Y(0), 'stroke="#9A5B00" stroke-width="1" stroke-dasharray="2.5 2.5"')).join("")}`;
  const c = s.part.clash;
  const r = s.part.repaired;
  const hitLo = Math.max(c.minMm, shadowLo);
  const hitHi = Math.min(c.maxMm, shadowHi);
  const worstTop = s.part.heightMm + s.zStackMm;
  const solidLo = Math.max(c.minMm, s.rib.minMm);
  const solidHi = Math.min(c.maxMm, s.rib.maxMm);
  const bite = `${rect(f.X(hitLo), f.Y(worstTop), (hitHi - hitLo) * f.k, (worstTop - s.rib.bottomAboveBoardMm) * f.k, `fill="url(#c-${uid})" stroke="${RED}" stroke-width="1.5"`)}
    ${solidHi > solidLo ? rect(f.X(solidLo), f.Y(s.part.heightMm), (solidHi - solidLo) * f.k, (s.part.heightMm - s.rib.bottomAboveBoardMm) * f.k, `fill="${RED}"`) : ""}`;
  const ghost = rect(f.X(c.minMm), f.Y(s.part.heightMm), (c.maxMm - c.minMm) * f.k, s.part.heightMm * f.k, `fill="${RED}" fill-opacity=".07" stroke="${RED}" stroke-width="1.25" stroke-dasharray="4 3"`);
  const edge = f.below ? r.maxMm : r.minMm;
  const ribEdge = f.below ? s.rib.minMm : s.rib.maxMm;
  const gy = f.Y(Math.min(s.rib.bottomAboveBoardMm, s.part.heightMm) / 2);
  const gapDim = `${[edge, ribEdge].map((mm) => line(f.X(mm), gy - 9, f.X(mm), gy + 9, `stroke="${GREEN}" stroke-width="1.5"`)).join("")}${line(f.X(edge), gy, f.X(ribEdge), gy, `stroke="${GREEN}" stroke-width="3"`)}`;
  const mid = f.X((r.minMm + r.maxMm) / 2);
  const closure = !f.flag ? "" : `${line(mid, f.Y(worstTop), mid, f.Y(und), `stroke="${GREEN}" stroke-width="1.5" stroke-dasharray="1 3" stroke-linecap="round"`)}${line(mid - 6, f.Y(und) + 1, mid + 6, f.Y(und) + 1, `stroke="${GREEN}" stroke-width="2"`)}
    <text x="${n(f.below ? mid - 7 : mid + 7)}" y="${n(f.Y(worstTop + (und - worstTop) * 0.2))}" text-anchor="${f.below ? "end" : "start"}" class="sx-t sx-g">${sgn(fault.closureMm.after)}</text>`;
  const outer = f.below ? Math.min(c.minMm, r.minMm) : Math.max(c.maxMm, r.maxMm);
  const subs = ["into the lid, worst case", `clear of the ${esc(fault.rib.split(" ").pop())}`];
  const room = (f.flag ? Math.max(...subs.map((t) => t.length)) * f.text * 0.62 : f.big * 4.6) + 6;
  const tx = f.below ? Math.max(f.X(outer) - 14, plot.x + room) : Math.min(f.X(outer) + 14, plot.x + plot.w - room);
  const anchor = f.below ? "end" : "start";
  const ty = Math.max(f.Y((und + worstTop) / 2) + f.big * 0.2, f.Y(und) + f.big + 4);
  const call = (cls, colour, value, sub) => `<g class="${cls}"><text x="${n(tx)}" y="${n(ty)}" text-anchor="${anchor}" class="sx-big" fill="${colour}">${value}<tspan class="sx-u"> mm</tspan></text>${f.flag ? `<text x="${n(tx)}" y="${n(ty + f.text + 6)}" text-anchor="${anchor}" class="sx-t sx-n">${sub}</text>` : ""}</g>`;
  const tip = f.below ? f.X(hitLo) : f.X(hitHi);
  const dir = f.below ? 1 : -1;
  const ly = ty - f.big * 0.34;
  const leader = `<path d="M${n(tx + dir * 9)} ${n(ly)}H${n(tip - dir * 16)}L${n(tip - dir * 2)} ${n(f.Y(worstTop) - 2)}" fill="none" stroke="${RED}" stroke-width="1.25"/><circle cx="${n(tip - dir * 2)}" cy="${n(f.Y(worstTop) - 2)}" r="2.6" fill="${RED}"/>`;
  const px = f.X((c.minMm + c.maxMm) / 2);
  const tag = (c.maxMm - c.minMm) * f.k > 30 && s.part.heightMm * f.k > 34
    ? `<text x="${n(px)}" y="${n(f.Y(s.part.heightMm * 0.3))}" text-anchor="middle" class="sx-ref" fill="${PAPER}">${esc(ref)}</text>`
    : `<text x="${n(f.below ? f.X(c.minMm) - 6 : f.X(c.maxMm) + 6)}" y="${n(f.Y(s.part.heightMm / 2) + 4)}" text-anchor="${f.below ? "end" : "start"}" class="sx-ref" fill="${INK}">${esc(ref)}</text>`;
  return `<svg class="sx" data-size="${size}" viewBox="0 0 ${f.w} ${f.h}" style="--travel:${n(f.travelPx)}px" role="img" aria-label="Section through ${esc(ref)} across the ${esc(fault.rib)}, to scale. As designed the lid closes ${fix(Math.abs(fault.closureMm.before))} mm into ${esc(ref)} in the worst case. After the repair ${esc(ref)} sits ${fix(fault.planGapMm.after)} mm clear of the rib and ${fix(fault.closureMm.after)} mm under the lid.">
    <defs>
      <pattern id="h-${uid}" width="7" height="7" patternUnits="userSpaceOnUse" patternTransform="rotate(45)"><rect width="7" height="7" fill="#E3DED2"/><path d="M0 0V7" stroke="${INK}" stroke-width="1.1" opacity=".5"/></pattern>
      <pattern id="b-${uid}" width="7" height="7" patternUnits="userSpaceOnUse" patternTransform="rotate(-45)"><rect width="7" height="7" fill="#E3DED2"/><path d="M0 0V7" stroke="${INK}" stroke-width="1.1" opacity=".5"/></pattern>
      <pattern id="c-${uid}" width="5" height="5" patternUnits="userSpaceOnUse" patternTransform="rotate(-45)"><rect width="5" height="5" fill="${RED}" opacity=".2"/><path d="M0 0V5" stroke="${RED}" stroke-width="1.6"/></pattern>
      <clipPath id="p-${uid}">${rect(plot.x, plot.y, plot.w, plot.h)}</clipPath>
    </defs>
    ${rulers(f, s, board)}
    <g clip-path="url(#p-${uid})">
      ${cuts}${oneLabel ? labels[0] : ""}${shadow}
      <g class="sx-or">${ghost}</g>
      <g class="sx-part">${body(f, s)}${tag}</g>
      <g class="sx-oc">${bite}</g>
      <g class="sx-or sx-late">${gapDim}${closure}</g>
    </g>
    <g class="sx-oc">${leader}</g>
    ${call("sx-oc", RED, sgn(fault.closureMm.before), subs[0])}
    ${call("sx-or sx-late", GREEN, sgn(fault.planGapMm.after), subs[1])}
  </svg>`;
}
