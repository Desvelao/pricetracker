# Price Tracker: User Manual

Price Tracker records what products cost at each store, shows the lowest current price, keeps the price history and
works out the cheapest way to buy a shopping list. Your data lives on your phone.

## How to read this manual

The app comes in two builds that share the same data:

| | **Offline build** (default) | **Sync build** 🌐 |
|---|---|---|
| Everything in this manual except section 13 | Yes | Yes |
| Internet permission | **None**. No network code at all | Yes, used only for sync |
| Sends anything anywhere | Never | Only after you set up sync, and only to the server you type in |
| Settings > Sync, spaces, invites 🌐 | Not present | Yes |

Features that exist **only in the sync build** are marked with 🌐. Everything without that mark works in both builds.

Installing one build over the other keeps all your data (they use the same application id).

## Contents

1. [Getting started](#1-getting-started)
2. [Products](#2-products)
3. [Prices](#3-prices)
4. [Stores](#4-stores)
5. [Shopping lists](#5-shopping-lists)
6. [Shopping mode](#6-shopping-mode)
7. [Scanning receipts](#7-scanning-receipts)
8. [Spending](#8-spending)
9. [Share and import text](#9-share-and-import-text)
10. [Duplicate products](#10-duplicate-products)
11. [Backup and export](#11-backup-and-export)
12. [Settings](#12-settings)
13. [🌐 Sync (sync build only)](#13--sync-sync-build-only)
14. [Privacy and permissions](#14-privacy-and-permissions)
15. [Troubleshooting](#15-troubleshooting)

---

## 1. Getting started

The bottom bar has five tabs: **Products**, **Lists**, **Stores**, **Spending** and **Settings**.

A good first session:

1. In **Stores**, add the shops you buy from.
2. In **Products**, add a product, then record what it costs at each store.
3. In **Lists**, create a shopping list and add products to see where to buy each item.

Set your **currency** (one per installation), **language** and **theme** (System, Light, Dark) in Settings.

## 2. Products

<img src="screenshots/products.png" width="220" alt="Products tab">

* **Add / edit / delete**: tap **Product** on the Products tab. A product has a name, brand, category, notes, package
  size and unit (g, kg, ml, L, unit...), and an optional photo.
* **Priced per unit of measure**: for goods sold loose, such as fruit by the kg, set size 1 and a unit such as kg, L,
  m or dozen. A price is then the price of one unit, and list totals show "≈" because the real amount is an estimate.
* **Favourites**: tap the star, then use the *Favourites* filter.
* **Tags**: free labels such as "snack" or "frozen". A product can have several. Tags are lower-case.
* **Barcodes**: type a code or **Scan** it with the camera. A barcode belongs to one product; saving it on another
  product moves it (the app warns you first). Scanning a code later finds the product, or offers to create one.
* **Photo**: take a photo or choose one. It is scaled down and stored on the phone.
* **Search, sort and filter**: search by name; sort by cheapest, name or recent; filter by store, category, tag or
  favourites.
* **Select several**: long-press a product to select more, then add or remove tags, set a category or delete them in
  one go.

Deleting a product hides its prices and removes it from lists.

## 3. Prices

<img src="screenshots/product-history.png" width="220" alt="Prices by store and price history">

* **Add a price**: open a product and tap **Add price**, or use the quick-add button on the product row. Pick the store,
  date and price. A price can also have its own pack size.
* **Offers**: mark a price as an offer, optionally with an end date. An expired offer is skipped and the previous
  regular price applies again.
* **Headline price**: each product shows its **lowest current price** across stores, with the trend over the last 30 days.
* **History**: a chart and a list of every record. A new price is a new record; the old ones stay as history. You can
  correct or delete a single record.
* **Select several prices**: long-press a record in a product's list to select more, then mark them as offers or
  regular prices, move them to another store, give them one date, or delete them. Deleting the newest price makes the
  one before it current again.
* **Unit price**: the product detail can sort by price per unit (for example per kg), so you can see when a bigger
  pack is not the cheaper one. The headline still shows the lowest pack price.
* **Stale prices**: prices older than your limit (Settings > *Stale after*) are flagged. Tap **Review** to go through
  them: *Still correct* adds a fresh record for today, *New price* lets you enter the new one. Long-press to select
  several and confirm them together.
* 🌐 **Who recorded it**: with sync on, price records show "by *name* (*device*)" so shared households can see who
  added a price.

## 4. Stores

<img src="screenshots/stores.png" width="220" alt="Stores tab">

Add stores on the **Stores** tab. Each store shows how many products have prices there, when it was last updated and
whether it is the cheapest for the product you are looking at.

A store can have an optional **category** (for example "Pharmacy"). A store with a category only appears in a list's
"Prices by store" for items of that category. Leave it empty for a general store.

## 5. Shopping lists

<img src="screenshots/shopping-list.png" width="220" alt="A shopping list with its totals">

Create lists on the **Lists** tab and add products (or create a new product on the spot). Set a quantity for each
item. For products priced per kg or L you set an estimated amount.

At the top of a list you see:

* **Best split**: the lowest possible total when you buy each item at its cheapest store, and which stores that uses.
* **One store for everything**: the total at each store that prices every item. Stores missing some items show a
  partial total and are never ranked as the cheapest.
* **Two-store plan**: the cheapest way to buy everything in at most two stores, and how it compares with the best split.
* **Unpriced items**: items with no price anywhere are listed but left out of all totals.

You can **search** the list, **filter** by status (all, included, skipped, no price), category or tag, and **group**
by category or tag. These only change what you see: totals always cover the whole list.

**Skip** an item to leave it out this time without removing it. Long-press to select several items, then skip,
include or remove them together.

## 6. Shopping mode

<img src="screenshots/shopping-mode.png" width="220" alt="Shopping mode">

Tap **Start shopping mode** on a list and choose the store you are in. The list shows the expected price of each item.

* Tick items as you put them in the basket. A hint tells you if another store is cheaper.
* Use the search box to find an item in a long list. It only hides rows: the totals and the count still include the whole list.
* If the price on the shelf differs from the expected one, enter it: the app saves a new record for this store.
* For items sold by weight, enter the amount and the total at the till; the app works out the price per kg or L.
* Ticked items become a purchase in your **Spending** history (one per list, store and day).

## 7. Scanning receipts

<img src="screenshots/receipt-review.png" width="220" alt="Reviewing a scanned receipt">

Add prices and spending from a paper or digital receipt.

1. Tap **Scan a receipt** and choose **Take a photo**, **Choose an image** or **Import a PDF** (e-receipts).
2. The text is read **on your phone**. Nothing is sent anywhere.
3. On the **review screen** check every line: the store, date and total, and which product each line belongs to.
   Nothing is saved until you have reviewed it. You can match a line to a product, create a new one, edit it or skip it.
4. Tap save. The app adds the prices, records the purchase and **remembers the matches** so the same lines match
   automatically next time.

Good to know:

* Lay the receipt flat, fill the frame, use daylight.
* A check shows whether the lines add up to the total, so you can spot a misread line.
* A discount does not become the regular price: the price record keeps the full price, the purchase keeps what you paid.
* If you already ticked the same shop trip in shopping mode, the review offers to **replace** that purchase so you do
  not count it twice. A receipt with the same store, day and total triggers a duplicate warning.
* **Keep receipt photos** (Settings, off by default) keeps a small copy of the photo with each purchase. Receipt photos
  stay on the phone unless you turn on 🌐 **Receipt photos** under *What this phone syncs*. A backup includes them unless you untick that when you
  export.
* **Receipt parsers** (Settings): describe how a shop lays out its receipt, assign a parser to a store and test it
  against a real receipt. The built-in *Generic* parser is used when none is assigned.

## 8. Spending

<img src="screenshots/spending.png" width="220" alt="Spending tab">

The **Spending** tab shows how much you spent per month, a chart of the last 12 months, a breakdown **by store** and
the list of purchases (from receipts and from shopping mode). Tap a purchase to see its lines or delete it. Deleting a
purchase removes it from spending but keeps the prices it added.

* **Select several purchases**: long-press a purchase to select more from the month shown, then move them to another
  store, give them one date, or delete them. The price history follows a store or date change. When deleting several,
  you can also delete the prices recorded from them; a price that another purchase uses is kept.
* **Remove several lines**: while editing a purchase, long-press a line to select more and remove them. Nothing changes
  until you tap **Save**.

## 9. Share and import text

### Share as text

Send what you see to another app (a chat, a notes app, mail) as plain text. The share sheet also offers **Copy**.

- **A product's prices:** on the product, **⋮ > Share**: the lowest price, then each store's current price
  with its date, unit price and offer.
- **Some price records:** on the product, long-press records to select them, then the share button.
- **A new price:** on Add price, **Save and share** saves the price and then shares it.
- **A shopping list:** **⋮ > Share**, then pick **Checklist with prices**, **Checklist** or **Bullet list**. The
  whole list is sent, whatever the search and filters; skipped items are left out.
- **A store:** the share button sends the store and the current prices shown (the search and filters apply).
- **Spending:** the share button beside the month sends its total, purchases and per-store totals; on a purchase,
  the share button sends its lines and total.

### Import a list from text

Tap **Import** on the Products tab and paste one product per line, or share text to the app (for example from a
Google Keep note). Checkbox marks and quantities such as "2x milk" are understood. Text after a spaced dash
("Milk — 2,10 €") and lines starting with one are ignored, so a list shared from the app imports back as its items. A
review screen shows which lines match existing products, which are new and which are skipped; you can also add them to
a shopping list and tag new products.

## 10. Duplicate products

If two products share a barcode, a banner offers to **Review** them. You can also open any product and choose **Merge a
duplicate into this product**. Prices, barcodes, tags and list entries move to the product you keep and the duplicate
is deleted. This cannot be undone from the app.

## 11. Backup and export

In **Settings > Backup and export**:

* **Export backup**: saves everything to a ZIP file you choose where to keep, including product photos and, unless
  you untick them, kept receipt photos. Older JSON backups still import.
* **Import backup**: **Merge** keeps both sets, and the newer edit wins; a delete beats an older edit. **Replace
  everything** erases this phone's data first. 🌐 Replace is switched off while sync is on, because deleted rows would
  come back from the server; use Merge.
* **Export prices as CSV**: every price record for a spreadsheet. Decimals use a point and dates look like 2026-11-14
  whatever your phone's language.

## 12. Settings

Currency, stale-after days, theme, language, receipt photo setting, receipt parsers, backup and export, and About
(version). 🌐 The sync build adds **Sync**.

## 13. 🌐 Sync (sync build only)

> **Only in the sync build.** The offline build has no internet permission and none of this.

Sync shares your prices, lists and products between phones through a server **you host** (see `server/README.md`).
The phone keeps its own full copy and works without a connection; sync just catches up when it can. **Nothing is sent
until you set it up.**

### Set up

<img src="screenshots/sync-setup.png" width="220" alt="Sync setup dialog">

1. Open **Settings > Sync > Set up sync**.
2. Enter the **Server address**. It must start with `https://` (for example `https://prices.example.com`).
3. Enter a **Username** and **Password** and tap **Create account**, or **Sign in** if you already have one.
   To join with a new account using an invitation, fill in the **Invite code**.
4. Choose a **space** (see below). The app confirms: "This phone's prices and lists are sent to this space, and the
   space's data is merged in. Nothing is deleted."

### Spaces: who you share with

A **space** is a shared set of prices. Each account has a **Private** space. You can:

* create a **New space**,
* **Join with a code** someone gave you,
* **Invite someone**: the app shows a code that works once and expires on the date shown. Give it to the person.

Members have a role, **owner** or **member**. A phone syncs with one space at a time; switching space sends this
phone's data to the new one and merges the new one in.

### Syncing

* **Sync now** runs a sync immediately and shows *Sent n, received n*.
* Sync also runs by itself when the app starts, about 20 seconds after you edit something, and every 3 hours, but only
  while the phone has a network connection.
* The Sync screen shows *Last synced*, or *Last sync failed* with the reason.
* If the server refuses some rows as invalid, the app tells you how many; they are not shared.
* **Sign out** stops syncing. Your data stays on the phone and on the server.

### What is shared

Products, stores, prices (with who recorded them), tags, barcodes, shopping lists, purchases, aliases, receipt parsers
and product photos. Your currency, stale-after days and what finishing a trip does by default follow your account to
every phone; theme, language, sorting and grouping stay on each phone. On a new phone the account's settings win.

<img src="screenshots/sync-scope.png" width="220" alt="What this phone syncs: a switch for each kind of data">

**What this phone syncs** (Settings > Sync) has a switch for each kind of data: Products (with barcodes and tags),
Stores (with receipt parsers), Shopping lists, Purchases, Product photos and Receipt photos. Prices sync while both
Products and Stores are on, and list items need Products too. Switching one off only pauses it on this phone: your
changes here stay here, changes from your other phones wait, and nothing is deleted on the server. Switch it back on
and both sides catch up; what you changed on this phone meanwhile wins. Each phone has its own switches.

**Receipt photos** stay on the phone unless you turn on **Receipt photos** there (off by default).
They then go to the server and your other phones that have it on too. They use server storage, and members of a
household see the receipts of purchases shared there. Turning it off stops sending and fetching them; photos already on
the server stay there.

If two people change the same thing, the **later edit wins**; if the times are equal, a delete wins. Deletions sync too.

### Price feeds

A **feed** publishes the prices you choose, read-only, to other people on the same server. Open
**Settings > Sync > Price feeds**. You can keep several feeds, for example one per kind of product.

<img src="screenshots/price-feed.png" width="220" alt="A price feed with who can see it and its products">

* **New feed** creates one. Each feed has its own screen: choose **who can see it** (Off, Only people I add, or Everyone
  on this server), share a store or **All my prices**, add products one by one, rename it or delete it.
* **Feeds to follow** lists the feeds other people publish; switch one on to follow it. Prices from feeds you follow
  show on matching products (same barcode, or linked) and count in list totals. They are read-only.
* On **Products**, a feed mark shows the products you share in a feed, **Feed** filters by it, and the **Feeds** bulk
  action adds or removes the selected products. A **Mine | Feeds** switch lets you browse the products of the feeds you follow.

<img src="screenshots/products-feeds.png" width="220" alt="Products with feed marks and the Mine and Feeds switch">

### Privacy

The app talks only to the server address you entered. The server stores your password hashed and never shows a space to
non-members.

## 14. Privacy and permissions

| Permission | Where | Why |
|---|---|---|
| Camera | Both builds, asked on first use | Barcode scanning, product photos and receipt photos. Only used while the screen is open; nothing is recorded or sent. |
| Internet 🌐 | **Sync build only** | Talking to the server you set up. The offline build does not have it. |

There are no analytics, no ads and no remote configuration in either build. Receipts are read on the phone.

## 15. Troubleshooting

| Problem | What to do |
|---|---|
| "No text found" on a receipt | The photo is too dark or blurry, or it is not a receipt. Retake it flat, in daylight, or import the PDF. |
| A PDF cannot be read | If it is password protected, remove the password first. Only the first pages are read; add missing items by hand. |
| Many lines are "Needs a product" | Normal for the first receipts from a store. Matches are remembered for next time. |
| Totals show "≈" | The list has loose items (per kg or L) whose amount is estimated. |
| A list total is "partial" | That store does not price every item. |
| Backup says "not a valid backup file" or "newer version" | Use a file exported by this app, and update the app if the file came from a newer version. |
| 🌐 "The server address must start with https://" | Use a secure address; plain HTTP is not allowed in release builds. |
| 🌐 "Cannot reach the server" | Check the address and your connection. Your data is safe on the phone and will sync later. |
| 🌐 Replace import is greyed out | Turn to Merge, or sign out of sync first. |
