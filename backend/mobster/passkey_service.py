"""WebAuthn passkey ceremonies for Mobster.

The relying-party ID and allowed origins are deployment configuration. They are
never derived from request Host/Origin headers. Challenges are short-lived,
purpose-bound and consumed before response verification.
"""
from __future__ import annotations

import base64
import hashlib
import json
import re
import uuid
from urllib.parse import urlsplit

from .auth_service import InvalidCredentials, PasswordAuthService


class InvalidPasskey(InvalidCredentials):
    pass


class PasskeyConflict(Exception):
    pass


class PasskeyAuthService:
    CHALLENGE_TTL_SECONDS = 300

    def __init__(self, *, rp_id, rp_name, expected_origins):
        if not isinstance(rp_id, str):
            raise ValueError("a canonical WebAuthn RP ID is required")
        rp_id = rp_id.lower().rstrip(".")
        domain_pattern = r"(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)(?:\.(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?))+"
        if not re.fullmatch(domain_pattern, rp_id):
            raise ValueError("RP ID must be a canonical DNS domain, without scheme or path")
        if not isinstance(rp_name, str) or not rp_name.strip():
            raise ValueError("a WebAuthn RP name is required")
        if isinstance(expected_origins, str):
            raise ValueError("expected_origins must be an explicit collection, not a string")
        origins = tuple(sorted({
            value.rstrip("/") if isinstance(value, str) and value.startswith("https://") else value
            for value in (expected_origins or ())
        }))
        def trusted_origin(value):
            if not isinstance(value, str) or len(value) > 255:
                return False
            if value.startswith("https://"):
                parsed = urlsplit(value)
                host = (parsed.hostname or "").lower().rstrip(".")
                return (
                    bool(host) and (host == rp_id or host.endswith("." + rp_id))
                    and not parsed.username and not parsed.password
                    and parsed.path in ("", "/") and not parsed.query and not parsed.fragment
                )
            if value.startswith("android:apk-key-hash:"):
                return bool(re.fullmatch(r"android:apk-key-hash:[A-Za-z0-9_-]{43}", value))
            return False
        if not origins or any(not trusted_origin(x) for x in origins):
            raise ValueError("configure trusted HTTPS web origins and/or verified Android APK-key-hash origins")
        if len(json.dumps(origins)) > 512:
            raise ValueError("configured WebAuthn origins exceed the challenge schema limit")
        self.rp_id = rp_id
        self.rp_name = rp_name.strip()
        self.expected_origins = origins

    @staticmethod
    def _load_webauthn():
        try:
            from webauthn import (
                generate_registration_options, generate_authentication_options,
                verify_registration_response, verify_authentication_response,
                options_to_json, base64url_to_bytes,
            )
            from webauthn.helpers.structs import (
                AuthenticatorSelectionCriteria, ResidentKeyRequirement,
                UserVerificationRequirement, PublicKeyCredentialDescriptor,
            )
        except ImportError as exc:
            raise RuntimeError("install backend/auth-requirements.txt to enable passkeys") from exc
        return {
            "generate_registration_options": generate_registration_options,
            "generate_authentication_options": generate_authentication_options,
            "verify_registration_response": verify_registration_response,
            "verify_authentication_response": verify_authentication_response,
            "options_to_json": options_to_json,
            "base64url_to_bytes": base64url_to_bytes,
            "AuthenticatorSelectionCriteria": AuthenticatorSelectionCriteria,
            "ResidentKeyRequirement": ResidentKeyRequirement,
            "UserVerificationRequirement": UserVerificationRequirement,
            "PublicKeyCredentialDescriptor": PublicKeyCredentialDescriptor,
        }

    @staticmethod
    def _audit(cursor, account_id, event_type, outcome, metadata=None):
        cursor.execute(
            """INSERT INTO fluxhub_auth_audit_event
               (account_id, event_type, outcome, metadata)
               VALUES (%s, %s, %s, %s::jsonb)""",
            (account_id, event_type, outcome, json.dumps(metadata or {})),
        )

    @staticmethod
    def _credential_transports(credential):
        values = credential.get("response", {}).get("transports", [])
        if not isinstance(values, list):
            return []
        allowed = {"usb", "nfc", "ble", "internal", "hybrid"}
        return sorted({v for v in values if isinstance(v, str) and v in allowed})

    def _save_challenge(self, cursor, *, challenge, purpose, account_id, username):
        challenge_id = uuid.uuid4()
        cursor.execute(
            """INSERT INTO fluxhub_passkey_challenge
               (challenge_id, challenge, purpose, account_id, username_hint,
                relying_party_id, expected_origin, expires_at)
               VALUES (%s, %s, %s, %s, %s, %s, %s,
                       now() + (%s * interval '1 second'))""",
            (challenge_id, challenge, purpose, account_id, username,
             self.rp_id, json.dumps(self.expected_origins), self.CHALLENGE_TTL_SECONDS),
        )
        return str(challenge_id)

    @staticmethod
    def _require_recent_session(cursor, account_id, access_token):
        if not isinstance(access_token, str):
            raise InvalidCredentials("recent authentication is required")
        try:
            digest = hashlib.sha256(access_token.encode("ascii")).digest()
        except UnicodeEncodeError:
            raise InvalidCredentials("recent authentication is required")
        cursor.execute(
            """SELECT 1 FROM fluxhub_auth_session
               JOIN fluxhub_account a ON a.account_id = fluxhub_auth_session.account_id
               WHERE fluxhub_auth_session.account_id = %s
                 AND fluxhub_auth_session.access_token_sha256 = %s
                 AND fluxhub_auth_session.revoked_at IS NULL
                 AND fluxhub_auth_session.access_expires_at > now()
                 AND (
                     fluxhub_auth_session.created_at > now() - interval '10 minutes'
                     OR (
                         a.password_hash IS NULL
                         AND fluxhub_auth_session.created_at > now() - interval '24 hours'
                         AND NOT EXISTS (
                             SELECT 1 FROM fluxhub_passkey_credential c
                             WHERE c.account_id = a.account_id AND c.revoked_at IS NULL
                         )
                     )
                 )""",
            (account_id, digest),
        )
        if not cursor.fetchone():
            raise InvalidCredentials("recent authentication is required")

    def begin_registration(self, connection, account_id, access_token):
        w = self._load_webauthn()
        with connection.cursor() as cursor:
            self._require_recent_session(cursor, account_id, access_token)
            cursor.execute(
                "SELECT username FROM fluxhub_account WHERE account_id = %s AND account_status = 'active'",
                (account_id,),
            )
            account = cursor.fetchone()
            if not account:
                raise InvalidCredentials("authenticated account is unavailable")
            username = account[0]
            cursor.execute(
                """SELECT credential_id FROM fluxhub_passkey_credential
                   WHERE account_id = %s AND revoked_at IS NULL""", (account_id,)
            )
            excluded = [w["PublicKeyCredentialDescriptor"](id=row[0]) for row in cursor.fetchall()]
            options = w["generate_registration_options"](
                rp_id=self.rp_id, rp_name=self.rp_name, user_name=username,
                user_display_name=username, user_id=uuid.UUID(str(account_id)).bytes,
                authenticator_selection=w["AuthenticatorSelectionCriteria"](
                    resident_key=w["ResidentKeyRequirement"].REQUIRED,
                    user_verification=w["UserVerificationRequirement"].REQUIRED,
                ),
                exclude_credentials=excluded,
            )
            challenge_id = self._save_challenge(
                cursor, challenge=options.challenge, purpose="registration",
                account_id=account_id, username=username,
            )
            return {"challengeId": challenge_id, "publicKey": json.loads(w["options_to_json"](options))}

    def complete_registration(self, connection, account_id, access_token, challenge_id, credential, display_name=None):
        w = self._load_webauthn()
        try:
            challenge_uuid = uuid.UUID(str(challenge_id))
        except (ValueError, TypeError, AttributeError):
            raise InvalidPasskey("invalid passkey ceremony")
        if not isinstance(credential, dict):
            raise InvalidPasskey("invalid passkey response")
        with connection.cursor() as cursor:
            self._require_recent_session(cursor, account_id, access_token)
            cursor.execute(
                """SELECT challenge, relying_party_id, expected_origin
                   FROM fluxhub_passkey_challenge
                   WHERE challenge_id = %s AND purpose = 'registration'
                     AND account_id = %s AND consumed_at IS NULL
                     AND expires_at > now()
                   FOR UPDATE""", (challenge_uuid, account_id)
            )
            row = cursor.fetchone()
            if not row:
                raise InvalidPasskey("invalid or expired passkey ceremony")
            cursor.execute(
                "UPDATE fluxhub_passkey_challenge SET consumed_at = now() WHERE challenge_id = %s",
                (challenge_uuid,),
            )
            challenge, rp_id, expected_origin = row
            try:
                verified = w["verify_registration_response"](
                    credential=credential, expected_challenge=bytes(challenge),
                    expected_origin=json.loads(expected_origin),
                    expected_rp_id=rp_id, require_user_verification=True,
                )
            except Exception as exc:
                self._audit(cursor, account_id, "passkey_registered", "failure")
                raise InvalidPasskey("passkey registration could not be verified") from exc
            try:
                cursor.execute(
                    """INSERT INTO fluxhub_passkey_credential
                       (credential_id, account_id, public_key_cose, sign_count, transports, display_name)
                       VALUES (%s, %s, %s, %s, %s, %s)""",
                    (verified.credential_id, account_id, verified.credential_public_key,
                     verified.sign_count, self._credential_transports(credential),
                     display_name[:80] if isinstance(display_name, str) else None),
                )
            except Exception as exc:
                if getattr(exc, "sqlstate", None) == "23505" or getattr(exc, "pgcode", None) == "23505":
                    self._audit(cursor, account_id, "passkey_registered", "failure")
                    raise InvalidPasskey("passkey is already registered") from None
                raise
            self._audit(cursor, account_id, "passkey_registered", "success",
                        {"deviceType": str(verified.credential_device_type),
                         "backedUp": bool(verified.credential_backed_up)})
            return {"registered": True}

    def begin_authentication(self, connection, username):
        w = self._load_webauthn()
        username = PasswordAuthService.normalize_username(username)
        with connection.cursor() as cursor:
            cursor.execute(
                """SELECT a.account_id, c.credential_id, c.transports
                   FROM fluxhub_account a
                   LEFT JOIN fluxhub_passkey_credential c
                     ON c.account_id = a.account_id AND c.revoked_at IS NULL
                   WHERE a.username = %s AND a.account_status = 'active'
                   ORDER BY c.created_at""", (username,)
            )
            rows = cursor.fetchall()
            account_id = rows[0][0] if rows else None
            descriptors = [
                w["PublicKeyCredentialDescriptor"](id=row[1])
                for row in rows if row[1] is not None
            ]
            options = w["generate_authentication_options"](
                rp_id=self.rp_id, allow_credentials=descriptors,
                user_verification=w["UserVerificationRequirement"].REQUIRED,
            )
            challenge_id = self._save_challenge(
                cursor, challenge=options.challenge, purpose="authentication",
                account_id=account_id, username=username,
            )
            return {"challengeId": challenge_id, "publicKey": json.loads(w["options_to_json"](options))}

    def complete_authentication(self, connection, challenge_id, credential, device_label=None):
        w = self._load_webauthn()
        try:
            challenge_uuid = uuid.UUID(str(challenge_id))
            if not isinstance(credential, dict) or not isinstance(credential.get("id"), str):
                raise ValueError()
            credential_id = w["base64url_to_bytes"](credential["id"])
        except Exception:
            raise InvalidPasskey("invalid passkey ceremony")
        with connection.cursor() as cursor:
            cursor.execute(
                """SELECT challenge, account_id, username_hint, relying_party_id, expected_origin
                   FROM fluxhub_passkey_challenge
                   WHERE challenge_id = %s AND purpose = 'authentication'
                     AND consumed_at IS NULL AND expires_at > now()
                   FOR UPDATE""", (challenge_uuid,)
            )
            challenge_row = cursor.fetchone()
            if not challenge_row:
                raise InvalidPasskey("invalid or expired passkey ceremony")
            challenge, account_id, username, rp_id, expected_origin = challenge_row
            cursor.execute(
                "UPDATE fluxhub_passkey_challenge SET consumed_at = now() WHERE challenge_id = %s",
                (challenge_uuid,),
            )
            cursor.execute(
                """SELECT c.account_id, c.public_key_cose, c.sign_count
                   FROM fluxhub_passkey_credential c
                   JOIN fluxhub_account a ON a.account_id = c.account_id
                   WHERE c.credential_id = %s AND c.revoked_at IS NULL
                     AND a.account_status = 'active'
                   FOR UPDATE OF c""", (credential_id,)
            )
            row = cursor.fetchone()
            if not row or account_id is None or str(row[0]) != str(account_id):
                self._audit(cursor, account_id, "passkey_login_failed", "failure")
                raise InvalidPasskey("invalid username or passkey")
            response_data = credential.get("response")
            if not isinstance(response_data, dict):
                self._audit(cursor, account_id, "passkey_login_failed", "failure")
                raise InvalidPasskey("invalid username or passkey")
            user_handle = response_data.get("userHandle")
            if user_handle is not None:
                try:
                    supplied_handle = w["base64url_to_bytes"](user_handle)
                except Exception:
                    supplied_handle = None
                if supplied_handle != uuid.UUID(str(account_id)).bytes:
                    self._audit(cursor, account_id, "passkey_login_failed", "failure")
                    raise InvalidPasskey("invalid username or passkey")
            try:
                verified = w["verify_authentication_response"](
                    credential=credential, expected_challenge=bytes(challenge),
                    expected_origin=json.loads(expected_origin), expected_rp_id=rp_id,
                    credential_public_key=bytes(row[1]),
                    credential_current_sign_count=row[2], require_user_verification=True,
                )
            except Exception as exc:
                self._audit(cursor, account_id, "passkey_login_failed", "failure")
                raise InvalidPasskey("invalid username or passkey") from exc
            cursor.execute(
                """UPDATE fluxhub_passkey_credential
                   SET sign_count = %s, last_used_at = now()
                   WHERE credential_id = %s AND revoked_at IS NULL""",
                (verified.new_sign_count, credential_id),
            )
            auth = object.__new__(PasswordAuthService)
            session, session_id = auth._issue_session(cursor, account_id, device_label)
            self._audit(cursor, account_id, "passkey_login_succeeded", "success",
                        {"sessionId": str(session_id)})
            return session


    @staticmethod
    def _credential_id_text(value):
        return base64.urlsafe_b64encode(bytes(value)).decode("ascii").rstrip("=")

    def list_credentials(self, connection, account_id):
        with connection.cursor() as cursor:
            cursor.execute(
                """SELECT password_hash IS NOT NULL, recovery_email, recovery_email_verified_at
                   FROM fluxhub_account WHERE account_id = %s AND account_status = 'active'""",
                (account_id,),
            )
            account = cursor.fetchone()
            if not account:
                raise InvalidCredentials("authenticated account is unavailable")
            cursor.execute(
                """SELECT credential_id, display_name, transports, created_at, last_used_at
                   FROM fluxhub_passkey_credential
                   WHERE account_id = %s AND revoked_at IS NULL
                   ORDER BY created_at""",
                (account_id,),
            )
            passkeys = []
            for row in cursor.fetchall():
                passkeys.append({
                    "credentialId": self._credential_id_text(row[0]),
                    "displayName": row[1],
                    "transports": list(row[2] or []),
                    "createdAt": row[3].isoformat(),
                    "lastUsedAt": row[4].isoformat() if row[4] else None,
                })
            return {
                "passwordEnabled": bool(account[0]),
                "recoveryEmail": account[1],
                "recoveryEmailVerified": account[2] is not None,
                "passkeys": passkeys,
            }

    def revoke_credential(self, connection, account_id, access_token, credential_id):
        if not isinstance(credential_id, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,1400}", credential_id):
            raise InvalidPasskey("invalid passkey identifier")
        try:
            raw_id = base64.urlsafe_b64decode(
                credential_id + "=" * (-len(credential_id) % 4)
            )
        except Exception as exc:
            raise InvalidPasskey("invalid passkey identifier") from exc
        if (
            not raw_id or len(raw_id) > 1024
            or self._credential_id_text(raw_id) != credential_id
        ):
            raise InvalidPasskey("invalid passkey identifier")
        with connection.cursor() as cursor:
            self._require_recent_session(cursor, account_id, access_token)
            cursor.execute(
                """SELECT password_hash IS NOT NULL
                   FROM fluxhub_account
                   WHERE account_id = %s AND account_status = 'active'
                   FOR UPDATE""",
                (account_id,),
            )
            account = cursor.fetchone()
            if not account:
                raise InvalidCredentials("authenticated account is unavailable")
            cursor.execute(
                """SELECT credential_id FROM fluxhub_passkey_credential
                   WHERE credential_id = %s AND account_id = %s
                     AND revoked_at IS NULL FOR UPDATE""",
                (raw_id, account_id),
            )
            credential = cursor.fetchone()
            if not credential:
                raise InvalidPasskey("passkey not found")
            cursor.execute(
                """SELECT count(*) FROM fluxhub_passkey_credential
                   WHERE account_id = %s AND revoked_at IS NULL""",
                (account_id,),
            )
            active_count = cursor.fetchone()[0]
            if not account[0] and active_count <= 1:
                raise PasskeyConflict("add another sign-in method before removing the last passkey")
            cursor.execute(
                """UPDATE fluxhub_passkey_credential SET revoked_at = now()
                   WHERE credential_id = %s AND account_id = %s AND revoked_at IS NULL""",
                (raw_id, account_id),
            )
            self._audit(
                cursor, account_id, "credential_changed", "success",
                {"action": "passkey_revoked"},
            )
            return {"revoked": True}
