"""Owner-scoped listing of uploaded Mobster assets."""
from __future__ import annotations
import uuid

def list_owner_uploads(connection, creator_account_id, *, limit=50):
    try:
        creator_id = str(uuid.UUID(str(creator_account_id)))
    except (ValueError, TypeError, AttributeError):
        raise ValueError("valid creator account ID is required")
    if isinstance(limit, bool) or not isinstance(limit, int) or not 1 <= limit <= 100:
        raise ValueError("limit must be between 1 and 100")
    with connection.cursor() as cur:
        cur.execute(
            """SELECT u.upload_id, u.content_id, u.display_name,
                      COALESCE(c.mime_type, u.declared_mime_type), u.expected_size_bytes, u.state,
                      u.created_at, u.finalized_at, u.failure_code,
                      c.media_type, c.publication_state, c.rights_state,
                      c.moderation_state, c.safety_state, c.availability_state,
                      c.visibility,
                      COALESCE((
                          SELECT d.review_state
                          FROM content_asset_rights_declaration d
                          WHERE d.content_id = c.content_id
                          ORDER BY d.declaration_version DESC LIMIT 1
                      ), 'not_submitted') AS rights_review_state
               FROM fluxhub_upload_session u
               LEFT JOIN content_item c
                 ON c.content_id = u.content_id
                AND c.creator_account_id = u.creator_account_id
               WHERE u.creator_account_id = %s
               ORDER BY u.created_at DESC, u.upload_id DESC
               LIMIT %s""",
            (creator_id, limit),
        )
        rows = cur.fetchall()
    items = []
    for row in rows:
        (upload_id, content_id, name, mime, size, upload_state, created_at,
         finalized_at, failure_code, media_type, publication, rights, moderation,
         safety, availability, visibility, rights_review) = row
        items.append({
            "uploadId": str(upload_id),
            "contentId": str(content_id) if content_id else None,
            "fileName": name,
            "mimeType": mime,
            "sizeBytes": int(size),
            "uploadState": upload_state,
            "mediaType": media_type,
            "publicationState": publication,
            "rightsState": rights,
            "rightsReviewState": rights_review,
            "moderationState": moderation,
            "safetyState": safety,
            "availabilityState": availability,
            "visibility": visibility,
            "failureCode": failure_code,
            "createdAt": created_at.isoformat() if created_at else None,
            "finalizedAt": finalized_at.isoformat() if finalized_at else None,
        })
    return {"items": items, "count": len(items)}
