# ADR 0001: Platform-independent modular backend

- **Status:** Accepted
- **Date:** 2026-11-22
- **Decision owners:** Mobster product and engineering

## Context

Mobster is expected to support Android, iOS, web, and separate admin, manager, and employee panels. The current Android implementation uses Firebase Auth and Firestore directly for an initial private profile flow. Allowing each future client to implement business rules or access shared database collections independently would create duplicated logic, inconsistent authorization, and expensive migrations.

## Decision

1. Adopt an API-first, platform-independent backend contract.
2. Start with a modular monolith with explicit bounded contexts and infrastructure adapters.
3. Keep Firebase as the initial identity/database provider, behind Mobster-owned interfaces and server-side API boundaries.
4. Use one stable Mobster principal identity across clients.
5. Implement permission-based authorization with scoped role assignments and server-side enforcement. Staff memberships are distinct from ordinary account identity.
6. Publish versioned REST/JSON APIs with OpenAPI contracts.
7. Keep media playback/extraction independent from backend availability and latency.
8. Migrate the existing Android direct-Firestore profile flow incrementally; do not break working app functionality with an all-at-once rewrite.

## Consequences

### Positive

- New clients share the same business rules and authorization.
- Infrastructure providers can be replaced behind adapters.
- Admin and workforce panels can use the same identity and policy system without granting broad privileges.
- A modular monolith keeps early operations simpler than a microservices fleet.

### Costs and trade-offs

- A server-side API layer must be built and operated.
- Existing direct-Firestore client flows need a controlled migration.
- API compatibility, authorization tests, observability, and migrations become explicit engineering responsibilities.
- Some Firebase convenience is intentionally traded for platform portability and centralized policy enforcement.

## Rejected alternatives

- **Android-first backend:** rejected because future clients would duplicate business rules and security logic.
- **Direct Firestore access from every client:** rejected as the permanent architecture because it couples clients to storage schema and spreads policy across clients and rules.
- **Microservices immediately:** rejected because it adds deployment, networking, observability, and operational overhead before independent scaling needs are known.
- **Replace Firebase immediately:** rejected because Firebase is already configured and replacing it now adds migration risk without solving the API-boundary problem by itself.

## Implementation guardrail

This ADR defines the target, not completed functionality. Do not claim that the API server, iOS/web clients, staff panels, or service extraction exist until implemented and verified.
