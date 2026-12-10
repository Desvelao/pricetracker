// PriceTracker web app (/web/): sign in, then manage products, stores and prices, households and price feeds.
// Everything goes through synckit's API, as from a phone. Pages are plain modules; the hash is the route.
import { Api } from './api.js';
import { Data } from './data.js';
import { h, clear, num, toast, busy } from './dom.js';
import * as products from './products.js';
import * as product from './product.js';
import * as stores from './stores.js';
import * as households from './households.js';
import * as feeds from './feeds.js';
import * as account from './account.js';

const root = document.getElementById('app');
const api = new Api();
const data = new Data(api);
let version = null;
// The server's branding (GET /api/branding: PriceTracker's name, icon and version); defaults until it loads.
let branding = { name: 'PriceTracker', showPoweredBy: false };
let main = null;
let nav = null;

api.onSignedOut = () => showLogin('Your session ended. Sign in again.');

const routes = [
  { re: /^\/products\/([\w-]+)$/, page: product, nav: 'products' },
  { re: /^\/products$/, page: products, nav: 'products' },
  { re: /^\/stores$/, page: stores, nav: 'stores' },
  { re: /^\/households(?:\/([\w-]+))?$/, page: households, nav: 'households' },
  { re: /^\/feeds(?:\/(mine|following|discover))?(?:\/([\w-]+))?$/, page: feeds, nav: 'feeds' },
  { re: /^\/account$/, page: account, nav: 'account' },
];

async function start() {
  try {
    version = await api.version();
    branding = { ...branding, ...(await fetch('/api/branding').then((r) => (r.ok ? r.json() : {})).catch(() => ({}))) };
    applyBranding();
  } catch (e) {
    clear(root, h('p', { class: 'boot' }, 'Cannot reach the server: ', e.message));
    return;
  }
  if (!api.signedIn) return showLogin();
  await showApp();
}

const appName = () => branding.name || 'PriceTracker';

function applyBranding() {
  document.title = appName();
  if (branding.faviconUrl) document.head.append(h('link', { rel: 'icon', href: branding.faviconUrl }));
}

function brand(sub) {
  const mark = branding.logoUrl === '' ? null
    : branding.logoUrl ? h('img', { class: 'brand-logo', src: branding.logoUrl, alt: '' })
      : h('div', { class: 'brand-mark', 'aria-hidden': 'true' }, appName().slice(0, 1));
  return h('div', { class: 'brand' }, mark,
    h('div', { class: 'brand-text' }, h('span', { class: 'brand-title' }, appName()), h('span', { class: 'brand-sub' }, sub)));
}

/** "PriceTracker 1.2.0", plus synckit's version line when the server shows it. */
function versionLine() {
  return [branding.version ? `${appName()} ${branding.version}` : null,
    branding.showPoweredBy && version ? `synckit ${version.synckit} · protocol ${version.protocol}` : null].filter(Boolean).join(' · ');
}

function showLogin(message) {
  const error = h('div', { class: 'alert', role: 'alert', hidden: !message }, message || '');
  const user = h('input', { type: 'text', name: 'username', autocomplete: 'username', required: true, autofocus: true });
  const pass = h('input', { type: 'password', name: 'password', autocomplete: 'current-password', required: true });
  const submit = h('button', { type: 'submit', class: 'btn btn-primary btn-block' }, 'Sign in');
  const form = h('form', { class: 'card login-card', onSubmit: async (ev) => {
    ev.preventDefault();
    submit.disabled = true;
    error.hidden = true;
    try {
      await api.login(user.value.trim(), pass.value);
      await showApp();
    } catch (e) {
      error.textContent = e.message;
      error.hidden = false;
      pass.value = '';
    } finally {
      submit.disabled = false;
    }
  } },
    h('h1', {}, 'Sign in'),
    h('label', { class: 'field' }, 'Username', user),
    h('label', { class: 'field' }, 'Password', pass),
    error,
    submit,
    h('p', { class: 'muted small' }, 'Use the account you sync the app with. Signing in adds this browser to your devices; signing out removes it.'),
  );
  clear(root, h('div', { class: 'login' }, h('div', { class: 'login-inner' }, brand(location.host), form,
    h('p', { class: 'muted small center' }, versionLine()))));
}

async function showApp() {
  clear(root, h('p', { class: 'boot' }, 'Loading your data…'));
  try {
    await data.load();
  } catch (e) {
    if (!api.signedIn) return;
    clear(root, h('div', { class: 'login' }, h('div', { class: 'alert', role: 'alert' }, `Could not load your data: ${e.message}`)));
    return;
  }
  nav = h('nav', { class: 'sidebar', 'aria-label': 'Main' });
  main = h('main', { class: 'main', id: 'main', tabindex: '-1' });
  clear(root, h('div', { class: 'shell' }, nav, main));
  await route();
}

function renderNav(current) {
  const link = (id, href, label, count) => h('a', { class: 'nav-link', href, 'aria-current': id === current ? 'page' : null },
    label, count == null ? null : h('span', { class: 'nav-count' }, num(count)));
  clear(nav,
    brand(`${api.username} · ${location.host}`),
    h('div', { class: 'nav-section' }, 'My data'),
    link('products', '#/products', 'Products', data.products().length),
    link('stores', '#/stores', 'Stores', data.stores().length),
    h('div', { class: 'nav-section' }, 'Sharing'),
    link('households', '#/households', 'Households', data.households().length),
    link('feeds', '#/feeds', 'Price feeds', data.followedFeeds().length + data.myFeeds().length),
    h('div', { class: 'nav-section' }, 'Account'),
    link('account', '#/account', 'Devices, tokens and password'),
    h('button', { type: 'button', class: 'nav-link', onClick: (e) => busy(e.currentTarget, () => account.exportAll({ api })) }, 'Download all my data'),
    h('div', { class: 'nav-foot' },
      h('button', { type: 'button', class: 'btn', onClick: (e) => busy(e.currentTarget, async () => { await data.refresh(); await route(); toast('Up to date'); }) }, 'Refresh'),
      h('button', { type: 'button', class: 'btn', onClick: async () => { await api.logout(); location.hash = ''; showLogin(); } }, 'Sign out'),
      h('span', { class: 'muted small' }, versionLine())),
  );
}

let rendering = 0;
async function route() {
  if (!main) return;
  const path = (location.hash.replace(/^#/, '') || '/products').split('?')[0];
  const query = new URLSearchParams(location.hash.split('?')[1] || '');
  const r = routes.find((x) => x.re.test(path));
  if (!r) { location.hash = '#/products'; return; }
  const params = path.match(r.re).slice(1);
  const ticket = ++rendering;
  renderNav(r.nav);
  const ctx = {
    api, data, params, query,
    main: h('div', { class: 'stack' }),
    rerender: () => { if (ticket === rendering) route(); },
    go: (hash) => { if (location.hash === hash) route(); else location.hash = hash; },
  };
  try {
    await r.page.render(ctx);
  } catch (e) {
    if (!api.signedIn) return;
    clear(ctx.main, h('div', { class: 'alert', role: 'alert' }, e.message || String(e)));
  }
  if (ticket === rendering) {
    const keepScroll = window.scrollY;
    clear(main, ctx.main);
    window.scrollTo(0, keepScroll);
  }
}

window.addEventListener('hashchange', () => { route(); window.scrollTo(0, 0); main?.focus({ preventScroll: true }); });
// Coming back to the tab: fetch what phones changed meanwhile.
let lastRefresh = Date.now();
window.addEventListener('focus', async () => {
  if (!main || !api.signedIn || Date.now() - lastRefresh < 30_000) return;
  lastRefresh = Date.now();
  try { await data.refresh(); route(); } catch (_) { /* offline for a moment: the next focus tries again */ }
});

start();
