// Households: shared spaces that hold a whole catalogue. Create or join one, see what is in it and who is in it;
// the owner adds and removes members, makes invite codes, renames or deletes it; members can leave.
import { h, clear, field, select, num, date, toast, busy, dialog } from './dom.js';
import { isLive } from './data.js';

const ROLES = [['editor', 'Editor (can change data)'], ['viewer', 'Viewer (read only)']];
const ROLE_LABEL = { owner: 'Owner', editor: 'Editor', viewer: 'Viewer' };

export async function render(ctx) {
  const { data, main, params } = ctx;
  const list = data.households();
  main.append(h('div', { class: 'page-head' },
    h('div', {}, h('h1', {}, 'Households'),
      h('p', {}, 'Shared spaces that hold a whole catalogue: everyone in a household sees the same products, stores, prices and lists. New data stays in your personal space until you move it.')),
    h('div', { class: 'inline' },
      h('button', { type: 'button', class: 'btn', onClick: () => joinDialog(ctx) }, 'Join with a code'),
      h('button', { type: 'button', class: 'btn btn-primary', onClick: () => createDialog(ctx) }, 'Create household'))));

  if (!list.length) {
    main.append(h('div', { class: 'card empty' }, 'You are not in any household. Create one and invite the people you shop with, or join one with a code someone gave you.'));
    return;
  }
  const current = list.find((s) => s.id === params[0]) ?? list[0];
  main.append(h('div', { class: 'space-cards', role: 'group', 'aria-label': 'Your households' }, list.map((s) => h('button', {
    type: 'button', class: 'space-card', 'aria-pressed': s.id === current.id ? 'true' : 'false', onClick: () => ctx.go(`#/households/${s.id}`),
  },
    h('span', { class: 'inline' }, h('strong', {}, s.name), h('span', { class: s.role === 'owner' ? 'pill pill-accent' : 'pill' }, ROLE_LABEL[s.role] ?? 'Member')),
    h('span', { class: 'muted small' }, s.role === 'owner' ? 'Created by you' : `Owned by ${s.owner}`)))));
  await detail(ctx, current);
}

async function detail(ctx, s) {
  const { api, data, main } = ctx;
  const owner = s.role === 'owner';
  const count = (type) => [...data.records.values()].filter((r) => r.spaceId === s.id && r.type === type && isLive(r)).length;

  main.append(h('div', { class: 'tiles' },
    [['Products', 'product'], ['Stores', 'store'], ['Prices', 'price'], ['Shopping lists', 'list'], ['Purchases', 'purchase']].map(([label, type]) =>
      h('div', { class: 'card tile' }, h('div', { class: 'label' }, label), h('div', { class: 'value' }, num(count(type)))))));

  const members = h('section', { class: 'card card-flush wide' });
  const side = h('div', { class: 'narrow stack' });
  main.append(h('div', { class: 'cols' }, members, side),
    h('section', { class: 'card spread' },
      h('div', {}, h('h2', {}, 'Browse this household'), h('p', { class: 'muted small' }, 'Products and stores in it, with everything else.')),
      h('a', { class: 'btn', href: `#/products?space=${s.id}` }, 'Products in this household')));

  // Members
  try {
    const { members: list } = await api.get(`/spaces/${encodeURIComponent(s.id)}/members`);
    const username = h('input', { type: 'text', placeholder: 'Username', 'aria-label': 'Username', required: true });
    const role = select(ROLES, 'editor', { 'aria-label': 'Role' });
    clear(members,
      h('div', { class: 'card-head' }, h('h2', {}, `Members (${list.length})`),
        owner ? h('form', { class: 'inline', onSubmit: (ev) => {
          ev.preventDefault();
          busy(ev.submitter, async () => {
            const m = await api.post(`/spaces/${encodeURIComponent(s.id)}/members`, { username: username.value.trim(), role: role.value });
            toast(`Added ${m.username}`);
            ctx.rerender();
          });
        } }, username, role, h('button', { type: 'submit', class: 'btn' }, 'Add')) : null),
      h('table', {},
        h('thead', {}, h('tr', {}, h('th', {}, 'Member'), h('th', {}, 'Role'), h('th', {}, 'Joined'), h('th', { class: 'actions' }, h('span', { class: 'sr-only' }, 'Actions')))),
        h('tbody', {}, list.map((m) => h('tr', {},
          h('td', { class: 'strong' }, m.username, m.username === data.me ? h('span', { class: 'muted' }, ' (you)') : null),
          h('td', {}, owner && m.role !== 'owner'
            ? select(ROLES.map(([v, l]) => [v, l.split(' ')[0]]), m.role, { 'aria-label': `Role of ${m.username}`, onChange: (e) => busy(e.target, async () => {
              await api.patch(`/spaces/${encodeURIComponent(s.id)}/members/${encodeURIComponent(m.userId)}`, { role: e.target.value });
              toast(`${m.username} is now ${ROLE_LABEL[e.target.value].toLowerCase()}`);
            }) })
            : ROLE_LABEL[m.role] ?? m.role),
          h('td', { class: 'muted nowrap' }, m.joinedAt ? date(m.joinedAt) : ''),
          h('td', { class: 'actions' }, owner && m.role !== 'owner' ? h('button', { type: 'button', class: 'btn btn-s', onClick: (e) => {
            if (!confirm(`Remove ${m.username} from ${s.name}? The household's data leaves their phones.`)) return;
            busy(e.currentTarget, async () => {
              await api.delete(`/spaces/${encodeURIComponent(s.id)}/members/${encodeURIComponent(m.userId)}`);
              toast(`Removed ${m.username}`);
              ctx.rerender();
            });
          } }, 'Remove') : null))))));
  } catch (e) {
    clear(members, h('div', { class: 'card-head' }, h('h2', {}, 'Members')), h('div', { class: 'empty' }, e.message));
  }

  // Invite codes (owner): a new code is shown once; the list shows every unexpired invite, without its code.
  if (owner) {
    const out = h('div', {});
    const list = h('div', {});
    const role = select(ROLES, 'editor', { 'aria-label': 'Role for the invite' });
    const base = `/spaces/${encodeURIComponent(s.id)}/invites`;
    const loadInvites = async (fresh) => {
      try {
        const { invites } = await api.get(base);
        clear(list, invites.length === 0 ? h('p', { class: 'muted small' }, 'No open invites.') : invites.map((inv) => h('div', { class: 'line' },
          h('div', { class: 'stack-s' },
            h('span', {}, h('strong', {}, ROLE_LABEL[inv.role] ?? inv.role), inv.id === fresh ? h('span', { class: 'pill pill-accent' }, 'New') : null),
            h('span', { class: 'muted small' }, inv.usedBy
              ? `Used by ${inv.usedBy}${inv.usedAt ? ` on ${date(inv.usedAt)}` : ''}`
              : `Made by ${inv.createdBy}${inv.createdAt ? ` on ${date(inv.createdAt)}` : ''} · expires ${date(inv.expiresAt)}`)),
          inv.usedBy ? h('span', { class: 'pill pill-ok' }, 'Used') : h('button', { type: 'button', class: 'btn btn-s', onClick: (e) => {
            if (!confirm('Revoke this invite? Its code stops working at once.')) return;
            busy(e.currentTarget, async () => {
              await api.delete(`${base}/${encodeURIComponent(inv.id)}`);
              if (inv.id === fresh) clear(out);
              toast('Invite revoked');
              await loadInvites();
            });
          } }, 'Revoke'))));
      } catch (e) {
        clear(list, h('p', { class: 'muted small' }, e.message));
      }
    };
    side.append(h('section', { class: 'card stack-s' },
      h('h2', {}, 'Invite codes'),
      h('p', { class: 'muted small' }, 'Give a code to someone with an account on this server: they enter it in the app (Settings > Sync > Shared spaces) or here, under "Join with a code". A code works for 7 days and is shown only when it is made.'),
      h('div', { class: 'inline' }, role, h('button', { type: 'button', class: 'btn', onClick: (e) => busy(e.currentTarget, async () => {
        const inv = await api.post(base, { role: role.value });
        clear(out, h('div', { class: 'code-box' },
          h('code', {}, inv.code),
          h('span', { class: 'small' }, `Expires ${new Date(inv.expiresAt).toLocaleString()}. Copy it now: it is not shown again.`),
          navigator.clipboard ? h('button', { type: 'button', class: 'btn btn-s', onClick: () => navigator.clipboard.writeText(inv.code).then(() => toast('Code copied')) }, 'Copy') : null));
        await loadInvites(inv.id);
      }) }, 'New code')),
      out, list));
    await loadInvites();
  }

  // Actions
  const actions = h('section', { class: 'card stack-s' }, h('h2', {}, 'Household'));
  side.append(actions);
  if (data.canWrite(s.id)) {
    const personal = data.personalRecords();
    actions.append(
      h('button', { type: 'button', class: 'btn', disabled: personal.length === 0, onClick: (e) => {
        if (!confirm(`Move all ${num(personal.length)} records of your personal space into ${s.name}? Everyone in it will see and can edit them. They do not move back by themselves.`)) return;
        busy(e.currentTarget, async () => {
          await data.push(personal.map((r) => data.move(r, s.id)));
          toast(`Moved ${num(personal.length)} records to ${s.name}`);
          ctx.rerender();
        });
      } }, 'Move all my personal data here'));
  }
  if (owner) {
    actions.append(
      h('p', { class: 'muted small' }, 'Its records count against your storage, as you created it.'),
      h('button', { type: 'button', class: 'btn', onClick: () => renameDialog(ctx, s) }, 'Rename'),
      h('button', { type: 'button', class: 'btn btn-danger', onClick: (e) => {
        if (!confirm(`Delete ${s.name} and everything in it? Its data leaves every member's phone, yours too. This cannot be undone.`)) return;
        busy(e.currentTarget, async () => {
          await api.delete(`/spaces/${encodeURIComponent(s.id)}`);
          data.dropSpace(s.id);
          await data.refresh();
          toast(`Deleted ${s.name}`);
          ctx.go('#/households');
        });
      } }, 'Delete household'));
  } else {
    actions.append(
      h('p', { class: 'muted small' }, `Owned by ${s.owner}; its records count against their storage. Leaving removes its data from your phones; your personal data stays.`),
      h('button', { type: 'button', class: 'btn btn-danger', onClick: (e) => {
        if (!confirm(`Leave ${s.name}? Its data leaves your phones.`)) return;
        busy(e.currentTarget, async () => {
          await api.post(`/spaces/${encodeURIComponent(s.id)}/leave`);
          data.dropSpace(s.id);
          await data.refresh();
          toast(`You left ${s.name}`);
          ctx.go('#/households');
        });
      } }, 'Leave household'));
  }
}

function createDialog(ctx) {
  const { api, data } = ctx;
  const name = h('input', { type: 'text', required: true, maxlength: '200', placeholder: 'e.g. Home' });
  return dialog('Create a household', h('div', { class: 'stack' }, field('Name', name),
    h('p', { class: 'note' }, 'It starts empty. Move data into it afterwards: everything ("Move all my personal data here"), or chosen products from Products.')), {
    submit: 'Create',
    onSubmit: async () => {
      if (!name.value.trim()) throw new Error('Give it a name.');
      const s = await api.post('/spaces', { name: name.value.trim() });
      await data.refresh();
      toast(`Created ${s.name}`);
      ctx.go(`#/households/${s.id}`);
    },
  });
}

function joinDialog(ctx) {
  const { api, data } = ctx;
  const code = h('input', { type: 'text', required: true, autocomplete: 'off', placeholder: 'Invite code' });
  return dialog('Join a household', h('div', { class: 'stack' }, field('Code', code)), {
    submit: 'Join',
    onSubmit: async () => {
      const s = await api.post('/invites/accept', { code: code.value.trim() });
      await data.loadSpaces();
      await data.pullSpace(s.id);
      toast(`You joined ${s.name}`);
      ctx.go(`#/households/${s.id}`);
    },
  });
}

function renameDialog(ctx, s) {
  const { api, data } = ctx;
  const name = h('input', { type: 'text', required: true, maxlength: '200', value: s.name });
  return dialog('Rename household', h('div', { class: 'stack' }, field('Name', name)), {
    onSubmit: async () => {
      if (!name.value.trim()) throw new Error('Give it a name.');
      await api.patch(`/spaces/${encodeURIComponent(s.id)}`, { name: name.value.trim() });
      await data.loadSpaces();
      toast('Renamed');
      ctx.rerender();
    },
  });
}
