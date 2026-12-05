-- Reviewer identities are provisioned out-of-band by trusted operators only.
BEGIN;

CREATE TABLE IF NOT EXISTS fluxhub_moderator (
    account_id UUID PRIMARY KEY REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    can_review_rights BOOLEAN NOT NULL DEFAULT FALSE,
    can_review_content BOOLEAN NOT NULL DEFAULT FALSE,
    granted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    granted_by UUID REFERENCES fluxhub_account(account_id),
    CHECK (can_review_rights OR can_review_content)
);

CREATE INDEX IF NOT EXISTS fluxhub_moderator_active_idx
    ON fluxhub_moderator (account_id)
    WHERE active = TRUE;

COMMIT;
