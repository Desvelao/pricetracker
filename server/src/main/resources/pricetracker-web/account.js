// Account: storage, devices, personal API tokens, password and a full export, with the web app's own sign-in (the
// same synckit API as synckit's /account/ page, which keeps a separate session and would ask to sign in again).
import { h, clear, field, select, bytes, ago, date, toast, busy, download } from './dom.js';

export async function render(ctx) {
  const { main } = ctx;
  const usage = h('section', { class: 'card stack-s' });
  const devices = h('section', { class: 'card stack-s' });
  const tokens = h('section', { class: 'card stack' });
  const password = h('section', { class: 'card stack' });
  main.append(
    h('div', { class: 'page-head' },
      h('div', {}, h('h1', {}, 'Account'), h('p', {}, `Signed in as ${ctx.api.username}. Your devices, API tokens, password and storage.`)),
      h('button', { type: 'button', class: 'btn', onClick: (e) => busy(e.currentTarget, () => exportAll(ctx)) }, 'Download all my data')),
    h('div', { class: 'cols' }, h('div', { class: 'wide stack' }, devices), h('div', { class: 'narrow stack' }, usage)),
    tokens,
    password);
  await Promise.all([renderUsage(ctx, usage), renderDevices(ctx, devices), renderTokens(ctx, tokens)]);
  renderPassword(ctx, password, () => renderDevices(ctx, devices));
}

export async function exportAll({ api }) {
  const res = await api.get('/me/export');
  download(new Blob([JSON.stringify(res, null, 2)], { type: 'application/json' }), `pricetracker-export-${new Date().toISOString().slice(0, 10)}.json`);
}

/** Runs [fn]; shows its error inside [el] instead of failing the whole page. */
async function guarded(el, title, fn) {
  try {
    await fn();
  } catch (e) {
    if (e.status === 401) return;
    clear(el, h('h2', {}, title), h('div', { class: 'alert', role: 'alert' }, e.message || String(e)));
  }
}

function renderUsage({ api }, el) {
  return guarded(el, 'Storage', async () => {
    const u = await api.get('/me/usage');
    const share = u.quotaBytes ? u.usedBytes / u.quotaBytes : 0;
    const fill = h('div', {});
    fill.style.width = `${Math.min(100, Math.round(share * 100))}%`;
    clear(el,
      h('h2', {}, 'Storage'),
      h('p', {}, h('strong', {}, bytes(u.usedBytes)), u.quotaBytes ? ` of ${bytes(u.quotaBytes)}` : ''),
      u.quotaBytes ? h('div', { class: share > 0.8 ? 'bar warn' : 'bar' }, fill) : null,
      h('p', { class: 'muted small' }, `${u.recordCount} records (${bytes(u.recordBytes)}) · ${u.fileCount} files (${bytes(u.fileBytes)}). Households you created count here too.`));
  });
}

function renderDevices(ctx, el) {
  const { api } = ctx;
  return guarded(el, 'Devices', async () => {
    const { devices } = await api.get('/devices');
    clear(el,
      h('h2', {}, 'Devices'),
      h('p', { class: 'muted small' }, 'Phones and browsers signed in to your account.'),
      devices.length === 0 ? h('p', { class: 'muted' }, 'No devices.') : h('div', {}, devices.map((d) => h('div', { class: 'line' },
        h('div', { class: 'stack-s' }, h('strong', {}, d.name),
          h('span', { class: 'muted small' }, d.current ? 'This browser' : `Last seen ${ago(d.lastSeen)} · added ${date(d.createdAt)}`)),
        d.current ? h('span', { class: 'pill pill-ok' }, 'This browser') : h('button', { type: 'button', class: 'btn btn-s', onClick: (e) => {
          if (!confirm(`Sign out "${d.name}"? It must sign in again to sync.`)) return;
          busy(e.currentTarget, async () => {
            await api.delete(`/devices/${encodeURIComponent(d.id)}`);
            toast(`Signed out ${d.name}`);
            await renderDevices(ctx, el);
          });
        } }, 'Sign out')))));
  });
}

function renderTokens(ctx, el) {
  const { api } = ctx;
  return guarded(el, 'API tokens', async () => {
    const { tokens } = await api.get('/me/tokens');
    const name = h('input', { type: 'text', required: true, maxlength: '100', placeholder: 'e.g. backup script' });
    const expiry = select([['30', '30 days'], ['90', '90 days'], ['365', '1 year'], ['', 'Never']], '90');
    const created = h('div', {});
    const form = h('form', { class: 'filters', onSubmit: (ev) => {
      ev.preventDefault();
      busy(ev.submitter, async () => {
        const res = await api.post('/me/tokens', { name: name.value.trim(), expiresInDays: expiry.value ? Number(expiry.value) : undefined });
        await renderTokens(ctx, el);
        clear(el.querySelector('.created'), h('div', { class: 'code-box' },
          h('strong', { class: 'small' }, `New token "${res.info.name}"`),
          h('code', { class: 'secret' }, res.token),
          h('span', { class: 'small' }, 'Copy it now: it is shown only once.'),
          navigator.clipboard ? h('div', {}, h('button', { type: 'button', class: 'btn btn-s', onClick: () => navigator.clipboard.writeText(res.token).then(() => toast('Token copied')) }, 'Copy')) : null));
      });
    } },
      field('Name', name, 'field-grow'), field('Expires', expiry), h('button', { type: 'submit', class: 'btn btn-primary' }, 'Create token'));
    created.className = 'created';
    clear(el,
      h('div', {}, h('h2', {}, 'API tokens'),
        h('p', { class: 'muted small' }, 'A token lets a script use the API as you (header "Authorization: Bearer <token>"). It can read and change all your data: keep it secret, give it an expiry and revoke it when done.')),
      form, created,
      tokens.length === 0 ? h('p', { class: 'muted' }, 'No API tokens yet.') : h('div', {}, tokens.map((t) => h('div', { class: 'line' },
        h('div', { class: 'stack-s' }, h('strong', {}, t.name),
          h('span', { class: 'muted small' }, h('code', {}, `${t.prefix}…`), ` · created ${date(t.createdAt)} · `,
            t.expiresAt ? `expires ${date(t.expiresAt)}` : 'never expires', ' · ', t.lastUsedAt ? `used ${ago(t.lastUsedAt)}` : 'never used')),
        h('button', { type: 'button', class: 'btn btn-s btn-danger', onClick: (e) => {
          if (!confirm(`Revoke "${t.name}"? Anything using it stops working at once.`)) return;
          busy(e.currentTarget, async () => {
            await api.delete(`/me/tokens/${encodeURIComponent(t.id)}`);
            toast(`Revoked ${t.name}`);
            await renderTokens(ctx, el);
          });
        } }, 'Revoke')))));
  });
}

function renderPassword({ api }, el, onChanged) {
  const current = h('input', { type: 'password', autocomplete: 'current-password', required: true });
  const next = h('input', { type: 'password', autocomplete: 'new-password', required: true, minlength: '8' });
  const form = h('form', { class: 'stack', onSubmit: (ev) => {
    ev.preventDefault();
    busy(ev.submitter, async () => {
      await api.post('/auth/password', { currentPassword: current.value, newPassword: next.value });
      toast('Password changed. Your other devices were signed out.');
      form.reset();
      await onChanged();
    });
  } },
    h('div', { class: 'grid2' }, field('Current password', current), field('New password (8+ characters)', next)),
    h('div', { class: 'form-actions' }, h('button', { type: 'submit', class: 'btn btn-primary' }, 'Change password')));
  clear(el, h('div', {}, h('h2', {}, 'Password'),
    h('p', { class: 'muted small' }, 'Changing it signs out your other devices (phones sign in again with the new one). API tokens keep working; revoke them above if needed.')), form);
}
