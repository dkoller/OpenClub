# Feature Specification: Security

**Feature Branch**: `019-security` (backwards spec; built before Spec Kit)

**Created**: 2026-12-16

**Status**: Implemented

**Input**: [features.md](../../docs/features.md), *Security*. Describes the behaviour on `main` on 2026-12-16.

**Code**: `apps/api/src/main/kotlin/org/openclub/api/auth/*.kt`, `apps/api/src/main/kotlin/org/openclub/api/{JsonRequestBodies,HttpAnswers,PublicRoutes,Application}.kt`, `apps/api/src/main/kotlin/org/openclub/api/members/ActorSql.kt`, `apps/api/src/main/kotlin/org/openclub/api/database/{AuditEvents,NamedSql}.kt`, `docs/contracts/openapi-v1.yaml`

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Sign-in through one OIDC provider (Priority: P1)

Login goes through Keycloak or Rauthy (one per installation, ADR-0006) with server-side sessions.

**Why this priority**: every protected feature depends on it.

**Independent Test**: sign in with each provider; try a forged callback.

**Acceptance Scenarios**:

1. **Given** Keycloak, **When** a person signs in, **Then** replays are rejected, the session is replaced and logout works. Test: `dev/auth-e2e/auth.spec.js::real Keycloak login, replay rejection, session replacement and logout`
2. **Given** Rauthy, **When** a person signs in, **Then** a verified session without club permissions is created, and unsolicited or malformed callbacks create none. Test: `dev/auth-e2e/rauthy-login.spec.js::Rauthy password login creates a verified OpenClub session without club permissions`, `dev/auth-e2e/rauthy-login.spec.js::Rauthy callback rejects unsolicited and malformed responses without creating an OpenClub session`
3. **Given** ID tokens, **When** verified, **Then** only trusted signed identities of the configured issuer are accepted, never linked by email, and Keycloak and Rauthy tokens cannot cross. Test: `apps/api/src/test/kotlin/org/openclub/api/auth/OidcIdTokenVerifierTest.kt::acceptsOnlyTrustedSignedIdentityWithoutEmailLinking`, `apps/api/src/test/kotlin/org/openclub/api/auth/OidcIdTokenVerifierTest.kt::rejectsWrongSignatureAndUntrustedSigningKey`, `apps/api/src/test/kotlin/org/openclub/api/auth/OidcIdTokenVerifierTest.kt::keycloakAndRauthyTokensCannotCrossConfiguredIssuerBoundary`
4. **Given** a provider key rotation, **When** it happens, **Then** login keeps working without a restart: the signing keys are fetched again when they are 5 minutes old or a token names an unknown key, at most once every 30 seconds, and an ID token's times allow 30 seconds of clock skew. Test: `dev/auth-e2e/rotation.spec.js::real Keycloak RSA signing-key rotation refreshes API login without restart`, `apps/api/src/test/kotlin/org/openclub/api/auth/OidcSigningKeysTest.kt::simultaneousRotationUsesOneRefresh`
5. **Given** the code exchange, **When** it runs, **Then** it uses PKCE and validates the ID token. Test: `apps/api/src/test/kotlin/org/openclub/api/auth/OidcAuthorizationCodeExchangeTest.kt::sendsConfidentialCodeGrantWithPkceAndValidatesIdToken`, `apps/api/src/test/kotlin/org/openclub/api/auth/OidcAuthorizationRequestsTest.kt::createsS256AuthorizationCodeRequestWithIndependentSecrets`
6. **Given** an identity provider that does not answer, **When** the API starts, **Then** it starts, sessions are read without the provider, signing in answers 503, and it works again without a restart once the provider answers (tried at most every 5 seconds); wrong provider metadata still stops the start. Test: `apps/api/src/test/kotlin/org/openclub/api/auth/OidcProviderTest.kt::anUnavailableProviderIsTriedAgainAfterAPauseAndThenKept`, `apps/api/src/test/kotlin/org/openclub/api/auth/OidcProviderTest.kt::wrongMetadataStopsTheStart`, `apps/api/src/test/kotlin/org/openclub/api/auth/OidcProviderTest.kt::keysLoadedLongBeforeTheFirstSignInAreRefreshedThen`, `apps/api/src/test/kotlin/org/openclub/api/auth/OidcProviderTest.kt::signingInWaitsForTheProviderAndLeavesNoTransactionBehind`, `apps/api/src/test/kotlin/org/openclub/api/auth/OidcProviderTest.kt::aProxyWithoutItsProviderIsAnOutageAndAnyOtherAnswerIsNot`, `.github/workflows/rauthy-e2e.yml::Verify the API starts during a provider outage and recovers without a restart`

---

### User Story 2 - Sessions (Priority: P1)

Sessions are opaque and hashed, slide with use up to an absolute limit, and end on logout, revocation or a removed
identity.

**Why this priority**: a stolen or old session must not keep working.

**Independent Test**: use a session past its idle and absolute limits.

**Acceptance Scenarios**:

1. **Given** a session, **When** used, **Then** its handle is hashed and the idle deadline slides, but never past the absolute expiry. Test: `apps/api/src/test/kotlin/org/openclub/api/auth/AuthSessionsTest.kt::issuesHashedHandlesAndSlidesTheIdleDeadlineOnUse`, `apps/api/src/test/kotlin/org/openclub/api/auth/AuthSessionsTest.kt::validAccessSlidesIdleDeadlineButCannotPassAbsoluteExpiry`
2. **Given** a revoked or removed identity, **When** its session is used, **Then** it is denied on every route, while logout still works. Test: `apps/api/src/test/kotlin/org/openclub/api/PrivateRoutesRevocationTest.kt::aValidSessionWithARevokedIdentityIsDeniedOnEveryRoute`, `apps/api/src/test/kotlin/org/openclub/api/auth/SessionIdentityHttpTest.kt::removingVerifiedIdentityImmediatelyDeniesExistingCookieAndStillAllowsLogout`
3. **Given** a sign-out, **When** it is done, **Then** the session ends and only the public list remains. Test: `dev/auth-e2e/club-z1-signout.spec.js::signing out ends the session and leaves only the public list`, `apps/api/src/test/kotlin/org/openclub/api/auth/AuthSessionsTest.kt::logoutValidatesSessionAndCsrfBeforeDeleting`
4. **Given** a database outage, **When** a session is checked, **Then** access is refused, not granted. Test: `apps/api/src/test/kotlin/org/openclub/api/auth/AuthSessionsTest.kt::databaseOutageFailsClosedInsteadOfGrantingAccess`

---

### User Story 3 - Every request checked in one statement, and audited (Priority: P1)

Every protected read or write checks the actor's current verified identity and explicit grant in the same SQL
statement; changes are kept in an identifier-only audit trail.

**Why this priority**: prevents time-of-check bugs and keeps a record without personal data.

**Independent Test**: revoke a grant mid-session and repeat a request.

**Acceptance Scenarios**:

1. **Given** an actor, **When** a protected statement runs, **Then** it requires an active verified member and the explicit capability. Test: `apps/api/src/test/kotlin/org/openclub/api/members/ActorSqlTest.kt::activeVerifiedRequiresArchiveAndIdentityChecksForTheGivenAlias`, `apps/api/src/test/kotlin/org/openclub/api/members/MemberArchiveTest.kt::archivesOrdinaryMembersEndingTheirSignInAndRevokesActiveAccessAtomically`, `apps/api/src/test/kotlin/org/openclub/api/members/ActorSqlTest.kt::clubWideCheckNeedsACapability`, `apps/api/src/test/kotlin/org/openclub/api/members/ClubCapabilityAccessTest.kt::grantsAreExplicitRevocableAndPermissionManagementAlsoRequiresAdminRole`
2. **Given** an archived linked actor, **When** they act, **Then** they cannot recover permissions or manage a team. Test: `apps/api/src/test/kotlin/org/openclub/api/teams/ArchivedActorAuthorizationTest.kt::archivedLinkedActorCannotRecoverPermissionsOrManageTeam`
3. **Given** changes, **When** they succeed, **Then** one identifier-only event per change is written, nothing for denied or failed attempts, and the trail cannot be rewritten. Test: `apps/api/src/test/kotlin/org/openclub/api/members/AuditEventsTest.kt::memberLifecycleWritesOneEventPerChangeAndNothingForDeniedAttempts`, `apps/api/src/test/kotlin/org/openclub/api/members/AuditEventsTest.kt::aFailedChangeLeavesNoEvent`, `apps/api/src/test/kotlin/org/openclub/api/members/AuditEventsTest.kt::theTrailHoldsIdentifiersOnlyAndCannotBeRewritten`
4. **Given** route files, **When** checked, **Then** they hold no database access. Test: `apps/api/src/test/kotlin/org/openclub/api/RouteFilesAreHttpOnlyTest.kt::routeFilesHoldNoDatabaseAccess`
5. **Given** the API, **When** CI runs, **Then** every response matches the frozen OpenAPI contract and the registered routes do not drift. Test: `.github/workflows/m1-contract.yml::Compare registered synthetic M1 routes and draft`, `apps/api/src/test/kotlin/org/openclub/api/ContractCheckTest.kt::aResponseOffTheContractIsCaught`, `.github/workflows/build.yml::Every API operation works in some test`
6. **Given** browser responses, **When** checked, **Then** the security headers are set on web, API and denial responses. Test: `.github/workflows/compose-smoke.yml::Verify browser security headers on web, API and denial responses`

---

### User Story 4 - Privacy rules hold on every read that names people (Priority: P1)

The constitution's non-negotiable privacy principle is checked across routes, not once per route: one minor takes part
in answers, statistics, shifts, rides, squad and presence, and every read is scanned.

**Why this priority**: a new read that forgets the rule would otherwise go unnoticed.

**Independent Test**: read every name-bearing route as its usual reader and scan the responses.

**Acceptance Scenarios**:

1. **Given** a minor who answered, helps, rides, is called up and came, **When** the answer list, statistics, shifts, rides, squad, presence and the public list are read, **Then** each names them `Mina M.` and none contains their surname, email, phone or birth date. Test: `apps/api/src/test/kotlin/org/openclub/api/PrivacyInvariantsHttpTest.kt::aMinorAppearsByFirstNameAndInitialOnEveryReadThatNamesPeople`
2. **Given** the same minor, **When** their guardian, a teammate driving them and the team's viewer read, **Then** only the guardian gets the minor's contacts. Test: `apps/api/src/test/kotlin/org/openclub/api/PrivacyInvariantsHttpTest.kt::aMinorsContactsReachOnlyTheirGuardianAmongTheseReaders`

### Edge Cases

- JSON request bodies: one content type, objects with the allowed keys only, at most 4 KiB, or on the routes that take long texts or lists: 16 KiB (create or replace an event, move members between teams), 24 KiB (presence, squad), 32 KiB (announcements, coach messages) and 64 KiB (matched payments) (decision 127). Test: `apps/api/src/test/kotlin/org/openclub/api/LargeRequestBodiesHttpTest.kt::eachLargerLimitAcceptsItsLastByteAndRefusesOneMore`, `apps/api/src/test/kotlin/org/openclub/api/LargeRequestBodiesHttpTest.kt::noOtherRouteRaisesTheLimit`, `apps/api/src/test/kotlin/org/openclub/api/JsonRequestBodiesTest.kt::readsBodiesUpToTheLimitAndRejectsEmptyOrOversizedOnes`, `apps/api/src/test/kotlin/org/openclub/api/JsonRequestBodiesTest.kt::acceptsOnlyASingleJsonContentType`, `apps/api/src/test/kotlin/org/openclub/api/JsonRequestBodiesTest.kt::parsesOnlyObjectsWithTheAllowedKeySet`
- Failure logs never contain the message, IDs or secrets, and tell an outage from an unexpected error. Test: `apps/api/src/test/kotlin/org/openclub/api/FailureLogTest.kt::tellsAnOutageFromADefect`, `apps/api/src/test/kotlin/org/openclub/api/FailureLogTest.kt::describesClassesStateAndFramesButNeverTheMessage`, `apps/api/src/test/kotlin/org/openclub/api/FailureLogTest.kt::logsTheRouteShapeWithoutIdsOrSecrets`
- Login attempts share a bounded budget. Test: `apps/api/src/test/kotlin/org/openclub/api/auth/AuthAdmissionLimiterTest.kt::sharedBudgetsRejectAndResetWithoutUnboundedPerClientState`, `apps/api/src/test/kotlin/org/openclub/api/auth/AuthAdmissionLimiterTest.kt::defaultBudgetsAre600Logins1200CallbacksAnd600InvitationsAMinute`
- Container images are scanned for vulnerabilities. Test: `.github/workflows/image-scan.yml::Scan with Grype`

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: One verified OIDC issuer per installation (Keycloak or Rauthy); a verified login never claims an existing member by email. → US1-2, US1-3, US1-1, US1-4, US1-5, US1-6
- **FR-002**: Sessions are server-side, opaque, hashed, idle- and absolute-limited (14 days without use, 90 days at most; decision 84), and fail closed. The idle deadline is written again only when it moves by more than a minute. A pending login expires after 5 minutes. → US2-1, US2-2, US2-4, US2-3
- **FR-003**: Authorization and the change happen in the same SQL statement; the audit trail holds identifiers only. → US3-1, US3-3, US3-2, US3-4
- **FR-004**: The HTTP API is the frozen, owner-approved OpenAPI contract. → US3-5
- **FR-005**: Every read that names people shows a minor as first name plus surname initial and gives contacts only to granted roles. → US4-1, US4-2
- **FR-006**: Security headers are set on web, API and denial responses. → US3-6
- **FR-007**: JSON request bodies have one content type, only the allowed keys, and at most 4 KiB, or on the routes that take long texts or lists: 16 KiB (create or replace an event, move members between teams), 24 KiB (presence, squad), 32 KiB (announcements, coach messages) and 64 KiB (matched payments) (decision 127). → EC-1
- **FR-008**: Failure logs never contain message text, IDs or secrets. → EC-2
- **FR-009**: Login attempts share a bounded budget, the same for all clients: 600 login starts, 1,200 callbacks and 600 invitation acceptances a minute; past it the route answers 429 with `Retry-After: 60`. → EC-3
- **FR-010**: Container images are scanned for known vulnerabilities. A High or Critical finding that has a fix fails the build for the api and web images; findings in the upstream images (PostgreSQL, Caddy, Rauthy) are reported but do not fail it. → EC-4

### Key Entities

- **Account** (issuer, subject), **Session** (hashed handle, idle and absolute expiry), **Capability grant**, **Audit event**.

## Success Criteria *(mandatory)*

- **SC-001**: Every acceptance scenario above names at least one passing test (checked by `dev/check-spec-tests.py`).
