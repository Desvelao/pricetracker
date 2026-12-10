// Product edits as push changes, following the app's CatalogRepository rules: tags are trimmed and lower case,
// tags and barcodes are diffed against the full wanted set (removed rows are soft-deleted, a returning value revives
// its old row), and a barcode belongs to one product (saving moves it from any other product).

import { isLive } from './data.js';

export const normaliseTag = (s) => String(s ?? '').trim().toLowerCase();
export const normaliseCode = (s) => String(s ?? '').trim();

const PRODUCT_FIELDS = ['name', 'brand', 'category', 'packSize', 'packUnit', 'pricedPerUnit', 'favourite', 'notes'];

/**
 * Changes that save a product. [rec] is null for a new one (created in [spaceId]). [fields] holds PRODUCT_FIELDS;
 * [tags] and [codes] are the full wanted sets. Returns { id, changes }.
 */
export function saveProduct(data, rec, fields, tags, codes, spaceId) {
  const changes = [];
  let id;
  let space;
  if (!rec) {
    const c = data.create('product', spaceId, {
      name: fields.name, brand: fields.brand ?? null, packSize: fields.packSize ?? null, packUnit: fields.packUnit ?? null,
      category: fields.category ?? null, notes: fields.notes ?? null, favourite: !!fields.favourite, photoUpdatedAt: null,
      mergedInto: null, pricedPerUnit: !!fields.pricedPerUnit,
    });
    changes.push(c);
    id = c.id;
    space = spaceId;
  } else {
    id = rec.id;
    space = rec.spaceId;
    const diff = {};
    for (const k of PRODUCT_FIELDS) if (k in fields && (rec.fields[k] ?? null) !== (fields[k] ?? null)) diff[k] = fields[k] ?? null;
    if (Object.keys(diff).length) changes.push(data.edit(rec, diff));
  }
  changes.push(...setDiff(data, 'tag', 'tag', id, space, [...new Set(tags.map(normaliseTag).filter(Boolean))]));
  changes.push(...barcodeChanges(data, id, space, [...new Set(codes.map(normaliseCode).filter(Boolean))]));
  return { id, changes };
}

/** Tag rows of [productId] (key field [key]) made to match [wanted]. */
function setDiff(data, type, key, productId, spaceId, wanted) {
  const rows = (type === 'tag' ? data.idx().tagsByProduct : data.idx().barcodesByProduct).get(productId) || [];
  const changes = [];
  const want = new Set(wanted);
  for (const r of rows) if (isLive(r) && !want.has(r.fields[key])) changes.push(data.remove(r));
  for (const v of want) {
    if (rows.some((r) => isLive(r) && r.fields[key] === v)) continue;
    const old = rows.find((r) => r.fields[key] === v);
    changes.push(old ? data.restore(old) : data.create(type, spaceId, { productId, [key]: v }));
  }
  return changes;
}

function barcodeChanges(data, productId, spaceId, wanted) {
  const own = new Set(data.barcodes(productId));
  const changes = [];
  const rest = [];
  for (const code of wanted) {
    const other = data.idx().barcodeOwner.get(code);
    // A code another product has moves here (its row, into this product's space); the rest are diffed as usual.
    if (!own.has(code) && other && other.fields.productId !== productId) changes.push({ ...data.edit(other, { productId }), spaceId });
    else rest.push(code);
  }
  return [...changes, ...setDiff(data, 'barcode', 'code', productId, spaceId, rest)];
}

/** Adds [add] and removes [remove] on every product of [ids] (ProductBulkEditor.editTags). */
export function bulkTags(data, ids, add, remove) {
  const changes = [];
  for (const id of ids) {
    const rec = data.product(id);
    if (!rec) continue;
    const now = new Set(data.tags(id));
    add.map(normaliseTag).filter(Boolean).forEach((t) => now.add(t));
    remove.map(normaliseTag).forEach((t) => now.delete(t));
    changes.push(...setDiff(data, 'tag', 'tag', id, rec.spaceId, [...now]));
  }
  return changes;
}

/** Changes that copy a feed product into this user's products, with a link that includes its prices (FeedImport). */
export function addFromFeed(data, remote, author) {
  const f = remote.rec.fields;
  const fields = {
    name: String(f.name ?? '').slice(0, 200), brand: f.brand ?? null, category: f.category ?? null, packSize: f.packSize ?? null,
    packUnit: f.packUnit ?? null, pricedPerUnit: !!f.pricedPerUnit, favourite: false, notes: null,
  };
  // Barcodes another of this user's products has stay with it.
  const codes = remote.barcodes.filter((c) => !data.idx().barcodeOwner.has(c));
  const { id, changes } = saveProduct(data, null, fields, [], codes, data.personalId);
  changes.push(link(data, id, data.personalId, remote.rec.id, author, true));
  return { id, changes };
}

export function link(data, localProductId, spaceId, remoteProductId, author, included) {
  return data.create('product_link', spaceId, { localProductId, sourceUser: author, remoteProductId, included });
}
