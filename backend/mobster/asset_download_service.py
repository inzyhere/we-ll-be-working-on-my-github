"""Owner-authorized retrieval of private uploaded assets."""
from __future__ import annotations

import uuid


def create_owner_download_url(connection, storage, creator_account_id, content_id, *, expires_in_seconds=300):
    try:
        creator_id = str(uuid.UUID(str(creator_account_id)))
        asset_id = str(uuid.UUID(str(content_id)))
    except (ValueError, TypeError, AttributeError):
        raise ValueError("valid creator and content IDs are required")

    with connection.cursor() as cur:
        cur.execute(
            """SELECT c.title, c.mime_type, u.storage_object_key
               FROM content_item c
               JOIN fluxhub_upload_session u ON u.content_id = c.content_id
               WHERE c.content_id = %s
                 AND c.creator_account_id = %s
                 AND c.source_type = 'catalogue_asset'
                 AND c.deleted_at IS NULL
                 AND c.publication_state <> 'removed'
                 AND c.availability_state = 'available'
                 AND c.safety_state <> 'quarantined'
                 AND u.creator_account_id = c.creator_account_id
                 AND u.state = 'verified'
               LIMIT 1""",
            (asset_id, creator_id),
        )
        row = cur.fetchone()

    if not row:
        raise ValueError("owned downloadable asset not found")
    display_name, mime_type, object_key = row
    url, lifetime = storage.create_download_url(
        object_key, display_name, mime_type, expires_in_seconds
    )
    return {
        "contentId": asset_id,
        "fileName": display_name,
        "mimeType": mime_type,
        "downloadUrl": url,
        "expiresInSeconds": lifetime,
    }
