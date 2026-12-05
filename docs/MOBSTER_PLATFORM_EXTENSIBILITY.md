# Mobster platform extensibility boundaries

This document records architectural seams for future capabilities. It does **not** authorize implementing advertising, paid creator features, subscriptions, payouts, billing, or ad tracking in the current product phase.

## Current product boundary

Mobster's current scope remains:
- Shared identity, profiles, follows, blocks, reports and account lifecycle.
- Public-media discovery, search, feed, playback, live metadata and downloads.
- Text posts, in-app voice recordings and uploaded audio posts.
- Notifications, moderation and staff administration.
- Shared versioned backend APIs for Android, web and iOS.

No ad inventory, campaign management, ad-serving, ad measurement, creator monetization, subscriptions, paid access, payout processing, tax handling, or payment-provider integration should be added as part of the current roadmap.

## Future advertising boundary (reserved, not implemented)

When explicitly prioritized, advertising should be a separate bounded context rather than conditionals scattered through feed, search, identity or playback code.

Potential future service responsibilities:
- Advertiser accounts, campaigns, budgets and campaign review.
- Explicit placement definitions and eligibility rules.
- Ad decisioning and delivery, with strict separation from organic ranking.
- Frequency caps, delivery measurement, fraud controls and reporting.
- Consent, privacy, retention and regional compliance controls.

Design constraints:
- Organic feed/search APIs must remain useful when ads are disabled or unavailable.
- Ad payloads must be distinguishable from organic content in the API contract and UI.
- Ad targeting must not silently reuse sensitive profile or behavioural data; any permitted signals require an explicit privacy/legal design.
- Ad events must not contaminate organic engagement signals or creator analytics.
- No third-party ad SDK or tracking pixel should be introduced without a separate review.

## Future creator-platform boundary (reserved, not implemented)

Creator tools should be a separate domain layered over existing creator identity and content ownership, not a second account system.

Potential future service responsibilities:
- Creator eligibility, onboarding and account status.
- Creator dashboard and content analytics.
- Monetization eligibility and program terms.
- Earnings ledger, adjustments, payout balances and payout state.
- Rights/licensing declarations and content policy enforcement.
- Tax/KYC/payment-provider workflows where legally required.

Design constraints:
- Keep content ownership and publication separate from monetization eligibility.
- A creator's earnings must be derived from auditable ledger entries, not mutable profile counters.
- Payout and financial records need stricter access controls, auditability, retention and reconciliation than ordinary social data.
- Creator features must not assume every creator is monetized or every post is eligible.
- Content rights, takedowns, appeals and repeat-infringer enforcement must be designed before any revenue sharing launches.

## Shared foundations to preserve now

- Stable user and post identifiers; do not encode monetization state into identity IDs.
- Explicit post types and ownership fields; do not treat uploaded media as ad inventory.
- Versioned API contracts and additive schema evolution.
- Domain-specific service boundaries and permission namespaces.
- Server-authoritative access decisions; no client-controlled earnings, eligibility, campaign or billing state.
- Independent audit trails for moderation, staff actions and any future financial operations.
- Consent and privacy controls that can evolve without coupling them to a particular ad or payment vendor.

## Sequencing

These are future architecture reservations only. Do not implement placeholders, empty collections, speculative endpoints, SDKs, billing dependencies, tracking events, ad slots, creator dashboards, or payout tables now. Revisit this document only when the core Mobster product is stable and the user explicitly prioritizes one of these domains.
