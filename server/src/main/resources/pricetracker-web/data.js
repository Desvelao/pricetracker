// The user's records, pulled through synckit like a phone does, and the changes this page pushes back. Payloads are
// the app's backup rows (docs/synckit-app.md): every row has id, createdAt, updatedAt and deletedAt; a delete is a
// soft delete (deletedAt set), and every edit sets a new updatedAt so backup merges and phones see it.

const DAY = 86_400_000;
export const STALE_DAYS = 60;
const PUSH_CHUNK = 500;
const PULL_LIMIT = 1000;

// ---- small pure helpers ------------------------------------------------------------------------------------------

/** Today as an epoch day in the browser's time zone (price dates are epoch days). */
export function todayEpochDay() {
  const d = new Date();
  return Math.floor(Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()) / DAY);
}
/** Epoch day -> yyyy-mm-dd (for <input type=date>). */
export const dayToInput = (day) => new Date(day * DAY).toISOString().slice(0, 10);
/** yyyy-mm-dd -> epoch day, or null. */
export function inputToDay(s) {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s || '');
  return m ? Math.floor(Date.UTC(+m[1], +m[2] - 1, +m[3]) / DAY) : null;
}
export const dayLabel = (day) => (day == null ? '–' : new Date(day * DAY).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' }));

/** Lower case, without accents: the app's TextSearch. */
export const norm = (s) => String(s ?? '').normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();
/** Every word of [query] appears in one of [texts]. */
export function matchesQuery(query, ...texts) {
  const words = norm(query).split(/\s+/).filter(Boolean);
  if (!words.length) return true;
  const hay = texts.map(norm).join('\n');
  return words.every((w) => hay.includes(w));
}
export const collator = new Intl.Collator(undefined, { sensitivity: 'base', numeric: true });

export function money(cents, currency) {
  if (cents == null) return '–';
  try {
    return new Intl.NumberFormat(undefined, { style: 'currency', currency: currency || 'EUR' }).format(cents / 100);
  } catch (_) {
    return `${(cents / 100).toFixed(2)} ${currency || ''}`.trim();
  }
}
/** "1,25", "1.25", "€ 3" -> cents; null when it is not a positive amount with at most two decimals. */
export function parseMoney(text) {
  const t = String(text ?? '').replace(/[\s€$£]/g, '').replace(',', '.');
  if (!/^\d{1,9}(\.\d{1,2})?$/.test(t)) return null;
  const cents = Math.round(parseFloat(t) * 100);
  return cents > 0 ? cents : null;
}
/** A decimal for CSV: "." whatever the locale. */
export const plainMoney = (cents) => (cents == null ? '' : (cents / 100).toFixed(2));

export const isLive = (rec) => !!rec && !rec.deleted && (rec.fields.deletedAt ?? null) === null;

function uuid() {
  if (crypto.randomUUID) return crypto.randomUUID();
  const b = crypto.getRandomValues(new Uint8Array(16));
  b[6] = (b[6] & 0x0f) | 0x40; b[8] = (b[8] & 0x3f) | 0x80;
  const x = [...b].map((v) => v.toString(16).padStart(2, '0')).join('');
  return `${x.slice(0, 8)}-${x.slice(8, 12)}-${x.slice(12, 16)}-${x.slice(16, 20)}-${x.slice(20)}`;
}

/** An offer stops counting after its end date (PriceResolver.isActive). */
const isActive = (f, today) => !(f.isOffer && f.offerEnd != null && f.offerEnd < today);

/**
 * The current price at each store for one product's live records: the latest active record per store, cheapest
 * first (PriceResolver.currentByStore).
 */
export function currentByStore(prices, today = todayEpochDay()) {
  const latest = new Map();
  for (const r of prices) {
    const f = r.fields;
    if (!isActive(f, today)) continue;
    const best = latest.get(f.storeId);
    if (!best || compareRecords(r, best) > 0) latest.set(f.storeId, r);
  }
  return [...latest.values()].map((r) => ({
    storeId: r.fields.storeId, cents: r.fields.cents, currency: r.fields.currency, recordedOn: r.fields.recordedOn,
    isOffer: !!r.fields.isOffer, offerEnd: r.fields.isOffer ? r.fields.offerEnd ?? null : null, record: r,
    stale: today - r.fields.recordedOn > STALE_DAYS,
  })).sort((a, b) => a.cents - b.cents || b.recordedOn - a.recordedOn || String(a.storeId).localeCompare(String(b.storeId)));
}
/** Newer record first: recordedOn, then createdAt, then id. */
export function compareRecords(a, b) {
  return (a.fields.recordedOn - b.fields.recordedOn) || ((a.fields.createdAt ?? 0) - (b.fields.createdAt ?? 0)) || String(a.id).localeCompare(String(b.id));
}

/** Types whose records can move into a household ("Move all my data here"); feed_rule stays personal. */
const MOVABLE = new Set(['product', 'store', 'price', 'barcode', 'tag', 'list', 'item', 'purchase', 'purchase_line', 'alias', 'parser', 'product_link']);

// ---- the store -----------------------------------------------------------------------------------------------------

export class Data {
  constructor(api) {
    this.api = api;
    this.records = new Map();
    this.cursor = 0;
    this.spaces = [];
    this.usage = null;
    this.version = 0;
    this.cache = null;
    this.listeners = new Set();
  }

  onChange(fn) { this.listeners.add(fn); return () => this.listeners.delete(fn); }
  touch() { this.version++; this.cache = null; this.listeners.forEach((fn) => fn()); }

  get me() { return this.api.username; }
  get personalId() { return this.api.personalSpaceId; }

  // ---- loading ----

  async load() {
    this.records.clear();
    this.cursor = 0;
    await this.loadSpaces();
    await this.pull();
    await this.loadUsage();
  }

  /** New records since the last pull, the space list and the usage. */
  async refresh() {
    await this.loadSpaces();
    await this.pull();
    await this.loadUsage();
  }

  async loadSpaces() {
    const res = await this.api.get('/sync/spaces');
    this.spaces = res.spaces;
    this.touch();
  }

  async loadUsage() {
    try { this.usage = await this.api.get('/me/usage'); } catch (_) { this.usage = null; }
    this.touch();
  }

  async pull() {
    let since = this.cursor;
    for (;;) {
      const res = await this.api.get(`/sync/pull?since=${since}&limit=${PULL_LIMIT}`);
      res.records.forEach((r) => this.apply(r));
      since = res.next;
      if (!res.hasMore) break;
    }
    this.cursor = since;
    this.touch();
  }

  /** Everything in one space from the start: after following a feed or joining a household, older records too. */
  async pullSpace(spaceId) {
    let since = 0;
    for (;;) {
      const res = await this.api.get(`/sync/pull?since=${since}&limit=${PULL_LIMIT}&space=${encodeURIComponent(spaceId)}`);
      res.records.forEach((r) => this.apply(r));
      since = res.next;
      if (!res.hasMore) break;
    }
    this.touch();
  }

  apply(rec) {
    const key = `${rec.type}/${rec.id}`;
    const old = this.records.get(key);
    if (old && old.serverSeq > rec.serverSeq) return;
    if (rec.deleted) {
      // A record that moved to another space leaves a tombstone in the old one: keep the live copy.
      if (!old || old.spaceId === rec.spaceId) this.records.delete(key);
    } else {
      this.records.set(key, rec);
    }
  }

  /** Forgets a space's records (left, deleted or unfollowed). */
  dropSpace(spaceId) {
    for (const [k, r] of this.records) if (r.spaceId === spaceId) this.records.delete(k);
    this.touch();
  }

  // ---- spaces ----

  space(id) { return this.spaces.find((s) => s.id === id) ?? null; }
  spaceName(id) {
    if (id === this.personalId) return 'Personal';
    return this.space(id)?.name ?? 'Unknown space';
  }
  canWrite(spaceId) {
    if (spaceId === this.personalId) return true;
    const role = this.space(spaceId)?.role;
    return role === 'owner' || role === 'editor';
  }

  /** Feed spaces: followed, published, or the target of this user's feed rules (the phone's Spaces.refresh). */
  isFeed(s) {
    if (!s || s.kind !== 'shared') return false;
    return (s.subscribed && !s.role) || s.feedVisibility !== 'none' || this.idx().ruleFeedIds.has(s.id);
  }
  households() { return this.spaces.filter((s) => s.kind === 'shared' && !this.isFeed(s)).sort((a, b) => collator.compare(a.name, b.name)); }
  /** This account's feeds (it can own several), by name. */
  myFeeds() { return this.spaces.filter((s) => s.kind === 'shared' && s.owner === this.me && this.isFeed(s)).sort((a, b) => collator.compare(a.name, b.name)); }
  followedFeeds() { return this.spaces.filter((s) => this.isFeed(s) && s.owner !== this.me && (s.subscribed || s.role)); }
  /** The personal space and households: where "my data" lives. */
  mySpaceIds() { return new Set([this.personalId, ...this.households().map((s) => s.id)]); }
  /** Spaces a new record or a move can go to. */
  writableSpaces() { return [[this.personalId, 'Personal'], ...this.households().filter((s) => this.canWrite(s.id)).map((s) => [s.id, s.name])]; }

  // ---- indexes (rebuilt after every change) ----

  idx() {
    if (this.cache) return this.cache;
    const ruleFeedIds = new Set();
    const rules = [];
    for (const r of this.records.values()) {
      if (r.type === 'feed_rule' && isLive(r)) { rules.push(r); if (r.fields.feedSpaceId) ruleFeedIds.add(r.fields.feedSpaceId); }
    }
    // Set early: isFeed (through mySpaceIds) needs ruleFeedIds while the rest is built.
    this.cache = { ruleFeedIds, rules };
    const mine = this.mySpaceIds();
    const byType = {};
    const feeds = new Map();
    for (const r of this.records.values()) {
      if (mine.has(r.spaceId)) (byType[r.type] ||= []).push(r);
      else if (r.type !== 'feed_rule') {
        if (!feeds.has(r.spaceId)) feeds.set(r.spaceId, {});
        (feeds.get(r.spaceId)[r.type] ||= []).push(r);
      }
    }
    const products = new Map((byType.product || []).map((r) => [r.id, r]));
    const stores = new Map((byType.store || []).map((r) => [r.id, r]));
    const group = (list, key, keep = () => true) => {
      const m = new Map();
      for (const r of list || []) if (keep(r)) { const k = r.fields[key]; if (!m.has(k)) m.set(k, []); m.get(k).push(r); }
      return m;
    };
    // Price queries join live products and stores: deleting either hides its records.
    const pricesByProduct = group(byType.price, 'productId', (r) => isLive(r) && isLive(stores.get(r.fields.storeId)));
    const pricesByStore = group(byType.price, 'storeId', (r) => isLive(r) && isLive(products.get(r.fields.productId)));
    const currencies = new Map();
    for (const r of byType.price || []) if (isLive(r) && r.fields.currency) currencies.set(r.fields.currency, (currencies.get(r.fields.currency) || 0) + 1);
    const barcodeOwner = new Map();
    for (const r of byType.barcode || []) if (isLive(r) && isLive(products.get(r.fields.productId))) barcodeOwner.set(String(r.fields.code).trim(), r);
    Object.assign(this.cache, {
      byType, products, stores, pricesByProduct, pricesByStore, barcodeOwner, feeds,
      tagsByProduct: group(byType.tag, 'productId'),
      barcodesByProduct: group(byType.barcode, 'productId'),
      links: (byType.product_link || []).filter(isLive),
      currency: [...currencies.entries()].sort((a, b) => b[1] - a[1])[0]?.[0] ?? 'EUR',
      current: new Map(),
    });
    return this.cache;
  }

  products({ deleted = false } = {}) { return [...this.idx().products.values()].filter((r) => (deleted ? !isLive(r) && !r.deleted && !r.fields.mergedInto : isLive(r))); }
  stores({ deleted = false } = {}) { return [...this.idx().stores.values()].filter((r) => (deleted ? !isLive(r) && !r.deleted : isLive(r))); }
  product(id) { return this.idx().products.get(id) ?? null; }
  store(id) { return this.idx().stores.get(id) ?? null; }
  storeName(id) { return this.idx().stores.get(id)?.fields.name ?? 'Unknown store'; }
  tags(productId) { return (this.idx().tagsByProduct.get(productId) || []).filter(isLive).map((r) => r.fields.tag).sort(collator.compare); }
  barcodes(productId) { return (this.idx().barcodesByProduct.get(productId) || []).filter(isLive).map((r) => r.fields.code); }
  prices(productId) { return this.idx().pricesByProduct.get(productId) || []; }
  current(productId) {
    const c = this.idx().current;
    if (!c.has(productId)) c.set(productId, currentByStore(this.prices(productId)));
    return c.get(productId);
  }
  headline(productId) { return this.current(productId)[0] ?? null; }
  get currency() { return this.idx().currency; }
  photo(rec) { return (rec.attachments || []).find((a) => a.name === 'photo') ?? null; }

  // ---- feeds ----

  rules(feedSpaceId) { return this.idx().rules.filter((r) => r.fields.feedSpaceId === feedSpaceId); }

  /** A feed's catalogue: live products with barcodes and current prices, stores by id. */
  feedCatalog(spaceId) {
    const t = this.idx().feeds.get(spaceId) || {};
    const stores = new Map((t.store || []).filter(isLive).map((r) => [r.id, r]));
    const products = (t.product || []).filter(isLive);
    const live = new Set(products.map((p) => p.id));
    const codes = new Map();
    for (const b of (t.barcode || []).filter(isLive)) { if (!codes.has(b.fields.productId)) codes.set(b.fields.productId, []); codes.get(b.fields.productId).push(String(b.fields.code).trim()); }
    const prices = new Map();
    for (const p of (t.price || []).filter((r) => isLive(r) && live.has(r.fields.productId) && stores.has(r.fields.storeId))) {
      if (!prices.has(p.fields.productId)) prices.set(p.fields.productId, []);
      prices.get(p.fields.productId).push(p);
    }
    return {
      stores,
      products: products.map((p) => ({ rec: p, barcodes: codes.get(p.id) || [], current: currentByStore(prices.get(p.id) || []) })),
      priceCount: [...prices.values()].reduce((n, l) => n + l.length, 0),
    };
  }

  /** How a feed product relates to this user's products: an explicit link, or a shared barcode (RemoteMatcher). */
  matchOf(remote) {
    const link = this.idx().links.find((l) => l.fields.remoteProductId === remote.rec.id) ?? null;
    if (link) return { kind: 'link', link, localId: link.fields.localProductId, included: link.fields.included !== false };
    for (const code of remote.barcodes) {
      const own = this.idx().barcodeOwner.get(code);
      if (own) return { kind: 'barcode', localId: own.fields.productId, included: true };
    }
    return { kind: 'none' };
  }

  // ---- writing ----

  /** A new record: the full backup row. */
  create(type, spaceId, fields) {
    const t = Date.now();
    const id = uuid();
    return { type, id, spaceId, baseSeq: 0, fields: { id, ...fields, createdAt: t, updatedAt: t, deletedAt: null } };
  }
  /** Changed fields of [rec], with a new updatedAt (later than the stored one, whatever this clock says). */
  edit(rec, fields) {
    let t = Date.now();
    const prev = rec.fields.updatedAt;
    if (typeof prev === 'number' && prev >= t) t = prev + 1;
    return { type: rec.type, id: rec.id, spaceId: rec.spaceId, baseSeq: rec.serverSeq, fields: { ...fields, updatedAt: t } };
  }
  remove(rec) { return this.edit(rec, { deletedAt: Date.now() }); }
  restore(rec) { return this.edit(rec, { deletedAt: null }); }
  /** The record moves into [spaceId]; the server brings its children and references along (Sharing.kt). */
  move(rec, spaceId) { return { type: rec.type, id: rec.id, spaceId, baseSeq: rec.serverSeq, fields: {} }; }

  /** Sends [changes], then pulls what the server made of them. Throws with the reasons of any refused change. */
  async push(changes) {
    if (!changes.length) return;
    const rejected = [];
    try {
      for (let i = 0; i < changes.length; i += PUSH_CHUNK) {
        const res = await this.api.post('/sync/push', { changes: changes.slice(i, i + PUSH_CHUNK), retriesQuotaRejections: true });
        rejected.push(...res.rejected);
      }
    } finally {
      await this.pull();
      this.loadUsage();
    }
    if (rejected.length) {
      const quota = rejected.some((r) => r.code === 'QUOTA_EXCEEDED');
      const first = rejected[0];
      throw new Error(quota
        ? 'Your storage is full, so the server refused the change. Ask the server admin for more space.'
        : `The server refused ${rejected.length === 1 ? 'the change' : `${rejected.length} changes`}: ${first.message}`);
    }
  }

  /** Every record of the personal space that can move into a household. */
  personalRecords() { return [...this.records.values()].filter((r) => r.spaceId === this.personalId && MOVABLE.has(r.type)); }
}
