BEGIN;

CREATE TABLE IF NOT EXISTS mobster_firebase_identity (
    firebase_uid TEXT PRIMARY KEY
        CHECK (length(firebase_uid) BETWEEN 1 AND 128),
    account_id UUID NOT NULL UNIQUE
        REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS mobster_firebase_identity_account_idx
    ON mobster_firebase_identity (account_id);

COMMIT;
