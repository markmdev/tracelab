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

function wireShot() {
  const shot = document.getElementById("shot");
  const imgs = { clash: shot.querySelector("img.a"), repaired: shot.querySelector("img.b") };
  shot.querySelectorAll("[data-f]").forEach((b) => b.addEventListener("click", () => {
    shot.dataset.state = b.dataset.f;
    shot.querySelectorAll("[data-f]").forEach((x) => x.setAttribute("aria-pressed", String(x === b)));
    for (const [state, img] of Object.entries(imgs)) {
      if (state === b.dataset.f) img.removeAttribute("aria-hidden");
      else img.setAttribute("aria-hidden", "true");
    }
  }));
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

function wireNav() {
  const nav = document.querySelector(".rhead nav");
  const mark = () => nav.toggleAttribute("data-end", nav.scrollLeft + nav.clientWidth >= nav.scrollWidth - 2);
  nav.addEventListener("scroll", mark, { passive: true });
  addEventListener("resize", mark);
  mark();
}

load().then((d) => {
  root.innerHTML = renderPage(d, asset);
  root.setAttribute("aria-busy", "false");
  wireNav();
  wireShot();
  wireCopy();
  wireTabs(d);
  wireChart(d);
  if (location.hash) document.getElementById(location.hash.slice(1))?.scrollIntoView();
}).catch(showError);
