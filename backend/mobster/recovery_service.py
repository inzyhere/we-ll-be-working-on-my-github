"""Single-use optional recovery-email verification for Mobster accounts.

The host supplies an HTTPS verification URL and a mail-delivery adapter. Raw
verification tokens are returned only to that adapter and are never persisted.
"""
from __future__ import annotations

import hashlib
import json
import re
import secrets
import uuid
from urllib.parse import urlencode, urlsplit

from .auth_service import InvalidCredentials


class InvalidRecoveryToken(InvalidCredentials):
    pass


class RecoveryDeliveryUnavailable(Exception):
    pass


class RecoveryEmailService:
    TOKEN_TTL_MINUTES = 20

    def __init__(self, *, verification_base_url, email_sender):
        if not isinstance(verification_base_url, str) or len(verification_base_url) > 512:
            raise ValueError("a verified HTTPS recovery URL is required")
        parsed = urlsplit(verification_base_url)
        if (
            parsed.scheme != "https" or not parsed.hostname
            or parsed.username or parsed.password or parsed.query or parsed.fragment
        ):
            raise ValueError("recovery verification URL must be an HTTPS URL without query or fragment")
        if email_sender is None or not callable(getattr(email_sender, "send_recovery_link", None)):
            raise ValueError("an email_sender with send_recovery_link(email, url) is required")
        self.verification_base_url = verification_base_url
        self.email_sender = email_sender

    @staticmethod
    def normalize_email(value):
        if not isinstance(value, str):
            raise ValueError("email is invalid")
        email = value.strip()
        pattern = re.compile(
            r"^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]{1,64}@"
            r"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
            r"(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$"
        )
        if len(email) > 254 or not pattern.fullmatch(email):
            raise ValueError("email is invalid")
        local, domain = email.rsplit("@", 1)
        if local.startswith(".") or local.endswith(".") or ".." in local:
            raise ValueError("email is invalid")
        return local + "@" + domain.lower()

    @staticmethod
    def _digest(token):
        return hashlib.sha256(token.encode("ascii")).digest()

    @staticmethod
    def _require_recent_session(cursor, account_id, access_token):
        if not isinstance(access_token, str) or not 32 <= len(access_token) <= 2048:
            raise InvalidCredentials("recent authentication is required")
        try:
            digest = hashlib.sha256(access_token.encode("ascii")).digest()
        except UnicodeEncodeError:
            raise InvalidCredentials("recent authentication is required")
        cursor.execute(
            """SELECT 1 FROM fluxhub_auth_session
               WHERE account_id = %s AND access_token_sha256 = %s
                 AND revoked_at IS NULL AND access_expires_at > now()
                 AND created_at > now() - interval '10 minutes'""",
            (account_id, digest),
        )
        if not cursor.fetchone():
            raise InvalidCredentials("recent authentication is required")

    def prepare_verification(self, connection, account_id, access_token, email):
        normalized = self.normalize_email(email)
        token = secrets.token_urlsafe(32)
        with connection.cursor() as cursor:
            self._require_recent_session(cursor, account_id, access_token)
            cursor.execute(
                """SELECT account_id FROM fluxhub_account
                   WHERE account_id = %s AND account_status = 'active'
                   FOR UPDATE""",
                (account_id,),
            )
            if not cursor.fetchone():
                raise InvalidCredentials("authenticated account is unavailable")
            cursor.execute(
                """UPDATE fluxhub_recovery_link SET consumed_at = now()
                   WHERE account_id = %s AND purpose = 'verify_recovery_email'
                     AND consumed_at IS NULL""",
                (account_id,),
            )
            cursor.execute(
                """INSERT INTO fluxhub_recovery_link
                   (recovery_id, account_id, token_sha256, purpose, target_email, expires_at)
                   VALUES (%s, %s, %s, 'verify_recovery_email', %s,
                           now() + (%s * interval '1 minute'))""",
                (uuid.uuid4(), account_id, self._digest(token), normalized, self.TOKEN_TTL_MINUTES),
            )
            cursor.execute(
                """INSERT INTO fluxhub_auth_audit_event
                   (account_id, event_type, outcome, metadata)
                   VALUES (%s, 'recovery_email_requested', 'success', %s::jsonb)""",
                (account_id, json.dumps({"emailDomain": normalized.rsplit("@", 1)[1]})),
            )
        # Put the bearer-like token in the fragment: browsers do not send URL
        # fragments in HTTP requests, avoiding routine proxy access-log leakage.
        verification_url = self.verification_base_url + "#" + urlencode({"token": token})
        return {"email": normalized, "verificationUrl": verification_url}

    def deliver_verification(self, prepared):
        try:
            self.email_sender.send_recovery_link(
                prepared["email"], prepared["verificationUrl"]
            )
        except Exception as exc:
            raise RecoveryDeliveryUnavailable("recovery email could not be delivered") from exc

    def consume_verification(self, connection, token):
        if not isinstance(token, str) or not 32 <= len(token) <= 2048:
            raise InvalidRecoveryToken("invalid or expired recovery link")
        try:
            digest = self._digest(token)
        except UnicodeEncodeError:
            raise InvalidRecoveryToken("invalid or expired recovery link")
        with connection.cursor() as cursor:
            cursor.execute(
                """SELECT recovery_id, account_id, target_email
                   FROM fluxhub_recovery_link
                   WHERE token_sha256 = %s AND purpose = 'verify_recovery_email'
                     AND consumed_at IS NULL AND expires_at > now()
                   FOR UPDATE""",
                (digest,),
            )
            row = cursor.fetchone()
            if not row:
                raise InvalidRecoveryToken("invalid or expired recovery link")
            recovery_id, account_id, target_email = row
            cursor.execute(
                """UPDATE fluxhub_recovery_link SET consumed_at = now()
                   WHERE recovery_id = %s AND consumed_at IS NULL""",
                (recovery_id,),
            )
            cursor.execute(
                """UPDATE fluxhub_account
                   SET recovery_email = %s, recovery_email_verified_at = now(), updated_at = now()
                   WHERE account_id = %s AND account_status = 'active'""",
                (target_email, account_id),
            )
            if getattr(cursor, "rowcount", 1) != 1:
                raise InvalidRecoveryToken("invalid or expired recovery link")
            cursor.execute(
                """UPDATE fluxhub_recovery_link SET consumed_at = now()
                   WHERE account_id = %s AND purpose = 'verify_recovery_email'
                     AND recovery_id <> %s AND consumed_at IS NULL""",
                (account_id, recovery_id),
            )
            cursor.execute(
                """INSERT INTO fluxhub_auth_audit_event
                   (account_id, event_type, outcome)
                   VALUES (%s, 'recovery_email_verified', 'success')""",
                (account_id,),
            )
            return {"verified": True}
