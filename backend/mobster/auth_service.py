"""Password fallback and opaque session primitives for Mobster.

All methods accept a DB-API connection and leave transaction ownership to the caller.
The host must enforce TLS, request rate limits, body limits and abuse controls.
"""
from __future__ import annotations

import hashlib
import json
import re
import secrets
import uuid

from argon2 import PasswordHasher
from argon2.exceptions import (
    HashingError,
    InvalidHashError,
    VerificationError,
    VerifyMismatchError,
)

_USERNAME = re.compile(r"^[a-z0-9_]{3,32}$")
_ACCESS_MINUTES = 15
_REFRESH_DAYS = 30
_TOKEN_BYTES = 48


class AuthError(Exception):
    pass


class InvalidCredentials(AuthError):
    pass


class UsernameUnavailable(AuthError):
    pass


class InvalidAuthInput(AuthError):
    pass


class RefreshReplayDetected(AuthError):
    pass


class PasswordAuthService:
    """Server-side username/password fallback and revocable opaque sessions."""

    def __init__(self, password_hasher=None):
        self.password_hasher = password_hasher or PasswordHasher(
            time_cost=3, memory_cost=65536, parallelism=4,
            hash_len=32, salt_len=16,
        )
        # A fixed dummy hash keeps unknown usernames on the expensive verify path.
        self._dummy_hash = self.password_hasher.hash(
            secrets.token_urlsafe(32)
        )

    @staticmethod
    def normalize_username(username):
        if not isinstance(username, str):
            raise InvalidAuthInput("username is invalid")
        normalized = username.strip().lower()
        if not _USERNAME.fullmatch(normalized):
            raise InvalidAuthInput("username must be 3-32 letters, digits or underscores")
        return normalized

    @staticmethod
    def validate_password(password):
        if not isinstance(password, str):
            raise InvalidAuthInput("password is invalid")
        try:
            encoded = password.encode("utf-8")
        except UnicodeEncodeError:
            raise InvalidAuthInput("password is invalid")
        if len(encoded) < 12 or len(encoded) > 1024:
            raise InvalidAuthInput("password must be 12-1024 UTF-8 bytes")
        return password

    @staticmethod
    def _digest(token):
        return hashlib.sha256(token.encode("ascii")).digest()

    @staticmethod
    def _new_token():
        return secrets.token_urlsafe(_TOKEN_BYTES)

    @staticmethod
    def _audit(cursor, account_id, session_id, event_type, outcome, metadata=None):
        cursor.execute(
            """INSERT INTO fluxhub_auth_audit_event
               (account_id, session_id, event_type, outcome, metadata)
               VALUES (%s, %s, %s, %s, %s::jsonb)""",
            (account_id, session_id, event_type, outcome, json.dumps(metadata or {})),
        )

    def _issue_session(self, cursor, account_id, device_label=None):
        session_id = uuid.uuid4()
        family_id = uuid.uuid4()
        access_token = self._new_token()
        refresh_token = self._new_token()
        cursor.execute(
            """INSERT INTO fluxhub_auth_session
               (session_id, account_id, access_token_sha256, access_expires_at, device_label)
               VALUES (%s, %s, %s, now() + (%s * interval '1 minute'), %s)""",
            (session_id, account_id, self._digest(access_token), _ACCESS_MINUTES,
             device_label[:120] if isinstance(device_label, str) else None),
        )
        cursor.execute(
            """INSERT INTO fluxhub_auth_refresh_token
               (token_sha256, session_id, family_id, expires_at)
               VALUES (%s, %s, %s, now() + (%s * interval '1 day'))""",
            (self._digest(refresh_token), session_id, family_id, _REFRESH_DAYS),
        )
        cursor.execute(
            """SELECT access_expires_at FROM fluxhub_auth_session
               WHERE session_id = %s""", (session_id,)
        )
        access_expires_at = cursor.fetchone()[0]
        cursor.execute(
            """SELECT expires_at FROM fluxhub_auth_refresh_token
               WHERE token_sha256 = %s""", (self._digest(refresh_token),)
        )
        refresh_expires_at = cursor.fetchone()[0]
        return {
            "accountId": str(account_id),
            "accessToken": access_token,
            "expiresAt": access_expires_at.isoformat(),
            "refreshToken": refresh_token,
            "refreshExpiresAt": refresh_expires_at.isoformat(),
        }, session_id

    def create_password_account(self, connection, username, password, device_label=None):
        username = self.normalize_username(username)
        password = self.validate_password(password)
        password_hash = self.password_hasher.hash(password)
        account_id = uuid.uuid4()
        try:
            with connection.cursor() as cursor:
                cursor.execute(
                    """INSERT INTO fluxhub_account
                       (account_id, username, password_hash)
                       VALUES (%s, %s, %s)""",
                    (account_id, username, password_hash),
                )
                session, session_id = self._issue_session(cursor, account_id, device_label)
                self._audit(cursor, account_id, session_id, "account_created", "success",
                            {"credential": "password"})
            return session
        except Exception as exc:
            # PostgreSQL unique violation; do not reveal whether username exists
            # through a database-specific error body.
            if getattr(exc, "sqlstate", None) == "23505" or getattr(exc, "pgcode", None) == "23505":
                raise UsernameUnavailable("username unavailable") from None
            raise


    def create_passkey_account(self, connection, username, device_label=None):
        """Create a username account with no password; registration follows in a separate ceremony."""
        username = self.normalize_username(username)
        account_id = uuid.uuid4()
        try:
            with connection.cursor() as cursor:
                cursor.execute(
                    """INSERT INTO fluxhub_account
                       (account_id, username, password_hash)
                       VALUES (%s, %s, NULL)""",
                    (account_id, username),
                )
                session, session_id = self._issue_session(cursor, account_id, device_label)
                self._audit(cursor, account_id, session_id, "account_created", "success",
                            {"credential": "passkey_pending"})
            return session
        except Exception as exc:
            if getattr(exc, "sqlstate", None) == "23505" or getattr(exc, "pgcode", None) == "23505":
                raise UsernameUnavailable("username unavailable") from None
            raise

    def create_username_session(self, connection, username, password, device_label=None):
        username = self.normalize_username(username)
        if not isinstance(password, str):
            raise InvalidCredentials("invalid username or password")
        try:
            if len(password.encode("utf-8")) > 1024:
                raise InvalidCredentials("invalid username or password")
        except UnicodeEncodeError:
            raise InvalidCredentials("invalid username or password")
        with connection.cursor() as cursor:
            cursor.execute(
                """SELECT account_id, password_hash
                   FROM fluxhub_account
                   WHERE username = %s AND account_status = 'active'""",
                (username,),
            )
            row = cursor.fetchone()
            stored_hash = row[1] if row and row[1] else self._dummy_hash
            verified = False
            try:
                verified = self.password_hasher.verify(stored_hash, password)
            except (VerifyMismatchError, VerificationError, InvalidHashError, HashingError):
                verified = False
            if not row or not row[1] or not verified:
                self._audit(cursor, row[0] if row else None, None,
                            "password_login_failed", "failure")
                raise InvalidCredentials("invalid username or password")
            account_id = row[0]
            if self.password_hasher.check_needs_rehash(stored_hash):
                cursor.execute(
                    "UPDATE fluxhub_account SET password_hash = %s, updated_at = now() WHERE account_id = %s",
                    (self.password_hasher.hash(password), account_id),
                )
            session, session_id = self._issue_session(cursor, account_id, device_label)
            self._audit(cursor, account_id, session_id,
                        "password_login_succeeded", "success")
            return session

    def rotate_refresh_token(self, connection, refresh_token):
        if not isinstance(refresh_token, str) or not 32 <= len(refresh_token) <= 2048:
            raise InvalidCredentials("invalid refresh token")
        try:
            digest = self._digest(refresh_token)
        except UnicodeEncodeError:
            raise InvalidCredentials("invalid refresh token")
        with connection.cursor() as cursor:
            cursor.execute(
                """SELECT r.session_id, r.family_id, r.expires_at, r.consumed_at,
                          r.revoked_at, s.account_id, s.revoked_at
                   FROM fluxhub_auth_refresh_token r
                   JOIN fluxhub_auth_session s ON s.session_id = r.session_id
                   WHERE r.token_sha256 = %s
                   FOR UPDATE OF r, s""",
                (digest,),
            )
            row = cursor.fetchone()
            if not row:
                raise InvalidCredentials("invalid refresh token")
            session_id, family_id, expires_at, consumed_at, token_revoked, account_id, session_revoked = row
            if consumed_at is not None:
                cursor.execute(
                    """UPDATE fluxhub_auth_refresh_token
                       SET revoked_at = COALESCE(revoked_at, now())
                       WHERE family_id = %s""", (family_id,)
                )
                cursor.execute(
                    """UPDATE fluxhub_auth_session s SET revoked_at = COALESCE(s.revoked_at, now())
                       FROM fluxhub_auth_refresh_token r
                       WHERE r.family_id = %s AND r.session_id = s.session_id""",
                    (family_id,),
                )
                self._audit(cursor, account_id, session_id,
                            "refresh_reuse_detected", "blocked")
                raise RefreshReplayDetected("refresh token reuse detected")
            if token_revoked is not None or session_revoked is not None:
                raise InvalidCredentials("invalid refresh token")
            cursor.execute(
                "SELECT (%s > now())", (expires_at,)
            )
            if not cursor.fetchone()[0]:
                raise InvalidCredentials("invalid refresh token")
            cursor.execute(
                """UPDATE fluxhub_auth_refresh_token SET consumed_at = now()
                   WHERE token_sha256 = %s AND consumed_at IS NULL AND revoked_at IS NULL""",
                (digest,),
            )
            if getattr(cursor, "rowcount", 1) != 1:
                raise RefreshReplayDetected("refresh token reuse detected")
            access_token = self._new_token()
            next_refresh = self._new_token()
            cursor.execute(
                """UPDATE fluxhub_auth_session
                   SET access_token_sha256 = %s,
                       access_expires_at = now() + (%s * interval '1 minute'),
                       last_used_at = now()
                   WHERE session_id = %s AND revoked_at IS NULL""",
                (self._digest(access_token), _ACCESS_MINUTES, session_id),
            )
            cursor.execute(
                """INSERT INTO fluxhub_auth_refresh_token
                   (token_sha256, session_id, family_id, expires_at)
                   VALUES (%s, %s, %s, now() + (%s * interval '1 day'))""",
                (self._digest(next_refresh), session_id, family_id, _REFRESH_DAYS),
            )
            cursor.execute(
                """SELECT access_expires_at FROM fluxhub_auth_session
                   WHERE session_id = %s""", (session_id,)
            )
            access_expiry = cursor.fetchone()[0]
            cursor.execute(
                """SELECT expires_at FROM fluxhub_auth_refresh_token
                   WHERE token_sha256 = %s""", (self._digest(next_refresh),)
            )
            refresh_expiry = cursor.fetchone()[0]
            self._audit(cursor, account_id, session_id, "session_refreshed", "success")
            return {
                "accountId": str(account_id),
                "accessToken": access_token,
                "expiresAt": access_expiry.isoformat(),
                "refreshToken": next_refresh,
                "refreshExpiresAt": refresh_expiry.isoformat(),
            }

    @staticmethod
    def authenticate_access_token(connection, access_token):
        if not isinstance(access_token, str) or not 32 <= len(access_token) <= 2048:
            return None
        try:
            digest = hashlib.sha256(access_token.encode("ascii")).digest()
        except UnicodeEncodeError:
            return None
        with connection.cursor() as cursor:
            cursor.execute(
                """SELECT s.account_id
                   FROM fluxhub_auth_session s
                   JOIN fluxhub_account a ON a.account_id = s.account_id
                   WHERE s.access_token_sha256 = %s
                     AND s.revoked_at IS NULL
                     AND s.access_expires_at > now()
                     AND a.account_status = 'active'""",
                (digest,),
            )
            row = cursor.fetchone()
            if not row:
                return None
            cursor.execute(
                "UPDATE fluxhub_auth_session SET last_used_at = now() WHERE access_token_sha256 = %s",
                (digest,),
            )
            return str(row[0])

    @staticmethod
    def revoke_session(connection, access_token):
        if not isinstance(access_token, str) or not 32 <= len(access_token) <= 2048:
            return False
        try:
            raw_token = access_token.encode("ascii")
        except UnicodeEncodeError:
            return False
        digest = hashlib.sha256(raw_token).digest()
        with connection.cursor() as cursor:
            cursor.execute(
                """UPDATE fluxhub_auth_session SET revoked_at = now()
                   WHERE access_token_sha256 = %s AND revoked_at IS NULL
                   RETURNING session_id, account_id""", (digest,)
            )
            row = cursor.fetchone()
            if not row:
                return False
            session_id, account_id = row
            cursor.execute(
                """UPDATE fluxhub_auth_refresh_token SET revoked_at = now()
                   WHERE session_id = %s AND revoked_at IS NULL""", (session_id,)
            )
            cursor.execute(
                "INSERT INTO fluxhub_auth_audit_event (account_id, session_id, event_type, outcome) VALUES (%s, %s, 'session_revoked', 'success')",
                (account_id, session_id),
            )
            return True


def build_bearer_verifier(connection_factory, service=None):
    """Create the callback expected by FeedHttpApi; each check uses its own DB connection."""
    auth_service = service or PasswordAuthService()

    def verify(token):
        connection = connection_factory()
        try:
            account_id = auth_service.authenticate_access_token(connection, token)
            connection.commit()
            return account_id
        except Exception:
            connection.rollback()
            raise
        finally:
            connection.close()

    return verify
