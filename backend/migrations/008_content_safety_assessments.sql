-- Hash-bound scanner evidence and leased upload outbox work.
BEGIN;

ALTER TABLE fluxhub_upload_outbox
    ADD COLUMN IF NOT EXISTS lease_owner TEXT,
    ADD COLUMN IF NOT EXISTS lease_until TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS last_error_code TEXT;

CREATE INDEX IF NOT EXISTS fluxhub_upload_outbox_lease_idx
    ON fluxhub_upload_outbox (lease_until)
    WHERE state = 'processing';

CREATE TABLE IF NOT EXISTS content_safety_assessment (
    assessment_id UUID PRIMARY KEY,
    content_id UUID NOT NULL REFERENCES content_item(content_id) ON DELETE CASCADE,
    sha256 CHAR(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    scanner_name TEXT NOT NULL CHECK (length(scanner_name) BETWEEN 1 AND 100),
    scanner_version TEXT NOT NULL CHECK (length(scanner_version) BETWEEN 1 AND 100),
    verdict TEXT NOT NULL CHECK (verdict IN ('clean','suspicious','malicious','error')),
    findings JSONB NOT NULL DEFAULT '{}'::jsonb,
    scanned_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS content_safety_assessment_latest_idx
    ON content_safety_assessment (content_id, scanned_at DESC);

COMMIT;
