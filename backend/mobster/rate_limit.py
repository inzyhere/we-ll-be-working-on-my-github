"""Database-backed rate limiting for sensitive Mobster API operations."""
from __future__ import annotations

import hmac
import logging
import time


class DatabaseRateLimitMiddleware:
    """Shared fixed-window limits for sensitive writes and authentication routes.

    The bucket identity is a domain-separated HMAC keyed by the server secret; raw client addresses are not persisted.
    If migration 013 has not yet been applied or PostgreSQL is unavailable, this
    middleware fails open and logs once so an incomplete rollout cannot take the
    entire API offline. Apply migration 013 before enabling this protection.
    """

    def __init__(self, application, connection_factory, identity_secret):
        if not isinstance(identity_secret, bytes) or len(identity_secret) < 32:
            raise ValueError("identity_secret must contain at least 32 random bytes")
        self.application = application
        self.connection_factory = connection_factory
        self.identity_secret = identity_secret
        self._warned_unavailable = False

    @staticmethod
    def _policy(path, method):
        if method != "POST":
            return None
        if path in {"/auth/accounts", "/auth/username-sessions",
                    "/auth/refresh", "/auth/logout",
                    "/auth/recovery-contacts", "/auth/recovery-links/consume"}:
            return ("auth", 20, 60)
        if path.startswith("/auth/passkeys/"):
            return ("passkey", 20, 60)
        if path in {"/social/posts", "/uploads", "/feed/events"}:
            return ("write:" + path, 120 if path == "/feed/events" else 30, 60)
        if path.endswith("/rights-declarations") or path.endswith("/finalize"):
            return ("asset-write", 30, 60)
        return None

    @staticmethod
    def _client_address(environ):
        # Render's edge proxy appends the address it observed to X-Forwarded-For.
        # Use the final hop, not the first user-supplied value.
        forwarded = environ.get("HTTP_X_FORWARDED_FOR", "")
        if forwarded:
            candidate = forwarded.split(",")[-1].strip()
            if candidate and len(candidate) <= 64:
                return candidate
        remote = environ.get("REMOTE_ADDR", "").strip()
        return remote[:64] if remote else "unknown"

    def _bucket_key(self, scope, identity):
        message = b"fluxhub-rate-limit-v1\0" + (scope + "\0" + identity).encode("utf-8")
        return hmac.new(self.identity_secret, message, "sha256").hexdigest()

    def _consume(self, key, limit, window_seconds):
        now = int(time.time())
        window_start = now - (now % window_seconds)
        connection = self.connection_factory()
        try:
            with connection.cursor() as cursor:
                cursor.execute(
                    """
                    INSERT INTO api_rate_limit_bucket
                        (bucket_key, window_start, request_count, updated_at)
                    VALUES (%s, %s, 1, now())
                    ON CONFLICT (bucket_key, window_start)
                    DO UPDATE SET
                        request_count = api_rate_limit_bucket.request_count + 1,
                        updated_at = now()
                    RETURNING request_count
                    """,
                    (key, window_start),
                )
                count = int(cursor.fetchone()[0])
                # Opportunistic bounded cleanup; no extra scheduler is required.
                if now % 97 == 0:
                    cursor.execute(
                        "DELETE FROM api_rate_limit_bucket WHERE updated_at < now() - interval '2 days'"
                    )
            connection.commit()
            return count <= limit, max(1, window_seconds - (now - window_start))
        finally:
            try:
                connection.close()
            except Exception:
                pass

    def __call__(self, environ, start_response):
        path = environ.get("PATH_INFO", "")
        method = environ.get("REQUEST_METHOD", "GET").upper()
        policy = self._policy(path, method)
        if policy is not None:
            scope, limit, window_seconds = policy
            identity = self._client_address(environ)
            key = self._bucket_key(scope, identity)
            try:
                allowed, retry_after = self._consume(key, limit, window_seconds)
                if not allowed:
                    body = (
                        '{"type":"about:blank","title":"Too Many Requests",'
                        '"status":429,"code":"rate_limited",'
                        '"detail":"Please wait before retrying this request."}'
                    ).encode("utf-8")
                    start_response("429 Too Many Requests", [
                        ("Content-Type", "application/problem+json; charset=utf-8"),
                        ("Content-Length", str(len(body))),
                        ("Cache-Control", "no-store"),
                        ("Retry-After", str(retry_after)),
                    ])
                    return [body]
            except Exception:
                if not self._warned_unavailable:
                    logging.getLogger(__name__).exception(
                        "API rate limiting unavailable; apply migration 013 and verify database connectivity"
                    )
                    self._warned_unavailable = True
        return self.application(environ, start_response)

