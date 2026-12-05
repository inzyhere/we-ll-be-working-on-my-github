-- Identity and session persistence foundation.
-- This migration stores only password hashes, passkey public keys and token hashes.
-- WebAuthn verification, password hashing, token issuance/rotation and mail delivery
-- must be implemented by a separately reviewed trusted backend service.
BEGIN;

ALTER TABLE fluxhub_account
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN IF NOT EXISTS recovery_email TEXT,
    ADD COLUMN IF NOT EXISTS recovery_email_verified_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS password_hash TEXT;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'fluxhub_account_recovery_email_verified_check'
    ) THEN
        ALTER TABLE fluxhub_account
            ADD CONSTRAINT fluxhub_account_recovery_email_verified_check
            CHECK (recovery_email_verified_at IS NULL OR recovery_email IS NOT NULL);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'fluxhub_account_password_hash_format_check'
    ) THEN
        ALTER TABLE fluxhub_account
            ADD CONSTRAINT fluxhub_account_password_hash_format_check
            CHECK (password_hash IS NULL OR length(password_hash) BETWEEN 20 AND 1024);
    END IF;
END $$;

-- Email is a recovery destination only. It is deliberately not unique and is
-- never used as a sign-in lookup key.
CREATE INDEX IF NOT EXISTS fluxhub_account_verified_recovery_email_idx
    ON fluxhub_account (lower(recovery_email))
    WHERE recovery_email_verified_at IS NOT NULL;

CREATE TABLE IF NOT EXISTS fluxhub_passkey_credential (
    credential_id BYTEA PRIMARY KEY CHECK (octet_length(credential_id) BETWEEN 1 AND 1024),
    account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    public_key_cose BYTEA NOT NULL CHECK (octet_length(public_key_cose) BETWEEN 1 AND 8192),
    sign_count BIGINT NOT NULL DEFAULT 0 CHECK (sign_count >= 0),
    transports TEXT[] NOT NULL DEFAULT '{}',
    display_name TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_used_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS fluxhub_passkey_account_active_idx
    ON fluxhub_passkey_credential (account_id, created_at)
    WHERE revoked_at IS NULL;

CREATE TABLE IF NOT EXISTS fluxhub_passkey_challenge (
    challenge_id UUID PRIMARY KEY,
    challenge BYTEA NOT NULL CHECK (octet_length(challenge) BETWEEN 32 AND 128),
    purpose TEXT NOT NULL CHECK (purpose IN ('registration','authentication','reauthentication')),
    account_id UUID REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    username_hint TEXT,
    relying_party_id TEXT NOT NULL CHECK (length(relying_party_id) BETWEEN 1 AND 253),
    expected_origin TEXT NOT NULL CHECK (length(expected_origin) BETWEEN 8 AND 512),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    attempt_count SMALLINT NOT NULL DEFAULT 0 CHECK (attempt_count BETWEEN 0 AND 10),
    CHECK (expires_at > created_at)
);
CREATE INDEX IF NOT EXISTS fluxhub_passkey_challenge_expiry_idx
    ON fluxhub_passkey_challenge (expires_at);

CREATE TABLE IF NOT EXISTS fluxhub_auth_session (
    session_id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    access_token_sha256 BYTEA NOT NULL UNIQUE
        CHECK (octet_length(access_token_sha256) = 32),
    access_expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_used_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    device_label TEXT,
    CHECK (access_expires_at > created_at)
);
CREATE INDEX IF NOT EXISTS fluxhub_auth_session_account_active_idx
    ON fluxhub_auth_session (account_id, created_at DESC)
    WHERE revoked_at IS NULL;

-- Refresh tokens are separate, single-use rows. Rotation consumes the old row
-- and inserts a new token in the same family. Reuse of a consumed token must
-- revoke the entire family in the authentication service.
CREATE TABLE IF NOT EXISTS fluxhub_auth_refresh_token (
    token_sha256 BYTEA PRIMARY KEY CHECK (octet_length(token_sha256) = 32),
    session_id UUID NOT NULL REFERENCES fluxhub_auth_session(session_id) ON DELETE CASCADE,
    family_id UUID NOT NULL,
    issued_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    CHECK (expires_at > issued_at)
);
CREATE INDEX IF NOT EXISTS fluxhub_auth_refresh_family_idx
    ON fluxhub_auth_refresh_token (family_id, issued_at DESC);
CREATE INDEX IF NOT EXISTS fluxhub_auth_refresh_session_idx
    ON fluxhub_auth_refresh_token (session_id, expires_at);

CREATE TABLE IF NOT EXISTS fluxhub_recovery_link (
    recovery_id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES fluxhub_account(account_id) ON DELETE CASCADE,
    token_sha256 BYTEA NOT NULL UNIQUE CHECK (octet_length(token_sha256) = 32),
    purpose TEXT NOT NULL CHECK (purpose IN ('verify_recovery_email','recover_account')),
    target_email TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    attempt_count SMALLINT NOT NULL DEFAULT 0 CHECK (attempt_count BETWEEN 0 AND 10),
    CHECK (expires_at > created_at),
    CHECK (purpose <> 'verify_recovery_email' OR target_email IS NOT NULL)
);
CREATE INDEX IF NOT EXISTS fluxhub_recovery_link_expiry_idx
    ON fluxhub_recovery_link (expires_at)
    WHERE consumed_at IS NULL;

CREATE TABLE IF NOT EXISTS fluxhub_auth_audit_event (
    audit_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id UUID REFERENCES fluxhub_account(account_id) ON DELETE SET NULL,
    session_id UUID REFERENCES fluxhub_auth_session(session_id) ON DELETE SET NULL,
    event_type TEXT NOT NULL CHECK (event_type IN (
        'account_created','password_login_succeeded','password_login_failed',
        'passkey_registered','passkey_login_succeeded','passkey_login_failed',
        'session_refreshed','session_revoked','refresh_reuse_detected',
        'recovery_email_requested','recovery_email_verified',
        'account_recovery_completed','credential_changed'
    )),
    outcome TEXT NOT NULL CHECK (outcome IN ('success','failure','blocked')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb
);
CREATE INDEX IF NOT EXISTS fluxhub_auth_audit_account_idx
    ON fluxhub_auth_audit_event (account_id, created_at DESC);

COMMIT;
