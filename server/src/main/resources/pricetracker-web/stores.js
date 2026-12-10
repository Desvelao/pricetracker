// Stores: add, rename, delete (soft) and restore. A deleted store hides its prices, as in the app.
import { h, clear, field, select, num, ago, toast, busy, dialog } from './dom.js';
import { collator, matchesQuery, dayLabel } from './data.js';

const state = { q: '', deleted: false };

export async function render(ctx) {
  const { data, main } = ctx;
  const results = h('div', {});
  main.append(
    h('div', { class: 'page-head' },
      h('div', {}, h('h1', {}, 'Stores'), h('p', {}, 'Where your prices come from. Deleting a store hides its prices everywhere; restoring it brings them back.')),
      h('button', { type: 'button', class: 'btn btn-primary', onClick: () => storeDialog(ctx, null) }, 'New store')),
    h('div', { class: 'filters' },
      h('label', { class: 'field field-grow' }, 'Search', h('input', { type: 'search', value: state.q, onInput: (e) => { state.q = e.target.value; update(); } })),
      h('label', { class: 'check-label' }, h('input', { type: 'checkbox', checked: state.deleted, onChange: (e) => { state.deleted = e.target.checked; update(); } }), 'Show deleted')),
    results);

  function update() {
    const list = data.stores({ deleted: state.deleted }).filter((s) => matchesQuery(state.q, s.fields.name))
      .sort((a, b) => collator.compare(a.fields.name ?? '', b.fields.name ?? ''));
    clear(results, h('div', { class: 'card card-flush' }, list.length === 0
      ? h('div', { class: 'empty' }, state.deleted ? 'No deleted stores.' : 'No stores.')
      : h('table', {},
        h('thead', {}, h('tr', {}, h('th', {}, 'Store'), h('th', {}, 'Space'), h('th', { class: 'num' }, 'Prices'), h('th', { class: 'num' }, 'Products'),
          h('th', {}, 'Latest price'), h('th', {}, 'Changed'), h('th', { class: 'actions' }, h('span', { class: 'sr-only' }, 'Actions')))),
        h('tbody', {}, list.map((s) => row(ctx, s))))));
  }
  update();
}

function row(ctx, s) {
  const { data } = ctx;
  const prices = data.idx().pricesByStore.get(s.id) || [];
  const latest = prices.reduce((m, r) => Math.max(m, r.fields.recordedOn ?? 0), 0);
  const writable = data.canWrite(s.spaceId);
  return h('tr', { class: state.deleted ? 'deleted' : '' },
    h('td', { class: 'strong' }, s.fields.name || '(no name)', s.fields.category ? h('div', { class: 'muted small' }, s.fields.category) : null),
    h('td', {}, h('span', { class: s.spaceId === data.personalId ? 'pill' : 'pill pill-ok' }, data.spaceName(s.spaceId))),
    h('td', { class: 'num' }, num(prices.length)),
    h('td', { class: 'num' }, num(new Set(prices.map((r) => r.fields.productId)).size)),
    h('td', { class: 'nowrap' }, latest ? dayLabel(latest) : '–'),
    h('td', { class: 'muted nowrap' }, ago(s.fields.updatedAt)),
    h('td', { class: 'actions' }, !writable ? h('span', { class: 'muted small' }, 'View only') : state.deleted
      ? h('button', { type: 'button', class: 'btn btn-s', onClick: (e) => busy(e.currentTarget, async () => { await data.push([data.restore(s)]); toast('Restored'); ctx.rerender(); }) }, 'Restore')
      : h('div', { class: 'inline' },
        h('button', { type: 'button', class: 'btn btn-s', onClick: () => storeDialog(ctx, s) }, 'Edit'),
        h('button', { type: 'button', class: 'btn btn-s btn-danger', onClick: (e) => {
          if (!confirm(`Delete "${s.fields.name}"? Its ${prices.length} prices are hidden with it until you restore it.`)) return;
          busy(e.currentTarget, async () => { await data.push([data.remove(s)]); toast('Store deleted'); ctx.rerender(); });
        } }, 'Delete'))));
}

function storeDialog(ctx, s) {
  const { data } = ctx;
  const name = h('input', { type: 'text', required: true, maxlength: '200', value: s?.fields.name ?? '' });
  const category = h('input', { type: 'text', maxlength: '200', value: s?.fields.category ?? '', placeholder: 'Supermarket, pharmacy…' });
  const notes = h('textarea', { maxlength: '2000' });
  notes.value = s?.fields.notes ?? '';
  const spaces = data.writableSpaces();
  const space = select(spaces, data.personalId);
  return dialog(s ? 'Edit store' : 'New store', h('div', { class: 'stack' },
    field('Name', name), field('Type (optional)', category), field('Notes', notes),
    !s && spaces.length > 1 ? field('Space', space) : null), {
    submit: s ? 'Save' : 'Create',
    onSubmit: async () => {
      const fields = { name: name.value.trim(), category: category.value.trim() || null, notes: notes.value.trim() || null };
      if (!fields.name) throw new Error('A store needs a name.');
      if (s) {
        const diff = Object.fromEntries(Object.entries(fields).filter(([k, v]) => (s.fields[k] ?? null) !== v));
        if (Object.keys(diff).length) await data.push([data.edit(s, diff)]);
      } else {
        await data.push([data.create('store', space.value, { ...fields, parserId: null })]);
      }
      toast('Saved');
      ctx.rerender();
    },
  });
}
