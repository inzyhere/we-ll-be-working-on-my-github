-- Provider-neutral storage locations for one immutable content version.
-- This table records origins/replicas without binding content identity to a provider.
BEGIN;

CREATE TABLE IF NOT EXISTS fluxhub_content_storage_location (
    storage_location_id UUID PRIMARY KEY,
    content_id UUID NOT NULL REFERENCES content_item(content_id) ON DELETE CASCADE,
    content_sha256 CHAR(64) NOT NULL CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
    size_bytes BIGINT NOT NULL CHECK (size_bytes > 0),
    mime_type TEXT NOT NULL CHECK (length(mime_type) BETWEEN 1 AND 255),
    provider_key TEXT NOT NULL CHECK (length(provider_key) BETWEEN 1 AND 64),
    provider_class TEXT NOT NULL CHECK (provider_class IN (
        'user_owned','community','federated','platform','archive','peer_cache'
    )),
    provider_object_ref TEXT NOT NULL CHECK (
        length(provider_object_ref) BETWEEN 1 AND 2048
        AND provider_object_ref !~* '^https?://'
    ),
    owner_account_id UUID REFERENCES fluxhub_account(account_id) ON DELETE SET NULL,
    access_mode TEXT NOT NULL CHECK (access_mode IN ('private','public_read','signed')),
    location_role TEXT NOT NULL CHECK (location_role IN (
        'origin','replica','archive','peer_cache'
    )),
    region_hint TEXT CHECK (region_hint IS NULL OR length(region_hint) <= 128),
    retention_until TIMESTAMPTZ,
    provider_terms_version TEXT CHECK (
        provider_terms_version IS NULL OR length(provider_terms_version) <= 128
    ),
    state TEXT NOT NULL DEFAULT 'pending' CHECK (state IN (
        'pending','healthy','degraded','unavailable','revoked','deletion_pending','deleted'
    )),
    deletion_status TEXT NOT NULL DEFAULT 'not_requested' CHECK (deletion_status IN (
        'not_requested','pending','confirmed','failed','unsupported'
    )),
    verified_at TIMESTAMPTZ,
    last_health_check_at TIMESTAMPTZ,
    last_successful_retrieval_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (state <> 'healthy' OR verified_at IS NOT NULL),
    CHECK (deletion_status <> 'confirmed' OR state = 'deleted')
);

CREATE UNIQUE INDEX IF NOT EXISTS fluxhub_storage_location_provider_ref_idx
    ON fluxhub_content_storage_location (
        provider_key, provider_object_ref, content_sha256
    );

CREATE INDEX IF NOT EXISTS fluxhub_storage_location_resolve_idx
    ON fluxhub_content_storage_location (
        content_id, content_sha256, state, location_role
    )
    WHERE state IN ('healthy','degraded');

CREATE INDEX IF NOT EXISTS fluxhub_storage_location_owner_idx
    ON fluxhub_content_storage_location (owner_account_id, created_at DESC)
    WHERE owner_account_id IS NOT NULL;

COMMIT;
