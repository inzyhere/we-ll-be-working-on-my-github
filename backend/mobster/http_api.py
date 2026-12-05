"""Small WSGI boundary for Mobster discovery and identity/session endpoints.

Bearer verification remains injected by the host. Password and passkey handlers
are available only when their trusted backend services are configured.
"""
import json
import logging
import re
import uuid
from typing import Protocol
from urllib.parse import parse_qs

from .auth_service import (
    InvalidAuthInput, InvalidCredentials, RefreshReplayDetected, UsernameUnavailable,
)
from .passkey_service import InvalidPasskey, PasskeyConflict
from .recovery_service import RecoveryDeliveryUnavailable
from .feed_repository import (
    IdempotencyConflict,
    InvalidFeedCursor,
    InvalidFeedSession,
    ModeratorAccessDenied,
    PostgresFeedRepository,
)
from .upload_service import (
    PostgresUploadCoordinator,
    UploadIdempotencyConflict,
    UploadNotFound,
    UploadStorageUnavailable,
    UploadTooLarge,
)

_MAX_BODY_BYTES = 64 * 1024
_ALLOWED_SURFACES = {"home", "shorts", "topic", "creator"}


class MediaDeliveryAdapter(Protocol):
    """Trusted signer for published catalogue objects whose stored object-version snapshot still matches storage."""

    def resolve_published_asset(
        self, connection, content_id, *, purpose: str, expires_in_seconds: int,
        feed_item=None, account_id=None,
    ) -> str | None:
        """Return a short-lived HTTPS URL for purpose='media' or 'thumbnail'.

        Implementations must re-check publication, rights, moderation, safety,
        availability and the stored object-version snapshot before signing.
        """
        ...


class FeedHttpApi:
    def __init__(self, connection_factory, cursor_secret, authenticate_bearer,
                 repository_factory=PostgresFeedRepository, upload_storage=None,
                 upload_max_size_bytes=5 * 1024**3, media_delivery=None,
                 auth_service=None, passkey_service=None, recovery_service=None):
        if not callable(connection_factory):
            raise ValueError("connection_factory is required")
        if not isinstance(cursor_secret, (bytes, bytearray)) or len(cursor_secret) < 32:
            raise ValueError("cursor_secret must contain at least 32 random bytes")
        if not callable(authenticate_bearer):
            raise ValueError("authenticate_bearer callback is required")
        self.connection_factory = connection_factory
        self.cursor_secret = bytes(cursor_secret)
        self.authenticate_bearer = authenticate_bearer
        self.repository_factory = repository_factory
        self.upload_storage = upload_storage
        self.upload_max_size_bytes = upload_max_size_bytes
        self.media_delivery = media_delivery
        self.auth_service = auth_service
        self.passkey_service = passkey_service
        self.recovery_service = recovery_service

    @staticmethod
    def _rollback(connection):
        if connection is not None:
            try:
                connection.rollback()
            except Exception:
                pass

    @staticmethod
    def _response(start_response, status, payload):
        body = json.dumps(payload, separators=(",", ":"), default=str).encode("utf-8")
        headers = [
            ("Content-Type", "application/json; charset=utf-8"),
            ("Content-Length", str(len(body))),
            ("Cache-Control", "no-store"),
            ("X-Content-Type-Options", "nosniff"),
        ]
        if isinstance(payload, dict) and payload.get("requestId"):
            headers.append(("X-Request-ID", payload["requestId"]))
        start_response(status, headers)
        return [body]

    @staticmethod
    def _problem(request_id, status, code, title, detail=None, retryable=False):
        problem = {
            "type": "about:blank",
            "code": code,
            "title": title,
            "status": status,
            "retryable": retryable,
            "requestId": request_id,
        }
        if detail:
            problem["detail"] = detail
        return problem

    @staticmethod
    def _header(environ, name):
        return environ.get("HTTP_" + name.upper().replace("-", "_"), "").strip()

    def _account_id(self, environ):
        authorization = self._header(environ, "Authorization")
        if not authorization:
            return None
        match = re.fullmatch(r"Bearer\s+([^\s]+)", authorization, flags=re.IGNORECASE)
        if not match:
            raise PermissionError("invalid authorization header")
        try:
            account_id = self.authenticate_bearer(match.group(1))
        except Exception:
            raise PermissionError("invalid or expired bearer token")
        if not account_id:
            raise PermissionError("invalid or expired bearer token")
        try:
            return str(uuid.UUID(str(account_id)))
        except (ValueError, TypeError, AttributeError):
            raise PermissionError("invalid authenticated account")

    @staticmethod
    def _read_json(environ):
        content_type = environ.get("CONTENT_TYPE", "").split(";", 1)[0].strip().lower()
        if content_type != "application/json":
            raise ValueError("Content-Type must be application/json")
        try:
            length = int(environ.get("CONTENT_LENGTH") or "0")
        except ValueError:
            raise ValueError("invalid content length")
        if length < 1:
            raise ValueError("request body must not be empty")
        if length > _MAX_BODY_BYTES:
            raise OverflowError("request body exceeds 64 KiB")
        raw = environ["wsgi.input"].read(length)
        if len(raw) != length:
            raise ValueError("incomplete request body")
        try:
            value = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            raise ValueError("request body must be valid UTF-8 JSON")
        if not isinstance(value, dict):
            raise ValueError("request body must be a JSON object")
        return value

    def __call__(self, environ, start_response):
        request_id = str(uuid.uuid4())
        method = environ.get("REQUEST_METHOD", "GET").upper()
        path = environ.get("PATH_INFO", "")
        rights_match = re.fullmatch(r"/social/posts/([0-9a-fA-F-]{36})/rights-declarations", path)
        is_rights_route = rights_match is not None
        review_match = re.fullmatch(
            r"/moderation/rights-declarations/([0-9a-fA-F-]{36})", path
        )
        is_review_route = review_match is not None
        is_review_queue_route = path == "/moderation/rights-declarations"
        content_review_match = re.fullmatch(
            r"/moderation/social-posts/([0-9a-fA-F-]{36})", path
        )
        is_content_review_route = content_review_match is not None
        is_content_review_queue_route = path == "/moderation/social-posts"
        asset_rights_match = re.fullmatch(r"/catalogue/assets/([0-9a-fA-F-]{36})/rights-declarations", path)
        asset_rights_submit_route = asset_rights_match is not None
        asset_rights_review_match = re.fullmatch(r"/moderation/asset-rights-declarations/([0-9a-fA-F-]{36})", path)
        asset_rights_review_route = asset_rights_review_match is not None
        asset_rights_queue_route = path == "/moderation/asset-rights-declarations"
        asset_moderation_match = re.fullmatch(r"/moderation/catalogue-assets/([0-9a-fA-F-]{36})", path)
        asset_moderation_route = asset_moderation_match is not None
        asset_moderation_queue_route = path == "/moderation/catalogue-assets"
        asset_status_match = re.fullmatch(r"/catalogue/assets/([0-9a-fA-F-]{36})", path)
        asset_status_route = asset_status_match is not None
        asset_download_match = re.fullmatch(r"/catalogue/assets/([0-9a-fA-F-]{36})/download-url", path)
        asset_download_route = asset_download_match is not None
        asset_publish_match = re.fullmatch(r"/catalogue/assets/([0-9a-fA-F-]{36})/publish", path)
        asset_publish_route = asset_publish_match is not None
        upload_finalize_match = re.fullmatch(
            r"/uploads/([0-9a-fA-F-]{36})/finalize", path
        )
        is_upload_finalize_route = upload_finalize_match is not None
        is_upload_create_route = path == "/uploads"
        is_auth_account_route = path == "/auth/accounts"
        is_auth_username_session_route = path == "/auth/username-sessions"
        is_auth_refresh_route = path == "/auth/refresh"
        is_auth_logout_route = path == "/auth/logout"
        is_recovery_contacts_route = path == "/auth/recovery-contacts"
        is_recovery_consume_route = path == "/auth/recovery-links/consume"
        is_owner_uploads_route = path == "/me/uploads"
        is_account_profile_route = path == "/me/account-profile"
        is_username_claim_route = path == "/me/username"
        is_my_profile_route = path == "/me/profile"
        is_credentials_route = path == "/me/credentials"
        passkey_revoke_match = re.fullmatch(r"/me/passkeys/([A-Za-z0-9_-]{1,1400})", path)
        is_passkey_revoke_route = passkey_revoke_match is not None
        passkey_routes = {
            "/auth/passkeys/registration/options",
            "/auth/passkeys/registration/verify",
            "/auth/passkeys/authentication/options",
            "/auth/passkeys/authentication/verify",
        }
        is_passkey_route = path in passkey_routes
        is_auth_route = (
            is_auth_account_route or is_auth_username_session_route or is_auth_refresh_route
            or is_auth_logout_route or is_recovery_contacts_route or is_recovery_consume_route
            or is_passkey_route
        )
        is_account_security_route = is_credentials_route or is_passkey_revoke_route
        if path not in {"/feed", "/feed/events", "/feed/feedback", "/social/posts", "/topics"} and not is_rights_route and not is_review_route and not is_review_queue_route and not is_content_review_route and not is_content_review_queue_route and not asset_rights_submit_route and not asset_rights_review_route and not asset_rights_queue_route and not asset_moderation_route and not asset_moderation_queue_route and not asset_status_route and not asset_download_route and not asset_publish_route and not is_upload_create_route and not is_upload_finalize_route and not is_auth_route and not is_account_security_route and not is_owner_uploads_route and not is_my_profile_route and not is_account_profile_route and not is_username_claim_route:
            return self._response(start_response, "404 Not Found",
                                  self._problem(request_id, 404, "not_found", "Not Found"))
        if (path in {"/feed", "/feed/feedback", "/topics", "/moderation/rights-declarations", "/moderation/social-posts", "/moderation/asset-rights-declarations", "/moderation/catalogue-assets"} and method != "GET") or ((asset_status_route or asset_download_route) and method != "GET") or (
            (path in {"/feed/events", "/social/posts", "/uploads"} or is_rights_route or is_upload_finalize_route or asset_rights_submit_route or asset_publish_route) and method != "POST"
        ) or ((is_review_route or is_content_review_route or asset_rights_review_route or asset_moderation_route) and method != "PATCH") or (is_auth_route and method != "POST") or (is_credentials_route or is_owner_uploads_route or (is_my_profile_route and method == "GET")) and method != "GET" or (is_my_profile_route and method not in {"GET", "PATCH"}) or (is_account_profile_route and method != "POST") or (is_username_claim_route and method != "POST") or (is_passkey_revoke_route and method != "DELETE"):
            return self._response(start_response, "405 Method Not Allowed",
                                  self._problem(request_id, 405, "method_not_allowed", "Method Not Allowed"))

        connection = None
        try:
            account_id = self._account_id(environ)
            connection = self.connection_factory()
            repository = self.repository_factory(connection, self.cursor_secret)

            if is_username_claim_route:
                if account_id is None:
                    raise PermissionError("sign-in is required")
                payload = self._read_json(environ)
                if set(payload) != {"username"}:
                    raise ValueError("username is required")
                from .creator_profile_service import claim_account_username
                result = claim_account_username(connection, account_id, payload["username"])
                connection.commit()
                return self._response(start_response, "200 OK", result)

            if is_account_profile_route:
                if account_id is None:
                    raise PermissionError("sign-in is required")
                with connection.cursor() as cur:
                    cur.execute(
                        "SELECT account_id, username, display_name FROM fluxhub_account WHERE account_id = %s AND account_status = 'active'",
                        (account_id,),
                    )
                    row = cur.fetchone()
                if not row:
                    raise PermissionError("active Mobster account not found")
                result = {"accountId": str(row[0]), "username": "" if row[1].startswith("m_") else row[1], "displayName": row[2] or ("Mobster member" if row[1].startswith("m_") else row[1])}
                connection.commit()
                return self._response(start_response, "200 OK", result)

            if is_my_profile_route:
                if account_id is None:
                    raise PermissionError("sign-in is required")
                from .creator_profile_service import get_account_profile, update_account_profile
                if method == "GET":
                    result = get_account_profile(connection, account_id)
                else:
                    payload = self._read_json(environ)
                    if set(payload) != {"displayName", "bio"}:
                        raise ValueError("displayName and bio are required")
                    result = update_account_profile(
                        connection, account_id,
                        display_name=payload["displayName"], bio=payload["bio"],
                    )
                connection.commit()
                return self._response(start_response, "200 OK", result)

            if is_owner_uploads_route:
                if account_id is None:
                    raise PermissionError("sign-in is required to list uploads")
                from .owner_uploads_service import list_owner_uploads
                query = parse_qs(environ.get("QUERY_STRING", ""), keep_blank_values=True)
                if set(query) - {"limit"} or any(len(values) != 1 for values in query.values()):
                    raise ValueError("only one limit parameter is supported")
                raw_limit = query.get("limit", ["50"])[0]
                if not raw_limit.isdigit():
                    raise ValueError("limit must be an integer")
                result = list_owner_uploads(connection, account_id, limit=int(raw_limit))
                connection.commit()
                return self._response(start_response, "200 OK", result)

            if is_account_security_route:
                if account_id is None:
                    raise PermissionError("sign-in is required")
                if self.passkey_service is None:
                    return self._response(
                        start_response, "503 Service Unavailable",
                        self._problem(request_id, 503, "passkey_unavailable",
                                      "Credential service is not configured", retryable=True),
                    )
                if is_credentials_route:
                    result = self.passkey_service.list_credentials(connection, account_id)
                    connection.commit()
                    return self._response(start_response, "200 OK", result)
                authorization = self._header(environ, "Authorization")
                auth_match = re.fullmatch(r"Bearer\s+([^\s]+)", authorization, flags=re.IGNORECASE)
                if not auth_match:
                    raise PermissionError("invalid authorization header")
                result = self.passkey_service.revoke_credential(
                    connection, account_id, auth_match.group(1), passkey_revoke_match.group(1)
                )
                connection.commit()
                return self._response(start_response, "200 OK", result)

            if is_auth_route:
                if self.auth_service is None:
                    return self._response(
                        start_response, "503 Service Unavailable",
                        self._problem(request_id, 503, "identity_unavailable",
                                      "Identity service unavailable", retryable=True),
                    )
                payload = self._read_json(environ)
                if is_auth_account_route:
                    if set(payload) - {"username", "credentialMethod", "password"}:
                        raise ValueError("unsupported account creation field")
                    method_name = payload.get("credentialMethod")
                    if method_name == "passkey":
                        if set(payload) != {"username", "credentialMethod"}:
                            raise ValueError("passkey signup accepts only username and credentialMethod")
                        if self.passkey_service is None:
                            return self._response(
                                start_response, "503 Service Unavailable",
                                self._problem(request_id, 503, "passkey_unavailable",
                                              "Passkey service is not configured", retryable=True),
                            )
                        result = self.auth_service.create_passkey_account(
                            connection, payload.get("username"),
                            self._header(environ, "X-Device-Label"),
                        )
                    elif method_name == "password":
                        if set(payload) != {"username", "credentialMethod", "password"}:
                            raise ValueError("password signup requires username, credentialMethod and password")
                        if not isinstance(payload.get("password"), str):
                            raise ValueError("password is required")
                        result = self.auth_service.create_password_account(
                            connection, payload.get("username"), payload["password"],
                            self._header(environ, "X-Device-Label"),
                        )
                    else:
                        raise ValueError("credentialMethod must be password or passkey")
                    connection.commit()
                    return self._response(start_response, "201 Created", result)
                if is_recovery_contacts_route:
                    if account_id is None:
                        raise PermissionError("sign-in is required")
                    if set(payload) != {"email"}:
                        raise ValueError("email is required")
                    if self.recovery_service is None:
                        return self._response(
                            start_response, "503 Service Unavailable",
                            self._problem(request_id, 503, "recovery_unavailable",
                                          "Recovery email service is not configured", retryable=True),
                        )
                    authorization = self._header(environ, "Authorization")
                    auth_match = re.fullmatch(r"Bearer\s+([^\s]+)", authorization, flags=re.IGNORECASE)
                    if not auth_match:
                        raise PermissionError("invalid authorization header")
                    prepared = self.recovery_service.prepare_verification(
                        connection, account_id, auth_match.group(1), payload["email"]
                    )
                    connection.commit()
                    try:
                        self.recovery_service.deliver_verification(prepared)
                    except RecoveryDeliveryUnavailable:
                        return self._response(
                            start_response, "503 Service Unavailable",
                            self._problem(request_id, 503, "recovery_delivery_unavailable",
                                          "Recovery email could not be delivered", retryable=True),
                        )
                    return self._response(start_response, "202 Accepted", {"accepted": True})
                if is_recovery_consume_route:
                    if set(payload) != {"token"} or self.recovery_service is None:
                        if self.recovery_service is None:
                            return self._response(
                                start_response, "503 Service Unavailable",
                                self._problem(request_id, 503, "recovery_unavailable",
                                              "Recovery email service is not configured", retryable=True),
                            )
                        raise ValueError("token is required")
                    result = self.recovery_service.consume_verification(connection, payload["token"])
                    connection.commit()
                    return self._response(start_response, "200 OK", result)
                if is_auth_logout_route:
                    if payload or account_id is None:
                        raise PermissionError("sign-in is required")
                    authorization = self._header(environ, "Authorization")
                    match = re.fullmatch(r"Bearer\s+([^\s]+)", authorization, flags=re.IGNORECASE)
                    if not match:
                        raise PermissionError("invalid authorization header")
                    revoked = self.auth_service.revoke_session(connection, match.group(1))
                    connection.commit()
                    return self._response(start_response, "200 OK", {"revoked": bool(revoked)})
                if is_auth_username_session_route:
                    if set(payload) != {"username", "password"}:
                        raise ValueError("username and password are required")
                    result = self.auth_service.create_username_session(
                        connection, payload["username"], payload["password"],
                        self._header(environ, "X-Device-Label"),
                    )
                    connection.commit()
                    return self._response(start_response, "200 OK", result)
                if is_passkey_route:
                    if self.passkey_service is None:
                        return self._response(
                            start_response, "503 Service Unavailable",
                            self._problem(request_id, 503, "passkey_unavailable",
                                          "Passkey service is not configured", retryable=True),
                        )
                    if path == "/auth/passkeys/registration/options":
                        if account_id is None:
                            raise PermissionError("sign-in is required")
                        if payload:
                            raise ValueError("request body must be an empty object")
                        auth_match = re.fullmatch(r"Bearer\s+([^\s]+)", self._header(environ, "Authorization"), flags=re.IGNORECASE)
                        if not auth_match:
                            raise PermissionError("sign-in is required")
                        result = self.passkey_service.begin_registration(connection, account_id, auth_match.group(1))
                        connection.commit()
                        return self._response(start_response, "200 OK", result)
                    if path == "/auth/passkeys/registration/verify":
                        if account_id is None:
                            raise PermissionError("sign-in is required")
                        if set(payload) - {"challengeId", "credential", "displayName"} or not {"challengeId", "credential"} <= set(payload):
                            raise ValueError("challengeId and credential are required")
                        auth_match = re.fullmatch(r"Bearer\s+([^\s]+)", self._header(environ, "Authorization"), flags=re.IGNORECASE)
                        if not auth_match:
                            raise PermissionError("sign-in is required")
                        result = self.passkey_service.complete_registration(
                            connection, account_id, auth_match.group(1), payload["challengeId"],
                            payload["credential"], payload.get("displayName"),
                        )
                        connection.commit()
                        return self._response(start_response, "201 Created", result)
                    if path == "/auth/passkeys/authentication/options":
                        if set(payload) != {"username"}:
                            raise ValueError("username is required")
                        result = self.passkey_service.begin_authentication(connection, payload["username"])
                        connection.commit()
                        return self._response(start_response, "200 OK", result)
                    if set(payload) != {"challengeId", "credential"}:
                        raise ValueError("challengeId and credential are required")
                    result = self.passkey_service.complete_authentication(
                        connection, payload["challengeId"], payload["credential"],
                        self._header(environ, "X-Device-Label"),
                    )
                    connection.commit()
                    return self._response(start_response, "200 OK", result)
                if set(payload) != {"refreshToken"}:
                    raise ValueError("refreshToken is required")
                result = self.auth_service.rotate_refresh_token(
                    connection, payload["refreshToken"]
                )
                connection.commit()
                return self._response(start_response, "200 OK", result)

            if path == "/topics":
                result = repository.list_public_topics()
            elif path == "/feed":
                query = parse_qs(environ.get("QUERY_STRING", ""), keep_blank_values=True)
                if set(query) - {"cursor", "topicId", "creatorId", "surface", "limit"}:
                    raise ValueError("unsupported query parameter")
                def one(name, default=None):
                    values = query.get(name)
                    if not values:
                        return default
                    if len(values) != 1:
                        raise ValueError(name + " must be supplied once")
                    return values[0]

                surface = one("surface", "home")
                if surface not in _ALLOWED_SURFACES:
                    raise ValueError("unsupported feed surface")
                raw_limit = one("limit", "20")
                if not raw_limit.isdigit():
                    raise ValueError("limit must be an integer")
                limit = int(raw_limit)
                if not 1 <= limit <= 50:
                    raise ValueError("limit must be between 1 and 50")
                topic_id = one("topicId")
                creator_id = one("creatorId")
                for identifier in (topic_id, creator_id):
                    if identifier:
                        uuid.UUID(identifier)
                cursor = one("cursor")
                if cursor and len(cursor) > 4096:
                    raise ValueError("cursor is too long")
                token = self._header(environ, "X-Feed-Session") or None
                result = repository.get_ranked_feed(
                    feed_session_token=token,
                    account_id=account_id,
                    surface=surface,
                    limit=limit,
                    cursor=cursor,
                    topic_id=topic_id,
                    creator_id=creator_id,
                )
                # Media bytes stay private at rest. A configured adapter may issue
                # short-lived HTTPS delivery URLs only for published eligible assets.
                for item in result.get("items", []):
                    item["mediaUrl"] = None
                    item["thumbnailUrl"] = None
                    if self.media_delivery is None or item.get("mediaType") == "text":
                        continue
                    asset_id = item.get("attachmentContentId") or item.get("contentId")
                    if not asset_id:
                        continue
                    for purpose, output_key in (("media", "mediaUrl"), ("thumbnail", "thumbnailUrl")):
                        try:
                            resolver = getattr(self.media_delivery, "resolve_published_asset", None)
                            if not callable(resolver):
                                break
                            resolved = resolver(
                                connection, asset_id, purpose=purpose,
                                expires_in_seconds=300, feed_item=item,
                                account_id=account_id)
                            if isinstance(resolved, str) and len(resolved) <= 4096:
                                from urllib.parse import urlsplit
                                parsed = urlsplit(resolved)
                                if parsed.scheme == "https" and parsed.hostname and not parsed.username and not parsed.password and not parsed.fragment:
                                    item[output_key] = resolved
                        except Exception:
                            # Feed metadata remains available; unavailable media is not
                            # replaced with an unsafe object key or a fabricated URL.
                            continue
            elif is_review_queue_route or is_content_review_queue_route or asset_rights_queue_route or asset_moderation_queue_route:
                if not account_id:
                    raise PermissionError("sign-in is required to access moderation review")
                query = parse_qs(environ.get("QUERY_STRING", ""), keep_blank_values=True)
                if set(query) - {"limit"}:
                    raise ValueError("unsupported query parameter")
                raw_limit = query.get("limit", ["25"])
                if len(raw_limit) != 1 or not raw_limit[0].isdigit():
                    raise ValueError("limit must be an integer")
                limit = int(raw_limit[0])
                result = (
                    repository.list_pending_social_post_rights_declarations(account_id, limit=limit)
                    if is_review_queue_route
                    else repository.list_pending_social_post_moderation(account_id, limit=limit)
                    if is_content_review_queue_route
                    else repository.list_pending_asset_rights_declarations(account_id, limit=limit)
                    if asset_rights_queue_route
                    else repository.list_pending_asset_moderation(account_id, limit=limit)
                )
            elif asset_rights_submit_route:
                if not account_id:
                    raise PermissionError("sign-in is required to submit asset rights")
                payload = self._read_json(environ)
                if set(payload) - {"rightsBasis", "rightsDetail", "statementVersion", "attested"}:
                    raise ValueError("unsupported asset rights declaration field")
                key = self._header(environ, "Idempotency-Key")
                if not key:
                    raise ValueError("Idempotency-Key is required")
                result = repository.submit_asset_rights_declaration(
                    account_id, asset_rights_match.group(1), idempotency_key=key,
                    rights_basis=payload.get("rightsBasis"), rights_detail=payload.get("rightsDetail", ""),
                    statement_version=payload.get("statementVersion", "2026-12-03"),
                    attested=payload.get("attested", False))
            elif asset_rights_review_route:
                if not account_id:
                    raise PermissionError("sign-in is required to review asset rights")
                payload = self._read_json(environ)
                if set(payload) - {"decision", "reviewNote"}:
                    raise ValueError("unsupported asset rights review field")
                result = repository.review_asset_rights_declaration(
                    account_id, asset_rights_review_match.group(1),
                    decision=payload.get("decision"), review_note=payload.get("reviewNote", ""))
            elif asset_moderation_route:
                if not account_id:
                    raise PermissionError("sign-in is required to review catalogue assets")
                payload = self._read_json(environ)
                if set(payload) - {"decision", "reviewNote"}:
                    raise ValueError("unsupported asset moderation field")
                result = repository.review_asset_moderation(
                    account_id, asset_moderation_match.group(1),
                    decision=payload.get("decision"), review_note=payload.get("reviewNote", ""))
            elif asset_status_route:
                if not account_id:
                    raise PermissionError("sign-in is required to read catalogue asset status")
                result = repository.get_catalogue_asset_status(
                    account_id, asset_status_match.group(1))
            elif asset_download_route:
                if not account_id:
                    raise PermissionError("sign-in is required to download an uploaded asset")
                if self.upload_storage is None:
                    raise UploadStorageUnavailable("no storage provider is configured")
                from .asset_download_service import create_owner_download_url
                result = create_owner_download_url(
                    connection, self.upload_storage, account_id,
                    asset_download_match.group(1), expires_in_seconds=300)
            elif asset_publish_route:
                if not account_id:
                    raise PermissionError("sign-in is required to publish catalogue assets")
                key = self._header(environ, "Idempotency-Key")
                if not key:
                    raise ValueError("Idempotency-Key is required")
                raw_length = environ.get("CONTENT_LENGTH") or "0"
                if not raw_length.isdigit() or int(raw_length) != 0:
                    raise ValueError("publish request body must be empty")
                result = repository.publish_catalogue_asset(
                    account_id, asset_publish_match.group(1), idempotency_key=key)
            elif is_upload_create_route or is_upload_finalize_route:
                if not account_id:
                    raise PermissionError("sign-in is required to upload content")
                if self.upload_storage is None:
                    raise UploadStorageUnavailable("no storage provider is configured")
                upload_coordinator = PostgresUploadCoordinator(
                    connection, self.upload_storage,
                    max_size_bytes=self.upload_max_size_bytes,
                )
                if is_upload_create_route:
                    payload = self._read_json(environ)
                    if set(payload) - {"displayName", "declaredMimeType", "sizeBytes", "visibility"}:
                        raise ValueError("unsupported upload session field")
                    result = upload_coordinator.create_session(
                        account_id,
                        idempotency_key=self._header(environ, "Idempotency-Key"),
                        display_name=payload.get("displayName"),
                        declared_mime_type=payload.get("declaredMimeType"),
                        size_bytes=payload.get("sizeBytes"),
                        visibility=payload.get("visibility", "private"),
                    )
                    connection.commit()
                    if result.get("state") == "expired":
                        return self._response(
                            start_response, "410 Gone",
                            self._problem(request_id, 410, "upload_expired", "Upload session expired"),
                        )
                    status = "200 OK" if result.get("replayed") else "201 Created"
                    return self._response(start_response, status, result)
                payload = self._read_json(environ)
                if set(payload) != {"sha256"}:
                    raise ValueError("finalize requires only sha256")
                result = upload_coordinator.finalize(
                    account_id,
                    upload_finalize_match.group(1),
                    idempotency_key=self._header(environ, "Idempotency-Key"),
                    sha256=payload.get("sha256"),
                )
                connection.commit()
                if result.get("state") == "expired":
                    return self._response(
                        start_response, "410 Gone",
                        self._problem(request_id, 410, "upload_expired", "Upload session expired"),
                    )
                status = "202 Accepted" if result.get("state") == "verified" else "422 Unprocessable Entity"
                return self._response(start_response, status, result)
            elif path == "/feed/feedback":
                token = self._header(environ, "X-Feed-Session")
                if not token:
                    raise InvalidFeedSession("X-Feed-Session is required")
                query = parse_qs(environ.get("QUERY_STRING", ""), keep_blank_values=True)
                if set(query) != {"contentIds"} or len(query["contentIds"]) != 1:
                    raise ValueError("contentIds must be supplied once")
                content_ids = [value for value in query["contentIds"][0].split(",") if value]
                result = repository.get_feedback_state(
                    token, content_ids, expected_account_id=account_id
                )
            elif path == "/feed/events":
                token = self._header(environ, "X-Feed-Session")
                if not token:
                    raise InvalidFeedSession("X-Feed-Session is required")
                payload = self._read_json(environ)
                events = payload.get("events")
                if not isinstance(events, list):
                    raise ValueError("events must be an array")
                result = repository.ingest_events(
                    token, events, expected_account_id=account_id
                )
            elif path == "/social/posts":
                if not account_id:
                    raise PermissionError("sign-in is required to publish a post")
                payload = self._read_json(environ)
                if set(payload) - {"postType", "body", "attachmentContentId", "visibility"}:
                    raise ValueError("unsupported social post field")
                idempotency_key = self._header(environ, "Idempotency-Key")
                if not idempotency_key:
                    raise ValueError("Idempotency-Key is required")
                result = repository.create_social_post(
                    account_id,
                    idempotency_key=idempotency_key,
                    post_type=payload.get("postType"),
                    body=payload.get("body", ""),
                    attachment_content_id=payload.get("attachmentContentId"),
                    visibility=payload.get("visibility"),
                )
            elif is_rights_route:
                if not account_id:
                    raise PermissionError("sign-in is required to submit a rights declaration")
                payload = self._read_json(environ)
                if set(payload) - {"rightsBasis", "rightsDetail", "statementVersion", "attested"}:
                    raise ValueError("unsupported rights declaration field")
                idempotency_key = self._header(environ, "Idempotency-Key")
                if not idempotency_key:
                    raise ValueError("Idempotency-Key is required")
                if payload.get("attested") is not True:
                    raise ValueError("explicit rights attestation is required")
                result = repository.submit_social_post_rights_declaration(
                    account_id,
                    rights_match.group(1),
                    idempotency_key=idempotency_key,
                    rights_basis=payload.get("rightsBasis"),
                    rights_detail=payload.get("rightsDetail", ""),
                    statement_version=payload.get("statementVersion", "2026-12-03"),
                    attested=payload.get("attested", False),
                )
            elif is_review_route:
                if not account_id:
                    raise PermissionError("sign-in is required to review a rights declaration")
                payload = self._read_json(environ)
                if set(payload) - {"decision", "reviewNote"}:
                    raise ValueError("unsupported rights review field")
                result = repository.review_social_post_rights_declaration(
                    account_id,
                    review_match.group(1),
                    decision=payload.get("decision"),
                    review_note=payload.get("reviewNote", ""),
                )
            else:
                if not account_id:
                    raise PermissionError("sign-in is required to review social content")
                payload = self._read_json(environ)
                if set(payload) - {"decision", "reviewNote"}:
                    raise ValueError("unsupported content review field")
                result = repository.review_social_post_moderation(
                    account_id,
                    content_review_match.group(1),
                    decision=payload.get("decision"),
                    review_note=payload.get("reviewNote", ""),
                )

            connection.commit()
            if asset_rights_submit_route and result.get("replayed"):
                status = "200 OK"
            else:
                status = ("201 Created" if path == "/social/posts" or is_rights_route or asset_rights_submit_route else
                          "202 Accepted" if path == "/feed/events" else "200 OK")
            return self._response(start_response, status, result)
        except RefreshReplayDetected as exc:
            # Reuse detection revokes the entire refresh family; commit that
            # security action even though the request itself is rejected.
            if connection is not None:
                connection.commit()
            return self._response(start_response, "401 Unauthorized",
                                  self._problem(request_id, 401, "refresh_reuse_detected",
                                                "Refresh token rejected", str(exc)))
        except PasskeyConflict as exc:
            self._rollback(connection)
            return self._response(start_response, "409 Conflict",
                                  self._problem(request_id, 409, "credential_conflict",
                                                "Credential change blocked", str(exc)))
        except InvalidCredentials as exc:
            # Failed password attempts write a coarse audit event. The auth
            # request has no other writes on this failure path.
            if connection is not None and (path == "/auth/username-sessions" or path.endswith("/verify")):
                connection.commit()
            else:
                self._rollback(connection)
            return self._response(start_response, "401 Unauthorized",
                                  self._problem(request_id, 401, "invalid_credentials",
                                                "Invalid credentials", str(exc)))
        except UsernameUnavailable as exc:
            self._rollback(connection)
            return self._response(start_response, "409 Conflict",
                                  self._problem(request_id, 409, "username_unavailable",
                                                "Username unavailable", str(exc)))
        except InvalidAuthInput as exc:
            self._rollback(connection)
            return self._response(start_response, "400 Bad Request",
                                  self._problem(request_id, 400, "invalid_auth_input",
                                                "Invalid authentication input", str(exc)))
        except PermissionError as exc:
            self._rollback(connection)
            return self._response(start_response, "401 Unauthorized",
                                  self._problem(request_id, 401, "unauthorized", "Unauthorized", str(exc)))
        except ModeratorAccessDenied as exc:
            self._rollback(connection)
            return self._response(start_response, "403 Forbidden",
                                  self._problem(request_id, 403, "forbidden",
                                                "Forbidden", str(exc)))
        except (IdempotencyConflict, UploadIdempotencyConflict) as exc:
            self._rollback(connection)
            return self._response(start_response, "409 Conflict",
                                  self._problem(request_id, 409, "idempotency_conflict",
                                                "Idempotency conflict", str(exc)))
        except UploadNotFound as exc:
            self._rollback(connection)
            return self._response(start_response, "404 Not Found",
                                  self._problem(request_id, 404, "upload_not_found", "Upload not found", str(exc)))
        except UploadTooLarge as exc:
            self._rollback(connection)
            return self._response(start_response, "413 Payload Too Large",
                                  self._problem(request_id, 413, "upload_too_large",
                                                "Upload too large", str(exc)))
        except UploadStorageUnavailable as exc:
            self._rollback(connection)
            return self._response(start_response, "503 Service Unavailable",
                                  self._problem(request_id, 503, "upload_storage_unavailable",
                                                "Upload storage unavailable", str(exc), retryable=True))
        except InvalidFeedSession as exc:
            self._rollback(connection)
            return self._response(start_response, "401 Unauthorized",
                                  self._problem(request_id, 401, "invalid_feed_session", "Unauthorized", str(exc)))
        except InvalidFeedCursor as exc:
            self._rollback(connection)
            return self._response(start_response, "400 Bad Request",
                                  self._problem(request_id, 400, "invalid_cursor", "Invalid cursor", str(exc)))
        except OverflowError as exc:
            self._rollback(connection)
            return self._response(start_response, "413 Payload Too Large",
                                  self._problem(request_id, 413, "payload_too_large", "Payload Too Large", str(exc)))
        except (ValueError, TypeError) as exc:
            self._rollback(connection)
            return self._response(start_response, "400 Bad Request",
                                  self._problem(request_id, 400, "invalid_request", "Invalid request", str(exc)))
        except Exception:
            # Keep internal diagnostics in server logs; never expose exception details
            # or stack traces to API clients.
            logging.getLogger(__name__).exception(
                "Unhandled Mobster API error request_id=%s method=%s path=%s",
                request_id, method, path,
            )
            self._rollback(connection)
            return self._response(start_response, "503 Service Unavailable",
                                  self._problem(request_id, 503, "feed_unavailable",
                                                "Feed service unavailable", retryable=True))
        finally:
            if connection is not None:
                try:
                    connection.rollback()
                except Exception:
                    pass
                try:
                    connection.close()
                except Exception:
                    pass


def create_feed_app(connection_factory, cursor_secret, authenticate_bearer, *,
                    upload_storage=None, upload_max_size_bytes=5 * 1024**3,
                    media_delivery=None, auth_service=None, passkey_service=None,
                    recovery_service=None):
    """Return a WSGI app; mount it behind TLS, rate limits and request logging."""
    return FeedHttpApi(
        connection_factory, cursor_secret, authenticate_bearer,
        upload_storage=upload_storage,
        upload_max_size_bytes=upload_max_size_bytes,
        media_delivery=media_delivery,
        auth_service=auth_service,
        passkey_service=passkey_service,
        recovery_service=recovery_service,
    )
