// Price feeds: publish some of your prices (feed_rule records in the personal space; the server keeps the copies,
// see server/Feeds.kt), follow other people's feeds, and browse a followed feed to add or link its products.
import { h, clear, field, select, num, ago, toast, busy, dialog } from './dom.js';
import { collator, matchesQuery, money, dayLabel, isLive } from './data.js';
import { addFromFeed, link } from './catalog.js';

const VISIBILITY = {
  none: ['Off', 'Unpublished. Rules are kept, so publishing again brings the prices back.'],
  members: ['Members', 'Only people you add by username, as viewers.'],
  public: ['Public', 'Anyone with an account on this server can follow it.'],
};
const plural = (n, word) => `${num(n)} ${word}${n === 1 ? '' : 's'}`;
let discover = null; // the server's feed list (with followers and sizes), loaded on Discover and Following
const loadFeeds = async (api) => { if (!discover) discover = (await api.get('/feeds')).feeds; return discover; };
/** "12 products · 3 stores · 40 prices" from a listed feed's live records per type. */
const sizeOf = (f) => [['product', 'product'], ['store', 'store'], ['price', 'price']]
  .map(([type, word]) => plural(f.typeCounts?.[type] ?? 0, word)).join(' · ');
let discoverQuery = '';
let browseQuery = '';

export async function render(ctx) {
  const { data, main, params } = ctx;
  const tab = params[0] || 'mine';
  const following = data.followedFeeds();
  main.append(
    h('div', {}, h('h1', {}, 'Price feeds'),
      h('p', { class: 'muted' }, 'Publish some of your prices for others, and follow other people\'s. Followed prices are read-only; when a product matches one of yours (a shared barcode, or a link), they count in your list totals in the app.')),
    h('div', { class: 'tabs', role: 'tablist' },
      [['mine', 'My feeds'], ['following', `Following (${following.length})`], ['discover', 'Discover']].map(([id, label]) =>
        h('a', { class: 'tab', role: 'tab', href: `#/feeds/${id}`, 'aria-selected': id === tab ? 'true' : 'false' }, label))));
  if (tab === 'mine') await mine(ctx);
  else if (tab === 'following') await followingTab(ctx, following, params[1]);
  else await discoverTab(ctx);
}

// ---- my feed ----------------------------------------------------------------------------------------------------

async function mine(ctx) {
  const { data, main } = ctx;
  const feeds = data.myFeeds();
  if (feeds.length === 0) main.append(newFeedCard(ctx, true));
  for (const feed of feeds) await feedSection(ctx, feed);
  if (feeds.length > 0) main.append(newFeedCard(ctx, false));
}

/** The form that makes a feed (an account can have several): a name and who can see it. */
function newFeedCard(ctx, first) {
  const { api, data } = ctx;
  const vis = h('div', { class: 'radio-cards' }, ['public', 'members'].map((v, i) => h('label', { class: 'radio-card' },
    h('input', { type: 'radio', name: 'new-vis', value: v, checked: i === 0 }), h('span', {}, h('strong', {}, VISIBILITY[v][0]), h('br'), h('span', { class: 'muted small' }, VISIBILITY[v][1])))));
  const name = h('input', { type: 'text', required: true, maxlength: '200', value: `${data.me}’s prices` });
  return h('section', { class: 'card stack' },
    h('h2', {}, first ? 'You have no feed yet' : 'New feed'),
    h('p', { class: 'muted' }, 'A feed shares chosen prices (all of them, one store\'s, or one product\'s) with the product, store and barcodes they belong to. Nothing else is shared: no notes, photos, lists or purchases. You can keep several feeds, for example one per kind of product.'),
    field('Name', name),
    vis,
    h('div', {}, h('button', { type: 'button', class: 'btn btn-primary', onClick: (e) => busy(e.currentTarget, async () => {
      if (!name.value.trim()) throw new Error('Give it a name.');
      const visibility = vis.querySelector('input:checked').value;
      const s = await api.post('/spaces', { name: name.value.trim() });
      await api.patch(`/spaces/${encodeURIComponent(s.id)}`, { feedVisibility: visibility });
      await data.refresh();
      toast('Feed created. Now choose what it publishes.');
      ctx.rerender();
    }) }, 'Create feed')));
}

/** One of the account's feeds: visibility, rules and viewers. */
async function feedSection(ctx, feed) {
  const { api, data, main } = ctx;

  const catalog = data.feedCatalog(feed.id);
  const visForm = h('div', { class: 'radio-cards' }, Object.entries(VISIBILITY).map(([v, [label, help]]) => h('label', { class: 'radio-card' },
    h('input', { type: 'radio', name: `vis-${feed.id}`, value: v, checked: feed.feedVisibility === v, onChange: (e) => busy(null, async () => {
      await api.patch(`/spaces/${encodeURIComponent(feed.id)}`, { feedVisibility: e.target.value });
      await data.refresh();
      toast(e.target.value === 'none' ? 'Feed unpublished' : `Feed is now ${VISIBILITY[e.target.value][0].toLowerCase()}`);
      ctx.rerender();
    }) }), h('span', {}, h('strong', {}, label), h('br'), h('span', { class: 'muted small' }, help)))));

  const published = feed.feedVisibility !== 'none';
  main.append(h('section', { class: 'card stack' },
    h('div', { class: 'spread' },
      h('div', {},
        h('div', { class: 'title-row' }, h('h2', {}, feed.name),
          h('span', { class: published ? 'pill pill-ok' : 'pill pill-warn' }, h('span', { class: 'dot' }), VISIBILITY[feed.feedVisibility]?.[0] ?? feed.feedVisibility)),
        h('p', { class: 'muted small' }, published
          ? `${plural(catalog.priceCount, 'price')} of ${plural(catalog.products.length, 'product')} from ${plural(catalog.stores.size, 'store')}`
            + (feed.followers != null ? ` · ${plural(feed.followers, 'follower')}` : '')
          : 'Not published: followers see nothing.')),
      h('div', { class: 'inline' },
        h('button', { type: 'button', class: 'btn btn-s', onClick: () => renameDialog(ctx, feed) }, 'Rename'),
        h('button', { type: 'button', class: 'btn btn-s btn-danger', onClick: (e) => {
          if (!confirm(`Delete “${feed.name}”? Followers lose it at once. Your own prices and your other feeds are not touched.`)) return;
          busy(e.currentTarget, async () => {
            await api.delete(`/spaces/${encodeURIComponent(feed.id)}`);
            data.dropSpace(feed.id);
            // The server switches its rules off (onSpaceDelete); the pull brings that.
            await data.refresh();
            toast('Feed deleted');
            ctx.rerender();
          });
        } }, 'Delete feed'))),
    h('fieldset', { class: 'stack-s' }, h('legend', { class: 'field' }, 'Who can see it'), visForm)));

  main.append(rulesSection(ctx, feed));
  if (feed.feedVisibility === 'members') main.append(await viewersSection(ctx, feed));
}

function ruleLabel(data, r) {
  const f = r.fields;
  if (f.kind === 'all') return ['All my prices'];
  if (f.kind === 'store') return ['Every price at ', h('strong', {}, data.store(f.targetId)?.fields.name ?? 'a deleted store')];
  return ['Every price of ', h('strong', {}, data.product(f.targetId)?.fields.name ?? 'a deleted product')];
}

function ruleMatches(data, r) {
  const f = r.fields;
  const all = [...data.records.values()].filter((p) => p.type === 'price' && isLive(p) && data.mySpaceIds().has(p.spaceId));
  if (f.kind === 'all') return all.length;
  return all.filter((p) => p.fields[f.kind === 'store' ? 'storeId' : 'productId'] === f.targetId).length;
}

function rulesSection(ctx, feed) {
  const { data } = ctx;
  const rules = data.rules(feed.id);
  const kind = select([['store', 'One store'], ['product', 'One product'], ['all', 'All my prices']], 'store', { 'aria-label': 'What to publish' });
  const stores = data.stores().map((s) => [s.id, s.fields.name]).sort((a, b) => collator.compare(a[1], b[1]));
  const products = data.products().map((p) => [p.id, p.fields.name]).sort((a, b) => collator.compare(a[1], b[1]));
  const target = h('span', {});
  const targetSelect = () => {
    const opts = kind.value === 'store' ? stores : kind.value === 'product' ? products : null;
    clear(target, opts ? select(opts, opts[0]?.[0], { 'aria-label': kind.value === 'store' ? 'Store' : 'Product' }) : null);
  };
  kind.addEventListener('change', targetSelect);
  targetSelect();
  return h('section', { class: 'card card-flush' },
    h('div', { class: 'card-head' }, h('h2', {}, `What “${feed.name}” publishes`),
      h('form', { class: 'inline', onSubmit: (ev) => {
        ev.preventDefault();
        busy(ev.submitter, async () => {
          const targetId = kind.value === 'all' ? null : target.firstChild?.value;
          if (kind.value !== 'all' && !targetId) throw new Error(`You have no ${kind.value} to publish.`);
          if (rules.some((r) => r.fields.kind === kind.value && (r.fields.targetId ?? null) === targetId)) { toast('That rule is already there'); return; }
          // Rules live in the personal space (the server checks it).
          await data.push([data.create('feed_rule', data.personalId, { feedSpaceId: feed.id, kind: kind.value, targetId })]);
          toast('Rule added');
          ctx.rerender();
        });
      } }, kind, target, h('button', { type: 'submit', class: 'btn' }, 'Add'))),
    rules.length === 0
      ? h('div', { class: 'empty' }, 'No rules yet, so the feed is empty. Add a store, a product, or all your prices.')
      : h('table', {},
        h('thead', {}, h('tr', {}, h('th', {}, 'Rule'), h('th', { class: 'num' }, 'Your prices it covers'), h('th', { class: 'actions' }, h('span', { class: 'sr-only' }, 'Actions')))),
        h('tbody', {}, rules.map((r) => h('tr', {},
          h('td', {}, ruleLabel(data, r)),
          h('td', { class: 'num' }, num(ruleMatches(data, r))),
          h('td', { class: 'actions' }, h('button', { type: 'button', class: 'btn btn-s', onClick: (e) => busy(e.currentTarget, async () => {
            await data.push([data.remove(r)]);
            toast('Rule removed');
            ctx.rerender();
          }) }, 'Remove')))))),
    h('div', { class: 'table-foot' }, h('span', {}, 'Only product name, brand, pack, category, store name, barcodes and the price are copied.')));
}

async function viewersSection(ctx, feed) {
  const { api, data } = ctx;
  const card = h('section', { class: 'card card-flush' });
  const { members } = await api.get(`/spaces/${encodeURIComponent(feed.id)}/members`);
  const viewers = members.filter((m) => m.username !== data.me);
  const username = h('input', { type: 'text', placeholder: 'Username', 'aria-label': 'Username', required: true });
  clear(card,
    h('div', { class: 'card-head' }, h('h2', {}, `People who can see it (${viewers.length})`),
      h('form', { class: 'inline', onSubmit: (ev) => {
        ev.preventDefault();
        busy(ev.submitter, async () => {
          const m = await api.post(`/spaces/${encodeURIComponent(feed.id)}/members`, { username: username.value.trim(), role: 'viewer' });
          toast(`${m.username} can now follow your feed`);
          ctx.rerender();
        });
      } }, username, h('button', { type: 'submit', class: 'btn' }, 'Add'))),
    viewers.length === 0 ? h('div', { class: 'empty' }, 'Nobody yet. Add people by their username.') : h('table', {},
      h('tbody', {}, viewers.map((m) => h('tr', {}, h('td', { class: 'strong' }, m.username),
        h('td', { class: 'actions' }, h('button', { type: 'button', class: 'btn btn-s', onClick: (e) => busy(e.currentTarget, async () => {
          await api.delete(`/spaces/${encodeURIComponent(feed.id)}/members/${encodeURIComponent(m.userId)}`);
          toast(`Removed ${m.username}`);
          ctx.rerender();
        }) }, 'Remove')))))));
  return card;
}

function renameDialog(ctx, feed) {
  const { api, data } = ctx;
  const name = h('input', { type: 'text', required: true, maxlength: '200', value: feed.name });
  return dialog('Rename feed', h('div', { class: 'stack' }, field('Name', name)), {
    onSubmit: async () => {
      if (!name.value.trim()) throw new Error('Give it a name.');
      await api.patch(`/spaces/${encodeURIComponent(feed.id)}`, { name: name.value.trim() });
      await data.loadSpaces();
      toast('Renamed');
      ctx.rerender();
    },
  });
}

// ---- following ---------------------------------------------------------------------------------------------------

async function unfollow(ctx, s) {
  await ctx.api.delete(`/feeds/${encodeURIComponent(s.id)}/subscribe`);
  ctx.data.dropSpace(s.id);
  await ctx.data.refresh();
  toast(`You no longer follow ${s.name}`);
}

async function followingTab(ctx, following, browseId) {
  const { api, data, main } = ctx;
  const listed = new Map((await loadFeeds(api).catch(() => [])).map((f) => [f.spaceId, f]));
  if (!following.length) {
    main.append(h('div', { class: 'card empty' }, 'You follow no feed. Find one under ', h('a', { href: '#/feeds/discover' }, 'Discover'), '.'));
    return;
  }
  const browse = following.find((s) => s.id === browseId) ?? null;
  main.append(h('div', { class: 'tiles' }, following.sort((a, b) => collator.compare(a.name, b.name)).map((s) => {
    const c = data.feedCatalog(s.id);
    const matched = c.products.filter((p) => data.matchOf(p).kind !== 'none').length;
    const published = s.feedVisibility !== 'none';
    return h('section', { class: 'card stack-s' },
      h('div', { class: 'spread' }, h('h2', {}, s.name),
        h('span', { class: published ? (s.feedVisibility === 'public' ? 'pill pill-ok' : 'pill pill-accent') : 'pill pill-warn' }, published ? VISIBILITY[s.feedVisibility][0] : 'Unpublished')),
      h('span', { class: 'muted small' }, `by ${s.owner} · ${plural(c.priceCount, 'price')}, ${plural(c.products.length, 'product')}`
        + (listed.has(s.id) ? ` · ${plural(listed.get(s.id).followers ?? 0, 'follower')}` : '')),
      h('span', { class: 'small' }, published ? `${num(matched)} match your products` : 'Source unavailable: your links are kept.'),
      h('div', { class: 'inline' },
        h('a', { class: 'btn btn-s', href: `#/feeds/following/${s.id}`, 'aria-current': browse?.id === s.id ? 'true' : null }, 'Browse'),
        s.subscribed ? h('button', { type: 'button', class: 'btn btn-s', onClick: (e) => busy(e.currentTarget, async () => { await unfollow(ctx, s); ctx.go('#/feeds/following'); }) }, 'Unfollow') : null));
  })));
  if (browse) main.append(browseFeed(ctx, browse));
}

function browseFeed(ctx, s) {
  const { data } = ctx;
  const catalog = data.feedCatalog(s.id);
  const body = h('tbody', {});
  const fill = () => {
    const list = catalog.products.filter((p) => matchesQuery(browseQuery, p.rec.fields.name, p.rec.fields.brand, ...p.barcodes))
      .sort((a, b) => collator.compare(a.rec.fields.name ?? '', b.rec.fields.name ?? ''));
    clear(body, list.length === 0 ? h('tr', {}, h('td', { colspan: '6', class: 'empty' }, 'No product matches.')) : list.map((p) => feedRow(ctx, s, p, catalog)));
  };
  fill();
  return h('section', { class: 'stack' },
    h('div', { class: 'spread' }, h('h2', {}, `${s.name}: products`),
      h('input', { type: 'search', placeholder: 'Search this feed', 'aria-label': 'Search this feed', value: browseQuery, onInput: (e) => { browseQuery = e.target.value; fill(); } })),
    h('div', { class: 'card card-flush' }, h('table', {},
      h('thead', {}, h('tr', {}, h('th', {}, 'Product'), h('th', {}, 'Store'), h('th', { class: 'num' }, 'Price'), h('th', {}, 'Date'), h('th', {}, 'In my products'),
        h('th', { class: 'actions' }, h('span', { class: 'sr-only' }, 'Actions')))),
      body)));
}

function feedRow(ctx, s, p, catalog) {
  const { data } = ctx;
  const best = p.current[0];
  const m = data.matchOf(p);
  const local = m.localId ? data.product(m.localId) : null;
  const run = (btn, fn, done) => busy(btn, async () => { await fn(); toast(done); ctx.rerender(); });
  let status;
  let actions;
  if (m.kind === 'none') {
    status = h('span', { class: 'muted' }, 'Not in my products');
    actions = [
      h('button', { type: 'button', class: 'btn btn-s', onClick: () => linkDialog(ctx, s, p) }, 'Link…'),
      h('button', { type: 'button', class: 'btn btn-s btn-primary', onClick: (e) => run(e.currentTarget, async () => {
        const { changes } = addFromFeed(data, p, s.owner);
        await data.push(changes);
      }, `Added ${p.rec.fields.name} to your products`) }, 'Add'),
    ];
  } else {
    const how = m.kind === 'link' ? 'Linked' : 'Same barcode';
    status = h('span', {}, h('span', { class: m.included ? 'pill pill-ok' : 'pill' }, `${how} · ${m.included ? 'counted' : 'not counted'}`),
      local ? h('span', { class: 'small' }, ' ', h('a', { href: `#/products/${local.id}` }, local.fields.name)) : null);
    const space = local?.spaceId ?? data.personalId;
    actions = [];
    if (m.kind === 'link') {
      actions.push(h('button', { type: 'button', class: 'btn btn-s', onClick: (e) => run(e.currentTarget, () => data.push([data.edit(m.link, { included: !m.included })]), m.included ? 'No longer counted' : 'Counted again') }, m.included ? 'Exclude' : 'Include'));
      actions.push(h('button', { type: 'button', class: 'btn btn-s', onClick: (e) => run(e.currentTarget, () => data.push([data.remove(m.link)]), 'Unlinked') }, 'Unlink'));
    } else if (data.canWrite(space)) {
      // A barcode match counts by default: excluding it needs a link that says so.
      actions.push(h('button', { type: 'button', class: 'btn btn-s', onClick: (e) => run(e.currentTarget, () => data.push([link(data, m.localId, space, p.rec.id, s.owner, false)]), 'No longer counted') }, 'Exclude'));
    }
  }
  return h('tr', {},
    h('td', {}, h('div', { class: 'cell-title' }, h('strong', {}, p.rec.fields.name), p.rec.fields.brand ? h('span', { class: 'muted small' }, p.rec.fields.brand) : null)),
    h('td', {}, best ? catalog.stores.get(best.storeId)?.fields.name ?? '' : ''),
    h('td', { class: 'num strong' }, best ? money(best.cents, best.currency) : h('span', { class: 'muted' }, 'No price'), best?.isOffer ? h('span', { class: 'pill pill-warn' }, 'Offer') : null),
    h('td', { class: 'muted nowrap' }, best ? dayLabel(best.recordedOn) : ''),
    h('td', {}, status),
    h('td', { class: 'actions' }, h('div', { class: 'inline' }, actions)));
}

function linkDialog(ctx, s, p) {
  const { data } = ctx;
  const own = data.products().filter((x) => data.canWrite(x.spaceId)).sort((a, b) => collator.compare(a.fields.name ?? '', b.fields.name ?? ''));
  if (!own.length) { toast('You have no product to link to: use Add.', 'error'); return; }
  const search = h('input', { type: 'search', placeholder: 'Search your products', 'aria-label': 'Search your products', value: p.rec.fields.name });
  const choice = h('select', { size: '8', 'aria-label': 'Your product', required: true });
  const fill = () => clear(choice, own.filter((x) => matchesQuery(search.value, x.fields.name, x.fields.brand)).slice(0, 200)
    .map((x, i) => h('option', { value: x.id, selected: i === 0 }, [x.fields.name, x.fields.brand].filter(Boolean).join(' · '))));
  search.addEventListener('input', fill);
  fill();
  if (!choice.options.length) { search.value = ''; fill(); }
  return dialog(`Link "${p.rec.fields.name}"`, h('div', { class: 'stack' },
    h('p', { class: 'muted' }, `${s.owner}'s prices for it will count as prices of the product you choose.`),
    search, choice), {
    submit: 'Link',
    onSubmit: async () => {
      const local = data.product(choice.value);
      if (!local) throw new Error('Choose one of your products.');
      await data.push([link(data, local.id, local.spaceId, p.rec.id, s.owner, true)]);
      toast(`Linked to ${local.fields.name}`);
      ctx.rerender();
    },
  });
}

// ---- discover ----------------------------------------------------------------------------------------------------

async function discoverTab(ctx) {
  const { api, data, main } = ctx;
  await loadFeeds(api);
  const results = h('div', {});
  main.append(
    h('div', { class: 'filters' },
      h('label', { class: 'field field-grow' }, 'Search', h('input', { type: 'search', value: discoverQuery, placeholder: 'Feed name or author', onInput: (e) => { discoverQuery = e.target.value; update(); } })),
      h('button', { type: 'button', class: 'btn', onClick: (e) => busy(e.currentTarget, async () => { discover = null; ctx.rerender(); }) }, 'Reload')),
    results);
  function update() {
    const list = discover.filter((f) => f.owner !== data.me && matchesQuery(discoverQuery, f.name, f.owner))
      .sort((a, b) => collator.compare(a.name, b.name));
    clear(results, h('div', { class: 'card card-flush' }, list.length === 0
      ? h('div', { class: 'empty' }, discover.some((f) => f.owner !== data.me) ? 'No feed matches.' : 'Nobody on this server publishes a feed you can see yet.')
      : h('table', {},
        h('thead', {}, h('tr', {}, h('th', {}, 'Feed'), h('th', {}, 'Contents'), h('th', { class: 'num' }, 'Followers'), h('th', {}, 'Updated'),
          h('th', {}, 'Who can see it'), h('th', { class: 'actions' }, h('span', { class: 'sr-only' }, 'Actions')))),
        h('tbody', {}, list.map((f) => h('tr', {},
          h('td', {}, h('div', { class: 'cell-title' }, h('strong', {}, f.name), h('span', { class: 'muted small' }, `by ${f.owner}`))),
          h('td', { class: 'small' }, f.recordCount ? sizeOf(f) : h('span', { class: 'muted' }, 'Empty')),
          h('td', { class: 'num' }, num(f.followers ?? 0)),
          h('td', { class: 'muted nowrap' }, f.updatedAt ? ago(f.updatedAt) : '–'),
          h('td', {}, VISIBILITY[f.visibility]?.[0] ?? f.visibility),
          h('td', { class: 'actions' }, f.subscribed
            ? h('button', { type: 'button', class: 'btn btn-s', onClick: (e) => busy(e.currentTarget, async () => {
              await unfollow(ctx, { id: f.spaceId, name: f.name });
              discover = null;
              ctx.rerender();
            }) }, 'Unfollow')
            : h('button', { type: 'button', class: 'btn btn-s btn-primary', onClick: (e) => busy(e.currentTarget, async () => {
              await api.post(`/feeds/${encodeURIComponent(f.spaceId)}/subscribe`);
              await data.loadSpaces();
              await data.pullSpace(f.spaceId);
              discover = null;
              toast(`You follow ${f.name}`);
              ctx.go(`#/feeds/following/${f.spaceId}`);
            }) }, 'Follow'))))))));
  }
  update();
}
