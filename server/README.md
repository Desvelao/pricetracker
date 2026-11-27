# Price Tracker sync server

A small Ktor + PostgreSQL server that lets several phones share one price book. The app works offline and syncs
whenever it can reach this server. You host it yourself; nothing here is a hosted service.

## Run it

```bash
export POSTGRES_PASSWORD='choose-a-long-random-password'
docker compose up -d --build server        # starts PostgreSQL and the server on 127.0.0.1:8080
curl http://127.0.0.1:8080/health          # ok
```

The server listens on `127.0.0.1:8080` only. **Put your own HTTPS reverse proxy in front of it** (Caddy, nginx,
Traefik) and give the app that `https://` address: the app refuses plain `http://` in release builds, because the
account token travels in every request.

| Variable | Default | Meaning |
|---|---|---|
| `POSTGRES_PASSWORD` | `change-me` | Database password (compose passes it to both containers). Change it. |
| `OPEN_SIGN_UP` | `false` | `false`: only the first account and people holding an invite code can register. |
| `TRUSTED_PROXY_HEADER` | unset | Header your reverse proxy sets with the real client address, e.g. `X-Forwarded-For` (the last entry is used). Set it when behind a proxy that overwrites the header, so rate limits apply per client and not to the proxy. |
| `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD`, `PORT` | see `Main.kt` | When you run the image without compose. |

Migrations (Flyway, `src/main/resources/db/migration`) run on start. Back up the `pgdata` volume.

## Using it from the app

Install the **sync** build of the app, then Settings > Sync > Set up sync: server address, username, password.
The first account is created with "Create account". It gets a private space automatically. To share a space, open
Settings > Sync > Space > Invite someone, and give the code to the other person: they choose "Create account" with
the code (or "Join with a code" if they already have an account).

A phone keeps one dataset and syncs it with one space at a time. Switching space sends this phone's data to the new
space and merges the space's data in; nothing is deleted on either side.

## How sync works

* Every row has a UUID, `updatedAt` and `deletedAt`. A device queues the rows it changed, **pushes** them, then
  **pulls** everything after its cursor. The server numbers accepted changes per space (`seq`).
* The later `updatedAt` wins per row; with equal timestamps a delete wins. So a delete beats an older edit, a newer
  edit beats an older delete, and sending the same change twice changes nothing. Price records are append-only in the
  app, so they do not conflict.
* The server validates every change (table, id format, size, plausible time, price and date ranges) and never trusts
  the client: who recorded a price is taken from the signed-in account, not from the row. Product photos (JPEG, 300 KB
  max, only for a product that exists in the space, 5000 photos / 500 MB per space) are stored separately and removed
  with their product.
* Access: a bearer token per sign-in (stored hashed), passwords hashed with PBKDF2, failed logins and sign-ups
  rate-limited, and a space is invisible (404) to anyone who is not a member.

## Sessions, accounts and limits

* A session (token) stops working after **90 days without use**; using it keeps it alive. Signing in again on the same
  device replaces that device's old session. Expired sessions and old invite codes are cleaned up at sign-in.
* Changing the password (`POST /v1/auth/password`) signs every other device out. `POST /v1/spaces/{id}/leave` leaves a
  space (the last member takes the space's data with them; an owner leaving hands ownership on) and
  `POST /v1/auth/delete-account` deletes the account. The app does not have screens for these yet.
* Deleted rows stay on the server as tombstones (the row with `deletedAt`), on purpose: a phone that was offline for a
  long time must still learn about the delete. Dropping them is only safe once every device has pulled past them, which
  the server cannot know, so there is no retention job. Deleting an account removes its name (`recordedBy`) from the
  price rows it recorded; phones that already pulled those rows keep the name locally.
* The owner of a space can manage it: `GET /v1/spaces/{id}/members`, `DELETE /v1/spaces/{id}/members/{accountId}`,
  `PATCH /v1/spaces/{id}` (`{"name": ...}`), `DELETE /v1/spaces/{id}` and `DELETE /v1/spaces/{id}/invites` (revokes unused
  invites). Members get 403, non-members 404. The app does not have screens for these yet.
* Request bodies are limited to 2 MB (300 KB for photos), counted on the bytes actually received.
* Rate limits (per server process, in memory): 10 failed logins per username and address and 50 per address in 15
  minutes; 20 sign-up or invite attempts per address per hour.

### Behind a reverse proxy

Every connection comes from the proxy's address, so tell the server which header carries the real client address:
set `TRUSTED_PROXY_HEADER=X-Forwarded-For` (the last entry is used, the one your proxy appended). Only do this when the
proxy overwrites or appends that header itself, otherwise a client could pick its own address. Without it, one noisy
client could lock others out. Also let the proxy allow request bodies of at least 2 MB.

## Backup and restore

All data lives in PostgreSQL (the `pgdata` volume). Back it up with `pg_dump`, for example
`docker compose exec db pg_dump -U pricetracker pricetracker > backup.sql`, and restore into an empty database with
`docker compose exec -T db psql -U pricetracker pricetracker < backup.sql`. Phones also keep the full data, and the app's
own backup file can rebuild a space.

## API (v1)

`POST /v1/auth/register|login|logout`, `GET|POST /v1/spaces`, `POST /v1/spaces/{id}/invites`,
`POST /v1/invites/accept`, `POST /v1/spaces/{id}/push`, `GET /v1/spaces/{id}/pull?after=<seq>&limit=<n>`,
`GET|PUT|DELETE /v1/spaces/{id}/photos/{productId}`, `POST /v1/auth/password`, `POST /v1/auth/delete-account`,
`POST /v1/spaces/{id}/leave`, `GET /health` (also checks the database). The wire types are in `../shared/protocol`.

## Develop

```bash
make server-test      # unit tests on H2 (PostgreSQL mode)
make stack-test       # the same tests on the compose PostgreSQL
```
