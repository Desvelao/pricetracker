# SERVER_UI_PLAN.md

> **Status: planned, not implemented.** Written for a later session. Nothing below exists in the code yet.
> **Confirm first:** this plan reads "accounts should be able to manage the published spaces" as *every account signs in on
> the web and manages the spaces it belongs to*, with *only the first account* (the server owner) also getting `/admin`.
> If that is not what was meant, change the Pages section before building.
> Decisions already made: read-only price viewer included (option 3), admin = first account only.

# Sync server web UI (accounts manage their spaces, owner admin, read-only data viewer)

## Context
The Phase 5 server (`server/`, Ktor + PostgreSQL) is a JSON API only; the only client is the app. The user wants a web UI:
a small admin page plus a read-only viewer of synced prices (their option 3), and "accounts should be able to manage the
published spaces". Access for the admin tier: only the first account (the server owner). Interpretation to confirm on review:
**every account** signs in on the web and manages the spaces *it belongs to*; **the first account additionally** gets `/admin`
(server-wide accounts and spaces). Admin sees counts, not other people's price data.

## Approach (no JS framework, same container)
Server-rendered HTML with `ktor-server-html-builder` (kotlinx.html escapes all text), one stylesheet served from resources
(`/static/app.css`), no inline script/style so the CSP can be strict. Routes live next to the API; `/v1/*` and `/health` unchanged.

### Auth and safety
- Migration `V2__web.sql`: `account.is_admin BOOLEAN NOT NULL DEFAULT FALSE` (set TRUE for the earliest account; `Store.register`
  sets it for the first account) and table `web_session(token_hash, account_id, csrf, created_at, expires_at)`.
- `POST /login` reuses `Store.login`'s password check and `LoginLimiter`; cookie `sid` = random token (hash stored),
  `HttpOnly; SameSite=Strict; Path=/; Secure` (Secure unless env `INSECURE_COOKIES=true`, for local http), 7-day expiry, `POST /logout` deletes it.
- Every POST needs the session's CSRF token (hidden field); mismatch = 403. Destructive actions (delete space/account) use a
  confirm page where the name must be typed.
- Headers on every web response: `Content-Security-Policy: default-src 'self'; frame-ancestors 'none'`, `X-Content-Type-Options: nosniff`,
  `Referrer-Policy: no-referrer`, `Cache-Control: no-store`. Non-members and non-admins get 404, as in the API.
- Never render or log tokens/passwords; row JSON is shown through typed fields only (escaped).

### Pages
- `/` -> `/spaces`. `/login`.
- `/spaces`: the account's spaces (role, members, rows, last change). Create space.
- `/spaces/{id}`: members list; owner can invite (shows the one-time code, reuse `Store.createInvite`), remove a member, rename, delete space
  (typed confirmation); a member can leave (an owner cannot, must delete). Row counts per table; link to the viewer.
- `/spaces/{id}/data/{table}?page=`: read-only, paginated (50/page) tables for product, store, price (with product and store names resolved
  from `row_state`, price formatted from cents + currency, offer flag, recorded by/device), list/item, purchase. Deleted rows hidden by default (toggle).
  Product photos via the existing photo endpoint (members only).
- `/admin` (first account only): server stats; accounts (created, last session, spaces owned) with revoke-all-sessions and delete
  (blocked while it solely owns a space: delete or hand over first); all spaces (owner, members, row counts, size) with delete. No data browsing.
- Account page `/account`: change password (revokes other web and app sessions).

## Code changes
- `server/build.gradle.kts`: add `io.ktor:ktor-server-html-builder:$ktor`.
- `server/src/main/resources/db/migration/V2__web.sql`; `Store.kt`: new methods `webLogin/webSession/webLogout`, `spaceDetail`, `renameSpace`,
  `removeMember`, `leaveSpace`, `deleteSpace` (deletes `row_state`, `photo`, `invite`, `membership`, `space` in one transaction), `spaceCounts`,
  `browse(spaceId, table, page, includeDeleted)`, `listAccounts`, `deleteAccount`, `revokeSessions`, `changePassword`. Keep SQL portable (H2 + PostgreSQL).
- New `server/src/main/kotlin/.../server/Web.kt` (routes + pure HTML functions) and `WebSecurity` helpers (cookie, CSRF, headers); mount from `Application.module`.
- `server/src/main/resources/static/app.css` (light/dark via `prefers-color-scheme`, mobile friendly).
- Android client (small): in `SyncEngine.syncOnce` map HTTP 404 on push/pull to "This space no longer exists or you were removed. Choose a space in Settings."
  (non-retry) so a deleted/left space is explained instead of "Server error". Add a `SyncApiTest`-style case if cheap.
- Docs: `server/README.md` (UI, `INSECURE_COOKIES`, reverse proxy must pass HTTPS), `AGENTS.md` server rules (CSRF on every POST, CSP, no inline JS,
  404 for non-members, admin = `is_admin`), compose env passthrough for `INSECURE_COOKIES`.

## Reuse
`Store.requireMember`, `Store.createInvite`/`acceptInvite`, `Security.hashPassword/verifyPassword/newToken/sha256`, `LoginLimiter`, the `tx`/`query`/`exec`
helpers and `ApiException` + StatusPages in `Main.kt`, and the existing H2/PostgreSQL test harness in `SyncTest.kt`.

## Verification
- New `WebTest` (testApplication, H2; also run via `make stack-test`): login/logout and cookie flags; POST without or with a wrong CSRF = 403; non-member gets 404 on
  `/spaces/{id}` and the viewer; member cannot rename/delete/remove; owner can invite, remove a member, rename, delete (all data gone, phones get 404);
  `/admin` is 404 for a non-admin and works for the first account; deleting a sole owner is blocked; a product named `<script>alert(1)</script>` is escaped
  in the viewer; pagination boundaries; security headers present; password change revokes other sessions.
- `make server-test`, `make stack-test`, `docker compose up -d --build server`, then `curl -c jar` through login and a page fetch; the user opens
  `http://127.0.0.1:8080/` in a browser (screenshot check with the browser tool if available).
- Android: standard check still green (`make test`) after the small 404 message change.
