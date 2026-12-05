"""Source-level tests for generic catalogue asset lifecycle gates."""
import unittest
from datetime import datetime, timezone

from backend.mobster.feed_repository import (
    IdempotencyConflict, PostgresFeedRepository, ModeratorAccessDenied,
)


CREATOR = "11111111-1111-4111-8111-111111111111"
ASSET = "22222222-2222-4222-8222-222222222222"
REVIEWER = "33333333-3333-4333-8333-333333333333"
DECLARATION = "44444444-4444-4444-8444-444444444444"
NOW = datetime(2026, 12, 3, tzinfo=timezone.utc)


class Cursor:
    def __init__(self, db):
        self.db = db
        self.rowcount = 1
        self.one = None
        self.all = []

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def execute(self, sql, params=None):
        self.db.calls.append((sql, params))
        if "FROM content_asset_rights_declaration" in sql and "WHERE creator_account_id" in sql:
            self.one = self.db.prior_declaration
        elif "SELECT rights_state FROM content_item" in sql:
            self.one = self.db.asset_rights
        elif "COALESCE(MAX(declaration_version)" in sql:
            self.one = (1,)
        elif "INSERT INTO content_asset_rights_declaration" in sql:
            self.one = (NOW,)
        elif "FROM content_asset_publication" in sql:
            self.one = self.db.prior_publication
        elif "SELECT publication_state,visibility,rights_state,moderation_state" in sql:
            self.one = self.db.asset_publication
        elif "RETURNING published_at" in sql:
            self.one = (NOW,)
        elif "FROM fluxhub_moderator" in sql:
            self.one = (1,) if self.db.moderator else None
        elif "FROM content_item WHERE content_id=%s AND source_type='catalogue_asset'" in sql:
            self.one = self.db.moderation_asset
        elif "RETURNING reviewed_at" in sql:
            self.one = (NOW,)
        else:
            self.one = None
            self.all = []

    def fetchone(self):
        return self.one

    def fetchall(self):
        return self.all


class Connection:
    def __init__(self):
        self.calls = []
        self.prior_declaration = None
        self.asset_rights = ("pending",)
        self.prior_publication = None
        self.asset_publication = ("draft", "public", "cleared", "approved",
                                  "clean", "available", None, "image", "file", None)
        self.moderator = True
        self.moderation_asset = (CREATOR, "pending", "clean")

    def cursor(self):
        return Cursor(self)


class AssetLifecycleTests(unittest.TestCase):
    def setUp(self):
        self.db = Connection()
        self.repo = PostgresFeedRepository(self.db, b"x" * 32)

    def test_creator_attestation_is_pending_and_does_not_clear_rights(self):
        result = self.repo.submit_asset_rights_declaration(
            CREATOR, ASSET, idempotency_key="rights-key-0000001",
            rights_basis="licensed", rights_detail="License reference",
            statement_version="v1", attested=True,
        )
        self.assertEqual(result["reviewState"], "pending")
        self.assertTrue(any("INSERT INTO content_asset_rights_declaration" in q for q, _ in self.db.calls))
        self.assertFalse(any("UPDATE content_item SET rights_state='cleared'" in q for q, _ in self.db.calls))

    def test_unknown_rights_basis_is_rejected(self):
        with self.assertRaises(ValueError):
            self.repo.submit_asset_rights_declaration(
                CREATOR, ASSET, idempotency_key="rights-key-0000002",
                rights_basis="guaranteed", attested=True,
            )

    def test_publication_requires_all_four_gates(self):
        self.db.asset_publication = ("draft", "public", "pending", "approved",
                                     "clean", "available", None, "image", "file", None)
        with self.assertRaisesRegex(ValueError, "rights"):
            self.repo.publish_catalogue_asset(CREATOR, ASSET, idempotency_key="publish-key-000001")

    def test_publication_records_idempotency_receipt(self):
        result = self.repo.publish_catalogue_asset(
            CREATOR, ASSET, idempotency_key="publish-key-000002"
        )
        self.assertEqual(result["publicationState"], "published")
        self.assertTrue(any("INSERT INTO content_asset_publication" in q for q, _ in self.db.calls))

    def test_asset_moderation_requires_clean_scan(self):
        self.db.moderation_asset = (CREATOR, "pending", "pending")
        with self.assertRaisesRegex(ValueError, "safety-clean"):
            self.repo.review_asset_moderation(
                REVIEWER, ASSET, decision="approved"
            )

    def test_creator_cannot_moderate_own_asset(self):
        with self.assertRaises(ModeratorAccessDenied):
            self.repo.review_asset_moderation(
                CREATOR, ASSET, decision="approved"
            )


if __name__ == "__main__":
    unittest.main()
