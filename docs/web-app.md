# Web app (`/web/`): limits and differences from the mockups

The sync server serves a web app at `/web/` (`server/.../WebUi.kt`, pages in
`server/src/main/resources/pricetracker-web/`). Users sign in with their sync account and manage their data from a
browser. It uses only synckit's existing API (`/api/sync/pull`, `/api/sync/push`, spaces, members, invites, feeds),
the same way a phone does, so validation, roles and quotas apply unchanged. What it does is listed in
`server/README.md` ("Web app"). This file lists what it does not do, and where it differs from the mockups (the
design canvas "Sync server web UI: my data, households and feeds", 2026-12-05).

## Done in synckit since the first version

synckit now has these (2026-12-05), and the web app uses them:

- **Invite codes:** the owner's household page lists unexpired invites (role, who made it, expiry, who used it) and
  revokes unused ones. A code itself is still shown **only once**, when it is made: synckit stores codes hashed, so
  there is no "Copy" for older codes.
- **Members:** a "Joined" column. Memberships made before this synckit version have no date and show blank.
- **Feeds:** follower counts (My feeds, Following, Discover) and, on Discover, each feed's products, stores and
  prices and when it last changed.
- **Branding:** the admin UI, the account page and the web app show PriceTracker's name, icon (from the launcher
  icon) and version instead of synckit's.

## Still not available

| Mockup | Now | What synckit would need |
|---|---|---|
| Household > Members: "Last sync" | Not shown (skipped for now: who may see it is undecided) | The newest `last_seen` of a member's devices on `Member` |
| Products: "Last sync from Pixel 8, 12 min ago" | Not shown (Devices on `/account/` has each device's last use) | — (could be read from `/api/devices`; left out) |

## Left out on purpose (could be added later)

- **Shopping lists, purchases, receipt parsers and receipt names (aliases)** have no pages yet. The mockup's sidebar
  showed them; the web sidebar shows only Products, Stores, Households and Price feeds. Their records still move
  with "Move all my personal data here".
- **Product photos are view-only.** Replacing or removing one would mean scaling and uploading a JPEG the way the
  phone does (480 px, `photoUpdatedAt`, the `photo` attachment). Photos are taken in the app.
- **Merging duplicate products** (the app's `ProductMerger`) is not offered.
- **A price's store cannot be changed** with "Correct" (the app writes a copy under a new id and deletes the old
  one). Delete the price and add a new one.
- **Remote (feed) prices are not counted** in the web's "Best price" or current prices. They are only shown on the
  feed's own page. In the app they count once a product matches.
- **No list totals, two-store plan, stale review, spending history or unit prices** on the web.
- **Devices, API tokens, password** are on the web app's own Account page (same synckit API as `/account/`, which
  keeps a separate session and would ask to sign in again).
- **English only.** The app is in English and Spanish.

## How it behaves differently from the app

- **Loads everything at sign-in.** The page pulls all records of the user's spaces and followed feeds into the
  browser, like a phone's first sync. That is fine for thousands of records. Very large accounts would need
  server-side paging.
- **Not live.** It pulls again after each change, on "Refresh", and when the tab regains focus (at most every 30
  seconds). An edit made on a phone meanwhile is merged by the server field by field, as between two phones.
- **Session per tab.** The session is kept in `sessionStorage`. Closing the tab without "Sign out" leaves its
  device ("Web (Chrome)" etc.) in the account until it expires or is removed on `/account/`.
- **Feed or household:** a shared space counts as a feed when it is published, followed without a role, or the
  target of the user's feed rules (the phone's `Spaces.refresh`). A members-only feed you were added to as a
  viewer is listed under Price feeds, where the phone would list it as a household.
- **Quota:** pushes say they retry quota rejections, so the server enforces the storage quota. A refused change is
  reported ("Your storage is full") and is not kept for a retry as on the phone.
- **Deleting your feed** deletes the space; the server switches its rules off (`onSpaceDelete`).
