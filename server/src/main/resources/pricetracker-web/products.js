// Products: every product in the personal space and the households, with search, filters, bulk actions and CSV.
import { h, clear, field, select, num, bytes, ago, toast, busy, dialog, download, chipsInput } from './dom.js';
import { collator, matchesQuery, money, plainMoney, isLive } from './data.js';
import { saveProduct, bulkTags, normaliseTag } from './catalog.js';

const PAGE = 50;
// Kept while the tab is open, so coming back from a product keeps the search, filters and selection.
const state = { q: '', space: '', category: '', tag: '', deleted: false, sort: 'name', page: 0, selected: new Set() };

export async function render(ctx) {
  const { data, main, query } = ctx;
  if (query.get('space')) { state.space = query.get('space'); state.page = 0; }

  const results = h('div', { class: 'stack' });
  const usage = data.usage;
  const live = data.products();
  const photos = live.filter((p) => data.photo(p)).length;
  const records = [...data.records.values()].filter((r) => data.mySpaceIds().has(r.spaceId) && isLive(r)).length;

  const spaceOptions = [['', 'All spaces'], ...data.writableSpaces(), ...data.households().filter((s) => !data.canWrite(s.id)).map((s) => [s.id, `${s.name} (view only)`])];
  const categories = [...new Set(live.map((p) => p.fields.category).filter(Boolean))].sort(collator.compare);
  const tags = [...new Set(live.flatMap((p) => data.tags(p.id)))].sort(collator.compare);

  const search = h('input', { type: 'search', value: state.q, placeholder: 'Name, brand or barcode', onInput: (e) => { state.q = e.target.value; state.page = 0; update(); } });
  const onSel = (key) => (e) => { state[key] = e.target.value; state.page = 0; update(); };

  main.append(
    h('div', { class: 'page-head' },
      h('div', {}, h('h1', {}, 'Products'),
        h('p', {}, 'Everything your phones have synced, in your personal space and your households. Changes here reach your phones on their next sync.')),
      h('div', { class: 'inline' },
        h('button', { type: 'button', class: 'btn', onClick: () => exportCsv(data) }, 'Export CSV'),
        h('button', { type: 'button', class: 'btn btn-primary', onClick: () => newProduct(ctx) }, 'New product'))),
    h('div', { class: 'tiles' },
      usage ? h('div', { class: 'card tile' },
        h('div', { class: 'label' }, 'Storage used'),
        h('div', { class: 'value' }, bytes(usage.usedBytes)),
        h('div', { class: 'tile-note' }, usage.quotaBytes > 0 ? `of ${bytes(usage.quotaBytes)}` : 'no limit'),
        usage.quotaBytes > 0 ? h('div', { class: usage.usedBytes >= usage.quotaBytes ? 'bar warn' : 'bar' }, barFill(usage.usedBytes / usage.quotaBytes)) : null) : null,
      h('div', { class: 'card tile' }, h('div', { class: 'label' }, 'Products'), h('div', { class: 'value' }, num(live.length)),
        h('div', { class: 'tile-note' }, `${num(photos)} with a photo`)),
      h('div', { class: 'card tile' }, h('div', { class: 'label' }, 'Records'), h('div', { class: 'value' }, num(records)),
        h('div', { class: 'tile-note' }, 'Products, prices, lists, purchases…'))),
    h('div', { class: 'filters' },
      h('label', { class: 'field field-grow' }, 'Search', search),
      field('Space', select(spaceOptions, state.space, { onChange: onSel('space') })),
      field('Category', select([['', 'All categories'], ...categories.map((c) => [c, c])], state.category, { onChange: onSel('category') })),
      tags.length ? field('Tag', select([['', 'All tags'], ...tags.map((t) => [t, t])], state.tag, { onChange: onSel('tag') })) : null,
      field('Sort', select([['name', 'Name'], ['price', 'Best price'], ['updated', 'Recently changed']], state.sort, { onChange: onSel('sort') })),
      h('label', { class: 'check-label' }, h('input', { type: 'checkbox', checked: state.deleted, onChange: (e) => { state.deleted = e.target.checked; state.selected.clear(); state.page = 0; update(); } }), 'Show deleted')),
    results,
  );

  function visible() {
    const list = data.products({ deleted: state.deleted }).filter((p) =>
      (!state.space || p.spaceId === state.space) &&
      (!state.category || p.fields.category === state.category) &&
      (!state.tag || data.tags(p.id).includes(state.tag)) &&
      matchesQuery(state.q, p.fields.name, p.fields.brand, ...data.barcodes(p.id)));
    const byName = (a, b) => collator.compare(a.fields.name ?? '', b.fields.name ?? '');
    if (state.sort === 'price') {
      // Unpriced last.
      list.sort((a, b) => ((data.headline(a.id)?.cents ?? Infinity) - (data.headline(b.id)?.cents ?? Infinity)) || byName(a, b));
    } else if (state.sort === 'updated') {
      list.sort((a, b) => (b.fields.updatedAt ?? 0) - (a.fields.updatedAt ?? 0));
    } else {
      list.sort(byName);
    }
    return list;
  }

  function update() {
    const list = visible();
    const ids = new Set(list.map((p) => p.id));
    // A bulk action reaches only visible rows.
    for (const id of [...state.selected]) if (!ids.has(id)) state.selected.delete(id);
    const pages = Math.max(1, Math.ceil(list.length / PAGE));
    state.page = Math.min(state.page, pages - 1);
    const shown = list.slice(state.page * PAGE, state.page * PAGE + PAGE);
    const allShown = shown.length > 0 && shown.every((p) => state.selected.has(p.id));

    clear(results,
      state.selected.size ? selectionBar(ctx, list, update) : null,
      h('div', { class: 'card card-flush' },
        list.length === 0
          ? h('div', { class: 'empty' }, state.deleted ? 'No deleted products.' : live.length ? 'No product matches.' : 'No products yet. Add one here, or sync your phone.')
          : h('table', {},
            h('thead', {}, h('tr', {},
              h('th', { class: 'check' }, h('input', { type: 'checkbox', 'aria-label': 'Select all on this page', checked: allShown, onChange: (e) => {
                shown.forEach((p) => (e.target.checked ? state.selected.add(p.id) : state.selected.delete(p.id)));
                update();
              } })),
              h('th', {}, 'Product'), h('th', {}, 'Space'), h('th', {}, 'Category'), h('th', { class: 'num' }, 'Best price'), h('th', {}, 'Where'), h('th', {}, 'Changed'))),
            h('tbody', {}, shown.map((p) => row(ctx, p, update)))),
        list.length > PAGE ? h('div', { class: 'table-foot' },
          h('span', {}, `${num(state.page * PAGE + 1)}–${num(state.page * PAGE + shown.length)} of ${num(list.length)}`),
          h('div', { class: 'inline' },
            h('button', { type: 'button', class: 'btn btn-s', disabled: state.page === 0, onClick: () => { state.page--; update(); } }, 'Previous'),
            h('button', { type: 'button', class: 'btn btn-s', disabled: state.page >= pages - 1, onClick: () => { state.page++; update(); } }, 'Next')))
          : h('div', { class: 'table-foot' }, h('span', {}, `${num(list.length)} ${list.length === 1 ? 'product' : 'products'}`))));
  }
  update();
}

function barFill(ratio) {
  const fill = h('div', {});
  fill.style.width = `${Math.min(100, Math.round(ratio * 100))}%`;
  return fill;
}

function spacePill(data, spaceId) {
  return h('span', { class: spaceId === data.personalId ? 'pill' : 'pill pill-ok' }, data.spaceName(spaceId));
}

function row(ctx, p, update) {
  const { data } = ctx;
  const best = data.headline(p.id);
  const selected = state.selected.has(p.id);
  const sub = [p.fields.brand, p.fields.packSize ? `${p.fields.packSize} ${p.fields.packUnit ?? ''}`.trim() : null, data.tags(p.id).join(', ')].filter(Boolean).join(' · ');
  return h('tr', { class: [selected ? 'selected' : '', state.deleted ? 'deleted' : ''].join(' ') },
    h('td', { class: 'check' }, h('input', { type: 'checkbox', 'aria-label': `Select ${p.fields.name}`, checked: selected, onChange: (e) => {
      if (e.target.checked) state.selected.add(p.id); else state.selected.delete(p.id);
      update();
    } })),
    h('td', {}, h('div', { class: 'cell-title' }, h('a', { href: `#/products/${p.id}` }, p.fields.name || '(no name)'), sub ? h('span', { class: 'muted small' }, sub) : null)),
    h('td', {}, spacePill(data, p.spaceId)),
    h('td', {}, p.fields.category ?? ''),
    h('td', { class: 'num strong' }, best ? money(best.cents, best.currency) : h('span', { class: 'muted' }, 'No price'),
      best?.isOffer ? h('span', { class: 'pill pill-warn' }, 'Offer') : null),
    h('td', {}, best ? data.storeName(best.storeId) : ''),
    h('td', { class: 'muted nowrap' }, ago(p.fields.updatedAt)));
}

function selectionBar(ctx, list, update) {
  const { data } = ctx;
  const ids = [...state.selected];
  const recs = ids.map((id) => data.product(id)).filter(Boolean);
  const writable = recs.filter((r) => data.canWrite(r.spaceId));
  const run = (btn, fn) => busy(btn, async () => { await fn(); ctx.rerender(); });
  const bar = h('div', { class: 'selection-bar' }, h('strong', {}, `${ids.length} selected`),
    writable.length < recs.length ? h('span', { class: 'small' }, `(${recs.length - writable.length} view only)`) : null,
    h('span', { class: 'grow' }),
    h('button', { type: 'button', class: 'btn btn-s', onClick: () => { state.selected.clear(); update(); } }, 'Clear'));
  if (state.deleted) {
    bar.append(h('button', { type: 'button', class: 'btn btn-s', onClick: (e) => run(e.currentTarget, async () => {
      await data.push(writable.map((r) => data.restore(r)));
      toast(`Restored ${writable.length}`);
      state.selected.clear();
    }) }, 'Restore'));
    return bar;
  }
  bar.append(
    h('button', { type: 'button', class: 'btn btn-s', onClick: () => editTagsDialog(ctx, writable) }, 'Edit tags'),
    h('button', { type: 'button', class: 'btn btn-s', onClick: () => categoryDialog(ctx, writable) }, 'Set category'),
    h('button', { type: 'button', class: 'btn btn-s', onClick: () => moveDialog(ctx, writable) }, 'Move to…'),
    h('button', { type: 'button', class: 'btn btn-s btn-danger', onClick: (e) => {
      if (!confirm(`Delete ${writable.length} ${writable.length === 1 ? 'product' : 'products'}? Their prices are hidden with them. You can restore them under "Show deleted".`)) return;
      run(e.currentTarget, async () => {
        await data.push(writable.map((r) => data.remove(r)));
        toast(`Deleted ${writable.length}`);
        state.selected.clear();
      });
    } }, 'Delete'));
  return bar;
}

function editTagsDialog(ctx, recs) {
  const { data } = ctx;
  const add = chipsInput({ values: [], label: 'Tags to add', placeholder: 'Type a tag, then Enter', normalise: normaliseTag });
  const present = [...new Set(recs.flatMap((r) => data.tags(r.id)))].sort(collator.compare);
  const remove = present.map((t) => h('label', { class: 'check-label' }, h('input', { type: 'checkbox', value: t }), t));
  return dialog(`Tags of ${recs.length} ${recs.length === 1 ? 'product' : 'products'}`, h('div', { class: 'stack' },
    h('div', { class: 'field' }, 'Add', add.el),
    present.length ? h('fieldset', { class: 'stack-s' }, h('legend', { class: 'field' }, 'Remove'), h('div', { class: 'inline' }, remove)) : null,
  ), {
    onSubmit: async () => {
      const rm = remove.map((l) => l.firstChild).filter((c) => c.checked).map((c) => c.value);
      await data.push(bulkTags(data, recs.map((r) => r.id), add.values(), rm));
      toast('Tags saved');
      ctx.rerender();
    },
  });
}

function categoryDialog(ctx, recs) {
  const { data } = ctx;
  const input = h('input', { type: 'text', list: 'categories', maxlength: '200' });
  const options = h('datalist', { id: 'categories' }, [...new Set(data.products().map((p) => p.fields.category).filter(Boolean))].map((c) => h('option', { value: c })));
  return dialog('Set category', h('div', { class: 'stack' }, field('Category (empty to clear)', input), options), {
    onSubmit: async () => {
      const cat = input.value.trim() || null;
      await data.push(recs.filter((r) => (r.fields.category ?? null) !== cat).map((r) => data.edit(r, { category: cat })));
      toast('Category saved');
      ctx.rerender();
    },
  });
}

/** Moves products into a household (or back to personal). The server moves their prices, barcodes and tags along. */
export function moveDialog(ctx, recs, after) {
  const { data } = ctx;
  const targets = data.writableSpaces();
  if (targets.length < 2) { toast('You have no household to move to. Create one under Households.', 'error'); return; }
  const to = select(targets, targets.find(([id]) => recs.some((r) => r.spaceId !== id))?.[0] ?? targets[0][0]);
  return dialog(`Move ${recs.length === 1 ? `"${recs[0].fields.name}"` : `${recs.length} products`}`, h('div', { class: 'stack' },
    field('To', to),
    h('p', { class: 'note' }, 'Prices, barcodes, tags and receipt names move with each product, and the stores its prices are from come along. Everyone in a household sees and can edit what is in it.')), {
    submit: 'Move',
    onSubmit: async () => {
      const moving = recs.filter((r) => r.spaceId !== to.value);
      await data.push(moving.map((r) => data.move(r, to.value)));
      toast(`Moved ${moving.length} to ${data.spaceName(to.value)}`);
      state.selected.clear();
      if (after) after(); else ctx.rerender();
    },
  });
}

function newProduct(ctx) {
  const { data } = ctx;
  const name = h('input', { type: 'text', required: true, maxlength: '200' });
  const brand = h('input', { type: 'text', maxlength: '200' });
  const category = h('input', { type: 'text', maxlength: '200' });
  const space = select(data.writableSpaces(), state.space && data.canWrite(state.space) ? state.space : data.personalId);
  return dialog('New product', h('div', { class: 'stack' },
    field('Name', name), h('div', { class: 'grid2' }, field('Brand', brand), field('Category', category)),
    data.writableSpaces().length > 1 ? field('Space', space) : null), {
    submit: 'Create',
    onSubmit: async () => {
      if (!name.value.trim()) throw new Error('A product needs a name.');
      const { id, changes } = saveProduct(data, null, {
        name: name.value.trim(), brand: brand.value.trim() || null, category: category.value.trim() || null,
      }, [], [], space.value);
      await data.push(changes);
      ctx.go(`#/products/${id}`);
    },
  });
}

/** CSV like the app's CsvExporter: "." decimals, ISO dates, and text cells that could run as a formula get a "'". */
function exportCsv(data) {
  const cell = (v) => {
    let s = v == null ? '' : String(v);
    if (/^[=+\-@]/.test(s)) s = `'${s}`;
    return /[",\n\r]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
  };
  const rows = [['name', 'brand', 'category', 'pack_size', 'pack_unit', 'space', 'tags', 'barcodes', 'best_price', 'currency', 'store', 'price_date']];
  for (const p of data.products().sort((a, b) => collator.compare(a.fields.name ?? '', b.fields.name ?? ''))) {
    const best = data.headline(p.id);
    rows.push([p.fields.name, p.fields.brand, p.fields.category, p.fields.packSize, p.fields.packUnit, data.spaceName(p.spaceId),
      data.tags(p.id).join(' '), data.barcodes(p.id).join(' '), plainMoney(best?.cents), best?.currency,
      best ? data.storeName(best.storeId) : '', best ? new Date(best.recordedOn * 86_400_000).toISOString().slice(0, 10) : '']);
  }
  const csv = rows.map((r) => r.map(cell).join(',')).join('\r\n');
  download(new Blob([csv], { type: 'text/csv' }), `products-${new Date().toISOString().slice(0, 10)}.csv`);
}
