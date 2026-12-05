"""Firebase ID-token verification and stable Mobster account mapping."""
from __future__ import annotations

import hashlib
import uuid

from google.auth.transport.requests import Request
from google.oauth2 import id_token

_FIREBASE_CERTS_URL = (
    "https://www.googleapis.com/robot/v1/metadata/x509/"
    "securetoken@system.gserviceaccount.com"
)


class FirebaseTokenError(ValueError):
    """Raised when a Firebase identity token or account mapping is invalid."""


def firebase_account_identity(firebase_uid: str) -> tuple[uuid.UUID, str]:
    if not isinstance(firebase_uid, str) or not 1 <= len(firebase_uid) <= 128:
        raise FirebaseTokenError("Firebase account identity is invalid")
    account_id = uuid.uuid5(uuid.NAMESPACE_URL, "mobster:firebase:" + firebase_uid)
    username = "m_" + hashlib.sha256(firebase_uid.encode("utf-8")).hexdigest()[:24]
    return account_id, username


class FirebaseIdentityVerifier:
    def __init__(self, project_id: str, request=None):
        project_id = str(project_id or "").strip()
        if not project_id or len(project_id) > 128:
            raise ValueError("FIREBASE_PROJECT_ID is required")
        self.project_id = project_id
        self.issuer = "https://securetoken.google.com/" + project_id
        self.request = request or Request()

    def verify(self, token: str) -> tuple[str, str | None]:
        if not isinstance(token, str) or not 20 <= len(token) <= 8192:
            raise FirebaseTokenError("Firebase ID token is invalid")
        try:
            claims = id_token.verify_token(
                token, self.request, audience=self.project_id,
                certs_url=_FIREBASE_CERTS_URL,
            )
        except Exception as exc:
            raise FirebaseTokenError("Firebase ID token is invalid or expired") from exc
        if claims.get("iss") != self.issuer or claims.get("aud") != self.project_id:
            raise FirebaseTokenError("Firebase ID token issuer or audience is invalid")
        firebase_claims = claims.get("firebase")
        if not isinstance(firebase_claims, dict):
            raise FirebaseTokenError("Firebase ID token is missing provider claims")
        if firebase_claims.get("sign_in_provider") == "anonymous":
            raise FirebaseTokenError("Anonymous Firebase sessions are not accepted")
        firebase_uid = claims.get("sub")
        if not isinstance(firebase_uid, str) or not 1 <= len(firebase_uid) <= 128:
            raise FirebaseTokenError("Firebase ID token subject is invalid")
        display_name = claims.get("name")
        if not isinstance(display_name, str):
            display_name = None
        return firebase_uid, display_name


def resolve_mobster_account_id(connection, firebase_uid: str, display_name: str | None = None) -> str:
    """Map only a verified Firebase UID; never auto-link legacy accounts by username."""
    if connection is None:
        raise ValueError("database connection is required")
    account_id, username = firebase_account_identity(firebase_uid)
    safe_name = display_name.strip()[:80] if isinstance(display_name, str) else ""
    if not safe_name:
        safe_name = "Mobster member"

    with connection.cursor() as cur:
        cur.execute(
            "SELECT pg_advisory_xact_lock(hashtextextended(%s, 0))",
            ("mobster-firebase-uid:" + firebase_uid,),
        )
        cur.execute(
            "SELECT account_id FROM mobster_firebase_identity WHERE firebase_uid = %s",
            (firebase_uid,),
        )
        row = cur.fetchone()
        if row:
            resolved_id = row[0]
        else:
            cur.execute(
                """INSERT INTO fluxhub_account
                   (account_id, username, display_name, bio)
                   VALUES (%s, %s, %s, '')
                   ON CONFLICT (account_id) DO NOTHING""",
                (account_id, username, safe_name),
            )
            cur.execute(
                """INSERT INTO mobster_firebase_identity (firebase_uid, account_id)
                   VALUES (%s, %s)
                   ON CONFLICT (firebase_uid) DO NOTHING""",
                (firebase_uid, account_id),
            )
            cur.execute(
                "SELECT account_id FROM mobster_firebase_identity WHERE firebase_uid = %s",
                (firebase_uid,),
            )
            row = cur.fetchone()
            if not row:
                raise FirebaseTokenError("Mobster account mapping could not be created")
            resolved_id = row[0]

        cur.execute(
            "SELECT account_status FROM fluxhub_account WHERE account_id = %s",
            (resolved_id,),
        )
        status_row = cur.fetchone()
        if not status_row or status_row[0] != "active":
            raise FirebaseTokenError("Mobster account is not active")
        # The Firebase display name is only a creation-time default. Do not
        # overwrite a Mobster profile name on every authenticated request.
        cur.execute(
            "UPDATE mobster_firebase_identity SET last_seen_at = now() WHERE firebase_uid = %s",
            (firebase_uid,),
        )
    return str(resolved_id)
