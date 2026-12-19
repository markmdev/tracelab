const ESC = { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" };
export const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ESC[c]);
export const fix = (n, d = 2) => (Math.round(Math.abs(n) * 10 ** d + 1e-7) / 10 ** d).toFixed(d);
export const sgn = (n, d = 2) => (n < 0 ? "−" : "+") + fix(n, d);
