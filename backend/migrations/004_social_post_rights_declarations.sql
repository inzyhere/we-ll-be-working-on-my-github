-- Creator rights declarations are evidence for review, not automatic rights clearance.
BEGIN;

CREATE TABLE IF NOT EXISTS social_post_rights_declaration (
    declaration_id UUID PRIMARY KEY,
    post_id UUID NOT NULL REFERENCES social_post(post_id) ON DELETE CASCADE,
    creator_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    declaration_version INTEGER NOT NULL CHECK (declaration_version > 0),
    rights_basis TEXT NOT NULL CHECK (
        rights_basis IN ('original','licensed','public_domain','permission','other')
    ),
    rights_detail TEXT NOT NULL DEFAULT '' CHECK (length(rights_detail) <= 2000),
    statement_version TEXT NOT NULL CHECK (length(statement_version) BETWEEN 1 AND 64),
    attested BOOLEAN NOT NULL CHECK (attested = TRUE),
    idempotency_key TEXT NOT NULL CHECK (length(idempotency_key) BETWEEN 16 AND 128),
    request_sha256 BYTEA NOT NULL CHECK (octet_length(request_sha256) = 32),
    review_state TEXT NOT NULL DEFAULT 'pending'
        CHECK (review_state IN ('pending','accepted','rejected','superseded')),
    submitted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    reviewed_at TIMESTAMPTZ,
    reviewer_account_id UUID REFERENCES fluxhub_account(account_id),
    review_note TEXT NOT NULL DEFAULT '' CHECK (length(review_note) <= 2000),
    UNIQUE (post_id, declaration_version),
    UNIQUE (creator_account_id, idempotency_key),
    CHECK ((review_state = 'pending' AND reviewed_at IS NULL AND reviewer_account_id IS NULL)
        OR (review_state <> 'pending' AND reviewed_at IS NOT NULL AND reviewer_account_id IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS social_post_rights_review_idx
    ON social_post_rights_declaration (submitted_at, declaration_id)
    WHERE review_state = 'pending';

CREATE INDEX IF NOT EXISTS social_post_rights_creator_idx
    ON social_post_rights_declaration (creator_account_id, submitted_at DESC);

COMMIT;
