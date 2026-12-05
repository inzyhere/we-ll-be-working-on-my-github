"""Provider-neutral storage-location catalogue operations.

These functions only register references and record independently verified health.
They never make a location healthy from a client assertion or an unverified URL.
"""
from __future__ import annotations

import re
import uuid


_SHA256 = re.compile(r"^[0-9a-f]{64}$")
_PROVIDER = re.compile(r"^[a-z][a-z0-9_-]{0,63}$")
_ALLOWED_CLASSES = {
    "user_owned", "community", "federated", "platform", "archive", "peer_cache"
}
_ALLOWED_ACCESS = {"private", "public_read", "signed"}
_ALLOWED_ROLES = {"origin", "replica", "archive", "peer_cache"}


class StorageLocationError(ValueError):
    pass


def _uuid(value, field):
    try:
        return str(uuid.UUID(str(value)))
    except (ValueError, TypeError, AttributeError) as exc:
        raise StorageLocationError(f"{field} must be a valid UUID") from exc


def register_pending_location(
    connection,
    *,
    content_id,
    content_sha256,
    size_bytes,
    mime_type,
    provider_key,
    provider_class,
    provider_object_ref,
    owner_account_id=None,
    access_mode="private",
    location_role="origin",
    region_hint=None,
    retention_until=None,
    provider_terms_version=None,
):
    """Register an untrusted/unverified location as pending.

    The provider object reference is opaque; raw HTTP URLs and credentials are
    deliberately rejected. Only a later trusted verification may mark it healthy.
    """
    content_id = _uuid(content_id, "content_id")
    owner_account_id = _uuid(owner_account_id, "owner_account_id") if owner_account_id else None
    if not isinstance(content_sha256, str) or not _SHA256.fullmatch(content_sha256):
        raise StorageLocationError("content_sha256 must be lowercase SHA-256 hex")
    if not isinstance(size_bytes, int) or isinstance(size_bytes, bool) or size_bytes <= 0:
        raise StorageLocationError("size_bytes must be a positive integer")
    if not isinstance(mime_type, str) or not 1 <= len(mime_type) <= 255:
        raise StorageLocationError("mime_type is required")
    if not isinstance(provider_key, str) or not _PROVIDER.fullmatch(provider_key):
        raise StorageLocationError("provider_key is invalid")
    if provider_class not in _ALLOWED_CLASSES:
        raise StorageLocationError("provider_class is invalid")
    if (not isinstance(provider_object_ref, str) or not 1 <= len(provider_object_ref) <= 2048
            or re.match(r"^https?://", provider_object_ref, re.IGNORECASE)
            or any(ord(ch) < 32 for ch in provider_object_ref)):
        raise StorageLocationError("provider_object_ref must be an opaque non-URL reference")
    if access_mode not in _ALLOWED_ACCESS or location_role not in _ALLOWED_ROLES:
        raise StorageLocationError("access_mode or location_role is invalid")
    if region_hint is not None and (not isinstance(region_hint, str) or len(region_hint) > 128):
        raise StorageLocationError("region_hint is invalid")
    if provider_terms_version is not None and (
        not isinstance(provider_terms_version, str) or len(provider_terms_version) > 128
    ):
        raise StorageLocationError("provider_terms_version is invalid")

    location_id = str(uuid.uuid4())
    with connection.cursor() as cur:
        cur.execute(
            """INSERT INTO fluxhub_content_storage_location
               (storage_location_id, content_id, content_sha256, size_bytes, mime_type,
                provider_key, provider_class, provider_object_ref, owner_account_id,
                access_mode, location_role, region_hint, retention_until,
                provider_terms_version, state)
               VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,'pending')
               ON CONFLICT (provider_key, provider_object_ref, content_sha256)
               DO UPDATE SET updated_at = now()
               RETURNING storage_location_id, state""",
            (location_id, content_id, content_sha256, size_bytes, mime_type,
             provider_key, provider_class, provider_object_ref, owner_account_id,
             access_mode, location_role, region_hint, retention_until,
             provider_terms_version),
        )
        row = cur.fetchone()
    return {"storageLocationId": str(row[0]), "state": row[1]}


def mark_location_verified(
    connection,
    storage_location_id,
    *,
    observed_sha256,
    observed_size_bytes,
):
    """Mark healthy only when a trusted provider inspection matches catalogue bytes."""
    storage_location_id = _uuid(storage_location_id, "storage_location_id")
    if not isinstance(observed_sha256, str) or not _SHA256.fullmatch(observed_sha256):
        raise StorageLocationError("observed_sha256 must be lowercase SHA-256 hex")
    if not isinstance(observed_size_bytes, int) or isinstance(observed_size_bytes, bool) or observed_size_bytes <= 0:
        raise StorageLocationError("observed_size_bytes must be a positive integer")
    with connection.cursor() as cur:
        cur.execute(
            """UPDATE fluxhub_content_storage_location
               SET state = CASE
                     WHEN content_sha256 = %s AND size_bytes = %s THEN 'healthy'
                     ELSE 'degraded'
                   END,
                   verified_at = CASE
                     WHEN content_sha256 = %s AND size_bytes = %s THEN now()
                     ELSE verified_at
                   END,
                   last_health_check_at = now(), updated_at = now()
               WHERE storage_location_id = %s
               RETURNING state""",
            (observed_sha256, observed_size_bytes, observed_sha256,
             observed_size_bytes, storage_location_id),
        )
        row = cur.fetchone()
    if not row:
        raise StorageLocationError("storage location was not found")
    return {"storageLocationId": storage_location_id, "state": row[0]}


def list_healthy_locations(connection, content_id, content_sha256):
    """Return only verified, non-expired healthy locations for a content version."""
    content_id = _uuid(content_id, "content_id")
    if not isinstance(content_sha256, str) or not _SHA256.fullmatch(content_sha256):
        raise StorageLocationError("content_sha256 must be lowercase SHA-256 hex")
    with connection.cursor() as cur:
        cur.execute(
            """SELECT storage_location_id, provider_key, provider_class,
                      provider_object_ref, access_mode, location_role, region_hint
               FROM fluxhub_content_storage_location
               WHERE content_id = %s AND content_sha256 = %s
                 AND state = 'healthy' AND verified_at IS NOT NULL
                 AND (retention_until IS NULL OR retention_until > now())
                 AND deletion_status = 'not_requested'
               ORDER BY CASE location_role
                          WHEN 'origin' THEN 0 WHEN 'replica' THEN 1
                          WHEN 'archive' THEN 2 ELSE 3 END,
                        last_successful_retrieval_at DESC NULLS LAST,
                        last_health_check_at DESC NULLS LAST
               LIMIT 20""",
            (content_id, content_sha256),
        )
        rows = cur.fetchall()
    return [
        {
            "storageLocationId": str(row[0]), "provider": row[1],
            "providerClass": row[2], "providerObjectRef": row[3],
            "accessMode": row[4], "role": row[5], "region": row[6],
        }
        for row in rows
    ]
