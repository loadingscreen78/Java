// Cellar — the front end. Plain JavaScript, no framework, no build step.
// The server owns the truth; this file draws it and sends edits back.
'use strict';

const ROW_H = 28;
const HEAD_H = 28;
const GUTTER = 52;
const MIN_COL_W = 44;
const COL_W = 104;
const WIDE = { 0: 148, 8: 128 };
const WAVE_STEP_MS = 85;
const PALETTE = 6;
const ARROWS = { ArrowUp: [0, -1], ArrowDown: [0, 1], ArrowLeft: [-1, 0], ArrowRight: [1, 0] };
const KIND_LABEL = { formula: 'Formula', number: 'Number', text: 'Text', boolean: 'Boolean', error: 'Error', empty: 'Empty' };
const SVGNS = 'http://www.w3.org/2000/svg';

const $ = (sel) => document.querySelector(sel);
const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)');

const el = {
  grid: $('#grid'), scroller: $('#scroller'), traces: $('#traces'), traceDefs: $('#trace-defs'),
  traceLayer: $('#trace-layer'), refboxes: $('#refboxes'), range: $('#range'), active: $('#active'),
  marquee: $('#marquee'), editor: $('#editor'), fx: $('#fx'), mirror: $('#mirror'), namebox: $('#namebox'),
  panelCell: $('#panel-cell'), fnList: $('#fn-list'), fnSearch: $('#fn-search'), doc: $('#doc-name'),
  statSheet: $('#stat-sheet'), statRecalc: $('#stat-recalc'), statSel: $('#stat-selection'),
  live: $('#live'), liveLabel: $('#live-label'), assist: $('#assist'), toast: $('#toast'),
  undo: $('#btn-undo'), redo: $('#btn-redo'), trace: $('#btn-trace'), formulas: $('#btn-formulas'),
  reset: $('#btn-reset'), theme: $('#btn-theme'),
};

const state = {
  cols: 26,
  rows: 100,
  cells: new Map(),          // "B4" -> { ref, raw, kind, display, value?, error?, refs?, depth }
  readers: new Map(),        // "B4" -> Set of refs whose formulas read B4
  anchor: { c: 0, r: 0 },    // the active cell
  focus: { c: 0, r: 0 },     // the far corner of the selection
  editing: null,             // { ref, c, r, where: 'cell'|'bar', mode: 'enter'|'edit', original }
  point: null,               // { start, end } of the reference last inserted by clicking
  widths: [],
  colX: [],
  showFormulas: false,
  trace: true,
  canUndo: false,
  canRedo: false,
  version: 0,
  clients: 1,
  live: false,
  clipboard: null,
  functions: [],
  assist: null,              // { items, index, start, end } while suggestions are open
  lastWave: new Map(),       // ref -> depth from the latest recalculation
  lastLevels: 0,
  traceKey: '',
  clientId: (crypto.randomUUID && crypto.randomUUID()) || String(Math.random()).slice(2),
};

let cellEls = [];
let colHeads = [];
let rowHeads = [];
let drag = null;

// ---- addresses ----------------------------------------------------------------------------------

function colName(c) {
  let s = '';
  for (let n = c + 1; n > 0; n = Math.floor((n - 1) / 26)) s = String.fromCharCode(65 + ((n - 1) % 26)) + s;
  return s;
}
const refOf = (c, r) => colName(c) + (r + 1);

function parseRef(text) {
  const m = /^\$?([A-Za-z]{1,3})\$?(\d{1,7})$/.exec(text);
  if (!m || +m[2] < 1) return null;
  let c = 0;
  for (const ch of m[1].toUpperCase()) c = c * 26 + (ch.charCodeAt(0) - 64);
  return { c: c - 1, r: +m[2] - 1 };
}

function parseRange(text) {
  const [a, b] = text.split(':');
  const p = parseRef(a);
  const q = b === undefined ? p : parseRef(b);
  if (!p || !q) return null;
  return { c0: Math.min(p.c, q.c), r0: Math.min(p.r, q.r), c1: Math.max(p.c, q.c), r1: Math.max(p.r, q.r) };
}

const inSheet = (g) => g.c1 < state.cols && g.r1 < state.rows;
const rangeText = (a, b) => {
  const g = { c0: Math.min(a.c, b.c), r0: Math.min(a.r, b.r), c1: Math.max(a.c, b.c), r1: Math.max(a.r, b.r) };
  return g.c0 === g.c1 && g.r0 === g.r1 ? refOf(g.c0, g.r0) : `${refOf(g.c0, g.r0)}:${refOf(g.c1, g.r1)}`;
};
const clamp = (v, lo, hi) => Math.max(lo, Math.min(hi, v));
const rawOf = ({ c, r }) => state.cells.get(refOf(c, r))?.raw ?? '';
const byAddress = (a, b) => { const p = parseRef(a), q = parseRef(b); return p.r - q.r || p.c - q.c; };
const esc = (s) => String(s).replace(/[&<>"']/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[ch]));

// ---- numbers ------------------------------------------------------------------------------------

const formats = new Map();
function numberFormat(digits) {
  if (!formats.has(digits)) formats.set(digits, new Intl.NumberFormat('en-US', { maximumFractionDigits: digits }));
  return formats.get(digits);
}

function fmtNumber(v, maxChars = 16) {
  const abs = Math.abs(v);
  if (abs !== 0 && (abs >= 1e15 || abs < 1e-6)) return v.toExponential(3).replace(/\.?0+e/, 'e');
  for (let digits = 10; digits >= 0; digits--) {
    const s = numberFormat(digits).format(v);
    if (s.length <= maxChars) return s;
  }
  return v.toExponential(2);
}

function fmtMicros(us) {
  if (us < 10) return `${us.toFixed(1)} µs`;
  if (us < 1000) return `${Math.round(us)} µs`;
  return `${(us / 1000).toFixed(us < 10000 ? 1 : 0)} ms`;
}

// ---- formula tokens -----------------------------------------------------------------------------

const TOKEN_RE = /("(?:[^"]|"")*"?)|(\$?[A-Za-z]{1,3}\$?\d{1,7}(?::\$?[A-Za-z]{1,3}\$?\d{1,7})?)(?![\w.$(])|([A-Za-z_][\w.]*)(?=\s*\()|([A-Za-z_$][\w.$]*)|(\d+\.?\d*(?:[eE][+-]?\d+)?|\.\d+)|(#(?:DIV\/0!|VALUE!|REF!|NAME\?|NUM!|N\/A|CYCLE!|ERROR!))|(\s+)|([\s\S])/gy;
const TOKEN_TYPES = [null, 'str', 'ref', 'fn', 'ident', 'num', 'err', 'ws', 'op'];

function tokenize(text) {
  const out = [];
  TOKEN_RE.lastIndex = 0;
  let m;
  while (TOKEN_RE.lastIndex < text.length && (m = TOKEN_RE.exec(text))) {
    const type = TOKEN_TYPES[m.findIndex((g, i) => i > 0 && g !== undefined)];
    out.push({ type, text: m[0], start: m.index, end: m.index + m[0].length });
  }
  return out;
}

const refKey = (text) => text.replace(/\$/g, '').toUpperCase();

/** Each distinct reference in a formula, coloured in order of first appearance, like the bar shows them. */
function refsIn(raw) {
  if (!raw || raw[0] !== '=') return [];
  const seen = new Map();
  const out = [];
  for (const t of tokenize(raw.slice(1))) {
    if (t.type !== 'ref') continue;
    const key = refKey(t.text);
    if (seen.has(key)) continue;
    seen.set(key, (seen.size % PALETTE) + 1);
    const range = parseRange(key);
    if (range) out.push({ key, range, color: seen.get(key) });
  }
  return out;
}

function highlight(raw) {
  if (!raw.startsWith('=')) return esc(raw);
  const colors = new Map();
  let html = '<span class="t-op">=</span>';
  for (const t of tokenize(raw.slice(1))) {
    if (t.type === 'ref') {
      const key = refKey(t.text);
      if (!colors.has(key)) colors.set(key, (colors.size % PALETTE) + 1);
      html += `<span class="t-ref r${colors.get(key)}">${esc(t.text)}</span>`;
    } else {
      html += t.type === 'ws' ? esc(t.text) : `<span class="t-${t.type}">${esc(t.text)}</span>`;
    }
  }
  return html;
}

// ---- server -------------------------------------------------------------------------------------

async function api(method, path, body) {
  try {
    const res = await fetch(path, {
      method,
      headers: { 'Content-Type': 'application/json', 'X-Cellar-Client': state.clientId },
      body: method === 'GET' ? undefined : JSON.stringify(body ?? {}),
    });
    const data = await res.json();
    if (!res.ok) {
      toast(data.error || `Request failed (${res.status})`);
      return null;
    }
    return data;
  } catch {
    toast('Cannot reach the Cellar server');
    return null;
  }
}

async function sendEdits(edits) {
  if (!edits.length) return;
  const res = await api('POST', '/api/cells', { edits });
  if (res) applyRecalc(res);
}

function connect() {
  const events = new EventSource('/api/events');
  events.addEventListener('hello', async (e) => {
    const { version } = JSON.parse(e.data);
    setLive(true);
    if (version !== state.version) await reload();
  });
  events.addEventListener('change', (e) => {
    const data = JSON.parse(e.data);
    if (data.origin !== state.clientId) applyRecalc(data);
  });
  events.addEventListener('presence', (e) => {
    state.clients = JSON.parse(e.data).clients;
    renderLive();
  });
  events.onerror = () => setLive(false);
}

function setLive(on) {
  state.live = on;
  renderLive();
}

function renderLive() {
  el.live.dataset.state = state.live ? 'on' : 'off';
  el.liveLabel.textContent = !state.live ? 'Reconnecting' : state.clients > 1 ? `Live · ${state.clients} tabs` : 'Live';
}

// ---- building the grid --------------------------------------------------------------------------

function buildGrid() {
  const frag = document.createDocumentFragment();
  const corner = document.createElement('div');
  corner.className = 'head corner';
  corner.title = 'Select all';
  frag.append(corner);

  colHeads = [];
  for (let c = 0; c < state.cols; c++) {
    const h = document.createElement('div');
    h.className = 'head colhead';
    h.dataset.col = c;
    h.textContent = colName(c);
    const grip = document.createElement('span');
    grip.className = 'resize';
    grip.dataset.col = c;
    h.append(grip);
    colHeads.push(h);
    frag.append(h);
  }

  cellEls = new Array(state.cols * state.rows);
  rowHeads = [];
  for (let r = 0; r < state.rows; r++) {
    const h = document.createElement('div');
    h.className = 'head rowhead';
    h.dataset.row = r;
    h.textContent = r + 1;
    rowHeads.push(h);
    frag.append(h);
    for (let c = 0; c < state.cols; c++) {
      const cell = document.createElement('div');
      cell.className = 'cell';
      cell.setAttribute('role', 'gridcell');
      cell.append(document.createElement('span'));
      cell.firstChild.className = 'v';
      cellEls[r * state.cols + c] = cell;
      frag.append(cell);
    }
  }
  el.grid.append(frag);
  defineArrowHeads();
}

function loadWidths() {
  let saved = [];
  try { saved = JSON.parse(localStorage.getItem('cellar.widths') || '[]'); } catch { /* ignore */ }
  return Array.from({ length: state.cols }, (_, c) => saved[c] || WIDE[c] || COL_W);
}

function saveWidths() {
  try { localStorage.setItem('cellar.widths', JSON.stringify(state.widths)); } catch { /* ignore */ }
}

function layoutColumns() {
  state.colX = [GUTTER];
  for (let c = 0; c < state.cols; c++) state.colX.push(state.colX[c] + state.widths[c]);
  el.grid.style.gridTemplateColumns = `${GUTTER}px ${state.widths.map((w) => `${w}px`).join(' ')}`;
  const width = state.colX[state.cols];
  const height = HEAD_H + state.rows * ROW_H;
  el.traces.setAttribute('width', width);
  el.traces.setAttribute('height', height);
  el.traces.setAttribute('viewBox', `0 0 ${width} ${height}`);
}

function box(c0, r0, c1 = c0, r1 = r0) {
  return { x: state.colX[c0], y: HEAD_H + r0 * ROW_H, w: state.colX[c1 + 1] - state.colX[c0], h: (r1 - r0 + 1) * ROW_H };
}

function place(node, rect, grow = 0) {
  node.style.transform = `translate(${rect.x - grow}px, ${rect.y - grow}px)`;
  node.style.width = `${rect.w + grow}px`;
  node.style.height = `${rect.h + grow}px`;
}

function cellAt(clientX, clientY) {
  const rect = el.grid.getBoundingClientRect();
  const x = clientX - rect.left;
  const y = clientY - rect.top;
  let c = 0;
  while (c < state.cols - 1 && state.colX[c + 1] <= x) c++;
  return { c, r: clamp(Math.floor((y - HEAD_H) / ROW_H), 0, state.rows - 1) };
}

// ---- drawing cells ------------------------------------------------------------------------------

function shown(cell, width) {
  if (state.showFormulas && cell.raw.startsWith('=')) return { text: cell.raw, cls: 'formula' };
  switch (cell.kind) {
    case 'number': return { text: fmtNumber(cell.value, Math.max(4, Math.floor((width - 16) / 7.6))), cls: 'num' };
    case 'boolean': return { text: cell.display, cls: 'bool' };
    case 'error': return { text: cell.display, cls: 'err' };
    default: return { text: cell.display, cls: 'text' };
  }
}

function renderCell(c, r) {
  const node = cellEls[r * state.cols + c];
  const span = node.firstChild;
  const cell = state.cells.get(refOf(c, r));
  span.style.width = '';
  if (!cell) {
    node.className = 'cell';
    span.textContent = '';
    node.removeAttribute('title');
    return;
  }
  const { text, cls } = shown(cell, state.widths[c]);
  node.className = `cell ${cls}`;
  span.textContent = text;
  if (cell.kind === 'error') node.title = `${cell.display}  ${cell.error}`;
  else node.removeAttribute('title');
}

const measure = document.createElement('canvas').getContext('2d');
function textWidth(text, font) {
  measure.font = font;
  return measure.measureText(text).width;
}

/** Long text runs over empty neighbours to its right, the way a printed ledger would. */
function spillRow(r) {
  for (let c = 0; c < state.cols; c++) {
    const node = cellEls[r * state.cols + c];
    if (!node.classList.contains('text') && !node.classList.contains('spill')) continue;
    node.classList.remove('spill');
    node.firstChild.style.width = '';
    if (!node.classList.contains('text')) continue;
    const need = textWidth(node.firstChild.textContent, '13px "IBM Plex Sans", system-ui, sans-serif') + 17;
    let room = state.widths[c];
    let k = c + 1;
    while (room < need && k < state.cols && !state.cells.has(refOf(k, r))) room += state.widths[k++];
    if (k > c + 1) {
      node.classList.add('spill');
      node.firstChild.style.width = `${Math.min(room, need) - 16}px`;
    }
  }
}

function renderAll() {
  for (const ref of state.cells.keys()) {
    const p = parseRef(ref);
    renderCell(p.c, p.r);
  }
  spillAll();
}

function spillAll() {
  const rows = new Set([...state.cells.keys()].map((ref) => parseRef(ref).r));
  rows.forEach(spillRow);
}

function rebuildReaders() {
  state.readers = new Map();
  for (const cell of state.cells.values()) {
    for (const ref of cell.refs || []) {
      const g = parseRange(ref);
      if (!g || !inSheet(g)) continue;
      for (let r = g.r0; r <= g.r1; r++) {
        for (let c = g.c0; c <= g.c1; c++) {
          const key = refOf(c, r);
          if (!state.readers.has(key)) state.readers.set(key, new Set());
          state.readers.get(key).add(cell.ref);
        }
      }
    }
  }
}

function ingest(data) {
  state.version = data.version;
  state.canUndo = data.canUndo;
  state.canRedo = data.canRedo;
  state.clients = data.clients || 1;
  el.doc.textContent = data.file;
  const before = [...state.cells.keys()];
  state.cells = new Map(data.cells.map((cell) => [cell.ref, cell]));
  for (const ref of before) {
    if (!state.cells.has(ref)) {
      const p = parseRef(ref);
      renderCell(p.c, p.r);
    }
  }
  rebuildReaders();
  renderAll();
  renderUndo();
  renderSheetStats();
  renderLive();
  renderSelection({ scroll: false });
}

async function reload() {
  const data = await api('GET', '/api/sheet');
  if (data) ingest(data);
}

function applyRecalc(res) {
  state.version = Math.max(state.version, res.version);
  state.canUndo = res.canUndo;
  state.canRedo = res.canRedo;
  renderUndo();
  if (!res.cells.length) return;

  const rows = new Set();
  for (const cell of res.cells) {
    if (cell.kind === 'empty') state.cells.delete(cell.ref);
    else state.cells.set(cell.ref, cell);
    const p = parseRef(cell.ref);
    renderCell(p.c, p.r);
    rows.add(p.r);
  }
  rows.forEach(spillRow);
  rebuildReaders();

  state.lastWave = new Map(res.cells.map((cell) => [cell.ref, cell.depth]));
  state.lastLevels = res.levels;
  ripple(res.cells);
  renderRecalcStatus(res);

  state.traceKey = '';
  if (!state.editing) setFx(rawOf(state.anchor));
  renderInspector();
  renderSelectionStats();
  renderSheetStats();
  renderRefs();
}

/** Recalculated cells flash in dependency order: the edit, then its readers, then theirs. */
function ripple(cells) {
  if (reducedMotion.matches) return;
  const styles = getComputedStyle(document.documentElement);
  const flash = styles.getPropertyValue('--flash').trim();
  const surface = styles.getPropertyValue('--surface').trim();
  for (const cell of cells) {
    const p = parseRef(cell.ref);
    const node = cellEls[p.r * state.cols + p.c];
    const spilled = node.classList.contains('spill');
    (spilled ? node.firstChild : node).animate(
      [{ backgroundColor: flash }, { backgroundColor: spilled ? surface : 'transparent' }],
      // no fill mode: a cell looks untouched until its turn in the wave comes
      { duration: 900, delay: cell.depth * WAVE_STEP_MS, easing: 'cubic-bezier(.3,.6,.3,1)' },
    );
  }
}

// ---- selection ----------------------------------------------------------------------------------

function selection() {
  const a = state.anchor;
  const f = state.focus;
  return { c0: Math.min(a.c, f.c), r0: Math.min(a.r, f.r), c1: Math.max(a.c, f.c), r1: Math.max(a.r, f.r) };
}

function renderSelection({ scroll = true } = {}) {
  const s = selection();
  const multi = s.c0 !== s.c1 || s.r0 !== s.r1;
  place(el.active, box(state.anchor.c, state.anchor.r), 1);
  el.range.hidden = !multi;
  if (multi) place(el.range, box(s.c0, s.r0, s.c1, s.r1), 1);

  colHeads.forEach((h, c) => h.classList.toggle('on', c >= s.c0 && c <= s.c1));
  rowHeads.forEach((h, r) => h.classList.toggle('on', r >= s.r0 && r <= s.r1));
  el.namebox.textContent = multi ? `${refOf(s.c0, s.r0)}:${refOf(s.c1, s.r1)}` : refOf(state.anchor.c, state.anchor.r);

  if (!state.editing) setFx(rawOf(state.anchor));
  renderInspector();
  renderSelectionStats();
  renderRefs();
  if (scroll) scrollIntoView(state.focus);
  try { localStorage.setItem('cellar.cell', refOf(state.anchor.c, state.anchor.r)); } catch { /* ignore */ }
}

function scrollIntoView({ c, r }) {
  const rect = box(c, r);
  const sc = el.scroller;
  if (rect.x - GUTTER < sc.scrollLeft) sc.scrollLeft = rect.x - GUTTER;
  else if (rect.x + rect.w > sc.scrollLeft + sc.clientWidth) sc.scrollLeft = rect.x + rect.w - sc.clientWidth;
  if (rect.y - HEAD_H < sc.scrollTop) sc.scrollTop = rect.y - HEAD_H;
  else if (rect.y + rect.h > sc.scrollTop + sc.clientHeight) sc.scrollTop = rect.y + rect.h - sc.clientHeight;
}

function select(anchor, focus = anchor, opts) {
  state.anchor = { c: clamp(anchor.c, 0, state.cols - 1), r: clamp(anchor.r, 0, state.rows - 1) };
  state.focus = { c: clamp(focus.c, 0, state.cols - 1), r: clamp(focus.r, 0, state.rows - 1) };
  renderSelection(opts);
}

function selectRef(text) {
  const g = parseRange(text);
  if (g && inSheet(g)) select({ c: g.c0, r: g.r0 }, { c: g.c1, r: g.r1 });
}

const moveBy = (dc, dr) => select({ c: state.anchor.c + dc, r: state.anchor.r + dr });
const extendBy = (dc, dr) => select(state.anchor, { c: state.focus.c + dc, r: state.focus.r + dr });

/** Ctrl+arrow: to the edge of the current block of data, or to the start of the next one. */
function jump(dc, dr, extend) {
  const from = extend ? state.focus : state.anchor;
  const filled = (c, r) => state.cells.has(refOf(c, r));
  const inside = (c, r) => c >= 0 && r >= 0 && c < state.cols && r < state.rows;
  let { c, r } = from;
  if (inside(c + dc, r + dr) && filled(c, r) && filled(c + dc, r + dr)) {
    while (inside(c + dc, r + dr) && filled(c + dc, r + dr)) { c += dc; r += dr; }
  } else {
    c += dc; r += dr;
    while (inside(c, r) && !filled(c, r) && inside(c + dc, r + dr)) { c += dc; r += dr; }
  }
  const to = { c: clamp(c, 0, state.cols - 1), r: clamp(r, 0, state.rows - 1) };
  if (extend) select(state.anchor, to); else select(to);
}

function renderSelectionStats() {
  const s = selection();
  if (s.c0 === s.c1 && s.r0 === s.r1) {
    el.statSel.textContent = '';
    return;
  }
  let sum = 0, count = 0, filled = 0;
  for (let r = s.r0; r <= s.r1; r++) {
    for (let c = s.c0; c <= s.c1; c++) {
      const cell = state.cells.get(refOf(c, r));
      if (!cell) continue;
      filled++;
      if (cell.kind === 'number') { sum += cell.value; count++; }
    }
  }
  el.statSel.innerHTML = count
    ? `Sum <b>${fmtNumber(sum)}</b> &nbsp; Average <b>${fmtNumber(sum / count)}</b> &nbsp; Count <b>${count}</b>`
    : `Count <b>${filled}</b>`;
}

function renderSheetStats() {
  let formulas = 0;
  for (const cell of state.cells.values()) if (cell.raw.startsWith('=')) formulas++;
  const n = state.cells.size;
  el.statSheet.innerHTML = `<b>${n}</b> cell${n === 1 ? '' : 's'} · <b>${formulas}</b> formula${formulas === 1 ? '' : 's'}`;
}

let hotTimer = 0;
function renderRecalcStatus(res) {
  const n = res.cells.length;
  el.statRecalc.innerHTML = `Recalculated <b>${n}</b> cell${n === 1 ? '' : 's'} · <b>${res.levels}</b> level${res.levels === 1 ? '' : 's'} · <b>${fmtMicros(res.micros)}</b>`;
  el.statRecalc.classList.add('hot');
  clearTimeout(hotTimer);
  hotTimer = setTimeout(() => el.statRecalc.classList.remove('hot'), 160 + res.levels * WAVE_STEP_MS);
}

function renderUndo() {
  el.undo.disabled = !state.canUndo;
  el.redo.disabled = !state.canRedo;
}

// ---- reference boxes and trace arrows -----------------------------------------------------------

function defineArrowHeads() {
  const names = [...Array.from({ length: PALETTE }, (_, i) => `r${i + 1}`), 'dep'];
  el.traceDefs.innerHTML = names.map((n) => `
    <marker id="head-${n}" viewBox="0 0 10 10" refX="8.5" refY="5" markerWidth="8" markerHeight="8"
            markerUnits="userSpaceOnUse" orient="auto-start-reverse">
      <path d="M0,1 L9,5 L0,9 z" class="trace-head ${n}"/>
    </marker>`).join('');
}

function renderRefs() {
  const raw = state.editing ? el.fx.value : rawOf(state.anchor);
  const refs = refsIn(raw).filter((ref) => inSheet(ref.range));
  const ref = refOf(state.anchor.c, state.anchor.r);
  const readers = state.editing || !state.trace ? [] : [...(state.readers.get(ref) || [])];
  const key = [ref, raw, state.trace, !!state.editing, readers.join(','), state.colX.join(',')].join('|');
  if (key === state.traceKey) return;
  state.traceKey = key;

  el.refboxes.textContent = '';
  const outline = (rect, cls) => {
    const node = document.createElement('div');
    node.className = cls;
    place(node, rect, 1);
    el.refboxes.append(node);
  };
  for (const r of refs) outline(box(r.range.c0, r.range.r0, r.range.c1, r.range.r1), `refbox r${r.color}`);
  readers.sort(byAddress);
  for (const r of readers) {
    const p = parseRef(r);
    outline(box(p.c, p.r), 'refbox reader dep');
  }

  el.traceLayer.textContent = '';
  if (state.editing || !state.trace) return;
  const target = box(state.anchor.c, state.anchor.r);
  refs.forEach((r, i) => arrow(box(r.range.c0, r.range.r0, r.range.c1, r.range.r1), target, `r${r.color}`, false, i));
  // A handful of reader arrows explains a cell; a fan of them only hides the sheet. Past three, the dashed outlines say it.
  if (readers.length > 3) return;
  readers.forEach((r, i) => {
    const p = parseRef(r);
    arrow(target, box(p.c, p.r), 'dep', true, refs.length + i);
  });
}

/** Where a ray from the centre of a rectangle towards (tx, ty) leaves it. */
function edgePoint(rect, tx, ty, pad = 2) {
  const cx = rect.x + rect.w / 2;
  const cy = rect.y + rect.h / 2;
  const dx = tx - cx;
  const dy = ty - cy;
  if (!dx && !dy) return { x: cx, y: cy };
  const t = Math.min((rect.w / 2 + pad) / Math.abs(dx || 1e-9), (rect.h / 2 + pad) / Math.abs(dy || 1e-9));
  return { x: cx + dx * Math.min(t, 1), y: cy + dy * Math.min(t, 1) };
}

function arrow(from, to, cls, dashed, index) {
  const fx = from.x + from.w / 2, fy = from.y + from.h / 2;
  const tx = to.x + to.w / 2, ty = to.y + to.h / 2;
  const dist = Math.hypot(tx - fx, ty - fy);
  if (dist < 4) return;
  const bend = Math.min(56, dist * 0.22);
  const cx = (fx + tx) / 2 - ((ty - fy) / dist) * bend;
  const cy = (fy + ty) / 2 + ((tx - fx) / dist) * bend;
  const start = edgePoint(from, cx, cy, -1);
  const end = edgePoint(to, cx, cy, 2);

  const path = document.createElementNS(SVGNS, 'path');
  path.setAttribute('d', `M${start.x},${start.y} Q${cx},${cy} ${end.x},${end.y}`);
  path.setAttribute('class', `trace ${cls}${dashed ? ' dashed' : ''}`);
  const dot = document.createElementNS(SVGNS, 'circle');
  dot.setAttribute('cx', start.x);
  dot.setAttribute('cy', start.y);
  dot.setAttribute('r', 2.6);
  dot.setAttribute('class', `trace-dot ${cls}`);
  el.traceLayer.append(path, dot);

  const head = () => path.setAttribute('marker-end', `url(#head-${cls})`);
  if (reducedMotion.matches) return head();
  const delay = Math.min(index, 12) * 35;
  if (dashed) {
    path.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 260, delay: 90 + delay, fill: 'backwards' }).onfinish = head;
  } else {
    const length = path.getTotalLength();
    path.style.strokeDasharray = `${length}`;
    path.animate([{ strokeDashoffset: length }, { strokeDashoffset: 0 }],
      { duration: 360, delay, easing: 'cubic-bezier(.3,.7,.2,1)', fill: 'backwards' }).onfinish = () => {
      path.style.strokeDasharray = '';
      head();
    };
  }
  dot.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 160, delay, fill: 'backwards' });
}

// ---- inspector ----------------------------------------------------------------------------------

function section(title, body) {
  return `<h4 class="label">${title}</h4>${body}`;
}

function renderInspector() {
  const ref = refOf(state.anchor.c, state.anchor.r);
  const cell = state.cells.get(ref);
  const isFormula = !!cell && cell.raw.startsWith('=');
  const kind = !cell ? 'empty' : cell.kind === 'error' ? 'error' : isFormula ? 'formula' : cell.kind;
  let html = `<header class="insp-head"><div class="insp-ref">${ref}</div><span class="chip chip-${kind}">${KIND_LABEL[kind]}</span></header>`;

  if (!cell) {
    html += `<p class="insp-empty">Nothing here yet. Type a number, some text, or a formula that starts with <code>=</code>.</p>`;
  } else {
    let value;
    switch (cell.kind) {
      case 'number': value = `<div class="value-big">${esc(fmtNumber(cell.value, 22))}</div>`; break;
      case 'error': value = `<div class="value-big error">${esc(cell.display)}</div><div class="insp-error"><b>Why</b>${esc(cell.error)}</div>`; break;
      case 'boolean': value = `<div class="value-big">${cell.display}</div>`; break;
      default: value = cell.display ? `<div class="value-big text">${esc(cell.display)}</div>` : `<div class="value-big muted">empty text</div>`;
    }
    html += section('Value', value);
    if (isFormula) html += section('Formula', `<div class="code">${highlight(cell.raw)}</div>`);
    else if (cell.kind === 'number' && cell.raw !== cell.display) html += section('Typed as', `<div class="code">${esc(cell.raw)}</div>`);
  }

  const refs = refsIn(cell?.raw || '');
  if (refs.length) {
    const items = refs.map((r) => {
      const n = (r.range.c1 - r.range.c0 + 1) * (r.range.r1 - r.range.r0 + 1);
      const detail = n > 1 ? `${n} cells` : esc(state.cells.get(r.key)?.display ?? 'empty');
      return `<li data-goto="${r.key}"><span class="swatch r${r.color}"></span><code>${r.key}</code><span class="muted">${detail}</span></li>`;
    }).join('');
    html += section(`Reads from <i>${refs.length}</i>`, `<ul class="reflist">${items}</ul>`);
  }

  const readers = [...(state.readers.get(ref) || [])].sort(byAddress);
  if (readers.length) {
    const items = readers.map((r) =>
      `<li data-goto="${r}"><span class="swatch dep"></span><code>${r}</code><span class="muted">${esc(state.cells.get(r)?.raw ?? '')}</span></li>`).join('');
    html += section(`Feeds into <i>${readers.length}</i>`, `<ul class="reflist">${items}</ul>`);
  }

  const depth = state.lastWave.get(ref);
  if (depth !== undefined && state.lastLevels > 1) {
    const bars = Array.from({ length: state.lastLevels }, (_, i) => `<i class="${i === depth ? 'on' : i < depth ? 'past' : ''}"></i>`).join('');
    html += `<div class="insp-foot"><div class="wave">${bars}</div>Recalculated at step ${depth + 1} of ${state.lastLevels} in the last change.</div>`;
  }
  el.panelCell.innerHTML = html;
}

function renderFunctions(filter = '') {
  const q = filter.trim().toUpperCase();
  const groups = new Map();
  for (const fn of state.functions) {
    if (q && !fn.name.includes(q) && !fn.summary.toUpperCase().includes(q)) continue;
    if (!groups.has(fn.category)) groups.set(fn.category, []);
    groups.get(fn.category).push(fn);
  }
  if (!groups.size) {
    el.fnList.innerHTML = `<p class="fn-none">No function matches “${esc(filter)}”.</p>`;
    return;
  }
  el.fnList.innerHTML = [...groups].map(([category, fns]) => section(category, `<ul class="fn-list">${fns.map((fn) => `
    <li data-fn="${fn.name}"><div class="fn-sig"><b>${fn.name}</b>${esc(fn.signature.slice(fn.name.length))}</div><p>${esc(fn.summary)}</p></li>`).join('')}</ul>`)).join('');
}

function showTab(name) {
  document.querySelectorAll('.tab').forEach((t) => t.setAttribute('aria-selected', String(t.dataset.tab === name)));
  document.querySelectorAll('.panel').forEach((p) => { p.hidden = p.dataset.panel !== name; });
}

// ---- editing ------------------------------------------------------------------------------------

function setFx(raw) {
  el.fx.value = raw;
  renderMirror();
}

function renderMirror() {
  el.mirror.innerHTML = `${highlight(el.fx.value)} `;
  el.mirror.scrollLeft = el.fx.scrollLeft;
}

function beginEdit(where, seed = null, mode = 'edit') {
  if (state.editing) return;
  const { c, r } = state.anchor;
  const original = rawOf(state.anchor);
  state.editing = { ref: refOf(c, r), c, r, where, mode, original };
  state.point = null;
  const text = seed ?? original;
  el.fx.value = text;
  el.editor.value = text;
  document.body.classList.add('is-editing');
  if (where === 'cell') {
    el.editor.hidden = false;
    positionEditor();
    el.editor.focus({ preventScroll: true });
    el.editor.setSelectionRange(text.length, text.length);
  }
  renderMirror();
  renderRefs();
  updateAssist();
}

function positionEditor() {
  const rect = box(state.editing.c, state.editing.r);
  el.editor.style.transform = `translate(${rect.x - 1}px, ${rect.y - 1}px)`;
  el.editor.style.height = `${rect.h + 1}px`;
  el.editor.dataset.min = rect.w + 1;
  fitEditor();
}

function fitEditor() {
  const min = +el.editor.dataset.min || COL_W;
  const need = textWidth(el.editor.value, '13px "IBM Plex Mono", monospace') + 22;
  el.editor.style.width = `${clamp(need, min, 640)}px`;
}

function endEdit() {
  state.editing = null;
  state.point = null;
  el.editor.hidden = true;
  hideAssist();
  document.body.classList.remove('is-editing');
  el.scroller.focus({ preventScroll: true });
  setFx(rawOf(state.anchor));
  renderRefs();
}

async function commitEdit(dc = 0, dr = 0) {
  const editing = state.editing;
  if (!editing) return;
  const text = el.fx.value;
  endEdit();
  if (dc || dr) moveBy(dc, dr);
  if (text !== editing.original) await sendEdits([{ ref: editing.ref, raw: text }]);
}

function activeInput() {
  return document.activeElement === el.fx ? el.fx : el.editor;
}

function syncFrom(input) {
  const other = input === el.fx ? el.editor : el.fx;
  other.value = input.value;
  if (!el.editor.hidden) fitEditor();
  renderMirror();
  renderRefs();
  updateAssist();
}

/** While writing a formula, a click after an operator inserts a reference instead of moving. */
function canPoint() {
  if (!state.editing) return false;
  const input = activeInput();
  if (!input.value.startsWith('=')) return false;
  const pos = input.selectionStart;
  if (state.point && state.point.end === pos) return true;
  return /[=(,+\-*/^&<>:]\s*$/.test(input.value.slice(0, pos));
}

function insertRef(text) {
  const input = activeInput();
  let start = input.selectionStart;
  const end = input.selectionEnd;
  if (state.point && state.point.end === start) start = state.point.start;
  input.setRangeText(text, start, end, 'end');
  state.point = { start, end: start + text.length };
  syncFrom(input);
}

function onEditorInput(e) {
  if (!state.editing) beginEdit(e.target === el.fx ? 'bar' : 'cell');
  state.point = null;
  syncFrom(e.target);
}

function onEditorKey(e) {
  if (state.assist && assistKey(e)) return;
  switch (e.key) {
    case 'Enter':
      e.preventDefault();
      commitEdit(0, e.shiftKey ? -1 : 1);
      break;
    case 'Tab':
      e.preventDefault();
      commitEdit(e.shiftKey ? -1 : 1, 0);
      break;
    case 'Escape':
      e.preventDefault();
      endEdit();
      break;
    default:
      if (ARROWS[e.key] && state.editing?.mode === 'enter' && state.editing.where === 'cell' && !el.fx.value.startsWith('=')) {
        e.preventDefault();
        commitEdit(...ARROWS[e.key]);
      }
  }
}

function onEditorBlur() {
  setTimeout(() => {
    const focused = document.activeElement;
    if (state.editing && focused !== el.fx && focused !== el.editor && !drag) commitEdit();
  }, 0);
}

// ---- suggestions and argument hints -------------------------------------------------------------

function updateAssist() {
  if (!state.editing) return hideAssist();
  const input = activeInput();
  const text = input.value;
  const pos = input.selectionStart ?? text.length;
  if (!text.startsWith('=')) return hideAssist();
  const before = text.slice(0, pos);
  if ((before.match(/"/g) || []).length % 2 === 1) return hideAssist();

  const word = /(?:^|[^A-Za-z0-9_.$"])([A-Za-z][A-Za-z0-9.]*)$/.exec(before);
  if (word && !/\d/.test(word[1])) {
    const prefix = word[1].toUpperCase();
    const items = state.functions.filter((fn) => fn.name.startsWith(prefix)).slice(0, 8);
    if (items.length && !(items.length === 1 && items[0].name === prefix)) {
      const keep = state.assist?.items?.[state.assist.index]?.name;
      const index = Math.max(0, items.findIndex((fn) => fn.name === keep));
      state.assist = { items, index, start: pos - word[1].length, end: pos };
      el.assist.innerHTML = `<ul role="listbox">${items.map((fn, i) => `
        <li role="option" data-i="${i}" aria-selected="${i === index}"><b>${fn.name}</b><span>${esc(fn.summary)}</span></li>`).join('')}</ul>`;
      return positionAssist(input, state.assist.start);
    }
  }
  state.assist = null;

  const call = openCall(before.slice(1));
  const fn = call && state.functions.find((f) => f.name === call.name);
  if (!fn) return hideAssist();
  const inner = fn.signature.slice(fn.name.length + 1, -1);
  const params = inner ? inner.split(', ') : [];
  const at = params.length ? Math.min(call.arg, params.length - 1) : -1;
  const shownParams = params.map((p, i) => (i === at || (p === '…' && call.arg >= i) ? `<em>${esc(p)}</em>` : esc(p))).join(', ');
  el.assist.innerHTML = `<div class="hint"><b>${fn.name}</b>(${shownParams})<p>${esc(fn.summary)}</p></div>`;
  positionAssist(input, 0);
}

function openCall(body) {
  const stack = [];
  let pending = null;
  for (const t of tokenize(body)) {
    if (t.type === 'fn') { pending = t.text.toUpperCase(); continue; }
    if (t.type === 'ws') continue;
    if (t.text === '(') stack.push({ name: pending, arg: 0 });
    else if (t.text === ')') stack.pop();
    else if (t.text === ',' && stack.length) stack[stack.length - 1].arg++;
    pending = null;
  }
  for (let i = stack.length - 1; i >= 0; i--) if (stack[i].name) return stack[i];
  return null;
}

function positionAssist(input, charIndex) {
  const rect = input.getBoundingClientRect();
  let left = rect.left;
  if (input === el.fx) {
    left += 16 + textWidth(input.value.slice(0, charIndex), '13px "IBM Plex Mono", monospace') - input.scrollLeft;
  }
  el.assist.hidden = false;
  const width = el.assist.offsetWidth;
  el.assist.style.left = `${clamp(left, 8, innerWidth - width - 8)}px`;
  el.assist.style.top = `${rect.bottom + 6}px`;
}

function hideAssist() {
  state.assist = null;
  el.assist.hidden = true;
}

function assistKey(e) {
  const a = state.assist;
  if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
    e.preventDefault();
    a.index = (a.index + (e.key === 'ArrowDown' ? 1 : a.items.length - 1)) % a.items.length;
    el.assist.querySelectorAll('li').forEach((li, i) => li.setAttribute('aria-selected', String(i === a.index)));
    return true;
  }
  if (e.key === 'Tab' || e.key === 'Enter') {
    e.preventDefault();
    acceptSuggestion(a.index);
    return true;
  }
  if (e.key === 'Escape') {
    e.preventDefault();
    hideAssist();
    return true;
  }
  return false;
}

function acceptSuggestion(index) {
  const a = state.assist;
  const input = activeInput();
  input.setRangeText(`${a.items[index].name}(`, a.start, a.end, 'end');
  state.assist = null;
  syncFrom(input);
}

function insertFunction(name) {
  if (!state.editing) {
    beginEdit('cell', `=${name}(`);
    return;
  }
  const input = activeInput();
  input.focus();
  const prefix = input.value.startsWith('=') ? '' : '=';
  input.setRangeText(`${prefix}${name}(`, input.selectionStart, input.selectionEnd, 'end');
  syncFrom(input);
}

// ---- changing cells -----------------------------------------------------------------------------

function clearSelection() {
  const s = selection();
  const edits = [];
  for (let r = s.r0; r <= s.r1; r++) {
    for (let c = s.c0; c <= s.c1; c++) if (state.cells.has(refOf(c, r))) edits.push({ ref: refOf(c, r), raw: '' });
  }
  sendEdits(edits);
}

/** Ctrl+D copies the top row of the selection down, Ctrl+R the left column right, shifting references. */
function fill(direction) {
  const s = selection();
  const edits = [];
  if (direction === 'down') {
    const from = s.r0 === s.r1 ? s.r0 - 1 : s.r0;
    if (from < 0) return;
    for (let c = s.c0; c <= s.c1; c++) {
      for (let r = from + 1; r <= s.r1; r++) edits.push({ ref: refOf(c, r), raw: rawOf({ c, r: from }), from: refOf(c, from) });
    }
  } else {
    const from = s.c0 === s.c1 ? s.c0 - 1 : s.c0;
    if (from < 0) return;
    for (let r = s.r0; r <= s.r1; r++) {
      for (let c = from + 1; c <= s.c1; c++) edits.push({ ref: refOf(c, r), raw: rawOf({ c: from, r }), from: refOf(from, r) });
    }
  }
  sendEdits(edits);
}

function copySelection(e, cut) {
  const s = selection();
  const lines = [];
  for (let r = s.r0; r <= s.r1; r++) {
    const row = [];
    for (let c = s.c0; c <= s.c1; c++) row.push(rawOf({ c, r }));
    lines.push(row.join('\t'));
  }
  const text = lines.join('\n');
  e.clipboardData.setData('text/plain', text);
  e.preventDefault();
  state.clipboard = { text, ...s, cut };
  el.marquee.hidden = false;
  place(el.marquee, box(s.c0, s.r0, s.c1, s.r1), 1);
}

function clearClipboard() {
  state.clipboard = null;
  el.marquee.hidden = true;
}

function paste(e) {
  const text = e.clipboardData.getData('text/plain');
  if (!text) return;
  e.preventDefault();
  const rows = text.replace(/\r\n?/g, '\n').replace(/\n$/, '').split('\n').map((line) => line.split('\t'));
  const s = selection();
  const internal = state.clipboard && state.clipboard.text === text ? state.clipboard : null;
  const single = rows.length === 1 && rows[0].length === 1;
  const height = single ? s.r1 - s.r0 + 1 : rows.length;
  const width = single ? s.c1 - s.c0 + 1 : Math.max(...rows.map((row) => row.length));

  const edits = [];
  const targets = new Set();
  for (let i = 0; i < height; i++) {
    for (let j = 0; j < width; j++) {
      const c = s.c0 + j;
      const r = s.r0 + i;
      if (c >= state.cols || r >= state.rows) continue;
      const si = single ? 0 : i;
      const sj = single ? 0 : j;
      const edit = { ref: refOf(c, r), raw: rows[si][sj] ?? '' };
      if (internal && !internal.cut) edit.from = refOf(internal.c0 + sj, internal.r0 + si);
      edits.push(edit);
      targets.add(edit.ref);
    }
  }
  if (internal?.cut) {
    const sources = [];
    for (let r = internal.r0; r <= internal.r1; r++) {
      for (let c = internal.c0; c <= internal.c1; c++) {
        if (!targets.has(refOf(c, r))) sources.push({ ref: refOf(c, r), raw: '' });
      }
    }
    edits.unshift(...sources);
    clearClipboard();
  }
  select({ c: s.c0, r: s.r0 }, { c: s.c0 + width - 1, r: s.r0 + height - 1 });
  sendEdits(edits);
}

async function undo() {
  const res = await api('POST', '/api/undo');
  if (res) selectChanged(res);
}

async function redo() {
  const res = await api('POST', '/api/redo');
  if (res) selectChanged(res);
}

function selectChanged(res) {
  applyRecalc(res);
  const roots = res.cells.filter((cell) => cell.depth === 0).map((cell) => parseRef(cell.ref));
  if (!roots.length) return;
  const c0 = Math.min(...roots.map((p) => p.c)), c1 = Math.max(...roots.map((p) => p.c));
  const r0 = Math.min(...roots.map((p) => p.r)), r1 = Math.max(...roots.map((p) => p.r));
  if ((c1 - c0 + 1) * (r1 - r0 + 1) <= 400) select({ c: c0, r: r0 }, { c: c1, r: r1 });
}

let armedTimer = 0;
async function reset() {
  if (!el.reset.classList.contains('is-armed')) {
    el.reset.classList.add('is-armed');
    el.reset.textContent = 'Click to confirm';
    armedTimer = setTimeout(disarm, 2800);
    return;
  }
  disarm();
  const res = await api('POST', '/api/reset');
  if (res) {
    applyRecalc(res);
    toast(res.cells.length ? 'Sample restored. Ctrl+Z brings your sheet back.' : 'Already the sample sheet');
  }
}

function disarm() {
  clearTimeout(armedTimer);
  el.reset.classList.remove('is-armed');
  el.reset.textContent = 'Reset sample';
}

function toggleFormulas() {
  state.showFormulas = !state.showFormulas;
  el.formulas.setAttribute('aria-pressed', String(state.showFormulas));
  renderAll();
}

function toggleTrace() {
  state.trace = !state.trace;
  el.trace.setAttribute('aria-pressed', String(state.trace));
  renderRefs();
}

function toggleTheme() {
  const next = document.documentElement.dataset.theme === 'dark' ? 'light' : 'dark';
  document.documentElement.dataset.theme = next;
  try { localStorage.setItem('cellar.theme', next); } catch { /* ignore */ }
}

let toastTimer = 0;
function toast(message) {
  el.toast.textContent = message;
  el.toast.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.toast.classList.remove('show'), 2800);
}

// ---- keyboard -----------------------------------------------------------------------------------

function onGridKey(e) {
  if (e.target !== el.scroller || state.editing) return;
  const mod = e.ctrlKey || e.metaKey;
  const key = e.key.length === 1 ? e.key.toLowerCase() : e.key;

  if (mod) {
    const action = {
      z: () => (e.shiftKey ? redo() : undo()),
      y: redo,
      a: () => select({ c: 0, r: 0 }, { c: state.cols - 1, r: state.rows - 1 }, { scroll: false }),
      d: () => fill('down'),
      r: () => fill('right'),
      '`': toggleFormulas,
      Home: () => select({ c: 0, r: 0 }),
    }[key];
    if (action) {
      e.preventDefault();
      action();
    } else if (ARROWS[e.key]) {
      e.preventDefault();
      jump(...ARROWS[e.key], e.shiftKey);
    }
    return;
  }

  if (ARROWS[e.key]) {
    e.preventDefault();
    if (e.shiftKey) extendBy(...ARROWS[e.key]);
    else moveBy(...ARROWS[e.key]);
    return;
  }

  switch (e.key) {
    case 'Tab': e.preventDefault(); moveBy(e.shiftKey ? -1 : 1, 0); break;
    case 'Enter': e.preventDefault(); if (e.shiftKey) moveBy(0, -1); else beginEdit('cell'); break;
    case 'F2': e.preventDefault(); beginEdit('cell'); break;
    case 'Delete':
    case 'Backspace': e.preventDefault(); clearSelection(); break;
    case 'Escape': clearClipboard(); select(state.anchor); break;
    case 'Home': e.preventDefault(); select({ c: 0, r: state.anchor.r }); break;
    case 'PageDown': e.preventDefault(); moveBy(0, 20); break;
    case 'PageUp': e.preventDefault(); moveBy(0, -20); break;
    default:
      if (e.key.length === 1 && !e.altKey) {
        e.preventDefault();
        beginEdit('cell', e.key, 'enter');
      }
  }
}

// ---- mouse --------------------------------------------------------------------------------------

function onGridDown(e) {
  if (e.button !== 0 || e.target === el.editor) return;
  const t = e.target;

  if (t.classList.contains('resize')) {
    e.preventDefault();
    const c = +t.dataset.col;
    t.classList.add('on');
    drag = { kind: 'resize', c, x: e.clientX, w: state.widths[c], grip: t };
    document.body.classList.add('is-resizing');
    return;
  }

  const p = cellAt(e.clientX, e.clientY);
  if (t.closest('.cell') && canPoint()) {
    e.preventDefault();
    drag = { kind: 'point', from: p, last: refOf(p.c, p.r) };
    insertRef(drag.last);
    return;
  }

  if (state.editing) commitEdit();
  e.preventDefault();
  el.scroller.focus({ preventScroll: true });

  if (t.classList.contains('corner')) {
    select({ c: 0, r: 0 }, { c: state.cols - 1, r: state.rows - 1 }, { scroll: false });
  } else if (t.closest('.colhead')) {
    const c = +t.closest('.colhead').dataset.col;
    if (e.shiftKey) select({ c: state.anchor.c, r: 0 }, { c, r: state.rows - 1 }, { scroll: false });
    else select({ c, r: 0 }, { c, r: state.rows - 1 }, { scroll: false });
    drag = { kind: 'cols', c: state.anchor.c };
  } else if (t.closest('.rowhead')) {
    const r = +t.closest('.rowhead').dataset.row;
    if (e.shiftKey) select({ c: 0, r: state.anchor.r }, { c: state.cols - 1, r }, { scroll: false });
    else select({ c: 0, r }, { c: state.cols - 1, r }, { scroll: false });
    drag = { kind: 'rows', r: state.anchor.r };
  } else if (t.closest('.cell')) {
    // a cell half-hidden under the sticky headers slides fully into view when clicked
    if (e.shiftKey) select(state.anchor, p);
    else select(p, p);
    drag = { kind: 'select' };
  }
}

function onPointerMove(e) {
  if (!drag) return;
  if (drag.kind === 'resize') {
    const w = Math.max(MIN_COL_W, Math.round(drag.w + e.clientX - drag.x));
    if (w === state.widths[drag.c]) return;
    state.widths[drag.c] = w;
    layoutColumns();
    renderAll();
    state.traceKey = '';
    renderSelection({ scroll: false });
    return;
  }
  const p = cellAt(e.clientX, e.clientY);
  if (drag.kind === 'select') {
    if (p.c !== state.focus.c || p.r !== state.focus.r) select(state.anchor, p, { scroll: false });
  } else if (drag.kind === 'cols') {
    select({ c: drag.c, r: 0 }, { c: p.c, r: state.rows - 1 }, { scroll: false });
  } else if (drag.kind === 'rows') {
    select({ c: 0, r: drag.r }, { c: state.cols - 1, r: p.r }, { scroll: false });
  } else if (drag.kind === 'point') {
    const text = rangeText(drag.from, p);
    if (text !== drag.last) {
      drag.last = text;
      insertRef(text);
    }
  }
}

function onPointerUp() {
  if (!drag) return;
  if (drag.kind === 'resize') {
    drag.grip.classList.remove('on');
    document.body.classList.remove('is-resizing');
    saveWidths();
  }
  drag = null;
}

// ---- wiring -------------------------------------------------------------------------------------

function wire() {
  el.scroller.addEventListener('keydown', onGridKey);
  el.grid.addEventListener('mousedown', onGridDown);
  el.grid.addEventListener('dblclick', (e) => {
    if (e.target.closest('.cell') && !state.editing) beginEdit('cell');
  });
  addEventListener('mousemove', onPointerMove);
  addEventListener('mouseup', onPointerUp);

  for (const input of [el.editor, el.fx]) {
    input.addEventListener('input', onEditorInput);
    input.addEventListener('keydown', onEditorKey);
    input.addEventListener('blur', onEditorBlur);
    input.addEventListener('click', updateAssist);
    input.addEventListener('keyup', (e) => {
      if (!ARROWS[e.key] && e.key !== 'Home' && e.key !== 'End') return;
      if (input === el.fx) el.mirror.scrollLeft = el.fx.scrollLeft;
      updateAssist();
    });
  }
  el.fx.addEventListener('focus', () => {
    if (!state.editing) beginEdit('bar');
  });
  el.fx.addEventListener('scroll', () => { el.mirror.scrollLeft = el.fx.scrollLeft; });

  el.assist.addEventListener('mousedown', (e) => {
    const li = e.target.closest('li[data-i]');
    e.preventDefault();
    if (li && state.assist) acceptSuggestion(+li.dataset.i);
  });

  document.addEventListener('copy', (e) => { if (!isTyping()) copySelection(e, false); });
  document.addEventListener('cut', (e) => { if (!isTyping()) copySelection(e, true); });
  document.addEventListener('paste', (e) => { if (!isTyping()) paste(e); });

  el.undo.addEventListener('click', undo);
  el.redo.addEventListener('click', redo);
  el.trace.addEventListener('click', toggleTrace);
  el.formulas.addEventListener('click', toggleFormulas);
  el.theme.addEventListener('click', toggleTheme);
  el.reset.addEventListener('click', reset);

  document.querySelectorAll('.tab').forEach((tab) => tab.addEventListener('click', () => showTab(tab.dataset.tab)));
  el.panelCell.addEventListener('click', (e) => {
    const item = e.target.closest('[data-goto]');
    if (item) {
      selectRef(item.dataset.goto);
      el.scroller.focus({ preventScroll: true });
    }
  });
  el.fnSearch.addEventListener('input', () => renderFunctions(el.fnSearch.value));
  el.fnList.addEventListener('mousedown', (e) => {
    const item = e.target.closest('[data-fn]');
    if (!item) return;
    e.preventDefault();
    insertFunction(item.dataset.fn);
  });
  addEventListener('resize', () => { if (state.editing && !el.assist.hidden) updateAssist(); });
}

function isTyping() {
  const a = document.activeElement;
  return !!a && (a.tagName === 'INPUT' || a.tagName === 'TEXTAREA');
}

async function init() {
  wire();
  const data = await api('GET', '/api/sheet');
  if (!data) {
    el.statRecalc.textContent = 'Server unreachable. Start it with: java -jar target/cellar.jar';
    return;
  }
  state.cols = data.cols;
  state.rows = data.rows;
  state.widths = loadWidths();
  buildGrid();
  layoutColumns();

  let start = null;
  try { start = parseRef(decodeURIComponent(location.hash.slice(1)) || localStorage.getItem('cellar.cell') || ''); } catch { /* ignore */ }
  if (start && start.c < state.cols && start.r < state.rows) state.anchor = state.focus = start;

  ingest(data);
  scrollIntoView(state.anchor);
  el.scroller.focus({ preventScroll: true });

  const functions = await api('GET', '/api/functions');
  state.functions = functions || [];
  el.fnSearch.placeholder = `Search ${state.functions.length} functions`;
  renderFunctions();
  connect();

  // Text spill is measured with the real font, which may arrive after the first paint.
  document.fonts?.ready.then(() => {
    spillAll();
    state.traceKey = '';
    renderRefs();
  });
}

init();
