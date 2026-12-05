"""Private Neon media delivery for feed items that have passed every publication gate.

The bucket stays private. This adapter issues short-lived inline GET URLs only
after checking the asset lifecycle, the exact feed-post attachment, and the
current object-version fingerprint against the version scanned and finalized by the worker.
"""
from __future__ import annotations

import re
import uuid


class NeonMediaDeliveryAdapter:
    _MEDIA_TYPES = {"image", "video", "audio"}
    _SAFE_MIME_TYPES = {
        "image/jpeg", "image/png", "image/gif", "image/webp", "image/bmp",
        "video/mp4", "video/webm",
        "audio/mpeg", "audio/mp3", "audio/flac", "audio/ogg", "audio/mp4",
        "application/ogg",
    }

    def __init__(self, storage):
        if storage is None or not callable(getattr(storage, "create_media_url", None)):
            raise ValueError("configured Neon media storage is required")
        if not callable(getattr(storage, "get_object_version", None)):
            raise ValueError("storage adapter must expose object version inspection")
        self.storage = storage

    def resolve_published_asset(
        self, connection, content_id, *, purpose: str, expires_in_seconds: int,
        feed_item=None, account_id=None,
    ) -> str | None:
        if purpose != "media":
            # Thumbnails are not generated yet. Never pretend the original is a thumbnail.
            return None
        try:
            asset_id = str(uuid.UUID(str(content_id)))
        except (ValueError, TypeError, AttributeError):
            return None
        if not isinstance(feed_item, dict):
            return None
        source_type = feed_item.get("sourceType")
        if source_type not in {"catalogue_asset", "social_post"}:
            return None
        if feed_item.get("mediaType") not in self._MEDIA_TYPES:
            return None

        with connection.cursor() as cur:
            cur.execute(
                """SELECT u.storage_object_key, u.object_version, u.verified_sha256,
                          c.mime_type, c.media_type
                   FROM fluxhub_upload_session u
                   JOIN content_item c ON c.content_id = u.content_id
                   WHERE c.content_id = %s
                     AND c.source_type = 'catalogue_asset'
                     AND u.state = 'verified'
                     AND c.publication_state = 'published'
                     AND c.rights_state = 'cleared'
                     AND c.moderation_state = 'approved'
                     AND c.safety_state = 'clean'
                     AND c.availability_state = 'available'
                     AND c.deleted_at IS NULL
                     AND c.media_type IN ('image','video','audio')
                     AND EXISTS (
                       SELECT 1 FROM fluxhub_account owner
                       WHERE owner.account_id = c.creator_account_id
                         AND owner.account_status = 'active'
                     )
                     AND (
                       ( %s = 'catalogue_asset' AND c.visibility = 'public'
                         AND %s::uuid = c.content_id )
                       OR
                       ( %s = 'social_post' AND EXISTS (
                           SELECT 1
                           FROM social_post sp
                           JOIN content_item p ON p.content_id = sp.post_id
                           JOIN fluxhub_account owner ON owner.account_id = p.creator_account_id
                             AND owner.account_status = 'active'
                           WHERE sp.post_id = %s
                             AND sp.attachment_content_id = c.content_id
                             AND sp.publication_state = 'published'
                             AND sp.visibility IN ('public','followers')
                             AND p.source_type = 'social_post'
                             AND p.publication_state = 'published'
                             AND p.moderation_state = 'approved'
                             AND p.safety_state = 'clean'
                             AND p.availability_state = 'available'
                             AND p.deleted_at IS NULL
                             AND (%s::uuid IS NULL OR NOT EXISTS (
                               SELECT 1 FROM account_block b
                               WHERE (b.blocker_account_id = %s::uuid
                                      AND b.blocked_account_id = p.creator_account_id)
                                  OR (b.blocker_account_id = p.creator_account_id
                                      AND b.blocked_account_id = %s::uuid)
                             ))
                             AND (
                               (sp.visibility = 'public' AND p.visibility = 'public' AND c.visibility = 'public')
                               OR
                               (sp.visibility = 'followers' AND p.visibility = 'unlisted'
                                AND %s::uuid IS NOT NULL
                                AND EXISTS (
                                  SELECT 1 FROM account_follow f
                                  WHERE f.follower_account_id = %s::uuid
                                    AND f.followed_account_id = p.creator_account_id
                                ))
                             )
                       ))
                     )""",
                (asset_id, source_type, asset_id, source_type,
                 feed_item.get("contentId"), account_id, account_id,
                 account_id, account_id, account_id),
            )
            row = cur.fetchone()
        if not row:
            return None
        object_key, stored_version, verified_hash, mime_type, asset_media_type = row
        version_parts = stored_version.split(":", 3) if isinstance(stored_version, str) else []
        if (not isinstance(object_key, str) or not object_key.startswith("private/fluxhub/immutable/")
                or len(version_parts) != 4 or version_parts[0] != "sha256"
                or not version_parts[2] or not version_parts[3]
                or not isinstance(verified_hash, str)
                or not re.fullmatch(r"[0-9a-f]{64}", verified_hash)
                or version_parts[1] != verified_hash
                or asset_media_type != feed_item.get("mediaType")):
            return None
        mime_type = (mime_type or "").lower().split(";", 1)[0].strip()
        if mime_type not in self._SAFE_MIME_TYPES:
            return None
        try:
            current_version = self.storage.get_object_version(object_key, verified_hash)
            if current_version != stored_version:
                return None
            url, _lifetime = self.storage.create_media_url(
                object_key, mime_type, expires_in=expires_in_seconds
            )
        except Exception:
            # Delivery is deliberately fail-closed; the feed item remains text-only.
            return None
        return url if isinstance(url, str) else None
