-- Idempotent catalogue asset publication receipts.
BEGIN;

CREATE TABLE IF NOT EXISTS content_asset_publication (
    content_id UUID PRIMARY KEY REFERENCES content_item(content_id) ON DELETE CASCADE,
    creator_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    idempotency_key TEXT NOT NULL CHECK (length(idempotency_key) BETWEEN 16 AND 128),
    request_sha256 BYTEA NOT NULL CHECK (octet_length(request_sha256) = 32),
    published_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (creator_account_id, idempotency_key)
);

COMMIT;
