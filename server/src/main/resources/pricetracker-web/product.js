// One product: details, tags and barcodes, its photo, current prices and the price history. Prices are append-only:
// "Add price" makes a new record, "Correct" edits one record, "Delete" soft-deletes one.
import { h, clear, field, select, ago, toast, busy, dialog, chipsInput } from './dom.js';
import { isLive, money, parseMoney, dayLabel, dayToInput, inputToDay, todayEpochDay, collator, compareRecords } from './data.js';
import { saveProduct, normaliseTag, normaliseCode } from './catalog.js';
import { moveDialog } from './products.js';

const SOURCES = { manual: 'Manual', receipt: 'Receipt', shopping: 'Shopping mode', review: 'Review', import: 'Import' };
const photoUrls = new Map(); // sha256 -> object URL, for the life of the tab

export async function render(ctx) {
  const { data, main, params } = ctx;
  const p = data.product(params[0]);
  if (!p) {
    main.append(h('a', { href: '#/products' }, '← Products'), h('div', { class: 'card empty' }, 'This product is not in your data (it may have been merged or moved away).'));
    return;
  }
  const f = p.fields;
  const writable = data.canWrite(p.spaceId);
  const live = isLive(p);

  main.append(
    h('a', { href: '#/products' }, '← Products'),
    h('div', { class: 'page-head' },
      h('div', {},
        h('div', { class: 'title-row' }, h('h1', {}, f.name || '(no name)'),
          h('span', { class: p.spaceId === data.personalId ? 'pill' : 'pill pill-ok' }, data.spaceName(p.spaceId)),
          live ? null : h('span', { class: 'pill pill-warn' }, 'Deleted'),
          writable ? null : h('span', { class: 'pill' }, 'View only')),
        h('p', {}, `Created ${dayLabel(Math.floor((f.createdAt ?? 0) / 86_400_000))} · changed ${ago(f.updatedAt)}${p.updatedBy ? ` by ${p.updatedBy}` : ''}`)),
      writable ? h('div', { class: 'inline' },
        live && data.writableSpaces().length > 1 ? h('button', { type: 'button', class: 'btn', onClick: () => moveDialog(ctx, [p]) }, 'Move to…') : null,
        live
          ? h('button', { type: 'button', class: 'btn btn-danger', onClick: (e) => {
            if (!confirm(`Delete "${f.name}"? Its prices are hidden with it. You can restore it from Products > Show deleted.`)) return;
            busy(e.currentTarget, async () => { await data.push([data.remove(p)]); toast('Product deleted'); ctx.go('#/products'); });
          } }, 'Delete product')
          : h('button', { type: 'button', class: 'btn btn-primary', onClick: (e) => busy(e.currentTarget, async () => { await data.push([data.restore(p)]); toast('Restored'); ctx.rerender(); }) }, 'Restore')) : null),
    h('div', { class: 'cols' },
      detailsForm(ctx, p, writable && live),
      h('div', { class: 'narrow stack' }, photoCard(ctx, p), currentCard(ctx, p))),
    history(ctx, p, writable && live),
  );
}

function detailsForm(ctx, p, writable) {
  const { data } = ctx;
  const f = p.fields;
  const input = (value, attrs = {}) => h('input', { type: 'text', value: value ?? '', disabled: !writable, ...attrs });
  const name = input(f.name, { required: true, maxlength: '200' });
  const brand = input(f.brand, { maxlength: '200' });
  const category = input(f.category, { maxlength: '200', list: 'product-categories' });
  const packSize = input(f.packSize ?? '', { inputmode: 'decimal' });
  const packUnit = input(f.packUnit, { maxlength: '20', placeholder: 'g, kg, ml, L, units…' });
  const perUnit = h('input', { type: 'checkbox', checked: !!f.pricedPerUnit, disabled: !writable });
  const favourite = h('input', { type: 'checkbox', checked: !!f.favourite, disabled: !writable });
  const notes = h('textarea', { disabled: !writable, maxlength: '2000' });
  notes.value = f.notes ?? '';
  const tags = chipsInput({ values: data.tags(p.id), label: 'Add a tag', placeholder: 'Add a tag', normalise: normaliseTag });
  const codes = chipsInput({ values: data.barcodes(p.id), label: 'Add a barcode', placeholder: 'Add a barcode', normalise: normaliseCode, code: true });
  if (!writable) [tags.el, codes.el].forEach((el) => el.querySelectorAll('input, button').forEach((c) => { c.disabled = true; }));
  const categories = h('datalist', { id: 'product-categories' },
    [...new Set(data.products().map((x) => x.fields.category).filter(Boolean))].sort(collator.compare).map((c) => h('option', { value: c })));

  const form = h('form', { class: 'card wide stack', onSubmit: (ev) => {
    ev.preventDefault();
    busy(ev.submitter, async () => {
      if (!name.value.trim()) throw new Error('A product needs a name.');
      const size = packSize.value.trim() ? Number(packSize.value.trim().replace(',', '.')) : null;
      if (size !== null && !(size > 0 && Number.isFinite(size))) throw new Error('Pack size must be a positive number.');
      // A barcode another product has moves here: say so first.
      const taken = codes.values().filter((c) => { const o = data.idx().barcodeOwner.get(c); return o && o.fields.productId !== p.id; });
      if (taken.length && !confirm(`${taken.join(', ')} ${taken.length === 1 ? 'belongs' : 'belong'} to another product. Move ${taken.length === 1 ? 'it' : 'them'} here?`)) return;
      const { changes } = saveProduct(data, p, {
        name: name.value.trim(), brand: brand.value.trim() || null, category: category.value.trim() || null,
        packSize: size, packUnit: packUnit.value.trim() || null, pricedPerUnit: perUnit.checked, favourite: favourite.checked,
        notes: notes.value.trim() || null,
      }, tags.values(), codes.values());
      if (!changes.length) { toast('Nothing changed'); return; }
      await data.push(changes);
      toast('Saved');
      ctx.rerender();
    });
  } },
    h('h2', {}, 'Details'),
    h('div', { class: 'grid2' },
      field('Name', name), field('Brand', brand), field('Category', category),
      h('div', { class: 'grid2' }, field('Pack size', packSize), field('Unit', packUnit))),
    categories,
    h('div', { class: 'inline' },
      h('label', { class: 'check-label' }, perUnit, 'Priced per unit (a price is for one kg, L, …)'),
      h('label', { class: 'check-label' }, favourite, 'Favourite')),
    h('div', { class: 'field' }, 'Tags', tags.el),
    h('div', { class: 'field' }, 'Barcodes', codes.el),
    field('Notes', notes),
    writable ? h('div', { class: 'form-actions' },
      h('button', { type: 'button', class: 'btn', onClick: () => ctx.rerender() }, 'Discard changes'),
      h('button', { type: 'submit', class: 'btn btn-primary' }, 'Save')) : null);
  return form;
}

function photoCard(ctx, p) {
  const { api, data } = ctx;
  const card = h('div', { class: 'card stack-s' }, h('h2', {}, 'Photo'));
  const ref = data.photo(p);
  if (!ref) {
    card.append(h('div', { class: 'photo-empty' }, 'No photo'), h('p', { class: 'muted small' }, 'Take product photos in the app.'));
    return card;
  }
  const img = h('img', { class: 'photo', alt: `Photo of ${p.fields.name}` });
  card.append(img);
  const cached = photoUrls.get(ref.sha256);
  if (cached) img.src = cached;
  else {
    api.blob(`/blobs/${ref.sha256}`).then((blob) => {
      const url = URL.createObjectURL(blob);
      photoUrls.set(ref.sha256, url);
      img.src = url;
    }).catch(() => img.replaceWith(h('div', { class: 'photo-empty' }, 'The photo is not on the server yet')));
  }
  return card;
}

function currentCard(ctx, p) {
  const { data } = ctx;
  const current = data.current(p.id);
  return h('div', { class: 'card' }, h('h2', {}, 'Current prices'),
    current.length === 0
      ? h('p', { class: 'muted' }, 'No price yet.')
      : h('div', {}, current.map((c, i) => h('div', { class: 'line' },
        h('span', {}, data.storeName(c.storeId), c.stale ? h('span', { class: 'stale' }, ` · ${todayEpochDay() - c.recordedOn} days old`) : null),
        h('span', { class: i === 0 ? 'strong' : '' }, money(c.cents, c.currency), c.isOffer ? h('span', { class: 'pill pill-warn' }, 'Offer') : null)))));
}

let historyStore = '';

function history(ctx, p, writable) {
  const { data } = ctx;
  const all = [...data.prices(p.id)].sort((a, b) => compareRecords(b, a));
  const stores = [...new Set(all.map((r) => r.fields.storeId))].map((id) => [id, data.storeName(id)]).sort((a, b) => collator.compare(a[1], b[1]));
  if (!stores.some(([id]) => id === historyStore)) historyStore = '';
  const body = h('tbody', {});
  const fill = () => clear(body, all.filter((r) => !historyStore || r.fields.storeId === historyStore).map((r) => {
    const f = r.fields;
    const by = [f.recordedBy, f.deviceName].filter(Boolean).join(' · ');
    return h('tr', {},
      h('td', { class: 'nowrap' }, dayLabel(f.recordedOn)),
      h('td', {}, data.storeName(f.storeId)),
      h('td', { class: 'num strong' }, money(f.cents, f.currency),
        f.isOffer ? h('span', { class: 'pill pill-warn' }, f.offerEnd != null ? `Offer until ${dayLabel(f.offerEnd)}` : 'Offer') : null),
      h('td', {}, SOURCES[f.source] ?? f.source ?? ''),
      h('td', { class: 'muted' }, by),
      h('td', { class: 'actions' }, writable ? h('div', { class: 'inline' },
        h('button', { type: 'button', class: 'btn btn-s', onClick: () => priceDialog(ctx, p, r) }, 'Correct'),
        h('button', { type: 'button', class: 'btn btn-s btn-danger', onClick: (e) => {
          if (!confirm(`Delete the ${money(f.cents, f.currency)} price of ${dayLabel(f.recordedOn)} at ${data.storeName(f.storeId)}?`)) return;
          busy(e.currentTarget, async () => { await data.push([data.remove(r)]); toast('Price deleted'); ctx.rerender(); });
        } }, 'Delete')) : null));
  }));
  fill();
  return h('section', { class: 'stack' },
    h('div', { class: 'spread' }, h('h2', {}, 'Price history'),
      h('div', { class: 'inline' },
        stores.length > 1 ? select([['', 'All stores'], ...stores], historyStore, { 'aria-label': 'Store', onChange: (e) => { historyStore = e.target.value; fill(); } }) : null,
        writable ? h('button', { type: 'button', class: 'btn btn-primary', onClick: () => priceDialog(ctx, p, null) }, 'Add price') : null)),
    h('div', { class: 'card card-flush' }, all.length === 0 ? h('div', { class: 'empty' }, 'No prices recorded.') : h('table', {},
      h('thead', {}, h('tr', {}, h('th', {}, 'Date'), h('th', {}, 'Store'), h('th', { class: 'num' }, 'Price'), h('th', {}, 'Source'), h('th', {}, 'Recorded by'),
        h('th', { class: 'actions' }, h('span', { class: 'sr-only' }, 'Actions')))),
      body)),
    h('p', { class: 'muted small' }, 'Prices are a history: "Add price" records a new one, "Correct" fixes a mistake in one record.'));
}

/** Add a price ([rec] null) or correct one. */
function priceDialog(ctx, p, rec) {
  const { data } = ctx;
  const f = rec?.fields ?? {};
  const stores = data.stores().map((s) => [s.id, s.fields.name]).sort((a, b) => collator.compare(a[1], b[1]));
  if (!rec && !stores.length) { toast('Add a store first (Stores).', 'error'); return; }
  const last = data.current(p.id)[0];
  const store = select(stores, f.storeId ?? last?.storeId ?? stores[0]?.[0], { disabled: !!rec });
  const price = h('input', { type: 'text', inputmode: 'decimal', required: true, value: rec ? (f.cents / 100).toFixed(2) : '', placeholder: '0.00' });
  const day = h('input', { type: 'date', required: true, value: dayToInput(f.recordedOn ?? todayEpochDay()) });
  const offer = h('input', { type: 'checkbox', checked: !!f.isOffer });
  const end = h('input', { type: 'date', value: f.offerEnd != null ? dayToInput(f.offerEnd) : '' });
  const endField = field('Offer ends (optional)', end);
  endField.hidden = !offer.checked;
  offer.addEventListener('change', () => { endField.hidden = !offer.checked; });
  const currency = f.currency ?? data.currency;
  return dialog(rec ? 'Correct price' : `Add a price for ${p.fields.name}`, h('div', { class: 'stack' },
    rec ? h('p', { class: 'muted' }, `At ${data.storeName(f.storeId)}. To change the store, delete this price and add a new one.`) : field('Store', store),
    h('div', { class: 'grid2' }, field(`Price (${currency})${p.fields.pricedPerUnit && p.fields.packUnit ? ` per ${p.fields.packUnit}` : ''}`, price), field('Date', day)),
    h('label', { class: 'check-label' }, offer, 'This is an offer'),
    endField), {
    onSubmit: async () => {
      const cents = parseMoney(price.value);
      if (cents == null) throw new Error('Enter a price like 1.25.');
      const recordedOn = inputToDay(day.value);
      if (recordedOn == null) throw new Error('Enter a date.');
      if (recordedOn > todayEpochDay() + 1) throw new Error('The date is in the future.');
      const offerEnd = offer.checked ? inputToDay(end.value) : null;
      if (offerEnd != null && offerEnd < recordedOn) throw new Error('The offer cannot end before the price date.');
      const fields = { cents, recordedOn, isOffer: offer.checked, offerEnd };
      if (rec) {
        const diff = Object.fromEntries(Object.entries(fields).filter(([k, v]) => (f[k] ?? null) !== v));
        if (!Object.keys(diff).length) return;
        await data.push([data.edit(rec, diff)]);
        toast('Price corrected');
      } else {
        await data.push([data.create('price', p.spaceId, {
          productId: p.id, storeId: store.value, currency, ...fields, packSize: null, source: 'manual', recordedBy: null, deviceName: 'Web',
        })]);
        toast('Price added');
      }
      ctx.rerender();
    },
  });
}
