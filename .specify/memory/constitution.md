# OpenClub Constitution

This constitution does not repeat the project's rules; it points to them, so there is one source. When a rule here
and a linked document differ, the linked document wins and this file is corrected.

## Sources of truth

- [AGENTS.md](../../AGENTS.md) and the app-level `apps/api/AGENTS.md` and `apps/web/AGENTS.md`: engineering approach,
  pull request rules, controlled development loop, security invariants.
- The accepted ADRs in [docs/decisions/](../../docs/decisions/), above all ADR-0001 (stack), ADR-0006 (Keycloak and
  Rauthy), ADR-0007 and ADR-0008 (owner decisions).
- The API contract [docs/contracts/openapi-v1.yaml](../../docs/contracts/openapi-v1.yaml) and its
  [contract review](../../docs/contracts/contract-review.md).
- The privacy documents in [docs/privacy/](../../docs/privacy/): controller decisions, processing record and notices.
- GitHub Issues: the task source of truth. A spec links the issue it serves.

## Core Principles

### I. Privacy and club isolation first (NON-NEGOTIABLE)

Permissions are enforced on the server, contacts are visible only to explicitly granted roles, minors appear to other
members as first name plus surname initial, and absences never show a reason. A spec that adds or exposes personal data
names the field, who reads it, its retention and the change to the processing record and notices, and it waits for
owner approval. Real member data never enters the repository, tests or the demo.

### II. Contract first

Every new or changed HTTP operation is specified in the OpenAPI contract as an owner-approved version before or with the
implementation; API tests check every response against it. A plan names the contract version it needs.

### III. Complete vertical slices

A feature is delivered as one reviewable slice: migration and service, secured route, the UI in German, French, Italian
and English where users see it, negative tests (denied, invalid, foreign IDs) and docs, within the 5,000-line pull
request limit. No speculative layers, frameworks or dependencies.

### IV. Members on a phone

Design for the top tasks of the people who use the app most: parents and members on a 390 px phone, in German first.
Touch targets of at least 44 px, no sideways scrolling, WCAG 2.2 AA, Swiss formats.

### V. Tested and documented in the same change

Tests and every affected document change in the same pull request. Never claim a check passed without running it.

## Workflow

Event Storming or a conversation with club members can feed `/speckit-specify`; its open questions go through
`/speckit-clarify` before planning. Specs live in `specs/` and are reviewed like code. Implementation follows the
controlled development loop in AGENTS.md: review, CI and merge rules are not changed by Spec Kit.

## Governance

The repository owner amends this constitution through a pull request. Amendments that change a rule belong in AGENTS.md
or an ADR first; this file then points to them.

**Version**: 1.0.0 | **Ratified**: 2026-12-16 | **Last Amended**: 2026-12-16
