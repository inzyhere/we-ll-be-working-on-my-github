"""PostgreSQL persistence for Mobster discovery.

Uses a caller-supplied DB-API connection; no connection string, pool or secret is
read from this module. The API layer owns authentication and transaction scope.
"""
import base64
import hashlib
import hmac
import json
import secrets
import uuid
from datetime import datetime, timedelta, timezone

from .recommendation import service as ranking_service


_UNSET = object()


_ALLOWED_EVENTS = {
    "impression", "watch_start", "watch_duration", "watch_complete", "replay",
    "like", "unlike", "dislike", "undislike", "save", "unsave",
    "image_open", "image_view_duration", "image_zoom", "image_close",
    "text_open", "text_view_duration", "text_expand",
    "swipe_away", "not_interested", "undo_not_interested", "share", "satisfied",
}


class FeedRepositoryError(Exception):
    pass


class InvalidFeedSession(FeedRepositoryError):
    pass


class InvalidFeedCursor(FeedRepositoryError):
    pass


class IdempotencyConflict(FeedRepositoryError):
    pass


class ModeratorAccessDenied(FeedRepositoryError):
    pass


def _iso(value):
    if isinstance(value, datetime):
        if value.tzinfo is None:
            value = value.replace(tzinfo=timezone.utc)
        return value.astimezone(timezone.utc).isoformat()
    return str(value)


class PostgresFeedRepository:
    """Persistence adapter. The caller owns commit/rollback and connection lifetime."""

    def __init__(self, connection, cursor_secret):
        if connection is None:
            raise ValueError("database connection is required")
        if not isinstance(cursor_secret, (bytes, bytearray)) or len(cursor_secret) < 32:
            raise ValueError("cursor_secret must contain at least 32 random bytes")
        self.connection = connection
        self.cursor_secret = bytes(cursor_secret)

    def issue_feed_session(self, account_id=None, ttl_seconds=86400):
        if not 60 <= int(ttl_seconds) <= 604800:
            raise ValueError("feed session lifetime must be 60 seconds to 7 days")
        token = secrets.token_urlsafe(32)
        session_id = str(uuid.uuid4())
        digest = hashlib.sha256(token.encode("utf-8")).digest()
        with self.connection.cursor() as cur:
            cur.execute(
                """INSERT INTO feed_session
                   (feed_session_id, account_id, token_sha256, expires_at)
                   VALUES (%s, %s, %s, now() + (%s * interval '1 second'))""",
                (session_id, account_id, digest, int(ttl_seconds)),
            )
        return {"feedSessionId": session_id, "feedSessionToken": token,
                "expiresInSeconds": int(ttl_seconds)}

    def _resolve_session(self, token):
        if not isinstance(token, str) or not 20 <= len(token) <= 256:
            raise InvalidFeedSession("invalid feed session")
        digest = hashlib.sha256(token.encode("utf-8")).digest()
        with self.connection.cursor() as cur:
            cur.execute(
                """SELECT feed_session_id, account_id
                   FROM feed_session
                   WHERE token_sha256 = %s AND revoked_at IS NULL AND expires_at > now()""",
                (digest,),
            )
            row = cur.fetchone()
        if not row:
            raise InvalidFeedSession("expired or invalid feed session")
        # psycopg may return UUID objects while the API auth adapter returns strings.
        # Normalize before enforcing account/session binding comparisons.
        return str(row[0]), str(row[1]) if row[1] is not None else None

    def ingest_events(self, feed_session_token, events, *, account_id=_UNSET, expected_account_id=_UNSET):
        if account_id is not _UNSET and expected_account_id is not _UNSET:
            raise ValueError("supply only one expected account argument")
        if expected_account_id is not _UNSET:
            account_id = expected_account_id
        if not isinstance(events, list) or not 1 <= len(events) <= 100:
            raise ValueError("events must contain 1 to 100 items")
        session_id, session_account_id = self._resolve_session(feed_session_token)
        if account_id is not _UNSET and session_account_id != account_id:
            raise InvalidFeedSession("feed session account mismatch")
        account_id = session_account_id
        accepted = 0
        with self.connection.cursor() as cur:
            for event in events:
                if not isinstance(event, dict):
                    continue
                event_id = str(event.get("eventId") or "").strip()
                content_id = str(event.get("contentId") or "").strip()
                event_type = str(event.get("eventType") or "").strip().lower()
                if not 8 <= len(event_id) <= 128 or event_type not in _ALLOWED_EVENTS:
                    continue
                try:
                    uuid.UUID(content_id)
                    occurred_at = datetime.fromisoformat(
                        str(event.get("occurredAt")).replace("Z", "+00:00")
                    )
                    if occurred_at.tzinfo is None:
                        occurred_at = occurred_at.replace(tzinfo=timezone.utc)
                    occurred_at = occurred_at.astimezone(timezone.utc)
                    now = datetime.now(timezone.utc)
                    if occurred_at < now - timedelta(days=90) or occurred_at > now + timedelta(minutes=5):
                        continue
                    watched_ms = min(86400000, max(0, int(event.get("watchedDurationMs") or 0)))
                    active_ms = min(86400000, max(0, int(event.get("activeDurationMs") or 0)))
                    position = min(10000, max(0, int(event.get("position") or 0)))
                    surface = str(event.get("surface") or "home")
                    if surface not in {"home", "topic", "search", "creator", "shorts"}:
                        surface = "home"
                except (ValueError, TypeError, OverflowError):
                    continue
                cur.execute(
                    """INSERT INTO feed_event
                       (feed_session_id, event_id, account_id, content_id, event_type,
                        occurred_at, watched_duration_ms, active_duration_ms, position, surface)
                       SELECT %s, %s, %s, c.content_id, %s, %s, %s, %s, %s, %s
                       FROM content_item c
                       WHERE c.content_id = %s
                         AND (
                           (%s IN ('image_open','image_view_duration','image_zoom','image_close')
                            AND c.media_type = 'image')
                           OR (%s IN ('text_open','text_view_duration','text_expand')
                               AND c.media_type = 'text')
                           OR (%s IN ('watch_start','watch_duration','watch_complete','replay')
                               AND c.media_type IN ('video','audio'))
                           OR (%s IN ('impression','like','unlike','dislike','undislike',
                                      'save','unsave','swipe_away','not_interested',
                                      'undo_not_interested','share','satisfied'))
                         )
                         AND EXISTS (
                           SELECT 1 FROM feed_session_item exposure
                           WHERE exposure.feed_session_id = %s
                             AND exposure.content_id = c.content_id
                         )
                       ON CONFLICT (feed_session_id, event_id) DO NOTHING""",
                    (session_id, event_id, account_id, event_type, occurred_at,
                     watched_ms, active_ms, position, surface, content_id,
                     event_type, event_type, event_type, event_type, session_id),
                )
                accepted += max(0, cur.rowcount)
                if account_id and cur.rowcount:
                    feedback = {
                        "like": ("like", True), "unlike": ("like", False),
                        "dislike": ("dislike", True), "undislike": ("dislike", False),
                        "save": ("save", True), "unsave": ("save", False),
                        "not_interested": ("not_interested", True),
                        "undo_not_interested": ("not_interested", False),
                    }.get(event_type)
                    if feedback:
                        feedback_type, is_active = feedback
                        cur.execute(
                            """INSERT INTO feed_item_feedback
                               (account_id, content_id, feedback_type, is_active, last_event_at)
                               VALUES (%s, %s, %s, %s, %s)
                               ON CONFLICT (account_id, content_id, feedback_type)
                               DO UPDATE SET is_active = EXCLUDED.is_active,
                                             last_event_at = EXCLUDED.last_event_at,
                                             updated_at = now()
                               WHERE EXCLUDED.last_event_at >= feed_item_feedback.last_event_at""",
                            (account_id, content_id, feedback_type, is_active, occurred_at),
                        )
        return {"accepted": accepted, "received": len(events)}

    def get_feedback_state(self, feed_session_token, content_ids, *, expected_account_id=_UNSET):
        """Read feedback only for content already served in this feed session."""
        if not isinstance(content_ids, list) or not 1 <= len(content_ids) <= 100:
            raise ValueError("content_ids must contain 1 to 100 IDs")
        normalized = []
        for value in content_ids:
            try:
                normalized.append(str(uuid.UUID(str(value))))
            except (ValueError, TypeError, AttributeError):
                raise ValueError("content_ids must contain valid UUIDs")
        normalized = list(dict.fromkeys(normalized))
        session_id, session_account_id = self._resolve_session(feed_session_token)
        if expected_account_id is not _UNSET and session_account_id != expected_account_id:
            raise InvalidFeedSession("feed session account mismatch")
        states = {
            content_id: {"contentId": content_id, "liked": False, "disliked": False,
                         "saved": False, "notInterested": False}
            for content_id in normalized
        }
        with self.connection.cursor() as cur:
            if session_account_id:
                cur.execute(
                    """SELECT f.content_id, f.feedback_type, f.is_active
                       FROM feed_item_feedback f
                       JOIN feed_session_item exposure
                         ON exposure.feed_session_id = %s
                        AND exposure.content_id = f.content_id
                       WHERE f.account_id = %s AND f.content_id = ANY(%s::uuid[])
                         AND f.feedback_type IN ('like','dislike','save','not_interested')""",
                    (session_id, session_account_id, normalized),
                )
            else:
                cur.execute(
                    """SELECT DISTINCT ON (mapped.content_id, mapped.feedback_type)
                              mapped.content_id, mapped.feedback_type, mapped.is_active
                       FROM (
                         SELECT e.content_id,
                                CASE e.event_type
                                  WHEN 'like' THEN 'like' WHEN 'unlike' THEN 'like'
                                  WHEN 'dislike' THEN 'dislike' WHEN 'undislike' THEN 'dislike'
                                  WHEN 'save' THEN 'save' WHEN 'unsave' THEN 'save'
                                  WHEN 'not_interested' THEN 'not_interested'
                                  WHEN 'undo_not_interested' THEN 'not_interested'
                                END AS feedback_type,
                                CASE WHEN e.event_type IN ('like','dislike','save','not_interested')
                                     THEN TRUE ELSE FALSE END AS is_active,
                                e.occurred_at, e.event_row_id
                         FROM feed_event e
                         JOIN feed_session_item exposure
                           ON exposure.feed_session_id = e.feed_session_id
                          AND exposure.content_id = e.content_id
                         WHERE e.feed_session_id = %s
                           AND e.content_id = ANY(%s::uuid[])
                           AND e.event_type IN ('like','unlike','dislike','undislike',
                                                'save','unsave','not_interested','undo_not_interested')
                       ) mapped
                       ORDER BY mapped.content_id, mapped.feedback_type,
                                mapped.occurred_at DESC, mapped.event_row_id DESC""",
                    (session_id, normalized),
                )
            rows = cur.fetchall()
        field_names = {
            "like": "liked", "dislike": "disliked",
            "save": "saved", "not_interested": "notInterested",
        }
        for content_id, feedback_type, is_active in rows:
            state_field = field_names.get(feedback_type)
            key = str(content_id)
            if state_field and key in states:
                states[key][state_field] = bool(is_active)
        return {"items": list(states.values())}

    def create_social_post(self, creator_account_id, *, idempotency_key, post_type, body="", attachment_content_id=None, visibility="public"):
        """Create a post projection only after its optional uploaded asset passes gates."""
        try:
            creator_id = str(uuid.UUID(str(creator_account_id)))
        except (ValueError, TypeError, AttributeError):
            raise ValueError("authenticated creator account is required")
        if not isinstance(idempotency_key, str) or not 16 <= len(idempotency_key) <= 128:
            raise ValueError("Idempotency-Key must be 16 to 128 characters")
        if post_type not in {"text", "image", "video", "audio"}:
            raise ValueError("unsupported social post type")
        if visibility not in {"public", "followers", "private"}:
            raise ValueError("unsupported post visibility")
        if not isinstance(body, str) or len(body) > 10000:
            raise ValueError("post body must be at most 10000 characters")
        body = body.strip()
        if post_type == "text":
            if not body or attachment_content_id is not None:
                raise ValueError("text posts require body text and no attachment")
        else:
            if not attachment_content_id:
                raise ValueError("media posts require an uploaded attachment")
            try:
                attachment_content_id = str(uuid.UUID(str(attachment_content_id)))
            except (ValueError, TypeError, AttributeError):
                raise ValueError("invalid attachment content ID")

        request_digest = hashlib.sha256(json.dumps({
            "postType": post_type,
            "body": body,
            "attachmentContentId": attachment_content_id,
            "visibility": visibility,
        }, sort_keys=True, separators=(",", ":")).encode("utf-8")).digest()
        with self.connection.cursor() as cur:
            cur.execute(
                "SELECT pg_advisory_xact_lock(hashtextextended(%s, 0))",
                (creator_id + ":" + idempotency_key,),
            )
            cur.execute(
                """SELECT i.request_sha256, sp.post_id, sp.post_type, sp.body_text,
                          sp.attachment_content_id, sp.visibility, sp.publication_state,
                          ci.rights_state, ci.moderation_state, sp.created_at, sp.updated_at
                   FROM social_post_idempotency i
                   JOIN social_post sp ON sp.post_id = i.post_id
                   JOIN content_item ci ON ci.content_id = sp.post_id
                   WHERE i.creator_account_id = %s AND i.idempotency_key = %s""",
                (creator_id, idempotency_key),
            )
            prior = cur.fetchone()
            if prior:
                if not hmac.compare_digest(bytes(prior[0]), request_digest):
                    raise IdempotencyConflict("Idempotency-Key was already used for a different post")
                return {
                    "postId": str(prior[1]), "creatorId": creator_id, "authorId": creator_id,
                    "postType": prior[2], "body": prior[3],
                    "attachmentContentId": str(prior[4]) if prior[4] else None,
                    "visibility": prior[5], "publicationState": prior[6],
                    "rightsState": prior[7], "moderationState": prior[8],
                    "createdAt": _iso(prior[9]), "updatedAt": _iso(prior[10]),
                }

        post_id = str(uuid.uuid4())
        media_type = post_type
        title = (body[:300] if body else {
            "image": "Image post", "video": "Video post", "audio": "Audio post"
        }[post_type])
        content_visibility = {
            "public": "public", "followers": "unlisted", "private": "private"
        }[visibility]
        with self.connection.cursor() as cur:
            if attachment_content_id is not None:
                cur.execute(
                    """SELECT media_type, mime_type, duration_ms
                       FROM content_item
                       WHERE content_id = %s
                         AND creator_account_id = %s
                         AND source_type = 'catalogue_asset'
                         AND publication_state = 'published'
                         AND rights_state = 'cleared'
                         AND moderation_state = 'approved'
                         AND safety_state = 'clean'
                         AND availability_state = 'available'
                         AND deleted_at IS NULL
                         AND (%s <> 'public' OR visibility = 'public')""",
                    (attachment_content_id, creator_id, visibility),
                )
                asset = cur.fetchone()
                if not asset:
                    raise ValueError("attachment is not an eligible asset owned by this account")
                expected = "audio" if post_type == "audio" else post_type
                if asset[0] != expected:
                    raise ValueError("attachment media type does not match post type")
                if post_type == "audio" and (asset[1] or "").lower() not in {
                    "audio/mpeg", "audio/mp3"
                }:
                    raise ValueError("social audio posts currently accept MP3 assets only")
                mime_type, duration_ms = asset[1], int(asset[2] or 0)
            else:
                mime_type, duration_ms = None, 0

            cur.execute(
                """INSERT INTO content_item
                   (content_id, creator_account_id, source_type, media_type, mime_type,
                    title, body_text, duration_ms, visibility, publication_state,
                    rights_state, moderation_state, safety_state, availability_state,
                    published_at)
                   VALUES (%s, %s, 'social_post', %s, %s, %s, %s, %s, %s,
                           'published', %s, 'pending', 'clean', 'available', now())""",
                (post_id, creator_id, media_type, mime_type, title, body,
                 duration_ms, content_visibility,
                 'cleared' if attachment_content_id is not None else 'pending'),
            )
            cur.execute(
                """INSERT INTO social_post
                   (post_id, creator_account_id, post_type, body_text,
                    attachment_content_id, visibility)
                   VALUES (%s, %s, %s, %s, %s, %s)
                   RETURNING created_at, updated_at""",
                (post_id, creator_id, post_type, body, attachment_content_id, visibility),
            )
            timestamps = cur.fetchone()
            cur.execute(
                """INSERT INTO social_post_idempotency
                   (creator_account_id, idempotency_key, request_sha256, post_id)
                   VALUES (%s, %s, %s, %s)""",
                (creator_id, idempotency_key, request_digest, post_id),
            )
        created_at = _iso(timestamps[0]) if timestamps else None
        updated_at = _iso(timestamps[1]) if timestamps else created_at
        return {
            "postId": post_id,
            "creatorId": creator_id,
            "authorId": creator_id,
            "postType": post_type,
            "body": body,
            "attachmentContentId": attachment_content_id,
            "visibility": visibility,
            "publicationState": "published",
            "rightsState": "cleared" if attachment_content_id is not None else "pending",
            "moderationState": "pending",
            "createdAt": created_at,
            "updatedAt": updated_at,
        }

    def submit_social_post_rights_declaration(
        self, creator_account_id, post_id, *, idempotency_key, rights_basis,
        rights_detail="", statement_version="2026-12-03", attested=False
    ):
        """Record a creator attestation; never treat the claim as verified clearance."""
        try:
            creator_id = str(uuid.UUID(str(creator_account_id)))
            canonical_post_id = str(uuid.UUID(str(post_id)))
        except (ValueError, TypeError, AttributeError):
            raise ValueError("valid creator and post IDs are required")
        if not isinstance(idempotency_key, str) or not 16 <= len(idempotency_key) <= 128:
            raise ValueError("Idempotency-Key must be 16 to 128 characters")
        if rights_basis not in {"original", "licensed", "public_domain", "permission", "other"}:
            raise ValueError("unsupported rights basis")
        if not isinstance(rights_detail, str) or len(rights_detail) > 2000:
            raise ValueError("rights detail must be at most 2000 characters")
        rights_detail = rights_detail.strip()
        if not isinstance(statement_version, str) or not 1 <= len(statement_version) <= 64:
            raise ValueError("invalid rights statement version")
        if attested is not True:
            raise ValueError("explicit rights attestation is required")

        request_digest = hashlib.sha256(json.dumps({
            "postId": canonical_post_id,
            "rightsBasis": rights_basis,
            "rightsDetail": rights_detail,
            "statementVersion": statement_version,
            "attested": True,
        }, sort_keys=True, separators=(",", ":")).encode("utf-8")).digest()
        with self.connection.cursor() as cur:
            cur.execute(
                "SELECT pg_advisory_xact_lock(hashtextextended(%s, 0))",
                (creator_id + ":rights:" + idempotency_key,),
            )
            cur.execute(
                """SELECT declaration_id, request_sha256, declaration_version,
                          rights_basis, rights_detail, statement_version, review_state,
                          submitted_at
                   FROM social_post_rights_declaration
                   WHERE creator_account_id = %s AND idempotency_key = %s""",
                (creator_id, idempotency_key),
            )
            prior = cur.fetchone()
            if prior:
                if not hmac.compare_digest(bytes(prior[1]), request_digest):
                    raise IdempotencyConflict(
                        "Idempotency-Key was already used for a different rights declaration"
                    )
                return {
                    "declarationId": str(prior[0]),
                    "postId": canonical_post_id,
                    "declarationVersion": prior[2],
                    "rightsBasis": prior[3],
                    "rightsDetail": prior[4],
                    "statementVersion": prior[5],
                    "reviewState": prior[6],
                    "submittedAt": _iso(prior[7]),
                }
            cur.execute(
                """SELECT sp.post_type, ci.rights_state
                   FROM social_post sp
                   JOIN content_item ci ON ci.content_id = sp.post_id
                   WHERE sp.post_id = %s AND sp.creator_account_id = %s
                     AND sp.publication_state = 'published'""",
                (canonical_post_id, creator_id),
            )
            post = cur.fetchone()
            if not post:
                raise ValueError("post does not exist or is not owned by this creator")
            if post[0] != "text" or post[1] != "pending":
                raise ValueError("rights declarations are currently required only for text posts pending rights review")
            cur.execute(
                "SELECT pg_advisory_xact_lock(hashtextextended(%s, 0))",
                ("rights-post:" + canonical_post_id,),
            )
            cur.execute(
                """SELECT COALESCE(MAX(declaration_version), 0) + 1
                   FROM social_post_rights_declaration
                   WHERE post_id = %s""",
                (canonical_post_id,),
            )
            declaration_version = cur.fetchone()[0]
            declaration_id = str(uuid.uuid4())
            cur.execute(
                """INSERT INTO social_post_rights_declaration
                   (declaration_id, post_id, creator_account_id, declaration_version,
                    rights_basis, rights_detail, statement_version, attested,
                    idempotency_key, request_sha256)
                   VALUES (%s, %s, %s, %s, %s, %s, %s, TRUE, %s, %s)
                   RETURNING submitted_at""",
                (declaration_id, canonical_post_id, creator_id, declaration_version,
                 rights_basis, rights_detail, statement_version, idempotency_key,
                 request_digest),
            )
            submitted_at = cur.fetchone()[0]
        return {
            "declarationId": declaration_id,
            "postId": canonical_post_id,
            "declarationVersion": declaration_version,
            "rightsBasis": rights_basis,
            "rightsDetail": rights_detail,
            "statementVersion": statement_version,
            "reviewState": "pending",
            "submittedAt": _iso(submitted_at),
        }

    def review_social_post_rights_declaration(
        self, reviewer_account_id, declaration_id, *, decision, review_note=""
    ):
        """Apply a moderator-reviewed rights decision; creator claims alone never clear rights."""
        try:
            reviewer_id = str(uuid.UUID(str(reviewer_account_id)))
            canonical_declaration_id = str(uuid.UUID(str(declaration_id)))
        except (ValueError, TypeError, AttributeError):
            raise ValueError("valid reviewer and declaration IDs are required")
        if decision not in {"accepted", "rejected"}:
            raise ValueError("decision must be accepted or rejected")
        if not isinstance(review_note, str) or len(review_note) > 2000:
            raise ValueError("review note must be at most 2000 characters")
        review_note = review_note.strip()

        with self.connection.cursor() as cur:
            cur.execute(
                """SELECT 1 FROM fluxhub_moderator
                   WHERE account_id = %s AND active = TRUE AND can_review_rights = TRUE""",
                (reviewer_id,),
            )
            if not cur.fetchone():
                raise ModeratorAccessDenied("account is not authorized to review rights declarations")
            cur.execute(
                """SELECT d.post_id, d.creator_account_id, d.review_state
                   FROM social_post_rights_declaration d
                   WHERE d.declaration_id = %s
                   FOR UPDATE""",
                (canonical_declaration_id,),
            )
            declaration = cur.fetchone()
            if not declaration:
                raise ValueError("rights declaration not found")
            post_id, creator_id, review_state = declaration
            if str(creator_id) == reviewer_id:
                raise ModeratorAccessDenied("creators cannot review their own rights declarations")
            if review_state != "pending":
                raise ValueError("rights declaration has already been reviewed")
            cur.execute(
                """UPDATE social_post_rights_declaration
                   SET review_state = %s, reviewed_at = now(),
                       reviewer_account_id = %s, review_note = %s
                   WHERE declaration_id = %s AND review_state = 'pending'""",
                (decision, reviewer_id, review_note, canonical_declaration_id),
            )
            if cur.rowcount != 1:
                raise ValueError("rights declaration is no longer pending")
            cur.execute(
                """UPDATE content_item
                   SET rights_state = %s, updated_at = now()
                   WHERE content_id = %s AND source_type = 'social_post'
                     AND rights_state = 'pending'""",
                ("cleared" if decision == "accepted" else "restricted", post_id),
            )
            if cur.rowcount != 1:
                raise ValueError("post rights state is no longer pending")
            cur.execute(
                """SELECT reviewed_at FROM social_post_rights_declaration
                   WHERE declaration_id = %s""",
                (canonical_declaration_id,),
            )
            reviewed_at = cur.fetchone()[0]
        return {
            "declarationId": canonical_declaration_id,
            "postId": str(post_id),
            "reviewState": decision,
            "rightsState": "cleared" if decision == "accepted" else "restricted",
            "reviewerAccountId": reviewer_id,
            "reviewedAt": _iso(reviewed_at),
        }

    def list_pending_social_post_rights_declarations(self, reviewer_account_id, *, limit=25):
        """Return the oldest pending declarations to an authorized rights reviewer."""
        try:
            reviewer_id = str(uuid.UUID(str(reviewer_account_id)))
        except (ValueError, TypeError, AttributeError):
            raise ValueError("valid reviewer account ID is required")
        if not isinstance(limit, int) or isinstance(limit, bool) or not 1 <= limit <= 50:
            raise ValueError("limit must be between 1 and 50")
        with self.connection.cursor() as cur:
            cur.execute(
                """SELECT 1 FROM fluxhub_moderator
                   WHERE account_id = %s AND active = TRUE AND can_review_rights = TRUE""",
                (reviewer_id,),
            )
            if not cur.fetchone():
                raise ModeratorAccessDenied("account is not authorized to review rights declarations")
            cur.execute(
                """SELECT d.declaration_id, d.post_id, d.creator_account_id,
                          a.username, d.declaration_version, d.rights_basis,
                          d.rights_detail, d.statement_version, d.submitted_at
                   FROM social_post_rights_declaration d
                   JOIN fluxhub_account a ON a.account_id = d.creator_account_id
                   WHERE d.review_state = 'pending'
                   ORDER BY d.submitted_at ASC, d.declaration_id ASC
                   LIMIT %s""",
                (limit,),
            )
            rows = cur.fetchall()
        return {
            "items": [
                {
                    "declarationId": str(row[0]),
                    "postId": str(row[1]),
                    "creatorId": str(row[2]),
                    "creatorUsername": row[3],
                    "declarationVersion": row[4],
                    "rightsBasis": row[5],
                    "rightsDetail": row[6],
                    "statementVersion": row[7],
                    "submittedAt": _iso(row[8]),
                }
                for row in rows
            ]
        }

    def list_pending_social_post_moderation(self, reviewer_account_id, *, limit=25):
        """Return oldest pending social posts to an authorized content moderator."""
        try:
            reviewer_id = str(uuid.UUID(str(reviewer_account_id)))
        except (ValueError, TypeError, AttributeError):
            raise ValueError("valid reviewer account ID is required")
        if not isinstance(limit, int) or isinstance(limit, bool) or not 1 <= limit <= 50:
            raise ValueError("limit must be between 1 and 50")
        with self.connection.cursor() as cur:
            cur.execute(
                """SELECT 1 FROM fluxhub_moderator
                   WHERE account_id = %s AND active = TRUE AND can_review_content = TRUE""",
                (reviewer_id,),
            )
            if not cur.fetchone():
                raise ModeratorAccessDenied("account is not authorized to review social content")
            cur.execute(
                """SELECT c.content_id, c.creator_account_id, a.username,
                          sp.post_type, sp.body_text, sp.attachment_content_id,
                          sp.visibility, c.rights_state, c.created_at
                   FROM content_item c
                   JOIN social_post sp ON sp.post_id = c.content_id
                   JOIN fluxhub_account a ON a.account_id = c.creator_account_id
                   WHERE c.source_type = 'social_post'
                     AND c.moderation_state = 'pending'
                     AND c.publication_state = 'published'
                     AND c.deleted_at IS NULL
                   ORDER BY c.created_at ASC, c.content_id ASC
                   LIMIT %s""",
                (limit,),
            )
            rows = cur.fetchall()
        return {
            "items": [
                {
                    "postId": str(row[0]),
                    "creatorId": str(row[1]),
                    "creatorUsername": row[2],
                    "postType": row[3],
                    "body": row[4],
                    "attachmentContentId": str(row[5]) if row[5] else None,
                    "visibility": row[6],
                    "rightsState": row[7],
                    "createdAt": _iso(row[8]),
                }
                for row in rows
            ]
        }

    def review_social_post_moderation(
        self, reviewer_account_id, post_id, *, decision, review_note=""
    ):
        """Record an independent content decision; removal also withdraws the post."""
        try:
            reviewer_id = str(uuid.UUID(str(reviewer_account_id)))
            canonical_post_id = str(uuid.UUID(str(post_id)))
        except (ValueError, TypeError, AttributeError):
            raise ValueError("valid reviewer and post IDs are required")
        if decision not in {"approved", "limited", "removed"}:
            raise ValueError("decision must be approved, limited or removed")
        if not isinstance(review_note, str) or len(review_note) > 2000:
            raise ValueError("review note must be at most 2000 characters")
        review_note = review_note.strip()
        with self.connection.cursor() as cur:
            cur.execute(
                """SELECT 1 FROM fluxhub_moderator
                   WHERE account_id = %s AND active = TRUE AND can_review_content = TRUE""",
                (reviewer_id,),
            )
            if not cur.fetchone():
                raise ModeratorAccessDenied("account is not authorized to review social content")
            cur.execute(
                """SELECT c.creator_account_id, c.moderation_state
                   FROM content_item c
                   JOIN social_post sp ON sp.post_id = c.content_id
                   WHERE c.content_id = %s AND c.source_type = 'social_post'
                     AND c.publication_state = 'published'
                   FOR UPDATE OF c, sp""",
                (canonical_post_id,),
            )
            post = cur.fetchone()
            if not post:
                raise ValueError("social post not found or already withdrawn")
            creator_id, moderation_state = post
            if str(creator_id) == reviewer_id:
                raise ModeratorAccessDenied("creators cannot review their own social posts")
            if moderation_state != "pending":
                raise ValueError("social post has already received a moderation decision")
            review_id = str(uuid.uuid4())
            cur.execute(
                """INSERT INTO social_post_moderation_review
                   (review_id, post_id, creator_account_id, reviewer_account_id,
                    decision, review_note)
                   VALUES (%s, %s, %s, %s, %s, %s)
                   RETURNING reviewed_at""",
                (review_id, canonical_post_id, creator_id, reviewer_id, decision, review_note),
            )
            reviewed_at = cur.fetchone()[0]
            cur.execute(
                """UPDATE content_item
                   SET moderation_state = %s,
                       publication_state = CASE WHEN %s = 'removed' THEN 'removed' ELSE publication_state END,
                       updated_at = now()
                   WHERE content_id = %s AND moderation_state = 'pending'""",
                (decision, decision, canonical_post_id),
            )
            if cur.rowcount != 1:
                raise ValueError("social post moderation state changed concurrently")
            if decision == "removed":
                cur.execute(
                    """UPDATE social_post
                       SET publication_state = 'withdrawn', withdrawn_at = now(),
                           updated_at = now()
                       WHERE post_id = %s AND publication_state = 'published'""",
                    (canonical_post_id,),
                )
                if cur.rowcount != 1:
                    raise ValueError("social post withdrawal state changed concurrently")
        return {
            "reviewId": review_id,
            "postId": canonical_post_id,
            "moderationState": decision,
            "publicationState": "withdrawn" if decision == "removed" else "published",
            "reviewerAccountId": reviewer_id,
            "reviewedAt": _iso(reviewed_at),
        }

    def submit_asset_rights_declaration(
        self, creator_account_id, content_id, *, idempotency_key, rights_basis,
        rights_detail="", statement_version="2026-12-03", attested=False
    ):
        """Immutable creator claim for a catalogue asset; never grants clearance."""
        try:
            creator_id = str(uuid.UUID(str(creator_account_id)))
            asset_id = str(uuid.UUID(str(content_id)))
        except (ValueError, TypeError, AttributeError):
            raise ValueError("valid creator and content IDs are required")
        if not isinstance(idempotency_key, str) or not 16 <= len(idempotency_key) <= 128:
            raise ValueError("Idempotency-Key must be 16 to 128 characters")
        if rights_basis not in {"owns", "authorized", "licensed", "public_domain", "permission", "disputed", "unknown", "other"}:
            raise ValueError("unsupported rights basis")
        if not isinstance(rights_detail, str) or len(rights_detail) > 2000:
            raise ValueError("rights detail must be at most 2000 characters")
        if not isinstance(statement_version, str) or not 1 <= len(statement_version) <= 64:
            raise ValueError("invalid rights statement version")
        if attested is not True:
            raise ValueError("explicit rights attestation is required")
        rights_detail = rights_detail.strip()
        digest = hashlib.sha256(json.dumps({
            "contentId": asset_id, "rightsBasis": rights_basis,
            "rightsDetail": rights_detail, "statementVersion": statement_version,
            "attested": True,
        }, sort_keys=True, separators=(",", ":")).encode("utf-8")).digest()
        with self.connection.cursor() as cur:
            cur.execute("SELECT pg_advisory_xact_lock(hashtextextended(%s, 0))",
                        (creator_id + ":asset-rights:" + idempotency_key,))
            cur.execute(
                """SELECT declaration_id, content_id, request_sha256, declaration_version,
                          rights_basis, rights_detail, statement_version, review_state, submitted_at
                   FROM content_asset_rights_declaration
                   WHERE creator_account_id = %s AND idempotency_key = %s""",
                (creator_id, idempotency_key),
            )
            prior = cur.fetchone()
            if prior:
                if not hmac.compare_digest(bytes(prior[2]), digest):
                    raise IdempotencyConflict("Idempotency-Key was used for a different asset rights declaration")
                return {"declarationId": str(prior[0]), "contentId": str(prior[1]),
                        "declarationVersion": prior[3], "rightsBasis": prior[4],
                        "rightsDetail": prior[5], "statementVersion": prior[6],
                        "reviewState": prior[7], "submittedAt": _iso(prior[8]),
                        "replayed": True}
            cur.execute(
                """SELECT rights_state FROM content_item
                   WHERE content_id = %s AND creator_account_id = %s
                     AND source_type = 'catalogue_asset' AND publication_state = 'draft'
                     AND deleted_at IS NULL FOR UPDATE""",
                (asset_id, creator_id),
            )
            asset = cur.fetchone()
            if not asset:
                raise ValueError("owned draft catalogue asset not found")
            if asset[0] != "pending":
                raise ValueError("asset rights are no longer pending")
            cur.execute(
                """SELECT 1 FROM content_asset_rights_declaration
                   WHERE content_id=%s AND review_state='pending' LIMIT 1""",
                (asset_id,))
            if cur.fetchone():
                raise ValueError("an asset rights declaration is already awaiting review")
            cur.execute(
                """SELECT COALESCE(MAX(declaration_version), 0) + 1
                   FROM content_asset_rights_declaration WHERE content_id = %s""",
                (asset_id,),
            )
            version = cur.fetchone()[0]
            declaration_id = str(uuid.uuid4())
            cur.execute(
                """INSERT INTO content_asset_rights_declaration
                   (declaration_id, content_id, creator_account_id, declaration_version,
                    rights_basis, rights_detail, statement_version, attested,
                    idempotency_key, request_sha256)
                   VALUES (%s,%s,%s,%s,%s,%s,%s,TRUE,%s,%s)
                   RETURNING submitted_at""",
                (declaration_id, asset_id, creator_id, version, rights_basis,
                 rights_detail, statement_version, idempotency_key, digest),
            )
            submitted_at = cur.fetchone()[0]
        return {"declarationId": declaration_id, "contentId": asset_id,
                "declarationVersion": version, "rightsBasis": rights_basis,
                "rightsDetail": rights_detail, "statementVersion": statement_version,
                "reviewState": "pending", "submittedAt": _iso(submitted_at),
                "replayed": False}

    def list_pending_asset_rights_declarations(self, reviewer_account_id, *, limit=25):
        reviewer_id = str(uuid.UUID(str(reviewer_account_id)))
        if not isinstance(limit, int) or isinstance(limit, bool) or not 1 <= limit <= 50:
            raise ValueError("limit must be between 1 and 50")
        with self.connection.cursor() as cur:
            cur.execute("""SELECT 1 FROM fluxhub_moderator
                           WHERE account_id=%s AND active=TRUE AND can_review_rights=TRUE""",
                         (reviewer_id,))
            if not cur.fetchone():
                raise ModeratorAccessDenied("account is not authorized to review rights declarations")
            cur.execute(
                """SELECT d.declaration_id,d.content_id,d.creator_account_id,a.username,
                          d.declaration_version,d.rights_basis,d.rights_detail,
                          d.statement_version,d.submitted_at
                   FROM content_asset_rights_declaration d
                   JOIN fluxhub_account a ON a.account_id=d.creator_account_id
                   WHERE d.review_state='pending'
                   ORDER BY d.submitted_at,d.declaration_id LIMIT %s""", (limit,))
            rows = cur.fetchall()
        return {"items": [{"declarationId":str(x[0]),"contentId":str(x[1]),
            "creatorId":str(x[2]),"creatorUsername":x[3],"declarationVersion":x[4],
            "rightsBasis":x[5],"rightsDetail":x[6],"statementVersion":x[7],
            "submittedAt":_iso(x[8])} for x in rows]}

    def review_asset_rights_declaration(self, reviewer_account_id, declaration_id, *, decision, review_note=""):
        reviewer_id = str(uuid.UUID(str(reviewer_account_id)))
        declaration_id = str(uuid.UUID(str(declaration_id)))
        if decision not in {"accepted", "rejected"}:
            raise ValueError("decision must be accepted or rejected")
        if not isinstance(review_note, str) or len(review_note) > 2000:
            raise ValueError("review note must be at most 2000 characters")
        with self.connection.cursor() as cur:
            cur.execute("""SELECT 1 FROM fluxhub_moderator
                           WHERE account_id=%s AND active=TRUE AND can_review_rights=TRUE""",
                         (reviewer_id,))
            if not cur.fetchone():
                raise ModeratorAccessDenied("account is not authorized to review rights declarations")
            cur.execute(
                """SELECT d.content_id,d.creator_account_id,d.review_state
                   FROM content_asset_rights_declaration d
                   WHERE d.declaration_id=%s FOR UPDATE""", (declaration_id,))
            row = cur.fetchone()
            if not row:
                raise ValueError("asset rights declaration not found")
            content_id, creator_id, state = row
            if str(creator_id) == reviewer_id:
                raise ModeratorAccessDenied("creators cannot review their own asset rights")
            if state != "pending":
                raise ValueError("asset rights declaration has already been reviewed")
            cur.execute(
                """UPDATE content_asset_rights_declaration
                   SET review_state=%s,reviewed_at=now(),reviewer_account_id=%s,review_note=%s
                   WHERE declaration_id=%s AND review_state='pending'""",
                (decision, reviewer_id, review_note.strip(), declaration_id))
            if cur.rowcount != 1:
                raise ValueError("asset rights declaration changed concurrently")
            cur.execute(
                """UPDATE content_item SET rights_state=%s,updated_at=now()
                   WHERE content_id=%s AND source_type='catalogue_asset' AND rights_state='pending'""",
                ("cleared" if decision == "accepted" else "restricted", content_id))
            if cur.rowcount != 1:
                raise ValueError("asset rights state is no longer pending")
            cur.execute("SELECT reviewed_at FROM content_asset_rights_declaration WHERE declaration_id=%s",
                        (declaration_id,))
            reviewed_at = cur.fetchone()[0]
        return {"declarationId":declaration_id,"contentId":str(content_id),
                "reviewState":decision,"rightsState":"cleared" if decision=="accepted" else "restricted",
                "reviewerAccountId":reviewer_id,"reviewedAt":_iso(reviewed_at)}

    def list_pending_asset_moderation(self, reviewer_account_id, *, limit=25):
        reviewer_id = str(uuid.UUID(str(reviewer_account_id)))
        if not isinstance(limit, int) or isinstance(limit, bool) or not 1 <= limit <= 50:
            raise ValueError("limit must be between 1 and 50")
        with self.connection.cursor() as cur:
            cur.execute("""SELECT 1 FROM fluxhub_moderator
                           WHERE account_id=%s AND active=TRUE AND can_review_content=TRUE""",
                         (reviewer_id,))
            if not cur.fetchone():
                raise ModeratorAccessDenied("account is not authorized to review catalogue assets")
            cur.execute(
                """SELECT c.content_id,c.creator_account_id,a.username,c.media_type,c.mime_type,
                          c.title,c.visibility,c.rights_state,c.safety_state,c.created_at
                   FROM content_item c JOIN fluxhub_account a ON a.account_id=c.creator_account_id
                   WHERE c.source_type='catalogue_asset' AND c.publication_state='draft'
                     AND c.moderation_state='pending' AND c.safety_state='clean'
                     AND c.deleted_at IS NULL
                   ORDER BY c.created_at,c.content_id LIMIT %s""", (limit,))
            rows = cur.fetchall()
        return {"items":[{"contentId":str(x[0]),"creatorId":str(x[1]),
            "creatorUsername":x[2],"mediaType":x[3],"mimeType":x[4],"title":x[5],
            "visibility":x[6],"rightsState":x[7],"safetyState":x[8],
            "createdAt":_iso(x[9])} for x in rows]}

    def review_asset_moderation(self, reviewer_account_id, content_id, *, decision, review_note=""):
        reviewer_id = str(uuid.UUID(str(reviewer_account_id)))
        content_id = str(uuid.UUID(str(content_id)))
        if decision not in {"approved", "limited", "removed"}:
            raise ValueError("decision must be approved, limited or removed")
        if not isinstance(review_note, str) or len(review_note) > 2000:
            raise ValueError("review note must be at most 2000 characters")
        with self.connection.cursor() as cur:
            cur.execute("""SELECT 1 FROM fluxhub_moderator
                           WHERE account_id=%s AND active=TRUE AND can_review_content=TRUE""",
                         (reviewer_id,))
            if not cur.fetchone():
                raise ModeratorAccessDenied("account is not authorized to review catalogue assets")
            cur.execute(
                """SELECT creator_account_id,moderation_state,safety_state
                   FROM content_item WHERE content_id=%s AND source_type='catalogue_asset'
                     AND publication_state='draft' AND deleted_at IS NULL FOR UPDATE""",
                (content_id,))
            row = cur.fetchone()
            if not row:
                raise ValueError("draft catalogue asset not found")
            creator_id, state, safety_state = row
            if str(creator_id) == reviewer_id:
                raise ModeratorAccessDenied("creators cannot review their own assets")
            if state != "pending" or safety_state != "clean":
                raise ValueError("asset must be safety-clean and moderation-pending")
            review_id = str(uuid.uuid4())
            cur.execute(
                """INSERT INTO content_asset_moderation_review
                   (review_id,content_id,creator_account_id,reviewer_account_id,decision,review_note)
                   VALUES (%s,%s,%s,%s,%s,%s) RETURNING reviewed_at""",
                (review_id,content_id,creator_id,reviewer_id,decision,review_note.strip()))
            reviewed_at = cur.fetchone()[0]
            cur.execute(
                """UPDATE content_item SET moderation_state=%s,
                       publication_state=CASE WHEN %s='removed' THEN 'removed' ELSE publication_state END,
                       updated_at=now()
                   WHERE content_id=%s AND moderation_state='pending'""",
                (decision,decision,content_id))
            if cur.rowcount != 1:
                raise ValueError("asset moderation state changed concurrently")
        return {"reviewId":review_id,"contentId":content_id,"moderationState":decision,
                "reviewerAccountId":reviewer_id,"reviewedAt":_iso(reviewed_at)}

    def publish_catalogue_asset(self, creator_account_id, content_id, *, idempotency_key):
        creator_id = str(uuid.UUID(str(creator_account_id)))
        content_id = str(uuid.UUID(str(content_id)))
        if not isinstance(idempotency_key, str) or not 16 <= len(idempotency_key) <= 128:
            raise ValueError("Idempotency-Key must be 16 to 128 characters")
        with self.connection.cursor() as cur:
            cur.execute("SELECT pg_advisory_xact_lock(hashtextextended(%s, 0))",
                        (creator_id + ":publish-asset:" + idempotency_key,))
            request_digest = hashlib.sha256(("publish:" + content_id).encode("utf-8")).digest()
            cur.execute(
                """SELECT content_id,request_sha256 FROM content_asset_publication
                   WHERE creator_account_id=%s AND idempotency_key=%s""",
                (creator_id,idempotency_key))
            prior = cur.fetchone()
            if prior:
                if str(prior[0]) != content_id or not hmac.compare_digest(bytes(prior[1]), request_digest):
                    raise IdempotencyConflict("publication Idempotency-Key was used for a different asset")
                cur.execute("SELECT published_at FROM content_item WHERE content_id=%s", (content_id,))
                published_at = cur.fetchone()[0]
                return {"contentId":content_id,"publicationState":"published",
                        "publishedAt":_iso(published_at),"replayed":True}
            cur.execute(
                """SELECT publication_state,visibility,rights_state,moderation_state,
                          safety_state,availability_state,deleted_at,media_type,title,published_at
                   FROM content_item WHERE content_id=%s AND creator_account_id=%s
                     AND source_type='catalogue_asset' FOR UPDATE""",
                (content_id,creator_id))
            row = cur.fetchone()
            if not row:
                raise ValueError("owned catalogue asset not found")
            publication,visibility,rights,moderation,safety,availability,deleted,media_type,title,published_at = row
            if publication == "published":
                raise ValueError("asset was already published with another idempotency key")
            if publication != "draft" or deleted is not None:
                raise ValueError("asset is not publishable")
            gates = {"rights":rights,"moderation":moderation,"safety":safety,"availability":availability}
            failed = [key for key,value in gates.items() if value != (
                "cleared" if key=="rights" else "approved" if key=="moderation" else
                "clean" if key=="safety" else "available")]
            if failed:
                raise ValueError("publication gates not satisfied: " + ",".join(failed))
            cur.execute(
                """UPDATE content_item SET publication_state='published',
                       visibility=%s,published_at=now(),updated_at=now()
                   WHERE content_id=%s AND creator_account_id=%s AND publication_state='draft'
                     AND rights_state='cleared' AND moderation_state='approved'
                     AND safety_state='clean' AND availability_state='available'
                     AND deleted_at IS NULL RETURNING published_at""",
                (visibility,content_id,creator_id))
            published = cur.fetchone()
            if not published:
                raise ValueError("asset publication gates changed concurrently")
            cur.execute(
                """INSERT INTO content_asset_publication
                   (content_id,creator_account_id,idempotency_key,request_sha256)
                   VALUES (%s,%s,%s,%s)""",
                (content_id,creator_id,idempotency_key,request_digest))
        return {"contentId":content_id,"publicationState":"published",
                "publishedAt":_iso(published[0]),"replayed":False}

    def get_catalogue_asset_status(self, creator_account_id, content_id):
        """Return only the authenticated owner's asset lifecycle state."""
        creator_id = str(uuid.UUID(str(creator_account_id)))
        content_id = str(uuid.UUID(str(content_id)))
        with self.connection.cursor() as cur:
            cur.execute(
                """SELECT media_type,mime_type,title,visibility,publication_state,
                          rights_state,moderation_state,safety_state,availability_state,
                          created_at,published_at
                   FROM content_item
                   WHERE content_id=%s AND creator_account_id=%s
                     AND source_type='catalogue_asset' AND deleted_at IS NULL""",
                (content_id,creator_id))
            row = cur.fetchone()
        if not row:
            raise ValueError("owned catalogue asset not found")
        return {
            "contentId":content_id,"mediaType":row[0],"mimeType":row[1],
            "title":row[2],"visibility":row[3],"publicationState":row[4],
            "rightsState":row[5],"moderationState":row[6],"safetyState":row[7],
            "availabilityState":row[8],"createdAt":_iso(row[9]),
            "publishedAt":_iso(row[10]) if row[10] else None,
            "publishable": row[4] == "draft" and row[5] == "cleared"
                and row[6] == "approved" and row[7] == "clean"
                and row[8] == "available",
        }

    def _encode_cursor(self, surface, published_at, content_id, topic_id, creator_id):
        payload = json.dumps({
            "s": surface, "p": _iso(published_at), "i": str(content_id),
            "t": str(topic_id or ""), "c": str(creator_id or ""),
        }, sort_keys=True, separators=(",", ":")).encode("utf-8")
        signature = hmac.new(self.cursor_secret, payload, hashlib.sha256).digest()
        return base64.urlsafe_b64encode(payload + signature).decode("ascii").rstrip("=")

    def _decode_cursor(self, cursor, surface, topic_id, creator_id):
        if not cursor:
            return None
        try:
            raw = base64.urlsafe_b64decode(cursor + "=" * (-len(cursor) % 4))
            payload, signature = raw[:-32], raw[-32:]
            expected = hmac.new(self.cursor_secret, payload, hashlib.sha256).digest()
            if not hmac.compare_digest(signature, expected):
                raise ValueError("signature mismatch")
            data = json.loads(payload.decode("utf-8"))
            if (data.get("s") != surface or data.get("t") != str(topic_id or "")
                    or data.get("c") != str(creator_id or "")):
                raise ValueError("cursor scope mismatch")
            return data
        except (ValueError, TypeError, KeyError, json.JSONDecodeError):
            raise InvalidFeedCursor("invalid or mismatched feed cursor")

    def list_public_topics(self, *, limit=100):
        """Return the public topic catalogue in a stable order."""
        if not isinstance(limit, int) or isinstance(limit, bool) or not 1 <= limit <= 200:
            raise ValueError("topic limit must be between 1 and 200")
        with self.connection.cursor() as cur:
            cur.execute(
                """SELECT topic_id, display_label, canonical_keyword
                   FROM content_topic
                   ORDER BY display_label, canonical_keyword
                   LIMIT %s""",
                (limit,),
            )
            rows = cur.fetchall()
        return {
            "items": [
                {
                    "topicId": str(row[0]),
                    "label": row[1],
                    "canonicalKeyword": row[2],
                }
                for row in rows
            ]
        }

    def get_ranked_feed(self, feed_session_token=None, *, account_id=_UNSET,
                        surface="home", limit=20, cursor=None,
                        topic_id=None, creator_id=None):
        if surface not in {"home", "shorts", "topic", "creator"}:
            raise ValueError("unsupported feed surface")
        limit = min(50, max(1, int(limit)))
        expected_account_id = account_id
        if account_id is _UNSET:
            account_id = None
        if feed_session_token is None:
            issued = self.issue_feed_session(account_id=account_id)
            feed_session_token = issued["feedSessionToken"]
        session_id, session_account_id = self._resolve_session(feed_session_token)
        if expected_account_id is not _UNSET and session_account_id != expected_account_id:
            raise InvalidFeedSession("feed session account mismatch")
        account_id = session_account_id
        decoded = self._decode_cursor(cursor, surface, topic_id, creator_id)
        cursor_time = decoded["p"] if decoded else None
        cursor_id = decoded["i"] if decoded else None
        if surface == "topic" and not topic_id:
            raise ValueError("topic_id is required for topic feed")
        if surface != "topic" and topic_id:
            raise ValueError("topic_id is only valid for topic feed")
        if surface == "creator" and not creator_id:
            raise ValueError("creator_id is required for creator feed")
        if surface != "creator" and creator_id:
            raise ValueError("creator_id is only valid for creator feed")

        query = """SELECT c.content_id, c.creator_account_id, a.username,
                          c.source_type, c.media_type, c.mime_type, c.title,
                          c.body_text, c.language, c.duration_ms, c.has_thumbnail,
                          c.view_count, c.content_quality_score, c.playability_score,
                          c.is_short, c.published_at,
                          COALESCE(array_agg(DISTINCT t.canonical_keyword)
                                   FILTER (WHERE t.topic_id IS NOT NULL), ARRAY[]::text[]) AS topics,
                          COALESCE(array_agg(DISTINCT cit.topic_id)
                                   FILTER (WHERE cit.topic_id IS NOT NULL), ARRAY[]::uuid[]) AS topic_ids,
                          sp.attachment_content_id
                   FROM content_item c
                   JOIN fluxhub_account a ON a.account_id = c.creator_account_id
                   LEFT JOIN content_item_topic cit ON cit.content_id = c.content_id
                   LEFT JOIN content_topic t ON t.topic_id = cit.topic_id
                   LEFT JOIN social_post sp ON sp.post_id = c.content_id
                   WHERE (
                         c.visibility = 'public'
                         OR (
                           c.source_type = 'social_post'
                           AND c.visibility = 'unlisted'
                           AND sp.visibility = 'followers'
                           AND %s::uuid IS NOT NULL
                           AND EXISTS (
                             SELECT 1 FROM account_follow audience
                             WHERE audience.follower_account_id = %s
                               AND audience.followed_account_id = c.creator_account_id
                           )
                         )
                     )
                     AND (c.source_type <> 'social_post'
                          OR (sp.post_id IS NOT NULL
                              AND sp.visibility IN ('public','followers')
                              AND sp.publication_state = 'published'))
                     AND c.publication_state = 'published'
                     AND (
                       c.rights_state = 'cleared'
                       OR (c.source_type = 'social_post' AND c.rights_state = 'pending')
                     )
                     AND c.moderation_state = 'approved'
                     AND c.safety_state = 'clean'
                     AND c.availability_state = 'available'
                     AND c.deleted_at IS NULL
                     AND a.account_status = 'active'
                     AND (%s::timestamptz IS NULL OR c.published_at < %s
                          OR (c.published_at = %s AND c.content_id < %s::uuid))
                     AND (%s <> 'shorts' OR (c.media_type = 'video' AND c.is_short))
                     AND (%s <> 'creator' OR c.creator_account_id = %s::uuid)
                     AND (%s <> 'topic' OR EXISTS (
                         SELECT 1 FROM content_item_topic filter_topic
                         WHERE filter_topic.content_id = c.content_id
                           AND filter_topic.topic_id = %s::uuid))
                     AND (%s::uuid IS NULL OR NOT EXISTS (
                         SELECT 1 FROM account_block b
                         WHERE (b.blocker_account_id = %s::uuid
                                AND b.blocked_account_id = c.creator_account_id)
                            OR (b.blocker_account_id = c.creator_account_id
                                AND b.blocked_account_id = %s::uuid)))
                     AND (%s::uuid IS NULL OR NOT EXISTS (
                         SELECT 1 FROM feed_item_feedback f
                         WHERE f.account_id = %s::uuid AND f.content_id = c.content_id
                           AND f.is_active = TRUE AND f.feedback_type IN ('dislike','not_interested')))
                   GROUP BY c.content_id, a.username, sp.attachment_content_id
                   ORDER BY c.published_at DESC, c.content_id DESC
                   LIMIT %s"""
        params = (
            account_id, account_id,
            cursor_time, cursor_time, cursor_time, cursor_id,
            surface, surface, creator_id,
            surface, topic_id,
            account_id, account_id, account_id,
            account_id, account_id, limit + 1,
        )
        with self.connection.cursor() as cur:
            cur.execute(query, params)
            rows = cur.fetchall()
        has_more = len(rows) > limit
        rows = rows[:limit]
        if not rows:
            return {"items": [], "nextCursor": None,
                    "feedSessionToken": feed_session_token}

        candidates = []
        content_ids = []
        for row in rows:
            content_id = str(row[0])
            content_ids.append(content_id)
            candidates.append({
                "contentId": content_id, "creatorId": str(row[1]),
                "creatorName": row[2], "sourceType": row[3], "mediaType": row[4],
                "mediaMimeType": row[5], "title": row[6], "bodyText": row[7],
                "language": row[8], "durationMs": row[9], "hasThumbnail": row[10],
                "viewCount": row[11], "contentQualityScore": row[12],
                "playabilityScore": row[13], "isShort": row[14],
                "publishedAt": row[15], "topicNames": row[16],
                "topicIds": [str(topic_id) for topic_id in (row[17] or [])],
                "attachmentContentId": str(row[18]) if row[18] else None,
            })
        with self.connection.cursor() as cur:
            cur.execute(
                """SELECT event_id, content_id, event_type, occurred_at,
                          watched_duration_ms, active_duration_ms, position, surface
                   FROM (
                     SELECT event_id, content_id, event_type, occurred_at,
                            watched_duration_ms, active_duration_ms, position, surface,
                            event_row_id
                     FROM feed_event
                     WHERE (account_id = %s OR (account_id IS NULL AND feed_session_id = %s))
                     ORDER BY occurred_at DESC, event_row_id DESC LIMIT 500
                   ) recent
                   ORDER BY occurred_at ASC, event_row_id ASC""",
                (account_id, session_id),
            )
            event_rows = cur.fetchall()
        event_payloads = []
        for row in event_rows:
            event_payloads.append({
                "eventId": row[0], "contentId": str(row[1]), "eventType": row[2],
                "occurredAt": row[3], "watchedDurationMs": row[4],
                "activeDurationMs": row[5], "position": row[6], "surface": row[7],
            })
        catalogue = {item["contentId"]: item for item in candidates}
        # Hydrate older interaction IDs from the canonical catalogue, not event payloads.
        old_ids = {str(e["contentId"]) for e in event_payloads} - set(content_ids)
        if old_ids:
            with self.connection.cursor() as cur:
                cur.execute(
                    """SELECT c.content_id, c.creator_account_id, a.username, c.title,
                              c.media_type, c.duration_ms,
                              COALESCE(array_agg(DISTINCT t.canonical_keyword)
                                       FILTER (WHERE t.topic_id IS NOT NULL), ARRAY[]::text[])
                       FROM content_item c
                       JOIN fluxhub_account a ON a.account_id = c.creator_account_id
                       LEFT JOIN content_item_topic cit ON cit.content_id = c.content_id
                       LEFT JOIN content_topic t ON t.topic_id = cit.topic_id
                       WHERE c.content_id = ANY(%s::uuid[])
                       GROUP BY c.content_id, a.username""",
                    (list(old_ids),),
                )
                for row in cur.fetchall():
                    catalogue[str(row[0])] = {
                        "contentId": str(row[0]), "creatorId": str(row[1]),
                        "creatorName": row[2], "title": row[3], "mediaType": row[4],
                        "durationMs": row[5], "topicNames": row[6] or [],
                    }
        followed_ids = []
        if account_id:
            with self.connection.cursor() as cur:
                cur.execute(
                    "SELECT followed_account_id FROM account_follow WHERE follower_account_id = %s",
                    (account_id,),
                )
                followed_ids = [str(row[0]) for row in cur.fetchall()]
        profile = {"events": event_payloads, "followed_creator_ids": followed_ids}
        ranked = ranking_service.rank_feed_candidates(
            candidates, profile, surface=surface, eligibility_filtered=True,
            interaction_catalogue=catalogue,
        )
        # Record server-served candidates so client events cannot invent impressions
        # or submit engagement for arbitrary catalogue IDs.
        with self.connection.cursor() as cur:
            for item in ranked:
                cur.execute(
                    """INSERT INTO feed_session_item
                       (feed_session_id, content_id, first_served_at, last_served_at, served_count)
                       VALUES (%s, %s, now(), now(), 1)
                       ON CONFLICT (feed_session_id, content_id)
                       DO UPDATE SET last_served_at = now(),
                                     served_count = feed_session_item.served_count + 1""",
                    (session_id, item["contentId"]),
                )
        next_cursor = None
        if has_more:
            last = rows[-1]
            next_cursor = self._encode_cursor(surface, last[15], last[0], topic_id, creator_id)
        feed_items = []
        for item in ranked:
            content_id = item["contentId"]
            media_type = item["mediaType"]
            source_type = item["sourceType"]
            feed_items.append({
                "feedItemId": content_id,
                "contentId": content_id,
                "postId": content_id if source_type == "social_post" else None,
                "creatorId": item["creatorId"],
                "creatorName": item.get("creatorName") or "",
                "sourceType": source_type,
                "mediaType": media_type,
                "title": item.get("title") or "",
                "body": item.get("bodyText") or "",
                "attachmentContentId": item.get("attachmentContentId"),
                "mediaMimeType": item.get("mediaMimeType"),
                "durationMs": item.get("durationMs"),
                "hasThumbnail": bool(item.get("hasThumbnail")),
                "isShort": bool(item.get("isShort")),
                "viewCount": int(item.get("viewCount") or 0),
                "topicNames": item.get("topicNames") or [],
                "topicIds": item.get("topicIds") or [],
                "language": item.get("language"),
                "publishedAt": _iso(item["publishedAt"]) if item.get("publishedAt") is not None else None,
                "rankingContext": {},
            })
        return {"items": feed_items, "nextCursor": next_cursor,
                "feedSessionToken": feed_session_token}
