-- Idempotent social post creation keyed by authenticated creator and request key.
BEGIN;

CREATE TABLE IF NOT EXISTS social_post_idempotency (
    creator_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    idempotency_key TEXT NOT NULL CHECK (length(idempotency_key) BETWEEN 16 AND 128),
    request_sha256 BYTEA NOT NULL CHECK (octet_length(request_sha256) = 32),
    post_id UUID NOT NULL REFERENCES social_post(post_id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (creator_account_id, idempotency_key)
);

CREATE INDEX IF NOT EXISTS social_post_idempotency_post_idx
    ON social_post_idempotency (post_id);

COMMIT;
