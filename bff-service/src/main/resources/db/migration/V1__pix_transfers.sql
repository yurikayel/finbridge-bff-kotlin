CREATE TABLE IF NOT EXISTS pix_transfers (
    id                UUID PRIMARY KEY,
    idempotency_key   VARCHAR(128) NOT NULL UNIQUE,
    source_account_id VARCHAR(64)  NOT NULL,
    destination_key   VARCHAR(140) NOT NULL,
    masked_destination VARCHAR(140) NOT NULL,
    amount_cents      BIGINT       NOT NULL CHECK (amount_cents > 0),
    currency          CHAR(3)      NOT NULL DEFAULT 'BRL',
    status            VARCHAR(20)  NOT NULL CHECK (status IN ('PENDING', 'PROCESSED', 'FAILED')),
    correlation_id    VARCHAR(128) NOT NULL,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_pix_transfers_source_account
    ON pix_transfers (source_account_id, created_at DESC);
