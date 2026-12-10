# Changelog

All notable changes to this project are documented here.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses
[Semantic Versioning](https://semver.org/). Add every user-visible change under `Unreleased`; the release
workflow publishes the matching section as the GitHub Release notes.

## [Unreleased]

### Added

#### Both builds
- Shopping mode has a search box: it filters the items shown (the totals and the "n of m" counter still count the whole list).
- Share: a product's prices, selected price records, a new price ("Save and share"), a shopping list (checklist with
  prices, checklist or bullet list), a store's prices, a month of spending and a purchase open the share sheet, which
  also offers Copy. Text import ignores what follows a spaced dash, so a shared list imports back as its items.

#### Sync build
- Households. Create a shared space, invite people with a code or add them by username, move all your data there or
  share a single list (its products, prices and stores go with it); members edit everything together. A list shared in
  a household shows "Shared with <household>" on the Lists screen.
- Price feeds. Publish your prices (all, or by store or product) to people you choose or to everyone on the server, and
  follow other people's feeds: their prices show, read-only and labelled with the author, on your products with the
  same barcode (or ones you link), and count in list totals and plans unless you turn them off. Turning your feed off
  removes the published prices and keeps your choices for next time; you can also delete your feed, and an owner can
  delete a household.
- Several price feeds per account. Settings > Sync > Price feeds lists your feeds (name, who sees it, how many products)
  and the feeds you follow; "New feed" creates one, and each feed has its own screen to rename it, choose who can see
  it, share a store or all your prices, add or remove products one by one (long-press to select several) and delete it.
  Products shows a feed mark on products shared in a feed, a "Feed" filter, and a "Feeds" bulk action to add or remove
  the selected products; a product's menu has "Feeds…" to tick the feeds it is shared in.
- Products has a "Mine | Feeds" switch. Feeds lists every product in the feeds you follow, with its price and author,
  filtered like your own (store, price, category, sort): add it to your products (a linked copy) or link it to one of
  yours, and "Follow feeds" is one tap away. Pull down on Products or Lists to sync, and the app syncs whenever it is
  opened.
- A status button in the Products, Lists, Stores and Spending headers while signed in: it spins while syncing, shows a
  crossed-out cloud when the server cannot be reached (or the app is too old, or storage is full) and a cloud with a
  tick when all is well; tapping it syncs now.
- "What this phone syncs" in Settings > Sync has a switch for each kind of data: products, stores, shopping lists,
  purchases, product photos and receipt photos. Switching one off pauses it on this phone; nothing is deleted on the
  server. Switching it back on catches up both ways, and changes made on this phone meanwhile win.
- Receipt photos can sync (off by default, under "What this phone syncs"). They use server storage, and household
  members see the receipts of shared purchases.
- Currency, stale-after days and the default for finishing a trip now follow your account to every phone. On a new
  phone the account's settings win. Theme, language, sorting and grouping stay on each phone.
- Connect to several servers at once. Sign in to more than one (for example a household on a friend's server), or add a
  server without an account to follow its public price feeds. Your own data syncs with the server where "Sync my data
  here" is on (one at most); households and feeds sync with their own servers.
- Settings > Sync shows how much storage your account uses on the server (your data, the households you created and
  product photos), and warns when it is full. Changes that do not fit wait on the phone and are sent once the server's
  admin gives the account more space.

#### Sync server
- A web app at `/web/` where you sign in with your sync account and manage your data from a browser: products (search,
  filters, bulk edits, CSV), a product's details, barcodes, tags and prices, stores, your households (members, invite
  codes, moving your data in) and price feeds (publish yours, follow and browse others, add or link their products).
  Changes reach your phones on their next sync.
- The admin page, the account page and the web app carry PriceTracker's name, icon and version. In the web app a
  household's owner sees its open invite codes and can revoke them, members show when they joined, and price feeds
  show their followers and, before you follow one, how many products, stores and prices it has.

### Changed

#### Both builds
- Search boxes inside lists (list, store and purchase detail, receipt names) move to the top of the view when tapped
  again or typed in, even after scrolling, so the matches stay visible above the keyboard.
- Settings is grouped into sections (General, Appearance, Shopping, Receipts, Backup and export, About), the theme,
  language and shopping-row choices mark the current option, and About is a row of its own.
- Shopping mode rows are much more compact: two lines per item (name, quantity and a pencil for a different price;
  then the expected price, offer and cheaper store), and a bought item shrinks to one line with what you paid. A
  one-line layout is also available from the button in shopping mode or Settings > Shopping mode rows.
- A purchase's items are listed by name, with a search box, category and tag filters, a sort (name, amount or receipt
  order) and grouping by category or tag.

#### Sync build
- Its own launcher icon, indigo with sync arrows in the badge, so it is easy to tell apart from the offline build.
- Works with the new server. Sign in again (Settings > Sync); this phone then sends all its data. Edits made on two
  phones at the same time now merge field by field, product photos sync as attachments, and a new setting sends photos
  only on Wi-Fi.
- A failed sign-out now shows its error instead of closing silently.

#### Sync server
- Rebuilt on synckit, with an admin web UI (`/admin/`), shared spaces, price feeds, file attachments and cheapest-store
  stats. Accounts and data from the previous server are not carried over.

## [0.1.0] - 2026-11-28

First release.

### Added
- Offline price tracker: products and stores, dated price records, price history, shopping lists with best-split and
  single-store totals, shopping mode, barcodes, product photos, receipt scanning, spending history, CSV export and
  ZIP backup.
- A second `sync` build that syncs with a self-hosted server.
