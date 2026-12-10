// Client for synckit's JSON API (/api). The session lives in sessionStorage (gone when the tab closes); the protocol
// headers go on every call; the access token is refreshed once on a 401.

const PROTOCOL = '1';
const SESSION_KEY = 'pricetracker.web.session';

export class ApiError extends Error {
  constructor(status, code, message) {
    super(message || `HTTP ${status}`);
    this.status = status;
    this.code = code;
  }
}

export class Api {
  constructor() {
    this.session = JSON.parse(sessionStorage.getItem(SESSION_KEY) || 'null');
    this.appSchema = 1;
    this.onSignedOut = () => {};
    this.refreshing = null;
  }

  get signedIn() { return !!this.session; }
  get username() { return this.session?.user?.username ?? ''; }
  get personalSpaceId() { return this.session?.personalSpaceId ?? null; }

  save(tokens) {
    this.session = tokens;
    if (tokens) sessionStorage.setItem(SESSION_KEY, JSON.stringify(tokens));
    else sessionStorage.removeItem(SESSION_KEY);
  }

  /** Server and app versions; needs no headers, so it runs first. */
  async version() {
    const res = await fetch('/api/version');
    if (!res.ok) throw new ApiError(res.status, null, 'The server did not answer /api/version');
    const v = await res.json();
    this.appSchema = v.appSchema;
    return v;
  }

  async login(username, password) {
    const tokens = await this.request('POST', '/auth/login', { username, password, deviceName: deviceName() }, { auth: false });
    this.save(tokens);
    return tokens;
  }

  async logout() {
    try { await this.request('POST', '/auth/logout'); } catch (_) { /* signing out anyway */ }
    this.save(null);
  }

  headers(token) {
    const h = { 'X-Synckit-Protocol': PROTOCOL, 'X-App-Schema': String(this.appSchema) };
    if (token) h.Authorization = `Bearer ${token}`;
    return h;
  }

  get(path) { return this.request('GET', path); }
  post(path, body) { return this.request('POST', path, body ?? {}); }
  patch(path, body) { return this.request('PATCH', path, body); }
  delete(path) { return this.request('DELETE', path); }
  /** A file (a product photo), as a Blob. */
  blob(path) { return this.request('GET', path, undefined, { raw: true }); }

  /** Calls /api + [path]. Returns parsed JSON, null for 204, or a Blob when raw. */
  async request(method, path, body, { auth = true, raw = false, retried = false } = {}) {
    const headers = this.headers(auth ? this.session?.accessToken : null);
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const res = await fetch(`/api${path}`, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
    if (res.status === 401 && auth && !retried && this.session) {
      await this.refresh();
      return this.request(method, path, body, { auth, raw, retried: true });
    }
    if (!res.ok) {
      let err = null;
      try { err = await res.json(); } catch (_) { /* not JSON */ }
      if (res.status === 401 && auth) { this.save(null); this.onSignedOut(); }
      throw new ApiError(res.status, err?.code, err?.message || `${method} ${path} failed (${res.status})`);
    }
    if (raw) return res.blob();
    if (res.status === 204) return null;
    const text = await res.text();
    return text ? JSON.parse(text) : null;
  }

  /** One refresh at a time: parallel 401s share it (a refresh token works once). */
  refresh() {
    if (!this.refreshing) {
      this.refreshing = (async () => {
        const res = await fetch('/api/auth/refresh', {
          method: 'POST',
          headers: { ...this.headers(null), 'Content-Type': 'application/json' },
          body: JSON.stringify({ refreshToken: this.session.refreshToken }),
        });
        if (!res.ok) { this.save(null); this.onSignedOut(); throw new ApiError(401, 'UNAUTHORIZED', 'Signed out'); }
        this.save(await res.json());
      })().finally(() => { this.refreshing = null; });
    }
    return this.refreshing;
  }
}

function deviceName() {
  const ua = navigator.userAgent;
  const browser = /Firefox\//.test(ua) ? 'Firefox' : /Edg\//.test(ua) ? 'Edge' : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : 'browser';
  return `Web (${browser})`;
}
