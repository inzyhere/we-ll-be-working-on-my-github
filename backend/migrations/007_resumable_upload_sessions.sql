-- Provider-neutral resumable upload sessions and durable verification outbox.
BEGIN;

CREATE TABLE IF NOT EXISTS fluxhub_upload_session (
    upload_id UUID PRIMARY KEY,
    creator_account_id UUID NOT NULL REFERENCES fluxhub_account(account_id),
    idempotency_key TEXT NOT NULL CHECK (length(idempotency_key) BETWEEN 16 AND 128),
    request_digest CHAR(64) NOT NULL CHECK (request_digest ~ '^[0-9a-f]{64}$'),
    display_name TEXT NOT NULL CHECK (length(display_name) BETWEEN 1 AND 255),
    declared_mime_type TEXT NOT NULL CHECK (length(declared_mime_type) BETWEEN 1 AND 255),
    expected_size_bytes BIGINT NOT NULL CHECK (expected_size_bytes > 0),
    visibility TEXT NOT NULL CHECK (visibility IN ('private','unlisted','public')),
    storage_provider TEXT NOT NULL CHECK (length(storage_provider) BETWEEN 1 AND 64),
    storage_upload_id TEXT NOT NULL CHECK (length(storage_upload_id) BETWEEN 1 AND 512),
    storage_object_key TEXT NOT NULL CHECK (length(storage_object_key) BETWEEN 1 AND 1024),
    state TEXT NOT NULL DEFAULT 'created'
        CHECK (state IN ('created','uploading','uploaded','verification_pending','verified','rejected','expired','aborted')),
    expected_sha256 CHAR(64) CHECK (expected_sha256 IS NULL OR expected_sha256 ~ '^[0-9a-f]{64}$'),
    verified_sha256 CHAR(64) CHECK (verified_sha256 IS NULL OR verified_sha256 ~ '^[0-9a-f]{64}$'),
    detected_mime_type TEXT,
    actual_size_bytes BIGINT CHECK (actual_size_bytes IS NULL OR actual_size_bytes >= 0),
    object_version TEXT,
    content_id UUID UNIQUE REFERENCES content_item(content_id),
    finalize_idempotency_key TEXT,
    failure_code TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    finalized_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (creator_account_id, idempotency_key),
    UNIQUE (storage_provider, storage_upload_id),
    UNIQUE (storage_provider, storage_object_key),
    CHECK ((state IN ('verified','rejected')) = (finalized_at IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS fluxhub_upload_owner_recent_idx
    ON fluxhub_upload_session (creator_account_id, created_at DESC);

CREATE INDEX IF NOT EXISTS fluxhub_upload_expiry_idx
    ON fluxhub_upload_session (expires_at)
    WHERE state IN ('created','uploading','uploaded');

CREATE TABLE IF NOT EXISTS fluxhub_upload_outbox (
    outbox_id UUID PRIMARY KEY,
    upload_id UUID NOT NULL REFERENCES fluxhub_upload_session(upload_id) ON DELETE CASCADE,
    content_id UUID NOT NULL REFERENCES content_item(content_id) ON DELETE CASCADE,
    event_type TEXT NOT NULL CHECK (event_type IN ('verify_hash','scan_file','extract_metadata')),
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    state TEXT NOT NULL DEFAULT 'pending'
        CHECK (state IN ('pending','processing','completed','failed')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ,
    UNIQUE (upload_id, event_type)
);

CREATE INDEX IF NOT EXISTS fluxhub_upload_outbox_ready_idx
    ON fluxhub_upload_outbox (available_at, created_at)
    WHERE state IN ('pending','failed');

COMMIT;
