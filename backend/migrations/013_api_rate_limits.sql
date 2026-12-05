BEGIN;

CREATE TABLE api_rate_limit_bucket (
    bucket_key CHAR(64) NOT NULL,
    window_start BIGINT NOT NULL,
    request_count INTEGER NOT NULL CHECK (request_count > 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (bucket_key, window_start)
);

CREATE INDEX api_rate_limit_bucket_updated
    ON api_rate_limit_bucket(updated_at);

COMMIT;
