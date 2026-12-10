// DOM helpers. Everything is built with createElement and textContent, never innerHTML, so data from the server
// (names, usernames, other people's feeds) can never inject markup. No inline styles: the CSP forbids them.

/** h('div', {class: 'x', onClick: fn, 'aria-label': 'y'}, child, 'text', [more]) */
export function h(tag, attrs, ...children) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v === undefined || v === null || v === false) continue;
    if (k.startsWith('on') && typeof v === 'function') el.addEventListener(k.slice(2).toLowerCase(), v);
    else if (k === 'class') el.className = v;
    else if (k === 'value') el.value = v;
    else if (k === 'checked') el.checked = !!v;
    else if (k === 'selected') el.selected = !!v;
    else el.setAttribute(k, v === true ? '' : String(v));
  }
  append(el, children);
  return el;
}

function append(el, children) {
  for (const c of children) {
    if (c === null || c === undefined || c === false) continue;
    if (Array.isArray(c)) append(el, c);
    else el.append(c instanceof Node ? c : document.createTextNode(String(c)));
  }
}

export function clear(el, ...children) {
  el.replaceChildren();
  append(el, children);
  return el;
}

/** A labelled field: <label class="field">Label <input></label>. */
export const field = (label, control, cls = '') => h('label', { class: `field ${cls}` }, label, control);

/** <select> with [options] = [[value, label], ...]. */
export function select(options, current, attrs = {}) {
  return h('select', attrs, options.map(([v, label]) => h('option', { value: v, selected: v === current }, label)));
}

const NUM = new Intl.NumberFormat();
export const num = (n) => NUM.format(n ?? 0);

export function bytes(n) {
  if (n == null) return '–';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let i = 0;
  let v = n;
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
  return `${v >= 10 || i === 0 ? Math.round(v) : v.toFixed(1)} ${units[i]}`;
}

export function ago(ms) {
  if (!ms) return '–';
  const s = Math.round((Date.now() - ms) / 1000);
  if (s < 60) return 'just now';
  if (s < 3600) return `${Math.round(s / 60)} min ago`;
  if (s < 86400) return `${Math.round(s / 3600)} h ago`;
  if (s < 2 * 86400) return 'yesterday';
  return date(ms);
}

export const date = (ms) => (ms ? new Date(ms).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' }) : '–');

/** Saves [blob] as a file. */
export function download(blob, filename) {
  const url = URL.createObjectURL(blob);
  const a = h('a', { href: url, download: filename });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}

let toastTimer;
export function toast(message, kind = 'ok') {
  const el = document.getElementById('toast');
  el.textContent = message;
  el.className = `toast toast-${kind}`;
  el.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { el.hidden = true; }, kind === 'error' ? 8000 : 4000);
}

/** Runs an async action from a button: disables it meanwhile and reports errors as a toast. */
export async function busy(button, fn) {
  if (button) button.disabled = true;
  try {
    return await fn();
  } catch (e) {
    toast(e.message || String(e), 'error');
    return undefined;
  } finally {
    if (button) button.disabled = false;
  }
}

/**
 * A modal form. [body] is the fields; [onSubmit] gets the form and may throw (the error is shown and the dialog
 * stays open). Resolves when the dialog closes.
 */
export function dialog(title, body, { submit = 'Save', danger = false, onSubmit } = {}) {
  return new Promise((resolve) => {
    const error = h('div', { class: 'alert', role: 'alert', hidden: true });
    const ok = h('button', { type: 'submit', class: danger ? 'btn btn-danger' : 'btn btn-primary' }, submit);
    const cancel = h('button', { type: 'button', class: 'btn', onClick: () => dlg.close() }, 'Cancel');
    const form = h('form', { method: 'dialog' }, h('h2', {}, title), body, error, h('div', { class: 'form-actions' }, cancel, ok));
    const dlg = h('dialog', {}, form);
    form.addEventListener('submit', async (ev) => {
      ev.preventDefault();
      ok.disabled = true;
      error.hidden = true;
      try {
        await onSubmit?.(form);
        dlg.close();
      } catch (e) {
        error.textContent = e.message || String(e);
        error.hidden = false;
      } finally {
        ok.disabled = false;
      }
    });
    dlg.addEventListener('close', () => { dlg.remove(); resolve(); });
    document.body.append(dlg);
    dlg.showModal();
  });
}

/** Chips for a set of values (tags, barcodes) with an input that adds one on Enter or comma. */
export function chipsInput({ values, label, placeholder, normalise = (s) => s.trim(), code = false, onChange = () => {} }) {
  const set = [...values];
  const box = h('div', { class: 'chips' });
  const input = h('input', { type: 'text', placeholder, 'aria-label': label });
  const render = () => {
    clear(box, set.map((v) => h('span', { class: code ? 'chip code' : 'chip' }, v,
      h('button', { type: 'button', 'aria-label': `Remove ${v}`, onClick: () => { set.splice(set.indexOf(v), 1); render(); onChange(set); } }, '×'))), input);
  };
  const add = () => {
    for (const part of input.value.split(',')) {
      const v = normalise(part);
      if (v && !set.includes(v)) set.push(v);
    }
    input.value = '';
    render();
    onChange(set);
  };
  input.addEventListener('keydown', (ev) => {
    if (ev.key === 'Enter' || ev.key === ',') { ev.preventDefault(); add(); }
    else if (ev.key === 'Backspace' && !input.value && set.length) { set.pop(); render(); onChange(set); }
  });
  input.addEventListener('blur', () => { if (input.value.trim()) add(); });
  render();
  return { el: box, values: () => { if (input.value.trim()) add(); return [...set]; } };
}
