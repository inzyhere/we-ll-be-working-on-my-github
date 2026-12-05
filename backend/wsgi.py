"""Render/Gunicorn entry point for the Mobster Neon API."""
from __future__ import annotations

import json
import os

import psycopg

from mobster.firebase_identity import FirebaseIdentityVerifier, resolve_mobster_account_id
from mobster.http_api import create_feed_app
from mobster.migrations import apply_migrations
from mobster.neon_object_storage import NeonObjectStorage
from mobster.media_delivery import NeonMediaDeliveryAdapter
from mobster.security_headers import wrap_start_response
from mobster.rate_limit import DatabaseRateLimitMiddleware


def _required_env(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise RuntimeError(f"Missing required environment variable: {name}")
    return value


DATABASE_URL = _required_env("DATABASE_URL")
CURSOR_SECRET_HEX = _required_env("MOBSTER_CURSOR_SECRET_HEX")
try:
    CURSOR_SECRET = bytes.fromhex(CURSOR_SECRET_HEX)
except ValueError as exc:
    raise RuntimeError("MOBSTER_CURSOR_SECRET_HEX must be hexadecimal") from exc
if len(CURSOR_SECRET) < 32:
    raise RuntimeError("MOBSTER_CURSOR_SECRET_HEX must decode to at least 32 random bytes")


if os.environ.get("MOBSTER_APPLY_MIGRATIONS", "false").strip().lower() == "true":
    migration_database_url = _required_env("MOBSTER_MIGRATION_DATABASE_URL")
    with psycopg.connect(migration_database_url, connect_timeout=15) as migration_connection:
        applied_versions = apply_migrations(migration_connection)
    print(f"Mobster database migrations complete; newly applied versions: {applied_versions}", flush=True)


def connect_database():
    return psycopg.connect(DATABASE_URL, connect_timeout=10)


firebase_identity = FirebaseIdentityVerifier(_required_env("FIREBASE_PROJECT_ID"))


def authenticate_bearer(token: str):
    firebase_uid, display_name = firebase_identity.verify(token)
    connection = connect_database()
    try:
        account_id = resolve_mobster_account_id(connection, firebase_uid, display_name)
        connection.commit()
        return account_id
    except Exception:
        connection.rollback()
        raise
    finally:
        connection.close()


upload_storage = NeonObjectStorage.from_environment()
api = create_feed_app(
    connection_factory=connect_database,
    cursor_secret=CURSOR_SECRET,
    authenticate_bearer=authenticate_bearer,
    upload_storage=upload_storage,
    media_delivery=NeonMediaDeliveryAdapter(upload_storage) if upload_storage else None,
)


class PrefixAndHealthMiddleware:
    """Expose the versioned API and dependency readiness endpoints."""

    def __init__(self, application):
        self.application = application

    def __call__(self, environ, start_response):
        start_response = wrap_start_response(start_response)
        path = environ.get("PATH_INFO", "")
        if path == "/health":
            body = b'{"status":"ok"}'
            start_response("200 OK", [
                ("Content-Type", "application/json; charset=utf-8"),
                ("Content-Length", str(len(body))),
                ("Cache-Control", "no-store"),
            ])
            return [body]
        if path == "/ready":
            database_ready = False
            try:
                with connect_database() as connection:
                    with connection.cursor() as cursor:
                        cursor.execute("SELECT 1")
                        database_ready = cursor.fetchone() == (1,)
            except Exception:
                database_ready = False
            storage_ready = False
            if upload_storage is not None:
                try:
                    upload_storage.client.head_bucket(Bucket=upload_storage.bucket)
                    storage_ready = True
                except Exception:
                    storage_ready = False
            ready = database_ready and storage_ready
            body = json.dumps({
                "status": "ready" if ready else "not_ready",
                "dependencies": {
                    "database": database_ready,
                    "objectStorage": storage_ready,
                },
            }, separators=(",", ":")).encode("utf-8")
            start_response("200 OK" if ready else "503 Service Unavailable", [
                ("Content-Type", "application/json; charset=utf-8"),
                ("Content-Length", str(len(body))),
                ("Cache-Control", "no-store"),
            ])
            return [body]

        if path == "/v1":
            environ = environ.copy()
            environ["PATH_INFO"] = "/"
        elif path.startswith("/v1/"):
            environ = environ.copy()
            environ["PATH_INFO"] = path[3:]
        else:
            body = b'{"error":"not_found"}'
            start_response("404 Not Found", [
                ("Content-Type", "application/json; charset=utf-8"),
                ("Content-Length", str(len(body))),
                ("Cache-Control", "no-store"),
            ])
            return [body]
        return self.application(environ, start_response)


app = PrefixAndHealthMiddleware(DatabaseRateLimitMiddleware(api, connect_database, CURSOR_SECRET))
