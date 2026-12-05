-- Creator profile fields for authenticated accounts.
BEGIN;

ALTER TABLE fluxhub_account
    ADD COLUMN IF NOT EXISTS display_name TEXT NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS bio TEXT NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS avatar_url TEXT;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'fluxhub_account_display_name_length_check'
    ) THEN
        ALTER TABLE fluxhub_account
            ADD CONSTRAINT fluxhub_account_display_name_length_check
            CHECK (length(display_name) <= 80);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'fluxhub_account_bio_length_check'
    ) THEN
        ALTER TABLE fluxhub_account
            ADD CONSTRAINT fluxhub_account_bio_length_check
            CHECK (length(bio) <= 500);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'fluxhub_account_avatar_url_check'
    ) THEN
        ALTER TABLE fluxhub_account
            ADD CONSTRAINT fluxhub_account_avatar_url_check
            CHECK (avatar_url IS NULL OR
                   (length(avatar_url) <= 2048 AND avatar_url ~ '^https://'));
    END IF;
END $$;

COMMIT;
