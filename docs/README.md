# Documentation

What is where. Current documents first; `history/` keeps superseded ones with a note on what replaced them.

## What it does

- [What OpenClub does today](features.md) (status, features, pilot scope)
- [OpenClub delivery roadmap](roadmap.md)

## Decisions (ADRs)

- [ADR-0001: Application stack selection](decisions/0001-stack-selection.md)
- [ADR-0002: Identity and club membership boundaries](decisions/0002-identity-and-membership-model.md)
- [ADR-0003: OIDC and browser session architecture](decisions/0003-oidc-session-proposal.md)
- [ADR-0004: MVP membership, visibility and lifecycle policies](decisions/0004-member-policy.md)
- [ADR-0005: One club per independent OpenClub installation](decisions/0005-single-club-installation.md)
- [ADR-0006: Support both Keycloak and Rauthy as OIDC providers](decisions/0006-oidc-provider-choice.md)
- [ADR-0007: Owner decisions on M1 hosting, contract freeze and initial privacy policy](decisions/0007-owner-decisions-2026-11-17.md)
- [ADR-0008: Owner decisions on M2 contract, recovery, member sign-in, privacy proposal and accessibility audit](decisions/0008-owner-decisions-2026-11-18.md)

## API contract

- [auth-api-proposal.yaml](contracts/auth-api-proposal.yaml) (the R05 sign-in proposal; superseded by the session routes in `openapi-v1.yaml`)
- [R04 — OpenAPI contract review and approval gate](contracts/contract-review.md)
- [M1 operation-to-test coverage (synthetic; supports R04/#13 review)](contracts/m1-route-test-coverage.md)
- [openapi-m2-draft.yaml](contracts/openapi-m2-draft.yaml) (proposed operations, approved as a draft only)
- [openapi-v1.yaml](contracts/openapi-v1.yaml) (the frozen contract the API implements, currently 1.51.0)

## Security and privacy design

- [Private administrator recovery case — template (never commit a completed copy)](security/admin-recovery-case-template.md)
- [Administrator account recovery: identity, approval and audit](security/admin-recovery-procedure.md)
- [R05: Authentication admission budget](security/auth-admission-limit.md)
- [R05: Expired authentication record cleanup](security/auth-record-cleanup.md)
- [R05 / C5-D2 — process-scoped backend runtime](security/auth-runtime.md)
- [Installation-local club lookup and explicit capability guards](security/club-membership-access.md)
- [Guardians signing in for a minor — design for privacy review](security/guardian-design.md)
- [Invitations and verified account linking — design for owner approval (#20)](security/invitation-linking-design.md)
- [R05 — OIDC BFF security implementation design](security/oidc-bff-design.md)
- [R05 / C6 — browser OIDC login and callback](security/oidc-browser-login.md)
- [R05 / C3 — Verified OIDC ID-token identity](security/oidc-id-token-validation.md)
- [R05 / E1 — Verified OIDC identity to person resolution](security/oidc-identity-resolution.md)
- [R05 / C2 — One-time OIDC login transactions](security/oidc-login-transactions.md)
- [R05 / C4a — Trust-pinned provider discovery and JWKS](security/oidc-provider-discovery.md)
- [Retention cleanup (V13; owner-approved defaults of 2026-11-18, controller decisions of 2026-11-20)](security/retention-cleanup.md)
- [R05 session HTTP API](security/session-api.md)
- [Internal team-roster visibility (pre-production)](security/team-roster-visibility.md)

## Privacy

- [Controller decisions for real member data (#12) — sign-off sheet](privacy/controller-decisions.md)
- [Datenschutzerklärung — ENTWURF](privacy/datenschutzerklaerung-entwurf.md)
- [Déclaration de protection des données — PROJET](privacy/declaration-protection-donnees-projet.md)
- [Informativa sulla protezione dei dati — BOZZA](privacy/informativa-privacy-bozza.md)
- [Processing record (Verzeichnis der Bearbeitungstätigkeiten) — DRAFT](privacy/processing-record.md)

## Operating a club installation

- [OpenClub operator guide](operations/operator-guide.md)

## Deployment

- [Disposable PostgreSQL backup and restore rehearsal](deployment/backup-restore-rehearsal.md)
- [One-host synthetic M1 demo on Infomaniak (operator runbook)](deployment/infomaniak-demo.md)
- [M1 acceptance walkthrough on the hosted demo (operator checklist)](deployment/m1-acceptance-walkthrough.md)
- [Synthetic M1 deployment evidence (operator checklist)](deployment/m1-resource-evidence.md)
- [Operating one OpenClub club per installation](deployment/single-club.md)
- [Upgrading an installation and rolling back (synthetic M1; operator runbook)](deployment/upgrade-and-rollback.md)

## Development

- [Real Keycloak browser authentication test](development/auth-browser-e2e.md)
- [Real Keycloak JWKS rotation verification](development/auth-jwks-rotation-e2e.md)
- [Synthetic Keycloak OIDC fixtures (local/CI only)](development/keycloak-e2e-fixtures.md)
- [Local Keycloak development identity provider](development/keycloak-local.md)
- [Optional Rauthy evaluation (synthetic data only)](development/rauthy-local.md)

## User guides

- [OpenClub guides](guides/README.md)
- [Guide for club administrators](guides/administrators.md)
- [Guide for coaches and team managers](guides/coaches.md)
- [Guide for members and parents](guides/members-and-parents.md)
- [Every screen of OpenClub](guides/screens.md)
- [Guide for the treasurer](guides/treasurer.md)

## Concepts

- [OpenClub — AI-assisted development and agent coordination](concepts/ai/ai-agent-development.md)
- [CI execution and path classification](concepts/ai/ci-optimization.md)
- [Claude Code setup](concepts/ai/claude-code.md)
- [Spec Kit (spec-driven development)](concepts/ai/spec-kit.md)
- [First development milestone: validated membership slice (historical)](concepts/ai/first-milestone.md)
- [One-command local startup](concepts/ai/one-command-run.md)
- [Ponytail development workflow](concepts/ai/ponytail.md)
- [First runnable scaffold](concepts/ai/scaffold.md)
- [OpenClub MVP proposal](concepts/product/mvp.md)
- [Feature wishes after the pilot](concepts/product/post-pilot-triage.md)
- [R01 — Pilot workflow validation](concepts/product/r01-pilot-validation.md)

## Discovery and proposals

- [R03 — Single-club privacy inventory and approval gates](discovery/privacy-inventory.md)
- [R03 privacy, retention and lifecycle — proposal for owner decision (2026-11-18)](discovery/privacy-proposal-2026-11-18.md)

## Contributing

- [Documentation maintenance for every PR](contributing/documentation.md)
- [Security-oriented implementation and review checklist](contributing/security-review.md)

## History (superseded, kept for the record)

- [R05 — Browser auth HTTP contract](history/auth-api-review.md)
- [R05 / D1 — PostgreSQL opaque session store](history/auth-sessions.md)
- [Controlled development-loop checkpoints](history/development-loop.md)
- [M1 club/team capability management (synthetic-data only)](history/grants-m1.md)
- [AI ideation — OpenClub](history/ideation.md)
- [R05 / PR C1 — OIDC authorization request core](history/oidc-auth-request.md)
- [R05 / C4b — Internal authorization-code exchange](history/oidc-code-exchange.md)
- [R01 — First pilot workflow (discussion draft)](history/pilot-workflow.md)
- [R05 authentication implementation closeout (2026-11-14)](history/r05-closeout.md)
- [OpenClub README status history (archived 2026-11-17)](history/readme-status-2026-11-17.md)
- [OpenClub delivery roadmap (snapshot of 2026-11-17)](history/roadmap-2026-11-17.md)
- [M1 private team directory (synthetic-data only)](history/team-directory-m1.md)

## Other

- [R02 — Authentication options and security design](research/auth-options.md)
- [OpenClub delivery roadmap](roadmap.md)
