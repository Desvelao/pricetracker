CREATE TABLE account (
    id         VARCHAR(64)  PRIMARY KEY,
    username   VARCHAR(64)  NOT NULL UNIQUE,
    pw_hash    VARCHAR(255) NOT NULL,
    created_at BIGINT       NOT NULL
);

CREATE TABLE session (
    token_hash  VARCHAR(64)  PRIMARY KEY,
    account_id  VARCHAR(64)  NOT NULL,
    device_id   VARCHAR(64)  NOT NULL,
    device_name VARCHAR(100) NOT NULL,
    created_at  BIGINT       NOT NULL
);
CREATE INDEX session_account ON session (account_id);

CREATE TABLE space (
    id         VARCHAR(64)  PRIMARY KEY,
    name       VARCHAR(100) NOT NULL,
    last_seq   BIGINT       NOT NULL DEFAULT 0,
    created_at BIGINT       NOT NULL
);

CREATE TABLE membership (
    space_id   VARCHAR(64) NOT NULL,
    account_id VARCHAR(64) NOT NULL,
    role       VARCHAR(16) NOT NULL,
    PRIMARY KEY (space_id, account_id)
);
CREATE INDEX membership_account ON membership (account_id);

CREATE TABLE invite (
    code_hash  VARCHAR(64) PRIMARY KEY,
    space_id   VARCHAR(64) NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    expires_at BIGINT      NOT NULL,
    used_at    BIGINT
);

-- Latest version of every synced row. seq is per space and grows on every accepted change, so a device pulls
-- "everything after my cursor". No foreign keys, like the app: a delete is a row with deleted_at, never a cascade.
CREATE TABLE row_state (
    space_id   VARCHAR(64) NOT NULL,
    tbl        VARCHAR(32) NOT NULL,
    row_id     VARCHAR(64) NOT NULL,
    seq        BIGINT      NOT NULL,
    device_id  VARCHAR(64) NOT NULL,
    account_id VARCHAR(64) NOT NULL,
    updated_at BIGINT      NOT NULL,
    deleted_at BIGINT,
    row_json   TEXT        NOT NULL,
    PRIMARY KEY (space_id, tbl, row_id)
);
CREATE INDEX row_state_seq ON row_state (space_id, seq);

CREATE TABLE photo (
    space_id   VARCHAR(64) NOT NULL,
    product_id VARCHAR(64) NOT NULL,
    data       BYTEA       NOT NULL,
    updated_at BIGINT      NOT NULL,
    PRIMARY KEY (space_id, product_id)
);
