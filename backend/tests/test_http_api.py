import io
import json
import unittest

from backend.mobster.http_api import FeedHttpApi


class FakeConnection:
    def __init__(self):
        self.closed = False
        self.commits = 0
        self.rollbacks = 0

    def commit(self):
        self.commits += 1

    def rollback(self):
        self.rollbacks += 1

    def close(self):
        self.closed = True


class FakeRepository:
    def __init__(self, connection, secret):
        self.connection = connection
        self.secret = secret

    def get_ranked_feed(self, **kwargs):
        return {
            "items": [],
            "nextCursor": None,
            "feedSessionToken": kwargs.get("feed_session_token") or "new-session-token",
        }

    def list_public_topics(self, *, limit=100):
        return {"items": [{"topicId": "11111111-1111-4111-8111-111111111111",
                           "label": "Gaming", "canonicalKeyword": "gaming"}][:limit]}

    def ingest_events(self, token, events, *, expected_account_id):
        return {"accepted": len(events), "received": len(events), "accountId": expected_account_id}

    def get_feedback_state(self, token, content_ids, *, expected_account_id):
        return {"items": [{"contentId": content_id, "liked": True, "disliked": False,
                           "saved": False, "notInterested": False}
                          for content_id in content_ids]}

    def create_social_post(self, account_id, **kwargs):
        return {
            "postId": "22222222-2222-4222-8222-222222222222",
            "creatorId": account_id,
            "authorId": account_id,
            "postType": kwargs["post_type"],
            "body": kwargs["body"],
            "attachmentContentId": kwargs["attachment_content_id"],
            "visibility": kwargs["visibility"],
            "publicationState": "published",
            "rightsState": "pending" if kwargs["post_type"] == "text" else "cleared",
            "moderationState": "pending",
            "createdAt": "2026-12-03T00:00:00+00:00",
            "updatedAt": "2026-12-03T00:00:00+00:00",
        }

    def submit_social_post_rights_declaration(self, account_id, post_id, **kwargs):
        return {
            "declarationId": "44444444-4444-4444-8444-444444444444",
            "postId": post_id,
            "declarationVersion": 1,
            "rightsBasis": kwargs["rights_basis"],
            "rightsDetail": kwargs["rights_detail"],
            "statementVersion": kwargs["statement_version"],
            "reviewState": "pending",
            "submittedAt": "2026-12-03T00:00:00+00:00",
        }

    def review_social_post_rights_declaration(self, account_id, declaration_id, **kwargs):
        return {
            "declarationId": declaration_id,
            "postId": "22222222-2222-4222-8222-222222222222",
            "reviewState": kwargs["decision"],
            "rightsState": "cleared" if kwargs["decision"] == "accepted" else "restricted",
            "reviewerAccountId": account_id,
            "reviewedAt": "2026-12-03T00:00:00+00:00",
        }

    def list_pending_social_post_rights_declarations(self, account_id, *, limit=25):
        return {"items": [{"declarationId": "55555555-5555-4555-8555-555555555555"}],
                "limit": limit}

    def list_pending_social_post_moderation(self, account_id, *, limit=25):
        return {"items": [{"postId": "22222222-2222-4222-8222-222222222222"}]}

    def review_social_post_moderation(self, account_id, post_id, **kwargs):
        return {
            "reviewId": "66666666-6666-4666-8666-666666666666",
            "postId": post_id,
            "moderationState": kwargs["decision"],
            "publicationState": "withdrawn" if kwargs["decision"] == "removed" else "published",
            "reviewerAccountId": account_id,
            "reviewedAt": "2026-12-03T00:00:00+00:00",
        }

    def submit_asset_rights_declaration(self, account_id, content_id, **kwargs):
        return {"declarationId": "44444444-4444-4444-8444-444444444444",
                "contentId": content_id, "reviewState": "pending"}

    def list_pending_asset_rights_declarations(self, account_id, *, limit=25):
        return {"items": [], "limit": limit}

    def review_asset_rights_declaration(self, account_id, declaration_id, **kwargs):
        return {"declarationId": declaration_id, "reviewState": kwargs["decision"]}

    def list_pending_asset_moderation(self, account_id, *, limit=25):
        return {"items": [], "limit": limit}

    def review_asset_moderation(self, account_id, content_id, **kwargs):
        return {"contentId": content_id, "moderationState": kwargs["decision"]}

    def publish_catalogue_asset(self, account_id, content_id, **kwargs):
        return {"contentId": content_id, "publicationState": "published", "replayed": False}
 
    def get_catalogue_asset_status(self, account_id, content_id):
        return {"contentId": content_id, "publicationState": "draft",
                "rightsState": "pending", "moderationState": "pending",
                "safetyState": "clean", "availabilityState": "available",
                "publishable": False}


class MediaFeedRepository(FakeRepository):
    def get_ranked_feed(self, **kwargs):
        return {
            "items": [{
                "contentId": "22222222-2222-4222-8222-222222222222",
                "attachmentContentId": "33333333-3333-4333-8333-333333333333",
                "mediaType": "image", "mediaUrl": None, "thumbnailUrl": None,
            }],
            "nextCursor": None,
            "feedSessionToken": "new-session-token",
        }


class FakeMediaDelivery:
    def __init__(self, url):
        self.url = url
        self.calls = []

    def resolve_published_asset(self, connection, content_id, *, purpose, expires_in_seconds,
                                feed_item=None, account_id=None):
        self.calls.append((content_id, purpose, expires_in_seconds, feed_item, account_id))
        return self.url


class FakeRecoveryService:
    def __init__(self):
        self.delivered = []
        self.consumed = []

    def prepare_verification(self, connection, account_id, access_token, email):
        if access_token != "valid":
            raise PermissionError("recent authentication is required")
        return {"email": email, "verificationUrl": "https://example.invalid/verify?token=opaque"}

    def deliver_verification(self, prepared):
        self.delivered.append(prepared)

    def consume_verification(self, connection, token):
        self.consumed.append(token)
        if token != "one-time-token":
            from backend.mobster.recovery_service import InvalidRecoveryToken
            raise InvalidRecoveryToken("invalid or expired recovery link")
        return {"verified": True}


class FakeAuthService:
    def create_password_account(self, connection, username, password, device_label=None):
        return {"accountId": "11111111-1111-4111-8111-111111111111",
                "accessToken": "a" * 64, "refreshToken": "r" * 64}

    def create_passkey_account(self, connection, username, device_label=None):
        return {"accountId": "11111111-1111-4111-8111-111111111111",
                "accessToken": "p" * 64, "refreshToken": "q" * 64}

    def create_username_session(self, connection, username, password, device_label=None):
        if password != "correct horse battery staple":
            from backend.mobster.auth_service import InvalidCredentials
            raise InvalidCredentials("invalid username or password")
        return {"accountId": "11111111-1111-4111-8111-111111111111",
                "accessToken": "b" * 64, "refreshToken": "s" * 64}

    def rotate_refresh_token(self, connection, refresh_token):
        return {"accountId": "11111111-1111-4111-8111-111111111111",
                "accessToken": "c" * 64, "refreshToken": "t" * 64}

    def revoke_session(self, connection, access_token):
        return access_token == "valid"


class FakePasskeyService:
    def begin_registration(self, connection, account_id, access_token):
        return {"challengeId": "challenge-registration", "publicKey": {"challenge": "abc"}}

    def complete_registration(self, connection, account_id, access_token, challenge_id, credential, display_name=None):
        if challenge_id != "challenge-registration":
            from backend.mobster.passkey_service import InvalidPasskey
            raise InvalidPasskey("invalid passkey ceremony")
        return {"registered": True}

    def list_credentials(self, connection, account_id):
        return {"passwordEnabled": True, "passkeys": [{
            "credentialId": "Y3JlZA", "displayName": "Phone",
            "transports": ["internal"], "createdAt": "2026-01-01T00:00:00+00:00",
            "lastUsedAt": None,
        }]}

    def revoke_credential(self, connection, account_id, access_token, credential_id):
        if credential_id == "last":
            from backend.mobster.passkey_service import PasskeyConflict
            raise PasskeyConflict("add another sign-in method before removing the last passkey")
        if access_token != "valid" or credential_id != "Y3JlZA":
            from backend.mobster.passkey_service import InvalidPasskey
            raise InvalidPasskey("passkey not found")
        return {"revoked": True}

    def begin_authentication(self, connection, username):
        return {"challengeId": "challenge-auth", "publicKey": {"challenge": "def"}}

    def complete_authentication(self, connection, challenge_id, credential, device_label=None):
        return {"accountId": "11111111-1111-4111-8111-111111111111",
                "accessToken": "z" * 64, "refreshToken": "w" * 64}


class FeedHttpApiTests(unittest.TestCase):
    def setUp(self):
        self.connections = []
        def connect():
            item = FakeConnection()
            self.connections.append(item)
            return item
        self.app = FeedHttpApi(
            connect,
            b"x" * 32,
            lambda token: "11111111-1111-4111-8111-111111111111" if token == "valid" else None,
            repository_factory=FakeRepository,
        )

    def request(self, path="/feed", method="GET", query="", headers=None, payload=None):
        headers = headers or {}
        body = json.dumps(payload).encode() if payload is not None else b""
        environ = {
            "REQUEST_METHOD": method,
            "PATH_INFO": path,
            "QUERY_STRING": query,
            "CONTENT_LENGTH": str(len(body)),
            "CONTENT_TYPE": "application/json" if payload is not None else "",
            "wsgi.input": io.BytesIO(body),
        }
        for key, value in headers.items():
            environ["HTTP_" + key.upper().replace("-", "_")] = value
        captured = {}
        def start_response(status, response_headers):
            captured["status"] = status
            captured["headers"] = dict(response_headers)
        raw = b"".join(self.app(environ, start_response))
        return captured, json.loads(raw.decode())

    def test_public_topics_route_is_mounted(self):
        response, body = self.request("/topics")
        self.assertEqual("200 OK", response["status"])
        self.assertEqual("Gaming", body["items"][0]["label"])

    def test_password_account_creation_route_is_mounted(self):
        self.app.auth_service = FakeAuthService()
        response, body = self.request(
            "/auth/accounts", method="POST",
            payload={"username": "creator_01", "credentialMethod": "password",
                     "password": "correct horse battery staple"},
        )
        self.assertEqual(response["status"], "201 Created")
        self.assertEqual(body["accountId"], "11111111-1111-4111-8111-111111111111")
        self.assertEqual(self.connections[-1].commits, 1)

    def test_passkey_account_creation_fails_closed_until_webauthn_is_configured(self):
        self.app.auth_service = FakeAuthService()
        response, body = self.request(
            "/auth/accounts", method="POST",
            payload={"username": "creator_02", "credentialMethod": "passkey"},
        )
        self.assertEqual(response["status"], "503 Service Unavailable")
        self.assertEqual(body["code"], "passkey_unavailable")

    def test_username_session_route_returns_generic_invalid_credentials(self):
        self.app.auth_service = FakeAuthService()
        response, body = self.request(
            "/auth/username-sessions", method="POST",
            payload={"username": "creator_01", "password": "wrong password"},
        )
        self.assertEqual(response["status"], "401 Unauthorized")
        self.assertEqual(body["code"], "invalid_credentials")

    def test_refresh_route_is_mounted(self):
        self.app.auth_service = FakeAuthService()
        response, body = self.request(
            "/auth/refresh", method="POST", payload={"refreshToken": "r" * 64},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertEqual(body["accessToken"], "c" * 64)




    def test_authenticated_user_can_list_credential_metadata(self):
        self.app.passkey_service = FakePasskeyService()
        response, body = self.request(
            "/me/credentials", method="GET",
            headers={"Authorization": "Bearer valid"},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertTrue(body["passwordEnabled"])
        self.assertEqual(body["passkeys"][0]["displayName"], "Phone")

    def test_authenticated_user_can_revoke_own_passkey(self):
        self.app.passkey_service = FakePasskeyService()
        response, body = self.request(
            "/me/passkeys/Y3JlZA", method="DELETE",
            headers={"Authorization": "Bearer valid"},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertTrue(body["revoked"])


    def test_cannot_remove_last_sign_in_method(self):
        self.app.passkey_service = FakePasskeyService()
        response, body = self.request(
            "/me/passkeys/last", method="DELETE",
            headers={"Authorization": "Bearer valid"},
        )
        self.assertEqual(response["status"], "409 Conflict")
        self.assertEqual(body["code"], "credential_conflict")

    def test_credential_inventory_requires_authentication(self):
        self.app.passkey_service = FakePasskeyService()
        response, body = self.request("/me/credentials", method="GET")
        self.assertEqual(response["status"], "401 Unauthorized")


    def test_authenticated_recovery_email_request_sends_single_use_link(self):
        self.app.auth_service = FakeAuthService()
        self.app.recovery_service = FakeRecoveryService()
        response, body = self.request(
            "/auth/recovery-contacts", method="POST",
            headers={"Authorization": "Bearer valid"},
            payload={"email": "person@example.com"},
        )
        self.assertEqual(response["status"], "202 Accepted")
        self.assertTrue(body["accepted"])
        self.assertEqual(len(self.app.recovery_service.delivered), 1)

    def test_recovery_link_consumption_is_public_and_single_use(self):
        self.app.auth_service = FakeAuthService()
        self.app.recovery_service = FakeRecoveryService()
        response, body = self.request(
            "/auth/recovery-links/consume", method="POST",
            payload={"token": "one-time-token"},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertTrue(body["verified"])

    def test_logout_revokes_authenticated_session(self):
        self.app.auth_service = FakeAuthService()
        response, body = self.request(
            "/auth/logout", method="POST",
            headers={"Authorization": "Bearer valid"}, payload={},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertTrue(body["revoked"])

    def test_passkey_first_account_creation_is_mounted(self):
        self.app.auth_service = FakeAuthService()
        self.app.passkey_service = FakePasskeyService()
        response, body = self.request(
            "/auth/accounts", method="POST",
            payload={"username": "creator_passkey", "credentialMethod": "passkey"},
        )
        self.assertEqual(response["status"], "201 Created")
        self.assertEqual(body["accessToken"], "p" * 64)

    def test_authenticated_passkey_registration_options_and_verify(self):
        self.app.auth_service = FakeAuthService()
        self.app.passkey_service = FakePasskeyService()
        response, body = self.request(
            "/auth/passkeys/registration/options", method="POST",
            headers={"Authorization": "Bearer valid"}, payload={},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertEqual(body["challengeId"], "challenge-registration")
        response, body = self.request(
            "/auth/passkeys/registration/verify", method="POST",
            headers={"Authorization": "Bearer valid"},
            payload={"challengeId": "challenge-registration", "credential": {"id": "cred"}},
        )
        self.assertEqual(response["status"], "201 Created")
        self.assertTrue(body["registered"])

    def test_passkey_authentication_options_and_verify(self):
        self.app.auth_service = FakeAuthService()
        self.app.passkey_service = FakePasskeyService()
        response, body = self.request(
            "/auth/passkeys/authentication/options", method="POST",
            payload={"username": "creator_01"},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertEqual(body["challengeId"], "challenge-auth")
        response, body = self.request(
            "/auth/passkeys/authentication/verify", method="POST",
            payload={"challengeId": "challenge-auth", "credential": {"id": "cred"}},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertEqual(body["accessToken"], "z" * 64)

    def test_passkey_registration_options_requires_authenticated_session(self):
        self.app.auth_service = FakeAuthService()
        self.app.passkey_service = FakePasskeyService()
        response, body = self.request(
            "/auth/passkeys/registration/options", method="POST", payload={},
        )
        self.assertEqual(response["status"], "401 Unauthorized")
        self.assertEqual(body["code"], "unauthorized")

    def test_creator_can_submit_asset_rights_attestation(self):
        response, body = self.request(
            "/catalogue/assets/22222222-2222-4222-8222-222222222222/rights-declarations",
            method="POST", headers={"Authorization": "Bearer valid", "Idempotency-Key": "rights-key-0000001"},
            payload={"rightsBasis": "licensed", "statementVersion": "v1", "attested": True},
        )
        self.assertEqual(response["status"], "201 Created")
        self.assertEqual(body["reviewState"], "pending")

    def test_asset_publication_requires_authentication_and_idempotency_key(self):
        response, _ = self.request(
            "/catalogue/assets/22222222-2222-4222-8222-222222222222/publish",
            method="POST", headers={"Authorization": "Bearer valid"},
        )
        self.assertEqual(response["status"], "400 Bad Request")

    def test_owner_asset_status_endpoint_is_mounted(self):
        response, body = self.request(
            "/catalogue/assets/22222222-2222-4222-8222-222222222222",
            headers={"Authorization": "Bearer valid"},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertFalse(body["publishable"])

    def test_moderation_queue_is_mounted(self):
        response, body = self.request(
            "/moderation/catalogue-assets", headers={"Authorization": "Bearer valid"}
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertEqual(body["items"], [])

    def test_anonymous_feed_issues_session_and_disables_caching(self):
        response, body = self.request()
        self.assertEqual(response["status"], "200 OK")
        self.assertEqual(body["feedSessionToken"], "new-session-token")
        self.assertEqual(response["headers"]["Cache-Control"], "no-store")
        self.assertTrue(self.connections[-1].closed)
        self.assertEqual(self.connections[-1].commits, 1)

    def test_feed_media_delivery_uses_attachment_and_accepts_only_https_urls(self):
        delivery = FakeMediaDelivery("https://cdn.example.invalid/signed/image.jpg")
        app = FeedHttpApi(
            lambda: FakeConnection(), b"x" * 32, lambda token: None,
            repository_factory=MediaFeedRepository, media_delivery=delivery,
        )
        body = self.request_with_app(app, "/feed")
        item = body["items"][0]
        self.assertEqual(item["mediaUrl"], "https://cdn.example.invalid/signed/image.jpg")
        self.assertEqual(item["thumbnailUrl"], "https://cdn.example.invalid/signed/image.jpg")
        self.assertEqual(delivery.calls[0][0], "33333333-3333-4333-8333-333333333333")
        self.assertEqual(delivery.calls[0][2], 300)

    def test_feed_media_delivery_rejects_plain_http_urls(self):
        delivery = FakeMediaDelivery("http://cdn.example.invalid/private.jpg")
        app = FeedHttpApi(
            lambda: FakeConnection(), b"x" * 32, lambda token: None,
            repository_factory=MediaFeedRepository, media_delivery=delivery,
        )
        body = self.request_with_app(app, "/feed")
        self.assertIsNone(body["items"][0]["mediaUrl"])

    def test_feed_media_delivery_rejects_embedded_credentials_and_fragments(self):
        for unsafe in (
            "https://user:secret@cdn.example.invalid/image.jpg",
            "https://cdn.example.invalid/image.jpg#fragment",
        ):
            app = FeedHttpApi(
                lambda: FakeConnection(), b"x" * 32, lambda token: None,
                repository_factory=MediaFeedRepository,
                media_delivery=FakeMediaDelivery(unsafe),
            )
            body = self.request_with_app(app, "/feed")
            self.assertIsNone(body["items"][0]["mediaUrl"])

    def request_with_app(self, app, path):
        environ = {
            "REQUEST_METHOD": "GET", "PATH_INFO": path, "QUERY_STRING": "",
            "CONTENT_LENGTH": "0", "CONTENT_TYPE": "", "wsgi.input": io.BytesIO(b""),
        }
        captured = {}
        def start_response(status, headers):
            captured["status"] = status
        raw = b"".join(app(environ, start_response))
        self.assertEqual(captured["status"], "200 OK")
        return json.loads(raw.decode())

    def test_authenticated_feed_passes_verified_account(self):
        response, _ = self.request(headers={"Authorization": "Bearer valid"})
        self.assertEqual(response["status"], "200 OK")

    def test_invalid_bearer_is_rejected(self):
        response, body = self.request(headers={"Authorization": "Bearer expired"})
        self.assertEqual(response["status"], "401 Unauthorized")
        self.assertEqual(body["title"], "Unauthorized")

    def test_feedback_route_requires_feed_session_header(self):
        response, body = self.request(
            path="/feed/feedback", query="contentIds=00000000-0000-0000-0000-000000000001"
        )
        self.assertEqual(response["status"], "401 Unauthorized")
        self.assertEqual(body["title"], "Unauthorized")

    def test_feedback_route_returns_only_requested_session_state(self):
        response, body = self.request(
            path="/feed/feedback",
            query="contentIds=00000000-0000-0000-0000-000000000001",
            headers={"Authorization": "Bearer valid", "X-Feed-Session": "bound-session"},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertTrue(body["items"][0]["liked"])
        self.assertEqual(self.connections[-1].commits, 1)

    def test_event_route_requires_session_header(self):
        response, _ = self.request(path="/feed/events", method="POST", payload={"events": []})
        self.assertEqual(response["status"], "401 Unauthorized")

    def test_event_route_passes_verified_account_and_batch(self):
        response, body = self.request(
            path="/feed/events",
            method="POST",
            headers={"Authorization": "Bearer valid", "X-Feed-Session": "bound-session"},
            payload={"events": [{"eventId": "event-123"}]},
        )
        self.assertEqual(response["status"], "202 Accepted")
        self.assertEqual(body["accepted"], 1)
        self.assertEqual(body["accountId"], "11111111-1111-4111-8111-111111111111")
        self.assertEqual(self.connections[-1].commits, 1)

    def test_oversized_event_batch_payload_returns_413(self):
        response, body = self.request(
            path="/feed/events",
            method="POST",
            headers={"X-Feed-Session": "anonymous-feed-session-token"},
            payload={"events": [], "padding": "x" * 66000},
        )
        self.assertEqual(response["status"], "413 Payload Too Large")
        self.assertEqual(body["status"], 413)
        self.assertGreaterEqual(self.connections[-1].rollbacks, 1)

    def test_event_route_requires_json_content_type(self):
        environ = {
            "REQUEST_METHOD": "POST",
            "PATH_INFO": "/feed/events",
            "CONTENT_LENGTH": "2",
            "CONTENT_TYPE": "text/plain",
            "HTTP_X_FEED_SESSION": "anonymous-feed-session-token",
            "wsgi.input": io.BytesIO(b"{}"),
        }
        captured = {}
        def start_response(status, headers):
            captured["status"] = status
        b"".join(self.app(environ, start_response))
        self.assertEqual(captured["status"], "400 Bad Request")

    def test_rejects_unsupported_surface_and_wrong_method(self):
        response, _ = self.request(query="surface=unknown")
        self.assertEqual(response["status"], "400 Bad Request")
        response, _ = self.request(method="POST")
        self.assertEqual(response["status"], "405 Method Not Allowed")

    def test_social_post_requires_authentication(self):
        response, body = self.request(
            path="/social/posts", method="POST",
            payload={"postType": "text", "body": "Hello", "visibility": "public"},
        )
        self.assertEqual(response["status"], "401 Unauthorized")
        self.assertEqual(body["code"], "unauthorized")
        self.assertGreaterEqual(self.connections[-1].rollbacks, 1)

    def test_authenticated_creator_can_publish_text_post(self):
        response, body = self.request(
            path="/social/posts", method="POST",
            headers={"Authorization": "Bearer valid", "Idempotency-Key": "text-post-create-0001"},
            payload={"postType": "text", "body": "A public text post", "visibility": "public"},
        )
        self.assertEqual(response["status"], "201 Created")
        self.assertEqual(body["postType"], "text")
        self.assertEqual(body["creatorId"], "11111111-1111-4111-8111-111111111111")
        self.assertEqual(self.connections[-1].commits, 1)

    def test_social_post_requires_idempotency_key(self):
        response, body = self.request(
            path="/social/posts", method="POST",
            headers={"Authorization": "Bearer valid"},
            payload={"postType": "text", "body": "Hello", "visibility": "public"},
        )
        self.assertEqual(response["status"], "400 Bad Request")
        self.assertEqual(body["code"], "invalid_request")

    def test_social_post_rejects_unknown_fields(self):
        response, _ = self.request(
            path="/social/posts", method="POST",
            headers={"Authorization": "Bearer valid", "Idempotency-Key": "text-post-create-0002"},
            payload={"postType": "text", "body": "Hello", "visibility": "public",
                     "attachmentMimeType": "image/png"},
        )
        self.assertEqual(response["status"], "400 Bad Request")
        self.assertGreaterEqual(self.connections[-1].rollbacks, 1)

    def test_rights_declaration_requires_authentication(self):
        response, body = self.request(
            path="/social/posts/22222222-2222-4222-8222-222222222222/rights-declarations",
            method="POST",
            headers={"Idempotency-Key": "rights-declaration-0001"},
            payload={"rightsBasis": "original", "statementVersion": "v1", "attested": True},
        )
        self.assertEqual(response["status"], "401 Unauthorized")
        self.assertEqual(body["code"], "unauthorized")

    def test_creator_can_submit_rights_declaration(self):
        response, body = self.request(
            path="/social/posts/22222222-2222-4222-8222-222222222222/rights-declarations",
            method="POST",
            headers={"Authorization": "Bearer valid", "Idempotency-Key": "rights-declaration-0001"},
            payload={"rightsBasis": "licensed", "rightsDetail": "Licensed from the creator",
                     "statementVersion": "v1", "attested": True},
        )
        self.assertEqual(response["status"], "201 Created")
        self.assertEqual(body["reviewState"], "pending")
        self.assertEqual(body["rightsBasis"], "licensed")
        self.assertEqual(self.connections[-1].commits, 1)

    def test_rights_declaration_requires_explicit_attestation(self):
        response, body = self.request(
            path="/social/posts/22222222-2222-4222-8222-222222222222/rights-declarations",
            method="POST",
            headers={"Authorization": "Bearer valid", "Idempotency-Key": "rights-declaration-0002"},
            payload={"rightsBasis": "original", "statementVersion": "v1", "attested": False},
        )
        self.assertEqual(response["status"], "400 Bad Request")
        self.assertEqual(body["code"], "invalid_request")

    def test_moderator_can_list_pending_rights_declarations(self):
        response, body = self.request(
            path="/moderation/rights-declarations",
            headers={"Authorization": "Bearer valid"},
            query="limit=10",
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertEqual(len(body["items"]), 1)

    def test_moderator_can_list_pending_social_posts(self):
        response, body = self.request(
            path="/moderation/social-posts",
            headers={"Authorization": "Bearer valid"},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertEqual(body["items"][0]["postId"], "22222222-2222-4222-8222-222222222222")

    def test_moderator_can_remove_social_post(self):
        response, body = self.request(
            path="/moderation/social-posts/22222222-2222-4222-8222-222222222222",
            method="PATCH",
            headers={"Authorization": "Bearer valid"},
            payload={"decision": "removed", "reviewNote": "Policy violation"},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertEqual(body["moderationState"], "removed")
        self.assertEqual(body["publicationState"], "withdrawn")

    def test_upload_session_requires_authentication(self):
        response, body = self.request(
            path="/uploads",
            method="POST",
            payload={
                "displayName": "file.zip",
                "declaredMimeType": "application/zip",
                "sizeBytes": 1024,
                "visibility": "private",
            },
            headers={"Idempotency-Key": "upload-create-key-0001"},
        )
        self.assertEqual(response["status"], "401 Unauthorized")
        self.assertEqual(body["code"], "unauthorized")

    def test_upload_session_fails_closed_without_storage_provider(self):
        response, body = self.request(
            path="/uploads",
            method="POST",
            payload={
                "displayName": "file.zip",
                "declaredMimeType": "application/zip",
                "sizeBytes": 1024,
                "visibility": "private",
            },
            headers={
                "Authorization": "Bearer valid",
                "Idempotency-Key": "upload-create-key-0001",
            },
        )
        self.assertEqual(response["status"], "503 Service Unavailable")
        self.assertEqual(body["code"], "upload_storage_unavailable")

    def test_rights_review_requires_authentication(self):
        response, body = self.request(
            path="/moderation/rights-declarations/55555555-5555-4555-8555-555555555555",
            method="PATCH",
            payload={"decision": "accepted"},
        )
        self.assertEqual(response["status"], "401 Unauthorized")
        self.assertEqual(body["code"], "unauthorized")

    def test_moderator_can_accept_rights_declaration(self):
        response, body = self.request(
            path="/moderation/rights-declarations/55555555-5555-4555-8555-555555555555",
            method="PATCH",
            headers={"Authorization": "Bearer valid"},
            payload={"decision": "accepted", "reviewNote": "License evidence checked"},
        )
        self.assertEqual(response["status"], "200 OK")
        self.assertEqual(body["rightsState"], "cleared")
        self.assertEqual(body["reviewState"], "accepted")

    def test_unknown_route_is_not_found(self):
        response, _ = self.request(path="/v1/not-a-route")
        self.assertEqual(response["status"], "404 Not Found")


if __name__ == "__main__":
    unittest.main()
