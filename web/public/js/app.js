import { esc, renderPage, renderTrial } from "./view.js";

const root = document.getElementById("app");
const asset = (p) => new URL(`../${p}`, import.meta.url).href;

async function load() {
  const res = await fetch(new URL("../data/results.json", import.meta.url));
  if (!res.ok) throw new Error(`The results data answered ${res.status} ${res.statusText}.`);
  return res.json();
}

function showError(err) {
  console.error(err);
  root.setAttribute("aria-busy", "false");
  root.innerHTML = `<div class="err" role="alert"><div class="eyebrow">Results unavailable</div><h1>Couldn’t load the results.</h1><p>${esc(err.message)}</p><button type="button" class="btn" id="retry">Try again</button></div>`;
  document.getElementById("retry").addEventListener("click", () => location.reload());
}

function pickBoard(j) {
  document.querySelectorAll(".pane, .bd").forEach((p) => p.toggleAttribute("hidden", p.dataset.board !== j));
  document.querySelectorAll(".pick [data-board]").forEach((x) => x.setAttribute("aria-pressed", String(x.dataset.board === j)));
}

function wireStage() {
  const stage = document.getElementById("fit");
  const stated = document.querySelectorAll("[data-state]");
  const flips = [...stage.querySelectorAll("[data-f]")];
  const shots = { clash: stage.querySelectorAll(".cap img.a"), repaired: stage.querySelectorAll(".cap img.b") };
  const flip = (state) => {
    stated.forEach((el) => (el.dataset.state = state));
    flips.forEach((x) => x.setAttribute("aria-pressed", String(x.dataset.f === state)));
    for (const [name, imgs] of Object.entries(shots)) imgs.forEach((img) => (name === state ? img.removeAttribute("aria-hidden") : img.setAttribute("aria-hidden", "true")));
  };
  flips.forEach((b) => b.addEventListener("click", () => flip(b.dataset.f)));
  stage.querySelectorAll(".pick [data-board]").forEach((b) => b.addEventListener("click", () => pickBoard(b.dataset.board)));
  flip(stage.dataset.state);
}

const openPanel = () => document.querySelector("dialog[open]");
const setHash = (hash) => history.replaceState(null, "", `${location.pathname}${location.search}${hash}`);
let hashBefore = null;

function showPanel(panel) {
  const other = openPanel();
  if (other === panel) return;
  other?.close();
  panel.showModal();
}

function settle(panel) {
  if (openPanel() || document.getElementById(location.hash.slice(1))?.closest("dialog") !== panel) return;
  setHash(hashBefore ?? "");
  hashBefore = null;
}

function shut(panel) {
  if (!panel) return;
  panel.close();
  settle(panel);
}

function reveal(id, behavior = "auto") {
  const el = id ? document.getElementById(id) : null;
  const panel = el?.closest("dialog");
  if (panel) return showPanel(panel);
  shut(openPanel());
  if (!el) return;
  const pane = el.closest(".pane");
  if (pane) pickBoard(pane.dataset.board);
  for (let fold = el.closest("details"); fold; fold = fold.parentElement.closest("details")) fold.open = true;
  if (el.matches("section")) el.querySelectorAll("details.fold").forEach((fold) => { fold.open = true; });
  el.scrollIntoView({ behavior });
}

function wirePanels() {
  document.querySelectorAll("[data-open]").forEach((b) => b.addEventListener("click", () => {
    const panel = document.getElementById(b.dataset.open);
    if (!openPanel()) hashBefore = location.hash;
    showPanel(panel);
    setHash(`#${panel.id}`);
  }));
  document.querySelectorAll("dialog").forEach((panel) => {
    panel.querySelector("[data-close]").addEventListener("click", () => shut(panel));
    panel.addEventListener("click", (e) => {
      const r = panel.getBoundingClientRect();
      const backdrop = e.target === panel && (e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom);
      if (backdrop || e.target.closest('a[href^="#"]')) shut(panel);
    });
    panel.addEventListener("close", () => settle(panel));
  });
  addEventListener("hashchange", () => {
    hashBefore = null;
    reveal(location.hash.slice(1));
  });
  document.addEventListener("click", (e) => {
    const link = e.target.closest('a[href^="#"]');
    if (link && link.getAttribute("href") === location.hash) reveal(location.hash.slice(1));
  });
}

function wireCopy() {
  const btn = document.getElementById("copy");
  const msg = document.getElementById("copyMsg");
  const code = document.getElementById("cmd");
  let reset;
  const write = (text) => (navigator.clipboard?.writeText ? navigator.clipboard.writeText(text) : Promise.reject(new Error("no clipboard")));
  btn.addEventListener("click", () => {
    clearTimeout(reset);
    write(code.textContent).then(() => {
      btn.textContent = "Copied";
      msg.textContent = "";
      reset = setTimeout(() => { btn.textContent = "Copy"; }, 1600);
    }, () => {
      getSelection().selectAllChildren(code);
      msg.textContent = "Couldn’t copy automatically. The commands are selected, so use Copy from your keyboard or the Edit menu.";
    });
  });
}

function wireTabs(d) {
  const tabs = [...document.querySelectorAll('[role="tab"]')];
  const panel = document.getElementById("trial");
  const select = (j, focus) => {
    tabs.forEach((t, k) => {
      t.setAttribute("aria-selected", String(k === j));
      t.tabIndex = k === j ? 0 : -1;
    });
    panel.setAttribute("aria-labelledby", tabs[j].id);
    panel.innerHTML = renderTrial(d, j);
    if (focus) tabs[j].focus();
  };
  tabs.forEach((t, j) => {
    t.addEventListener("click", () => select(j, false));
    t.addEventListener("keydown", (e) => {
      const step = { ArrowRight: 1, ArrowLeft: -1 }[e.key];
      if (e.key === "Home") { e.preventDefault(); select(0, true); }
      else if (e.key === "End") { e.preventDefault(); select(tabs.length - 1, true); }
      else if (step) { e.preventDefault(); select((j + step + tabs.length) % tabs.length, true); }
    });
  });
}

function wireChart(d) {
  const svg = document.getElementById("runs");
  const out = document.getElementById("hov");
  const { runsMs, iterations } = d.thermal;
  const bars = [...svg.querySelectorAll(".bar")];
  let cur = -1;
  if (matchMedia("(pointer: coarse)").matches) out.textContent = "Tap a bar for its run";
  const show = (i) => {
    cur = i;
    bars.forEach((b, k) => b.classList.toggle("hot", k === i));
    out.textContent = `Run ${i + 1} · ${runsMs[i].toFixed(2)} ms · ${iterations[i]} iterations`;
  };
  const point = (e) => {
    const r = svg.getBoundingClientRect();
    const i = Math.min(bars.length - 1, Math.max(0, Math.floor(((e.clientX - r.left) / r.width) * bars.length)));
    if (i !== cur) show(i);
  };
  svg.addEventListener("pointermove", point);
  svg.addEventListener("pointerdown", point);
  svg.addEventListener("focus", () => show(cur < 0 ? 0 : cur));
  svg.addEventListener("keydown", (e) => {
    const step = { ArrowRight: 1, ArrowLeft: -1 }[e.key];
    if (e.key === "Home") { e.preventDefault(); show(0); }
    else if (e.key === "End") { e.preventDefault(); show(bars.length - 1); }
    else if (step) { e.preventDefault(); show((Math.max(cur, 0) + step + bars.length) % bars.length); }
  });
}

load().then((d) => {
  root.innerHTML = renderPage(d, asset);
  root.setAttribute("aria-busy", "false");
  wireStage();
  wirePanels();
  wireCopy();
  wireTabs(d);
  wireChart(d);
  reveal(location.hash.slice(1), "instant");
}).catch(showError);
