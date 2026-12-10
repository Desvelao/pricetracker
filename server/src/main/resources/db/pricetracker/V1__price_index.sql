-- App table (its own Flyway history, next to synckit's): one row per live price record, kept current by the
-- afterWrite("price") hook, for server-side cheapest-store stats and feed queries. The records themselves stay in
-- synckit's `records` table; this is only an index and can be rebuilt (admin "Price index" > Reindex all).
CREATE TABLE price_index (
    price_id    TEXT    PRIMARY KEY,
    space_id    TEXT    NOT NULL REFERENCES spaces (id) ON DELETE CASCADE,
    product_id  TEXT    NOT NULL,
    store_id    TEXT    NOT NULL,
    cents       BIGINT  NOT NULL,
    currency    TEXT,
    recorded_on BIGINT  NOT NULL,   -- epoch day
    is_offer    BOOLEAN NOT NULL DEFAULT FALSE,
    offer_end   BIGINT,             -- epoch day, inclusive
    created_at  BIGINT  NOT NULL,
    recorded_by TEXT
);
CREATE INDEX price_index_product ON price_index (space_id, product_id, store_id);
